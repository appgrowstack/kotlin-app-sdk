package com.appgrowstack.rules

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public class RuleRejection(public val reason: Reason) : Exception(reason.name.lowercase()) {
    public enum class Reason { INVALID, UNKNOWN_OPERATOR, UNKNOWN_FACT }
}

internal fun invalid(): Nothing = throw RuleRejection(RuleRejection.Reason.INVALID)

public class RuleGrammar private constructor(
    public val subject: Subject,
    public val allowsCounts: Boolean,
    public val knowsFact: (String) -> Boolean,
) {
    public enum class Subject(public val key: String) { PROP("prop"), FACT("fact") }

    public companion object {
        public val PROPS: RuleGrammar = RuleGrammar(Subject.PROP, allowsCounts = false, knowsFact = { false })

        public fun facts(allowsCounts: Boolean, knowsFact: (String) -> Boolean = { true }): RuleGrammar =
            RuleGrammar(Subject.FACT, allowsCounts, knowsFact)
    }
}

public sealed interface RuleCondition {
    public data class All(val children: List<RuleCondition>) : RuleCondition
    public data class AnyOf(val children: List<RuleCondition>) : RuleCondition
    public data class Leaf(val subject: Subject, val operator: RuleOperator) : RuleCondition
    public data class Segment(val id: String, val not: Boolean = false) : RuleCondition
    public data class Count(val count: RuleCount) : RuleCondition

    public sealed interface Subject {
        public val name: String

        public data class Prop(override val name: String) : Subject
        public data class Fact(override val name: String) : Subject
    }

    public val counts: List<RuleCount>
        get() = when (this) {
            is All -> children.flatMap { it.counts }
            is AnyOf -> children.flatMap { it.counts }
            is Count -> listOf(count)
            is Leaf, is Segment -> emptyList()
        }

    public fun holds(
        props: (String) -> JsonPrimitive? = { null },
        facts: (String) -> JsonPrimitive? = { null },
        segments: Set<String> = emptySet(),
    ): Boolean = when (this) {
        is All -> children.all { it.holds(props, facts, segments) }
        is AnyOf -> children.any { it.holds(props, facts, segments) }
        is Leaf -> operator.matches(if (subject is Subject.Prop) props(subject.name) else facts(subject.name)) == true
        is Segment -> (id in segments) != not
        is Count -> false
    }

    public companion object {
        public const val MAX_DEPTH: Int = 3
        public const val MAX_COUNT_DAYS: Int = 90
        private val SEGMENT_ID = Regex("^[a-z][a-z0-9_]{0,39}$")

        public fun parse(json: JsonElement, grammar: RuleGrammar): RuleCondition = parse(json, grammar, 0)

        private fun parse(json: JsonElement, grammar: RuleGrammar, depth: Int): RuleCondition {
            if (json !is JsonObject || json.isEmpty()) invalid()
            val only = json.keys.singleOrNull()
            if (only == "all" || only == "any") {
                val items = json.getValue(only) as? JsonArray ?: invalid()
                if (depth >= MAX_DEPTH || items.isEmpty()) invalid()
                val children = items.map { parse(it, grammar, depth + 1) }
                return if (only == "all") All(children) else AnyOf(children)
            }
            val aboutFacts = grammar.subject == RuleGrammar.Subject.FACT
            if (aboutFacts && "segment" in json) return parseSegment(json)
            if (grammar.allowsCounts) RuleCount.Measure.entries.firstOrNull { it.code in json }?.let { return Count(RuleCount.parse(json, it)) }
            val name = json[grammar.subject.key].text
            val op = json.keys.firstOrNull { it != grammar.subject.key }
            if (json.size != 2 || name == null || op == null) invalid()
            if (op !in RuleOperator.NAMES) throw RuleRejection(RuleRejection.Reason.UNKNOWN_OPERATOR)
            if (aboutFacts && !grammar.knowsFact(name)) throw RuleRejection(RuleRejection.Reason.UNKNOWN_FACT)
            return Leaf(if (aboutFacts) Subject.Fact(name) else Subject.Prop(name), RuleOperator.parse(op, json.getValue(op)))
        }

        private fun parseSegment(json: JsonObject): Segment {
            if (json.keys.any { it != "segment" && it != "not" }) invalid()
            val id = json["segment"].text?.takeIf(SEGMENT_ID::matches) ?: invalid()
            if ("not" in json && json["not"].flag != true) invalid()
            return Segment(id, not = "not" in json)
        }
    }
}
