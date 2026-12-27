package com.appgrowstack.purchases.play

import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.EntitlementState
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.ServerEntitlement
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.purchases.testing.StorePurchasingConformance
import com.appgrowstack.purchases.testing.StoreRecord
import com.appgrowstack.purchases.testing.StoreScript
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayBillingPurchasingTest {
    private class FakePlayClient(
        private val sold: List<PlayProduct>,
        var owned: List<PlayPurchase> = emptyList(),
        private val answer: StoreScript.Answer = StoreScript.Answer.Cancels,
        var suspended: List<PlayPurchase> = emptyList(),
        private val ownedCode: Int = PlayBillingRules.OK,
        private val purchasesCode: Int = PlayBillingRules.OK,
        private val connectCode: Int? = null,
        private val updatedToken: String? = null,
        private val holds: Boolean = false,
        private val record: StoreRecord = StoreRecord(),
        private val boughtPlans: MutableMap<String, String> = mutableMapOf(),
    ) : PlayClient {
        override fun boughtPlan(token: String): String? = boughtPlans[token]

        override fun keepBoughtPlan(token: String, basePlan: String) {
            boughtPlans[token] = basePlan
        }

        val consumed = mutableListOf<String>()
        val acknowledged = mutableListOf<String>()
        val launched = mutableListOf<String>()
        val orders = mutableListOf<PlayOrder>()
        var messagesShown = 0
        var openApp: () -> Unit = {}
        private var delivered: (Int, List<PlayPurchase>) -> Unit = { _, _ -> }

        override fun listen(delivered: (code: Int, purchases: List<PlayPurchase>) -> Unit) {
            this.delivered = delivered
            record.onDelivery { deliver(purchase(it, acknowledged = false)) }
        }

        override suspend fun connect(): Int? = connectCode

        override suspend fun products(wanted: List<PurchaseAndroidProduct>) =
            PlayBillingRules.OK to sold.filter { product -> wanted.any { it.product == product.productId } }

        override suspend fun purchases() = purchasesCode to owned

        override suspend fun subscriptionsWithSuspended(): Pair<Int, List<PlayPurchase>> {
            val oneTime = sold.filterNot { it.subscription }.map { it.productId }
            return ownedCode to (owned + suspended).filter { purchase -> purchase.products.none { it in oneTime } }
        }

        override fun onAppOpened(opened: () -> Unit) {
            openApp = opened
        }

        override suspend fun showMessages(): String? {
            messagesShown += 1
            return updatedToken
        }

        override suspend fun launch(order: PlayOrder): PurchaseOutcome? {
            val productId = order.productId
            launched += productId
            orders += order
            record.add(StoreRecord.Event.Opened(productId))
            record.readyToAnswer()
            if (!holds) answer(order)
            return null
        }

        fun answer(order: PlayOrder = orders.last()) {
            val productId = order.productId
            when (answer) {
                is StoreScript.Answer.Buys -> {
                    val bought = purchase(answer.transaction, acknowledged = false)
                    val paysNow = order.replacement?.let { it.mode == PlayReplacementMode.CHARGE_FULL_PRICE } ?: owned.none { productId in it.products }
                    if (paysNow) record.add(StoreRecord.Event.Charged(productId))
                    val ended = order.replacement?.token
                    ended?.let { record.add(StoreRecord.Event.Replaced(it)) }
                    owned = owned.filter { it.token != ended && productId !in it.products } + bought
                    suspended = suspended.filter { it.token != ended && productId !in it.products }
                    delivered(PlayBillingRules.OK, listOf(bought))
                }
                StoreScript.Answer.Cancels -> delivered(PlayBillingRules.USER_CANCELED, emptyList())
                is StoreScript.Answer.Waits -> {
                    val waiting = purchase(answer.transaction, acknowledged = false).copy(state = PlayPurchase.PENDING)
                    owned = owned + waiting
                    delivered(PlayBillingRules.OK, listOf(waiting))
                }
                is StoreScript.Answer.Fails -> delivered(PlayBillingRules.NETWORK_ERROR, emptyList())
            }
        }

        fun deliver(vararg purchases: PlayPurchase) {
            delivered(PlayBillingRules.OK, purchases.toList())
        }

        override suspend fun consume(token: String): Int {
            consumed += token
            owned = owned.filter { it.token != token }
            return PlayBillingRules.OK
        }

        override fun acknowledge(token: String, done: () -> Unit) {
            acknowledged += token
            record.add(StoreRecord.Event.Settled(token))
            done()
        }
    }

    private companion object {
        val NOW: Instant = Instant.ofEpochSecond(1_800_000_000)

        fun purchase(transaction: StoreTransaction, acknowledged: Boolean = true) = PlayPurchase(
            listOf(transaction.productId), transaction.signed, PlayPurchase.PURCHASED, transaction.purchasedAt.toEpochMilli(), acknowledged,
        )

        fun sold(script: StoreScript): List<PlayProduct> = script.products.groupBy { it.productId }.map { (productId, plans) ->
            fun price(of: StoreScript.Product) = PlayPhase(
                of.price, of.amount * 1_000_000, of.currencyCode, if (of.plan == PurchasePlan.MONTHLY) "P1M" else "P1Y", 0, PlayPhase.INFINITE_RECURRING,
            )
            val offers = plans.mapNotNull { plan -> plan.basePlan?.let { PlayOffer(it, null, emptyList(), "token", listOf(price(plan))) } }
            PlayProduct(productId, subscription = offers.isNotEmpty(), oneTime = price(plans.first()).takeIf { offers.isEmpty() }, offers = offers)
        }
    }

    @Test
    fun itBehavesLikeEveryStore() = runTest {
        val conformance = StorePurchasingConformance(PurchaseStore.PLAY_STORE) { script ->
            val plans = script.owned.mapNotNull { bought -> bought.basePlan?.let { bought.signed to it } }.toMap().toMutableMap()
            val client = FakePlayClient(sold(script), script.owned.map(::purchase), script.answer, record = script.record, boughtPlans = plans)
            PlayBillingPurchasing(client, "install", { script.catalog }, { script.now })
        }
        assertEquals(emptyList(), conformance.violations())
    }

    @Test
    fun aConsumableIsConsumedWhenItIsFinishedAndTheOthersAreKept() = runTest {
        val seat = PurchaseCatalogPackage("seat", PurchasePlan.CONSUMABLE, android = PurchaseAndroidProduct("seat"))
        val lifetime = PurchaseCatalogPackage("lifetime", PurchasePlan.LIFETIME, android = PurchaseAndroidProduct("lifetime"))
        val catalog = PurchaseCatalog(mapOf(OfferingID.DEFAULT to listOf(lifetime), OfferingID("seats") to listOf(seat)))
        fun bought(product: String) = PlayPurchase(listOf(product), "token-$product", PlayPurchase.PURCHASED, NOW.toEpochMilli(), true)
        val client = FakePlayClient(emptyList(), listOf(bought("seat"), bought("lifetime")))
        val purchasing = PlayBillingPurchasing(client, "install", { catalog }, { NOW })
        assertEquals("lifetime", purchasing.storeEntitlement()?.productId)
        purchasing.currentTransactions().forEach { purchasing.finish(it) }
        assertEquals(listOf("token-seat"), client.consumed)
        assertEquals(listOf("lifetime"), purchasing.currentTransactions().map { it.productId })
    }

    @Test
    fun anEndedPassIsConsumedOnlyWhenTheServerSaysItEndedAndACurrentOneIsKept() = runTest {
        val entry = PurchaseCatalogPackage("pass", PurchasePlan.PASS, android = PurchaseAndroidProduct("pass_30d"), passLength = PurchasePeriod(PurchasePeriodUnit.DAY, 30))
        val catalog = PurchaseCatalog(mapOf(OfferingID.DEFAULT to listOf(entry)))
        val product = PlayProduct("pass_30d", false, PlayPhase("¥900", 900_000_000, "JPY", "", 1, PlayPhase.NON_RECURRING))
        fun bought(token: String, days: Long) =
            PlayPurchase(listOf("pass_30d"), token, PlayPurchase.PURCHASED, NOW.minus(Duration.ofDays(days)).toEpochMilli(), true)
        val client = FakePlayClient(listOf(product), listOf(bought("ended", 30), bought("current", 29)))
        val purchasing = PlayBillingPurchasing(client, "install", { catalog }, { NOW })
        val pkg = purchasing.offering(OfferingID.DEFAULT).getOrThrow().packages.single()
        assertEquals(PurchasePeriod(PurchasePeriodUnit.DAY, 30), pkg.passLength)
        purchasing.purchase(pkg)
        assertTrue(client.consumed.isEmpty())
        purchasing.serverAnswered(ServerEntitlement(true, EntitlementSource.STORE, "pass_30d", EntitlementState.ACTIVE, NOW, null, null), emptyList())
        purchasing.purchase(pkg)
        assertTrue(client.consumed.isEmpty())
        purchasing.serverAnswered(ServerEntitlement.NONE, listOf(StoreTransaction(PurchaseStore.PLAY_STORE, "pass_30d", "ended", NOW, signed = "ended")))
        purchasing.purchase(pkg)
        assertTrue(client.consumed.isEmpty())
        purchasing.serverAnswered(ServerEntitlement.NONE, emptyList())
        purchasing.purchase(pkg)
        assertEquals(listOf("ended"), client.consumed)
        assertEquals(List(4) { "pass_30d" }, client.launched)
    }

    @Test
    fun aCommitmentWithoutInstallmentsIsNotSold() = runTest {
        val entry = PurchaseCatalogPackage("12mo_commitment", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "installments"))
        val monthly = PlayPhase("¥500", 500_000_000, "JPY", "P1M", 0, PlayPhase.INFINITE_RECURRING)
        val offer = PlayOffer("installments", null, emptyList(), "token", listOf(monthly))
        assertNull(PlayBillingRules.pkg(entry, PlayProduct("premium", true, offers = listOf(offer))))
        val sold = PlayBillingRules.pkg(entry, PlayProduct("premium", true, offers = listOf(offer.copy(installments = 12))))!!
        assertEquals("12mo_commitment", sold.commitment!!.packageId)
        assertEquals("¥500", sold.commitment!!.price)
        assertEquals(12, sold.commitment!!.installments)
        val client = FakePlayClient(emptyList())
        val plain = PurchasePackage("12mo_commitment", "premium", PurchasePlan.ANNUAL, "¥500", 500_000_000, "JPY", basePlan = "annual")
        val purchasing = PlayBillingPurchasing(client, "install", { PurchaseCatalog.EMPTY }, { NOW })
        assertEquals(PurchaseOutcome.Failed(PurchaseFailure.NotAllowed), purchasing.purchase(plain))
        assertTrue(client.launched.isEmpty())
    }

    private class PlanChange(val client: FakePlayClient) {
        val catalog = PurchaseCatalog(
            mapOf(
                OfferingID.DEFAULT to listOf(
                    PurchaseCatalogPackage("yearly", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("yearly", "annual")),
                    PurchaseCatalogPackage("by_month", PurchasePlan.MONTHLY, android = PurchaseAndroidProduct("by_month", "monthly")),
                    PurchaseCatalogPackage("both_year", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("both", "annual")),
                    PurchaseCatalogPackage("both_month", PurchasePlan.MONTHLY, android = PurchaseAndroidProduct("both", "monthly")),
                ),
            ),
        )
        val purchasing = PlayBillingPurchasing(client, "install", { catalog }, { NOW })

        suspend fun buy(id: String): PurchaseOutcome =
            purchasing.purchase(purchasing.offering(OfferingID.DEFAULT).getOrThrow().packages.single { it.id == id })
    }

    private fun plans(): List<PlayProduct> {
        fun plan(id: String, period: String) =
            PlayOffer(id, null, emptyList(), "token", listOf(PlayPhase("¥1", 1_000_000, "JPY", period, 0, PlayPhase.INFINITE_RECURRING)))
        return listOf(
            PlayProduct("yearly", true, offers = listOf(plan("annual", "P1Y"))),
            PlayProduct("by_month", true, offers = listOf(plan("monthly", "P1M"))),
            PlayProduct("both", true, offers = listOf(plan("annual", "P1Y"), plan("monthly", "P1M"))),
        )
    }

    private fun subscribed(product: String, acknowledged: Boolean = true, suspended: Boolean = false) = PlayPurchase(
        listOf(product), "old", PlayPurchase.PURCHASED, NOW.toEpochMilli(), acknowledged, suspended, renews = !suspended, buyer = PlayBuyer("buyer", "profile"),
    )

    private fun buys(product: String) = StoreScript.Answer.Buys(StoreTransaction(PurchaseStore.PLAY_STORE, product, "new", NOW, signed = "new"))

    @Test
    fun aPlanChangeNeverLeavesTwoSubscriptions() = runTest {
        val changes = listOf(
            Triple("by_month", "yearly", "yearly"), Triple("yearly", "by_month", "by_month"),
            Triple("both", "both_year", "both"), Triple("both", "both_month", "both"), Triple("both", "yearly", "yearly"),
        )
        for ((from, pkg, to) in changes) {
            for (suspended in listOf(false, true)) {
                val old = subscribed(from, suspended = suspended)
                val client = FakePlayClient(plans(), listOf(old).filterNot { suspended }, buys(to), listOf(old).filter { suspended })
                val outcome = PlanChange(client).buy(pkg)
                assertTrue(outcome is PurchaseOutcome.Purchased, "$from to $pkg")
                assertEquals(listOf("new"), (client.owned + client.suspended).map { it.token }, "$from to $pkg")
                assertEquals("old", client.orders.single().replacement?.token, "$from to $pkg")
                assertEquals(PlayBuyer("buyer", "profile"), client.orders.single().buyer)
            }
        }
    }

    @Test
    fun nothingIsBoughtWhenTheOwnedSubscriptionsCannotBeRead() = runTest {
        val client = FakePlayClient(plans(), answer = buys("yearly"), ownedCode = PlayBillingRules.NETWORK_ERROR)
        assertEquals(PurchaseOutcome.Failed(PurchaseFailure.Network), PlanChange(client).buy("yearly"))
        assertTrue(client.launched.isEmpty())
    }

    @Test
    fun anUnacknowledgedSubscriptionIsAcknowledgedBeforeItIsReplaced() = runTest {
        val client = FakePlayClient(plans(), listOf(subscribed("by_month", acknowledged = false)))
        PlanChange(client).buy("yearly")
        assertEquals(listOf("old"), client.acknowledged)
    }

    @Test
    fun aFirstSubscriptionAndAProductOutsideTheCatalogReplaceNothing() = runTest {
        val other = PlayProduct("other", true)
        for (owned in listOf(emptyList(), listOf(subscribed("other")))) {
            val client = FakePlayClient(plans() + other, owned)
            PlanChange(client).buy("yearly")
            assertEquals(PlayOrder("yearly", "token", PlayBuyer("install")), client.orders.single())
        }
    }

    @Test
    fun aSubscriptionThatIsNoLongerSoldIsReplacedWhenTheAppNamesIt() = runTest {
        val retired = PlayProduct("retired", true, offers = plans().first().offers)
        for (sold in listOf(plans(), plans() + retired)) {
            val client = FakePlayClient(sold, listOf(subscribed("retired")), buys("by_month"))
            val catalog = PlanChange(client).catalog
            val purchasing = PlayBillingPurchasing(client, "install", { catalog }, { NOW }, retiredSubscriptions = setOf("retired"))
            val pkg = purchasing.offering(OfferingID.DEFAULT).getOrThrow().packages.single { it.id == "by_month" }
            assertTrue(purchasing.purchase(pkg) is PurchaseOutcome.Purchased)
            assertEquals(listOf("new"), client.owned.map { it.token })
            assertEquals(PlayReplacement("old", "retired", PlayReplacementMode.WITHOUT_PRORATION), client.orders.single().replacement)
        }
    }

    @Test
    fun purchasesThatCannotBeReadAreNotAnEmptyStore() = runTest {
        val client = FakePlayClient(plans(), purchasesCode = PlayBillingRules.NETWORK_ERROR)
        assertEquals(PurchaseFailure.Network, runCatching { PlanChange(client).purchasing.currentTransactions() }.exceptionOrNull())
        assertEquals(PurchaseFailure.Network, runCatching { PlanChange(client).purchasing.storeEntitlement() }.exceptionOrNull())
    }

    @Test
    fun aStoreThatCannotBeReachedIsNotAnEmptyStore() = runTest {
        val client = FakePlayClient(plans(), listOf(subscribed("yearly")), connectCode = PlayBillingRules.NETWORK_ERROR)
        assertEquals(PurchaseFailure.Network, runCatching { PlanChange(client).purchasing.storeEntitlement() }.exceptionOrNull())
    }

    @Test
    fun aRecoveredPaymentIsReportedAsAnUpdateAndChangesNoPurchase() = runTest {
        val client = FakePlayClient(plans(), listOf(subscribed("yearly")), updatedToken = "old")
        val purchasing = PlayBillingPurchasing(client, "install", { PlanChange(client).catalog }, { NOW }, scope = backgroundScope)
        val updates = mutableListOf<StoreTransaction>()
        backgroundScope.launch { purchasing.transactionUpdates().collect { updates += it } }
        runCurrent()
        client.openApp()
        runCurrent()
        assertEquals(1, client.messagesShown)
        assertEquals(listOf("old"), updates.map { it.signed })
        assertTrue(client.orders.isEmpty())
    }

    @Test
    fun aMessageWithoutAChangeSaysNothingAndIsNotShownDuringAPurchase() = runTest {
        val client = FakePlayClient(plans(), listOf(subscribed("yearly")), holds = true)
        val change = PlanChange(client)
        val purchasing = PlayBillingPurchasing(client, "install", { change.catalog }, { NOW }, scope = backgroundScope)
        val updates = mutableListOf<StoreTransaction>()
        backgroundScope.launch { purchasing.transactionUpdates().collect { updates += it } }
        val pkg = purchasing.offering(OfferingID.DEFAULT).getOrThrow().packages.first { it.id == "by_month" }
        client.openApp()
        runCurrent()
        assertEquals(1, client.messagesShown)
        val outcome = backgroundScope.async { purchasing.purchase(pkg) }
        runCurrent()
        client.openApp()
        runCurrent()
        assertEquals(1, client.messagesShown)
        client.answer()
        assertEquals(PurchaseOutcome.Cancelled, outcome.await())
        assertTrue(updates.isEmpty())
    }

    @Test
    fun buyingTheSamePlanAgainNeverChargesAFullPeriod() = runTest {
        for (pkg in listOf("both_year", "both_month")) {
            val client = FakePlayClient(plans(), answer = buys("both"))
            val change = PlanChange(client)
            change.buy(pkg)
            change.buy(pkg)
            assertEquals(2, client.orders.size)
            assertNull(client.orders.last().replacement, pkg)
        }
    }

    @Test
    fun aPlanThatIsNotKnownIsNeverChargedInFull() = runTest {
        val client = FakePlayClient(plans(), listOf(subscribed("both")))
        PlanChange(client).buy("both_year")
        assertEquals(PlayReplacementMode.WITHOUT_PRORATION, client.orders.single().replacement?.mode)
    }

    @Test
    fun aPurchaseOfAnotherProductDoesNotEndTheWait() = runTest {
        val client = FakePlayClient(plans(), answer = buys("yearly"), holds = true)
        val change = PlanChange(client)
        val outcome = async { change.buy("yearly") }
        runCurrent()
        client.deliver(PlayPurchase(listOf("coins"), "coins", PlayPurchase.PURCHASED, 0, acknowledged = false))
        runCurrent()
        assertTrue(outcome.isActive)
        assertEquals(listOf("coins"), client.acknowledged)
        client.answer()
        assertTrue(outcome.await() is PurchaseOutcome.Purchased)
    }

    @Test
    fun aChangeThatWaitsForThePaymentIsPending() = runTest {
        val client = FakePlayClient(plans(), listOf(subscribed("both")), answer = buys("both"), holds = true)
        val change = PlanChange(client)
        val outcome = async { change.buy("both_year") }
        runCurrent()
        client.deliver(subscribed("both").copy(updatesTo = listOf("both")))
        assertEquals(PurchaseOutcome.Pending, outcome.await())
    }

    @Test
    fun aSecondPurchaseDuringAPurchaseOpensNoScreen() = runTest {
        val client = FakePlayClient(plans(), answer = buys("yearly"), holds = true)
        val change = PlanChange(client)
        val first = async { change.buy("yearly") }
        runCurrent()
        val second = async { change.buy("yearly") }
        runCurrent()
        client.answer()
        assertTrue(first.await() is PurchaseOutcome.Purchased)
        runCurrent()
        assertEquals(1, client.launched.size)
        assertEquals(PurchaseOutcome.Cancelled, second.await())
    }

    @Test
    fun aRestoreReturnsWhatTheStoreHasEvenOutsideTheCatalog() = runTest {
        val client = FakePlayClient(plans(), listOf(subscribed("retired")))
        val restored = PlanChange(client).purchasing.restore()
        assertEquals(listOf("retired"), (restored as RestoreOutcome.Restored).transactions.map { it.productId })
    }
}
