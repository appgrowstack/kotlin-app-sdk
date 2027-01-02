package com.appgrowstack.stack.debug

import com.appgrowstack.analytics.AnalyticsClient
import com.appgrowstack.analytics.AnalyticsRecord
import com.appgrowstack.analytics.AnalyticsValue
import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignStatePart
import com.appgrowstack.debug.DebugCampaigns
import com.appgrowstack.debug.DebugEntitlementView
import com.appgrowstack.debug.DebugGrantView
import com.appgrowstack.debug.DebugHost
import com.appgrowstack.debug.DebugInternalDevice
import com.appgrowstack.debug.DebugOffers
import com.appgrowstack.debug.DebugOverrides
import com.appgrowstack.debug.DebugReset
import com.appgrowstack.debug.DebugSessions
import com.appgrowstack.debug.DebugStateView
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackSdk
import com.appgrowstack.stack.claimOwner
import com.appgrowstack.stack.handlePreview
import com.appgrowstack.stack.pinExperiments
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.ZoneId

internal class AppGrowStackDebugHost(
    private val stack: AppGrowStack,
    private val entitlements: () -> EntitlementResolver?,
    private val catalog: () -> PurchaseCatalog,
    private val campaignEngine: () -> CampaignEngine?,
    private val campaigns: () -> DebugCampaigns?,
    private val offers: () -> DebugOffers?,
    private val sessions: () -> DebugSessions?,
    override val internalDevice: DebugInternalDevice?,
    private val analytics: () -> AnalyticsClient?,
    private val renew: suspend () -> Unit,
    private val exit: () -> Unit,
    private val scope: CoroutineScope,
) : DebugHost {
    @Volatile
    private var appliedEntitlement: Any? = UNSET

    override val reason: AppEnvironment.Reason get() = stack.app.environment.reason
    override val sdk: String get() = "kotlin-app-sdk/${AppGrowStackSdk.VERSION}"
    override val zone: ZoneId get() = stack.clock.zone

    override val hasPurchases: Boolean get() = entitlements() != null

    override fun marks(): Set<String> = stack.segments.ids()

    override fun state(): DebugStateView = DebugStateView(
        reason = reason,
        appVersion = stack.app.version,
        build = stack.app.build,
        installId = stack.installId,
        personId = stack.person().takeIf { it != stack.installId },
        device = stack.deviceHash,
        segments = stack.segments.ids(),
        priceTier = stack.segments.priceTier(),
    )

    override fun entitlement(): DebugEntitlementView {
        val resolver = entitlements() ?: return DebugEntitlementView.NONE
        val e = resolver.current
        return DebugEntitlementView(
            isPremium = e.isPremium,
            state = e.state.wire,
            source = e.source.wire,
            productId = e.productId,
            plan = e.plan?.wire,
            expiresAt = e.expiresAt,
            willRenew = e.willRenew,
            checkedAt = e.checkedAt,
            grant = e.grant?.let { DebugGrantView(it.kind.wire, it.reason, it.until, it.by) },
            cachedAt = resolver.cachedAt,
            storeProductId = resolver.storeAnswer?.productId,
        )
    }

    override fun products(): List<String> {
        val products = catalog()
        return (if (stack.app.platform == "ios") products.iosProducts else products.androidProducts).sorted()
    }

    override fun campaigns(): DebugCampaigns? = campaigns.invoke()
    override fun offers(): DebugOffers? = offers.invoke()
    override fun sessions(): DebugSessions? = sessions.invoke()
    override fun deviceNowMs(): Long = stack.clock.deviceNow().toEpochMilli()

    override suspend fun refresh() {
        stack.me.refresh(force = true)
        entitlements()?.refresh()
    }

    override fun apply(effective: DebugOverrides) {
        stack.clock.offsetSeconds = effective.clockOffsetS
        stack.pinExperiments(effective.experiments)
        if (appliedEntitlement != effective.entitlement) {
            val first = appliedEntitlement === UNSET
            appliedEntitlement = effective.entitlement
            if (!first) entitlements()?.let { resolver -> scope.launch { resolver.refresh() } }
        }
    }

    override fun record(name: String, props: Map<String, JsonPrimitive>) {
        analytics()?.track(AnalyticsRecord(name, props.mapValues { (_, value) -> value(value) }))
    }

    override suspend fun resetSdk(id: String) {
        when (id) {
            DebugReset.CAMPAIGN_COUNTS -> campaignEngine()?.resetState(setOf(CampaignStatePart.COUNTS))
            DebugReset.CAMPAIGN_SIDES -> campaignEngine()?.resetState(setOf(CampaignStatePart.SIDES))
            DebugReset.CAMPAIGN_SET -> campaignEngine()?.resetState(setOf(CampaignStatePart.SET))
            DebugReset.ENTITLEMENT_CACHE -> entitlements()?.forget()
            DebugReset.FIRST_LAUNCH -> {
                stack.forgetFirstSeen()
                campaignEngine()?.resetState(setOf(CampaignStatePart.FIRST_LAUNCH))
            }
        }
    }

    override suspend fun renewInstall() {
        stack.forgetLocalState()
        renew()
    }

    override fun exit(): Unit = exit.invoke()

    override fun handlePreview(url: String): Boolean = stack.handlePreview(url)

    override suspend fun claimOwner(url: String): Boolean = stack.claimOwner(url)

    private companion object {
        val UNSET = Any()

        fun value(value: JsonPrimitive): AnalyticsValue = when {
            value.isString -> AnalyticsValue.Text(value.content)
            value.booleanOrNull != null -> AnalyticsValue.Flag(value.booleanOrNull!!)
            value.longOrNull != null -> AnalyticsValue.Count(value.longOrNull!!)
            else -> AnalyticsValue.Number(value.doubleOrNull ?: 0.0)
        }
    }
}
