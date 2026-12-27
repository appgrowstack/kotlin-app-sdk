package com.appgrowstack.purchases

import com.appgrowstack.purchases.testing.FakeEntitlementServer
import com.appgrowstack.purchases.testing.FakePurchasing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EntitlementStoreReadTest {
    private var now = Instant.ofEpochMilli(1_800_000_000_000)
    private val catalog = PurchaseCatalog(
        mapOf(OfferingID.DEFAULT to listOf(PurchaseCatalogPackage("yearly", PurchasePlan.ANNUAL, android = PurchaseAndroidProduct("premium", "annual")))),
    )
    private val pkg = PurchasePackage("yearly", "premium", PurchasePlan.ANNUAL, "¥6,000", 6_000_000_000, "JPY", basePlan = "annual")
    private val owned = StoreEntitlement("premium", null, "annual")

    private fun resolver(purchasing: StorePurchasing, server: EntitlementServer = FakeEntitlementServer(reachable = false), store: EntitlementStore = MemoryEntitlementStore()) =
        EntitlementResolver(purchasing, server, store, { now }, { catalog })

    private class SlowServer : EntitlementServer {
        val sending = CompletableDeferred<EntitlementSending>()

        override suspend fun read(): ServerEntitlement = ServerEntitlement.NONE

        override suspend fun send(asked: List<StoreTransaction>, person: String?, refreshing: List<StoreTransaction>): EntitlementSending = sending.await()
    }

    private class Buying(scope: CoroutineScope, val server: SlowServer, val resolver: EntitlementResolver, pkg: PurchasePackage) {
        val outcome = scope.async { resolver.purchase(pkg) }
    }

    private suspend fun TestScope.buy(cached: ServerEntitlement? = null, starts: Boolean = true): Buying {
        val purchasing = FakePurchasing()
        purchasing.purchaseOutcome = { _, _ ->
            purchasing.storeEntitlement = owned
            PurchaseOutcome.Purchased(FakePurchasing.transaction("premium"))
        }
        val server = SlowServer()
        val resolver = resolver(purchasing, server, MemoryEntitlementStore(EntitlementRecord(cached?.let { EntitlementCache(it, now) })))
        if (starts) resolver.start(backgroundScope)
        runCurrent()
        assertFalse(resolver.current.isPremium)
        return Buying(backgroundScope, server, resolver, pkg).also { runCurrent() }
    }

    @Test
    fun aStoreThatCannotBeReadKeepsTheAnswerBefore() = runTest {
        val purchasing = FakePurchasing(storeEntitlement = owned)
        val resolver = resolver(purchasing)
        assertTrue(resolver.foreground().isPremium)
        purchasing.readFailure = PurchaseFailure.Network
        assertTrue(resolver.foreground().isPremium)
        assertTrue(resolver.refresh(force = true).isPremium)
    }

    @Test
    fun aStoreThatCannotBeReadAfterARestartKeepsTheAnswerBefore() = runTest {
        val directory = Files.createTempDirectory("store-read").toFile()
        resolver(FakePurchasing(storeEntitlement = owned), store = FileEntitlementStore(directory)).foreground()
        val restarted = resolver(FakePurchasing(readFailure = PurchaseFailure.Network), store = FileEntitlementStore(directory))
        assertTrue(restarted.foreground().isPremium)
        directory.deleteRecursively()
    }

    @Test
    fun aStoreThatWasReadAndHasNoPurchaseEndsPremium() = runTest {
        val purchasing = FakePurchasing(storeEntitlement = owned)
        val resolver = resolver(purchasing)
        resolver.foreground()
        purchasing.storeEntitlement = null
        assertFalse(resolver.foreground().isPremium)
        purchasing.readFailure = PurchaseFailure.Network
        assertFalse(resolver.foreground().isPremium)
    }

    @Test
    fun aKeptAnswerThatHasEndedIsNotPremium() = runTest {
        val store = MemoryEntitlementStore(EntitlementRecord(storeRead = StoreRead(owned.copy(expiresAt = now.minusSeconds(1)), now.minusSeconds(60))))
        assertFalse(resolver(FakePurchasing(readFailure = PurchaseFailure.Network), store = store).foreground().isPremium)
    }

    @Test
    fun aServerThatSaysThePurchaseEndedIsBelievedWhenTheStoreCannotBeRead() = runTest {
        for (state in listOf(EntitlementState.REVOKED, EntitlementState.EXPIRED)) {
            val purchasing = FakePurchasing(storeEntitlement = owned)
            val server = FakeEntitlementServer()
            val resolver = resolver(purchasing, server)
            assertTrue(resolver.foreground().isPremium)
            purchasing.readFailure = PurchaseFailure.StoreUnavailable
            now = now.plusSeconds(3600)
            assertTrue(resolver.foreground().isPremium)
            now = now.plusSeconds(3600)
            server.answer = ServerEntitlement(false, EntitlementSource.STORE, "premium", state, null, false, null)
            assertEquals(state, resolver.foreground().state)
        }
    }

    @Test
    fun aPurchaseIsPremiumWhenTheStoreCannotBeReadAfterIt() = runTest {
        val store = MemoryEntitlementStore()
        val purchasing = FakePurchasing(purchaseOutcome = { _, _ -> PurchaseOutcome.Purchased(FakePurchasing.transaction("premium", basePlan = "annual")) })
        val resolver = resolver(purchasing, FakeEntitlementServer(), store)
        resolver.foreground()
        purchasing.readFailure = PurchaseFailure.Network
        resolver.purchase(pkg)
        assertTrue(resolver.current.isPremium)
        assertEquals(PurchasePlan.ANNUAL, resolver.current.plan)
        assertTrue(resolver.foreground().isPremium)
    }

    @Test
    fun aPurchaseReadByTheForegroundFirstIsReportedBeforeItIsSent() = runTest {
        val purchasing = FakePurchasing()
        val server = SlowServer()
        val resolver = resolver(purchasing, server)
        resolver.start(backgroundScope)
        runCurrent()
        val bought = FakePurchasing.transaction("premium")
        purchasing.purchaseOutcome = { _, _ ->
            purchasing.storeEntitlement = owned
            purchasing.transactions = listOf(bought)
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { resolver.foreground() }
            PurchaseOutcome.Purchased(bought)
        }
        val outcome = backgroundScope.async { resolver.purchase(pkg) }
        runCurrent()
        assertTrue(resolver.current.isPremium)
        assertTrue(outcome.isCompleted)
    }

    @Test
    fun aPurchaseIsPremiumBeforeItIsSent() = runTest {
        val buying = buy()
        assertTrue(buying.resolver.current.isPremium)
        assertTrue(buying.outcome.isCompleted)
        buying.server.sending.complete(EntitlementSending(ServerEntitlement(true, EntitlementSource.STORE, "premium", EntitlementState.ACTIVE, null, true, null)))
        runCurrent()
        assertEquals(EntitlementSource.STORE, buying.resolver.current.source)
    }

    @Test
    fun aPurchaseAfterARefundWaitsForTheServer() = runTest {
        val buying = buy(ServerEntitlement(false, EntitlementSource.STORE, "premium", EntitlementState.REVOKED, null, false, null))
        assertFalse(buying.resolver.current.isPremium)
        assertFalse(buying.outcome.isCompleted)
        buying.server.sending.complete(EntitlementSending(ServerEntitlement(true, EntitlementSource.STORE, "premium", EntitlementState.ACTIVE, null, true, null)))
        assertTrue(buying.outcome.await() is PurchaseOutcome.Purchased)
        assertTrue(buying.resolver.current.isPremium)
    }

    @Test
    fun aPurchaseWithoutAStartedResolverIsReportedAfterItIsSent() = runTest {
        val buying = buy(starts = false)
        assertTrue(buying.resolver.current.isPremium)
        assertFalse(buying.outcome.isCompleted)
        buying.server.sending.complete(EntitlementSending(null))
        assertTrue(buying.outcome.await() is PurchaseOutcome.Purchased)
    }
}
