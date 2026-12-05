package com.appgrowstack.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.OffsetDateTime

public enum class ConfigFlagType(public val wire: String) {
    BOOL("bool"), INT("int"), DOUBLE("double"), STRING("string"), JSON("json");

    public companion object {
        public fun of(wire: String): ConfigFlagType? = entries.firstOrNull { it.wire == wire }
    }
}

public enum class ConfigValueSource(public val wire: String) {
    FALLBACK("fallback"), RULE("rule"), EXPERIMENT("experiment"),

    GLOBAL_HOLDOUT("global_holdout"),
    DEFAULT("default"),
}

public data class ConfigRead(
    val key: String,
    val value: JsonElement,
    val source: ConfigValueSource,
    val variant: String?,
)

public data class ConfigEvent(val name: String, val params: JsonObject)

public enum class ConfigAssignmentSource(public val wire: String) {
    APP_TRANSACTION("app_transaction"),

    ANDROID_ID("android_id"),

    INSTALL_ID("install_id"),
}

public data class ConfigAssignment(val id: String, val source: ConfigAssignmentSource)

public class ConfigSession(
    setText: String?,
    storedText: String? = null,
    private val facts: (String) -> JsonPrimitive?,
    private val assignment: ConfigAssignment,
    private val internal: Boolean,
    private val now: Instant,
    private val record: (ConfigEvent) -> Unit = {},
    private val segments: Set<String> = emptySet(),
    private val person: String = assignment.id,
) {
    private val sent = HashSet<String>()
    private val exposed = HashSet<String>()
    private val parsed = HashMap<String, Result<ParsedFlag>>()
    private val set: LoadedSet?

    init {
        set = load(setText, storedText)
    }

    public val setVersion: Int get() = set?.version ?: 0

    private fun emit(event: ConfigEvent) {
        val p = event.params
        val id = if (event.name == EXPOSED) "e:${p.str("key")}" else "r:${p.str("key")}:${p.str("reason")}:${p["set_version"]}"
        if (!sent.add(id)) return
        record(event)
    }

    private fun rejected(key: String, reason: String, version: Int) = emit(
        ConfigEvent(REJECTED, buildJsonObject { put("key", key); put("reason", reason); put("set_version", version) }),
    )

    private fun load(setText: String?, storedText: String?): LoadedSet? {
        if (setText == null) return asSet(storedText?.let(::parseOrNull))
        val json = parseOrNull(setText)
        if (json !is JsonObject) {
            rejected(SET, "parse_error", 0)
            return asSet(storedText?.let(::parseOrNull))
        }
        val schemaVersion = json["schema_version"].number()
        if (schemaVersion != SCHEMA_VERSION.toDouble()) {
            val v = json["version"].number()
            rejected(SET, "schema_too_new", if (v != null && v == Math.floor(v)) v.toInt() else 0)
            return asSet(storedText?.let(::parseOrNull))
        }
        return asSet(json) ?: run {
            rejected(SET, "parse_error", 0)
            asSet(storedText?.let(::parseOrNull))
        }
    }

    private fun flag(key: String): Result<ParsedFlag>? {
        val s = set ?: return null
        val json = s.flags[key] ?: return null
        return parsed.getOrPut(key) { runCatching { ConfigRules.parseFlag(json) } }
    }

    @Synchronized
    public fun read(key: String, type: ConfigFlagType, fallback: JsonElement): ConfigRead {
        val result = flag(key) ?: return ConfigRead(key, fallback, ConfigValueSource.FALLBACK, null)
        val version = set!!.version
        val f = result.getOrNull()
        if (f == null) {
            rejected(key, "invalid", version)
            return ConfigRead(key, fallback, ConfigValueSource.FALLBACK, null)
        }
        if (f.type != type) {
            rejected(key, "type_mismatch", version)
            return ConfigRead(key, fallback, ConfigValueSource.FALLBACK, null)
        }
        for (rule in f.rules) {
            if (!ConfigRules.versionFits(rule.appVersion, facts)) continue
            if (rule.condition == null || ConfigRules.matches(rule.condition, facts, segments)) return ConfigRead(key, rule.value, ConfigValueSource.RULE, null)
        }
        val e = f.experiment
        val running = e != null && !now.isBefore(e.startsAt) && (e.endsAt == null || now.isBefore(e.endsAt))
        if (e != null && running && ConfigRules.versionFits(e.appVersion, facts)) {
            if (set.globalHoldout && ConfigExperiment.inGlobalHoldout(set.project, person, internal)) {
                return ConfigRead(key, e.variants[0].value, ConfigValueSource.GLOBAL_HOLDOUT, null)
            }
            val weights = e.variants.map { it.weight }
            val pinned = internal || (e.priceTest && assignment.source == ConfigAssignmentSource.INSTALL_ID)
            val index = ConfigExperiment.variant(set.project, assignment.id, e.id, weights, pinned).index
            val chosen = e.variants[index]
            if (exposed.add(key)) {
                val propensity = ConfigExperiment.propensity(weights, index, pinned)
                emit(ConfigEvent(EXPOSED, buildJsonObject {
                    put("key", key); put("experiment", e.id); put("variant", chosen.name); put("set_version", version)
                    put("propensity", propensity); put("policy_version", version)
                    put("assignment_source", assignment.source.wire)
                }))
            }
            return ConfigRead(key, chosen.value, ConfigValueSource.EXPERIMENT, chosen.name)
        }
        return ConfigRead(key, f.default, ConfigValueSource.DEFAULT, null)
    }

    internal class LoadedSet(val project: String, val version: Int, val flags: JsonObject, val globalHoldout: Boolean)

    public companion object {
        public const val SCHEMA_VERSION: Int = 1
        public const val EXPOSED: String = "config_exposed"
        public const val REJECTED: String = "config_rejected"
        private const val SET = "_set"
        private val json = Json { isLenient = false }

        internal fun parseOrNull(text: String): JsonElement? = try {
            json.parseToJsonElement(text)
        } catch (_: Exception) {
            null
        }

        internal fun asSet(element: JsonElement?): LoadedSet? {
            if (element !is JsonObject) return null
            if (element["schema_version"].number() != SCHEMA_VERSION.toDouble()) return null
            val project = (element["project"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val version = element["version"].number() ?: return null
            val flags = element["flags"] as? JsonObject ?: return null
            return LoadedSet(project, version.toInt(), flags, globalHoldout = element["global_holdout"].bool() == true)
        }

        public fun versionOf(text: String): Int = asSet(parseOrNull(text))?.version ?: 0

        public fun isUsable(text: String): Boolean = asSet(parseOrNull(text)) != null
    }
}

private fun JsonObject.str(name: String): String = (this[name] as? JsonPrimitive)?.content ?: ""

internal fun JsonElement?.number(): Double? {
    val p = this as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    if (p.content == "true" || p.content == "false") return null
    return p.content.toDoubleOrNull()?.takeIf { it.isFinite() }
}

internal fun JsonElement?.bool(): Boolean? {
    val p = this as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    return when (p.content) { "true" -> true; "false" -> false; else -> null }
}

internal fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun parseTime(text: String): Instant? = try {
    OffsetDateTime.parse(text).toInstant()
} catch (_: Exception) {
    null
}

internal fun isJsonValue(e: JsonElement): Boolean = e is JsonObject || e is JsonArray
