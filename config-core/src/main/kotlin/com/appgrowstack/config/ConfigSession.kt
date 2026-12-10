package com.appgrowstack.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.appgrowstack.experiment.Assignment
import com.appgrowstack.experiment.Experiment
import com.appgrowstack.experiment.ExperimentAssignment
import com.appgrowstack.experiment.ExperimentSide
import java.time.Instant
import java.time.OffsetDateTime

public enum class ConfigFlagType(public val wire: String) {
    BOOL("bool"), INT("int"), DOUBLE("double"), STRING("string"), JSON("json"), TEXT("text"), COLOR("color");

    public companion object {
        public fun of(wire: String): ConfigFlagType? = entries.firstOrNull { it.wire == wire }
    }
}

public enum class ConfigValueSource(public val wire: String) {
    FALLBACK("fallback"),
    FALLBACK_LANG("fallback_lang"),
    RULE("rule"),
    EXPERIMENT("experiment"),
    GLOBAL_HOLDOUT("global_holdout"),
    DEFAULT("default"),
}

public enum class ConfigExposureSurface(public val wire: String) {
    PARAM("param"), SCREEN("screen"), PRICE("price"),
}

public data class ConfigExposure(
    val experiment: String,
    val variant: String,
    val layer: String,
    val propensity: Double,
)

public data class ConfigRead(
    val key: String,
    val value: JsonElement,
    val source: ConfigValueSource,
    val variant: String? = null,
    val exposure: ConfigExposure? = null,
)

public data class ConfigEvent(val name: String, val params: JsonObject)

public class ConfigSession(
    setText: String?,
    storedText: String? = null,
    private val facts: (String) -> JsonPrimitive?,
    private val assignment: Assignment,
    private val internal: Boolean,
    private val now: Instant,
    private val record: (ConfigEvent) -> Unit = {},
    private val segments: Set<String> = emptySet(),
    private val person: String = assignment.id,
) {
    private val sent = HashSet<String>()
    private val parsed = HashMap<String, Result<ParsedFlag>>()
    private val resolved = HashMap<String, ConfigRead>()
    private var experiments: List<ParsedExperiment>? = null
    private val set: LoadedSet?

    init {
        set = load(setText, storedText)
    }

    public val setVersion: Int get() = set?.version ?: 0

    @Volatile
    public var preview: ConfigPreview = ConfigPreview.None

    private fun emit(id: String, event: ConfigEvent) {
        if (!sent.add(id)) return
        record(event)
    }

    private fun rejected(key: String, reason: String, version: Int) = emit(
        "r:$key:$reason:$version",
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

    private fun experiments(): List<ParsedExperiment> = experiments ?: run {
        val loaded = set ?: return emptyList()
        loaded.experiments.mapNotNull { raw ->
            runCatching { ConfigRules.parseExperiment(raw) }.getOrElse {
                val id = ((raw as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "?"
                rejected("_experiment:$id", "invalid", loaded.version)
                null
            }
        }.also { experiments = it }
    }

    @Synchronized
    public fun read(key: String, type: ConfigFlagType, fallback: JsonElement): ConfigRead {
        val got = resolve(key, type, fallback)
        resolved[key] = got
        return got
    }

    @Synchronized
    public fun expose(key: String, surface: ConfigExposureSurface = ConfigExposureSurface.PARAM) {
        val exposure = resolved[key]?.exposure ?: return
        val version = setVersion
        emit("x:${exposure.experiment}", ConfigEvent(EXPOSED, buildJsonObject {
            put("experiment", exposure.experiment); put("variant", exposure.variant); put("layer", exposure.layer); put("key", key)
            put("set_version", version); put("propensity", exposure.propensity); put("policy_version", version)
            put("assignment_source", assignment.source.wire); put("surface", surface.wire)
        }))
    }

    private fun finish(type: ConfigFlagType, read: ConfigRead, fallback: JsonElement): ConfigRead {
        if (type != ConfigFlagType.TEXT) return read
        val picked = ConfigRules.pickLang(read.value as JsonObject, facts("lang").string())
            ?: return ConfigRead(read.key, fallback, ConfigValueSource.FALLBACK_LANG)
        return read.copy(value = JsonPrimitive(picked))
    }

    private fun resolve(key: String, type: ConfigFlagType, fallback: JsonElement): ConfigRead {
        val miss = ConfigRead(key, fallback, ConfigValueSource.FALLBACK)
        val result = flag(key) ?: return miss
        val loaded = set!!
        val version = loaded.version
        val f = result.getOrNull()
        if (f == null) {
            rejected(key, "invalid", version)
            return miss
        }
        if (f.type != type) {
            rejected(key, "type_mismatch", version)
            return miss
        }
        val forced = preview
        for (e in experiments()) {
            if (!e.changes(key)) continue
            val name = forced.variants[e.id] ?: continue
            val chosen = e.variants.firstOrNull { it.name == name } ?: continue
            val v = chosen.values[key] ?: f.default
            if (!ConfigRules.fits(type, v)) {
                rejected(key, "invalid", version)
                return miss
            }
            return finish(type, ConfigRead(key, v, ConfigValueSource.EXPERIMENT, name, ConfigExposure(e.id, name, e.layer, 1.0)), fallback)
        }
        val matches = { c: ConfigCondition? -> c == null || ConfigRules.matches(c, facts, segments) }
        for (rule in f.rules) {
            if (ConfigRules.versionFits(rule.appVersion, facts) && matches(rule.condition)) {
                return finish(type, ConfigRead(key, rule.value, ConfigValueSource.RULE), fallback)
            }
        }
        for (e in experiments()) {
            if (!e.changes(key)) continue
            if (now.isBefore(e.startsAt) || (e.endsAt != null && !now.isBefore(e.endsAt))) continue
            if (!ConfigRules.versionFits(e.appVersion, facts) || !matches(e.condition)) continue
            val valueOf = { i: Int ->
                val v = e.variants[i].values[key]
                when {
                    v == null -> f.default
                    ConfigRules.fits(type, v) -> v
                    else -> {
                        rejected(key, "invalid", version)
                        null
                    }
                }
            }
            if (loaded.globalHoldout && Experiment.globalHoldoutSide(loaded.project, person, internal).side == ExperimentSide.HOLDOUT) {
                val v = valueOf(0) ?: return miss
                return finish(type, ConfigRead(key, v, ConfigValueSource.GLOBAL_HOLDOUT), fallback)
            }
            val got = Experiment.assign(loaded.project, assignment, e.spec(), internal, now) as? ExperimentAssignment.In ?: continue
            val v = valueOf(got.index) ?: return miss
            val chosen = e.variants[got.index]
            val exposure = ConfigExposure(e.id, chosen.name, e.layer, got.propensity)
            return finish(type, ConfigRead(key, v, ConfigValueSource.EXPERIMENT, chosen.name, exposure), fallback)
        }
        return finish(type, ConfigRead(key, f.default, ConfigValueSource.DEFAULT), fallback)
    }

    internal class LoadedSet(val project: String, val version: Int, val flags: JsonObject, val experiments: JsonArray, val globalHoldout: Boolean)

    public companion object {
        public const val SCHEMA_VERSION: Int = 1
        public const val EXPOSED: String = "experiment_exposed"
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
            val experiments = element["experiments"]?.let { it as? JsonArray ?: return null } ?: JsonArray(emptyList())
            return LoadedSet(project, version.toInt(), flags, experiments, globalHoldout = element["global_holdout"].bool() == true)
        }

        public fun versionOf(text: String): Int = asSet(parseOrNull(text))?.version ?: 0

        public fun isUsable(text: String): Boolean = asSet(parseOrNull(text)) != null
    }
}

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
