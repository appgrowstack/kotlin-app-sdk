package com.appgrowstack.rules

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

public data class AppVersion(val major: Int, val minor: Int = 0, val patch: Int = 0) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    override fun toString(): String = "$major.$minor.$patch"

    public companion object {
        public fun parse(text: String): AppVersion? = parse(text, 1..4)

        public fun parseAppVersion(text: String): AppVersion? = parse(text, 2..3)

        private fun parse(text: String, allowed: IntRange): AppVersion? {
            val parts = text.split(".")
            if (parts.size !in allowed || !parts.all(::isDigits)) return null
            val numbers = parts.take(3).map { it.toIntOrNull() ?: return null }
            return AppVersion(numbers[0], numbers.getOrElse(1) { 0 }, numbers.getOrElse(2) { 0 })
        }

        private fun isDigits(part: String): Boolean = part.isNotEmpty() && part.all { it in '0'..'9' }
    }
}

public data class AppVersionRange(val min: AppVersion, val exclude: List<AppVersion> = emptyList()) {
    public operator fun contains(version: AppVersion): Boolean = version >= min && version !in exclude

    public companion object {
        public fun parse(json: JsonElement?): AppVersionRange? {
            if (json !is JsonObject) return null
            val min = json["min"].text?.let(AppVersion::parseAppVersion) ?: return null
            val exclude = (json["exclude"] as? JsonArray ?: return null).map { it.text?.let(AppVersion::parseAppVersion) ?: return null }
            return AppVersionRange(min, exclude)
        }

        public fun platforms(json: JsonElement?): Map<String, AppVersionRange>? {
            if (json !is JsonObject) return null
            return json.mapValues { (_, range) -> parse(range) ?: return null }
        }
    }
}
