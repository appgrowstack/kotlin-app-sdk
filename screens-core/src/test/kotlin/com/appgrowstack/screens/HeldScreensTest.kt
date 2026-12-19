package com.appgrowstack.screens

import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.testing.FakeScreenDecider
import com.appgrowstack.screens.testing.FakeScreenPurchasing
import com.appgrowstack.screens.testing.FakeScreenSurface
import com.appgrowstack.screens.testing.FakeScreenSurface.Behavior
import com.appgrowstack.screens.testing.ScreenEventRecorder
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class HeldScreensTest {
    private val pageA = "<html>a</html>".toByteArray()
    private val pageB = "<html>b</html>".toByteArray()
    private val shaA = ScreenBundleStore.sha256(pageA)
    private val shaB = ScreenBundleStore.sha256(pageB)
    private val script = "A".repeat(43) + "="
    private val refB = ScreenBundleRef("b", shaB, ScreenKind.PAYWALL, script, "skip", "0.1.0")
    private val refA = ScreenBundleRef("a", shaA, ScreenKind.PAYWALL, script, "b", "0.1.0", facts = listOf("streak"))
    private val show = ScreenDecision.Show("c1", refA, mapOf("a" to refA, "b" to refB), 3, offering = "o")
    private val decider = FakeScreenDecider(mapOf("locked" to show, "settings" to show.copy(campaign = "c2", setVersion = 4)))
    private val recorder = ScreenEventRecorder()
    private val annual = ScreenProduct("p1", "pro.annual", "¥4,800", "year")
    private val made = mutableListOf<FakeScreenSurface>()
    private var now = 1_000L
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }

    private suspend fun TestScope.screens(
        behaviors: Map<String, Behavior> = mapOf("a" to Behavior.Ready()),
        stored: Map<String, ByteArray> = mapOf(shaA to pageA, shaB to pageB),
        server: ScreenBundleSource? = null,
    ): RemoteScreens {
        val bundles = ScreenBundleStore(Files.createTempDirectory("held").toFile())
        bundles.prefetch(stored.keys.toList(), FakeScreenBundleSource(stored))
        val placements = listOf("locked", "settings").map { ScreenPlacement(it, setOf(ScreenKind.PAYWALL), setOf("streak")) }
        return RemoteScreens(
            decider = decider, placements = placements, bundles = bundles,
            purchases = FakeScreenPurchasing(products = mapOf("o" to listOf(annual))).purchases, record = recorder.record, lang = { "ja" }, clock = clock,
            callbacks = UnconfinedTestDispatcher(testScheduler), scope = backgroundScope, bundleSource = server,
        ).apply {
            surfaces = { plan ->
                FakeScreenSurface(behaviors[plan.screen.id] ?: Behavior.Silent, advance = { now += it }, stepMs = 10).also { made += it }
            }
        }
    }

    private suspend fun RemoteScreens.tapped(
        placement: String = "locked",
        facts: Map<String, JsonPrimitive> = emptyMap(),
        onResult: (ScreenResult) -> Unit = {},
    ): ScreenPresentation {
        register(placement, facts, tappedAt = TestTimeSource().markNow(), onResult = onResult)
        return presenting.first { it != null }!!
    }

    private suspend fun RemoteScreens.shown(placement: String = "locked", facts: Map<String, JsonPrimitive> = emptyMap()): ScreenPresentation {
        val presentation = tapped(placement, facts)
        sheetStarted(presentation)
        assertTrue(awaitReady(presentation))
        return presentation
    }

    private fun TestScope.closed(screens: RemoteScreens, presentation: ScreenPresentation) {
        presentation.run.close(ScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertNull(screens.presenting.value)
    }

    private fun names() = recorder.events.map { it.name }


    private val key get() = ScreenHeldKey(shaA, "ja", "o")

    @Test
    fun aHeldScreenRecordsNothingUntilItIsShown() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        assertTrue(run.isHeld)
        assertTrue(run.isReady)
        assertEquals(emptyList(), names())
        assertEquals(emptyList(), decider.shown)
        assertEquals(listOf("locked"), decider.peeked)

        now += 5_000
        val presentation = screens.shown()
        assertSame(run, presentation.run)
        assertEquals(listOf("screen_shown", "paywall_shown"), names())
        assertEquals(listOf("c1"), decider.shown)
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
        assertNotNull(screens.holdNow("locked", mapOf("streak" to JsonPrimitive(3), "other" to JsonPrimitive(1)), "locked"))
        val context = assertNotNull(made.single().context)
        assertEquals(JsonObject(mapOf("streak" to JsonPrimitive(3))), context["facts"])
        assertEquals(JsonPrimitive("locked"), context["placement"])
        assertEquals("pro.annual", context["products"].toString().substringAfter("\"product_id\":\"").substringBefore("\""))
    }

    @Test
    fun aScreenOpenedOnTapSaysItWasNotPrepared() = runTest {
        val screens = screens()
        val presentation = screens.shown()
        screens.sheetUp(presentation)
        testScheduler.runCurrent()
        assertEquals(JsonPrimitive(false), recorder.named("screen_shown").single().params["prepared"])
        val presented = decider.presented.single().second
        assertEquals(ScreenRender.OPENED, presented.render)
        assertEquals(ScreenHeldMiss.NOT_PREPARED, presented.miss)
    }

    @Test
    fun newFactsGoToTheHeldPageWithoutLoadingItAgain() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        assertSame(run, screens.holdNow("locked", mapOf("other" to JsonPrimitive(1)), "locked"))
        assertEquals(emptyList(), made.single().pushes)
        assertSame(run, screens.holdNow("locked", mapOf("streak" to JsonPrimitive(2)), "locked"))
        val presentation = screens.shown(facts = mapOf("streak" to JsonPrimitive(3)))
        assertSame(run, presentation.run)
        assertEquals(1, made.size)
        val pushed = made.single().pushes.map { it["context"]!!.jsonObject["facts"] }
        assertEquals(listOf(JsonObject(mapOf("streak" to JsonPrimitive(2))), JsonObject(mapOf("streak" to JsonPrimitive(3)))), pushed)
    }

    @Test
    fun failuresWhileHoldingAreKeptWithTheScreenThatOpened() = runTest {
        val screens = screens(mapOf("b" to Behavior.Ready()), stored = mapOf(shaB to pageB))
        assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        assertEquals(emptyList(), names())
        screens.shown()
        assertEquals(listOf("screen_failed", "screen_shown", "paywall_shown"), names())
    }

    @Test
    fun aDroppedScreenRecordsNothingAndTheNextTapSaysWhy() = runTest {
        val screens = screens()
        assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        screens.dropHeld()
        testScheduler.runCurrent()
        assertTrue(made.single().destroyed)
        assertEquals(emptyList(), names())
        val presentation = screens.shown()
        screens.sheetUp(presentation)
        testScheduler.runCurrent()
        assertEquals(JsonPrimitive(1), recorder.named("paywall_shown").single().params["nth"])
        assertEquals(ScreenHeldMiss.EVICTED, decider.presented.single().second.miss)
    }

    @Test
    fun aNewSetDropsScreensWhoseContentChanged() = runTest {
        val screens = screens()
        assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        screens.dropStale(keeping = setOf(shaA))
        assertEquals(listOf(key), screens.heldKeys)
        screens.dropStale(keeping = setOf(shaB))
        assertEquals(emptyList(), screens.heldKeys)
        val presentation = screens.shown()
        screens.sheetUp(presentation)
        testScheduler.runCurrent()
        assertEquals(ScreenHeldMiss.STALE_SET, decider.presented.single().second.miss)
    }

    @Test
    fun whatThePageAsksForWhileHiddenWaitsUntilItIsShown() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        run.receive("""{"id":2,"method":"haptic","args":{"kind":"light"}}""", ScreenOrigin(true, ScreenPage.ORIGIN))
        run.receive("""{"id":3,"method":"track","args":{"name":"hero_seen"}}""", ScreenOrigin(true, ScreenPage.ORIGIN))
        assertEquals(emptyList(), made.single().haptics)
        assertEquals(emptyList(), names())
        screens.shown()
        assertEquals(listOf("screen_shown", "paywall_shown", "screen_action"), names())
        run.receive("""{"id":4,"method":"haptic","args":{"kind":"light"}}""", ScreenOrigin(true, ScreenPage.ORIGIN))
        assertEquals(listOf("light"), made.single().haptics)
    }

    @Test
    fun theTimeOnScreenCountsFromWhenItWasShown() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        now += 60_000
        screens.shown()
        now += 3_000
        run.close(ScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertEquals("3", recorder.named("screen_closed").single().params["seconds"]!!.jsonPrimitive.content)
    }

    @Test
    fun aClosedScreenIsResetAndHeldAgainForTheNextTap() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        val first = screens.shown()
        val firstPaywall = run.session.paywallId
        now += 2_000
        closed(screens, first)
        val surface = made.single()
        assertEquals(1, surface.paused)
        assertEquals(JsonObject(mapOf("push" to JsonPrimitive("reset"))), surface.pushes.last())
        assertTrue(run.isHeld)
        assertTrue(run.isReady)
        assertEquals(listOf("screen_shown", "paywall_shown", "screen_closed", "paywall_closed", "paywall_declined"), names())
        assertEquals(listOf(key), screens.heldKeys)

        val second = screens.shown()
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
        val result = CompletableDeferred<ScreenResult>()
        val presentation = screens.tapped { result.complete(it) }
        screens.sheetStarted(presentation)
        assertTrue(screens.awaitReady(presentation))
        made.single().processEnded()
        assertEquals(ScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        assertNull(screens.presenting.value)
        assertTrue(screens.heldKeys.isEmpty())
        assertTrue(made.single().destroyed)
        assertFalse(names().contains("screen_failed"))
    }

    @Test
    fun aHeldScreenWhosePageDiesIsOpenedAgainOnTheNextTap() = runTest {
        val screens = screens()
        assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        made.single().processEnded()
        val presentation = screens.shown()
        assertEquals(2, made.size)
        assertSame(made.last(), presentation.run.surface)
    }

    @Test
    fun aPageThatIsNotReadySoonAfterTheSheetFallsBackAndStaysHeld() = runTest {
        val screens = screens(emptyMap())
        val result = CompletableDeferred<ScreenResult>()
        val presentation = screens.tapped { result.complete(it) }
        screens.sheetStarted(presentation)
        assertFalse(screens.awaitReady(presentation))
        assertEquals(ScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        val presented = decider.presented.single().second
        assertEquals(ScreenRender.FALLBACK, presented.render)
        assertEquals(ScreenFallbackReason.NOT_READY, presented.fallbackReason)
        assertEquals(ScreenHeldMiss.NOT_PREPARED, presented.miss)
        assertEquals(0, presented.presentMs)
        assertNull(screens.presenting.value)
        assertEquals(listOf(key), screens.heldKeys)
        assertFalse(made.single().destroyed)
    }

    @Test
    fun aHeldScreenShownFromAnotherPlacementRecordsThatPlacement() = runTest {
        val screens = screens()
        assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        val presentation = screens.shown("settings")
        val props = recorder.named("screen_shown").single().params
        assertEquals(JsonPrimitive("settings"), props["placement"])
        assertEquals(JsonPrimitive("c2"), props["campaign"])
        assertEquals(JsonPrimitive(4), props["set_version"])
        assertEquals(listOf("c2"), decider.shown)
        assertEquals("settings", presentation.plan.placement.name)
    }

    @Test
    fun aPresentationCountsEachStepFromTheTap() = runTest {
        val screens = screens()
        assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        val tapped = TestTimeSource()
        val tap = tapped.markNow()
        tapped += 120.milliseconds
        now += 1_000
        screens.register("locked", tappedAt = tap, factsMs = 80)
        val presentation = screens.presenting.first { it != null }!!
        now += 10
        screens.sheetStarted(presentation)
        assertTrue(screens.awaitReady(presentation))
        now += 400
        screens.sheetUp(presentation)
        screens.finish(presentation, ScreenResult.CLOSED)
        testScheduler.runCurrent()
        assertEquals(
            listOf("locked" to ScreenPresented("a", ScreenRender.PREPARED, ScreenHeldMiss.NONE, 120, 120, 80, 130, 130, 530)),
            decider.presented.toList(),
        )
    }

    @Test
    fun aScreenThatCannotOpenIsAFallbackWithWhyNothingWasHeld() = runTest {
        val screens = screens(mapOf("a" to Behavior.Ready()), stored = emptyMap())
        val result = CompletableDeferred<ScreenResult>()
        screens.register("locked", tappedAt = TestTimeSource().markNow()) { result.complete(it) }
        assertEquals(ScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        val (placement, presented) = decider.presented.single()
        assertEquals("locked", placement)
        assertEquals(ScreenRender.FALLBACK, presented.render)
        assertEquals(ScreenHeldMiss.NOT_PREPARED, presented.miss)
        assertEquals(ScreenFallbackReason.FAILED, presented.fallbackReason)
        assertNull(presented.presentMs)
        assertEquals(listOf("screen_failed", "screen_failed"), names())
    }

    @Test
    fun holdingFetchesABundleThatIsNotDownloadedYet() = runTest {
        val server = FakeScreenBundleSource(mapOf(shaA to pageA))
        val screens = screens(stored = emptyMap(), server = server)
        val run = assertNotNull(screens.holdNow("locked", emptyMap(), "locked"))
        assertEquals("a", run.plan.screen.id)
        assertTrue(screens.bundles.has(shaA))
        assertEquals(emptyList(), names())
    }

    @Test
    fun aTapDoesNotWaitForADownloadButHoldsTheScreenForTheNextTap() = runTest {
        val screens = screens(stored = emptyMap(), server = FakeScreenBundleSource(mapOf(shaA to pageA)))
        val result = CompletableDeferred<ScreenResult>()
        screens.register("locked", tappedAt = TestTimeSource().markNow()) { result.complete(it) }
        assertEquals(ScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        assertEquals(ScreenRender.FALLBACK, decider.presented.single().second.render)
        withContext(Dispatchers.Default) { withTimeout(5_000) { while (screens.heldKeys != listOf(key)) delay(10) } }
        assertTrue(screens.bundles.has(shaA))
        val presentation = screens.shown()
        assertEquals(ScreenRender.PREPARED, presentation.trace.render)
    }

    @Test
    fun aPlacementRegisteredWithoutATapIsHeldBeforeItIsPresented() = runTest {
        val screens = screens()
        screens.register("locked")
        val presentation = screens.presenting.first { it != null }!!
        screens.sheetStarted(presentation)
        assertTrue(screens.awaitReady(presentation))
        assertEquals(ScreenRender.PREPARED, presentation.trace.render)
        assertEquals(ScreenHeldMiss.NONE, presentation.trace.miss)
        assertEquals(1, made.size)
    }

    @Test
    fun paywallEventsCarryThePlacement() = runTest {
        val screens = screens()
        screens.shown("settings")
        assertEquals(JsonPrimitive("settings"), recorder.named("paywall_shown").single().params["placement"])
    }

    @Test
    fun withoutAHostNothingIsHeldAndATapFallsBack() = runTest {
        val screens = screens().apply { surfaces = null }
        assertNull(screens.holdNow("locked", emptyMap(), "locked"))
        assertEquals(emptyList(), decider.peeked)
        val result = CompletableDeferred<ScreenResult>()
        screens.register("locked") { result.complete(it) }
        assertEquals(ScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        assertEquals(ScreenFallbackReason.NO_PRESENTER, decider.presented.single().second.fallbackReason)
    }
}

class ScreenHeldTest {
    private fun key(sha: String, lang: String = "ja", offering: String? = "default") = ScreenHeldKey(sha, lang, offering)

    @Test
    fun aHeldScreenStaysAfterItIsShownAndClosed() {
        val held = ScreenHeld<String>()
        held.keep("a", key("a"))
        assertEquals("a", held.lend(key("a")).item)
        assertEquals(emptyList(), held.giveBack(key("a")))
        assertEquals(ScreenHeld.Lent("a", ScreenHeldMiss.NONE), held.lend(key("a")))
        assertEquals(2, held.timesShown(key("a")))
    }

    @Test
    fun atMostThreeAreHeldAndTheVisibleOnesStay() {
        val held = ScreenHeld<String>()
        held.seen(key("a"))
        held.keep("a", key("a"))
        held.keep("b", key("b"))
        held.keep("c", key("c"))
        assertEquals(listOf("b"), held.keep("d", key("d")))
        assertEquals(setOf(key("a"), key("c"), key("d")), held.keys.toSet())
        assertEquals(ScreenHeldMiss.EVICTED, held.lend(key("b")).miss)
    }

    @Test
    fun amongTheNotVisibleTheMostShownStay() {
        val held = ScreenHeld<String>()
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
        val held = ScreenHeld<String>()
        for (name in listOf("a", "b", "c", "d")) {
            held.seen(key(name))
            held.keep(name, key(name))
        }
        assertEquals(setOf(key("b"), key("c"), key("d")), held.keys.toSet())
    }

    @Test
    fun aScreenOnScreenIsNeverDropped() {
        val held = ScreenHeld<String>()
        held.keep("a", key("a"))
        held.lend(key("a"))
        for (name in listOf("b", "c", "d")) {
            held.seen(key(name))
            held.keep(name, key(name))
        }
        assertTrue(key("a") in held.keys)
        assertEquals(listOf("c", "d"), held.dropAll().sorted())
        assertEquals(listOf(key("a")), held.keys)
        assertEquals(ScreenHeldMiss.EVICTED, held.lend(key("c")).miss)
    }

    @Test
    fun theSameScreenInAnotherLanguageOrOfferingIsAKeyMismatch() {
        val held = ScreenHeld<String>()
        held.keep("a", key("a"))
        assertEquals(ScreenHeldMiss.KEY_MISMATCH, held.lend(key("a", offering = "tier_7800")).miss)
        assertEquals(ScreenHeldMiss.KEY_MISMATCH, held.lend(key("a", lang = "en")).miss)
        assertEquals(ScreenHeldMiss.NOT_PREPARED, held.lend(key("z")).miss)
    }

    @Test
    fun aNewSetDropsScreensWhoseContentChanged() {
        val held = ScreenHeld<String>()
        held.keep("a", key("a"))
        held.keep("b", key("b"))
        assertEquals(listOf("a"), held.keepOnly(setOf("b")))
        assertEquals(ScreenHeldMiss.STALE_SET, held.lend(key("a")).miss)
    }

    @Test
    fun aFailedScreenSaysSoAndKeepingItAgainClearsThat() {
        val held = ScreenHeld<String>()
        held.keep("a", key("a"))
        assertEquals("a", held.remove(key("a"), ScreenHeldMiss.FAILED))
        assertEquals(ScreenHeldMiss.FAILED, held.lend(key("a")).miss)
        held.keep("a2", key("a"))
        assertEquals(ScreenHeldMiss.NONE, held.lend(key("a")).miss)
    }

    @Test
    fun aScreenOpenedOnTapIsHeldAfterwards() {
        val held = ScreenHeld<String>()
        assertEquals(emptyList(), held.lendNew("a", key("a")))
        assertTrue(held.isLent(key("a")))
        held.giveBack(key("a"))
        assertEquals("a", held.item(key("a")))
    }
}
