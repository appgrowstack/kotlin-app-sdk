package com.appgrowstack.stack.debug

import com.appgrowstack.analytics.AnalyticsClient
import com.appgrowstack.analytics.AnalyticsEvent
import com.appgrowstack.analytics.AnalyticsRecord
import com.appgrowstack.debug.DebugAnswer
import com.appgrowstack.debug.DebugClock
import com.appgrowstack.debug.DebugClockOp
import com.appgrowstack.debug.DebugEntitlementKind
import com.appgrowstack.debug.DebugEntitlementOverride
import com.appgrowstack.debug.DebugGroup
import com.appgrowstack.debug.DebugLaunchRequest
import com.appgrowstack.debug.DebugOpening
import com.appgrowstack.debug.DebugOverrides
import com.appgrowstack.debug.DebugSource
import com.appgrowstack.debug.MemoryDebugStorage
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.Purchasing
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackHttp
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import com.appgrowstack.stack.purchases.AppGrowStackPurchases
import com.appgrowstack.stack.purchases.purchases
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DebugAppGrowStackTest {
    private val now = Instant.ofEpochMilli(1_800_000_000_000)
    private val requests = mutableListOf<String>()
    private var segments = "[]"

    private fun me() = """{"unread":[],"segments":{"ids":$segments,"computed_at":1},"price":{"tier":null,"experiment":null},"entitlement":{"active":false,"source":null,"product_id":null,"state":"none","expires_at":null,"will_renew":null,"grant":null},"offer_windows":[]}"""

    private val http = AppGrowStackHttp { request ->
        val path = URI(request.url).path
        requests += "${request.method} $path"
        when (path) {
            "/v1/people/me" -> AppGrowStackResponse(200, me().toByteArray())
            else -> AppGrowStackResponse(404, ByteArray(0))
        }
    }

    private fun stack(reason: AppEnvironment.Reason) = AppGrowStack(
        publicKey = "pk_test",
        signingKeys = emptyList(),
        server = AppGrowStackServer.Staging,
        installId = "8c1f0000-0000-4000-8000-000000000000",
        app = AppGrowStackApp("1.2.0", "45", AppEnvironment(reason), "ja", "JP"),
        clock = Clock.fixed(now, ZoneOffset.UTC),
        storage = MemoryAppGrowStackStorage(deviceId = "device"),
        http = http,
    )

    private val catalog = PurchaseCatalog.parse(
        """{"entitlement":"premium","offerings":{"default":{"packages":[{"id":"annual","plan":"annual","ios":"app_annual","android":{"product":"premium","base_plan":"annual"}}]}}}""",
    )!!

    @Test
    fun theMarkFromTheServerShowsTheOverrideItems() = runTest {
        val stack = stack(AppEnvironment.Reason.PLAY_TEST)
        val debug = stack.debugMenu(MemoryDebugStorage(), scope = backgroundScope, exit = {})
        assertTrue(debug.items.none { it.group == DebugGroup.OVERRIDE })
        segments = """["internal_tester","paid"]"""
        assertTrue(debug.open(DebugOpening.TAP))
        assertTrue(debug.items.any { it.group == DebugGroup.OVERRIDE })
        assertTrue("GET /v1/people/me" in requests)
        assertFalse(debug.host.hasPurchases)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun losingTheMarkStopsTheOverridesWithoutOpeningTheMenu() = runTest {
        segments = """["internal_tester"]"""
        val stack = stack(AppEnvironment.Reason.PLAY_TEST)
        val debug = stack.debugMenu(MemoryDebugStorage(), scope = backgroundScope, exit = {})
        assertTrue(debug.open(DebugOpening.TAP))
        assertTrue(debug.moveClock(DebugClockOp.Add(86_400)))
        runCurrent()
        assertEquals(86_400, stack.clock.offsetSeconds)
        stack.me.forget()
        runCurrent()
        assertEquals(0, stack.clock.offsetSeconds)
        assertNull(debug.context)
    }

    @Test
    fun theEntitlementOverrideReachesTheResolver() = runTest {
        val stack = stack(AppEnvironment.Reason.DEBUGGABLE)
        lateinit var purchases: AppGrowStackPurchases
        val debug = stack.debugMenu(MemoryDebugStorage(), entitlements = { purchases.entitlements }, catalog = { catalog }, scope = backgroundScope, exit = {})
        purchases = stack.purchases(Purchasing { FakePurchasing() }, MemoryEntitlementStore(), { catalog }, overriding = debug.entitlementOverriding)
        assertEquals(listOf("premium"), debug.host.products())
        debug.overrideEntitlement(DebugEntitlementOverride(DebugEntitlementKind.PREMIUM, "premium"))
        val answer = purchases.entitlements.refresh()
        assertTrue(answer.isPremium)
        assertEquals(EntitlementSource.OVERRIDE, answer.source)
        assertEquals(com.appgrowstack.purchases.PurchasePlan.ANNUAL, answer.plan)
        assertEquals("override", debug.host.entitlement().source)
    }

    @Test
    fun aSimulatedPurchaseDoesNotReachTheStoreOrTheServer() = runTest {
        val stack = stack(AppEnvironment.Reason.DEBUGGABLE)
        val fake = FakePurchasing()
        lateinit var purchases: AppGrowStackPurchases
        val debug = stack.debugMenu(MemoryDebugStorage(), entitlements = { purchases.entitlements }, catalog = { catalog }, scope = backgroundScope, exit = {})
        purchases = stack.purchases(
            Purchasing { fake }, MemoryEntitlementStore(), { catalog },
            overriding = debug.entitlementOverriding,
            simulating = debug.purchaseSimulating(),
        )
        debug.simulatePurchases(true)
        val pkg = PurchasePackage("annual", "premium", PurchasePlan.ANNUAL, "¥5,000", 5_000_000_000, "JPY", basePlan = "annual")
        val bought = async { purchases.entitlements.purchase(pkg) }
        while (debug.question.value == null) yield()
        debug.answer(DebugAnswer.SUCCESS)
        assertTrue(bought.await() is PurchaseOutcome.Purchased)
        assertTrue(fake.purchases.isEmpty())
        assertTrue(purchases.entitlements.current.isPremium)
        assertEquals(EntitlementSource.OVERRIDE, purchases.entitlements.current.source)
        assertTrue(requests.none { it.startsWith("POST") })
    }

    @Test
    fun theClockOffsetMovesTheStackClockButNotTheDeviceTime() = runTest {
        val stack = stack(AppEnvironment.Reason.DEBUGGABLE)
        val debug = stack.debugMenu(MemoryDebugStorage(), scope = backgroundScope, exit = {})
        debug.moveClock(DebugClockOp.Add(DebugClock.DAY))
        assertEquals(now.toEpochMilli() + 86_400_000, stack.clock.millis())
        assertEquals(now.toEpochMilli(), debug.host.deviceNowMs())
        assertEquals(listOf("clock"), debug.envelopeDebug()?.overrides)
        assertEquals(86_400L, debug.envelopeDebug()?.clockOffsetS)
        debug.moveClock(DebugClockOp.Reset)
        assertEquals(now.toEpochMilli(), stack.clock.millis())
        assertNull(debug.envelopeDebug())
    }

    @Test
    fun aSavedOffsetIsNotReadInAStoreBuild() = runTest {
        val storage = MemoryDebugStorage(DebugOverrides(clockOffsetS = 3_600).encode())
        val stack = stack(AppEnvironment.Reason.PLAY_STORE)
        stack.debugMenu(storage, scope = backgroundScope, exit = {})
        assertEquals(now.toEpochMilli(), stack.clock.millis())
    }

    @Test
    fun trackingMarksEventsSentWhileOverriding() = runTest {
        val stack = stack(AppEnvironment.Reason.DEBUGGABLE)
        val sent = mutableListOf<AnalyticsEvent>()
        lateinit var debugRef: com.appgrowstack.debug.DebugMenu
        val analytics = AnalyticsClient { event -> debugRef.tracking(AnalyticsClient { sent += it }).track(event) }
        val debug = stack.debugMenu(MemoryDebugStorage(), analytics = { analytics }, scope = backgroundScope, exit = {})
        debugRef = debug
        analytics.track(AnalyticsRecord("app_opened"))
        debug.simulatePurchases(true)
        assertEquals(listOf("app_opened", "debug_override_changed"), sent.map { it.name })
        assertEquals(listOf(true, false), debug.events.events.map { it.debug })
    }

    @Test
    fun launchValuesAreRead() {
        assertEquals(DebugLaunchRequest(opensMenu = true, scenario = "offer_step"), AppGrowStackDebugLaunch.arguments(listOf("-AppGrowStackDebug", "-AppGrowStackScenario", "offer_step")))
        assertEquals(DebugLaunchRequest(scenario = "day_3"), AppGrowStackDebugLaunch.arguments(emptyList(), mapOf("APPGROWSTACK_SCENARIO" to "day_3")))
        assertEquals(DebugLaunchRequest(opensMenu = true, scenario = "x"), AppGrowStackDebugLaunch.extras(mapOf("appgrowstack_debug" to true, "appgrowstack_scenario" to "x")))
        assertTrue(AppGrowStackDebugLaunch.extras(emptyMap()).isEmpty)
    }

    @Test
    fun theSourceIsUsedOnlyInDevelopmentBuilds() {
        val storage = MemoryDebugStorage(DebugOverrides(source = DebugSource.Local("http://10.0.2.2:8787")).encode())
        assertEquals(AppGrowStackServer.Local("http://10.0.2.2:8787"), debugServer(storage, AppEnvironment.Reason.DEBUGGABLE))
        assertEquals(AppGrowStackServer.Production, debugServer(storage, AppEnvironment.Reason.PLAY_TEST))
        assertFalse(debugServer(MemoryDebugStorage(), AppEnvironment.Reason.DEBUGGABLE) is AppGrowStackServer.Local)
    }
}
