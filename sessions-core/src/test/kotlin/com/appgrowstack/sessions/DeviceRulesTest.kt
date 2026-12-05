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
        assertEquals(SessionReplayStopReason.LOW_POWER, SessionRules.replayRest(true, true, 5, false))
        assertEquals(SessionReplayStopReason.THERMAL, SessionRules.replayRest(false, true, 5, false))
        assertEquals(SessionReplayStopReason.BATTERY, SessionRules.replayRest(false, false, 19, false))
        assertNull(SessionRules.replayRest(false, false, 19, true))
        assertNull(SessionRules.replayRest(false, false, 20, false))
        assertNull(SessionRules.replayRest(false, false, -1, false))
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
        assertEquals(SessionPixelSize(4096, 10), SessionRules.replayFrameSize(9000, 10, 0f))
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
    private val interval = 1000L

    @Test
    fun aNewWindowWaitsThreeTenthsOrTheInterval() {
        val shots = SessionReplayShots()
        assertEquals(1000L, shots.attached(0, "home", interval))
        assertNull(shots.drawn(100, true, "home", interval))
        assertEquals(SessionReplayShots.Step.Take, shots.due(1000, busy = false, intervalMs = interval))
        shots.took(1000)
        assertEquals(2000L, shots.drawn(1100, true, "home", interval))
    }

    @Test
    fun aNewScreenReplacesThePlannedShot() {
        val shots = SessionReplayShots()
        shots.took(10_000)
        assertEquals(11_000L, shots.drawn(10_100, true, null, interval))
        assertEquals(11_100L, shots.drawn(10_800, true, "detail", interval))
        assertEquals(15_300L, shots.drawn(15_000, true, "home", interval))
    }

    @Test
    fun aTapAndADragPlanTheirOwnDelays() {
        val shots = SessionReplayShots()
        shots.took(0)
        shots.touchDown()
        assertEquals(SessionReplayShots.Step.Skip, shots.due(5000, busy = false, intervalMs = interval))
        assertEquals(5500L, shots.touchUp(5000, dragged = false, intervalMs = interval))
        assertEquals(6200L, shots.touchUp(6000, dragged = true, intervalMs = interval))
        assertTrue(shots.settling)
        assertEquals(6500L, shots.drawn(6300, true, null, interval))
        assertEquals(SessionReplayShots.Step.Take, shots.due(6500, busy = false, intervalMs = interval))
        assertFalse(shots.settling)
    }

    @Test
    fun aBusyEncoderPutsTheShotOff() {
        val shots = SessionReplayShots()
        shots.took(0)
        assertEquals(SessionReplayShots.Step.Later(5200), shots.due(5000, busy = true, intervalMs = interval))
    }

    @Test
    fun nothingIsPlannedWhileTheRecordingRests() {
        val shots = SessionReplayShots()
        shots.touchUp(0, dragged = true, intervalMs = interval)
        assertNull(shots.drawn(100, false, null, interval))
        assertFalse(shots.settling)
    }

    @Test
    fun comingBackForgetsTheFingerAndTheDrag() {
        val shots = SessionReplayShots()
        shots.touchDown()
        shots.touchUp(0, dragged = true, intervalMs = interval)
        shots.touchDown()
        shots.enteredForeground()
        assertFalse(shots.touching)
        assertFalse(shots.settling)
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
