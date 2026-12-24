package com.appgrowstack.stack.debug

import com.appgrowstack.campaign.CampaignContext
import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.InMemoryCampaignStorage
import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import com.appgrowstack.debug.MemoryDebugStorage
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.MemoryEntitlementStore
import com.appgrowstack.purchases.testing.FakeEntitlementServer
import com.appgrowstack.purchases.testing.FakePurchasing
import com.appgrowstack.campaign.RemoteScreenBundles
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackHttp
import com.appgrowstack.stack.AppGrowStackResponse
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import com.appgrowstack.stack.campaign.offerWindows
import com.appgrowstack.stack.campaign.paywall
import com.appgrowstack.stack.campaign.remoteScreenHost
import com.appgrowstack.stack.campaign.campaignRuntime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PaywallDebuggingTest {
    private val now = Instant.ofEpochMilli(1_800_000_000_000)
    private val requests = mutableListOf<String>()
    private val envelope = RemoteScreenBundles.sha256("<html>envelope</html>".toByteArray())
    private val offer = RemoteScreenBundles.sha256("<html>offer</html>".toByteArray())
    private val script = "A".repeat(43) + "="

    private val set = """
        {"schema_version":1,"project":"gamification-app","version":9,"published_at":1,"policy":{},"targets":{},
         "screens":{
           "envelope_v1":{"sha256":"$envelope","kind":"paywall","fallback":"skip","min_host":{"android":"0.1.0"},"facts":[],"bytes":20,"script_sha256":"$script"},
           "offer_v1":{"sha256":"$offer","kind":"paywall","fallback":"skip","min_host":{"android":"0.1.0"},"facts":[],"bytes":20,"script_sha256":"$script"}
         },
         "offerings":{"annual_offer":{"packages":[{"id":"${'$'}rc_annual","plan":"annual","android":{"product":"premium","base_plan":"annual-intro"}}]}},
         "entitlement":"premium",
         "placements":{"onboarding_end":{"fallback_gate":"purchase"}},
         "offers":[{"id":"annual_first_year","offering":"annual_offer","window_minutes":15}],
         "campaigns":[],"screen_campaigns":[{"id":"onboarding-end-hard","type":"screen","status":"active","placements":["onboarding_end"],
           "paywall":{"gate":"purchase","close_button":"never"},
           "flow":{"start":"envelope","steps":{
             "envelope":{"screen":"envelope_v1","next":{"open":"offer","close":"end"}},
             "offer":{"screen":"offer_v1","offer":"annual_first_year","next":{"close":"end"}}}},
           "layer":"onboarding-end-hard","holdout":null}]}
    """.trimIndent()

    private val http = AppGrowStackHttp { request ->
        requests += "${request.method} ${URI(request.url).path}"
        AppGrowStackResponse(503, ByteArray(0))
    }

    private val stack = AppGrowStack(
        publicKey = "pk_test",
        signingKeys = emptyList(),
        installId = "8c1f0000-0000-4000-8000-000000000000",
        app = AppGrowStackApp("1.2.0", "45", AppEnvironment(AppEnvironment.Reason.DEBUG_BUILD), "ja", "JP"),
        clock = Clock.fixed(now, ZoneOffset.UTC),
        storage = MemoryAppGrowStackStorage(deviceId = "device"),
        http = http,
    )

    private suspend fun engine() = CampaignEngine(
        context = CampaignContext(appVersion = "1.2.0", build = "45", channel = "play", lang = "ja", region = "JP"),
        person = { "user-6" }, placements = emptyList(), storage = InMemoryCampaignStorage(), record = CampaignEventRecorder().record,
        fetcher = FakeCampaignSetFetcher().apply { enqueueSet(set) }, clock = FakeCampaignClock(0),
    ).also { it.refresh() }

    @Test
    fun theOfferBoardReadsTheWindowsOnTheClockTheMenuMoves() = runTest {
        val windows = stack.offerWindows(engine())
        windows.open("annual_first_year")
        val board = OfferWindowsDebugging(windows)
        assertEquals("open", board.offers().single().state)
        assertEquals(now.plusSeconds(900), board.offers().single().endsAt)
        assertEquals(false, board.offers().single().synced)
        assertTrue("PUT /v1/pricing/offer-windows/annual_first_year" in requests)
        stack.clock.offsetSeconds = 16 * 60
        assertEquals("expired", board.offers().single().state)
        board.clear(server = false)
        assertEquals(emptyList(), board.offers())
    }

    @Test
    fun theMenuShowsThePaywallGateItsStepsAndWhyItWouldShow() = runTest {
        val engine = engine()
        val purchasing = FakePurchasing()
        val entitlements = EntitlementResolver(purchasing, FakeEntitlementServer(), MemoryEntitlementStore(), { now })
        val host = stack.remoteScreenHost(purchasing, Files.createTempDirectory("debug-paywall").toFile(), record = {})
        val paywall = stack.paywall(stack.campaignRuntime(engine, host, record = {}), host, entitlements, record = {})
        paywall.offerWindows.open("annual_first_year")
        val debug = stack.debugMenu(MemoryDebugStorage(), campaignEngine = { engine }, paywall = { paywall }, scope = backgroundScope, exit = {})
        val campaigns = assertIs<PaywallDebugging>(debug.host.campaigns())
        assertEquals("purchase", campaigns.campaigns().single().paywall)
        assertEquals(listOf("envelope", "offer"), campaigns.steps("onboarding-end-hard"))
        assertEquals(false, campaigns.presentCampaign("onboarding-end-hard", "missing"))
        assertEquals(false, campaigns.presentScreen("missing", null))
        val why = campaigns.explain("onboarding_end").single()
        assertEquals(JsonPrimitive("campaign"), why["shown"])
        assertEquals(JsonPrimitive("purchase"), why["gate"])
        assertEquals(JsonPrimitive(false), why["close_button_shown"])
        assertEquals(listOf("annual_first_year"), debug.snapshot().offers.map { it.id })
    }
}
