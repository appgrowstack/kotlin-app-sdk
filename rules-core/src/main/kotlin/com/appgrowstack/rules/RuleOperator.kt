package com.appgrowstack.rules

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

public sealed interface RuleOperator {
    public data class Eq(val operand: JsonPrimitive) : RuleOperator
    public data class Ne(val operand: JsonPrimitive) : RuleOperator
    public data class OneOf(val operands: List<JsonPrimitive>) : RuleOperator
    public data class NoneOf(val operands: List<JsonPrimitive>) : RuleOperator
    public data class Gte(val bound: Double) : RuleOperator
    public data class Lte(val bound: Double) : RuleOperator
    public data class Exists(val wanted: Boolean) : RuleOperator

    public fun matches(value: JsonPrimitive?): Boolean? {
        if (value == null || value is JsonNull) return this is Exists && !wanted
        return when (this) {
            is Eq -> sameScalar(value, operand)
            is Ne -> sameScalar(value, operand)?.not()
            is OneOf -> contains(operands, value)
            is NoneOf -> contains(operands, value)?.not()
            is Gte -> value.number?.let { it >= bound }
            is Lte -> value.number?.let { it <= bound }
            is Exists -> wanted
        }
    }

    public companion object {
        internal val NAMES = setOf("eq", "ne", "in", "not_in", "gte", "lte", "exists")
        private const val MAX_OPERANDS = 50

        private fun contains(operands: List<JsonPrimitive>, value: JsonPrimitive): Boolean? {
            if (ScalarKind.of(operands.first()) != ScalarKind.of(value)) return null
            return operands.any { sameScalar(value, it) == true }
        }

        private fun scalar(json: JsonElement): JsonPrimitive = (json as? JsonPrimitive)?.takeIf { ScalarKind.of(it) != null } ?: invalid()

        internal fun parse(name: String, json: JsonElement): RuleOperator = when (name) {
            "eq" -> Eq(scalar(json))
            "ne" -> Ne(scalar(json))
            "in", "not_in" -> {
                val items = (json as? JsonArray)?.takeIf { it.size in 1..MAX_OPERANDS }?.map(::scalar) ?: invalid()
                if (items.distinctBy(ScalarKind::of).size != 1) invalid()
                if (name == "in") OneOf(items) else NoneOf(items)
            }
            "gte" -> Gte(json.number ?: invalid())
            "lte" -> Lte(json.number ?: invalid())
            else -> Exists(json.flag ?: invalid())
        }
    }
}
