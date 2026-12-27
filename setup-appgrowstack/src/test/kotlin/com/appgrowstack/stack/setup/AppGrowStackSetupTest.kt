package com.appgrowstack.stack.setup

import com.appgrowstack.analytics.AnalyticsClient
import com.appgrowstack.analytics.AnalyticsEvent
import com.appgrowstack.analytics.AnalyticsValue
import com.appgrowstack.campaign.CampaignEvent
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.campaign.RemoteScreenEvent
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.links.AppRoute
import com.appgrowstack.links.AppRouteDestination
import com.appgrowstack.links.AppRoutes
import com.appgrowstack.links.Attribution
import com.appgrowstack.links.AttributionReporter
import com.appgrowstack.links.AttributionResolution
import com.appgrowstack.links.InMemoryAppLinksStorage
import com.appgrowstack.links.InMemoryAttributionStorage
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackActivity
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.MemoryAppGrowStackStorage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppGrowStackSetupTest {
    private val stack = AppGrowStack(
        "pk_x", emptyList(), AppGrowStackServer.Staging, "A1", storage = MemoryAppGrowStackStorage(),
        app = AppGrowStackApp("3.3.0", "1", AppEnvironment(AppEnvironment.Reason.PLAY_STORE), "ja"),
    )
    private val tracked = mutableListOf<AnalyticsEvent>()
    private val analytics = AnalyticsClient { tracked += it }

    private class Named(override val name: String, override val parameters: Map<String, AnalyticsValue> = emptyMap()) : AnalyticsEvent

    private fun text(value: String) = AnalyticsValue.Text(value)

    @Test
    fun theCampaignRecordTracksTheEventAndRemembersShownCampaigns() {
        val record = AppGrowStackSetup(stack).campaignRecord(analytics)
        val shown = mapOf("campaign" to CampaignValue.of("year-one"), "set_version" to CampaignValue.of(7))
        record(CampaignEvent("campaign_shown", shown + ("propensity" to CampaignValue.of(0.5))))
        record(CampaignEvent("campaign_dismissed", shown))
        assertEquals(listOf("campaign_shown", "campaign_dismissed"), tracked.map { it.name })
        assertEquals(AnalyticsValue.Number(0.5), tracked.first().parameters["propensity"])
        assertEquals(listOf("year-one" to 7), stack.activity.campaigns.map { it.campaign to it.setVersion })
    }

    @Test
    fun theRemoteScreenRecordKeepsOnlyScalarProps() {
        AppGrowStackSetup(stack).remoteScreenRecord(analytics)(
            RemoteScreenEvent("paywall_shown", buildJsonObject {
                put("nth", 2); put("screen", "a"); put("warm", true); put("extra", JsonNull); put("list", JsonArray(emptyList()))
            }),
        )
        assertEquals(mapOf("nth" to text("2_2"), "screen" to text("a"), "warm" to AnalyticsValue.Flag(true)), tracked.single().parameters)
    }

    @Test
    fun thePaywallCountIsSentAsTheBandOfTheCommonCatalog() {
        val record = AppGrowStackSetup(stack).remoteScreenRecord(analytics)
        listOf(0, 1, 10, 11, 40).forEach { nth -> record(RemoteScreenEvent("paywall_shown", buildJsonObject { put("nth", nth) })) }
        assertEquals(listOf("0", "1_1", "10_10", "11_plus", "11_plus").map(::text), tracked.map { it.parameters["nth"] })
    }

    @Test
    fun theTapPassesAppEventsToCampaignsAndActivityButNotTheSdksOwn() {
        val seen = mutableListOf<String>()
        val tap = AppGrowStackSetup(stack).tap
        tap.track(Named("before_connect"))
        tap.connect({ name, _ -> seen += name }, stack.activity)
        tap.track(Named("habit_checked", mapOf("count" to AnalyticsValue.Count(3))))
        for (own in listOf("campaign_shown", "screen_action", "survey_answered", "sdk_start", "app_updated")) tap.track(Named(own))
        tap.track(Named("screen_viewed", mapOf("screen" to text("home"))))
        for (kind in listOf("store_page", "app", "deferred")) tap.track(Named("link_opened", mapOf("kind" to text(kind))))
        assertEquals(listOf("habit_checked", "screen_viewed", "link_opened", "link_opened"), seen)
        assertEquals(setOf("habit_checked", "link_opened"), stack.activity.events.map { it.name }.toSet())
        assertEquals(AppGrowStackActivity.Value.Integer(3), stack.activity.events.single { it.name == "habit_checked" }.props["count"])
    }

    private fun attribution(asked: () -> Unit) = AttributionReporter(
        "a1", "3.3.0",
        resolver = {
            asked()
            AttributionResolution.Decided(Attribution(Attribution.MatchedBy.OPENED_URL, "x", destination = AppRouteDestination("rewards")))
        },
        storage = InMemoryAttributionStorage(), sleep = {},
    )

    @Test
    fun startCapturesOnceAndDeliversTheAttributionToTheLinks() = runTest {
        var captured = 0
        var asked = 0
        val setup = AppGrowStackSetup(stack, attribution = attribution { asked++ }, startCapture = { captured++ })
        val opened = mutableListOf<String>()
        val links = setup.links(AppRoutes("example.com", routes = listOf(AppRoute("rewards", "rewards"))), analytics, InMemoryAppLinksStorage())
        links.register("rewards") { opened += it.route }
        setup.refresh()
        assertFalse(setup.started)
        assertEquals(0, asked)
        setup.start()
        setup.start()
        assertTrue(setup.started)
        assertEquals(listOf(1, 1), listOf(captured, asked))
        assertEquals(listOf("rewards"), opened)
        assertEquals(mapOf("kind" to text("deferred"), "route" to text("rewards")), tracked.single().parameters)
        assertEquals(CampaignValue.of("rewards"), links.campaignFacts["last_link_route"])
    }

    @Test
    fun withoutAKeyEverythingStillRuns() = runTest {
        val setup = AppGrowStackSetup(stack = null)
        setup.start()
        setup.campaignRecord(analytics)(CampaignEvent("campaign_shown", emptyMap()))
        setup.tap.track(Named("habit_checked"))
        assertEquals(listOf("campaign_shown"), tracked.map { it.name })
        assertEquals(emptyMap(), setup.tap.sessionProps)
    }
}
