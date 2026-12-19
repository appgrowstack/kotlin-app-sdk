package com.appgrowstack.screens

import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.testing.FakeScreenDecider
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.screens.testing.FakeScreenPurchasing
import com.appgrowstack.screens.testing.FakeScreenSurface
import com.appgrowstack.screens.testing.FakeScreenSurface.Behavior
import com.appgrowstack.screens.testing.ScreenEventRecorder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenRunTest {
    private val pageA = "<html>a</html>".toByteArray()
    private val pageB = "<html>b</html>".toByteArray()
    private val shaA = ScreenBundleStore.sha256(pageA)
    private val shaB = ScreenBundleStore.sha256(pageB)
    private val script = "A".repeat(43) + "="
    private val refB = ScreenBundleRef("b", shaB, ScreenKind.PAYWALL, script, "skip", "0.1.0")
    private val refA = ScreenBundleRef("a", shaA, ScreenKind.PAYWALL, script, "b", "0.1.0")
    private val decider = FakeScreenDecider(mapOf("locked" to ScreenDecision.Show("c1", refA, mapOf("a" to refA, "b" to refB), 3, offering = "o")))
    private val recorder = ScreenEventRecorder()
    private val annual = ScreenProduct("p1", "pro.annual", "¥4,800", "year")
    private var now = 1_000L
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }

    private suspend fun TestScope.screens(
        stored: Map<String, ByteArray> = mapOf(shaA to pageA, shaB to pageB),
        store: StorePurchasing = FakeScreenPurchasing(products = mapOf("o" to listOf(annual))),
    ): RemoteScreens {
        val bundles = ScreenBundleStore(Files.createTempDirectory("run").toFile())
        bundles.prefetch(stored.keys.toList(), FakeScreenBundleSource(stored))
        return RemoteScreens(
            decider = decider, placements = listOf(ScreenPlacement("locked", setOf(ScreenKind.PAYWALL, ScreenKind.FULLSCREEN), emptySet())), bundles = bundles,
            purchases = ScreenPurchases(store), record = recorder.record, lang = { "ja" }, clock = clock, scope = backgroundScope,
        )
    }

    private suspend fun RemoteScreens.run(
        behaviors: Map<String, Behavior>,
        made: MutableList<FakeScreenSurface> = mutableListOf(),
        registeredAtMs: Long = now,
    ): ScreenRun? {
        val plan = (open("locked", registeredAtMs = registeredAtMs) as? ScreenOpen.Ready)?.plan ?: return null
        return load(plan) { shown ->
            FakeScreenSurface(behaviors[shown.screen.id] ?: Behavior.Silent, warm = shown.screen.id == "a", advance = { now += it }, stepMs = 10)
                .also { made += it }
        }
    }

    private fun failures() = recorder.named("screen_failed").map {
        "${it.params["screen"]!!.jsonPrimitive.content}:${it.params["reason"]!!.jsonPrimitive.content}"
    }

    @Test
    fun readyShowsTheFirstScreen() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.Ready())))
        assertEquals("a", run.plan.screen.id)
        assertEquals(ScreenPhase.SHOWN, run.session.phase)
        assertEquals(emptyList(), failures())
        assertEquals(listOf("c1"), decider.shown)
    }

    @Test
    fun aSilentScreenTimesOutAndFallsBack() = runTest {
        val made = mutableListOf<FakeScreenSurface>()
        val run = assertNotNull(screens().run(mapOf("b" to Behavior.Ready()), made))
        assertEquals("b", run.plan.screen.id)
        assertEquals(listOf("a:timeout"), failures())
        assertEquals(listOf(true, false), made.map { it.destroyed })
    }

    @Test
    fun aBrokenPageFallsBackAndEveryFailureEndsInTheApp() = runTest {
        val made = mutableListOf<FakeScreenSurface>()
        assertNull(screens().run(mapOf("a" to Behavior.Broken, "b" to Behavior.Broken), made))
        assertEquals(listOf("a:bridge_error", "b:bridge_error"), failures())
        assertEquals(listOf(true, true), made.map { it.destroyed })
    }

    @Test
    fun aMessageFromAnotherOriginOrFrameIsIgnored() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.ReadyFrom(ScreenOrigin(true, "https://example.com")), "b" to Behavior.Ready())))
        assertEquals("b", run.plan.screen.id)
        assertEquals(listOf("a:timeout"), failures())
        assertFalse(ScreenOrigin(false, ScreenPage.ORIGIN).accepts())
        assertTrue(ScreenOrigin(true, ScreenPage.ORIGIN + "/").accepts())
    }

    @Test
    fun aMissingBundleIsSkippedBeforeAnyWebView() = runTest {
        val made = mutableListOf<FakeScreenSurface>()
        val run = assertNotNull(screens(mapOf(shaB to pageB)).run(mapOf("b" to Behavior.Ready()), made))
        assertEquals("b", run.plan.screen.id)
        assertEquals(listOf("a:bundle_missing"), failures())
        assertEquals(1, made.size)
    }

    @Test
    fun readyIsTakenOnce() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.Ready())))
        run.receive("""{"id":2,"method":"ready"}""", ScreenOrigin(true, ScreenPage.ORIGIN))
        assertEquals(1, recorder.named("screen_shown").size)
        assertEquals(listOf("c1"), decider.shown)
    }

    @Test
    fun theShownEventCarriesEveryStepSinceRegister() = runTest {
        assertNotNull(screens().run(mapOf("a" to Behavior.Ready()), registeredAtMs = 900))
        val props = recorder.named("screen_shown").single().params
        assertEquals(JsonPrimitive(100), props["prepare_ms"])
        assertEquals(JsonPrimitive(100), props["webview_ms"])
        assertEquals(JsonPrimitive(110), props["page_ms"])
        assertEquals(JsonPrimitive(120), props["bridge_ms"])
        assertEquals(JsonPrimitive(120), props["ready_ms"])
        assertEquals(JsonPrimitive(true), props["warm"])
    }

    @Test
    fun aStepThatNeverHappenedIsNull() {
        val props = ScreenTimings(registeredAtMs = 0, readyAtMs = 50).props
        assertEquals(JsonNull, props["page_ms"])
        assertEquals(JsonPrimitive(50), props["ready_ms"])
    }

    @Test
    fun aScreenThatSellsNothingLoadsBeforePricesArriveAndGetsThemPushedLater() = runTest {
        val welcome = refA.copy(kind = ScreenKind.FULLSCREEN)
        decider.decisions = mapOf("locked" to ScreenDecision.Show("c1", welcome, mapOf("a" to welcome, "b" to refB), 3, offering = "o"))
        val prices = CompletableDeferred<Unit>()
        val fake = FakeScreenPurchasing(products = mapOf("o" to listOf(annual)))
        val store = object : StorePurchasing by fake {
            override suspend fun offering(id: OfferingID): Result<PurchaseOffering> {
                prices.await()
                return fake.offering(id)
            }
        }
        val made = mutableListOf<FakeScreenSurface>()
        assertNotNull(screens(store = store).run(mapOf("a" to Behavior.Ready()), made))
        assertFalse(prices.isCompleted)
        assertEquals(JsonArray(emptyList()), made.single().context!!["products"])
        prices.complete(Unit)
        testScheduler.runCurrent()
        val push = made.single().pushes.single()
        assertEquals(JsonPrimitive("update"), push["push"])
        assertTrue(push["context"].toString().contains("pro.annual"))
    }

    @Test
    fun thePageNoLongerAsksForItsValues() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.Ready())))
        val reply = run.receive("""{"id":2,"method":"context"}""", ScreenOrigin(true, ScreenPage.ORIGIN))
        assertEquals("""{"id":2,"ok":false,"error":"unknown_method"}""", reply)
    }

    @Test
    fun closingEndsTheRunOnce() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.Ready())))
        val ends = mutableListOf<ScreenResult>()
        run.onClose = { ends += it }
        run.close(ScreenCloseHow.SWIPE)
        testScheduler.runCurrent()
        run.close(ScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertEquals(listOf(ScreenResult.CLOSED), ends)
        assertEquals(ScreenPhase.CLOSED, run.session.phase)
        assertEquals(listOf("c1" to ScreenCloseHow.SWIPE), decider.closed)
    }
}
