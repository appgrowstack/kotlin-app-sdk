package com.appgrowstack.campaign

import kotlinx.coroutines.async
import com.appgrowstack.campaign.testing.FakeRemoteScreenBundleFetcher
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface.Behavior
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenDeclineTest {
    private val pageA = "<html>a</html>".toByteArray()
    private val pageB = "<html>offer</html>".toByteArray()
    private val shaA = RemoteScreenBundles.sha256(pageA)
    private val shaB = RemoteScreenBundles.sha256(pageB)
    private val script = "A".repeat(43) + "="
    private val paywall = RemoteScreenSpec("paywall_a", shaA, RemoteScreenKind.PAYWALL, script, "skip", "0.1.0")
    private val offer = RemoteScreenSpec("paywall_offer", shaB, RemoteScreenKind.PAYWALL, script, "skip", "0.1.0", facts = listOf("paywall_declines"))
    private val set = ScreenSet(
        listOf(paywall, offer),
        listOf(
            ScreenSet.campaign("paywall-locked", "locked", ScreenSet.screen("paywall_a")),
            ScreenSet.campaign("offer-after-decline", "after_decline", ScreenSet.screen("paywall_offer")),
        ),
        mapOf("pricing" to """{"tiers":[{"id":"t","offering":"o","default":true}]}"""),
    )
    private val recorder = RecordingRemoteScreenSink()
    private val yearly = RemoteScreenProduct("p1", "pro.annual", "¥4,800", "year")
    private val store = FakeRemoteScreenPurchasing(products = mapOf("o" to listOf(yearly)))
    private var now = 1_000L
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }

    private class Built(val screens: RemoteScreenHost, val runtime: CampaignRuntime)

    private suspend fun TestScope.build(): Built {
        val bundles = RemoteScreenBundles(Files.createTempDirectory("decline").toFile())
        bundles.prefetch(listOf(shaA, shaB), FakeRemoteScreenBundleFetcher(mapOf(shaA to pageA, shaB to pageB)))
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val screens = RemoteScreenHost(
            bundles = bundles, purchases = store.purchases, record = recorder.record, lang = { "ja" }, clock = clock,
            callbacks = dispatcher, scope = backgroundScope,
        ).apply { surfaces = { FakeRemoteScreenSurface(Behavior.Ready(), advance = { now += it }, stepMs = 10) } }
        return Built(screens, CampaignRuntime(set.engine(backgroundScope), screens))
    }

    private suspend fun Built.shown(placement: String): RemoteScreenShowing {
        val presentation = screens.presenting.first { it?.plan?.request?.placement == placement }!!
        screens.sheetStarted(presentation)
        assertTrue(screens.awaitReady(presentation))
        return presentation
    }

    private fun signals(name: String) = set.recorder.named(name)

    @Test
    fun closingARemotePaywallWithoutBuyingSendsTheSignalAndOpensAfterDecline() = runTest {
        val built = build()
        val result = async { built.runtime.register("locked", source = "limit") }
        val first = built.shown("locked")
        built.screens.step(first.run.session, RemoteScreenHostInput.Message(now, """{"id":9,"method":"track","args":{"name":"plan_selected"}}"""))
        now += 4_260
        first.run.close(RemoteScreenCloseHow.SWIPE)
        val followUp = built.shown("after_decline")
        assertEquals("limit", followUp.plan.source)
        assertEquals(mapOf("paywall_declines" to JsonPrimitive(1)), followUp.plan.facts)
        val signal = signals("paywall_declined").first().params
        assertEquals(CampaignValue.of("locked"), signal["placement"])
        assertEquals(CampaignValue.of("paywall-locked"), signal["campaign"])
        assertEquals(CampaignValue.of("swipe_down"), signal["via"])
        followUp.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(CampaignPlacementResult.CLOSED, result.await())
        assertEquals(2, built.runtime.engine.paywallDeclines)
        assertNull(built.screens.presenting.value)
    }

    @Test
    fun aCancelledPurchaseIsAnAbandonAndAsksForAfterAbandon() = runTest {
        store.purchaseOutcome = PurchaseOutcome.Cancelled
        set.campaigns = listOf(
            ScreenSet.campaign("paywall-locked", "locked", ScreenSet.screen("paywall_a")),
            ScreenSet.campaign("offer-after-abandon", "after_abandon", ScreenSet.screen("paywall_offer")),
        )
        val built = build()
        val result = async { built.runtime.register("locked") }
        val first = built.shown("locked")
        built.screens.step(first.run.session, RemoteScreenHostInput.Message(now, """{"id":2,"method":"purchase","args":{"packageId":"p1"}}"""))
        first.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        built.shown("after_abandon").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(CampaignPlacementResult.CLOSED, result.await())
        assertEquals(CampaignValue.of("yearly"), signals("paywall_purchase_abandoned").single().params["product"])
    }

    @Test
    fun theAppsOwnPaywallReportsItsCloseAndTheSDKOpensTheFollowUp() = runTest {
        val built = build()
        val result = async { built.runtime.paywallClosed(CampaignPaywallClose("settings", CampaignPaywallOutcome.Declined, 2.0), source = "settings") }
        built.shown("after_decline").run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        assertEquals(CampaignPlacementResult.CLOSED, result.await())
        assertEquals(CampaignValue.of("settings"), signals("paywall_declined").first().params["placement"])
    }

    @Test
    fun aPurchaseIsNotADeclineAndDecliningAFollowUpOpensNothingMore() = runTest {
        val built = build()
        assertEquals(CampaignPlacementResult.SKIPPED, built.runtime.paywallClosed(CampaignPaywallClose("settings", CampaignPaywallOutcome.Purchased, 2.0)))
        assertEquals(CampaignPlacementResult.SKIPPED, built.runtime.paywallClosed(CampaignPaywallClose("after_decline", CampaignPaywallOutcome.Declined, 2.0)))
        assertEquals(1, signals("paywall_declined").size)
        assertNull(built.screens.presenting.value)
    }

    @Test
    fun theSignalCarriesWhatTheCatalogAsksFor() {
        val declined = CampaignPaywallClose("settings", CampaignPaywallOutcome.Declined, 4.26, "c", "s", planSelected = true, via = CampaignPaywallVia.CLOSE_BUTTON).signal!!
        assertEquals("paywall_declined", declined.event.name)
        assertEquals(mapOf(
            "placement" to CampaignValue.of("settings"), "campaign" to CampaignValue.of("c"), "screen" to CampaignValue.of("s"),
            "plan_selected" to CampaignValue.of(true), "seconds" to CampaignValue.of(4.3), "via" to CampaignValue.of("close_button"),
        ), declined.props)
        val failed = CampaignPaywallClose("settings", CampaignPaywallOutcome.Failed("monthly"), 1.0).signal!!
        assertEquals("after_fail", failed.placement)
        assertEquals(mapOf("placement" to CampaignValue.of("settings"), "product" to CampaignValue.of("monthly")), failed.props)
        assertNull(CampaignPaywallClose("settings", CampaignPaywallOutcome.Pending, 1.0).signal)
    }
}
