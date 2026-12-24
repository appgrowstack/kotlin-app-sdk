package com.appgrowstack.stack.setup

import com.appgrowstack.action.ActionRecord
import com.appgrowstack.action.ActionReporter
import com.appgrowstack.analytics.AnalyticsClient
import com.appgrowstack.analytics.AnalyticsEvent
import com.appgrowstack.analytics.AnalyticsValue
import com.appgrowstack.launch.Startup
import com.appgrowstack.launch.StartupStageRecord
import com.appgrowstack.launch.StartupStep
import kotlinx.coroutines.CoroutineScope

public data class ActionResultEvent(val record: ActionRecord) : AnalyticsEvent {
    override val name: String get() = ActionRecord.EVENT_NAME
    override val parameters: Map<String, AnalyticsValue> get() = analyticsValues(record.params)
}

public data class StartupStageEvent(val record: StartupStageRecord) : AnalyticsEvent {
    override val name: String get() = StartupStageRecord.EVENT_NAME
    override val parameters: Map<String, AnalyticsValue> get() = analyticsValues(record.params)
}

public fun AnalyticsClient.actionReporter(): ActionReporter = ActionReporter { track(ActionResultEvent(it)) }

public fun AnalyticsClient.startup(steps: List<StartupStep>, scope: CoroutineScope): Startup =
    Startup(steps, scope) { track(StartupStageEvent(it)) }

private fun analyticsValues(params: Map<String, Any>): Map<String, AnalyticsValue> = params.mapValues { (_, value) ->
    when (value) {
        is Number -> AnalyticsValue.Count(value.toLong())
        else -> AnalyticsValue.Text(value.toString())
    }
}
