package com.appgrowstack.campaign

internal object CampaignLaunch {
    class Start(
        val state: CampaignStoredState,
        val updatedFrom: String?,
    )

    fun start(stored: CampaignStoredState?, context: CampaignContext, now: Long): Start {
        var next = stored ?: CampaignStoredState(firstSeenAt = now)
        context.firstSeenAt?.let { given -> if (given < next.firstSeenAt) next = next.copy(firstSeenAt = given) }
        val previous = next.lastAppVersion?.let(CampaignVersion::parse)
        val current = CampaignVersion.parse(context.appVersion)
        val updatedFrom = if (stored != null && previous != null && current != null && current > previous) next.lastAppVersion!! else null
        return Start(next.copy(lastAppVersion = context.appVersion), updatedFrom)
    }
}
