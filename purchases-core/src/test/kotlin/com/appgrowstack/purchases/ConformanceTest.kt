package com.appgrowstack.purchases

import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.purchases.testing.StorePurchasingConformance
import com.appgrowstack.purchases.testing.StoreRecord
import com.appgrowstack.purchases.testing.StoreScript
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConformanceTest {
    private enum class Fault {
        NONE, NO_TRANSACTIONS, UNSIGNED, ENDLESS_PASS, SILENT_UPDATES, NEVER_SETTLES, SETTLES_PENDING, UNLOCKS_PENDING, UNLOCKS_ENDED, IGNORES_GRACE,
        OPENS_TWICE, CHARGES_AGAIN, BUYS_A_SECOND_SUBSCRIPTION,
    }

    private class Scripted(private val script: StoreScript, private val fault: Fault, private val base: FakePurchasing = fake(script)) :
        StorePurchasing by base {
        private val buying = Mutex()

        init {
            script.record.onDelivery {
                settle(it)
                if (fault != Fault.SILENT_UPDATES) base.emit(it)
            }
        }

        private fun settle(transaction: StoreTransaction) {
            if (fault != Fault.NEVER_SETTLES) script.record.add(StoreRecord.Event.Settled(transaction.originalId))
        }

        override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
            val entered = buying.tryLock()
            if (!entered && fault != Fault.OPENS_TWICE) return PurchaseOutcome.Cancelled
            script.record.add(StoreRecord.Event.Opened(pkg.productId))
            script.record.readyToAnswer()
            val outcome = base.purchase(pkg, option)
            val answer = script.answer
            if (answer is StoreScript.Answer.Waits) {
                if (fault == Fault.UNLOCKS_PENDING) base.transactions += answer.transaction
                if (fault == Fault.SETTLES_PENDING) settle(answer.transaction)
            }
            if (outcome is PurchaseOutcome.Purchased) {
                val isOwned = base.transactions.any { it.productId == outcome.transaction.productId }
                if (!isOwned || fault == Fault.CHARGES_AGAIN) script.record.add(StoreRecord.Event.Charged(pkg.productId))
                if (script.store == PurchaseStore.PLAY_STORE && fault != Fault.BUYS_A_SECOND_SUBSCRIPTION) replaceBefore(outcome.transaction)
                base.transactions += outcome.transaction
                settle(outcome.transaction)
            }
            if (entered) buying.unlock()
            return outcome
        }

        private fun replaceBefore(bought: StoreTransaction) {
            val old = base.transactions.firstOrNull { it.productId != bought.productId || it.basePlan != bought.basePlan } ?: return
            script.record.add(StoreRecord.Event.Replaced(old.originalId))
            base.transactions -= old
        }

        override suspend fun currentTransactions(): List<StoreTransaction> = when (fault) {
            Fault.NO_TRANSACTIONS -> emptyList()
            Fault.UNSIGNED -> base.transactions.map { it.copy(originalId = "", signed = "") }
            else -> base.transactions
        }

        override suspend fun restore(): RestoreOutcome = when {
            fault == Fault.NO_TRANSACTIONS -> RestoreOutcome.Restored(emptyList())
            storeEntitlement() == null && base.transactions.all { script.catalog.owns(it.productId) } -> RestoreOutcome.NothingToRestore
            else -> RestoreOutcome.Restored(currentTransactions())
        }

        override suspend fun storeEntitlement(): StoreEntitlement? =
            if (fault == Fault.ENDLESS_PASS) {
                base.transactions.firstOrNull()?.let { StoreEntitlement(it.productId, it.expiresAt) }
            } else {
                StoreEntitlement.strongest(base.transactions.map(::misread), script.catalog, script.now)
            }

        private fun misread(read: StoreTransaction): StoreTransaction = when {
            fault == Fault.UNLOCKS_ENDED && read.expiresAt != null -> read.copy(expiresAt = null)
            fault == Fault.IGNORES_GRACE && script.catalog.passLength(read.productId) == null -> read.copy(expiresAt = read.purchasedAt.plus(Duration.ofDays(365)))
            else -> read
        }

        private companion object {
            fun fake(script: StoreScript): FakePurchasing {
                val packages = script.products.map {
                    PurchasePackage(it.packageId, it.productId, it.plan, it.price, it.amount, it.currencyCode, passLength = script.catalog.passLength(it.productId))
                }
                val outcome = when (val answer = script.answer) {
                    is StoreScript.Answer.Buys -> PurchaseOutcome.Purchased(answer.transaction)
                    StoreScript.Answer.Cancels -> PurchaseOutcome.Cancelled
                    is StoreScript.Answer.Waits -> PurchaseOutcome.Pending
                    is StoreScript.Answer.Fails -> PurchaseOutcome.Failed(answer.failure)
                }
                return FakePurchasing(
                    offerings = mapOf(OfferingID.DEFAULT to PurchaseOffering(OfferingID.DEFAULT, packages)),
                    purchaseOutcome = { _, _ -> outcome },
                    transactions = script.owned,
                )
            }
        }
    }

    private suspend fun violations(fault: Fault, store: PurchaseStore = PurchaseStore.PLAY_STORE): List<String> =
        StorePurchasingConformance(store) { Scripted(it, fault) }.violations()

    @Test
    fun theFakeStorePasses() = runTest {
        PurchaseStore.entries.forEach { assertEquals(emptyList(), violations(Fault.NONE, it)) }
    }

    @Test
    fun aBrokenStoreFails() = runTest {
        val broken = listOf(
            Fault.SILENT_UPDATES to "update_is_passed_on",
            Fault.NEVER_SETTLES to "purchase_is_settled",
            Fault.NEVER_SETTLES to "update_is_settled",
            Fault.SETTLES_PENDING to "waiting_purchase_is_not_settled",
            Fault.UNLOCKS_PENDING to "waiting_purchase_is_not_an_entitlement",
            Fault.UNLOCKS_PENDING to "waiting_purchase_is_not_a_transaction",
            Fault.IGNORES_GRACE to "payment_in_grace_is_an_entitlement",
            Fault.OPENS_TWICE to "purchases_at_the_same_time_open_one_screen",
            Fault.CHARGES_AGAIN to "same_plan_is_not_charged_again",
            Fault.BUYS_A_SECOND_SUBSCRIPTION to "another_plan_replaces_the_subscription",
        )
        broken.forEach { (fault, violation) -> assertTrue(violation in violations(fault), violation) }
        assertTrue("ended_subscription_is_not_an_entitlement" in violations(Fault.UNLOCKS_ENDED, PurchaseStore.APP_STORE))
    }

    @Test
    fun aStoreThatReturnsNoTransactionsFails() = runTest {
        val found = violations(Fault.NO_TRANSACTIONS)
        assertTrue("owned_transactions_are_returned" in found)
        assertTrue("restored_transactions_are_returned" in found)
        assertTrue("transactions_after_a_purchase_are_returned" in found)
    }

    @Test
    fun aStoreThatReturnsEmptyTransactionsFails() = runTest {
        val found = violations(Fault.UNSIGNED)
        assertTrue("owned_transactions_carry_the_original_id" in found)
        assertTrue("owned_transactions_carry_the_signed_value" in found)
    }

    @Test
    fun aStoreThatMakesAPassEndlessFails() = runTest {
        val found = violations(Fault.ENDLESS_PASS)
        assertTrue("pass_ends_after_its_length" in found)
        assertTrue("pass_without_a_length_is_not_an_entitlement" in found)
        assertTrue("product_outside_the_catalog_is_not_an_entitlement" in found)
    }
}
