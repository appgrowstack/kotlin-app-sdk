package com.appgrowstack.stack.campaign

import com.appgrowstack.campaign.CampaignContext
import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignRuntime
import com.appgrowstack.campaign.CampaignScreenDecision
import com.appgrowstack.campaign.CampaignSdk
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.campaign.InMemoryCampaignStorage
import com.appgrowstack.campaign.RemoteScreenBundles
import com.appgrowstack.campaign.RemoteScreenClose
import com.appgrowstack.campaign.RemoteScreenHost
import com.appgrowstack.campaign.RemoteScreenPresentation
import com.appgrowstack.campaign.RemoteScreenProduct
import com.appgrowstack.campaign.RemoteScreenRequest
import com.appgrowstack.campaign.RemoteScreenResult
import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.rules.SigningKey
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackHttp
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class RemoteScreensAppGrowStackTest {
    @BeforeTest
    fun useATestMainThread() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun leaveTheMainThread() = Dispatchers.resetMain()

    private val app = AppGrowStackApp(version = "3.3.0", build = "330", environment = AppEnvironment(AppEnvironment.Reason.PLAY_STORE), lang = "ja", region = "JP")
    private val current = "<html>current</html>".toByteArray()
    private val dark = "<html>dark</html>".toByteArray()
    private val currentSha = RemoteScreenBundles.sha256(current)
    private val darkSha = RemoteScreenBundles.sha256(dark)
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

    private val campaignEvents = CampaignEventRecorder()

    private fun engine() = CampaignEngine(
        context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP"),
        person = { "user-6" }, placements = emptyList(), storage = InMemoryCampaignStorage(), record = campaignEvents.record,
        fetcher = FakeCampaignSetFetcher().apply { enqueueSet(set) }, clock = FakeCampaignClock(0),
    )

    @Test
    fun fetchesABundleByItsHashUnderThePublicKey() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val stack = AppGrowStack("pk_x", emptyList(), installId = "A1", app = app, http = { sent += it; AppGrowStackResponse(200, current) }, storage = MemoryAppGrowStackStorage())
        assertContentEquals(current, AppGrowStackScreenBundleFetcher(stack).fetch(currentSha))
        assertEquals("https://api.appgrowstack.com/v1/screens/bundles/pk_x/$currentSha", sent.single().url)
        assertNull(sent.single().headers["Authorization"])
        assertNull(sent.single().headers["AppGrowStack-Device"])
        assertEquals("android/3.3.0/kotlin-app-campaign/${CampaignSdk.VERSION}", sent.single().headers["AppGrowStack-Client"])

        val failing = AppGrowStack("pk_x", emptyList(), installId = "A1", app = app, http = { AppGrowStackResponse(404, ByteArray(0)) }, storage = MemoryAppGrowStackStorage())
        assertEquals(404, assertFailsWith<AppGrowStackScreenBundleFailure> { AppGrowStackScreenBundleFetcher(failing).fetch(currentSha) }.status)
    }

    @Test
    fun offerWindowsAreSentUnderTheCampaignName() = runTest {
        val sent = mutableListOf<AppGrowStackRequest>()
        val stack = AppGrowStack("pk_x", emptyList(), installId = "A1", app = app, http = { sent += it; AppGrowStackResponse(503, ByteArray(0)) }, storage = MemoryAppGrowStackStorage())
        AppGrowStackOfferWindowServer(stack).clear()
        assertEquals("android/3.3.0/kotlin-app-campaign/${CampaignSdk.VERSION}", sent.single().headers["AppGrowStack-Client"])
    }

    private val price = """{"price":{"value":{"tier":"t4800","experiment":{"experiment":"pricing-tier-up","variant":"up","layer":"pricing","propensity":0.5}},"read_at":1}}"""

    private val store = FakeRemoteScreenPurchasing(products = mapOf("tier_4800" to listOf(RemoteScreenProduct("\$rc_annual", "pro.annual.4800", "¥4,800", "year"))))
    private val recorder = RecordingRemoteScreenSink()

    private suspend fun runtime(engine: CampaignEngine): Pair<CampaignRuntime, RemoteScreenHost> {
        val http = AppGrowStackHttp { request ->
            when (request.url.substringAfterLast("/")) {
                currentSha -> AppGrowStackResponse(200, current)
                darkSha -> AppGrowStackResponse(200, dark)
                else -> AppGrowStackResponse(503, ByteArray(0))
            }
        }
        val stack = AppGrowStack(
            "pk_x", emptyList(), AppGrowStackServer.Staging, installId = "A1", app = app, http = http, storage = MemoryAppGrowStackStorage(me = price), deviceId = "9774d56d682e549c",
            storefront = { "JP" },
        )
        val host = stack.remoteScreenHost(store, Files.createTempDirectory("screens").toFile(), recorder.record)
        val runtime = stack.campaignRuntime(engine, host, recorder.record)
        runtime.refresh()
        return runtime to host
    }

    private suspend fun RemoteScreenHost.request(placement: String): RemoteScreenRequest = assertNotNull(visibleResolver(placement, null, emptyMap()))

    @Test
    fun theCampaignDecidesAndThePriceTierPicksTheOffering() = runTest {
        val (runtime, host) = runtime(engine())
        val request = host.request("locked_feature")
        assertEquals("paywall_dark_gold_v1", request.screen.id)
        assertEquals("0.1.0", request.screen.minHost)
        assertEquals(RemoteScreenPresentation.SHEET, request.screen.presentation)
        assertEquals(RemoteScreenClose.END, request.screen.close)
        assertEquals(setOf("paywall_current_v1", "paywall_dark_gold_v1"), request.screens.keys)
        assertEquals("t4800" to "tier_4800", request.priceTier to request.offering)
        assertEquals("t4800", runtime.priceTier()?.id)
        assertNull(host.visibleResolver("trial_end", null, emptyMap()))
        assertTrue(host.bundles.has(currentSha) && host.bundles.has(darkSha))
        assertEquals("sdk_start", recorder.events.first().name)
        assertEquals(JsonPrimitive("appgrowstack"), recorder.events.first().params["sdk"])
    }

    @Test
    fun signalWhereShowsTheScreenOnlyAfterTheSignalItNames() = runTest {
        val engine = engine().also { it.refresh() }
        assertEquals(CampaignScreenDecision.None, engine.decideScreen("after_decline", signal = mapOf("placement" to CampaignValue.of("onboarding_end"))))
        assertEquals(CampaignScreenDecision.None, engine.decideScreen("after_decline"))
        val shown = engine.decideScreen("after_decline", signal = mapOf("placement" to CampaignValue.of("locked_feature")))
        assertEquals("after-decline-locked", assertIs<CampaignScreenDecision.Show>(shown).choice.campaign)
    }

    @Test
    fun showingAPricedPaywallSendsThePriceExposureBeforeScreenShown() = runTest {
        val (runtime, host) = runtime(engine())
        val choice = assertIs<CampaignScreenDecision.Show>(runtime.engine.decideScreen("locked_feature")).choice
        host.surfaces = { FakeRemoteScreenSurface(FakeRemoteScreenSurface.Behavior.Ready()) }
        val job = launch { runtime.present(choice) }
        val showing = host.presenting.first { it != null }!!
        assertTrue(host.awaitReady(showing))
        assertEquals(listOf("sdk_start", "experiment_exposed", "screen_shown", "paywall_shown"), recorder.events.map { it.name })
        val exposed = recorder.named("experiment_exposed").single().params
        assertEquals(JsonPrimitive("price"), exposed["surface"])
        assertEquals(JsonPrimitive("pricing.tier"), exposed["key"])
        assertNull(recorder.named("screen_shown").single().params["variant"])
        assertEquals(1, campaignEvents.events.count { it.name == "campaign_shown" })
        host.finish(showing, RemoteScreenResult.SKIPPED)
        job.join()
    }

    @Test
    fun theHostRecordsMissingSigningKeysOnceOnProduction() {
        fun recorded(keys: List<SigningKey>, server: AppGrowStackServer): List<JsonObject> {
            val recorder = RecordingRemoteScreenSink()
            AppGrowStack("pk_x", keys, server, "A1", app = app, storage = MemoryAppGrowStackStorage())
                .remoteScreenHost(store, Files.createTempDirectory("screens").toFile(), recorder.record)
            return recorder.events.filter { it.name == "sdk_misconfigured" }.map { it.params }
        }
        val missing = JsonObject(mapOf("sdk" to JsonPrimitive("appgrowstack"), "reason" to JsonPrimitive("signing_keys_missing")))
        assertEquals(listOf(missing), recorded(emptyList(), AppGrowStackServer.Production))
        assertEquals(emptyList(), recorded(emptyList(), AppGrowStackServer.Staging))
        assertEquals(emptyList(), recorded(listOf(SigningKey("k1", ByteArray(32))), AppGrowStackServer.Production))
    }
}
