package com.appgrowstack.campaign

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CampaignTriggersTest {
    private val start = CampaignTime.parse("2026-12-13T12:00:00+09:00")!!
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val achieved = ObservedEvent("habit_achieved", mapOf("habit" to CampaignValue.of("walk")))
    private val registry = CampaignManifest.registry(File(SharedCasesTest.directory, "inapp/manifests/gamification-app.json").readText())

    private fun caseSet(name: String): String = SharedCasesTest.read(File(SharedCasesTest.directory, "inapp/$name.json")).getValue("set").toString()

    private class HookedClock(start: Long) : CampaignClock {
        private val millis = AtomicLong(start)
        var onSleep: suspend () -> Unit = {}
        override fun now(): Long = millis.get()
        fun advance(ms: Long) { millis.addAndGet(ms) }
        override suspend fun sleep(millis: Long) {
            advance(millis)
            onSleep()
            yield()
        }
    }

    private inner class Harness(stored: CampaignStoredState? = CampaignStoredState(firstSeenAt = start - 40 * 86_400_000L, lastAppVersion = "3.4.0")) {
        val storage = InMemoryCampaignStorage(state = stored)
        val clock = HookedClock(start)
        val recorder = CampaignEventRecorder()
        val fetcher = FakeCampaignSetFetcher()
        val opened: MutableList<CampaignScreenChoice> = CopyOnWriteArrayList()
        val engine = engine()

        fun engine() = CampaignEngine(
            context = CampaignContext("3.4.0", "340", "play", "ja", "JP", tokyo),
            person = { "user-trig" },
            placements = emptyList(),
            storage = storage,
            record = recorder.record,
            fetcher = fetcher,
            clock = clock,
        ).also { engine -> engine.presentScreen = { opened += it } }

        suspend fun load(body: String) {
            fetcher.enqueueSet(body, "\"v9\"")
            engine.refresh()
        }

        fun skipped(reason: CampaignSkipReason) = recorder.named("campaign_skipped").filter { it.params["reason"] == CampaignValue.of(reason.code) }
    }

    @Test
    fun anEventScreenWaitsItsDelayThenOpensOnEvent() = runTest {
        val h = Harness()
        h.load(caseSet("delay-shown"))
        h.engine.receive(achieved)

        awaitUntil { h.opened.isNotEmpty() }
        assertEquals(start + 2_000, h.clock.now())
        awaitUntil { h.opened.isNotEmpty() }
        val show = h.opened.single()
        assertEquals("streak-after-achieved" to "streak_modal_v1", show.campaign to show.screen.id)
        assertEquals(CampaignScreenDecision.None, h.engine.decideScreen("on_event"))
        assertEquals(0, h.engine.history.record("streak-after-achieved").shownCount)

        h.engine.screenShown(show)
        assertEquals(1, h.engine.history.record("streak-after-achieved").shownCount)
        assertEquals(h.clock.now(), h.engine.history.lastPopupAt)
        assertEquals(listOf(h.clock.now()), h.engine.history.shownAt)
    }

    @Test
    fun anEventScreenWaitsWhileAnotherEventScreenIsOpen() = runTest {
        val h = Harness()
        val closed = CompletableDeferred<Unit>()
        h.engine.presentScreen = {
            h.opened += it
            closed.await()
        }
        h.load(caseSet("delay-shown"))
        h.engine.receive(achieved)
        awaitUntil { h.opened.isNotEmpty() }
        h.engine.receive(achieved)
        assertEquals(1, h.opened.size)
        assertEquals(1, h.skipped(CampaignSkipReason.BUSY).size)
        closed.complete(Unit)
    }

    @Test
    fun aChangedScreenDuringTheDelayIsMovedOn() = runTest {
        val h = Harness()
        h.load(caseSet("delay-shown"))
        h.clock.onSleep = {
            h.clock.onSleep = {}
            h.engine.receive(ObservedEvent("screen_viewed", mapOf("screen" to CampaignValue.of("settings"))))
        }
        h.engine.receive(achieved)

        assertTrue(h.opened.isEmpty())
        assertEquals(1, h.skipped(CampaignSkipReason.MOVED_ON).size)
        assertEquals(CampaignScreenDecision.None, h.engine.decideScreen("on_event"))
    }

    @Test
    fun goingToTheBackgroundDuringTheDelayIsMovedOn() = runTest {
        val h = Harness()
        h.load(caseSet("delay-shown"))
        h.clock.onSleep = {
            h.clock.onSleep = {}
            h.engine.enterBackground().join()
        }
        h.engine.receive(achieved)

        assertTrue(h.opened.isEmpty())
        assertEquals(1, h.skipped(CampaignSkipReason.MOVED_ON).size)
    }

    @Test
    fun aVisitStartsAtLaunchAndAfterThirtyMinutesAway() = runTest {
        val h = Harness()
        h.load(caseSet("launch-session-started-show"))
        h.engine.enterForeground().join()
        h.engine.enterBackground().join()
        h.clock.advance(29 * 60_000L)
        h.engine.enterForeground().join()
        h.engine.enterBackground().join()
        h.clock.advance(31 * 60_000L)
        h.engine.enterForeground().join()

        val visits = h.recorder.named("session_started").map { it.params }
        assertEquals(
            listOf(
                mapOf("cold" to CampaignValue.of(true), "session_number" to CampaignValue.of(1)),
                mapOf("cold" to CampaignValue.of(false), "session_number" to CampaignValue.of(2), "minutes_since_last" to CampaignValue.of(31)),
            ),
            visits,
        )
        assertEquals(2, h.storage.loadState()?.sessionNumber)

        h.clock.advance(5 * 60_000L)
        h.engine.enterBackground().join()
        h.clock.advance(3 * 86_400_000L)
        val next = h.engine()
        next.enterForeground().join()
        assertEquals(
            mapOf("cold" to CampaignValue.of(true), "session_number" to CampaignValue.of(3), "minutes_since_last" to CampaignValue.of(4320)),
            h.recorder.named("session_started").last().params,
        )
    }

    @Test
    fun aVisitBeforeTheSetIsLoadedIsDecidedAfterIt() = runTest {
        val h = Harness(stored = CampaignStoredState(firstSeenAt = start - 40 * 86_400_000L, lastAppVersion = "3.4.0", sessionNumber = 4, lastBackgroundAt = start - 5_000 * 60_000L))
        h.engine.enterForeground().join()
        assertTrue(h.opened.isEmpty())
        h.load(caseSet("launch-session-started-show"))

        awaitUntil { h.opened.isNotEmpty() }
        assertEquals(listOf("on_event"), h.opened.map { it.placement })
    }

    @Test
    fun aVisitEventFromTheAppIsLeftToTheEngine() = runTest {
        val h = Harness()
        h.load(caseSet("launch-session-started-show"))
        h.engine.receive(ObservedEvent("session_started", mapOf("session_number" to CampaignValue.of(5), "minutes_since_last" to CampaignValue.of(5000))))
        assertTrue(h.opened.isEmpty())
        assertTrue(h.recorder.named("campaign_eligible").isEmpty())
    }

    @Test
    fun countNotReadyIsSentOncePerCampaignAndRemembered() = runTest {
        val h = Harness()
        h.load(caseSet("trigger-count-third-in-week"))
        h.engine.receive(achieved)
        h.engine.receive(achieved)

        assertEquals(1, h.skipped(CampaignSkipReason.COUNT_NOT_READY).size)
        val counts = h.storage.loadState()!!.history.counts!!
        assertEquals(setOf("third-in-week"), counts.notReadyReported)
        val entry = counts.entry("habit_achieved", "null")!!
        assertEquals(start, entry.startedAt)
        assertEquals(2L, entry.total)
        assertEquals(mapOf("2026-12-13" to 2L), entry.days)
    }

    private fun setWith(vararg campaigns: Map<String, String>): String {
        val set = SharedCasesTest.read(File(SharedCasesTest.directory, "inapp/delay-shown.json")).getValue("set").jsonObject
        val base = set.getValue("screen_campaigns").jsonArray.single().jsonObject
        val made = campaigns.map { changed -> JsonObject(base - "triggers" + changed.mapValues { Json.parseToJsonElement(it.value) }) }
        return JsonObject(set + ("screen_campaigns" to JsonArray(made))).toString()
    }

    private fun trigger(event: String) = """[{"id":"$event","event":"$event","where":null,"wait_seconds":0}]"""

    @Test
    fun aProductLimitIsReportedOncePerCampaignThatWasNeverShown() = runTest {
        val h = Harness()
        h.load(
            setWith(
                mapOf("id" to "\"first\"", "layer" to "\"first\"", "priority" to "90", "triggers" to trigger("habit_achieved")),
                mapOf("id" to "\"second\"", "layer" to "\"second\"", "triggers" to trigger("habit_left")),
                mapOf("id" to "\"missed\"", "layer" to "\"missed\"", "triggers" to trigger("habit_left"), "audience" to """{"fact":"platform","eq":"ios"}"""),
                mapOf("id" to "\"declined\"", "layer" to "\"declined\"", "placements" to """["after_decline"]"""),
            ),
        )
        h.engine.receive(achieved)
        awaitUntil { h.opened.isNotEmpty() }
        h.engine.screenShown(h.opened.single())

        h.engine.receive(achieved)
        repeat(2) {
            h.engine.receive(ObservedEvent("habit_left", emptyMap()))
            assertEquals(CampaignScreenDecision.None, h.engine.decideScreen("after_decline"))
        }

        assertEquals(listOf("first"), h.opened.map { it.campaign })
        assertEquals(
            listOf("second" to "habit_left", "declined" to "after_decline"),
            h.skipped(CampaignSkipReason.LIMITED_MAX_PER_SESSION).map { it.params["campaign"]?.toJson()?.content to it.params["trigger"]?.toJson()?.content },
        )
        assertEquals(2, h.recorder.named("campaign_skipped").size)
    }

    @Test
    fun aSecondEventScreenInTheVisitIsLimited() = runTest {
        val h = Harness()
        h.load(caseSet("delay-shown"))
        h.engine.receive(achieved)
        awaitUntil { h.opened.isNotEmpty() }
        val show = h.opened.single()
        h.engine.screenShown(show)
        h.clock.advance(73 * 3_600_000L)
        h.engine.receive(achieved)

        assertEquals(1, h.opened.size)
    }

    private val set = CampaignSetLoader.load(caseSet("trigger-count-third-in-week"), registry).let { (it as CampaignSetLoader.Result.Loaded).set }

    @Test
    fun aNewKeyStartsAtFirstSeenWithinTenMinutesAndCountsTheEvent() {
        val counts = CampaignCounting.updated(null, set, achieved, start, tokyo, start - 9 * 60_000L, emptyList())
        val entry = counts.entry("habit_achieved", "null")!!
        assertEquals(start - 9 * 60_000L, entry.startedAt)
        assertEquals(1L, entry.total)
        assertEquals(start, entry.lastAt)

        val later = CampaignCounting.updated(null, set, achieved, start, tokyo, start - 11 * 60_000L, emptyList())
        assertEquals(start, later.entry("habit_achieved", "null")!!.startedAt)
    }

    @Test
    fun campaignEventsAreNotCounted() {
        val counts = CampaignCounting.updated(null, set, ObservedEvent("campaign_shown"), start, tokyo, start, emptyList())
        assertEquals(0L, counts.entry("habit_achieved", "null")!!.total)
    }

    @Test
    fun keysLeftOutOfTheSetAreDroppedAfterThirtyDaysAndOldDaysAfterNinety() {
        val day = 86_400_000L
        val stored = CampaignCounts(
            firstSeenAt = start - 200 * day,
            keys = listOf(
                CampaignCountEntry("habit_achieved", "null", startedAt = start - 200 * day, total = 3, days = mapOf("2026-09-14" to 1, "2026-09-15" to 2), listedAt = start - day),
                CampaignCountEntry("gone_recently", "null", startedAt = start - 200 * day, listedAt = start - 29 * day),
                CampaignCountEntry("gone_long_ago", "null", startedAt = start - 200 * day, listedAt = start - 31 * day),
            ),
        )
        val counts = CampaignCounting.updated(stored, set, ObservedEvent("app_opened"), start, tokyo, start - 200 * day, emptyList())
        assertEquals(listOf("habit_achieved", "gone_recently"), counts.keys.map { it.event })
        assertEquals(mapOf("2026-09-15" to 2L), counts.entry("habit_achieved", "null")!!.days)
        assertEquals(start, counts.entry("habit_achieved", "null")!!.listedAt)
        assertNull(counts.entry("habit_achieved", "null")!!.lastAt)
    }
}

internal suspend fun awaitUntil(condition: () -> Boolean) {
    withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (!condition()) delay(5) }
    }
}
