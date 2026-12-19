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

public data class CampaignPaywall(
    val gate: String = GATE_NONE,
    val closeButton: String = CLOSE_ALWAYS,
    val offering: String? = null,
) {
    public companion object {
        public const val GATE_NONE: String = "none"
        public const val GATE_PURCHASE: String = "purchase"
        public const val CLOSE_ALWAYS: String = "always"
        public const val CLOSE_NEVER: String = "never"
        public const val CLOSE_IF_FOLLOW_UP: String = "if_follow_up"
        public val GATES: Set<String> = setOf(GATE_NONE, GATE_PURCHASE)
        public val CLOSE_BUTTONS: Set<String> = setOf(CLOSE_ALWAYS, CLOSE_NEVER, CLOSE_IF_FOLLOW_UP)
    }
}

public data class CampaignFlowStep(
    val screen: CampaignScreenRef,
    val offering: String? = null,
    val offer: String? = null,
    val next: Map<String, String> = emptyMap(),
)

public data class CampaignFlow(val start: String, val steps: Map<String, CampaignFlowStep>) {
    public companion object {
        public const val END: String = "end"
        public const val MAX_STEPS: Int = 12
    }
}

public data class CampaignLegal(val terms: String, val privacy: String)

public data class CampaignSetPlacement(val fallbackGate: String = CampaignPaywall.GATE_NONE)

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
    val flow: CampaignFlow? = null,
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
        val paywall: CampaignPaywall? = null,
        val flow: CampaignFlow? = null,
        val flowScreens: Map<String, CampaignScreenBundle> = emptyMap(),
    ) : CampaignPlacementDecision

    public data class Skip(val reason: String, val campaign: String? = null) : CampaignPlacementDecision

    public companion object {
        public const val NO_CAMPAIGN: String = "no_campaign"
        public const val HELD_OUT: String = "held_out"
        public const val GLOBAL_HOLDOUT: String = "global_holdout"
        public const val NO_SET: String = "no_set"
    }
}
