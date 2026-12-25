package com.appgrowstack.purchases

import com.appgrowstack.purchases.testing.FakeEntitlementServer
import com.appgrowstack.purchases.testing.FakePurchasing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class EntitlementResolverTest {
    private var now = Instant.ofEpochMilli(1_800_000_000_000)
    private val catalog = PurchaseCatalog(
        mapOf(
            OfferingID.DEFAULT to listOf(
                PurchaseCatalogPackage("\$rc_annual", PurchasePlan.ANNUAL, "app_premium_annual", PurchaseAndroidProduct("premium", "annual")),
                PurchaseCatalogPackage("\$rc_monthly", PurchasePlan.MONTHLY, "app_premium_monthly", PurchaseAndroidProduct("premium", "monthly")),
            ),
        ),
    )
    private val premium = ServerEntitlement(true, EntitlementSource.STORE, "premium", EntitlementState.ACTIVE, Instant.ofEpochMilli(1_825_920_000_000), true, null)

    private fun resolver(
        purchasing: FakePurchasing = FakePurchasing(),
        server: FakeEntitlementServer = FakeEntitlementServer(),
        store: EntitlementStore = MemoryEntitlementStore(),
        overriding: EntitlementOverriding? = null,
        changes: MutableList<EntitlementChange> = mutableListOf(),
    ) = EntitlementResolver(purchasing, server, store, { now }, { catalog }, overriding) { changes += it }

    @Test
    fun startsWithTheInitialAnswerUntilTheFirstResolution() = runTest {
        val resolver = resolver()
        assertEquals(Entitlement.INITIAL, resolver.current)
        assertNull(resolver.ready(10.milliseconds))
        resolver.refresh()
        assertEquals(EntitlementSource.STORE, resolver.ready()!!.source)
    }

    @Test
    fun freshCacheIsUsedUntilFifteenMinutesThenTheServerIsReadAgain() = runTest {
        val server = FakeEntitlementServer(premium)
        val resolver = resolver(server = server)
        assertTrue(resolver.refresh().isPremium)
        assertEquals(1, server.reads)
        now = now.plus(Duration.ofMinutes(15))
        resolver.foreground()
        assertEquals(1, server.reads)
        now = now.plusSeconds(1)
        resolver.foreground()
        assertEquals(2, server.reads)
        resolver.refresh(force = true)
        assertEquals(3, server.reads)
    }

    @Test
    fun purchaseSendsTheTransactionAndUsesTheAnswer() = runTest {
        val server = FakeEntitlementServer()
        lateinit var purchasing: FakePurchasing
        purchasing = FakePurchasing(purchaseOutcome = { pkg, _ ->
            server.answer = premium
            purchasing.storeEntitlement = StoreEntitlement("premium", basePlan = "annual")
            PurchaseOutcome.Purchased(FakePurchasing.transaction(pkg.productId, basePlan = pkg.basePlan))
        })
        val changes = mutableListOf<EntitlementChange>()
        val resolver = resolver(purchasing, server, changes = changes)
        resolver.refresh()
        val pkg = PurchasePackage("\$rc_annual", "premium", PurchasePlan.ANNUAL, "¥6,000", 6_000_000_000, "JPY", basePlan = "annual")
        val outcome = resolver.purchase(pkg)
        assertTrue(outcome is PurchaseOutcome.Purchased)
        assertEquals(listOf("premium"), server.sent.single().map { it.productId })
        assertEquals(1, server.reads)
        assertTrue(resolver.current.isPremium)
        assertEquals(PurchasePlan.ANNUAL, resolver.current.plan)
        assertEquals(false to true, changes.last().let { it.from.isPremium to it.to.isPremium })
    }

    @Test
    fun unsentTransactionsWaitAndAreSentWhenTheServerIsBack() = runTest {
        val server = FakeEntitlementServer(premium, reachable = false)
        val store = MemoryEntitlementStore()
        val purchasing = FakePurchasing(storeEntitlement = StoreEntitlement("premium"))
        val resolver = resolver(purchasing, server, store)
        resolver.record(listOf(FakePurchasing.transaction("premium")))
        assertEquals(1, store.record.unsent.size)
        assertEquals(EntitlementSource.LOCAL, resolver.current.source)
        assertTrue(resolver.current.isPremium)
        server.reachable = true
        resolver.refresh()
        assertEquals(0, store.record.unsent.size)
        assertEquals(EntitlementSource.STORE, resolver.current.source)
        assertEquals(2, server.sent.size)
    }

    @Test
    fun theSamePurchaseWaitsOnceInTheOrderItCameLast() {
        val many = (1..60).map { FakePurchasing.transaction("premium", originalId = "t$it") }
        val kept = EntitlementResolver.merged(many + FakePurchasing.transaction("premium", originalId = "t5"))
        assertEquals(60, kept.size)
        assertEquals("t5", kept.last().originalId)
        assertEquals("t1", kept.first().originalId)
    }

    @Test
    fun launchSendsCurrentPurchasesOnlyWhenTheyChanged() = runTest {
        val server = FakeEntitlementServer(premium)
        val purchasing = FakePurchasing(transactions = listOf(FakePurchasing.transaction("premium")))
        val store = MemoryEntitlementStore()
        val resolver = resolver(purchasing, server, store)
        resolver.foreground()
        resolver.foreground()
        assertEquals(1, server.sent.size)
        purchasing.transactions = purchasing.transactions + FakePurchasing.transaction("lifetime")
        resolver.foreground()
        assertEquals(2, server.sent.size)
    }

    @Test
    fun transactionUpdatesAreRecorded() = runTest {
        val server = FakeEntitlementServer(premium)
        val purchasing = FakePurchasing()
        val job = resolver(purchasing, server).start(this)
        advanceUntilIdle()
        purchasing.emit(FakePurchasing.transaction("premium", originalId = "family"))
        advanceUntilIdle()
        assertEquals("family", server.sent.single().single().originalId)
        job.cancel()
    }

    @Test
    fun overrideWinsAndSkipsTheServer() = runTest {
        val server = FakeEntitlementServer()
        val resolver = resolver(server = server, overriding = { EntitlementOverride(EntitlementOverrideKind.PREMIUM, "app_premium_annual") })
        val answer = resolver.refresh()
        assertEquals(EntitlementSource.OVERRIDE, answer.source)
        assertEquals(PurchasePlan.ANNUAL, answer.plan)
        assertEquals(0, server.reads)
    }

    @Test
    fun restoreWithNothingReadsTheServerAgain() = runTest {
        val server = FakeEntitlementServer(premium)
        val resolver = resolver(server = server)
        resolver.refresh()
        assertEquals(RestoreOutcome.NothingToRestore, resolver.restore())
        assertEquals(2, server.reads)
    }

    @Test
    fun fileStoreKeepsCacheUnsentAndKey() {
        val dir = Files.createTempDirectory("purchases").toFile()
        val tx = FakePurchasing.transaction("premium", basePlan = "annual")
        FileEntitlementStore(dir).record = EntitlementRecord(
            cache = EntitlementCache(premium.copy(grant = EntitlementGrant(EntitlementGrantKind.PLATFORM, "tester", now, "owner")), now),
            unsent = listOf(tx),
            sentKey = "k",
        )
        val read = FileEntitlementStore(dir)
        assertEquals(EntitlementCache(premium.copy(grant = EntitlementGrant(EntitlementGrantKind.PLATFORM, "tester", now, "owner")), now), read.record.cache)
        assertEquals(listOf(tx), read.record.unsent)
        assertEquals("k", read.record.sentKey)
        dir.deleteRecursively()
    }

    @Test
    fun catalogReadsTheManifestShape() {
        val parsed = PurchaseCatalog.parse(
            """{"entitlement":"premium","offerings":{"default":{"packages":[
              {"id":"${'$'}rc_annual","plan":"annual","ios":"app_premium_annual","android":{"product":"premium","base_plan":"annual"}},
              {"id":"${'$'}rc_monthly","plan":"monthly","ios":"app_premium_monthly","android":{"product":"premium","base_plan":"monthly"}}]},
              "Bad":{"packages":[]}}}""",
        )!!
        assertEquals(setOf(OfferingID.DEFAULT), parsed.offerings.keys)
        assertEquals("premium", parsed.entitlement)
        assertEquals(PurchasePlan.MONTHLY, parsed.plan("premium", "monthly"))
        assertEquals(PurchasePlan.ANNUAL, parsed.plan("premium", "annual"))
        assertNull(parsed.plan("premium"))
        assertEquals(PurchasePlan.MONTHLY, parsed.plan("app_premium_monthly"))
        assertEquals(null, parsed.plan("other"))
    }

    @Test
    fun periodsReadIso8601() {
        assertEquals(PurchasePeriod(PurchasePeriodUnit.YEAR, 1), PurchasePeriod.iso8601("P1Y"))
        assertEquals(PurchasePeriod(PurchasePeriodUnit.DAY, 3), PurchasePeriod.iso8601("P3D"))
        assertNull(PurchasePeriod.iso8601("P0M"))
        assertNull(PurchasePeriod.iso8601("1M"))
    }
}
