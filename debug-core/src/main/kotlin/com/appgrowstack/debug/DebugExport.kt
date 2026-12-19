package com.appgrowstack.debug

import com.appgrowstack.environment.AppEnvironment
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

public data class DebugSnapshot(
    val exportedAtMs: Long,
    val zone: ZoneId,
    val sdk: String,
    val state: DebugStateView,
    val marks: Set<String>,
    val entitlement: DebugEntitlementView,
    val set: DebugSetView?,
    val overrides: DebugOverrides,
    val readsOverrides: Boolean,
    val offers: List<DebugOfferRow>,
    val traces: List<JsonObject>,
    val events: List<DebugLoggedEvent>,
)

public object DebugExport {
    public const val TRACES: Int = 20
    public const val EVENTS: Int = 50
    public const val OFFERS: Int = 10
    public const val SEGMENTS: Int = 100

    public fun json(snapshot: DebugSnapshot): JsonObject {
        val zone = snapshot.zone
        fun iso(at: Instant?): JsonElement = at?.let { JsonPrimitive(iso(it, zone)) } ?: JsonNull
        val state = snapshot.state
        val environment = AppEnvironment(state.reason)
        return buildJsonObject {
            put("exported_at", iso(Instant.ofEpochMilli(snapshot.exportedAtMs), zone))
            put("sdk", snapshot.sdk)
            put("build", buildJsonObject {
                put("environment", environment.value.wire)
                put("reason", state.reason.wire)
                put("app_version", state.appVersion)
                put("build", state.build)
            })
            put("ids", buildJsonObject {
                put("install_id", state.installId)
                put("person_id", state.personId)
                put("device", state.device)
            })
            put("marks", JsonArray(snapshot.marks.filter { it in DebugVisibility.MARKS }.sorted().map(::JsonPrimitive)))
            put("segments", JsonArray(state.segments.sorted().take(SEGMENTS).map(::JsonPrimitive)))
            put("price_tier", state.priceTier)
            put("entitlement", snapshot.entitlement.let { e ->
                buildJsonObject {
                    put("is_premium", e.isPremium)
                    put("state", e.state)
                    put("source", e.source)
                    put("product_id", e.productId)
                    put("plan", e.plan)
                    put("expires_at", iso(e.expiresAt))
                    put("will_renew", e.willRenew)
                    put("checked_at", iso(e.checkedAt))
                    put("grant", e.grant?.let { g ->
                        buildJsonObject {
                            put("kind", g.kind)
                            put("reason", g.reason)
                            put("until", iso(g.until))
                            put("by", g.by)
                        }
                    } ?: JsonNull)
                }
            })
            put("set", snapshot.set?.let { s ->
                buildJsonObject {
                    put("version", s.version)
                    put("source", s.source.wire)
                    put("fetched_at", iso(s.fetchedAt))
                    put("publication", s.publication.wire)
                }
            } ?: JsonNull)
            put("overrides", snapshot.overrides.let { o ->
                buildJsonObject {
                    put("read", snapshot.readsOverrides)
                    put("entitlement", o.entitlement?.let { buildJsonObject { put("kind", it.kind.wire); put("product_id", it.productId) } } ?: JsonNull)
                    put("purchase_simulation", o.purchaseSimulation)
                    put("clock_offset_s", o.clockOffsetS)
                    put("experiments", JsonObject(o.experiments.toSortedMap().mapValues { JsonPrimitive(it.value) }))
                    put("source", o.source?.wire)
                }
            })
            put("offers", JsonArray(snapshot.offers.take(OFFERS).map { offer ->
                buildJsonObject {
                    put("id", offer.id)
                    put("state", offer.state)
                    put("ends_at", iso(offer.endsAt, zone))
                    put("synced", offer.synced)
                }
            }))
            put("traces", JsonArray(snapshot.traces.take(TRACES)))
            put("events", JsonArray(snapshot.events.take(EVENTS).map { event ->
                buildJsonObject {
                    put("name", event.name)
                    put("at", iso(Instant.ofEpochMilli(event.atMs), zone))
                    put("props", JsonObject(event.props.toSortedMap()))
                    put("debug", event.debug)
                }
            }))
        }
    }

    public fun iso(at: Instant, zone: ZoneId): String =
        OffsetDateTime.ofInstant(at.truncatedTo(ChronoUnit.SECONDS), zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
}
