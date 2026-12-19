package com.appgrowstack.stack.screens

import com.appgrowstack.environment.AppEnvironment

import com.appgrowstack.campaign.CampaignContext
import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.InMemoryCampaignStorage
import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import com.appgrowstack.screens.ScreenBundleStore
import com.appgrowstack.screens.ScreenClose
import com.appgrowstack.screens.ScreenDecision
import com.appgrowstack.screens.ScreenFallbackReason
import com.appgrowstack.screens.ScreenHeldMiss
import com.appgrowstack.screens.ScreenPresented
import com.appgrowstack.screens.ScreenRender
import com.appgrowstack.screens.ScreenInput
import com.appgrowstack.screens.ScreenKind
import com.appgrowstack.screens.ScreenProduct
import com.appgrowstack.screens.ScreenOpen
import com.appgrowstack.screens.ScreenPlacement
import com.appgrowstack.screens.ScreenPresentationStyle
import com.appgrowstack.screens.ScreensSdk
import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.PaywallCloseButton
import com.appgrowstack.screens.PaywallGate
import com.appgrowstack.screens.PaywallValues
import com.appgrowstack.screens.testing.FakeScreenPurchasing
import com.appgrowstack.screens.testing.ScreenEventRecorder
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class ScreensAppGrowStackTest {
    private val app = AppGrowStackApp(version = "3.3.0", build = "330", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja", region = "JP")
    private val current = "<html>current</html>".toByteArray()
    private val dark = "<html>dark</html>".toByteArray()
    private val currentSha = ScreenBundleStore.sha256(current)
    private val darkSha = ScreenBundleStore.sha256(dark)
    private val script = "A".repeat(43) + "="

    private val set = """
        {"schema_version":1,"project":"gamification-app","version":9,"published_at":1,"policy":{},"targets":{},
         "screens":{
           "paywall_current_v1":{"sha256":"$currentSha","kind":"paywall","fallback":"skip","min_host":{"android":"0.1.0"},"facts":["habit_name"],"bytes":20,"script_sha256":"$script"},
           "paywall_dark_gold_v1":{"sha256":"$darkSha","kind":"paywall","fallback":"paywall_current_v1","min_host":{"android":"0.1.0"},"facts":[],"bytes":17,"script_sha256":"$script","presentation":"sheet","close":"end"}
         },
         "pricing":{"tiers":[{"id":"t4800","offering":"tier_4800"},{"id":"t6000","offering":"no_trial","default":true}]},
         "campaigns":[],"screen_campaigns":[{"id":"paywall-locked-feature","type":"screen","status":"active","placements":["locked_feature"],
           "screen":"paywall_dark_gold_v1","layer":"paywall-locked-feature","holdout":null},
           {"id":"offer-after-close","type":"screen","status":"active","placements":["after_close"],
           "screen":"paywall_current_v1","paywall":{"offering":"offer_after_close","close_button":"never","gate":"purchase"},"layer":"offer-after-close","holdout":null},
           {"id":"after-decline-locked","type":"screen","status":"active","placements":["after_decline"],
           "signal_where":{"prop":"placement","eq":"locked_feature"},
           "screen":"paywall_current_v1","layer":"after-decline-locked","holdout":null}]}
    """.trimIndent()

    private fun engine() = CampaignEngine(
        context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP"),
        person = { "user-6" }, placements = emptyList(), storage = InMemoryCampaignStorage(), record = CampaignEventRecorder().record,
        fetcher = FakeCampaignSetFetcher().apply { enqueueSet(set) }, clock = FakeCampaignClock(0),
    )

    @Test
    fun fetchesABundleByItsHashUnderThePublicKey() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val stack = AppGrowStack("pk_x", installId = "A1", app = app, http = { sent += it; AppGrowStackResponse(200, current) }, storage = MemoryAppGrowStackStorage())
        assertContentEquals(current, stack.screenBundleSource().fetch(currentSha))
        assertEquals("https://api.appgrowstack.com/v1/screens/bundles/pk_x/$currentSha", sent.single().url)
        assertNull(sent.single().headers["Authorization"])
        assertNull(sent.single().headers["AppGrowStack-Device"])
        assertEquals("android/3.3.0/kotlin-app-screens/${ScreensSdk.VERSION}", sent.single().headers["AppGrowStack-Client"])

        val failing = AppGrowStack("pk_x", installId = "A1", app = app, http = { AppGrowStackResponse(404, ByteArray(0)) }, storage = MemoryAppGrowStackStorage())
        assertEquals(404, assertFailsWith<ScreenBundleFetchFailure> { failing.screenBundleSource().fetch(currentSha) }.status)
    }

    @Test
    fun theCampaignDecidesAndThePriceTierPicksTheOffering() = runTest {
        val engine = engine().also { it.refresh() }
        val decision = assertIs<ScreenDecision.Show>(CampaignScreenDecider(engine, priceTier = { "t4800" }).decide("locked_feature"))
        assertEquals(ScreenKind.PAYWALL, decision.screen.kind)
        assertEquals("0.1.0", decision.screen.minHost)
        assertEquals(ScreenPresentationStyle.SHEET, decision.screen.presentation)
        assertEquals(ScreenPresentationStyle.FULL, decision.screens.getValue("paywall_current_v1").presentation)
        assertEquals("t4800", decision.priceTier)
        assertEquals("tier_4800", decision.offering)
        assertEquals("no_trial", (CampaignScreenDecider(engine, priceTier = { "t9999" }).decide("locked_feature") as ScreenDecision.Show).offering)
        assertEquals(setOf("paywall_current_v1", "paywall_dark_gold_v1"), decision.screens.keys)
        assertEquals(ScreenDecision.Skip("no_campaign"), CampaignScreenDecider(engine).decide("trial_end"))

        val storage = MemoryAppGrowStackStorage(segments = """{"segments":[],"price_tier":"t4800","computed_at":"2026-12-10T00:00:00Z"}""")
        val stack = AppGrowStack("pk_x", installId = "A1", app = app, storage = storage, deviceId = "9774d56d682e549c")
        val store = FakeScreenPurchasing(products = mapOf("tier_4800" to listOf(ScreenProduct("\$rc_annual", "pro.annual.4800", "¥4,800", "year"))))
        val recorder = ScreenEventRecorder()
        val screens = stack.remoteScreens(
            engine = engine,
            placements = listOf(ScreenPlacement("locked_feature", setOf(ScreenKind.PAYWALL), setOf("habit_name"))),
            purchasing = store,
            directory = Files.createTempDirectory("screens").toFile(),
            record = recorder.record,
        )
        assertEquals(setOf(currentSha, darkSha), screens.prefetch(engine, FakeScreenBundleSource(mapOf(currentSha to current, darkSha to dark))))
        val plan = assertIs<ScreenOpen.Ready>(screens.open("locked_feature", mapOf("habit_name" to JsonPrimitive("読書")))).plan
        assertEquals("paywall_dark_gold_v1", plan.screen.id)
        plan.products.await()
        assertEquals(listOf<String?>("tier_4800"), store.askedOfferings)
        assertEquals("sdk_start", recorder.events.first().name)
        assertEquals(JsonPrimitive("appgrowstack"), recorder.events.first().params["sdk"])
        assertEquals(JsonPrimitive(stack.startMs), recorder.events.first().params["ms"])
    }

    @Test
    fun aCampaignWithItsOwnOfferingSellsThatOfferingInsteadOfThePersonsTier() = runTest {
        val engine = engine().also { it.refresh() }
        val decision = assertIs<ScreenDecision.Show>(CampaignScreenDecider(engine, priceTier = { "t4800" }).decide("after_close"))
        assertEquals("offer_after_close", decision.offering)
        assertNull(decision.priceTier)
        assertEquals(PaywallValues(PaywallGate.PURCHASE, PaywallCloseButton.NEVER, "offer_after_close"), decision.paywall)
        assertEquals("tier_4800", assertIs<ScreenDecision.Show>(CampaignScreenDecider(engine, priceTier = { "t4800" }).decide("locked_feature")).offering)
    }

    @Test
    fun signalWhereShowsTheScreenOnlyAfterTheSignalItNames() = runTest {
        val engine = engine().also { it.refresh() }
        val decider = CampaignScreenDecider(engine, priceTier = { "t4800" })
        assertIs<ScreenDecision.Skip>(decider.decide("after_decline", mapOf("placement" to JsonPrimitive("onboarding_end"))))
        assertIs<ScreenDecision.Skip>(decider.decide("after_decline"))
        assertEquals("after-decline-locked", assertIs<ScreenDecision.Show>(decider.decide("after_decline", mapOf("placement" to JsonPrimitive("locked_feature")))).campaign)
    }

    @Test
    fun theScreenKeepsItsCloseSide() = runTest {
        val engine = engine().also { it.refresh() }
        val decision = assertIs<ScreenDecision.Show>(CampaignScreenDecider(engine).decide("locked_feature"))
        assertEquals(ScreenClose.END, decision.screen.close)
        assertNull(decision.screens.getValue("paywall_current_v1").close)
    }

    @Test
    fun showingAPricedPaywallSendsThePriceExposureBeforeScreenShown() = runTest {
        val engine = engine().also { it.refresh() }
        val segments = """{"segments":[],"price_tier":"t4800","price_experiment":{"experiment":"pricing-tier-up","variant":"up","layer":"pricing","propensity":0.5}}"""
        val stack = AppGrowStack("pk_x", installId = "A1", app = app, storage = MemoryAppGrowStackStorage(segments = segments), deviceId = "9774d56d682e549c")
        val recorder = ScreenEventRecorder()
        val screens = stack.remoteScreens(
            engine = engine,
            placements = listOf(ScreenPlacement("locked_feature", setOf(ScreenKind.PAYWALL), setOf("habit_name"))),
            purchasing = FakeScreenPurchasing(products = mapOf("tier_4800" to listOf(ScreenProduct("\$rc_annual", "pro.annual.4800", "¥4,800", "year")))),
            directory = Files.createTempDirectory("screens").toFile(),
            record = recorder.record,
        )
        screens.prefetch(engine, FakeScreenBundleSource(mapOf(currentSha to current, darkSha to dark)))
        val plan = assertIs<ScreenOpen.Ready>(screens.open("locked_feature")).plan
        val session = screens.session(plan)
        screens.step(session, ScreenInput.Message(200, """{"id":1,"method":"ready"}"""))
        assertEquals(listOf("sdk_start", "experiment_exposed", "screen_shown", "paywall_shown"), recorder.events.map { it.name })
        val exposed = recorder.named("experiment_exposed").single().params
        assertEquals(JsonPrimitive("price"), exposed["surface"])
        assertEquals(JsonPrimitive("pricing.tier"), exposed["key"])
        assertNull(recorder.named("screen_shown").single().params["variant"])
    }

    @Test
    fun everyWayAScreenIsPresentedReachesTheCampaign() {
        for (render in ScreenRender.entries) assertEquals(render.code, ScreenPresented("a", render, ScreenHeldMiss.NONE, 0, 0).toCampaign().render.code)
        for (miss in ScreenHeldMiss.entries) assertEquals(miss.code, ScreenPresented("a", ScreenRender.OPENED, miss, 0, 0).toCampaign().miss.code)
        for (reason in ScreenFallbackReason.entries) {
            val presented = ScreenPresented("a", ScreenRender.FALLBACK, ScreenHeldMiss.NOT_PREPARED, 0, 0, fallbackReason = reason)
            assertEquals(reason.code, presented.toCampaign().fallbackReason?.code)
        }
    }
}
