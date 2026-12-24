package com.appgrowstack.campaign

public class CampaignPricing(
    public val personTier: () -> String? = { null },
    public val assignmentSource: String? = null,
    public val storefront: suspend () -> String? = { null },
    public val refresh: suspend (storefront: String?) -> Unit = {},
    public val exposed: (tier: String) -> Unit = {},
) {
    public companion object {
        public val NONE: CampaignPricing = CampaignPricing()
    }
}

public data class RemoteScreenPriceTier(val id: String, val offering: String, val isDefault: Boolean = false)

public object RemoteScreenPricing {
    public val DEFAULT_ONLY_STOREFRONTS: Set<String> = setOf(
        "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IE", "IT", "LV", "LT", "LU", "MT", "NL",
        "PL", "PT", "RO", "SK", "SI", "ES", "SE", "GB",
        "AUT", "BEL", "BGR", "HRV", "CYP", "CZE", "DNK", "EST", "FIN", "FRA", "DEU", "GRC", "HUN", "IRL", "ITA", "LVA", "LTU",
        "LUX", "MLT", "NLD", "POL", "PRT", "ROU", "SVK", "SVN", "ESP", "SWE", "GBR",
    )

    public fun tier(ladder: List<RemoteScreenPriceTier>, personTier: String?, assignmentSource: String?, storefront: String?): RemoteScreenPriceTier? {
        val fallback = ladder.firstOrNull { it.isDefault } ?: ladder.firstOrNull()
        if (personTier == null || assignmentSource == "install_id") return fallback
        if (storefront != null && storefront.uppercase() in DEFAULT_ONLY_STOREFRONTS) return fallback
        return ladder.firstOrNull { it.id == personTier } ?: fallback
    }
}
