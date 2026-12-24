package com.appgrowstack.rules

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.util.Base64

public class SigningKey(public val id: String, internal val publicKey: ByteArray) {
    public companion object {
        public fun of(id: String, base64: String): SigningKey? =
            runCatching { Base64.getDecoder().decode(base64) }.getOrNull()?.takeIf { it.size == 32 }?.let { SigningKey(id, it) }
    }
}

public object SetSignature {
    public const val MAX_KEYS: Int = 2

    public fun verify(setText: String, keys: List<SigningKey>): Boolean {
        val known = keys.take(MAX_KEYS)
        if (known.isEmpty()) return true
        val set = runCatching { Json.parseToJsonElement(setText) }.getOrNull() as? JsonObject ?: return false
        val signature = set["signature"].text?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: return false
        val key = known.firstOrNull { it.id == set["key_id"].text } ?: return false
        val message = runCatching { canonical(JsonObject(set - "signature" - "key_id")) }.getOrNull() ?: return false
        return Ed25519.verify(key.publicKey, message.toByteArray(Charsets.UTF_8), signature)
    }

    public fun canonical(element: JsonElement): String = StringBuilder().also { write(element, it) }.toString()

    private fun write(e: JsonElement, out: StringBuilder) {
        when (e) {
            is JsonObject -> {
                out.append('{')
                e.keys.sorted().forEachIndexed { i, key ->
                    if (i > 0) out.append(',')
                    string(key, out)
                    out.append(':')
                    write(e.getValue(key), out)
                }
                out.append('}')
            }
            is JsonArray -> {
                out.append('[')
                e.forEachIndexed { i, item -> if (i > 0) out.append(','); write(item, out) }
                out.append(']')
            }
            is JsonNull -> out.append("null")
            is JsonPrimitive -> when {
                e.isString -> string(e.content, out)
                e.content == "true" || e.content == "false" -> out.append(e.content)
                else -> out.append(number(e.content))
            }
        }
    }

    private fun number(text: String): String {
        val d = text.toDouble()
        require(d.isFinite())
        if (d == 0.0) return "0"
        val decimal = BigDecimal(Math.abs(d).toString()).stripTrailingZeros()
        val digits = decimal.unscaledValue().toString()
        val k = digits.length
        val n = k - decimal.scale()
        val body = when {
            n in k..21 -> digits + "0".repeat(n - k)
            n in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
            n in -5..0 -> "0." + "0".repeat(-n) + digits
            else -> {
                val e = n - 1
                val mantissa = if (k == 1) digits else digits[0] + "." + digits.substring(1)
                mantissa + "e" + (if (e > 0) "+" else "-") + Math.abs(e)
            }
        }
        return if (d < 0) "-$body" else body
    }

    private fun string(text: String, out: StringBuilder) {
        out.append('"')
        for (c in text) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
            }
        }
        out.append('"')
    }
}
