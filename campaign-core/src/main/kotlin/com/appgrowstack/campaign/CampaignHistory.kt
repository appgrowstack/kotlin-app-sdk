package com.appgrowstack.campaign

import kotlinx.serialization.Serializable

@Serializable
public data class CampaignRecord(
    val shownCount: Int = 0,
    val lastShownAt: Long? = null,
    val shownByAppVersion: Map<String, Int> = emptyMap(),
    val dismissedAt: Long? = null,
    val actionCompletedAt: Long? = null,
)

@Serializable
public data class CampaignHistory(
    val shownAt: List<Long> = emptyList(),
    val campaigns: Map<String, CampaignRecord> = emptyMap(),
    val lastPopupAt: Long? = null,
    val popupBeforeLast: Long? = null,
    val counts: CampaignCounts? = null,
) {
    public fun popupAt(at: Long): CampaignHistory = copy(lastPopupAt = at, popupBeforeLast = lastPopupAt)

    public fun record(id: String): CampaignRecord = campaigns[id] ?: CampaignRecord()

    public fun updating(id: String, change: (CampaignRecord) -> CampaignRecord): CampaignHistory =
        copy(campaigns = campaigns + (id to change(record(id))))

    public fun counting(id: String, at: Long, appVersion: String): CampaignHistory = updating(id) {
        it.copy(
            shownCount = it.shownCount + 1,
            lastShownAt = at,
            shownByAppVersion = it.shownByAppVersion + (appVersion to (it.shownByAppVersion[appVersion] ?: 0) + 1),
        )
    }
}
