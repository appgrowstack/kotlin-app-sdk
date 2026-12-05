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
)

public data class CampaignPriceTier(val id: String, val offering: String, val default: Boolean = false)

public data class CampaignScreenVariant(val id: String, val screen: String, val weight: Int)

public data class CampaignScreenSpec(
    val placements: List<String>,
    val variants: List<CampaignScreenVariant>,
    val autoAllocation: Boolean = false,
    val anyAppVersion: Boolean = false,
)

public sealed interface CampaignPlacementDecision {
    public data class Show(
        val campaign: String,
        val variant: String,
        val screen: CampaignScreenBundle,
        val setVersion: Int,
        val propensity: Double,
        val screens: Map<String, CampaignScreenBundle>,
    ) : CampaignPlacementDecision

    public data class Skip(val reason: String, val campaign: String? = null) : CampaignPlacementDecision

    public companion object {
        public const val NO_CAMPAIGN: String = "no_campaign"
        public const val HELD_OUT: String = "held_out"
        public const val GLOBAL_HOLDOUT: String = "global_holdout"
        public const val NO_SET: String = "no_set"
    }
}
