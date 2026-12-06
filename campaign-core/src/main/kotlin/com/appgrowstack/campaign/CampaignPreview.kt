package com.appgrowstack.campaign

public data class CampaignPreview(val entries: List<Entry> = emptyList()) {
    public data class Entry(val campaign: String, val screen: String? = null)

    val isEmpty: Boolean get() = entries.isEmpty()

    public companion object {
        public val None: CampaignPreview = CampaignPreview()

        private val ID = Regex("[A-Za-z0-9_-]{1,128}")

        public fun parse(raw: String?): CampaignPreview {
            if (raw == null) return None
            val entries = raw.split(",").mapNotNull { item ->
                val parts = item.split("=", limit = 2).map { it.trim() }
                val campaign = parts[0]
                when {
                    !ID.matches(campaign) -> null
                    parts.size == 1 -> Entry(campaign)
                    ID.matches(parts[1]) -> Entry(campaign, parts[1])
                    else -> null
                }
            }
            return CampaignPreview(entries)
        }
    }
}
