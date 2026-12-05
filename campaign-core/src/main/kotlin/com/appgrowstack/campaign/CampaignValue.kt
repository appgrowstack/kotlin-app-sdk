package com.appgrowstack.campaign

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

public sealed interface CampaignValue {
    public data class StringValue(val value: String) : CampaignValue
    public data class IntValue(val value: Long) : CampaignValue
    public data class DoubleValue(val value: Double) : CampaignValue
    public data class BoolValue(val value: Boolean) : CampaignValue

    public enum class Kind { STRING, NUMBER, BOOL }

    public val kind: Kind
        get() = when (this) {
            is StringValue -> Kind.STRING
            is IntValue, is DoubleValue -> Kind.NUMBER
            is BoolValue -> Kind.BOOL
        }

    public val number: Double?
        get() = when (this) {
            is IntValue -> value.toDouble()
            is DoubleValue -> value
            else -> null
        }

    public fun sameAs(other: CampaignValue): Boolean? {
        if (kind != other.kind) return null
        return when {
            this is IntValue && other is IntValue -> value == other.value
            kind == Kind.NUMBER -> number == other.number
            else -> this == other
        }
    }

    public fun toJson(): JsonPrimitive = when (this) {
        is StringValue -> JsonPrimitive(value)
        is IntValue -> JsonPrimitive(value)
        is DoubleValue -> JsonPrimitive(value)
        is BoolValue -> JsonPrimitive(value)
    }

    public companion object {
        public fun of(value: String): CampaignValue = StringValue(value)
        public fun of(value: Int): CampaignValue = IntValue(value.toLong())
        public fun of(value: Long): CampaignValue = IntValue(value)
        public fun of(value: Double): CampaignValue = DoubleValue(value)
        public fun of(value: Boolean): CampaignValue = BoolValue(value)

        private val wholeNumber = Regex("^-?\\d+$")

        public fun fromJson(json: JsonElement?): CampaignValue? {
            if (json !is JsonPrimitive || json is JsonNull) return null
            if (json.isString) return StringValue(json.content)
            json.booleanOrNull?.let { return BoolValue(it) }
            if (wholeNumber.matches(json.content)) json.longOrNull?.let { return IntValue(it) }
            return json.doubleOrNull?.let { DoubleValue(it) }
        }
    }
}
