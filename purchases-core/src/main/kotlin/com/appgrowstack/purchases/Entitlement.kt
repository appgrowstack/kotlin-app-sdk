package com.appgrowstack.purchases

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant

public enum class EntitlementState(public val wire: String) {
    ACTIVE("active"), GRACE("grace"), BILLING_RETRY("billing_retry"), EXPIRED("expired"), REVOKED("revoked"), NONE("none");

    public companion object {
        public fun of(wire: String): EntitlementState? = entries.firstOrNull { it.wire == wire }
    }
}

public enum class EntitlementSource(public val wire: String) {
    STORE("store"), GRANT("grant"), OVERRIDE("override"), LOCAL("local");

    public companion object {
        public fun of(wire: String): EntitlementSource? = entries.firstOrNull { it.wire == wire }
    }
}

public enum class EntitlementGrantKind(public val wire: String) {
    APP("app"), PLATFORM("platform");

    public companion object {
        public fun of(wire: String): EntitlementGrantKind? = entries.firstOrNull { it.wire == wire }
    }
}

public data class EntitlementGrant(
    val kind: EntitlementGrantKind,
    val reason: String,
    val until: Instant?,
    val by: String?,
) {
    internal fun toJson(): JsonObject = buildJsonObject {
        put("kind", kind.wire)
        put("reason", reason)
        put("until", until?.toEpochMilli())
        put("by", by)
    }

    internal companion object {
        fun of(json: JsonObject): EntitlementGrant? {
            fun text(key: String) = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val kind = text("kind")?.let(EntitlementGrantKind::of) ?: return null
            val reason = text("reason") ?: return null
            val until = (json["until"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.let(Instant::ofEpochMilli)
            return EntitlementGrant(kind, reason, until, text("by"))
        }
    }
}

public data class Entitlement(
    val isPremium: Boolean,
    val state: EntitlementState,
    val productId: String?,
    val plan: PurchasePlan?,
    val expiresAt: Instant?,
    val willRenew: Boolean?,
    val source: EntitlementSource,
    val grant: EntitlementGrant?,
    val checkedAt: Instant?,
) {
    public fun facts(): Map<String, JsonPrimitive> = mapOf(
        "entitlement.active" to JsonPrimitive(isPremium),
        "entitlement.state" to JsonPrimitive(state.wire),
        "entitlement.plan" to JsonPrimitive(plan?.wire ?: ""),
        "entitlement.source" to JsonPrimitive(source.wire),
    )

    public companion object {
        public val INITIAL: Entitlement = Entitlement(
            isPremium = false, state = EntitlementState.NONE, productId = null, plan = null, expiresAt = null,
            willRenew = null, source = EntitlementSource.LOCAL, grant = null, checkedAt = null,
        )
    }
}

public data class ServerEntitlement(
    val active: Boolean,
    val source: EntitlementSource?,
    val productId: String?,
    val state: EntitlementState,
    val expiresAt: Instant?,
    val willRenew: Boolean?,
    val grant: EntitlementGrant?,
    val graceUntil: Instant? = null,
    val basePlan: String? = null,
) {
    internal fun hasEnded(now: Instant): Boolean {
        val end = if (state == EntitlementState.GRACE) graceUntil else expiresAt
        return active && end != null && !end.isAfter(now)
    }

    public fun toJson(): JsonObject = buildJsonObject {
        put("active", active)
        put("source", source?.wire)
        put("product_id", productId)
        put("base_plan", basePlan)
        put("state", state.wire)
        put("expires_at", expiresAt?.toEpochMilli())
        put("grace_until", graceUntil?.toEpochMilli())
        put("will_renew", willRenew)
        put("grant", grant?.toJson() ?: JsonNull)
    }

    public companion object {
        public val NONE: ServerEntitlement = ServerEntitlement(false, null, null, EntitlementState.NONE, null, null, null)

        public fun parse(json: String): ServerEntitlement? = runCatching { Json.parseToJsonElement(json) }.getOrNull()?.let(::of)

        public fun of(element: JsonElement): ServerEntitlement? {
            val o = element as? JsonObject ?: return null
            val active = (o["active"] as? JsonPrimitive)?.booleanOrNull ?: return null
            val state = o["state"].text()?.let(EntitlementState::of) ?: return null
            val grant = (o["grant"] as? JsonObject)?.let(EntitlementGrant::of)
            return ServerEntitlement(
                active = active,
                source = o["source"].text()?.let(EntitlementSource::of)?.takeIf { it == EntitlementSource.STORE || it == EntitlementSource.GRANT },
                productId = o["product_id"].text(),
                state = state,
                expiresAt = o["expires_at"].instant(),
                willRenew = (o["will_renew"] as? JsonPrimitive)?.booleanOrNull,
                grant = grant,
                graceUntil = o["grace_until"].instant(),
                basePlan = o["base_plan"].text(),
            )
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonElement?.instant(): Instant? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.let(Instant::ofEpochMilli)
    }
}

public sealed interface AppEntitlement {
    public data class Granted(val reason: String, val until: Instant?) : AppEntitlement
    public data object None : AppEntitlement
    public data object Unavailable : AppEntitlement
}

public fun interface AppEntitlementReading {
    public suspend fun appEntitlement(): AppEntitlement
}

public data class AppEntitlementCache(val grant: EntitlementGrant?, val readAt: Instant)

public data class EntitlementCache(val entitlement: ServerEntitlement, val readAt: Instant, val seesPurchases: Boolean = false)

public enum class EntitlementOverrideKind(public val wire: String) {
    PREMIUM("premium"), FREE("free"), EXPIRED("expired");

    public companion object {
        public fun of(wire: String): EntitlementOverrideKind? = entries.firstOrNull { it.wire == wire }
    }
}

public data class EntitlementOverride(val kind: EntitlementOverrideKind, val productId: String? = null)

public fun interface EntitlementOverriding {
    public fun entitlementOverride(): EntitlementOverride?
}

public data class EntitlementResolution(
    val answer: Entitlement,
    val readsServer: Boolean,
    val writesCache: EntitlementCache?,
)

public object EntitlementRules {
    public val FRESH: Duration = Duration.ofMinutes(15)

    internal fun isFresh(readAt: Instant, now: Instant): Boolean = !now.isBefore(readAt) && !now.isAfter(readAt.plus(FRESH))

    internal fun isFresh(cache: EntitlementCache, now: Instant): Boolean = isFresh(cache.readAt, now) && !cache.entitlement.hasEnded(now)

    public suspend fun resolve(
        now: Instant,
        override: EntitlementOverride?,
        cache: EntitlementCache?,
        store: StoreEntitlement?,
        plan: (productId: String, basePlan: String?) -> PurchasePlan?,
        force: Boolean = false,
        grace: Duration = Duration.ZERO,
        lastStore: StoreEntitlement? = null,
        server: suspend () -> ServerEntitlement?,
    ): EntitlementResolution {
        if (override != null) return EntitlementResolution(overridden(override, plan), readsServer = false, writesCache = null)
        val fresh = cache != null && !force && isFresh(cache, now)
        val boughtPlan = { productId: String, basePlan: String? ->
            plan(productId, basePlan ?: listOfNotNull(store, lastStore).firstOrNull { it.productId == productId }?.basePlan)
        }
        fun inGrace(end: Instant) = !end.isAfter(now) && now.isBefore(end.plus(grace))
        var written: EntitlementCache? = null
        var unanswered = false
        val base: Entitlement? = when {
            fresh -> answer(cache!!.entitlement, cache.readAt, boughtPlan)
            else -> {
                val read = server()
                when {
                    read != null -> {
                        written = EntitlementCache(read, now)
                        answer(read, now, boughtPlan)
                    }
                    else -> {
                        unanswered = true
                        cache?.let { answer(it.entitlement, it.readAt, boughtPlan) }?.let { kept ->
                            val end = cache.entitlement.graceUntil ?: kept.expiresAt
                            when {
                                end == null || end.isAfter(now) -> kept
                                kept.isPremium && kept.source == EntitlementSource.STORE && kept.plan?.needsKnownEnd != true && kept.willRenew != false && inGrace(end) ->
                                    kept.copy(state = EntitlementState.GRACE)
                                else -> null
                            }
                        }
                    }
                }
            }
        }
        val decided = base ?: Entitlement.INITIAL
        fun local(found: StoreEntitlement, state: EntitlementState) = Entitlement(
            isPremium = true, state = state, productId = found.productId, plan = plan(found.productId, found.basePlan),
            expiresAt = found.expiresAt, willRenew = null, source = EntitlementSource.LOCAL, grant = null, checkedAt = base?.checkedAt,
        )
        val late = lastStore?.takeIf { last ->
            last.expiresAt?.let(::inGrace) == true && plan(last.productId, last.basePlan)?.needsKnownEnd != true &&
                (unanswered || base?.state == EntitlementState.NONE)
        }
        val answer = when {
            decided.isPremium -> decided
            store != null && (store.expiresAt?.isAfter(now) ?: (plan(store.productId, store.basePlan)?.needsKnownEnd != true)) -> local(store, EntitlementState.ACTIVE)
            late != null -> local(late, EntitlementState.GRACE)
            else -> decided
        }
        return EntitlementResolution(answer, readsServer = !fresh, writesCache = written)
    }

    public fun granted(answer: Entitlement, grant: EntitlementGrant?, now: Instant): Entitlement {
        if (grant == null || grant.until?.isAfter(now) == false) return answer
        if (answer.isPremium && answer.state != EntitlementState.GRACE) return answer
        return Entitlement(
            isPremium = true, state = EntitlementState.ACTIVE, productId = null, plan = null, expiresAt = grant.until, willRenew = null,
            source = EntitlementSource.GRANT, grant = grant, checkedAt = answer.checkedAt,
        )
    }

    private fun overridden(override: EntitlementOverride, plan: (String, String?) -> PurchasePlan?): Entitlement {
        val product = override.productId.takeIf { override.kind != EntitlementOverrideKind.FREE }
        return Entitlement(
            isPremium = override.kind == EntitlementOverrideKind.PREMIUM,
            state = when (override.kind) {
                EntitlementOverrideKind.PREMIUM -> EntitlementState.ACTIVE
                EntitlementOverrideKind.EXPIRED -> EntitlementState.EXPIRED
                EntitlementOverrideKind.FREE -> EntitlementState.NONE
            },
            productId = product,
            plan = product?.let { plan(it, null) },
            expiresAt = null,
            willRenew = null,
            source = EntitlementSource.OVERRIDE,
            grant = null,
            checkedAt = null,
        )
    }

    private fun answer(server: ServerEntitlement, checkedAt: Instant, plan: (String, String?) -> PurchasePlan?): Entitlement {
        val bought = server.productId?.let { plan(it, server.basePlan) }
        val endless = server.active && server.source != EntitlementSource.GRANT && bought?.needsKnownEnd == true && server.expiresAt == null
        return Entitlement(
            isPremium = server.active && !endless,
            state = if (endless) EntitlementState.NONE else server.state,
            productId = server.productId,
            plan = bought,
            expiresAt = server.expiresAt,
            willRenew = server.willRenew,
            source = server.source ?: EntitlementSource.STORE,
            grant = server.grant.takeIf { server.source == EntitlementSource.GRANT },
            checkedAt = checkedAt,
        )
    }
}
