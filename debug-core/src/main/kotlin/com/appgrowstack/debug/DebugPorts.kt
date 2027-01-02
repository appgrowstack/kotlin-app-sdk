package com.appgrowstack.debug

import com.appgrowstack.environment.AppEnvironment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId

public data class DebugStateView(
    val reason: AppEnvironment.Reason,
    val appVersion: String,
    val build: String,
    val installId: String,
    val personId: String?,
    val device: String?,
    val segments: Set<String>,
    val priceTier: String?,
)

public data class DebugGrantView(val kind: String, val reason: String, val until: Instant?, val by: String?)

public data class DebugEntitlementView(
    val isPremium: Boolean,
    val state: String,
    val source: String,
    val productId: String?,
    val plan: String?,
    val expiresAt: Instant?,
    val willRenew: Boolean?,
    val checkedAt: Instant?,
    val grant: DebugGrantView?,
    val cachedAt: Instant? = null,
    val storeProductId: String? = null,
) {
    public companion object {
        public val NONE: DebugEntitlementView = DebugEntitlementView(false, "none", "local", null, null, null, null, null, null)
    }
}

public enum class DebugSetSource(public val wire: String) { NETWORK("network"), NOT_MODIFIED("not_modified"), CACHE("cache"), BUNDLED("bundled") }

public data class DebugSetView(
    val version: Int,
    val source: DebugSetSource,
    val fetchedAt: Instant?,
    val etag: String?,
    val publication: AppEnvironment.Value,
)

public data class DebugCampaignRow(
    val id: String,
    val type: String,
    val status: String,
    val paywall: String? = null,
    val lastOutcome: String? = null,
    val stoppedAt: String? = null,
)

public data class DebugOfferRow(val id: String, val state: String, val startsAt: Instant?, val endsAt: Instant, val synced: Boolean)

public data class DebugSessionView(
    val sessionId: String?,
    val recording: String,
    val pendingBytes: Long,
    val lastSentAt: Instant?,
    val liveUrl: String?,
)

public interface DebugCampaigns {
    public fun set(): DebugSetView?
    public fun campaigns(): List<DebugCampaignRow>
    public fun placements(): List<String>
    public fun screens(): List<String> = emptyList()
    public fun steps(campaign: String): List<String> = emptyList()
    public fun experiments(): Map<String, List<String>> = emptyMap()
    public fun traces(): List<JsonObject> = emptyList()
    public suspend fun explain(trigger: String): List<JsonObject> = emptyList()
    public suspend fun refresh() {}
    public suspend fun presentPlacement(placement: String): Boolean
    public suspend fun presentCampaign(campaign: String, step: String? = null): Boolean
    public suspend fun presentScreen(screen: String, placement: String?): Boolean = false
}

public interface DebugOffers {
    public fun offers(): List<DebugOfferRow>
    public suspend fun clear(server: Boolean)
}

public interface DebugSessions {
    public fun state(): DebugSessionView
    public suspend fun send()
}

public interface DebugInternalDevice {
    public var isOn: Boolean
}

public interface DebugHost {
    public val reason: AppEnvironment.Reason
    public val sdk: String
    public val zone: ZoneId
    public val internalDevice: DebugInternalDevice?
    public val hasPurchases: Boolean
    public fun marks(): Set<String>
    public fun state(): DebugStateView
    public fun entitlement(): DebugEntitlementView
    public fun products(): List<String>
    public fun campaigns(): DebugCampaigns?
    public fun offers(): DebugOffers?
    public fun sessions(): DebugSessions?
    public fun deviceNowMs(): Long
    public suspend fun refresh()
    public fun apply(effective: DebugOverrides)
    public fun record(name: String, props: Map<String, JsonPrimitive>)
    public suspend fun resetSdk(id: String)
    public suspend fun renewInstall()
    public fun exit()
    public fun handlePreview(url: String): Boolean
    public suspend fun claimOwner(url: String): Boolean
}
