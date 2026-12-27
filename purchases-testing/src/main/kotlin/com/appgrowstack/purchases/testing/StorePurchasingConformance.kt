package com.appgrowstack.purchases.testing

import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseAndroidProduct
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseCatalogPackage
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.purchases.StoreTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

public class StoreRecord {
    public sealed interface Event {
        public data class Opened(val productId: String) : Event
        public data class Charged(val productId: String) : Event
        public data class Settled(val originalId: String) : Event
        public data class Replaced(val originalId: String) : Event
    }

    private val added = CopyOnWriteArrayList<Event>()
    private var delivery: (StoreTransaction) -> Unit = {}
    private val answering = CompletableDeferred<Unit>()
    private var isHeld = false

    public val events: List<Event> get() = added.toList()

    public fun add(event: Event) {
        added += event
    }

    public fun onDelivery(deliver: (StoreTransaction) -> Unit) {
        delivery = deliver
    }

    public suspend fun readyToAnswer() {
        if (isHeld) answering.await()
    }

    internal fun deliver(transaction: StoreTransaction): Unit = delivery(transaction)

    internal fun hold() {
        isHeld = true
    }

    internal fun release() {
        answering.complete(Unit)
    }

    internal val opened: Int get() = added.count { it is Event.Opened }
    internal val charged: Int get() = added.count { it is Event.Charged }
    internal fun settled(transaction: StoreTransaction): Boolean = Event.Settled(transaction.originalId) in added
}

public class StoreScript(
    public val store: PurchaseStore,
    public val catalog: PurchaseCatalog,
    public val now: Instant,
    public val owned: List<StoreTransaction>,
    public val answer: Answer,
    public val record: StoreRecord = StoreRecord(),
) {
    public sealed interface Answer {
        public data class Buys(val transaction: StoreTransaction) : Answer
        public data object Cancels : Answer
        public data class Waits(val transaction: StoreTransaction) : Answer
        public data class Fails(val failure: PurchaseFailure) : Answer
    }

    public data class Product(
        val packageId: String,
        val productId: String,
        val basePlan: String?,
        val plan: PurchasePlan,
        val price: String,
        val amount: Long,
        val currencyCode: String,
    )

    public val products: List<Product>
        get() = catalog.packages(OfferingID.DEFAULT).orEmpty().mapIndexedNotNull { index, entry ->
            val productId = if (store == PurchaseStore.APP_STORE) entry.ios else entry.android?.product
            val amount = (index + 1) * 1000L
            productId?.let {
                Product(entry.id, it, entry.android?.basePlan.takeIf { store == PurchaseStore.PLAY_STORE }, entry.plan, "¥$amount", amount, "JPY")
            }
        }

    public val purchased: StoreTransaction? get() = (answer as? Answer.Buys)?.transaction
}

public class StorePurchasingConformance(
    private val store: PurchaseStore,
    private val make: (StoreScript) -> StorePurchasing,
) {
    private val annual = if (store == PurchaseStore.APP_STORE) "app_annual" else "app_premium"

    public suspend fun violations(): List<String> =
        offerings() + nothingOwned() + owned() + purchases() + passes() + consumables() + productsOutsideTheCatalog() +
            updates() + settling() + pending() + lapsed() + grace() + buyingAtTheSameTime() + buyingTheSamePlanAgain() + changingThePlan()

    private fun transaction(
        productId: String,
        id: String,
        boughtDaysAgo: Long = 1,
        renews: Boolean = true,
        endsInDays: Long = 300,
        basePlan: String? = null,
    ): StoreTransaction = StoreTransaction(
        store = store,
        productId = productId,
        originalId = id,
        purchasedAt = NOW.minus(Duration.ofDays(boughtDaysAgo)),
        expiresAt = if (renews && store == PurchaseStore.APP_STORE) NOW.plus(Duration.ofDays(endsInDays)) else null,
        environment = null,
        signed = if (store == PurchaseStore.APP_STORE) "signed.$id" else id,
        basePlan = basePlan,
    )

    private fun purchasing(
        owned: List<StoreTransaction> = emptyList(),
        answer: StoreScript.Answer = StoreScript.Answer.Cancels,
        catalog: PurchaseCatalog = KNOWN_PASS,
        record: StoreRecord = StoreRecord(),
    ): StorePurchasing = make(StoreScript(store, catalog, NOW, owned, answer, record))

    private fun check(holds: Boolean, name: String): List<String> = if (holds) emptyList() else listOf(name)

    private suspend fun offerings(): List<String> {
        val purchasing = purchasing()
        val offering = purchasing.offering(OfferingID.DEFAULT).getOrNull() ?: return listOf("offering_is_read")
        val entries = CATALOG.packages(OfferingID.DEFAULT).orEmpty()
        val productIds = entries.map { if (store == PurchaseStore.APP_STORE) it.ios else it.android?.product }
        return check(offering.packages.map { it.id } == entries.map { it.id }, "offering_keeps_the_catalog_order") +
            check(offering.packages.map { it.plan } == entries.map { it.plan }, "offering_carries_the_plans") +
            check(offering.packages.map { it.productId } == productIds, "offering_carries_the_products") +
            check(offering.packages.all { it.price.isNotEmpty() }, "offering_carries_the_prices") +
            check(offering.pkg("pass_30d")?.passLength == PASS_LENGTH, "offering_carries_the_pass_length") +
            check(purchasing.offering(OfferingID("not_there")).exceptionOrNull() == PurchaseFailure.ProductNotFound, "unknown_offering_is_not_found")
    }

    private suspend fun nothingOwned(): List<String> {
        val purchasing = purchasing()
        return check(purchasing.currentTransactions().isEmpty(), "nothing_owned_has_no_transactions") +
            check(purchasing.storeEntitlement() == null, "nothing_owned_has_no_entitlement") +
            check(purchasing.restore() == RestoreOutcome.NothingToRestore, "nothing_owned_has_nothing_to_restore")
    }

    private suspend fun owned(): List<String> {
        val bought = transaction(annual, "owned-1")
        val purchasing = purchasing(listOf(bought))
        val restored = purchasing.restore()
        return carries(purchasing.currentTransactions(), bought, "owned_transactions") +
            check(purchasing.storeEntitlement()?.productId == annual, "owned_product_is_the_entitlement") +
            if (restored is RestoreOutcome.Restored) carries(restored.transactions, bought, "restored_transactions") else listOf("owned_product_is_restored")
    }

    private fun carries(transactions: List<StoreTransaction>, bought: StoreTransaction, name: String): List<String> {
        val found = transactions.firstOrNull { it.productId == bought.productId } ?: return listOf("${name}_are_returned")
        return check(found.originalId == bought.originalId, "${name}_carry_the_original_id") +
            check(found.signed == bought.signed, "${name}_carry_the_signed_value") +
            check(found.purchasedAt == bought.purchasedAt, "${name}_carry_the_purchase_time") +
            check(found.store == store, "${name}_carry_the_store")
    }

    private suspend fun purchases(): List<String> {
        val bought = transaction(annual, "bought-1", boughtDaysAgo = 0)
        val buying = purchasing(answer = StoreScript.Answer.Buys(bought))
        val outcome = buy(buying)
        val returned = if (outcome is PurchaseOutcome.Purchased) {
            carries(listOf(outcome.transaction), bought, "purchased_transaction")
        } else {
            listOf("purchase_returns_the_transaction")
        }
        val failed = PurchaseOutcome.Failed(PurchaseFailure.Network)
        return returned +
            carries(buying.currentTransactions(), bought, "transactions_after_a_purchase") +
            check(buying.storeEntitlement()?.productId == annual, "purchase_is_the_entitlement") +
            check(buy(purchasing(answer = StoreScript.Answer.Cancels)) == PurchaseOutcome.Cancelled, "cancelled_purchase_is_cancelled") +
            check(buy(purchasing(answer = StoreScript.Answer.Waits(bought))) == PurchaseOutcome.Pending, "waiting_purchase_is_pending") +
            check(buy(purchasing(answer = StoreScript.Answer.Fails(PurchaseFailure.Network))) == failed, "failed_purchase_keeps_the_reason")
    }

    private suspend fun buy(purchasing: StorePurchasing): PurchaseOutcome? =
        purchasing.offering(OfferingID.DEFAULT).getOrNull()?.pkg("\$rc_annual")?.let { purchasing.purchase(it) }

    private suspend fun passes(): List<String> {
        val current = transaction("app_pass_30d", "pass-1", boughtDaysAgo = 10, renews = false)
        val ended = transaction("app_pass_30d", "pass-2", boughtDaysAgo = 31, renews = false)
        val both = purchasing(listOf(ended, transaction(annual, "owned-2")))
        return check(purchasing(listOf(current)).storeEntitlement()?.expiresAt == PASS_LENGTH.end(current.purchasedAt), "pass_ends_after_its_length") +
            check(purchasing(listOf(ended)).storeEntitlement() == null, "ended_pass_is_not_an_entitlement") +
            check(purchasing(listOf(ended)).restore() == RestoreOutcome.NothingToRestore, "ended_pass_is_not_restored") +
            check(purchasing(listOf(current), catalog = CATALOG).storeEntitlement() == null, "pass_without_a_length_is_not_an_entitlement") +
            check(both.storeEntitlement()?.productId == annual, "ended_pass_does_not_hide_a_subscription")
    }

    private suspend fun consumables(): List<String> {
        val seats = purchasing(listOf(transaction("app_seat", "seat-1", renews = false)), catalog = SEATS)
        return check(seats.storeEntitlement() == null, "consumable_is_not_an_entitlement")
    }

    private suspend fun productsOutsideTheCatalog(): List<String> {
        val bought = transaction("another_product", "other-1")
        val other = purchasing(listOf(bought))
        return check(other.storeEntitlement() == null, "product_outside_the_catalog_is_not_an_entitlement") +
            check(
                (other.restore() as? RestoreOutcome.Restored)?.transactions?.map { it.originalId } == listOf(bought.originalId),
                "product_outside_the_catalog_is_left_to_the_server",
            )
    }

    private suspend fun updates(): List<String> = coroutineScope {
        val record = StoreRecord()
        val purchasing = purchasing(record = record)
        val renewed = transaction(annual, "renewed-1", boughtDaysAgo = 0)
        val update = async(start = CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(1000) { purchasing.transactionUpdates().firstOrNull() } }
        record.deliver(renewed)
        val found = update.await() ?: return@coroutineScope listOf("update_is_passed_on")
        carries(listOf(found), renewed, "update") + check(record.settled(renewed), "update_is_settled")
    }

    private suspend fun settling(): List<String> {
        val record = StoreRecord()
        val bought = transaction(annual, "bought-2", boughtDaysAgo = 0)
        buy(purchasing(answer = StoreScript.Answer.Buys(bought), record = record))
        return check(record.settled(bought), "purchase_is_settled")
    }

    private suspend fun pending(): List<String> {
        val record = StoreRecord()
        val waiting = transaction(annual, "waiting-1", boughtDaysAgo = 0)
        val purchasing = purchasing(answer = StoreScript.Answer.Waits(waiting), record = record)
        buy(purchasing)
        return check(purchasing.storeEntitlement() == null, "waiting_purchase_is_not_an_entitlement") +
            check(purchasing.currentTransactions().isEmpty(), "waiting_purchase_is_not_a_transaction") +
            check(!record.settled(waiting), "waiting_purchase_is_not_settled")
    }

    private suspend fun lapsed(): List<String> {
        if (store != PurchaseStore.APP_STORE) return emptyList()
        val ended = purchasing(listOf(transaction(annual, "ended-1", boughtDaysAgo = 366, endsInDays = -1)))
        return check(ended.storeEntitlement() == null, "ended_subscription_is_not_an_entitlement")
    }

    private suspend fun grace(): List<String> {
        if (store != PurchaseStore.PLAY_STORE) return emptyList()
        val late = purchasing(listOf(transaction(annual, "late-1", boughtDaysAgo = 370)))
        return check(late.storeEntitlement()?.productId == annual, "payment_in_grace_is_an_entitlement")
    }

    private suspend fun buyingAtTheSameTime(): List<String> = coroutineScope {
        val record = StoreRecord().apply { hold() }
        val buying = purchasing(answer = StoreScript.Answer.Buys(transaction(annual, "bought-3", boughtDaysAgo = 0)), record = record)
        val purchases = List(2) { async { buy(buying) } }
        withTimeoutOrNull(100) { while (record.opened < 2) delay(2) }
        record.release()
        purchases.awaitAll()
        check(record.opened == 1, "purchases_at_the_same_time_open_one_screen")
    }

    private suspend fun buyingTheSamePlanAgain(): List<String> {
        val charged = listOf("annual", null).sumOf { basePlan ->
            val record = StoreRecord()
            val owned = transaction(annual, "owned-3", basePlan = basePlan)
            val bought = transaction(annual, "bought-4", boughtDaysAgo = 0, basePlan = basePlan)
            buy(purchasing(listOf(owned), StoreScript.Answer.Buys(bought), TWO_PLANS, record))
            record.charged
        }
        return check(charged == 0, "same_plan_is_not_charged_again")
    }

    private suspend fun changingThePlan(): List<String> {
        if (store != PurchaseStore.PLAY_STORE) return emptyList()
        val replaced = listOf(TWO_PLANS to "app_premium", KNOWN_PASS to "app_premium_monthly").all { (catalog, product) ->
            val record = StoreRecord()
            val owned = transaction(product, "monthly-1", basePlan = "monthly")
            val bought = transaction(annual, "annual-1", boughtDaysAgo = 0, basePlan = "annual")
            val buying = purchasing(listOf(owned), StoreScript.Answer.Buys(bought), catalog, record)
            buy(buying)
            StoreRecord.Event.Replaced("monthly-1") in record.events && buying.currentTransactions().map { it.originalId } == listOf("annual-1")
        }
        return check(replaced, "another_plan_replaces_the_subscription")
    }

    private companion object {
        val NOW: Instant = Instant.ofEpochSecond(1_800_000_000)
        val PASS_LENGTH = PurchasePeriod(PurchasePeriodUnit.DAY, 30)
        val CATALOG = catalog(passLength = null)
        val KNOWN_PASS = catalog(PASS_LENGTH)
        val TWO_PLANS = PurchaseCatalog(
            mapOf(
                OfferingID.DEFAULT to listOf(
                    PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, "app_annual", PurchaseAndroidProduct("app_premium", "annual")),
                    PurchaseCatalogPackage("\$rc_monthly", PurchasePlan.MONTHLY, "app_monthly", PurchaseAndroidProduct("app_premium", "monthly")),
                ),
            ),
            entitlement = "premium",
        )

        val SEATS = PurchaseCatalog(
            mapOf(OfferingID.DEFAULT to listOf(PurchaseCatalogPackage("seat", PurchasePlan.CONSUMABLE, "app_seat", PurchaseAndroidProduct("app_seat")))),
            entitlement = "premium",
        )

        fun catalog(passLength: PurchasePeriod?) = PurchaseCatalog(
            mapOf(
                OfferingID.DEFAULT to listOf(
                    PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, "app_annual", PurchaseAndroidProduct("app_premium", "annual")),
                    PurchaseCatalogPackage("\$rc_monthly", PurchasePlan.MONTHLY, "app_monthly", PurchaseAndroidProduct("app_premium_monthly", "monthly")),
                    PurchaseCatalogPackage("pass_30d", PurchasePlan.PASS, "app_pass_30d", PurchaseAndroidProduct("app_pass_30d"), passLength),
                ),
            ),
            entitlement = "premium",
        )
    }
}
