package com.appgrowstack.purchases

import com.appgrowstack.purchases.testing.FakeEntitlementServer
import com.appgrowstack.purchases.testing.FakePurchasing
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ConsumablePurchaseTest {
    private var now = Instant.ofEpochMilli(1_800_000_000_000)
    private val catalog = PurchaseCatalog(
        mapOf(
            OfferingID("seats") to listOf(PurchaseCatalogPackage("seat", PurchasePlan.CONSUMABLE, "seat", PurchaseAndroidProduct("seat"))),
            OfferingID.DEFAULT to listOf(PurchaseCatalogPackage("lifetime", PurchasePlan.LIFETIME, "lifetime", PurchaseAndroidProduct("lifetime"))),
        ),
    )
    private val seat = PurchasePackage("seat", "seat", PurchasePlan.CONSUMABLE, "¥3,000", 3_000_000_000, "JPY")
    private val store = PlayLikeStore()
    private val server = FakeEntitlementServer()
    private val record = MemoryEntitlementStore()

    private fun refusing(reason: String) = object : EntitlementServer by server {
        override val latest: EntitlementCache? get() = null

        override suspend fun send(asked: List<StoreTransaction>, person: String?, refreshing: List<StoreTransaction>) =
            EntitlementSending(ServerEntitlement.NONE, rejected = (asked + refreshing).map { RejectedTransaction(it, reason) })
    }

    private class PlayLikeStore(val fake: FakePurchasing = FakePurchasing()) : StorePurchasing by fake {
        var finishes = true
        val finished = mutableListOf<String>()
        private var bought = 0

        override suspend fun purchase(pkg: PurchasePackage, option: PurchaseOption?): PurchaseOutcome {
            if (fake.transactions.any { it.productId == pkg.productId }) return PurchaseOutcome.Failed(PurchaseFailure.AlreadyOwned)
            return PurchaseOutcome.Purchased(FakePurchasing.transaction(pkg.productId, "token-${++bought}").also { fake.transactions += it })
        }

        override suspend fun finish(transaction: StoreTransaction) {
            finished += transaction.originalId
            if (finishes) fake.transactions = fake.transactions.filter { it.originalId != transaction.originalId }
        }
    }

    private fun resolver() = EntitlementResolver(store, server, record, { now }, { catalog })

    private fun sent() = server.sent.flatten().map { it.originalId }

    @Test
    fun itIsBoughtAgainAndAgainAndNeverMakesThePersonPremium() = runTest {
        val resolver = resolver()
        repeat(2) { assertIs<PurchaseOutcome.Purchased>(resolver.purchase(seat)) }
        assertEquals(listOf("token-1", "token-2"), sent())
        assertEquals(listOf("token-1", "token-2"), store.finished)
        assertFalse(resolver.current.isPremium)
        resolver.foreground()
        assertEquals(2, server.sent.size)
    }

    @Test
    fun aPurchaseThatWasNotSentIsFinishedOnlyAfterTheNextLaunchSentIt() = runTest {
        server.reachable = false
        resolver().purchase(seat)
        assertEquals(emptyList(), store.finished)
        server.reachable = true
        resolver().foreground()
        assertEquals(listOf("token-1"), store.finished)
    }

    @Test
    fun aPurchaseTheAppHasNoRecordOfIsSentAndFinished() = runTest {
        store.purchase(seat, null)
        resolver().refresh()
        assertEquals(listOf("token-1"), sent())
        assertEquals(listOf("token-1"), store.finished)
    }

    @Test
    fun aFinishThatFailedIsTriedAgainWithoutSendingAgain() = runTest {
        for (person in listOf(null, "per_a")) {
            server.person = person
            record.record = EntitlementRecord()
            server.sent.clear()
            store.finished.clear()
            store.finishes = false
            val resolver = resolver()
            resolver.purchase(seat)
            store.finishes = true
            resolver.foreground()
            assertEquals(1, server.sent.size)
            assertEquals(2, store.finished.size)
            assertIs<PurchaseOutcome.Purchased>(resolver.purchase(seat))
        }
    }

    @Test
    fun buyingAgainSendsTheOneBeforeFirstAndIsRefusedWhileItCannotBeSent() = runTest {
        server.reachable = false
        val resolver = resolver()
        resolver.purchase(seat)
        assertEquals(PurchaseOutcome.Failed(PurchaseFailure.AlreadyOwned), resolver.purchase(seat))
        server.reachable = true
        assertIs<PurchaseOutcome.Purchased>(resolver.purchase(seat))
        assertEquals(listOf("token-1", "token-2"), store.finished)
    }

    @Test
    fun aPurchaseOfASignedOutPersonIsSentForThePersonWhoSignsIn() = runTest {
        val resolver = resolver()
        resolver.purchase(seat)
        resolver.foreground()
        assertEquals(1, server.sent.size)
        server.person = "per_a"
        resolver.personChanged()
        resolver.foreground()
        assertEquals(listOf("token-1", "token-1"), sent())
        resolver.foreground()
        assertEquals(2, server.sent.size)
    }

    @Test
    fun aPurchaseWaitingForAnotherPersonIsNeitherSentNorFinished() = runTest {
        server.person = "per_a"
        server.reachable = false
        val resolver = resolver()
        resolver.purchase(seat)
        server.sent.clear()
        server.person = "per_b"
        server.reachable = true
        resolver.personChanged()
        resolver.foreground()
        assertEquals(emptyList(), sent())
        assertEquals(emptyList(), store.finished)
        server.person = "per_a"
        resolver.personChanged()
        resolver.foreground()
        assertEquals(listOf("token-1"), sent())
        assertEquals(listOf("token-1"), store.finished)
    }

    @Test
    fun aPurchaseOfAnotherPersonIsNotTakenByRestoringOrWhenTheStoreHandsItOverAgain() = runTest {
        server.person = "per_a"
        server.reachable = false
        resolver().purchase(seat)
        server.sent.clear()
        server.person = "per_b"
        server.reachable = true
        val next = resolver()
        next.record(store.currentTransactions())
        assertEquals(RestoreOutcome.NothingToRestore, next.restore())
        assertEquals(PurchaseOutcome.Failed(PurchaseFailure.AlreadyOwned), next.purchase(seat))
        assertEquals(emptyList(), sent())
        assertEquals(emptyList(), store.finished)
    }

    @Test
    fun restoringDoesNotSendAnAcceptedPurchaseThatIsLeftInTheStoreAndAsksTheServer() = runTest {
        server.person = "per_a"
        store.finishes = false
        val resolver = resolver()
        resolver.purchase(seat)
        server.person = "per_b"
        resolver.personChanged()
        resolver.foreground()
        server.sent.clear()
        val reads = server.reads
        assertEquals(RestoreOutcome.NothingToRestore, resolver.restore())
        assertEquals(emptyList(), sent())
        assertEquals(reads + 1, server.reads)
    }

    @Test
    fun aPurchaseOfASignedOutPersonIsSentEvenWhenAnotherPurchaseWasRefunded() = runTest {
        val resolver = resolver()
        val lifetime = FakePurchasing.transaction("lifetime", "life-1")
        store.fake.transactions = listOf(lifetime)
        resolver.record(listOf(lifetime))
        resolver.purchase(seat)
        store.fake.transactions = emptyList()
        resolver.foreground()
        server.person = "per_a"
        resolver.personChanged()
        resolver.foreground()
        assertEquals(2, sent().count { it == "token-1" })
    }

    @Test
    fun aPurchaseRefusedForGoodIsFinishedAndCanBeBoughtAgain() = runTest {
        for (reason in listOf("purchase_gone", "test_store")) {
            store.finished.clear()
            record.record = EntitlementRecord()
            val resolver = EntitlementResolver(store, refusing(reason), record, { now }, { catalog })
            resolver.purchase(seat)
            assertEquals(1, store.finished.size)
            assertIs<PurchaseOutcome.Purchased>(resolver.purchase(seat))
        }
    }

    @Test
    fun aRefusedPurchaseIsNotFinished() = runTest {
        val resolver = EntitlementResolver(store, refusing("bad_signature"), record, { now }, { catalog })
        resolver.purchase(seat)
        resolver.foreground()
        assertEquals(emptyList(), store.finished)
        assertTrue(record.record.unsent.isEmpty())
    }
}
