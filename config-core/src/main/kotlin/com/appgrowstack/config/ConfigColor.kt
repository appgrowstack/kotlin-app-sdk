package com.appgrowstack.config

import com.appgrowstack.rules.text
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public data class ConfigColor(val light: Long, val dark: Long) {
    public constructor(argb: Long) : this(argb, argb)

    public fun argb(dark: Boolean): Long = if (dark) this.dark else light

    public fun toJson(): JsonElement =
        if (light == dark) JsonPrimitive(hex(light)) else JsonObject(mapOf("light" to JsonPrimitive(hex(light)), "dark" to JsonPrimitive(hex(dark))))

    public companion object {
        private val HEX = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")

        public fun parse(json: JsonElement): ConfigColor? {
            if (json is JsonObject) {
                if (json.keys != setOf("light", "dark")) return null
                val light = parseHex(json["light"].text ?: return null) ?: return null
                val dark = parseHex(json["dark"].text ?: return null) ?: return null
                return ConfigColor(light, dark)
            }
            return parseHex(json.text ?: return null)?.let(::ConfigColor)
        }

        public fun parseHex(text: String): Long? {
            if (!HEX.matches(text)) return null
            val rgb = text.substring(1, 7).toLong(16)
            val alpha = if (text.length == 9) text.substring(7, 9).toLong(16) else 0xFFL
            return (alpha shl 24) or rgb
        }

        private fun hex(argb: Long): String {
            val rgb = "%06X".format(argb and 0xFFFFFFL)
            val alpha = (argb ushr 24) and 0xFFL
            return if (alpha == 0xFFL) "#$rgb" else "#$rgb" + "%02X".format(alpha)
        }
    }
}
