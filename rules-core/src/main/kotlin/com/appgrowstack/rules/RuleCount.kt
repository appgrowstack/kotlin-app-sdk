package com.appgrowstack.rules

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

public data class RuleCountKey(val event: String, val whereJson: JsonElement)

public data class RuleCount(
    val measure: Measure,
    val key: RuleCountKey,
    val condition: RuleCondition?,
    val withinDays: Int?,
    val operator: RuleOperator,
) {
    public enum class Measure(public val code: String, internal val operators: Set<String>, internal val specKeys: Set<String>) {
        EVENT_COUNT("event_count", setOf("eq", "ne", "gte", "lte"), setOf("event", "where", "within_days")),
        DAYS_SINCE_EVENT("days_since_event", setOf("eq", "gte", "lte", "exists"), setOf("event", "where")),
    }

    public companion object {
        internal fun parse(json: JsonObject, measure: Measure): RuleCount {
            val spec = json[measure.code] as? JsonObject
            val op = json.keys.firstOrNull { it != measure.code }
            if (json.size != 2 || spec == null || op == null) invalid()
            if (op !in measure.operators) {
                throw RuleRejection(if (op in RuleOperator.NAMES) RuleRejection.Reason.INVALID else RuleRejection.Reason.UNKNOWN_OPERATOR)
            }
            if (spec.keys.any { it !in measure.specKeys }) invalid()
            val event = spec["event"].text?.takeIf { it.isNotEmpty() } ?: invalid()
            val withinDays = spec["within_days"]?.let { it.whole?.takeIf { days -> days in 1..RuleCondition.MAX_COUNT_DAYS }?.toInt() ?: invalid() }
            val whereJson = spec["where"] ?: JsonNull
            val condition = if (whereJson is JsonNull) null else RuleCondition.parse(whereJson, RuleGrammar.PROPS)
            val value = json.getValue(op)
            if (op != "exists" && (value.whole ?: -1) < 0) invalid()
            return RuleCount(measure, RuleCountKey(event, whereJson), condition, withinDays, RuleOperator.parse(op, value))
        }
    }
}
