package com.appgrowstack.stack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

public class AppGrowStackSegments internal constructor(private val stack: AppGrowStack, private val storage: AppGrowStackStorage) {
    public data class PriceExperiment(
        val experiment: String,
        val variant: String,
        val layer: String,
        val propensity: Double,
    )

    public data class Membership(
        val segments: Set<String>,
        val priceTier: String?,
        val computedAt: Instant?,
        val priceExperiment: PriceExperiment? = null,
    )

    @Volatile
    private var current: Membership = storage.segments?.let(::parse) ?: Membership(emptySet(), null, null)

    private val exposed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    public val membership: Membership get() = current

    public fun ids(): Set<String> = current.segments

    public fun priceTier(): String? = current.priceTier

    public fun priceExposure(setVersion: Int): AppGrowStackEvent? {
        val price = current.priceExperiment ?: return null
        if (!exposed.add(price.experiment)) return null
        return AppGrowStackEvent(EXPERIMENT_EXPOSED, buildJsonObject {
            put("experiment", price.experiment); put("variant", price.variant); put("layer", price.layer); put("key", PRICE_KEY)
            put("set_version", setVersion); put("propensity", price.propensity); put("policy_version", setVersion)
            put("assignment_source", stack.assignmentSource); put("surface", "price")
        })
    }

    public suspend fun refreshIfStale(maxAge: Duration = Duration.ofHours(1), storefront: String? = null): Boolean {
        val last = storage.segmentsFetchedAt
        val now = stack.clock.instant()
        if (last != null && Duration.between(last, now) < maxAge) return false
        return withContext(Dispatchers.IO) {
            val response = runCatching {
                val base = stack.request("GET", PATH, AppGrowStackSdk.NAME, AppGrowStackSdk.VERSION)
                val headers = base.headers + buildMap {
                    put("AppGrowStack-Assignment", "${stack.assignmentSource}:${stack.assignmentId}")
                    storefront?.let { put("AppGrowStack-Storefront", it) }
                }
                stack.send(AppGrowStackRequest(base.method, base.url, headers, null))
            }.getOrNull() ?: return@withContext false
            if (response.status != 200) return@withContext false
            val text = response.body.toString(Charsets.UTF_8)
            val parsed = parse(text) ?: return@withContext false
            storage.segments = text
            storage.segmentsFetchedAt = now
            current = parsed
            true
        }
    }

    public companion object {
        public const val PATH: String = "/v1/people/me/segments"
        public const val EXPERIMENT_EXPOSED: String = "experiment_exposed"
        public const val PRICE_KEY: String = "pricing.tier"
        private val ID = Regex("^[a-z0-9_]{1,40}$")

        internal fun parse(text: String): Membership? {
            val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
            val items = root["segments"] as? JsonArray ?: return null
            val ids = items.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(ID::matches) }.toSet()
            val tier = (root["price_tier"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val computed = (root["computed_at"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
            return Membership(ids, tier, computed, priceExperimentOf(root["price_experiment"]))
        }

        private fun priceExperimentOf(json: JsonElement?): PriceExperiment? {
            val obj = json as? JsonObject ?: return null
            fun text(name: String) = (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val propensity = (obj["propensity"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull() ?: return null
            return PriceExperiment(text("experiment") ?: return null, text("variant") ?: return null, text("layer") ?: return null, propensity)
        }
    }
}

public data class AppGrowStackEvent(val name: String, val params: JsonObject)

public object AppGrowStackSdk {
    public const val NAME: String = "kotlin-appgrowstack"

    public const val VERSION: String = "0.20.0"
}
