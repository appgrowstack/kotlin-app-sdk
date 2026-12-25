package com.appgrowstack.campaign.testing

import com.appgrowstack.campaign.CampaignPaywallClose
import com.appgrowstack.campaign.CampaignScreenPresenting
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.campaign.RemoteScreenHeldMiss
import com.appgrowstack.campaign.RemoteScreenRender
import com.appgrowstack.campaign.RemoteScreenRequest
import com.appgrowstack.campaign.RemoteScreenResult
import com.appgrowstack.campaign.RemoteScreenSpec
import java.time.Clock
import com.appgrowstack.campaign.RemoteScreenBundleFetching
import com.appgrowstack.campaign.RemoteScreenCloseHow
import com.appgrowstack.campaign.RemoteScreenPresented
import com.appgrowstack.campaign.RemoteScreenEvent
import com.appgrowstack.campaign.RemoteScreenOrigin
import com.appgrowstack.campaign.RemoteScreenPage
import com.appgrowstack.campaign.RemoteScreenRun
import com.appgrowstack.campaign.RemoteScreenSurface
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseCommitment
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseIntroOffer
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.StoreEntitlement
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.campaign.RemoteScreenProduct
import com.appgrowstack.campaign.RemoteScreenPurchases
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.CopyOnWriteArrayList

public class FakeCampaignScreens(override val clock: Clock = Clock.systemUTC()) : CampaignScreenPresenting {
    override var inlineResolver: suspend (String, Map<String, CampaignValue>) -> RemoteScreenRequest? = { _, _ -> null }
    override var visibleResolver: suspend (String, String?, Map<String, CampaignValue>) -> RemoteScreenRequest? = { _, _, _ -> null }
    override var onShown: suspend (RemoteScreenRequest) -> Unit = {}
    override var onFinished: suspend (RemoteScreenRequest, RemoteScreenCloseHow) -> Unit = { _, _ -> }
    override var isPresenting: Boolean = false
    override var lastPaywallClose: CampaignPaywallClose? = null
        private set
    public var closes: Map<String, RemoteScreenCloseHow> = emptyMap()
    public var paywallCloses: Map<String, CampaignPaywallClose> = emptyMap()
    public var holding: suspend () -> Unit = {}
    public val held: MutableList<RemoteScreenRequest> = CopyOnWriteArrayList()
    public val presented: MutableList<RemoteScreenRequest> = CopyOnWriteArrayList()
    public val steps: MutableList<String> = CopyOnWriteArrayList()
    public var kept: Set<String>? = null
        private set
    public var prefetched: Set<String> = emptySet()
        private set

    override suspend fun hold(request: RemoteScreenRequest) {
        held += request
        steps += "hold:${request.screen.id}"
        holding()
    }

    override suspend fun present(
        request: RemoteScreenRequest,
        registeredAtMs: Long,
        presented: (RemoteScreenPresented) -> Unit,
    ): RemoteScreenResult {
        this.presented += request
        steps += "present:${request.screen.id}"
        val at = clock.millis()
        onShown(request)
        presented(RemoteScreenPresented(request.screen.id, RemoteScreenRender.PREPARED, RemoteScreenHeldMiss.NONE, null, at, at, at))
        lastPaywallClose = paywallCloses[request.screen.id]
        val how = closes[request.screen.id] ?: RemoteScreenCloseHow.PURCHASED
        onFinished(request, how)
        return if (how == RemoteScreenCloseHow.PURCHASED) RemoteScreenResult.PURCHASED else RemoteScreenResult.CLOSED
    }

    override fun dropStale(keeping: Set<String>) {
        kept = keeping
    }

    override suspend fun prefetch(screens: Collection<RemoteScreenSpec>) {
        prefetched = screens.map { it.id }.toSet()
    }
}

public class FakeRemoteScreenPurchasing(
    public var products: Map<String?, List<RemoteScreenProduct>> = emptyMap(),
    public var purchaseOutcome: PurchaseOutcome? = null,
    public var restoreOutcome: RestoreOutcome = RestoreOutcome.NothingToRestore,
    public var storeEntitlement: StoreEntitlement? = null,
) : StorePurchasing {
    public val bought: MutableList<PurchasePackage> = CopyOnWriteArrayList()
    public val askedOfferings: MutableList<String?> = CopyOnWriteArrayList()
    public val boughtFrom: MutableList<PurchaseOption?> = CopyOnWriteArrayList()
    public var gate: CompletableDeferred<PurchaseOutcome>? = null
    private val updates = MutableSharedFlow<StoreTransaction>(extraBufferCapacity = 16)

    public val purchases: RemoteScreenPurchases by lazy { RemoteScreenPurchases(this) }

    override suspend fun offering(id: OfferingID): Result<PurchaseOffering> {
        askedOfferings += id.value
        val list = products[id.value] ?: if (id == OfferingID.DEFAULT) products[null] else null
        return list?.let { Result.success(PurchaseOffering(id, it.map(::packageOf))) } ?: Result.failure(PurchaseFailure.ProductNotFound)
    }

    override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
        bought += pkg
        boughtFrom += option
        gate?.let { return it.await() }
        return purchaseOutcome ?: PurchaseOutcome.Purchased(FakePurchasing.transaction(pkg.productId, basePlan = pkg.basePlan))
    }

    override suspend fun restore(): RestoreOutcome = restoreOutcome

    override suspend fun currentTransactions(): List<StoreTransaction> = emptyList()

    override fun transactionUpdates(): Flow<StoreTransaction> = updates.asSharedFlow()

    override suspend fun storeEntitlement(): StoreEntitlement? = storeEntitlement

    public companion object {
        public fun packageOf(product: RemoteScreenProduct): PurchasePackage = PurchasePackage(
            id = product.packageId,
            productId = product.productId,
            plan = when (product.period) {
                "year" -> PurchasePlan.ANNUAL
                "month" -> PurchasePlan.MONTHLY
                "week" -> PurchasePlan.WEEKLY
                RemoteScreenProduct.PASS -> PurchasePlan.PASS
                else -> PurchasePlan.LIFETIME
            },
            price = product.price,
            priceAmountMicros = product.priceAmountMicros ?: -1,
            currencyCode = product.currencyCode ?: "",
            passLength = product.passLength?.let { p -> PurchasePeriodUnit.of(p.unit)?.let { PurchasePeriod(it, p.count) } },
            introOffer = product.introOffer?.let { o ->
                PurchaseIntroOffer(
                    o.price, PurchasePeriod(PurchasePeriodUnit.of(o.period) ?: PurchasePeriodUnit.DAY, o.periodCount), o.periodCount, o.cycles,
                    PurchasePaymentMode.entries.first { it.wire == o.paymentMode }, o.renewalPrice,
                )
            },
            introEligible = product.hasIntroOffer,
            commitment = product.commitment?.let { PurchaseCommitment(it.packageId, it.price, -1, it.installments, it.totalPrice) },
        )
    }
}

public class FakeRemoteScreenBundleFetcher(public val bundles: Map<String, ByteArray>) : RemoteScreenBundleFetching {
    public val fetched: MutableList<String> = CopyOnWriteArrayList()
    override suspend fun fetch(sha256: String): ByteArray {
        fetched += sha256
        return bundles[sha256] ?: throw IllegalStateException("offline")
    }
}

public class RecordingRemoteScreenSink {
    public val events: MutableList<RemoteScreenEvent> = CopyOnWriteArrayList()
    public val record: (RemoteScreenEvent) -> Unit = { events.add(it) }
    public fun named(name: String): List<RemoteScreenEvent> = events.filter { it.name == name }
}

public class FakeRemoteScreenSurface(
    public val behavior: Behavior,
    override val warm: Boolean = false,
    private val advance: (Long) -> Unit = {},
    private val stepMs: Long = 0,
) : RemoteScreenSurface {
    public sealed interface Behavior {
        public data class Ready(val height: Double? = null) : Behavior
        public data object Silent : Behavior
        public data object Broken : Behavior
        public data class ReadyFrom(val origin: RemoteScreenOrigin) : Behavior
    }

    public var destroyed: Boolean = false
        private set
    override var isGone: Boolean = false
        private set
    public var resumed: Int = 0
        private set
    public var paused: Int = 0
        private set
    public var answersReset: Boolean = true
    public val replies: MutableList<String> = CopyOnWriteArrayList()
    public val delivered: MutableList<String> = CopyOnWriteArrayList()
    public val opened: MutableList<String> = CopyOnWriteArrayList()
    public var run: RemoteScreenRun? = null
        private set
    public var context: JsonObject? = null
        private set
    private var readies = 0

    public val pushes: List<JsonObject>
        get() = delivered.mapNotNull { text -> (Json.parseToJsonElement(text) as? JsonObject)?.takeIf { "push" in it } }

    override suspend fun start(run: RemoteScreenRun) {
        this.run = run
        context = run.context()
        when (behavior) {
            is Behavior.Ready -> {
                advance(stepMs)
                run.pageLoaded()
                advance(stepMs)
                sendReady(run, behavior.height)
            }
            Behavior.Silent -> Unit
            Behavior.Broken -> run.broken()
            is Behavior.ReadyFrom -> run.receive("""{"id":1,"method":"ready"}""", behavior.origin)?.let { replies += it }
        }
    }

    private suspend fun sendReady(run: RemoteScreenRun, height: Double?) {
        readies += 1
        val message = height?.let { """{"id":$readies,"method":"ready","args":{"height":$it}}""" } ?: """{"id":$readies,"method":"ready"}"""
        run.receive(message, RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN))?.let { replies += it }
    }

    override suspend fun deliver(message: String) {
        delivered += message
        val current = run ?: return
        val ready = behavior as? Behavior.Ready ?: return
        if (!answersReset) return
        val push = (Json.parseToJsonElement(message) as? JsonObject)?.get("push") as? JsonPrimitive
        if (push?.content == "reset") sendReady(current, ready.height)
    }

    public val haptics: MutableList<String> = CopyOnWriteArrayList()

    override fun pause() { paused += 1 }
    override fun resume() { resumed += 1 }
    override fun openUrl(url: String) { opened += url }
    override fun haptic(kind: String) { haptics += kind }
    override fun destroy() { destroyed = true }

    public fun processEnded() {
        isGone = true
        run?.gone()
    }
}
