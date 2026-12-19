package com.appgrowstack.screens.testing

import com.appgrowstack.screens.ScreenBundleSource
import com.appgrowstack.screens.ScreenCloseHow
import com.appgrowstack.screens.ScreenDecider
import com.appgrowstack.screens.ScreenDecision
import com.appgrowstack.screens.ScreenDeclineSignal
import com.appgrowstack.screens.ScreenPresented
import com.appgrowstack.screens.ScreenEvent
import com.appgrowstack.screens.ScreenOrigin
import com.appgrowstack.screens.ScreenPage
import com.appgrowstack.screens.ScreenRun
import com.appgrowstack.screens.ScreenSurface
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
import com.appgrowstack.screens.ScreenProduct
import com.appgrowstack.screens.ScreenPurchases
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.CopyOnWriteArrayList

public class FakeScreenDecider(
    public var decisions: Map<String, ScreenDecision> = emptyMap(),
    public var exposures: List<ScreenEvent> = emptyList(),
) : ScreenDecider {
    public val shown: MutableList<String> = CopyOnWriteArrayList()
    public val closed: MutableList<Pair<String, ScreenCloseHow>> = CopyOnWriteArrayList()

    public val peeked: MutableList<String> = CopyOnWriteArrayList()

    public val signals: MutableList<Pair<String, Map<String, JsonPrimitive>>> = CopyOnWriteArrayList()
    public val declined: MutableList<ScreenDeclineSignal> = CopyOnWriteArrayList()

    override suspend fun decide(placement: String): ScreenDecision = decisions[placement] ?: ScreenDecision.Skip("no_campaign")
    override suspend fun decide(placement: String, signal: Map<String, JsonPrimitive>): ScreenDecision {
        if (signal.isNotEmpty()) signals += placement to signal
        return decide(placement)
    }
    override suspend fun declined(signal: ScreenDeclineSignal) { declined += signal }
    override val declines: Int get() = declined.size
    override suspend fun peek(placement: String): ScreenDecision {
        peeked += placement
        return decisions[placement] ?: ScreenDecision.Skip("no_campaign")
    }
    override suspend fun shown(decision: ScreenDecision.Show, placement: String): List<ScreenEvent> {
        shown += decision.campaign
        return exposures
    }
    override suspend fun closed(decision: ScreenDecision.Show, placement: String, how: ScreenCloseHow) { closed += decision.campaign to how }

    public val presented: MutableList<Pair<String, ScreenPresented>> = CopyOnWriteArrayList()
    override suspend fun presented(decision: ScreenDecision.Show, placement: String, presented: ScreenPresented) {
        this.presented += placement to presented
    }
}

public class FakeScreenPurchasing(
    public var products: Map<String?, List<ScreenProduct>> = emptyMap(),
    public var purchaseOutcome: PurchaseOutcome? = null,
    public var restoreOutcome: RestoreOutcome = RestoreOutcome.NothingToRestore,
    public var storeEntitlement: StoreEntitlement? = null,
) : StorePurchasing {
    public val bought: MutableList<PurchasePackage> = CopyOnWriteArrayList()
    public val askedOfferings: MutableList<String?> = CopyOnWriteArrayList()
    public val boughtFrom: MutableList<PurchaseOption?> = CopyOnWriteArrayList()
    public var gate: CompletableDeferred<PurchaseOutcome>? = null
    private val updates = MutableSharedFlow<StoreTransaction>(extraBufferCapacity = 16)

    public val purchases: ScreenPurchases by lazy { ScreenPurchases(this) }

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
        public fun packageOf(product: ScreenProduct): PurchasePackage = PurchasePackage(
            id = product.packageId,
            productId = product.productId,
            plan = when (product.period) {
                "year" -> PurchasePlan.ANNUAL
                "month" -> PurchasePlan.MONTHLY
                "week" -> PurchasePlan.WEEKLY
                ScreenProduct.PASS -> PurchasePlan.PASS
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
            commitment = product.commitment?.let { PurchaseCommitment(it.price, it.installments, it.totalPrice) },
        )
    }
}

public class FakeScreenBundleSource(public val bundles: Map<String, ByteArray>) : ScreenBundleSource {
    public val fetched: MutableList<String> = CopyOnWriteArrayList()
    override suspend fun fetch(sha256: String): ByteArray {
        fetched += sha256
        return bundles[sha256] ?: throw IllegalStateException("offline")
    }
}

public class ScreenEventRecorder {
    public val events: MutableList<ScreenEvent> = CopyOnWriteArrayList()
    public val record: (ScreenEvent) -> Unit = { events.add(it) }
    public fun named(name: String): List<ScreenEvent> = events.filter { it.name == name }
}

public class FakeScreenSurface(
    public val behavior: Behavior,
    override val warm: Boolean = false,
    private val advance: (Long) -> Unit = {},
    private val stepMs: Long = 0,
) : ScreenSurface {
    public sealed interface Behavior {
        public data class Ready(val height: Double? = null) : Behavior
        public data object Silent : Behavior
        public data object Broken : Behavior
        public data class ReadyFrom(val origin: ScreenOrigin) : Behavior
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
    public var run: ScreenRun? = null
        private set
    public var context: JsonObject? = null
        private set
    private var readies = 0

    public val pushes: List<JsonObject>
        get() = delivered.mapNotNull { text -> (Json.parseToJsonElement(text) as? JsonObject)?.takeIf { "push" in it } }

    override suspend fun start(run: ScreenRun) {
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

    private suspend fun sendReady(run: ScreenRun, height: Double?) {
        readies += 1
        val message = height?.let { """{"id":$readies,"method":"ready","args":{"height":$it}}""" } ?: """{"id":$readies,"method":"ready"}"""
        run.receive(message, ScreenOrigin(true, ScreenPage.ORIGIN))?.let { replies += it }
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
