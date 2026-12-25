package com.appgrowstack.action

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

public class AppAction(
    public val id: ActionId,
    private val reporter: ActionReporter,
    public val timeLimit: Duration? = DEFAULT_TIME_LIMIT,
    private val readiness: () -> ActionReadiness = { ActionReadiness.Ready },
    private val perform: suspend () -> ActionResult,
) {
    private val runningFlow = MutableStateFlow(false)
    private val lastResultFlow = MutableStateFlow<ActionResult?>(null)
    private val claimed = AtomicBoolean(false)

    @Volatile
    private var stoppedByReadiness = false

    public val running: StateFlow<Boolean> = runningFlow.asStateFlow()

    public val lastResult: StateFlow<ActionResult?> = lastResultFlow.asStateFlow()

    public fun readiness(): ActionReadiness = readiness.invoke()

    public fun buttonState(running: Boolean = this.running.value, lastResult: ActionResult? = this.lastResult.value): ActionButtonState {
        val now = readiness()
        val solved = stoppedByReadiness && now is ActionReadiness.Ready
        return ActionButtonState(now, running, if (solved) null else lastResult)
    }

    public suspend fun run(): ActionResult {
        val started = TimeSource.Monotonic.markNow()
        if (!claimed.compareAndSet(false, true)) {
            val busy = ActionResult.Blocked(ActionReason.BUSY)
            report(busy, started)
            return busy
        }
        try {
            val blocked = readiness.invoke() as? ActionReadiness.Blocked
            val result = if (blocked != null) {
                ActionResult.Blocked(blocked.reason)
            } else {
                runningFlow.value = true
                try {
                    limited()
                } finally {
                    runningFlow.value = false
                }
            }
            stoppedByReadiness = blocked != null
            lastResultFlow.value = result
            report(result, started)
            return result
        } finally {
            claimed.set(false)
        }
    }

    public fun clearResult() {
        stoppedByReadiness = false
        lastResultFlow.value = null
    }

    private suspend fun limited(): ActionResult {
        val limit = timeLimit ?: return attempt()
        return coroutineScope {
            val work = async { attempt() }
            select {
                work.onAwait { it }
                onTimeout(limit) {
                    work.cancel()
                    ActionResult.Failed(ActionReason.TIMEOUT)
                }
            }
        }
    }

    private suspend fun attempt(): ActionResult = try {
        perform()
    } catch (failure: ActionFailure) {
        ActionResult.Failed(failure.reason)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        ActionResult.Failed(reasonFor(error))
    }

    private fun report(result: ActionResult, started: TimeSource.Monotonic.ValueTimeMark) {
        reporter.report(ActionRecord(id, result, started.elapsedNow().inWholeMilliseconds))
    }

    public companion object {
        public val DEFAULT_TIME_LIMIT: Duration = 30.seconds

        public fun reasonFor(error: Throwable): ActionReason = when (error) {
            is ActionFailure -> error.reason
            is UnknownHostException, is ConnectException -> ActionReason.OFFLINE
            is SocketTimeoutException -> ActionReason.TIMEOUT
            is IOException -> ActionReason.OFFLINE
            else -> ActionReason.UNKNOWN
        }
    }
}
