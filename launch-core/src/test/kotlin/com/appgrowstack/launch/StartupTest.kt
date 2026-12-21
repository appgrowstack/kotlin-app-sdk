package com.appgrowstack.launch

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class StartupTest {
    @Test
    fun timeoutMovesOn() = runTest {
        val reported = mutableListOf<StartupStageRecord>()
        val order = mutableListOf<String>()
        val startup = Startup(
            listOf(
                StartupStep.stage("notifications", 50.milliseconds) { awaitCancellation() },
                StartupStep.stage("catalog", 5.seconds) { order += "catalog" },
            ),
            backgroundScope,
        ) { reported += it }
        val records = startup.run()
        assertEquals(listOf("notifications", "catalog"), records.map { it.stage })
        assertEquals(listOf(StartupStageResult.TIMEOUT, StartupStageResult.OK), records.map { it.result })
        assertEquals(listOf("catalog"), order)
        assertEquals(listOf("notifications", "catalog"), reported.map { it.stage })
        assertTrue(startup.isFinished)
    }

    @Test
    fun failureMovesOn() = runTest {
        val startup = Startup(
            listOf(
                StartupStep.stage("config", 5.seconds) { error("broken") },
                StartupStep.stage("home", 5.seconds) {},
            ),
            backgroundScope,
        ) {}
        assertEquals(listOf(StartupStageResult.FAILED, StartupStageResult.OK), startup.run().map { it.result })
    }

    @Test
    fun togetherRunsAtOnce() = runTest {
        val reported = mutableListOf<String>()
        val startup = Startup(
            listOf(
                StartupStep.together(
                    StartupStage("a", 5.seconds) { delay(150) },
                    StartupStage("b", 5.seconds) { delay(150) },
                    StartupStage("stuck", 200.milliseconds) { awaitCancellation() },
                ),
            ),
            backgroundScope,
        ) { reported += it.stage }
        val started = testScheduler.currentTime
        val records = startup.run()
        assertEquals(200L, testScheduler.currentTime - started)
        assertEquals(listOf("a", "b", "stuck"), records.map { it.stage })
        assertEquals(listOf(StartupStageResult.OK, StartupStageResult.OK, StartupStageResult.TIMEOUT), records.map { it.result })
        assertEquals(listOf("a", "b", "stuck"), reported)
        assertEquals(listOf("a", "b", "stuck"), startup.stageNames)
        assertEquals(StartupStageRecord.EVENT_NAME, "startup_stage")
    }
}
