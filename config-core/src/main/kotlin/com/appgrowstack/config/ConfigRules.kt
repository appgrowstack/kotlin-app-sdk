package com.appgrowstack.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.appgrowstack.experiment.Experiment
import com.appgrowstack.experiment.ExperimentBuckets
import com.appgrowstack.experiment.ExperimentRotation
import com.appgrowstack.experiment.ExperimentSpec
import com.appgrowstack.experiment.RotationPeriod
import com.appgrowstack.rules.AppVersion
import com.appgrowstack.rules.AppVersionRange
import com.appgrowstack.rules.RuleCondition
import com.appgrowstack.rules.RuleGrammar
import com.appgrowstack.rules.RuleRejection
import com.appgrowstack.rules.flag
import com.appgrowstack.rules.number
import com.appgrowstack.rules.text
import java.time.Instant

public class ConfigInvalidFlag(message: String) : Exception(message)

internal class ParsedVariant(val name: String, val weight: Int, val values: JsonObject)
internal class ParsedExperiment(
    val id: String,
    val layer: String,
    val buckets: ExperimentBuckets,
    val condition: RuleCondition?,
    val appVersion: Map<String, AppVersionRange>?,
    val variants: List<ParsedVariant>,
    val startsAt: Instant,
    val endsAt: Instant?,
    val priceTest: Boolean,
    val rotation: ExperimentRotation?,
) {
    fun changes(key: String): Boolean = variants.any { key in it.values }

    fun spec(): ExperimentSpec = ExperimentSpec(id, layer, variants.map { it.weight }, buckets, priceTest, rotation)
}
internal class ParsedRule(val condition: RuleCondition?, val appVersion: Map<String, AppVersionRange>?, val value: JsonElement)
internal class ParsedFlag(val type: ConfigFlagType, val default: JsonElement, val rules: List<ParsedRule>)

public object ConfigRules {
    private const val STRING_MAX = 2000
    private const val MAX_SAFE = 9_007_199_254_740_991.0
    private val NAME = Regex("^[a-z0-9_]{1,40}$")
    private val EXPERIMENT_ID = Regex("^[a-z0-9-]{3,40}$")
    private val FLAG_KEYS = setOf("type", "default", "rules")
    private val EXPERIMENT_KEYS = setOf("id", "layer", "buckets", "when", "app_version", "variants", "starts_at", "ends_at", "price_test", "rotation")
    private val VARIANT_KEYS = setOf("name", "weight", "values")
    public val PARAM_KEY: Regex = Regex("^[a-z0-9_]{1,40}(\\.[a-z0-9_]{1,40}){0,3}$")
    private val LANG = Regex("^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$")
    private val HEX = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")

    private val RULE_KEYS = setOf("when", "value", "requires", "exclude_app_versions", "app_version")

    internal fun fits(type: ConfigFlagType, value: JsonElement): Boolean = when (type) {
        ConfigFlagType.BOOL -> value.flag != null
        ConfigFlagType.INT -> value.number?.let { it == Math.floor(it) && Math.abs(it) <= MAX_SAFE } == true
        ConfigFlagType.DOUBLE -> value.number != null
        ConfigFlagType.STRING -> value.text?.let { it.length <= STRING_MAX } == true
        ConfigFlagType.JSON -> isJsonValue(value)
        ConfigFlagType.TEXT -> value is JsonObject && value.isNotEmpty() && value.all { (lang, text) ->
            LANG.matches(lang) && text.text?.let { it.length in 1..STRING_MAX } == true
        }
        ConfigFlagType.COLOR -> isColor(value)
    }

    private fun isHex(value: JsonElement?): Boolean = value.text?.let(HEX::matches) == true

    private fun isColor(value: JsonElement): Boolean =
        isHex(value) || (value is JsonObject && value.keys == setOf("light", "dark") && isHex(value["light"]) && isHex(value["dark"]))

    internal fun pickLang(text: JsonObject, lang: String?): String? {
        if (lang == null) return null
        val parts = lang.split("-")
        for (n in parts.size downTo 1) {
            text[parts.take(n).joinToString("-")].text?.let { return it }
        }
        return null
    }

    private fun invalid(): Nothing = throw ConfigInvalidFlag("invalid")

    internal fun parseFlag(json: JsonElement): ParsedFlag {
        if (json !is JsonObject) invalid()
        val type = json["type"].text?.let(ConfigFlagType::of) ?: invalid()
        val default = json["default"] ?: invalid()
        if (!fits(type, default)) invalid()
        if (json.keys.any { it !in FLAG_KEYS }) invalid()
        val rules = mutableListOf<ParsedRule>()
        json["rules"]?.let { r ->
            if (r !is JsonArray || r.size > 30) invalid()
            for (rule in r) {
                if (rule !is JsonObject || rule.keys.any { it !in RULE_KEYS }) invalid()
                val value = rule["value"] ?: invalid()
                if (!fits(type, value)) invalid()
                if ("when" !in rule && "app_version" !in rule) invalid()
                val condition = rule["when"]?.let { conditionOf(it) }
                rules += ParsedRule(condition, appVersionOf(rule), value)
            }
        }
        return ParsedFlag(type, default, rules)
    }

    internal fun parseExperiment(json: JsonElement): ParsedExperiment {
        if (json !is JsonObject || json.keys.any { it !in EXPERIMENT_KEYS }) invalid()
        val id = json["id"].text?.takeIf { EXPERIMENT_ID.matches(it) } ?: invalid()
        val layer = json["layer"].text?.takeIf { Experiment.LAYER_NAME.matches(it) } ?: invalid()
        val buckets = json["buckets"]?.let { b ->
            if (b !is JsonArray || b.size != 2) invalid()
            val from = b[0].number?.takeIf { it == Math.floor(it) } ?: invalid()
            val to = b[1].number?.takeIf { it == Math.floor(it) } ?: invalid()
            if (!(from >= 0 && from < to && to <= 1000)) invalid()
            ExperimentBuckets(from.toInt(), to.toInt())
        } ?: ExperimentBuckets.FULL
        val variants = json["variants"] as? JsonArray ?: invalid()
        if (variants.size !in 2..4) invalid()
        val parsed = variants.map { v ->
            if (v !is JsonObject || v.keys.any { it !in VARIANT_KEYS }) invalid()
            val name = v["name"].text?.takeIf { NAME.matches(it) } ?: invalid()
            val w = v["weight"].number ?: invalid()
            if (w != Math.floor(w) || w < 1 || w > 1000) invalid()
            val values = v["values"] as? JsonObject ?: invalid()
            if (values.isEmpty() || values.keys.any { !PARAM_KEY.matches(it) }) invalid()
            ParsedVariant(name, w.toInt(), values)
        }
        if (parsed.map { it.name }.toSet().size != parsed.size) invalid()
        val startsAt = json["starts_at"].text?.let(::parseTime) ?: invalid()
        val end = json["ends_at"] ?: invalid()
        val endsAt = if (end is JsonNull) null else end.text?.let(::parseTime) ?: invalid()
        val priceTest = json["price_test"]?.let { it.flag ?: invalid() } ?: false
        val condition = json["when"]?.let { conditionOf(it) }
        val rotation = json["rotation"]?.let { raw -> ExperimentRotation(raw.text?.let(RotationPeriod::of) ?: invalid(), startsAt) }
        return ParsedExperiment(id, layer, buckets, condition, appVersionOf(json), parsed, startsAt, endsAt, priceTest, rotation)
    }

    private fun appVersionOf(item: JsonObject): Map<String, AppVersionRange>? {
        val json = item["app_version"] ?: return null
        return AppVersionRange.platforms(json) ?: invalid()
    }

    internal fun versionFits(range: Map<String, AppVersionRange>?, facts: (String) -> JsonPrimitive?): Boolean {
        if (range == null) return true
        val platform = facts("platform").text ?: return false
        val text = facts("app_version").text ?: return false
        val r = range[platform] ?: return false
        val version = AppVersion.parse(text) ?: return false
        return version in r
    }

    private fun conditionOf(json: JsonElement): RuleCondition = try {
        RuleCondition.parse(json, RuleGrammar.facts(allowsCounts = false))
    } catch (_: RuleRejection) {
        invalid()
    }
}
