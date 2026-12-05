package com.appgrowstack.stack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

public class AppGrowStackSegments internal constructor(private val stack: AppGrowStack, private val storage: AppGrowStackStorage) {
    public data class Membership(
        val segments: Set<String>,
        val priceTier: String?,
        val computedAt: Instant?,
    )

    @Volatile
    private var current: Membership = storage.segments?.let(::parse) ?: Membership(emptySet(), null, null)

    public val membership: Membership get() = current

    public fun ids(): Set<String> = current.segments

    public fun priceTier(): String? = current.priceTier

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
        private val ID = Regex("^[a-z0-9_]{1,40}$")

        internal fun parse(text: String): Membership? {
            val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
            val items = root["segments"] as? JsonArray ?: return null
            val ids = items.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(ID::matches) }.toSet()
            val tier = (root["price_tier"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val computed = (root["computed_at"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
            return Membership(ids, tier, computed)
        }
    }
}

public object AppGrowStackSdk {
    public const val NAME: String = "kotlin-appgrowstack"

    public const val VERSION: String = "0.11.0"
}
