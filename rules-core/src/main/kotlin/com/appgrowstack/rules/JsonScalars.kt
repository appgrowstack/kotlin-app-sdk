package com.appgrowstack.rules

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

public val JsonElement?.text: String?
    get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

public val JsonElement?.flag: Boolean?
    get() = (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

public val JsonElement?.number: Double?
    get() = (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }

public val JsonElement?.whole: Long?
    get() = number?.let { rounded ->
        (this as JsonPrimitive).content.toLongOrNull() ?: rounded.takeIf { it == Math.rint(it) && Math.abs(it) <= MAX_EXACT }?.toLong()
    }

internal enum class ScalarKind {
    TEXT, NUMBER, FLAG;

    companion object {
        fun of(json: JsonElement?): ScalarKind? = when {
            json.text != null -> TEXT
            json.flag != null -> FLAG
            json.number != null -> NUMBER
            else -> null
        }
    }
}

internal fun sameScalar(a: JsonElement, b: JsonElement): Boolean? {
    val kind = ScalarKind.of(a)
    if (kind == null || kind != ScalarKind.of(b)) return null
    return when (kind) {
        ScalarKind.TEXT -> a.text == b.text
        ScalarKind.FLAG -> a.flag == b.flag
        ScalarKind.NUMBER -> {
            val left = (a as JsonPrimitive).content.toLongOrNull()
            val right = (b as JsonPrimitive).content.toLongOrNull()
            if (left != null && right != null) left == right else a.number == b.number
        }
    }
}

private const val MAX_EXACT = 9_007_199_254_740_991.0
