package com.appgrowstack.stack

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

public class AppGrowStackSegments internal constructor(private val stack: AppGrowStack) {
    public data class PriceExperiment(
        val experiment: String,
        val variant: String,
        val layer: String,
        val propensity: Double,
    )

    private val exposed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    public fun ids(): Set<String> = idsOf(stack.me.saved[AppGrowStackMePart.SEGMENTS]?.value)

    public fun priceTier(): String? = text(price(), "tier")?.ifEmpty { null }

    public fun priceExperiment(): PriceExperiment? = priceTier()?.let { experimentOf(price()?.get("experiment")) }

    public fun priceExposure(setVersion: Int): AppGrowStackEvent? {
        val price = priceExperiment() ?: return null
        if (!exposed.add(price.experiment)) return null
        return AppGrowStackEvent(EXPERIMENT_EXPOSED, buildJsonObject {
            put("experiment", price.experiment); put("variant", price.variant); put("layer", price.layer); put("key", PRICE_KEY)
            put("set_version", setVersion); put("propensity", price.propensity); put("policy_version", setVersion)
            put("assignment_source", stack.assignmentSource); put("surface", "price")
        })
    }

    private fun price(): JsonObject? = stack.me.saved[AppGrowStackMePart.PRICE]?.value as? JsonObject

    public companion object {
        public const val EXPERIMENT_EXPOSED: String = "experiment_exposed"
        public const val PRICE_KEY: String = "pricing.tier"
        private val ID = Regex("^[a-z0-9_]{1,40}$")

        internal fun idsOf(segments: JsonElement?): Set<String> {
            val items = (segments as? JsonObject)?.get("ids") as? JsonArray ?: return emptySet()
            return items.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(ID::matches) }.toSet()
        }

        private fun text(json: JsonObject?, name: String): String? = (json?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun experimentOf(json: JsonElement?): PriceExperiment? {
            val obj = json as? JsonObject ?: return null
            val propensity = (obj["propensity"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull() ?: return null
            return PriceExperiment(
                text(obj, "experiment") ?: return null, text(obj, "variant") ?: return null, text(obj, "layer") ?: return null, propensity,
            )
        }
    }
}

public data class AppGrowStackEvent(val name: String, val params: JsonObject)

public object AppGrowStackSdk {
    public const val NAME: String = "kotlin-appgrowstack"

    public const val VERSION: String = "0.34.0"
}
