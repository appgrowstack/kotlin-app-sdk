package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.FakeRemoteScreenBundleFetcher
import com.appgrowstack.campaign.testing.FakeRemoteScreenPurchasing
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface
import com.appgrowstack.campaign.testing.FakeRemoteScreenSurface.Behavior
import com.appgrowstack.campaign.testing.RecordingRemoteScreenSink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HeldScreensTest {
    private val pageA = "<html>a</html>".toByteArray()
    private val pageB = "<html>b</html>".toByteArray()
    private val shaA = RemoteScreenBundles.sha256(pageA)
    private val shaB = RemoteScreenBundles.sha256(pageB)
    private val script = "A".repeat(43) + "="
    private val refB = RemoteScreenSpec("b", shaB, RemoteScreenKind.PAYWALL, script, "skip", "0.1.0")
    private val refA = RemoteScreenSpec("a", shaA, RemoteScreenKind.PAYWALL, script, "b", "0.1.0", facts = listOf("streak"))
    private val show = RemoteScreenRequest(refA, mapOf("a" to refA, "b" to refB), "locked", campaign = "c1", offering = "o", setVersion = 3)
    private val book = RequestBook(mapOf("locked" to show, "settings" to show.copy(campaign = "c2", setVersion = 4)))
    private val recorder = RecordingRemoteScreenSink()
    private val annual = RemoteScreenProduct("p1", "pro.annual", "¥4,800", "year")
    private val made = mutableListOf<FakeRemoteScreenSurface>()
    private var now = 1_000L
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }

    private suspend fun TestScope.screens(
        behaviors: Map<String, Behavior> = mapOf("a" to Behavior.Ready()),
        stored: Map<String, ByteArray> = mapOf(shaA to pageA, shaB to pageB),
        server: RemoteScreenBundleFetching? = null,
    ): RemoteScreenHost {
        val bundles = RemoteScreenBundles(Files.createTempDirectory("held").toFile())
        bundles.prefetch(stored.keys.toList(), FakeRemoteScreenBundleFetcher(stored))
        return RemoteScreenHost(
            bundles = bundles,
            purchases = FakeRemoteScreenPurchasing(products = mapOf("o" to listOf(annual))).purchases, record = recorder.record, lang = { "ja" }, clock = clock,
            callbacks = UnconfinedTestDispatcher(testScheduler), scope = backgroundScope, bundleFetcher = server,
        ).apply {
            book.attach(this)
            surfaces = { plan ->
                FakeRemoteScreenSurface(behaviors[plan.screen.id] ?: Behavior.Silent, advance = { now += it }, stepMs = 10).also { made += it }
            }
        }
    }

    private suspend fun TestScope.tapped(
        screens: RemoteScreenHost,
        placement: String = "locked",
        facts: Map<String, JsonPrimitive> = emptyMap(),
        onResult: (RemoteScreenResult) -> Unit = {},
    ): RemoteScreenShowing {
        book.present(backgroundScope, screens, placement, facts, onResult)
        return screens.presenting.first { it != null }!!
    }

    private suspend fun TestScope.shown(screens: RemoteScreenHost, placement: String = "locked", facts: Map<String, JsonPrimitive> = emptyMap()): RemoteScreenShowing {
        val presentation = tapped(screens, placement, facts)
        screens.sheetStarted(presentation)
        assertTrue(screens.awaitReady(presentation))
        return presentation
    }

    private fun TestScope.closed(screens: RemoteScreenHost, presentation: RemoteScreenShowing) {
        presentation.run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertNull(screens.presenting.value)
    }

    private fun names() = recorder.events.map { it.name }


    private val key get() = RemoteScreenHeldKey(shaA, "ja", "o")

    @Test
    fun aHeldScreenRecordsNothingUntilItIsShown() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.heldRun(book.request("locked")))
        assertTrue(run.isHeld)
        assertTrue(run.isReady)
        assertEquals(emptyList(), names())
        assertEquals(emptyList(), book.shown)

        now += 5_000
        val presentation = shown(screens)
        assertSame(run, presentation.run)
        assertEquals(listOf("screen_shown", "paywall_shown"), names())
        assertEquals(listOf<String?>("c1"), book.shown)
        val props = recorder.named("screen_shown").single().params
        assertEquals(JsonPrimitive(true), props["prepared"])
        assertEquals(JsonPrimitive(0), props["ready_ms"])
        assertEquals(JsonPrimitive(1), recorder.named("paywall_shown").single().params["nth"])
        testScheduler.runCurrent()
        assertEquals(1, made.single().resumed)
    }

    @Test
    fun thePageGetsItsValuesBeforeItsScriptRuns() = runTest {
        val screens = screens()
        assertNotNull(screens.heldRun(book.request("locked", mapOf("streak" to JsonPrimitive(3), "other" to JsonPrimitive(1)))))
        val context = assertNotNull(made.single().context)
        assertEquals(JsonObject(mapOf("streak" to JsonPrimitive(3))), context["facts"])
        assertEquals(JsonPrimitive("locked"), context["placement"])
        assertEquals("pro.annual", context["products"].toString().substringAfter("\"product_id\":\"").substringBefore("\""))
    }

    @Test
    fun aScreenOpenedOnTapSaysItWasNotPrepared() = runTest {
        val screens = screens()
        val presentation = shown(screens)
        screens.sheetUp(presentation)
        testScheduler.runCurrent()
        assertEquals(JsonPrimitive(false), recorder.named("screen_shown").single().params["prepared"])
        val presented = book.presented.single()
        assertEquals(RemoteScreenRender.OPENED, presented.render)
        assertEquals(RemoteScreenHeldMiss.NOT_PREPARED, presented.miss)
    }

    @Test
    fun newFactsGoToTheHeldPageWithoutLoadingItAgain() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.heldRun(book.request("locked")))
        assertSame(run, screens.heldRun(book.request("locked", mapOf("other" to JsonPrimitive(1)))))
        assertEquals(emptyList(), made.single().pushes)
        assertSame(run, screens.heldRun(book.request("locked", mapOf("streak" to JsonPrimitive(2)))))
        val presentation = shown(screens, facts = mapOf("streak" to JsonPrimitive(3)))
        assertSame(run, presentation.run)
        assertEquals(1, made.size)
        val pushed = made.single().pushes.map { it["context"]!!.jsonObject["facts"] }
        assertEquals(listOf(JsonObject(mapOf("streak" to JsonPrimitive(2))), JsonObject(mapOf("streak" to JsonPrimitive(3)))), pushed)
    }

    @Test
    fun failuresWhileHoldingAreKeptWithTheScreenThatOpened() = runTest {
        val screens = screens(mapOf("b" to Behavior.Ready()), stored = mapOf(shaB to pageB))
        assertNotNull(screens.heldRun(book.request("locked")))
        assertEquals(emptyList(), names())
        shown(screens)
        assertEquals(listOf("screen_failed", "screen_shown", "paywall_shown"), names())
    }

    @Test
    fun aDroppedScreenRecordsNothingAndTheNextTapSaysWhy() = runTest {
        val screens = screens()
        assertNotNull(screens.heldRun(book.request("locked")))
        screens.dropHeld()
        testScheduler.runCurrent()
        assertTrue(made.single().destroyed)
        assertEquals(emptyList(), names())
        val presentation = shown(screens)
        screens.sheetUp(presentation)
        testScheduler.runCurrent()
        assertEquals(JsonPrimitive(1), recorder.named("paywall_shown").single().params["nth"])
        assertEquals(RemoteScreenHeldMiss.EVICTED, book.presented.single().miss)
    }

    @Test
    fun aNewSetDropsScreensWhoseContentChanged() = runTest {
        val screens = screens()
        assertNotNull(screens.heldRun(book.request("locked")))
        screens.dropStale(keeping = setOf(shaA))
        assertEquals(listOf(key), screens.heldKeys)
        screens.dropStale(keeping = setOf(shaB))
        assertEquals(emptyList(), screens.heldKeys)
        val presentation = shown(screens)
        screens.sheetUp(presentation)
        testScheduler.runCurrent()
        assertEquals(RemoteScreenHeldMiss.STALE_SET, book.presented.single().miss)
    }

    @Test
    fun whatThePageAsksForWhileHiddenWaitsUntilItIsShown() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.heldRun(book.request("locked")))
        run.receive("""{"id":2,"method":"haptic","args":{"kind":"light"}}""", RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN))
        run.receive("""{"id":3,"method":"track","args":{"name":"hero_seen"}}""", RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN))
        assertEquals(emptyList(), made.single().haptics)
        assertEquals(emptyList(), names())
        shown(screens)
        assertEquals(listOf("screen_shown", "paywall_shown", "screen_action"), names())
        run.receive("""{"id":4,"method":"haptic","args":{"kind":"light"}}""", RemoteScreenOrigin(true, RemoteScreenPage.ORIGIN))
        assertEquals(listOf("light"), made.single().haptics)
    }

    @Test
    fun theTimeOnScreenCountsFromWhenItWasShown() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.heldRun(book.request("locked")))
        now += 60_000
        shown(screens)
        now += 3_000
        run.close(RemoteScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertEquals("3", recorder.named("screen_closed").single().params["seconds"]!!.jsonPrimitive.content)
    }

    @Test
    fun aClosedScreenIsResetAndHeldAgainForTheNextTap() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.heldRun(book.request("locked")))
        val first = shown(screens)
        val firstPaywall = run.session.paywallId
        now += 2_000
        closed(screens, first)
        val surface = made.single()
        assertEquals(1, surface.paused)
        assertEquals(JsonObject(mapOf("push" to JsonPrimitive("reset"))), surface.pushes.last())
        assertTrue(run.isHeld)
        assertTrue(run.isReady)
        assertEquals(listOf("screen_shown", "paywall_shown", "screen_closed", "paywall_closed"), names())
        assertEquals(listOf(key), screens.heldKeys)

        val second = shown(screens)
        assertSame(run, second.run)
        assertEquals(1, made.size)
        assertEquals(2, recorder.named("screen_shown").size)
        assertEquals(JsonPrimitive(2), recorder.named("paywall_shown").last().params["nth"])
        assertFalse(run.session.paywallId == firstPaywall)
        testScheduler.runCurrent()
        assertEquals(2, surface.resumed)
    }

    @Test
    fun aShownScreenWhosePageDiesIsTakenDownSoTheAppShowsItsOwn() = runTest {
        val screens = screens()
        val result = CompletableDeferred<RemoteScreenResult>()
        val presentation = tapped(screens) { result.complete(it) }
        screens.sheetStarted(presentation)
        assertTrue(screens.awaitReady(presentation))
        made.single().processEnded()
        assertEquals(RemoteScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        assertNull(screens.presenting.value)
        assertTrue(screens.heldKeys.isEmpty())
        assertTrue(made.single().destroyed)
        assertFalse(names().contains("screen_failed"))
    }

    @Test
    fun aHeldScreenWhosePageDiesIsOpenedAgainOnTheNextTap() = runTest {
        val screens = screens()
        assertNotNull(screens.heldRun(book.request("locked")))
        made.single().processEnded()
        val presentation = shown(screens)
        assertEquals(2, made.size)
        assertSame(made.last(), presentation.run.surface)
    }

    @Test
    fun aPageThatIsNotReadySoonAfterTheSheetFallsBackAndStaysHeld() = runTest {
        val screens = screens(emptyMap())
        val result = CompletableDeferred<RemoteScreenResult>()
        val presentation = tapped(screens) { result.complete(it) }
        screens.sheetStarted(presentation)
        assertFalse(screens.awaitReady(presentation))
        assertEquals(RemoteScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        val presented = book.presented.single()
        assertEquals(RemoteScreenRender.FALLBACK, presented.render)
        assertEquals(RemoteScreenFallbackReason.NOT_READY, presented.fallbackReason)
        assertEquals(RemoteScreenHeldMiss.NOT_PREPARED, presented.miss)
        assertNull(presented.presentedAtMs)
        assertNull(screens.presenting.value)
        assertEquals(listOf(key), screens.heldKeys)
        assertFalse(made.single().destroyed)
    }

    @Test
    fun aHeldScreenShownFromAnotherPlacementRecordsThatPlacement() = runTest {
        val screens = screens()
        assertNotNull(screens.heldRun(book.request("locked")))
        val presentation = shown(screens, "settings")
        val props = recorder.named("screen_shown").single().params
        assertEquals(JsonPrimitive("settings"), props["placement"])
        assertEquals(JsonPrimitive("c2"), props["campaign"])
        assertEquals(JsonPrimitive(4), props["set_version"])
        assertEquals(listOf<String?>("c2"), book.shown)
        assertEquals("settings", presentation.plan.request.placement)
    }

    @Test
    fun aPresentationSaysWhenEachStepHappened() = runTest {
        val screens = screens()
        assertNotNull(screens.heldRun(book.request("locked")))
        now += 1_000
        val tapped = now
        val presentation = tapped(screens)
        now += 10
        screens.sheetStarted(presentation)
        assertTrue(screens.awaitReady(presentation))
        now += 400
        screens.sheetUp(presentation)
        screens.finish(presentation, RemoteScreenResult.CLOSED)
        testScheduler.runCurrent()
        assertEquals(
            listOf(RemoteScreenPresented("a", RemoteScreenRender.PREPARED, RemoteScreenHeldMiss.NONE, null, tapped + 10, tapped + 10, tapped + 410)),
            book.presented.toList(),
        )
    }

    @Test
    fun aScreenThatCannotOpenIsAFallbackWithWhyNothingWasHeld() = runTest {
        val screens = screens(mapOf("a" to Behavior.Ready()), stored = emptyMap())
        val result = CompletableDeferred<RemoteScreenResult>()
        book.present(backgroundScope, screens, "locked") { result.complete(it) }
        assertEquals(RemoteScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        val presented = book.presented.single()
        assertEquals(RemoteScreenRender.FALLBACK, presented.render)
        assertEquals(RemoteScreenHeldMiss.NOT_PREPARED, presented.miss)
        assertEquals(RemoteScreenFallbackReason.FAILED, presented.fallbackReason)
        assertNull(presented.presentAtMs)
        assertEquals(listOf("screen_failed", "screen_failed"), names())
    }

    @Test
    fun holdingFetchesABundleThatIsNotDownloadedYet() = runTest {
        val server = FakeRemoteScreenBundleFetcher(mapOf(shaA to pageA))
        val screens = screens(stored = emptyMap(), server = server)
        val run = assertNotNull(screens.heldRun(book.request("locked")))
        assertEquals("a", run.plan.screen.id)
        assertTrue(screens.bundles.has(shaA))
        assertEquals(emptyList(), names())
    }

    @Test
    fun aTapDoesNotWaitForADownloadButHoldsTheScreenForTheNextTap() = runTest {
        val screens = screens(stored = emptyMap(), server = FakeRemoteScreenBundleFetcher(mapOf(shaA to pageA)))
        val result = CompletableDeferred<RemoteScreenResult>()
        book.present(backgroundScope, screens, "locked") { result.complete(it) }
        assertEquals(RemoteScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        assertEquals(RemoteScreenRender.FALLBACK, book.presented.single().render)
        withContext(Dispatchers.Default) { withTimeout(5_000) { while (screens.heldKeys != listOf(key)) delay(10) } }
        assertTrue(screens.bundles.has(shaA))
        val presentation = shown(screens)
        assertEquals(RemoteScreenRender.PREPARED, presentation.trace.render)
    }

    @Test
    fun paywallEventsCarryThePlacement() = runTest {
        val screens = screens()
        shown(screens, "settings")
        assertEquals(JsonPrimitive("settings"), recorder.named("paywall_shown").single().params["placement"])
    }

    @Test
    fun withoutAHostNothingIsHeldAndATapFallsBack() = runTest {
        val screens = screens().apply { surfaces = null }
        assertNull(screens.heldRun(book.request("locked")))
        val result = CompletableDeferred<RemoteScreenResult>()
        book.present(backgroundScope, screens, "locked") { result.complete(it) }
        assertEquals(RemoteScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        assertEquals(RemoteScreenFallbackReason.NO_PRESENTER, book.presented.single().fallbackReason)
    }
}

class ScreenHeldTest {
    private fun key(sha: String, lang: String = "ja", offering: String? = "default") = RemoteScreenHeldKey(sha, lang, offering)

    @Test
    fun aHeldScreenStaysAfterItIsShownAndClosed() {
        val held = RemoteScreenHeld<String>()
        held.keep("a", key("a"))
        assertEquals("a", held.lend(key("a")).item)
        assertEquals(emptyList(), held.giveBack(key("a")))
        assertEquals(RemoteScreenHeld.Lent("a", RemoteScreenHeldMiss.NONE), held.lend(key("a")))
        assertEquals(2, held.timesShown(key("a")))
    }

    @Test
    fun atMostThreeAreHeldAndTheVisibleOnesStay() {
        val held = RemoteScreenHeld<String>()
        held.seen(key("a"))
        held.keep("a", key("a"))
        held.keep("b", key("b"))
        held.keep("c", key("c"))
        assertEquals(listOf("b"), held.keep("d", key("d")))
        assertEquals(setOf(key("a"), key("c"), key("d")), held.keys.toSet())
        assertEquals(RemoteScreenHeldMiss.EVICTED, held.lend(key("b")).miss)
    }

    @Test
    fun amongTheNotVisibleTheMostShownStay() {
        val held = RemoteScreenHeld<String>()
        held.keep("a", key("a"))
        held.keep("b", key("b"))
        held.lend(key("a"))
        held.lend(key("a"))
        held.giveBack(key("a"))
        held.keep("c", key("c"))
        held.seen(key("d"))
        assertEquals(listOf("b"), held.keep("d", key("d")))
        assertEquals(listOf("c"), held.keep("e", key("e")))
    }

    @Test
    fun theNewestVisibleWinsWhenAllAreVisible() {
        val held = RemoteScreenHeld<String>()
        for (name in listOf("a", "b", "c", "d")) {
            held.seen(key(name))
            held.keep(name, key(name))
        }
        assertEquals(setOf(key("b"), key("c"), key("d")), held.keys.toSet())
    }

    @Test
    fun aScreenOnScreenIsNeverDropped() {
        val held = RemoteScreenHeld<String>()
        held.keep("a", key("a"))
        held.lend(key("a"))
        for (name in listOf("b", "c", "d")) {
            held.seen(key(name))
            held.keep(name, key(name))
        }
        assertTrue(key("a") in held.keys)
        assertEquals(listOf("c", "d"), held.dropAll().sorted())
        assertEquals(listOf(key("a")), held.keys)
        assertEquals(RemoteScreenHeldMiss.EVICTED, held.lend(key("c")).miss)
    }

    @Test
    fun theSameScreenInAnotherLanguageOrOfferingIsAKeyMismatch() {
        val held = RemoteScreenHeld<String>()
        held.keep("a", key("a"))
        assertEquals(RemoteScreenHeldMiss.KEY_MISMATCH, held.lend(key("a", offering = "tier_7800")).miss)
        assertEquals(RemoteScreenHeldMiss.KEY_MISMATCH, held.lend(key("a", lang = "en")).miss)
        assertEquals(RemoteScreenHeldMiss.NOT_PREPARED, held.lend(key("z")).miss)
    }

    @Test
    fun aNewSetDropsScreensWhoseContentChanged() {
        val held = RemoteScreenHeld<String>()
        held.keep("a", key("a"))
        held.keep("b", key("b"))
        assertEquals(listOf("a"), held.keepOnly(setOf("b")))
        assertEquals(RemoteScreenHeldMiss.STALE_SET, held.lend(key("a")).miss)
    }

    @Test
    fun aFailedScreenSaysSoAndKeepingItAgainClearsThat() {
        val held = RemoteScreenHeld<String>()
        held.keep("a", key("a"))
        assertEquals("a", held.remove(key("a"), RemoteScreenHeldMiss.FAILED))
        assertEquals(RemoteScreenHeldMiss.FAILED, held.lend(key("a")).miss)
        held.keep("a2", key("a"))
        assertEquals(RemoteScreenHeldMiss.NONE, held.lend(key("a")).miss)
    }

    @Test
    fun aScreenOpenedOnTapIsHeldAfterwards() {
        val held = RemoteScreenHeld<String>()
        assertEquals(emptyList(), held.lendNew("a", key("a")))
        assertTrue(held.isLent(key("a")))
        held.giveBack(key("a"))
        assertEquals("a", held.item(key("a")))
    }
}
