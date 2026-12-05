package com.appgrowstack.sessions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceRulesTest {
    @Test
    fun deviceValuesAreNormalized() {
        assertEquals("2.4.1", SessionRules.appVersion("2.4.1"))
        assertEquals("0.0", SessionRules.appVersion("2.4.1-beta"))
        assertEquals("0.0", SessionRules.appVersion(null))
        assertEquals(32, SessionRules.build("9".repeat(40)).length)
        assertEquals("0", SessionRules.build(null))
        assertEquals("zh-Hant", SessionRules.lang("zh", "Hant"))
        assertEquals("ja", SessionRules.lang("ja", "Jpan"))
        assertEquals("en", SessionRules.lang("", ""))
        assertEquals("JP", SessionRules.region("jp"))
        assertEquals("419", SessionRules.region("419"))
        assertEquals("ZZ", SessionRules.region(""))
        assertEquals("unknown", SessionRules.deviceModel(null))
        assertEquals(64, SessionRules.deviceModel("x".repeat(80)).length)
    }

    @Test
    fun mainProcess() {
        assertTrue(SessionRules.isMainProcess(27, null, "app"))
        assertTrue(SessionRules.isMainProcess(34, "app", "app"))
        assertFalse(SessionRules.isMainProcess(34, "app:sync", "app"))
    }

    @Test
    fun aDragIsTenDpOrMore() {
        assertFalse(SessionRules.isDrag(18.0, 24.0, 3.1))
        assertTrue(SessionRules.isDrag(18.0, 24.0, 3.0))
    }

    @Test
    fun restReasonsInOrder() {
        assertEquals(SessionReplayStopReason.THERMAL, SessionRules.replayRest(true, 5, false))
        assertEquals(SessionReplayStopReason.BATTERY, SessionRules.replayRest(false, 19, false))
        assertNull(SessionRules.replayRest(false, 19, true))
        assertNull(SessionRules.replayRest(false, 20, false))
        assertNull(SessionRules.replayRest(false, -1, false))
    }

    @Test
    fun network() {
        assertEquals(SessionNetworkKind.NONE, SessionRules.networkKind(false, true))
        assertEquals(SessionNetworkKind.UNMETERED, SessionRules.networkKind(true, true))
        assertEquals(SessionNetworkKind.METERED, SessionRules.networkKind(true, false))
        assertEquals(SessionNetworkKind.METERED, SessionRules.unreadableNetwork)
    }

    @Test
    fun frameIsOneDpOnePixelAndCapped() {
        assertEquals(SessionPixelSize(360, 800), SessionRules.replayFrameSize(1080, 2400, 3f))
        assertEquals(SessionPixelSize(390, 867), SessionRules.replayFrameSize(1440, 3200, 3.5f))
        assertEquals(SessionPixelSize(390, 520), SessionRules.replayFrameSize(1600, 2133, 2f))
        assertEquals(SessionPixelSize(390, 1), SessionRules.replayFrameSize(9000, 10, 0f))
        assertNull(SessionRules.replayFrameSize(0, 2400, 3f))
    }

    @Test
    fun scrollSamples() {
        assertEquals(SessionRules.ScrollSample(100.0, 800.0, 1800.0), SessionRules.columnScroll(100, 1000, 800))
        assertNull(SessionRules.columnScroll(100, 1000, 0))
        assertEquals(SessionRules.ScrollSample(3.0, 5.0, 40.0, 7), SessionRules.listScroll(3, 7, 40))
        assertNull(SessionRules.listScroll(null, 7, 40))
        assertNull(SessionRules.listScroll(3, 7, 0))
    }

    @Test
    fun powerIsReadAtMostEveryTenSeconds() {
        val reading = SessionPowerReading()
        var reads = 0
        assertEquals(SessionReplayStopReason.BATTERY, reading.reason(0) { reads++; SessionReplayStopReason.BATTERY })
        assertEquals(SessionReplayStopReason.BATTERY, reading.reason(9_999) { reads++; null })
        assertNull(reading.reason(10_000) { reads++; error("no service") })
        assertEquals(2, reads)
    }
}

class ReplayShotsTest {
    private val gaps = SessionReplayShots.Gaps(intervalMs = 2000, eventMs = 300)

    @Test
    fun aNewWindowWaitsThreeTenthsAndAShotPlansTheNextOneAtTheInterval() {
        val shots = SessionReplayShots()
        assertEquals(300L, shots.attached(0, "home", gaps))
        assertNull(shots.drawn(100, true, "home", gaps))
        assertEquals(SessionReplayShots.Step.Take, shots.due(300, busy = false, gaps = gaps))
        assertEquals(2300L, shots.took(300, gaps))
        assertNull(shots.drawn(400, true, "home", gaps))
    }

    @Test
    fun aNewScreenComesSoonEvenInsideTheInterval() {
        val shots = SessionReplayShots()
        shots.took(10_000, gaps)
        assertEquals(10_400L, shots.drawn(10_100, true, "detail", gaps))
    }

    @Test
    fun aTriggerWaitsForTheEventGapAfterTheLastShot() {
        val shots = SessionReplayShots()
        shots.took(10_000, gaps.copy(eventMs = 1000))
        assertEquals(11_000L, shots.drawn(10_100, true, "detail", gaps.copy(eventMs = 1000)))
    }

    @Test
    fun aNewScreenWaitsWhileItKeepsDrawingButNotLongerThanASecond() {
        val shots = SessionReplayShots()
        shots.took(0, gaps)
        assertEquals(10_300L, shots.drawn(10_000, true, "detail", gaps))
        assertEquals(10_300L, shots.drawn(10_016, true, "detail", gaps))
        assertEquals(10_500L, shots.drawn(10_300, true, "detail", gaps))
        assertEquals(11_000L, shots.drawn(10_800, true, "detail", gaps))
        assertNull(shots.drawn(10_900, true, "detail", gaps))
        assertEquals(SessionReplayShots.Step.Take, shots.due(11_000, busy = false, gaps = gaps))
    }

    @Test
    fun aTapAndADragPlanTheirOwnDelays() {
        val shots = SessionReplayShots()
        shots.took(0, gaps)
        shots.touchDown()
        assertEquals(SessionReplayShots.Step.Skip, shots.due(5000, busy = false, gaps = gaps))
        assertEquals(5500L, shots.touchUp(5000, dragged = false, gaps = gaps))
        assertEquals(6200L, shots.touchUp(6000, dragged = true, gaps = gaps))
        assertTrue(shots.settling)
        assertEquals(6500L, shots.drawn(6300, true, null, gaps))
        assertEquals(SessionReplayShots.Step.Take, shots.due(6500, busy = false, gaps = gaps))
        assertFalse(shots.settling)
    }

    @Test
    fun aBusyEncoderPutsTheShotOff() {
        val shots = SessionReplayShots()
        shots.took(0, gaps)
        assertEquals(SessionReplayShots.Step.Later(5200), shots.due(5000, busy = true, gaps = gaps))
    }

    @Test
    fun nothingIsPlannedWhileTheRecordingRests() {
        val shots = SessionReplayShots()
        shots.touchUp(0, dragged = true, gaps = gaps)
        assertNull(shots.drawn(100, false, null, gaps))
        assertFalse(shots.settling)
    }

    @Test
    fun comingBackForgetsTheFingerAndTheDrag() {
        val shots = SessionReplayShots()
        shots.touchDown()
        shots.touchUp(0, dragged = true, gaps = gaps)
        shots.touchDown()
        shots.enteredForeground()
        assertFalse(shots.touching)
        assertFalse(shots.settling)
    }
}

class ReplayPaceTest {
    @Test
    fun withoutCostOrBytesAShotEveryTwoSecondsAndTriggersAfterThreeTenths() {
        val pace = SessionReplayPace()
        assertEquals(2000L, pace.intervalMs(false))
        assertEquals(300L, pace.eventGapMs(false, 0))
        assertEquals(500L, pace.intervalMs(true))
    }

    @Test
    fun costlyFramesStretchOnlyTheIdleShotsAndTriggersStayQuickInsideTheBudget() {
        val pace = SessionReplayPace()
        repeat(24) { pace.spent(75.0, it * 2500L) }
        assertEquals(2500L, pace.intervalMs(false))
        assertEquals(300L, pace.eventGapMs(false, 60_000))
        repeat(64) { pace.spent(75.0, 61_000L + it * 900) }
        assertEquals(2500L, pace.eventGapMs(false, 118_700))
        assertEquals(300L, pace.eventGapMs(false, 200_000))
    }

    @Test
    fun bytesOverTheMinuteBudgetStretchTheIntervalAndTwiceThatHoldsTriggers() {
        val pace = SessionReplayPace()
        repeat(20) { pace.sent(30_000, it * 1000L) }
        assertEquals(3000L, pace.intervalMs(false))
        assertEquals(300L, pace.eventGapMs(false, 20_000))
        for (i in 20 until 41) pace.sent(30_000, i * 1000L)
        assertEquals(3000L, pace.eventGapMs(false, 41_000))
        for (i in 41 until 61) pace.sent(0, i * 1000L)
        assertEquals(2000L, pace.intervalMs(false))
    }

    @Test
    fun lowPowerKeepsRecordingWithIdleShotsEveryEightSeconds() {
        val pace = SessionReplayPace()
        pace.lowPower = true
        assertEquals(8000L, pace.intervalMs(false))
        assertEquals(300L, pace.eventGapMs(false, 0))
        assertEquals(500L, pace.intervalMs(true))
    }

    @Test
    fun eightSecondsIsTheLongest() {
        val pace = SessionReplayPace()
        repeat(20) { pace.spent(2000.0, it * 8000L) }
        assertEquals(8000L, pace.intervalMs(false))
    }
}

class MarkBoardTest {
    private val root = Any()
    private val other = Any()

    @Test
    fun theFrontLayerNamesTheTap() {
        val board = SessionMarkBoard<Any>()
        board.put("row", SessionMarkBoard.Placed(SessionViewMarkKind.Target("row"), root, SessionRect(0.0, 0.0, 400.0, 100.0), order = board.nextOrder()))
        board.put("dialog", SessionMarkBoard.Placed(SessionViewMarkKind.Layer, root, SessionRect(0.0, 0.0, 400.0, 400.0), listOf("d"), board.nextOrder()))
        board.put("ok", SessionMarkBoard.Placed(SessionViewMarkKind.Target("ok"), root, SessionRect(0.0, 300.0, 400.0, 50.0), listOf("d"), board.nextOrder()))
        assertNull(board.target(root, 10.0, 10.0))
        assertEquals("ok", board.target(root, 10.0, 310.0))
        assertNull(board.target(other, 10.0, 310.0))
        board.remove("dialog")
        board.remove("ok")
        assertEquals("row", board.target(root, 10.0, 10.0))
    }

    @Test
    fun masksAreTheWindowsOwn() {
        val board = SessionMarkBoard<Any>()
        val rect = SessionRect(1.0, 2.0, 3.0, 4.0)
        board.put(1, SessionMarkBoard.Placed(SessionViewMarkKind.Mask, root, rect))
        board.put(2, SessionMarkBoard.Placed(SessionViewMarkKind.Mask, other, rect))
        board.put(3, SessionMarkBoard.Placed(SessionViewMarkKind.Target("x"), root, rect))
        assertEquals(listOf(rect), board.masks(root))
    }
}
