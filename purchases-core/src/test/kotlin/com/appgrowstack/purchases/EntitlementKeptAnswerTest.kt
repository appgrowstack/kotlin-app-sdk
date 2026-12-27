package com.appgrowstack.purchases

import com.appgrowstack.purchases.testing.FakeAppEntitlement
import com.appgrowstack.purchases.testing.FakeEntitlementServer
import com.appgrowstack.purchases.testing.FakePurchasing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class EntitlementKeptAnswerTest {
    private val now = Instant.ofEpochMilli(1_800_000_000_000)
    private val old = now.minus(Duration.ofHours(1))
    private val grant = EntitlementGrant(EntitlementGrantKind.APP, "family", now.plusSeconds(60), null)
    private val premium = ServerEntitlement(true, EntitlementSource.STORE, "premium", EntitlementState.ACTIVE, now.plusSeconds(60), true, null)

    private class WaitingServer : EntitlementServer {
        val answer = CompletableDeferred<ServerEntitlement?>()

        override suspend fun read(): ServerEntitlement? = answer.await()

        override suspend fun send(asked: List<StoreTransaction>, person: String?, refreshing: List<StoreTransaction>) = EntitlementSending(answer.await())
    }

    private suspend fun TestScope.firstAnswer(record: EntitlementRecord): Entitlement? {
        val resolver = EntitlementResolver(FakePurchasing(), WaitingServer(), MemoryEntitlementStore(record), { now }, app = FakeAppEntitlement(AppEntitlement.Unavailable))
        backgroundScope.launch { resolver.foreground() }
        runCurrent()
        return resolver.ready(1.milliseconds)
    }

    @Test
    fun anAnswerThatHasNotEndedIsTheFirstAnswer() = runTest {
        assertEquals(EntitlementSource.STORE, firstAnswer(EntitlementRecord(EntitlementCache(premium, old)))?.source)
        val billing = premium.copy(state = EntitlementState.GRACE, expiresAt = old, graceUntil = now.plusSeconds(60))
        assertEquals(EntitlementState.GRACE, firstAnswer(EntitlementRecord(EntitlementCache(billing, old)))?.state)
    }

    @Test
    fun anEntitlementOfTheAppThatHasNotEndedIsTheFirstAnswer() = runTest {
        val record = EntitlementRecord(EntitlementCache(ServerEntitlement.NONE, old), app = AppEntitlementCache(grant, old))
        assertEquals(EntitlementGrantKind.APP, firstAnswer(record)?.grant?.kind)
    }

    @Test
    fun anAnswerThatHasEndedWaitsForTheServer() = runTest {
        val ended = EntitlementCache(premium.copy(expiresAt = now.minusSeconds(1)), old)
        assertNull(firstAnswer(EntitlementRecord(ended, app = AppEntitlementCache(grant.copy(until = now.minusSeconds(1)), old))))
        assertNull(firstAnswer(EntitlementRecord(EntitlementCache(ServerEntitlement.NONE, old))))
    }

    @Test
    fun theServerCorrectsTheFirstAnswer() = runTest {
        val server = WaitingServer()
        val resolver = EntitlementResolver(FakePurchasing(), server, MemoryEntitlementStore(EntitlementRecord(EntitlementCache(premium, old))), { now })
        backgroundScope.launch { resolver.foreground() }
        runCurrent()
        assertTrue(resolver.current.isPremium)
        server.answer.complete(ServerEntitlement.NONE)
        runCurrent()
        assertFalse(resolver.current.isPremium)
    }

    @Test
    fun forgettingReturnsToTheInitialAnswerAndTellsIt() = runTest {
        val changes = mutableListOf<Boolean>()
        val server = FakeEntitlementServer(premium)
        val resolver = EntitlementResolver(FakePurchasing(), server, MemoryEntitlementStore(), { now }) { changes += it.to.isPremium }
        resolver.refresh()
        resolver.forget()
        assertEquals(Entitlement.INITIAL, resolver.current)
        assertEquals(Entitlement.INITIAL, resolver.updates.value)
        assertEquals(listOf(true, false), changes)
        assertNull(resolver.ready(1.milliseconds))
        assertTrue(resolver.refresh().isPremium)
        assertTrue(resolver.ready(1.milliseconds)!!.isPremium)
    }

    @Test
    fun anEntitlementOfAnAppThatNoLongerGivesOneIsNotUsed() = runTest {
        val changes = mutableListOf<Boolean>()
        val record = EntitlementRecord(EntitlementCache(ServerEntitlement.NONE, old), app = AppEntitlementCache(grant.copy(until = null), old))
        val resolver = EntitlementResolver(FakePurchasing(), FakeEntitlementServer(), MemoryEntitlementStore(record), { now }) { changes += it.to.isPremium }
        repeat(2) { resolver.foreground() }
        assertFalse(true in changes)
    }

    private class WaitingStore(private val purchasing: FakePurchasing = FakePurchasing()) : StorePurchasing by purchasing {
        val read = CompletableDeferred<Unit>()

        override suspend fun storeEntitlement(): StoreEntitlement? {
            read.await()
            return purchasing.storeEntitlement()
        }
    }

    private class PersonServer(override var person: String?, private val waiting: WaitingServer = WaitingServer()) : EntitlementServer by waiting {
        override val latest: EntitlementCache? get() = null
        val answer get() = waiting.answer
    }

    private fun ownedBy(person: String) = MemoryEntitlementStore(EntitlementRecord(EntitlementCache(premium, old), ownership = PurchaseOwnership(person)))

    @Test
    fun theKeptAnswerOfAPersonWhoLeftWhileTheStoreWasReadIsNotTheFirstAnswer() = runTest {
        for (next in listOf(null, "per_b")) {
            val server = PersonServer("per_a")
            val purchasing = WaitingStore()
            val resolver = EntitlementResolver(purchasing, server, ownedBy("per_a"), { now })
            backgroundScope.launch { resolver.foreground() }
            runCurrent()
            server.person = next
            resolver.personChanged()
            purchasing.read.complete(Unit)
            runCurrent()
            assertFalse(resolver.current.isPremium)
        }
    }

    @Test
    fun anotherPersonDoesNotSeeThePremiumOfThePersonBeforeWhileTheServerIsAsked() = runTest {
        val server = PersonServer("per_a")
        val resolver = EntitlementResolver(FakePurchasing(), server, ownedBy("per_a").apply { record = record.copy(cache = EntitlementCache(premium, now)) }, { now })
        assertTrue(resolver.foreground().isPremium)
        server.person = "per_b"
        resolver.personChanged()
        backgroundScope.launch { resolver.foreground() }
        runCurrent()
        assertEquals(Entitlement.INITIAL, resolver.current)
        assertNull(resolver.ready(1.milliseconds))
        server.answer.complete(premium)
        runCurrent()
        assertTrue(resolver.current.isPremium)
    }

    @Test
    fun anotherPersonKeepsThePremiumOfTheStore() = runTest {
        val changes = mutableListOf<Boolean>()
        val server = PersonServer("per_a")
        val bought = FakePurchasing(storeEntitlement = StoreEntitlement("premium", now.plusSeconds(60)))
        val resolver = EntitlementResolver(bought, server, ownedBy("per_a").apply { record = record.copy(cache = EntitlementCache(premium, now)) }, { now }) { changes += it.to.isPremium }
        resolver.foreground()
        server.person = "per_b"
        resolver.personChanged()
        backgroundScope.launch { resolver.foreground() }
        runCurrent()
        assertTrue(resolver.current.isPremium)
        assertFalse(false in changes)
    }

    @Test
    fun forgettingWhileARequestRunsReturnsAtOnceAndDropsItsAnswer() = runTest {
        val changes = mutableListOf<Boolean>()
        val server = WaitingServer()
        val resolver = EntitlementResolver(FakePurchasing(), server, MemoryEntitlementStore(EntitlementRecord(EntitlementCache(premium, old))), { now }) { changes += it.to.isPremium }
        backgroundScope.launch { resolver.foreground() }
        runCurrent()
        assertTrue(resolver.current.isPremium)
        backgroundScope.launch { resolver.forget() }
        runCurrent()
        assertEquals(Entitlement.INITIAL, resolver.current)
        server.answer.complete(premium)
        runCurrent()
        assertEquals(Entitlement.INITIAL, resolver.current)
        assertEquals(listOf(true, false), changes)
        assertNull(resolver.cachedAt)
    }

    @Test
    fun forgettingDropsTheAnswerOfTheStoreAndTheNextCheck() = runTest {
        val bought = FakePurchasing(storeEntitlement = StoreEntitlement("premium", now.plusSeconds(60)))
        val resolver = EntitlementResolver(bought, FakeEntitlementServer(premium), MemoryEntitlementStore(), { now })
        resolver.refresh()
        assertTrue(resolver.storeAnswer != null && resolver.nextCheck != null)
        resolver.forget()
        assertNull(resolver.storeAnswer)
        assertNull(resolver.nextCheck)
    }
}
