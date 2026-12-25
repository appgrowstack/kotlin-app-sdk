package com.appgrowstack.purchases

import com.appgrowstack.purchases.testing.FakeAppEntitlement
import com.appgrowstack.purchases.testing.FakeEntitlementServer
import com.appgrowstack.purchases.testing.FakePurchasing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EntitlementLifetimeTest {
    private val start = Instant.ofEpochSecond(1_800_000_000)
    private val day = Duration.ofDays(1)
    private val week = Duration.ofDays(7)
    private val tomorrow = start.plus(day)
    private var now = start
    private val catalog = PurchaseCatalog(
        mapOf(
            OfferingID.DEFAULT to listOf(
                PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, "annual"),
                PurchaseCatalogPackage("pass", PurchasePlan.PASS, "pass"),
            ),
        ),
    )
    private val purchasing = FakePurchasing()
    private val server = FakeEntitlementServer(reachable = false)
    private val store = MemoryEntitlementStore()
    private val app = FakeAppEntitlement()

    private fun resolver(grace: Duration = Duration.ZERO) =
        EntitlementResolver(purchasing, server, store, { now }, { catalog }, app = app, grace = grace)

    private fun answers(active: Boolean, state: EntitlementState, product: String? = "annual", expires: Instant? = tomorrow) {
        server.answer = ServerEntitlement(active, EntitlementSource.STORE.takeIf { active }, product, state, expires, null, null)
        server.reachable = true
    }

    @Test
    fun theLastServerAnswerLastsForTheGraceWhenNothingCanBeRead() = runTest {
        val resolver = resolver(week)
        answers(true, EntitlementState.ACTIVE)
        resolver.refresh()
        server.reachable = false
        now = tomorrow.plus(week).minusSeconds(1)
        val late = resolver.refresh()
        assertTrue(late.isPremium)
        assertEquals(EntitlementState.GRACE, late.state)
        assertEquals(tomorrow, late.expiresAt)
        now = tomorrow.plus(week)
        assertFalse(resolver.refresh().isPremium)
    }

    @Test
    fun withoutAGraceItEndsAfterTheWaitForTheRenewal() = runTest {
        val resolver = resolver()
        answers(true, EntitlementState.ACTIVE)
        resolver.refresh()
        server.reachable = false
        now = tomorrow.plusSeconds(29)
        assertEquals(EntitlementState.ACTIVE, resolver.refresh().state)
        now = tomorrow.plusSeconds(30)
        assertFalse(resolver.refresh().isPremium)
    }

    @Test
    fun anAnswerThatItEndedIsBelievedDuringTheGrace() = runTest {
        val resolver = resolver(week)
        purchasing.storeEntitlement = StoreEntitlement("annual", tomorrow)
        resolver.refresh()
        purchasing.storeEntitlement = null
        answers(false, EntitlementState.EXPIRED)
        now = tomorrow.plus(day)
        assertEquals(EntitlementState.EXPIRED, resolver.refresh().state)
        assertFalse(resolver.current.isPremium)
    }

    @Test
    fun theLastStoreAnswerLastsForTheGraceButNotAfterItWasTakenBack() = runTest {
        val resolver = resolver(week)
        purchasing.storeEntitlement = StoreEntitlement("annual", tomorrow)
        assertEquals(EntitlementState.ACTIVE, resolver.refresh().state)
        purchasing.storeEntitlement = null
        now = tomorrow.plus(day)
        val late = resolver.refresh()
        assertTrue(late.isPremium)
        assertEquals(EntitlementSource.LOCAL, late.source)
        now = start
        assertFalse(resolver.refresh().isPremium)
        now = tomorrow.plus(day)
        assertFalse(resolver.refresh().isPremium)
    }

    @Test
    fun aStoreAnswerPastItsExpiryIsNotPremium() = runTest {
        purchasing.storeEntitlement = StoreEntitlement("annual", start)
        assertFalse(resolver().refresh().isPremium)
    }

    @Test
    fun thePassEndsFromThePurchaseTimeAndAnUnknownLengthIsUnknown() {
        val known = PurchaseCatalog(
            mapOf(OfferingID.DEFAULT to listOf(PurchaseCatalogPackage("pass", PurchasePlan.PASS, "pass", passLength = PurchasePeriod(PurchasePeriodUnit.DAY, 30)))),
        )
        assertEquals(PurchaseEnd.At(start.plus(Duration.ofDays(30))), known.end("pass", purchasedAt = start, expiresAt = null))
        assertEquals(PurchaseEnd.Unknown, known.end("pass", purchasedAt = null, expiresAt = null))
        assertEquals(PurchaseEnd.Unknown, catalog.end("pass", purchasedAt = start, expiresAt = null))
        assertEquals(PurchaseEnd.Never, catalog.end("annual", purchasedAt = start, expiresAt = null))
        assertEquals(PurchaseEnd.At(start), catalog.end("pass", purchasedAt = start, expiresAt = start))
    }

    @Test
    fun monthsAndWeeksAreCountedOnTheCalendar() {
        val january = Instant.ofEpochSecond(1_801_353_600)
        assertEquals(Instant.ofEpochSecond(1_803_772_800), PurchasePeriod(PurchasePeriodUnit.MONTH, 1).end(january))
        assertEquals(start.plus(Duration.ofDays(14)), PurchasePeriod(PurchasePeriodUnit.WEEK, 2).end(start))
    }

    @Test
    fun aPassWithNoEndFromTheServerIsNotPremiumAndTheStoreDecides() = runTest {
        val resolver = resolver(week)
        answers(true, EntitlementState.ACTIVE, "pass", null)
        assertEquals(EntitlementState.NONE, resolver.refresh().state)
        assertFalse(resolver.current.isPremium)
        purchasing.storeEntitlement = StoreEntitlement("pass", tomorrow)
        val known = resolver.refresh()
        assertTrue(known.isPremium)
        assertEquals(tomorrow, known.expiresAt)
        purchasing.storeEntitlement = null
        server.reachable = false
        now = tomorrow
        assertFalse(resolver.refresh().isPremium)
    }

    @Test
    fun theAppGrantIsUsedOnlyWhenNothingElseIsPremium() = runTest {
        val resolver = resolver()
        app.answer = AppEntitlement.Granted("family", tomorrow)
        val granted = resolver.refresh()
        assertEquals(EntitlementSource.GRANT, granted.source)
        assertEquals(EntitlementGrant(EntitlementGrantKind.APP, "family", tomorrow, null), granted.grant)
        resolver.refresh()
        assertEquals(1, app.reads)
        answers(true, EntitlementState.ACTIVE)
        assertEquals(EntitlementSource.STORE, resolver.refresh(force = true).source)
        assertEquals(1, app.reads)
    }

    @Test
    fun theLastAppGrantIsKeptWhileTheAppCannotReadItAndUntilItEnds() = runTest {
        val resolver = resolver()
        app.answer = AppEntitlement.Granted("family", tomorrow)
        resolver.refresh()
        app.answer = AppEntitlement.Unavailable
        assertTrue(resolver.refresh(force = true).isPremium)
        now = tomorrow
        assertFalse(resolver.refresh(force = true).isPremium)
        app.answer = AppEntitlement.Granted("family", null)
        assertTrue(resolver.refresh(force = true).isPremium)
        app.answer = AppEntitlement.None
        assertFalse(resolver.refresh(force = true).isPremium)
    }

    @Test
    fun aChangedPersonLosesTheKeptAnswersButNotWhatWasNotSent() = runTest {
        val resolver = resolver()
        app.answer = AppEntitlement.Granted("family", null)
        assertTrue(resolver.refresh().isPremium)
        val unsent = FakePurchasing.transaction("annual")
        store.record = store.record.copy(unsent = listOf(unsent))
        app.answer = AppEntitlement.Unavailable
        resolver.personChanged()
        assertFalse(resolver.refresh().isPremium)
        assertNull(store.record.app)
        assertEquals(listOf(unsent), store.record.unsent)
    }

    @Test
    fun thePurchasesOfTheStoreAreSentAgainForTheNextPerson() = runTest {
        val resolver = resolver()
        val bought = FakePurchasing.transaction("annual")
        purchasing.transactions = listOf(bought)
        answers(true, EntitlementState.ACTIVE)
        resolver.foreground()
        resolver.foreground()
        assertEquals(1, server.sent.size)
        resolver.personChanged()
        assertEquals(EntitlementSource.STORE, resolver.foreground().source)
        assertEquals(listOf(listOf(bought), listOf(bought)), server.sent)
    }

    @Test
    fun aStartedResolverReadsAgainByItself() = runTest {
        val resolver = resolver()
        answers(true, EntitlementState.ACTIVE)
        resolver.start(backgroundScope)
        assertTrue(resolver.updates.first { it.isPremium }.isPremium)
        answers(false, EntitlementState.NONE, product = null, expires = null)
        resolver.personChanged()
        assertFalse(resolver.updates.first { !it.isPremium }.isPremium)
    }

    @Test
    fun aPassWithoutAnEndFromTheStoreIsNotPremium() = runTest {
        purchasing.storeEntitlement = StoreEntitlement("pass", null)
        assertFalse(resolver().refresh().isPremium)
    }

    @Test
    fun theFileKeepsTheLastStoreAnswerAndTheAppGrant() {
        val directory = Files.createTempDirectory("entitlement").toFile()
        val last = StoreEntitlement("annual", tomorrow, "base")
        val grant = AppEntitlementCache(EntitlementGrant(EntitlementGrantKind.APP, "family", tomorrow, null), start)
        FileEntitlementStore(directory).record = EntitlementRecord(lastStore = last, app = grant)
        assertEquals(last, FileEntitlementStore(directory).record.lastStore)
        assertEquals(grant, FileEntitlementStore(directory).record.app)
        directory.deleteRecursively()
    }
}
