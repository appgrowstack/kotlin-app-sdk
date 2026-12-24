package com.appgrowstack.campaign

import kotlin.math.roundToLong

public sealed interface CampaignPaywallOutcome {
    public data object Purchased : CampaignPaywallOutcome
    public data object Pending : CampaignPaywallOutcome
    public data object Declined : CampaignPaywallOutcome
    public data class Abandoned(val plan: String) : CampaignPaywallOutcome
    public data class Failed(val plan: String) : CampaignPaywallOutcome
}

public enum class CampaignPaywallVia(public val wire: String) {
    CLOSE_BUTTON("close_button"), LATER("later"), CONTINUE_FREE("continue_free"), AUTO("auto"), SWIPE_DOWN("swipe_down"),
}

public data class CampaignPaywallClose(
    val placement: String,
    val outcome: CampaignPaywallOutcome,
    val seconds: Double,
    val campaign: String? = null,
    val screen: String? = null,
    val planSelected: Boolean = false,
    val via: CampaignPaywallVia? = null,
) {
    val signal: CampaignDeclineSignal?
        get() {
            val origin = buildMap {
                put("placement", CampaignValue.of(placement))
                campaign?.let { put("campaign", CampaignValue.of(it)) }
                screen?.let { put("screen", CampaignValue.of(it)) }
            }
            return when (outcome) {
                CampaignPaywallOutcome.Purchased, CampaignPaywallOutcome.Pending -> null
                CampaignPaywallOutcome.Declined -> CampaignDeclineSignal(CampaignDeclineSignal.Kind.DECLINED, origin + buildMap {
                    put("plan_selected", CampaignValue.of(planSelected))
                    put("seconds", CampaignValue.of((seconds.coerceAtLeast(0.0) * 10).roundToLong() / 10.0))
                    via?.let { put("via", CampaignValue.of(it.wire)) }
                })
                is CampaignPaywallOutcome.Abandoned -> CampaignDeclineSignal(CampaignDeclineSignal.Kind.ABANDONED, origin + ("product" to CampaignValue.of(outcome.plan)))
                is CampaignPaywallOutcome.Failed -> CampaignDeclineSignal(CampaignDeclineSignal.Kind.FAILED, origin + ("product" to CampaignValue.of(outcome.plan)))
            }
        }
}

public data class CampaignDeclineSignal(val kind: Kind, val props: Map<String, CampaignValue>) {
    public enum class Kind(public val event: String, public val placement: String) {
        DECLINED("paywall_declined", "after_decline"),
        ABANDONED("paywall_purchase_abandoned", "after_abandon"),
        FAILED("paywall_purchase_failed", "after_fail"),
    }

    val event: CampaignEvent get() = CampaignEvent(kind.event, props)
    val placement: String get() = kind.placement

    public companion object {
        public val FOLLOW_UP_PLACEMENTS: Set<String> = Kind.entries.map { it.placement }.toSet() + "after_survey"
    }
}
