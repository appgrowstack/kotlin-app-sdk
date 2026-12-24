package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.FakeRemoteScreenBundleFetcher
import com.appgrowstack.purchases.OfferingID
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOffering
import com.appgrowstack.purchases.StorePurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface.Behavior
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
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
    private val shaA = RemoteScreenBundles.sha256(pageA)
    private val shaB = RemoteScreenBundles.sha256(pageB)
    private val script = "A".repeat(43) + "="
    private val refB = RemoteScreenSpec("b", shaB, RemoteScreenKind.PAYWALL, script, "skip", "0.1.0")
    private val refA = RemoteScreenSpec("a", shaA, RemoteScreenKind.PAYWALL, script, "b", "0.1.0")
    private val request = RemoteScreenRequest(refA, mapOf("a" to refA, "b" to refB), "locked", campaign = "c1", offering = "o", setVersion = 3)
    private val book = RequestBook(mapOf("locked" to request))
    private val recorder = RecordingRemoteScreenSink()
    private val annual = RemoteScreenProduct("p1", "pro.annual", "¥4,800", "year")
    private var now = 1_000L
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }

    private suspend fun TestScope.screens(
        stored: Map<String, ByteArray> = mapOf(shaA to pageA, shaB to pageB),
        store: StorePurchasing = FakeRemoteScreenPurchasing(products = mapOf("o" to listOf(annual))),
    ): RemoteScreenHost {
        val bundles = RemoteScreenBundles(Files.createTempDirectory("run").toFile())
        bundles.prefetch(stored.keys.toList(), FakeRemoteScreenBundleFetcher(stored))
        return RemoteScreenHost(
            bundles = bundles,
            purchases = RemoteScreenPurchases(store), record = recorder.record, lang = { "ja" }, clock = clock, scope = backgroundScope,
        ).also(book::attach)
    }

    private suspend fun RemoteScreenHost.run(
        behaviors: Map<String, Behavior>,
        made: MutableList<FakeRemoteScreenSurface> = mutableListOf(),
        registeredAtMs: Long = now,
    ): RemoteScreenRun? {
        val plan = (open(book.request("locked"), registeredAtMs) as? RemoteScreenOpen.Ready)?.plan ?: return null
        return load(plan) { shown ->
            FakeRemoteScreenSurface(behaviors[shown.screen.id] ?: Behavior.Silent, warm = shown.screen.id == "a", advance = { now += it }, stepMs = 10)
                .also { made += it }
        }
    }

    private fun failures() = recorder.named("screen_failed").map {
        "${it.params["screen"]!!.jsonPrimitive.content}:${it.params["reason"]!!.jsonPrimitive.content}"
    }

    @Test
    fun aFailedOrEmptyReadKeepsTheProductsReadBefore() = runTest {
        val full = FakeRemoteScreenPurchasing(products = mapOf("o" to listOf(annual)))
        var answer: suspend (OfferingID) -> Result<PurchaseOffering> = full::offering
        val purchases = RemoteScreenPurchases(object : StorePurchasing by full {
            override suspend fun offering(id: OfferingID) = answer(id)
        })
        val read = purchases.products("o")
        assertEquals(listOf("p1"), read.map { it.packageId })
        answer = { Result.failure(PurchaseFailure.StoreUnavailable) }
        assertEquals(read, purchases.products("o"))
        answer = { Result.success(PurchaseOffering(it, emptyList())) }
        assertEquals(read, purchases.products("o"))
        assertEquals(emptyList(), purchases.products("other"))
    }

    @Test
    fun readyShowsTheFirstScreen() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.Ready())))
        assertEquals("a", run.plan.screen.id)
        assertEquals(RemoteScreenHostPhase.SHOWN, run.session.phase)
        assertEquals(emptyList(), failures())
        assertEquals(listOf<String?>("c1"), book.shown)
    }

    @Test
    fun aSilentScreenTimesOutAndFallsBack() = runTest {
        val made = mutableListOf<FakeRemoteScreenSurface>()
        val run = assertNotNull(screens().run(mapOf("b" to Behavior.Ready()), made))
        assertEquals("b", run.plan.screen.id)
        assertEquals(listOf("a:timeout"), failures())
        assertEquals(listOf(true, false), made.map { it.destroyed })
    }

    @Test
    fun aBrokenPageFallsBackAndEveryFailureEndsInTheApp() = runTest {
        val made = mutableListOf<FakeRemoteScreenSurface>()
        assertNull(screens().run(mapOf("a" to Behavior.Broken, "b" to Behavior.Broken), made))
        assertEquals(listOf("a:bridge_error", "b:bridge_error"), failures())
        assertEquals(listOf(true, true), made.map { it.destroyed })
    }

    @Test
    fun aMessageFromAnotherOriginOrFrameIsIgnored() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.ReadyFrom(RemoteScreenOrigin(true, "https://example.com")), "b" to Behavior.Ready())))
        assertEquals("b", run.plan.screen.id)
        assertEquals(listOf("a:timeout"), failures())
        assertFalse(RemoteScreenOrigin(false, RemoteScreenPage.ORIGIN).accepts())
        assertTrue(RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN + "/").accepts())
    }

    @Test
    fun aMissingBundleIsSkippedBeforeAnyWebView() = runTest {
        val made = mutableListOf<FakeRemoteScreenSurface>()
        val run = assertNotNull(screens(mapOf(shaB to pageB)).run(mapOf("b" to Behavior.Ready()), made))
        assertEquals("b", run.plan.screen.id)
        assertEquals(listOf("a:bundle_missing"), failures())
        assertEquals(1, made.size)
    }

    @Test
    fun readyIsTakenOnce() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.Ready())))
        run.receive("""{"id":2,"method":"ready"}""", RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN))
        assertEquals(1, recorder.named("screen_shown").size)
        assertEquals(listOf<String?>("c1"), book.shown)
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
        val props = RemoteScreenTimings(registeredAtMs = 0, readyAtMs = 50).props
        assertEquals(JsonNull, props["page_ms"])
        assertEquals(JsonPrimitive(50), props["ready_ms"])
    }

    @Test
    fun aScreenThatSellsNothingLoadsBeforePricesArriveAndGetsThemPushedLater() = runTest {
        val welcome = refA.copy(kind = RemoteScreenKind.FULLSCREEN)
        book.requests = mapOf("locked" to request.copy(screen = welcome, screens = mapOf("a" to welcome, "b" to refB)))
        val prices = CompletableDeferred<Unit>()
        val fake = FakeRemoteScreenPurchasing(products = mapOf("o" to listOf(annual)))
        val store = object : StorePurchasing by fake {
            override suspend fun offering(id: OfferingID): Result<PurchaseOffering> {
                prices.await()
                return fake.offering(id)
            }
        }
        val made = mutableListOf<FakeRemoteScreenSurface>()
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
        val reply = run.receive("""{"id":2,"method":"context"}""", RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN))
        assertEquals("""{"id":2,"ok":false,"error":"unknown_method"}""", reply)
    }

    @Test
    fun closingEndsTheRunOnce() = runTest {
        val run = assertNotNull(screens().run(mapOf("a" to Behavior.Ready())))
        val ends = mutableListOf<RemoteScreenResult>()
        run.onClose = { ends += it }
        run.close(RemoteScreenCloseHow.SWIPE)
        testScheduler.runCurrent()
        run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertEquals(listOf(RemoteScreenResult.CLOSED), ends)
        assertEquals(RemoteScreenHostPhase.CLOSED, run.session.phase)
        assertEquals(listOf<Pair<String?, RemoteScreenCloseHow>>("c1" to RemoteScreenCloseHow.SWIPE), book.closed)
    }
}
