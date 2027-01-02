package com.appgrowstack.debug

import com.appgrowstack.environment.AppEnvironment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneId
import java.time.ZoneOffset

class FakeDebugHost(
    override var reason: AppEnvironment.Reason = AppEnvironment.Reason.DEBUGGABLE,
    var currentMarks: Set<String> = emptySet(),
    var serverMarks: Set<String>? = null,
) : DebugHost {
    override val sdk: String = "kotlin-app-sdk/0.26.0"
    override val zone: ZoneId = ZoneOffset.ofHours(9)
    var nowMs: Long = 1_800_000_000_000
    var applied: DebugOverrides = DebugOverrides.NONE
    val recorded = mutableListOf<Pair<String, Map<String, JsonPrimitive>>>()
    val sdkResets = mutableListOf<String>()
    var exits = 0
    var renewed = 0
    var refreshes = 0
    var previews = mutableListOf<String>()
    override var hasPurchases: Boolean = true
    var campaigns: DebugCampaigns? = null
    var offers: DebugOffers? = null
    var sessions: DebugSessions? = null
    var device = object : DebugInternalDevice { override var isOn: Boolean = false }

    override val internalDevice: DebugInternalDevice get() = device
    override fun marks(): Set<String> = currentMarks
    override fun state(): DebugStateView = DebugStateView(reason, "1.2.0", "45", "8c1f0000-0000-4000-8000-000000000000", null, null, currentMarks, null)
    override fun entitlement(): DebugEntitlementView = DebugEntitlementView.NONE
    override fun products(): List<String> = listOf("premium_annual", "premium_monthly")
    override fun campaigns(): DebugCampaigns? = campaigns
    override fun offers(): DebugOffers? = offers
    override fun sessions(): DebugSessions? = sessions
    override fun deviceNowMs(): Long = nowMs
    override suspend fun refresh() {
        refreshes += 1
        serverMarks?.let { currentMarks = it }
    }
    override fun apply(effective: DebugOverrides) {
        applied = effective
    }
    override fun record(name: String, props: Map<String, JsonPrimitive>) {
        recorded += name to props
    }
    override suspend fun resetSdk(id: String) {
        sdkResets += id
    }
    override suspend fun renewInstall() {
        renewed += 1
    }
    override fun exit() {
        exits += 1
    }
    override fun handlePreview(url: String): Boolean {
        previews += url
        return true
    }
    override suspend fun claimOwner(url: String): Boolean = true
}

class FakeDebugCampaigns : DebugCampaigns {
    val shown = mutableListOf<String>()
    override fun set(): DebugSetView? = null
    override fun campaigns(): List<DebugCampaignRow> = listOf(DebugCampaignRow("annual_offer", "screen", "active", paywall = "gate"))
    override fun placements(): List<String> = listOf("onboarding_end")
    override fun traces(): List<JsonObject> = emptyList()
    override suspend fun presentPlacement(placement: String): Boolean {
        shown += "placement:$placement"
        return true
    }
    override suspend fun presentCampaign(campaign: String, step: String?): Boolean {
        shown += "campaign:$campaign"
        return true
    }
}
