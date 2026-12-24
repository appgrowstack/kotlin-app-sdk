package com.appgrowstack.stack.setup

import com.appgrowstack.action.ActionId
import com.appgrowstack.action.ActionReason
import com.appgrowstack.action.ActionRecord
import com.appgrowstack.action.ActionResult
import com.appgrowstack.analytics.AnalyticsClient
import com.appgrowstack.analytics.AnalyticsEvent
import com.appgrowstack.analytics.AnalyticsValue
import com.appgrowstack.launch.StartupStep
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class ActionAnalyticsTest {
    private val tracked = mutableListOf<AnalyticsEvent>()
    private val analytics = AnalyticsClient { tracked += it }

    @Test
    fun aFailedActionIsSentWithItsReason() {
        val record = ActionRecord(ActionId.of("restore_purchase"), ActionResult.Failed(ActionReason.OFFLINE), 120)
        analytics.actionReporter().report(record)
        val event = tracked.single()
        assertEquals("action_result", event.name)
        assertEquals(
            mapOf(
                "action" to AnalyticsValue.Text("restore_purchase"), "result" to AnalyticsValue.Text("failed"),
                "reason" to AnalyticsValue.Text("offline"), "ms" to AnalyticsValue.Count(120),
            ),
            event.parameters,
        )
    }

    @Test
    fun everyStartupStageIsSent() = runTest {
        analytics.startup(
            listOf(StartupStep.stage("config", 1.seconds) {}, StartupStep.stage("store", 1.seconds) { error("no store") }),
            backgroundScope,
        ).run()
        assertEquals(listOf("startup_stage", "startup_stage"), tracked.map { it.name })
        assertEquals(
            listOf("config" to "ok", "store" to "failed"),
            tracked.map { (it.parameters["stage"] as AnalyticsValue.Text).value to (it.parameters["result"] as AnalyticsValue.Text).value },
        )
    }
}
