package com.appgrowstack.launch

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.time.Duration
import kotlin.time.TimeSource

public enum class StartupStageResult(public val wire: String) {
    OK("ok"),
    TIMEOUT("timeout"),
    FAILED("failed"),
}

public data class StartupStageRecord(val stage: String, val ms: Long, val result: StartupStageResult) {
    public val params: Map<String, Any> get() = mapOf("stage" to stage, "result" to result.wire, "ms" to ms)

    public companion object {
        public const val EVENT_NAME: String = "startup_stage"
    }
}

public class StartupStage(public val name: String, public val limit: Duration, internal val work: suspend () -> Unit)

public sealed interface StartupStep {
    public val stages: List<StartupStage>

    public class Single(public val stage: StartupStage) : StartupStep {
        override val stages: List<StartupStage> get() = listOf(stage)
    }

    public class Together(override val stages: List<StartupStage>) : StartupStep

    public companion object {
        public fun stage(name: String, limit: Duration, work: suspend () -> Unit): StartupStep = Single(StartupStage(name, limit, work))

        public fun together(vararg stages: StartupStage): StartupStep = Together(stages.toList())
    }
}

public class Startup(
    public val steps: List<StartupStep>,
    private val scope: CoroutineScope,
    private val report: (StartupStageRecord) -> Unit,
) {
    @Volatile
    public var records: List<StartupStageRecord> = emptyList()
        private set

    @Volatile
    public var isFinished: Boolean = false
        private set

    public val stageNames: List<String> get() = steps.flatMap { it.stages }.map { it.name }

    public suspend fun run(): List<StartupStageRecord> {
        for (step in steps) {
            val running = step.stages.map { stage -> scope.async { measure(stage).also(report) } }
            records = records + running.map { it.await() }
        }
        isFinished = true
        return records
    }

    private suspend fun measure(stage: StartupStage): StartupStageRecord {
        val started = TimeSource.Monotonic.markNow()
        val work: Deferred<StartupStageResult> = scope.async {
            try {
                stage.work()
                StartupStageResult.OK
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                StartupStageResult.FAILED
            }
        }
        val result = select {
            work.onAwait { it }
            onTimeout(stage.limit) { StartupStageResult.TIMEOUT }
        }
        return StartupStageRecord(stage.name, started.elapsedNow().inWholeMilliseconds, result)
    }
}
