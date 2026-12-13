package com.appgrowstack.campaign

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

public sealed interface CampaignCondition {
    public data class All(val children: List<CampaignCondition>) : CampaignCondition
    public data class AnyOf(val children: List<CampaignCondition>) : CampaignCondition
    public data class Leaf(val subject: Subject, val operator: Operator) : CampaignCondition

    public data class Segment(val id: String, val not: Boolean = false) : CampaignCondition

    public data class Count(
        val measure: CountMeasure,
        val event: String,
        val where: CampaignCondition?,
        val whereJson: String,
        val withinDays: Int?,
        val operator: Operator,
    ) : CampaignCondition

    public enum class CountMeasure(public val code: String) { EVENT_COUNT("event_count"), DAYS_SINCE_EVENT("days_since_event") }

    public sealed interface Subject {
        public val name: String
        public data class Prop(override val name: String) : Subject
        public data class Fact(override val name: String) : Subject
    }

    public sealed interface Operator {
        public data class Eq(val operand: CampaignValue) : Operator
        public data class Ne(val operand: CampaignValue) : Operator
        public data class In(val operands: List<CampaignValue>) : Operator
        public data class NotIn(val operands: List<CampaignValue>) : Operator
        public data class Gte(val operand: Double) : Operator
        public data class Lte(val operand: Double) : Operator
        public data class Exists(val flag: Boolean) : Operator

        public fun matches(value: CampaignValue?): Boolean? {
            if (value == null) return if (this is Exists) !flag else false
            return when (this) {
                is Eq -> value.sameAs(operand)
                is Ne -> value.sameAs(operand)?.not()
                is In -> if (operands.first().kind != value.kind) null else operands.any { value.sameAs(it) == true }
                is NotIn -> if (operands.first().kind != value.kind) null else operands.none { value.sameAs(it) == true }
                is Gte -> value.number?.let { it >= operand }
                is Lte -> value.number?.let { it <= operand }
                is Exists -> flag
            }
        }
    }

    public companion object {
        internal const val MAX_DEPTH = 3
        internal const val MAX_COUNT_DAYS = 90
        private val countOperators = mapOf(
            CountMeasure.EVENT_COUNT to setOf("eq", "ne", "gte", "lte"),
            CountMeasure.DAYS_SINCE_EVENT to setOf("eq", "gte", "lte", "exists"),
        )
        private val operatorNames = setOf("eq", "ne", "in", "not_in", "gte", "lte", "exists")

        internal enum class Kind { PROP, FACT }

        internal fun parse(json: JsonElement, kind: Kind, registry: CampaignRegistry, depth: Int = 0): CampaignCondition {
            val obj = json as? JsonObject ?: throw CampaignRejection(CampaignRejectReason.INVALID)
            if (obj.isEmpty()) throw CampaignRejection(CampaignRejectReason.INVALID)
            if (obj.size == 1) {
                val (key, value) = obj.entries.first()
                if (key == "all" || key == "any") {
                    val items = value as? JsonArray
                    if (depth >= MAX_DEPTH || items == null || items.isEmpty()) throw CampaignRejection(CampaignRejectReason.INVALID)
                    val children = items.map { parse(it, kind, registry, depth + 1) }
                    return if (key == "all") All(children) else AnyOf(children)
                }
            }
            if ("segment" in obj) return parseSegment(obj, kind)
            if (kind == Kind.FACT) CountMeasure.entries.firstOrNull { it.code in obj }?.let { return parseCount(obj, it, registry) }
            val subjectKey = if (kind == Kind.PROP) "prop" else "fact"
            val name = (obj[subjectKey] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (obj.size != 2 || name == null || !CampaignNames.isName(name)) throw CampaignRejection(CampaignRejectReason.INVALID)
            val (opName, opValue) = obj.entries.first { it.key != subjectKey }
            if (opName !in operatorNames) throw CampaignRejection(CampaignRejectReason.UNKNOWN_OPERATOR)
            val subject = if (kind == Kind.FACT) {
                if (registry.fact(name) == null) throw CampaignRejection(CampaignRejectReason.UNKNOWN_FACT)
                Subject.Fact(name)
            } else {
                Subject.Prop(name)
            }
            return Leaf(subject, parseOperator(opName, opValue))
        }

        private fun parseCount(obj: JsonObject, measure: CountMeasure, registry: CampaignRegistry): Count {
            val invalid = CampaignRejection(CampaignRejectReason.INVALID)
            val spec = obj[measure.code] as? JsonObject
            val opName = obj.keys.firstOrNull { it != measure.code }
            if (obj.size != 2 || opName == null || spec == null) throw invalid
            if (opName !in countOperators.getValue(measure)) {
                throw CampaignRejection(if (opName in operatorNames) CampaignRejectReason.INVALID else CampaignRejectReason.UNKNOWN_OPERATOR)
            }
            val allowed = if (measure == CountMeasure.EVENT_COUNT) setOf("event", "where", "within_days") else setOf("event", "where")
            if (spec.keys.any { it !in allowed }) throw invalid
            val event = (spec["event"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content ?: throw invalid
            val within = spec["within_days"]?.let { raw ->
                (CampaignValue.fromJson(raw) as? CampaignValue.IntValue)?.value?.takeIf { it in 1..MAX_COUNT_DAYS }?.toInt() ?: throw invalid
            }
            val whereJson = spec["where"]?.takeIf { it !is JsonNull }
            val where = whereJson?.let { parse(it, Kind.PROP, registry) }
            val value = obj.getValue(opName)
            if (opName != "exists" && ((CampaignValue.fromJson(value) as? CampaignValue.IntValue)?.value ?: -1) < 0) throw invalid
            return Count(measure, event, where, CampaignJson.canonical(whereJson), within, parseOperator(opName, value))
        }

        private fun parseSegment(obj: JsonObject, kind: Kind): Segment {
            val invalid = CampaignRejection(CampaignRejectReason.INVALID)
            if (kind != Kind.FACT || obj.keys.any { it != "segment" && it != "not" }) throw invalid
            val id = (obj["segment"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw invalid
            if (!CampaignNames.isName(id)) throw invalid
            val not = obj["not"]?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.booleanOrNull ?: throw invalid } ?: false
            return Segment(id, not)
        }

        private fun parseOperator(name: String, value: JsonElement): Operator {
            val invalid = CampaignRejection(CampaignRejectReason.INVALID)
            return when (name) {
                "eq", "ne" -> {
                    val scalar = CampaignValue.fromJson(value) ?: throw invalid
                    if (name == "eq") Operator.Eq(scalar) else Operator.Ne(scalar)
                }
                "in", "not_in" -> {
                    val items = value as? JsonArray ?: throw invalid
                    if (items.size !in 1..50) throw invalid
                    val scalars = items.map { CampaignValue.fromJson(it) ?: throw invalid }
                    if (scalars.map { it.kind }.toSet().size != 1) throw invalid
                    if (name == "in") Operator.In(scalars) else Operator.NotIn(scalars)
                }
                "gte", "lte" -> {
                    val number = CampaignValue.fromJson(value)?.number ?: throw invalid
                    if (name == "gte") Operator.Gte(number) else Operator.Lte(number)
                }
                else -> {
                    val flag = (value as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: throw invalid
                    Operator.Exists(flag)
                }
            }
        }
    }
}

internal class CampaignRejection(val reason: CampaignRejectReason) : Exception(reason.code)
