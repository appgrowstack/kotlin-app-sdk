package com.appgrowstack.screens

import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.testing.FakeScreenDecider
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.screens.testing.FakeScreenPurchasing
import com.appgrowstack.screens.testing.FakeScreenSurface
import com.appgrowstack.screens.testing.FakeScreenSurface.Behavior
import com.appgrowstack.screens.testing.ScreenEventRecorder
import kotlinx.coroutines.CompletableDeferred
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
    private val shaA = ScreenBundleStore.sha256(pageA)
    private val shaB = ScreenBundleStore.sha256(pageB)
    private val script = "A".repeat(43) + "="
    private val paywall = ScreenBundleRef("paywall_a", shaA, ScreenKind.PAYWALL, script, "skip", "0.1.0")
    private val offer = ScreenBundleRef("paywall_offer", shaB, ScreenKind.PAYWALL, script, "skip", "0.1.0", facts = listOf("paywall_declines"))
    private val decider = FakeScreenDecider(mapOf(
        "locked" to ScreenDecision.Show("paywall-locked", paywall, mapOf(paywall.id to paywall), 3, offering = "o"),
        "after_decline" to ScreenDecision.Show("offer-after-decline", offer, mapOf(offer.id to offer), 3, offering = "o"),
    ))
    private val recorder = ScreenEventRecorder()
    private val yearly = ScreenProduct("p1", "pro.annual", "¥4,800", "year")
    private val store = FakeScreenPurchasing(products = mapOf("o" to listOf(yearly)))
    private var now = 1_000L
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }

    private suspend fun TestScope.screens(): RemoteScreens {
        val bundles = ScreenBundleStore(Files.createTempDirectory("decline").toFile())
        bundles.prefetch(listOf(shaA, shaB), FakeScreenBundleSource(mapOf(shaA to pageA, shaB to pageB)))
        return RemoteScreens(
            decider = decider, placements = listOf(ScreenPlacement("locked", setOf(ScreenKind.PAYWALL))), bundles = bundles,
            purchases = store.purchases, record = recorder.record, lang = { "ja" }, clock = clock,
            callbacks = UnconfinedTestDispatcher(testScheduler), scope = backgroundScope,
        ).apply { surfaces = { FakeScreenSurface(Behavior.Ready(), advance = { now += it }, stepMs = 10) } }
    }

    private suspend fun RemoteScreens.shown(placement: String, onResult: (ScreenResult) -> Unit = {}): ScreenPresentation {
        if (placement == "locked") register(placement, source = "limit", onResult = onResult)
        val presentation = presenting.first { it?.plan?.placement?.name == placement }!!
        sheetStarted(presentation)
        assertTrue(awaitReady(presentation))
        return presentation
    }

    @Test
    fun closingARemotePaywallWithoutBuyingSendsTheSignalAndOpensAfterDecline() = runTest {
        val screens = screens()
        val result = CompletableDeferred<ScreenResult>()
        val first = screens.shown("locked") { result.complete(it) }
        screens.step(first.run.session, ScreenInput.Message(now, """{"id":9,"method":"track","args":{"name":"plan_selected"}}"""))
        now += 4_260
        first.run.close(ScreenCloseHow.SWIPE)
        testScheduler.runCurrent()
        val followUp = screens.shown("after_decline")
        assertEquals("limit", followUp.plan.source)
        assertEquals(mapOf("paywall_declines" to JsonPrimitive(1)), followUp.plan.facts)
        val signal = recorder.named("paywall_declined").first().params
        assertEquals(JsonPrimitive("locked"), signal["placement"])
        assertEquals(JsonPrimitive("paywall-locked"), signal["campaign"])
        assertEquals(JsonPrimitive("swipe_down"), signal["via"])
        assertEquals("after_decline" to signal.toMap(), decider.signals.single())
        followUp.run.close(ScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertEquals(ScreenResult.CLOSED, result.await())
        assertEquals(2, decider.declines)
        assertNull(screens.presenting.value)
    }

    @Test
    fun aCancelledPurchaseIsAnAbandonAndAsksForAfterAbandon() = runTest {
        store.purchaseOutcome = PurchaseOutcome.Cancelled
        val screens = screens()
        val first = screens.shown("locked")
        screens.step(first.run.session, ScreenInput.Message(now, """{"id":2,"method":"purchase","args":{"packageId":"p1"}}"""))
        first.run.close(ScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertEquals(JsonPrimitive("yearly"), recorder.named("paywall_purchase_abandoned").single().params["product"])
        assertEquals(listOf("after_abandon"), decider.signals.map { it.first })
    }

    @Test
    fun theAppsOwnPaywallReportsItsCloseAndTheSDKOpensTheFollowUp() = runTest {
        val screens = screens()
        val result = CompletableDeferred<ScreenResult>()
        screens.paywallClosed(ScreenPaywallClose("settings", ScreenPaywallOutcome.Declined, 2.0), source = "settings") { result.complete(it) }
        val followUp = screens.shown("after_decline")
        followUp.run.close(ScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertEquals(ScreenResult.CLOSED, result.await())
        assertEquals(JsonPrimitive("settings"), recorder.named("paywall_declined").first().params["placement"])
    }

    @Test
    fun aPurchaseIsNotADeclineAndDecliningAFollowUpOpensNothingMore() = runTest {
        val screens = screens()
        val purchased = CompletableDeferred<ScreenResult>()
        screens.paywallClosed(ScreenPaywallClose("settings", ScreenPaywallOutcome.Purchased, 2.0)) { purchased.complete(it) }
        assertEquals(ScreenResult.SKIPPED, purchased.await())
        val again = CompletableDeferred<ScreenResult>()
        screens.paywallClosed(ScreenPaywallClose("after_decline", ScreenPaywallOutcome.Declined, 2.0)) { again.complete(it) }
        assertEquals(ScreenResult.SKIPPED, again.await())
        assertEquals(1, recorder.named("paywall_declined").size)
        assertEquals(emptyList(), decider.signals.toList())
    }

    @Test
    fun theSignalCarriesWhatTheCatalogAsksFor() {
        val declined = ScreenPaywallClose("settings", ScreenPaywallOutcome.Declined, 4.26, "c", "s", planSelected = true, via = ScreenPaywallVia.CLOSE_BUTTON).signal!!
        assertEquals("paywall_declined", declined.event.name)
        assertEquals(mapOf(
            "placement" to JsonPrimitive("settings"), "campaign" to JsonPrimitive("c"), "screen" to JsonPrimitive("s"),
            "plan_selected" to JsonPrimitive(true), "seconds" to JsonPrimitive(4.3), "via" to JsonPrimitive("close_button"),
        ), declined.props)
        val failed = ScreenPaywallClose("settings", ScreenPaywallOutcome.Failed("monthly"), 1.0).signal!!
        assertEquals("after_fail", failed.placement)
        assertEquals(mapOf("placement" to JsonPrimitive("settings"), "product" to JsonPrimitive("monthly")), failed.props)
        assertNull(ScreenPaywallClose("settings", ScreenPaywallOutcome.Pending, 1.0).signal)
    }
}
