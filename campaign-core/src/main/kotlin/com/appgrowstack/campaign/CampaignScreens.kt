package com.appgrowstack.campaign

public data class CampaignScreenBundle(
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
) {
    public companion object {
        public const val DISMISS_AFTER_SECONDS: Int = 6
    }
}

public data class CampaignPriceTier(val id: String, val offering: String, val default: Boolean = false)

public sealed interface CampaignScreenRef {
    public data class Id(val id: String) : CampaignScreenRef

    public data class Param(val key: String) : CampaignScreenRef
}

public data class CampaignScreenSpec(
    val placements: List<String>,
    val screen: CampaignScreenRef,
    val anyAppVersion: Boolean = false,
) {
    public var signalWhere: CampaignCondition? = null
        internal set
}

public sealed interface CampaignPlacementDecision {
    public data class Show(
        val campaign: String,
        val screen: CampaignScreenBundle,
        val setVersion: Int,
        val propensity: Double,
        val screens: Map<String, CampaignScreenBundle>,
        val params: List<String> = emptyList(),
    ) : CampaignPlacementDecision

    public data class Skip(val reason: String, val campaign: String? = null) : CampaignPlacementDecision

    public companion object {
        public const val NO_CAMPAIGN: String = "no_campaign"
        public const val HELD_OUT: String = "held_out"
        public const val GLOBAL_HOLDOUT: String = "global_holdout"
        public const val NO_SET: String = "no_set"
    }
}
