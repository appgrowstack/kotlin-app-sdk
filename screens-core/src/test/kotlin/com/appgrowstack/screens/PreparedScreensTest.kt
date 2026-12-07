package com.appgrowstack.screens

import com.appgrowstack.screens.testing.FakeScreenBundleSource
import com.appgrowstack.screens.testing.FakeScreenDecider
import com.appgrowstack.screens.testing.FakeScreenStore
import com.appgrowstack.screens.testing.FakeScreenSurface
import com.appgrowstack.screens.testing.FakeScreenSurface.Behavior
import com.appgrowstack.screens.testing.ScreenEventRecorder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class PreparedScreensTest {
    private val pageA = "<html>a</html>".toByteArray()
    private val pageB = "<html>b</html>".toByteArray()
    private val shaA = ScreenBundleStore.sha256(pageA)
    private val shaB = ScreenBundleStore.sha256(pageB)
    private val script = "A".repeat(43) + "="
    private val refB = ScreenBundleRef("b", shaB, ScreenKind.PAYWALL, script, "app", "0.1.0")
    private val refA = ScreenBundleRef("a", shaA, ScreenKind.PAYWALL, script, "b", "0.1.0")
    private val show = ScreenDecision.Show("c1", refA, mapOf("a" to refA, "b" to refB), 3, offering = "o")
    private val decider = FakeScreenDecider(mapOf("locked" to show))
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
    ): RemoteScreens {
        val bundles = ScreenBundleStore(Files.createTempDirectory("prepared").toFile())
        bundles.prefetch(stored.keys.toList(), FakeScreenBundleSource(stored))
        return RemoteScreens(
            decider = decider, placements = listOf(ScreenPlacement("locked", setOf(ScreenKind.PAYWALL), setOf("streak"))), bundles = bundles,
            store = FakeScreenStore(products = mapOf("o" to listOf(annual))), record = recorder.record, lang = { "ja" }, clock = clock,
            callbacks = UnconfinedTestDispatcher(testScheduler), scope = backgroundScope,
        ).apply {
            surfaces = { plan ->
                FakeScreenSurface(behaviors[plan.screen.id] ?: Behavior.Silent, advance = { now += it }, stepMs = 10).also { made += it }
            }
        }
    }

    private suspend fun RemoteScreens.shown(facts: Map<String, JsonPrimitive> = emptyMap()): ScreenPresentation {
        register("locked", facts)
        return presenting.first { it != null }!!
    }

    private fun names() = recorder.events.map { it.name }

    @Test
    fun aPreparedScreenRecordsNothingUntilItIsShown() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.prepareNow("locked", emptyMap(), "locked"))
        assertTrue(run.isHeld)
        assertEquals(emptyList(), names())
        assertEquals(emptyList(), decider.shown)
        assertEquals(listOf("locked"), decider.peeked)

        now += 5_000
        val presentation = screens.shown()
        assertSame(run, presentation.prepared)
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
    fun aScreenOpenedOnTapSaysItWasNotPrepared() = runTest {
        val screens = screens()
        val presentation = screens.shown()
        assertNull(presentation.prepared)
        assertNotNull(screens.load(presentation.plan) { FakeScreenSurface(Behavior.Ready()) })
        assertEquals(JsonPrimitive(false), recorder.named("screen_shown").single().params["prepared"])
    }

    @Test
    fun aDifferentDecisionOrFactsDropsWhatWasPrepared() = runTest {
        val screens = screens()
        assertNotNull(screens.prepareNow("locked", emptyMap(), "locked"))
        val presentation = screens.shown(mapOf("streak" to JsonPrimitive(3)))
        assertNull(presentation.prepared)
        testScheduler.runCurrent()
        assertTrue(made.single().destroyed)
        assertEquals(0, screens.preparedCount)
        assertEquals(emptyList(), names())
    }

    @Test
    fun failuresWhilePreparingAreKeptWithTheScreenThatOpened() = runTest {
        val screens = screens(mapOf("b" to Behavior.Ready()), stored = mapOf(shaB to pageB))
        assertNotNull(screens.prepareNow("locked", emptyMap(), "locked"))
        assertEquals(emptyList(), names())
        screens.shown()
        assertEquals(listOf("screen_failed", "screen_shown", "paywall_shown"), names())
    }

    @Test
    fun aDroppedPreparationRecordsNothingAndUsesNoPaywallCount() = runTest {
        val screens = screens()
        assertNotNull(screens.prepareNow("locked", emptyMap(), "locked"))
        screens.dropPrepared()
        testScheduler.runCurrent()
        assertTrue(made.single().destroyed)
        assertEquals(emptyList(), names())
        val presentation = screens.shown()
        assertNotNull(screens.load(presentation.plan) { FakeScreenSurface(Behavior.Ready()) })
        assertEquals(JsonPrimitive(1), recorder.named("paywall_shown").single().params["nth"])
    }

    @Test
    fun whatThePageAsksForWhileHiddenWaitsUntilItIsShown() = runTest {
        val screens = screens()
        val run = assertNotNull(screens.prepareNow("locked", emptyMap(), "locked"))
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
        val run = assertNotNull(screens.prepareNow("locked", emptyMap(), "locked"))
        now += 60_000
        screens.shown()
        now += 3_000
        run.close(ScreenCloseHow.CLOSE_BUTTON)
        testScheduler.runCurrent()
        assertEquals("3", recorder.named("screen_closed").single().params["seconds"]!!.jsonPrimitive.content)
    }

    @Test
    fun aPresentationCountsEachStepFromTheTap() = runTest {
        val screens = screens()
        assertNotNull(screens.prepareNow("locked", emptyMap(), "locked"))
        val tapped = TestTimeSource()
        val tap = tapped.markNow()
        tapped += 120.milliseconds
        now += 1_000
        screens.register("locked", tappedAt = tap, factsMs = 80)
        val presentation = screens.presenting.first { it != null }!!
        now += 10
        screens.sheetStarted(presentation)
        now += 400
        screens.sheetUp(presentation)
        screens.finish(presentation, ScreenResult.CLOSED)
        testScheduler.runCurrent()
        assertEquals(
            listOf("locked" to ScreenPresented("a", ScreenRender.PREPARED, ScreenPreparedMiss.NONE, 120, 120, 80, 120, 130, 530)),
            decider.presented.toList(),
        )
    }

    @Test
    fun aScreenThatCannotOpenIsAFallbackWithWhyThePreparedOneWasNotUsed() = runTest {
        val screens = screens(mapOf("a" to Behavior.Ready()), stored = emptyMap())
        val result = CompletableDeferred<ScreenResult>()
        screens.register("locked") { result.complete(it) }
        assertEquals(ScreenResult.SKIPPED, result.await())
        testScheduler.runCurrent()
        val (placement, presented) = decider.presented.single()
        assertEquals("locked", placement)
        assertEquals(ScreenRender.FALLBACK, presented.render)
        assertEquals(ScreenPreparedMiss.NOT_PREPARED, presented.miss)
        assertNull(presented.presentMs)
    }

    @Test
    fun withoutAHostNothingIsPrepared() = runTest {
        val screens = screens().apply { surfaces = null }
        assertNull(screens.prepareNow("locked", emptyMap(), "locked"))
        assertEquals(emptyList(), decider.peeked)
    }
}

class ScreenPreparedTest {
    private val ref = ScreenBundleRef("a", "a".repeat(64), ScreenKind.PAYWALL, "A".repeat(43) + "=", "app", "0.1.0")

    private fun key(placement: String, offering: String = "o", setVersion: Int = 3, facts: Map<String, JsonPrimitive> = emptyMap()) =
        ScreenPreparedKey(placement, placement, ScreenDecision.Show("c1", ref, mapOf("a" to ref), setVersion, offering = offering), facts)

    @Test
    fun theSameScreenIsTakenOnce() {
        val prepared = ScreenPrepared<String>()
        assertEquals(emptyList(), prepared.keep("home", key("home"), 0))
        assertEquals(ScreenPrepared.Taken("home", ScreenPreparedMiss.NONE, emptyList()), prepared.take(key("home"), 10))
        assertEquals(ScreenPrepared.Taken<String>(null, ScreenPreparedMiss.NOT_PREPARED, emptyList()), prepared.take(key("home"), 20))
    }

    @Test
    fun aDifferentOfferingVersionOrFactsDropsWhatWasPrepared() {
        for (asked in listOf(key("home", offering = "x"), key("home", setVersion = 4), key("home", facts = mapOf("streak" to JsonPrimitive(1))))) {
            val prepared = ScreenPrepared<String>()
            prepared.keep("home", key("home"), 0)
            assertEquals(ScreenPrepared.Taken<String>(null, ScreenPreparedMiss.KEY_MISMATCH, listOf("home")), prepared.take(asked, 10))
            assertEquals(0, prepared.count)
        }
    }

    @Test
    fun anOldPreparationIsDropped() {
        val prepared = ScreenPrepared<String>()
        prepared.keep("home", key("home"), 0)
        assertEquals(false, prepared.has(key("home"), ScreenPrepared.MAX_AGE_MS))
        assertEquals(ScreenPrepared.Taken<String>(null, ScreenPreparedMiss.EXPIRED, listOf("home")), prepared.take(key("home"), ScreenPrepared.MAX_AGE_MS))
    }

    @Test
    fun onePerPlacementAndTwoInAll() {
        val prepared = ScreenPrepared<String>()
        prepared.keep("home-1", key("home"), 0)
        assertEquals(listOf("home-1"), prepared.keep("home-2", key("home"), 1))
        assertEquals(emptyList(), prepared.keep("settings", key("settings"), 2))
        assertEquals(listOf("home-2"), prepared.keep("locked", key("locked"), 3))
        assertEquals(2, prepared.count)
    }

    @Test
    fun aNewSetDropsWhatWasPreparedFromTheOldOne() {
        val prepared = ScreenPrepared<String>()
        prepared.keep("old", key("home", setVersion = 3), 0)
        prepared.keep("new", key("settings", setVersion = 4), 0)
        assertEquals(listOf("old"), prepared.drop(otherThan = 4))
        assertEquals(listOf("new"), prepared.dropAll())
    }

    @Test
    fun whatDroppedAPreparationIsTheMissOfTheNextTap() {
        val prepared = ScreenPrepared<String>()
        prepared.keep("home", key("home"), 0)
        prepared.keep("settings", key("settings"), 1)
        prepared.keep("locked", key("locked"), 2)
        prepared.keep("old", key("paused", setVersion = 2), 3)
        prepared.drop(otherThan = 3)
        prepared.keep("stale", key("streak"), 4)
        prepared.keep("later", key("later"), ScreenPrepared.MAX_AGE_MS + 10)
        prepared.failed("broken")
        assertEquals(ScreenPreparedMiss.EVICTED, prepared.take(key("home"), 5).miss)
        assertEquals(ScreenPreparedMiss.STALE_SET, prepared.take(key("paused", setVersion = 2), 5).miss)
        assertEquals(ScreenPreparedMiss.EXPIRED, prepared.take(key("streak"), ScreenPrepared.MAX_AGE_MS + 20).miss)
        assertEquals(ScreenPreparedMiss.FAILED, prepared.take(key("broken"), 5).miss)
        assertEquals(ScreenPreparedMiss.NOT_PREPARED, prepared.take(key("never"), 5).miss)
        prepared.dropAll()
        assertEquals(ScreenPreparedMiss.EVICTED, prepared.take(key("later"), 5).miss)
    }
}
