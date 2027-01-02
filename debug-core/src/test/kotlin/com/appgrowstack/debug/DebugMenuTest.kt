package com.appgrowstack.debug

import com.appgrowstack.environment.AppEnvironment
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DebugMenuTest {
    private val onboarding = mutableListOf<String>()
    private val resets = listOf(
        DebugReset("records", "Records") { onboarding += "records" },
        DebugReset(DebugReset.ONBOARDING, "Onboarding") { onboarding += "onboarding" },
    )
    private val scenarios = listOf(DebugScenario("offer_step", "Offer step") { it.overrideEntitlement(DebugEntitlementOverride(DebugEntitlementKind.FREE)) })

    private fun menu(host: FakeDebugHost, storage: DebugStorage = MemoryDebugStorage()) = DebugMenu(host, storage, resets, scenarios, webDomain = "example.app")

    private fun fullHost() = FakeDebugHost().apply {
        campaigns = FakeDebugCampaigns()
        offers = object : DebugOffers {
            override fun offers(): List<DebugOfferRow> = emptyList()
            override suspend fun clear(server: Boolean) {}
        }
    }

    @Test
    fun anAppWithoutPurchasesAndCampaignsSeesOnlyWhatItHas() {
        val host = FakeDebugHost().apply { hasPurchases = false }
        assertEquals(
            listOf(
                "debug.clock.offset", "debug.reset.overrides", "debug.reset.first_launch", "debug.reset.everything", "debug.internal_device",
                "debug.export", "debug.board.events", "debug.board.set", "debug.board.state", "debug.source",
            ),
            DebugMenu(host, MemoryDebugStorage()).items.map { it.id },
        )
    }

    @Test
    fun theItemsFollowTheTableOrder() {
        val ids = menu(fullHost()).items.map { it.id }
        assertEquals(
            listOf(
                "debug.entitlement.override", "debug.reset.onboarding", "debug.clock.offset", "debug.purchase.simulate",
                "debug.experiment.pin", "debug.reset.overrides", "debug.present.placement", "debug.present.screen", "debug.present.campaign",
                "debug.present.link", "debug.reset.records", "debug.offers.clear", "debug.reset.campaign.counts", "debug.reset.first_launch",
                "debug.reset.campaign.sides", "debug.reset.offers", "debug.reset.entitlement.cache", "debug.reset.campaign.set",
                "debug.reset.everything", "debug.internal_device", "debug.export", "debug.board.entitlement", "debug.board.traces",
                "debug.board.explain", "debug.board.events", "debug.board.campaigns", "debug.board.offers", "debug.board.set",
                "debug.board.state", "debug.source", "debug.scenario.offer_step",
            ),
            ids,
        )
    }

    @Test
    fun theSectionsKeepTheItemsTogether() {
        val sections = menu(fullHost()).items.map { it.section }
        assertEquals(sections.sortedBy { it.ordinal }, sections)
    }

    @Test
    fun appResetsSayWhatTheyErase() {
        assertEquals("Recordsを消す", DebugText.JA.title("debug.reset.records", resets))
        assertEquals("オンボーディングをやり直す", DebugText.JA.title("debug.reset.onboarding", resets))
        assertEquals("Erase Records", DebugText.EN.title("debug.reset.records", resets))
        assertEquals("今日", DebugText.JA.clock(0))
    }

    @Test
    fun aTestBuildWithoutAMarkShowsOnlyTheReadItems() {
        val items = menu(FakeDebugHost(AppEnvironment.Reason.PLAY_TEST)).items
        assertTrue(items.all { it.group == DebugGroup.READ })
        assertEquals("debug.internal_device", items.first().id)
        assertEquals("debug.board.state", items.last().id)
    }

    @Test
    fun theSessionsBoardShowsOnlyWithRecordings() {
        val host = FakeDebugHost()
        host.sessions = object : DebugSessions {
            override fun state() = DebugSessionView(null, "off", 0, null, null)
            override suspend fun send() {}
        }
        assertTrue(menu(host).items.any { it.id == DebugItems.BOARD_SESSIONS })
    }

    @Test
    fun savedOverridesAreNotReadWhereOverridesAreNotShown() {
        val storage = MemoryDebugStorage(DebugOverrides(entitlement = DebugEntitlementOverride(DebugEntitlementKind.PREMIUM, "premium_annual"), clockOffsetS = 3600).encode())
        val store = menu(FakeDebugHost(AppEnvironment.Reason.PLAY_STORE, setOf(DebugVisibility.TESTER)), storage)
        assertNull(store.entitlementOverride())
        assertNull(store.context)
        assertEquals(3600, store.overrides.value.clockOffsetS)
        assertFalse(store.overrideEntitlement(null))
        assertTrue(storage.read()!!.contains("premium_annual"))
    }

    @Test
    fun theOverrideIsReadAfterTheMarkArrives() = runTest {
        val storage = MemoryDebugStorage(DebugOverrides(entitlement = DebugEntitlementOverride(DebugEntitlementKind.PREMIUM)).encode())
        val host = FakeDebugHost(AppEnvironment.Reason.PLAY_TEST, serverMarks = setOf(DebugVisibility.OWNER))
        val debug = menu(host, storage)
        assertNull(debug.entitlementOverride())
        assertTrue(debug.open(DebugOpening.TAP))
        assertEquals(DebugEntitlementKind.PREMIUM, debug.entitlementOverride()?.kind)
        assertEquals(DebugEntitlementKind.PREMIUM, host.applied.entitlement?.kind)
        assertEquals(DebugEvents.OPENED to mapOf("via" to kotlinx.serialization.json.JsonPrimitive("tap")), host.recorded.last())
    }

    @Test
    fun aStoreBuildWithoutAMarkDoesNotOpen() = runTest {
        val host = FakeDebugHost(AppEnvironment.Reason.PLAY_STORE)
        val debug = menu(host)
        assertFalse(debug.open(DebugOpening.TAP))
        assertFalse(debug.open(DebugOpening.SHAKE))
        assertFalse(debug.isOpen.value)
        assertEquals(0, host.refreshes)
    }

    @Test
    fun theLinkReadsTheMarksBeforeDeciding() = runTest {
        val host = FakeDebugHost(AppEnvironment.Reason.PLAY_STORE, serverMarks = setOf(DebugVisibility.TESTER))
        val debug = menu(host)
        assertTrue(debug.open(DebugOpening.LINK))
        assertTrue(debug.isOpen.value)
        assertTrue(debug.items.none { it.group == DebugGroup.OVERRIDE })
    }

    @Test
    fun overridesAreSavedAndMakeTheContext() {
        val storage = MemoryDebugStorage()
        val host = FakeDebugHost()
        val debug = menu(host, storage)
        debug.overrideEntitlement(DebugEntitlementOverride(DebugEntitlementKind.PREMIUM, "premium_annual"))
        debug.moveClock(DebugClockOp.Add(3 * DebugClock.DAY))
        assertEquals(DebugContext(listOf(DebugOverrideKind.ENTITLEMENT, DebugOverrideKind.CLOCK), 259_200), debug.context)
        assertEquals("テスト用に変更中: Premium（premium_annual）・日付 +3日", debug.summary(DebugText.JA))
        assertEquals("Changed for testing: Premium (premium_annual) · Date +3d", debug.summary(DebugText.EN))
        assertTrue(debug.isChanged)
        val again = menu(FakeDebugHost(), storage)
        assertEquals(debug.overrides.value, again.overrides.value)
        val changed = host.recorded.filter { it.first == DebugEvents.OVERRIDE_CHANGED }.map { it.second }
        assertEquals("entitlement", changed[0]["kind"]?.content)
        assertEquals("premium_annual", changed[0]["product_id"]?.content)
        assertEquals("259200", changed[1]["value"]?.content)
        debug.moveClock(DebugClockOp.Reset)
        debug.overrideEntitlement(null)
        assertNull(debug.context)
        assertEquals("変更なし", debug.summary(DebugText.JA))
        assertFalse(debug.isChanged)
        assertNull(storage.read())
    }

    @Test
    fun theSourceIsReadOnlyInDevelopmentBuilds() {
        val storage = MemoryDebugStorage(DebugOverrides(source = DebugSource.Staging, isolated = true).encode())
        val test = menu(FakeDebugHost(AppEnvironment.Reason.PLAY_TEST, setOf(DebugVisibility.TESTER)), storage)
        assertNull(test.effective.source)
        assertFalse(test.effective.isolated)
        assertEquals(DebugSource.Staging, menu(FakeDebugHost(), storage).effective.source)
    }

    @Test
    fun switchingTheSourceErasesTheSetCountsAndCacheAndCloses() = runTest {
        val host = FakeDebugHost()
        assertTrue(menu(host).switchSource(DebugSource.Local("http://10.0.2.2:8787")))
        assertEquals(listOf(DebugReset.CAMPAIGN_SET, DebugReset.CAMPAIGN_COUNTS, DebugReset.ENTITLEMENT_CACHE), host.sdkResets)
        assertEquals(1, host.exits)
    }

    @Test
    fun startingOnboardingAgainErasesFirstLaunchAndCounts() = runTest {
        val host = FakeDebugHost()
        assertTrue(menu(host).reset(DebugReset.ONBOARDING))
        assertEquals(listOf("onboarding"), onboarding)
        assertEquals(listOf(DebugReset.FIRST_LAUNCH, DebugReset.CAMPAIGN_COUNTS), host.sdkResets)
        assertEquals(DebugEvents.RESET, host.recorded.last().first)
    }

    @Test
    fun startingAsANewPersonErasesEverythingAndCloses() = runTest {
        val host = FakeDebugHost()
        val debug = menu(host)
        debug.overrideEntitlement(DebugEntitlementOverride(DebugEntitlementKind.FREE))
        assertTrue(debug.resetEverything())
        assertEquals(listOf("records", "onboarding"), onboarding)
        assertEquals(listOf(DebugReset.CAMPAIGN_COUNTS, DebugReset.CAMPAIGN_SIDES, DebugReset.CAMPAIGN_SET, DebugReset.ENTITLEMENT_CACHE, DebugReset.FIRST_LAUNCH), host.sdkResets)
        assertEquals(DebugOverrides.NONE, debug.overrides.value)
        assertEquals(1, host.renewed)
        assertEquals(1, host.exits)
    }

    @Test
    fun scenariosRunOnlyInDevelopmentBuilds() = runTest {
        val host = FakeDebugHost()
        val debug = menu(host)
        debug.launch(DebugLaunchRequest(scenario = "offer_step"))
        assertEquals(DebugEntitlementKind.FREE, debug.entitlementOverride()?.kind)
        assertEquals(0, host.exits)
        debug.launch(DebugLaunchRequest(scenario = "nope"))
        assertEquals("nope", debug.unknownScenario)
        val test = menu(FakeDebugHost(AppEnvironment.Reason.PLAY_TEST, setOf(DebugVisibility.OWNER)))
        assertFalse(test.applyScenario("offer_step"))
        assertTrue(test.items.none { it.id.startsWith(DebugItems.SCENARIO_PREFIX) })
    }

    @Test
    fun aScenarioRunsOnlyInTheBuildsItNames() = runTest {
        val cases = listOf(
            Triple(AppEnvironment.Reason.DEBUGGABLE, emptySet(), listOf("last_minute", "day_3")),
            Triple(AppEnvironment.Reason.PLAY_TEST, setOf(DebugVisibility.OWNER), listOf("last_minute")),
            Triple(AppEnvironment.Reason.PLAY_TEST, emptySet(), emptyList()),
            Triple(AppEnvironment.Reason.PLAY_STORE, setOf(DebugVisibility.OWNER), emptyList()),
            Triple(AppEnvironment.Reason.PLAY_STORE, emptySet(), emptyList()),
        )
        for ((reason, marks, expected) in cases) {
            val ran = mutableListOf<String>()
            val debug = DebugMenu(FakeDebugHost(reason, marks), MemoryDebugStorage(), scenarios = listOf(
                DebugScenario("last_minute", "Last minute", DebugScenarioBuilds.DEVELOPMENT_AND_TEST) { ran += "last_minute" },
                DebugScenario("day_3", "Day 3") { ran += "day_3" },
            ))
            assertEquals(expected.map(DebugItems::scenario), debug.items.map { it.id }.filter { it.startsWith(DebugItems.SCENARIO_PREFIX) })
            debug.applyScenario("last_minute")
            debug.applyScenario("day_3")
            assertEquals(expected, ran)
        }
    }

    @Test
    fun aTestBuildIgnoresTheLaunchScenario() = runTest {
        val ran = mutableListOf<String>()
        val host = FakeDebugHost(AppEnvironment.Reason.PLAY_TEST, setOf(DebugVisibility.OWNER))
        val debug = DebugMenu(host, MemoryDebugStorage(), scenarios = listOf(
            DebugScenario("last_minute", "Last minute", DebugScenarioBuilds.DEVELOPMENT_AND_TEST) { ran += "last_minute" },
        ))
        debug.launch(DebugLaunchRequest(scenario = "last_minute"))
        assertEquals(emptyList(), ran)
    }

    @Test
    fun onlyADevelopmentBuildIsIsolated() = runTest {
        for ((reason, isolated) in listOf(AppEnvironment.Reason.DEBUGGABLE to true, AppEnvironment.Reason.PLAY_TEST to false)) {
            val debug = DebugMenu(FakeDebugHost(reason, setOf(DebugVisibility.OWNER)), MemoryDebugStorage(), scenarios = listOf(
                DebugScenario("quiet", "Quiet", DebugScenarioBuilds.DEVELOPMENT_AND_TEST) { it.isolate() },
            ))
            assertTrue(debug.applyScenario("quiet"))
            assertEquals(isolated, debug.effective.isolated)
            assertEquals(isolated, debug.overrides.value.isolated)
        }
    }

    @Test
    fun scenarioContextFixesTheClock() = runTest {
        val host = FakeDebugHost()
        val debug = DebugMenu(host, MemoryDebugStorage(), scenarios = listOf(DebugScenario("day_3", "Day 3") {
            it.fixClock(Instant.ofEpochMilli(host.nowMs + 3 * 86_400_000L))
        }))
        assertTrue(debug.applyScenario("day_3"))
        assertEquals(259_200, host.applied.clockOffsetS)
        assertEquals(1, host.exits)
    }

    @Test
    fun aSimulatedPurchaseAsksAndOverridesOnSuccess() = runTest {
        val host = FakeDebugHost()
        val debug = menu(host)
        assertNull(debug.simulatedPurchase("premium_annual"))
        debug.simulatePurchases(true)
        val asked = async { debug.simulatedPurchase("premium_annual") }
        while (debug.question.value == null) yield()
        assertEquals(DebugQuestion.Purchase("premium_annual"), debug.question.value)
        assertFalse(debug.answer(DebugAnswer.RESTORED))
        assertTrue(debug.answer(DebugAnswer.SUCCESS))
        assertEquals(DebugAnswer.SUCCESS, asked.await())
        assertNull(debug.question.value)
        assertEquals(DebugEntitlementOverride(DebugEntitlementKind.PREMIUM, "premium_annual"), debug.entitlementOverride())
        val restored = async { debug.simulatedRestore() }
        while (debug.question.value == null) yield()
        debug.answer(DebugAnswer.NOTHING)
        assertEquals(DebugAnswer.NOTHING, restored.await())
    }

    @Test
    fun linksAreHandled() = runTest {
        val host = FakeDebugHost()
        val debug = menu(host)
        assertFalse(debug.handle("https://other.app/app/debug"))
        assertFalse(debug.handle("https://example.app/settings"))
        assertTrue(debug.handle("https://example.app/app/preview/annual_offer"))
        assertEquals(listOf("https://example.app/app/preview/annual_offer"), host.previews)
        val store = menu(FakeDebugHost(AppEnvironment.Reason.PLAY_STORE, setOf(DebugVisibility.TESTER)))
        assertTrue(store.handle("https://example.app/app/preview/annual_offer"))
    }

    @Test
    fun presentingClosesTheMenu() = runTest {
        val host = FakeDebugHost()
        val campaigns = FakeDebugCampaigns()
        host.campaigns = campaigns
        val debug = menu(host)
        debug.open(DebugOpening.SHAKE)
        assertTrue(debug.presentPlacement("onboarding_end"))
        assertFalse(debug.isOpen.value)
        assertEquals(listOf("placement:onboarding_end"), campaigns.shown)
    }

    @Test
    fun theExportHasTheSchemaKeys() {
        val host = FakeDebugHost(AppEnvironment.Reason.PLAY_TEST, setOf(DebugVisibility.TESTER, "paid"))
        val debug = menu(host)
        debug.moveClock(DebugClockOp.Add(DebugClock.DAY))
        debug.events.add(DebugLoggedEvent("app_opened", host.nowMs, emptyMap(), debug = true))
        val json = Json.parseToJsonElement(debug.export()).jsonObject
        assertEquals(
            setOf("exported_at", "sdk", "build", "ids", "marks", "segments", "price_tier", "entitlement", "set", "overrides", "offers", "traces", "events"),
            json.keys,
        )
        assertEquals("2027-01-15T17:00:00+09:00", json.getValue("exported_at").jsonPrimitive.content)
        assertEquals("sandbox", json.getValue("build").jsonObject.getValue("environment").jsonPrimitive.content)
        assertEquals("[\"internal_tester\"]", json.getValue("marks").toString())
        assertEquals("86400", json.getValue("overrides").jsonObject.getValue("clock_offset_s").toString())
        assertEquals("true", json.getValue("overrides").jsonObject.getValue("read").toString())
    }

    @Test
    fun idsAreChecked() {
        assertFailsWith<IllegalArgumentException> { DebugScenario("Bad id", "x") {} }
        assertFailsWith<IllegalArgumentException> { DebugReset(DebugReset.CAMPAIGN_SET, "x") {} }
    }
}
