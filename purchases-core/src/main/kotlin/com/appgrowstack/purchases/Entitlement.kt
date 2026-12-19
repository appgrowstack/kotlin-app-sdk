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
)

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
) {
    public fun toJson(): JsonObject = buildJsonObject {
        put("active", active)
        put("source", source?.wire)
        put("product_id", productId)
        put("state", state.wire)
        put("expires_at", expiresAt?.toEpochMilli())
        put("will_renew", willRenew)
        put(
            "grant",
            grant?.let {
                buildJsonObject {
                    put("kind", it.kind.wire)
                    put("reason", it.reason)
                    put("until", it.until?.toEpochMilli())
                    put("by", it.by)
                }
            } ?: JsonNull,
        )
    }

    public companion object {
        public val NONE: ServerEntitlement = ServerEntitlement(false, null, null, EntitlementState.NONE, null, null, null)

        public fun parse(json: String): ServerEntitlement? = runCatching { Json.parseToJsonElement(json) }.getOrNull()?.let(::of)

        public fun of(element: JsonElement): ServerEntitlement? {
            val o = element as? JsonObject ?: return null
            val active = (o["active"] as? JsonPrimitive)?.booleanOrNull ?: return null
            val state = o["state"].text()?.let(EntitlementState::of) ?: return null
            val grant = (o["grant"] as? JsonObject)?.let { g ->
                val kind = g["kind"].text()?.let(EntitlementGrantKind::of) ?: return@let null
                val reason = g["reason"].text() ?: return@let null
                EntitlementGrant(kind, reason, g["until"].instant(), g["by"].text())
            }
            return ServerEntitlement(
                active = active,
                source = o["source"].text()?.let(EntitlementSource::of),
                productId = o["product_id"].text(),
                state = state,
                expiresAt = o["expires_at"].instant(),
                willRenew = (o["will_renew"] as? JsonPrimitive)?.booleanOrNull,
                grant = grant,
            )
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonElement?.instant(): Instant? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.let(Instant::ofEpochMilli)
    }
}

public data class EntitlementCache(val entitlement: ServerEntitlement, val readAt: Instant)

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

    public suspend fun resolve(
        now: Instant,
        override: EntitlementOverride?,
        cache: EntitlementCache?,
        store: StoreEntitlement?,
        plan: (productId: String, basePlan: String?) -> PurchasePlan?,
        force: Boolean = false,
        server: suspend () -> ServerEntitlement?,
    ): EntitlementResolution {
        if (override != null) return EntitlementResolution(overridden(override, plan), readsServer = false, writesCache = null)
        val fresh = cache != null && !force && !now.isAfter(cache.readAt.plus(FRESH))
        var written: EntitlementCache? = null
        val base: Entitlement? = when {
            fresh -> answer(cache!!.entitlement, cache.readAt, plan)
            else -> {
                val read = server()
                when {
                    read != null -> {
                        written = EntitlementCache(read, now)
                        answer(read, now, plan)
                    }
                    cache != null && cache.entitlement.expiresAt?.isAfter(now) != false -> answer(cache.entitlement, cache.readAt, plan)
                    else -> null
                }
            }
        }
        val decided = base ?: Entitlement.INITIAL
        val answer = if (store != null && !decided.isPremium) {
            Entitlement(
                isPremium = true, state = EntitlementState.ACTIVE, productId = store.productId,
                plan = plan(store.productId, store.basePlan), expiresAt = store.expiresAt, willRenew = null,
                source = EntitlementSource.LOCAL, grant = null, checkedAt = base?.checkedAt,
            )
        } else {
            decided
        }
        return EntitlementResolution(answer, readsServer = !fresh, writesCache = written)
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

    private fun answer(server: ServerEntitlement, checkedAt: Instant, plan: (String, String?) -> PurchasePlan?): Entitlement = Entitlement(
        isPremium = server.active,
        state = server.state,
        productId = server.productId,
        plan = server.productId?.let { plan(it, null) },
        expiresAt = server.expiresAt,
        willRenew = server.willRenew,
        source = server.source ?: EntitlementSource.STORE,
        grant = server.grant,
        checkedAt = checkedAt,
    )
}
