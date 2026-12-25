package com.appgrowstack.campaign

import com.appgrowstack.rules.RuleCondition

public data class CampaignScreen(
    val id: String,
    val sha256: String,
    val kind: String,
    val fallback: String,
    val minHost: Map<String, String>,
    val facts: List<String>,
    val bytes: Long,
    val scriptSha256: String,
    val swipeToDismiss: Boolean = true,
    val presentation: String = "full",
    val close: String? = null,
    val dismissAfterSeconds: Int = DISMISS_AFTER_SECONDS,
    val surface: AiSurfaceSpec? = null,
) {
    public val isPopup: Boolean
        get() = when (kind) {
            "card" -> false
            "banner" -> presentation == "overlay"
            else -> true
        }

    public companion object {
        public const val DISMISS_AFTER_SECONDS: Int = 6
    }
}

public data class CampaignPriceTier(val id: String, val offering: String, val default: Boolean = false)

public sealed interface CampaignScreenRef {
    public data class Id(val id: String) : CampaignScreenRef

    public data class Param(val key: String) : CampaignScreenRef
}

public data class CampaignLegal(val terms: String, val privacy: String)

public data class CampaignSetPlacement(val fallbackGate: PaywallGate = PaywallGate.NONE)

public data class CampaignTimedOffer(
    val id: String,
    val offering: String,
    val windowMinutes: Int,
    val storeOfferIos: String? = null,
    val storeOfferAndroid: String? = null,
)

public data class CampaignScreenSpec(
    val placements: List<String>,
    val screen: CampaignScreenRef,
    val anyAppVersion: Boolean = false,
    val paywall: CampaignPaywall? = null,
    val flow: ScreenFlow? = null,
) {
    public var signalWhere: RuleCondition? = null
        internal set
}

public data class CampaignScreenChoice(
    val campaign: String,
    val screen: CampaignScreen,
    val setVersion: Int,
    val placement: String,
    val params: List<String> = emptyList(),
    val trigger: String = placement,
    val paywall: CampaignPaywall? = null,
    val flow: ScreenFlow? = null,
)

public sealed interface CampaignScreenDecision {
    public data class Show(val choice: CampaignScreenChoice) : CampaignScreenDecision

    public data class Holdout(val campaign: String) : CampaignScreenDecision

    public data object None : CampaignScreenDecision
}

public data class CampaignScreenRuling(
    val decision: CampaignScreenDecision,
    val outcomes: Map<String, CampaignOutcome>,
    val records: List<CampaignEvent>,
    val eligible: List<CampaignDecision.Eligible>,
)
