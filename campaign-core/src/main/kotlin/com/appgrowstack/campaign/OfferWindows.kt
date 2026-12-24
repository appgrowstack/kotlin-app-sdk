package com.appgrowstack.campaign

import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.StoreTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant

public enum class OfferWindowState(public val wire: String) {
    OPEN("open"), USED("used"), EXPIRED("expired");

    public companion object {
        public fun of(wire: String?): OfferWindowState? = entries.firstOrNull { it.wire == wire }
    }
}

public data class OfferWindow(
    val offerId: String,
    val startedAt: Instant,
    val endsAt: Instant,
    val state: OfferWindowState,
    val usedAt: Instant? = null,
)

public data class OfferWindowPurchase(val store: PurchaseStore, val productId: String, val basePlan: String? = null) {
    public companion object {
        public fun of(transaction: StoreTransaction): OfferWindowPurchase =
            OfferWindowPurchase(transaction.store, transaction.productId, transaction.basePlan)
    }
}

public object OfferWindowRules {
    public val MAX_CLOCK_AHEAD: Duration = Duration.ofMinutes(10)

    public fun state(window: OfferWindow?, now: Instant): OfferWindowState? = when {
        window == null -> null
        window.state == OfferWindowState.USED -> OfferWindowState.USED
        !now.isBefore(window.endsAt) -> OfferWindowState.EXPIRED
        else -> OfferWindowState.OPEN
    }

    private fun reread(window: OfferWindow, now: Instant): OfferWindow = window.copy(state = state(window, now)!!)

    public fun start(existing: OfferWindow?, offerId: String, startedAt: Instant, serverNow: Instant, windowMinutes: Int): OfferWindow {
        if (existing != null) return reread(existing, serverNow)
        val start = if (Duration.between(serverNow, startedAt) >= MAX_CLOCK_AHEAD) serverNow else startedAt
        return reread(OfferWindow(offerId, start, start.plus(Duration.ofMinutes(windowMinutes.toLong())), OfferWindowState.OPEN), serverNow)
    }

    public fun merge(local: OfferWindow?, server: OfferWindow?, now: Instant): OfferWindow? {
        if (local == null) return server?.let { reread(it, now) }
        if (server == null) return reread(local, now)
        val earlier = if (!server.startedAt.isAfter(local.startedAt)) server else local
        val used = local.state == OfferWindowState.USED || server.state == OfferWindowState.USED
        val usedAt = listOfNotNull(local.usedAt, server.usedAt).minOrNull()
        return reread(earlier.copy(state = if (used) OfferWindowState.USED else OfferWindowState.OPEN, usedAt = if (used) usedAt else null), now)
    }

    public fun matches(purchase: OfferWindowPurchase, packages: List<PurchaseCatalogPackage>): Boolean = packages.any { p ->
        when (purchase.store) {
            PurchaseStore.APP_STORE -> p.ios == purchase.productId
            PurchaseStore.PLAY_STORE -> p.android.let { android -> android != null && android.product == purchase.productId && android.basePlan == purchase.basePlan }
        }
    }

    public fun use(window: OfferWindow?, packages: List<PurchaseCatalogPackage>, purchase: OfferWindowPurchase, now: Instant): OfferWindow? {
        if (window == null) return null
        if (state(window, now) != OfferWindowState.OPEN || !matches(purchase, packages)) return reread(window, now)
        return window.copy(state = OfferWindowState.USED, usedAt = now)
    }
}

public interface OfferWindowStorage {
    public var windows: List<OfferWindow>
    public var unsent: Set<String>
}

public class MemoryOfferWindowStorage(
    override var windows: List<OfferWindow> = emptyList(),
    override var unsent: Set<String> = emptySet(),
) : OfferWindowStorage

public interface OfferWindowServer {
    public suspend fun start(offerId: String, startedAt: Instant): OfferWindow?
    public suspend fun list(): List<OfferWindow>?
    public suspend fun use(offerId: String, purchase: OfferWindowPurchase, purchasedAt: Instant): OfferWindow?
    public suspend fun clear(): Boolean

    public val latest: List<OfferWindow>? get() = null

    public fun forget() {}
}

public class OfferWindows(
    private val storage: OfferWindowStorage = MemoryOfferWindowStorage(),
    private val server: OfferWindowServer? = null,
    private val now: () -> Instant = Instant::now,
    private val offers: () -> List<CampaignTimedOffer> = { emptyList() },
    private val catalog: () -> PurchaseCatalog = { PurchaseCatalog.EMPTY },
    private val onStarted: (OfferWindow) -> Unit = {},
) {
    private val turn = Mutex()
    private val state = MutableStateFlow(storage.windows)

    public val updates: StateFlow<List<OfferWindow>> = state.asStateFlow()

    public fun offer(id: String): CampaignTimedOffer? = offers().firstOrNull { it.id == id }

    public fun window(offerId: String): OfferWindow? =
        known().firstOrNull { it.offerId == offerId }?.let { w -> w.copy(state = OfferWindowRules.state(w, now())!!) }

    public fun state(offerId: String): OfferWindowState? = window(offerId)?.state

    public val all: List<OfferWindow> get() = known().map { w -> w.copy(state = OfferWindowRules.state(w, now())!!) }

    public val unsent: Set<String> get() = storage.unsent

    public fun states(): Map<String, OfferWindowState?> = offers().associate { it.id to state(it.id) }

    public fun screenOffer(offerId: String): RemoteScreenOffer? = window(offerId)?.let { RemoteScreenOffer(it.offerId, it.state, it.endsAt) }

    public suspend fun open(offerId: String): OfferWindow? {
        val offer = offer(offerId) ?: return null
        val opened = turn.withLock {
            if (known().any { it.offerId == offerId }) return window(offerId)
            val window = OfferWindowRules.start(null, offerId, now(), now(), offer.windowMinutes)
            save(state.value + window, storage.unsent + offerId)
            window
        }
        onStarted(opened)
        sendStart(offerId, opened.startedAt)
        return window(offerId)
    }

    public suspend fun sync() {
        val server = server ?: return
        for (offerId in storage.unsent) window(offerId)?.let { sendStart(offerId, it.startedAt) }
        val remote = guarded { server.list() } ?: return
        turn.withLock {
            save(merged(state.value, remote), storage.unsent)
        }
    }

    private fun known(): List<OfferWindow> = server?.latest?.let { merged(state.value, it) } ?: state.value

    private fun merged(local: List<OfferWindow>, remote: List<OfferWindow>): List<OfferWindow> =
        (local.map { it.offerId } + remote.map { it.offerId }).distinct().mapNotNull { id ->
            OfferWindowRules.merge(local.firstOrNull { it.offerId == id }, remote.firstOrNull { it.offerId == id }, now())
        }

    public suspend fun purchased(transaction: StoreTransaction) {
        val purchase = OfferWindowPurchase.of(transaction)
        val used = turn.withLock {
            val products = catalog()
            val changed = mutableListOf<String>()
            val next = known().map { window ->
                val offering = offer(window.offerId)?.offering ?: return@map window
                val packages = products.packages(OfferingID(offering)).orEmpty()
                val after = OfferWindowRules.use(window, packages, purchase, now()) ?: window
                if (after.state == OfferWindowState.USED && window.state != OfferWindowState.USED) changed += window.offerId
                after
            }
            save(next, storage.unsent)
            changed
        }
        val server = server ?: return
        for (offerId in used) guarded { server.use(offerId, purchase, transaction.purchasedAt) }?.let { merge(it) }
    }

    public suspend fun forget(): Unit = turn.withLock {
        server?.forget()
        save(emptyList(), emptySet())
    }

    public suspend fun clear(): Boolean {
        forget()
        val server = server ?: return false
        val cleared = guarded { server.clear() } ?: false
        server.forget()
        return cleared
    }

    private suspend fun sendStart(offerId: String, startedAt: Instant) {
        val server = server ?: return
        val answer = guarded { server.start(offerId, startedAt) } ?: return
        merge(answer, sent = offerId)
    }

    private suspend fun merge(remote: OfferWindow, sent: String? = null) = turn.withLock {
        val local = state.value.firstOrNull { it.offerId == remote.offerId }
        val merged = OfferWindowRules.merge(local, remote, now()) ?: return@withLock
        save(state.value.filter { it.offerId != remote.offerId } + merged, if (sent != null) storage.unsent - sent else storage.unsent)
    }

    private fun save(windows: List<OfferWindow>, unsent: Set<String>) {
        storage.windows = windows
        storage.unsent = unsent
        state.value = windows
    }

    private suspend fun <T> guarded(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
