package com.appgrowstack.campaign

public data class CampaignPresentation(
    val id: String,
    val campaign: String,
    val setVersion: Int,
    val trigger: String,
    val placement: String,
    val values: Map<String, CampaignResolvedValue>,
    val event: ObservedEvent,
    val onTap: CampaignTap,
    val params: List<String> = emptyList(),
)

public class CampaignOffer<V>(
    public val presentation: CampaignPresentation,
    public val values: V,
    public val tap: () -> Unit,
    public val dismiss: (CampaignDismissal) -> Unit,
    public val answer: (String) -> Unit,
)
