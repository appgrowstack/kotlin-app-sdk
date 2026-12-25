package com.appgrowstack.action

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AppActionTest {
    private val weekly = ActionId.of("ai_weekly")
    private val records = mutableListOf<ActionRecord>()
    private val reporter = ActionReporter { records += it }

    @Test
    fun doneIsReportedOnce() = runTest {
        var calls = 0
        val action = AppAction(weekly, reporter) { calls += 1; ActionResult.Done }
        assertEquals(ActionResult.Done, action.run())
        assertEquals(1, calls)
        assertEquals(ActionResult.Done, action.lastResult.value)
        assertEquals(listOf(ActionOutcome.DONE), records.map { it.outcome })
        assertNull(records.single().reason)
    }

    @Test
    fun blockedSkipsTheWorkAndReportsTheReason() = runTest {
        var practiced = false
        var calls = 0
        val action = AppAction(weekly, reporter, readiness = { if (practiced) ActionReadiness.Ready else ActionReadiness.Blocked(ActionReason.NO_DATA) }) {
            calls += 1
            ActionResult.Done
        }
        assertEquals(ActionReadiness.Blocked(ActionReason.NO_DATA), action.readiness())
        assertEquals(ActionResult.Blocked(ActionReason.NO_DATA), action.run())
        assertEquals(0, calls)
        practiced = true
        assertEquals(ActionResult.Done, action.run())
        assertEquals(listOf(ActionOutcome.BLOCKED, ActionOutcome.DONE), records.map { it.outcome })
        assertEquals(ActionReason.NO_DATA, records.first().reason)
    }

    @Test
    fun solvedReasonGoesAway() = runTest {
        var name = ""
        val action = AppAction(weekly, reporter, readiness = { if (name.isEmpty()) ActionReadiness.Blocked(ActionReason.NO_DATA) else ActionReadiness.Ready }) {
            ActionResult.Blocked(ActionReason.LIMIT)
        }
        action.run()
        assertEquals(ActionReason.NO_DATA, action.buttonState().shownReason)
        name = "読書"
        assertNull(action.buttonState().shownReason)
        action.run()
        assertEquals(ActionReason.LIMIT, action.buttonState().shownReason)
    }

    @Test
    fun thrownErrorsBecomeFailures() = runTest {
        assertEquals(ActionResult.Failed(ActionReason.LIMIT), AppAction(weekly, reporter) { throw ActionFailure(ActionReason.LIMIT) }.run())
        assertEquals(ActionResult.Failed(ActionReason.OFFLINE), AppAction(weekly, reporter) { throw UnknownHostException("api") }.run())
        assertEquals(ActionResult.Failed(ActionReason.UNKNOWN), AppAction(weekly, reporter) { error("odd") }.run())
        assertEquals(listOf(ActionReason.LIMIT, ActionReason.OFFLINE, ActionReason.UNKNOWN), records.map { it.reason })
    }

    @Test
    fun timeLimitEndsTheWait() = runTest {
        val action = AppAction(weekly, reporter, timeLimit = 50.milliseconds) {
            delay(30.seconds)
            ActionResult.Done
        }
        assertEquals(ActionResult.Failed(ActionReason.TIMEOUT), action.run())
        assertFalse(action.running.value)
        assertEquals(ActionReason.TIMEOUT, records.single().reason)
    }

    @Test
    fun secondTapWhileRunningIsBusy() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val action = AppAction(weekly, reporter) {
            calls += 1
            gate.await()
            ActionResult.Done
        }
        val first = async { action.run() }
        while (!action.running.value) yield()
        assertEquals(ActionResult.Blocked(ActionReason.BUSY), action.run())
        gate.complete(Unit)
        assertEquals(ActionResult.Done, first.await())
        assertEquals(1, calls)
        assertEquals(listOf(ActionOutcome.BLOCKED, ActionOutcome.DONE), records.map { it.outcome })
    }

    @Test
    fun codesAreNormalized() {
        assertEquals("not_enough_practice", ActionReason.of("Not Enough Practice").code)
        assertEquals("x9lives", ActionId.of("9lives").code)
        assertTrue(ActionCode.isValid("ai_weekly"))
        assertFalse(ActionCode.isValid("AI-weekly"))
        assertTrue(ActionReason.NO_DATA.isCommon)
        assertFalse(ActionReason.of("not_enough_practice").isCommon)
    }

    @Test
    fun recordParams() {
        val record = ActionRecord(weekly, ActionResult.Failed(ActionReason.SERVER), 120)
        assertEquals("action_result", ActionRecord.EVENT_NAME)
        assertEquals(mapOf("action" to "ai_weekly", "result" to "failed", "reason" to "server", "ms" to 120L), record.params)
        assertEquals(0L, ActionRecord(weekly, ActionResult.Done, -3).ms)
    }
}

class ActionButtonStateTest {
    @Test
    fun blockedShowsTheReason() {
        val state = ActionButtonState(ActionReadiness.Blocked(ActionReason.NO_DATA), false, null)
        kotlin.test.assertTrue(state.blocked)
        kotlin.test.assertEquals(ActionReason.NO_DATA, state.shownReason)
    }

    @Test
    fun failedShowsTheReasonUntilRunning() {
        kotlin.test.assertEquals(ActionReason.OFFLINE, ActionButtonState(ActionReadiness.Ready, false, ActionResult.Failed(ActionReason.OFFLINE)).shownReason)
        kotlin.test.assertNull(ActionButtonState(ActionReadiness.Ready, true, ActionResult.Failed(ActionReason.OFFLINE)).shownReason)
        kotlin.test.assertNull(ActionButtonState(ActionReadiness.Ready, false, ActionResult.Done).shownReason)
    }
}
