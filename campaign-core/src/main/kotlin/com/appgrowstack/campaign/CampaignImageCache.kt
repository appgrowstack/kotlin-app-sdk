package com.appgrowstack.campaign

internal class CampaignImageCache(private val images: CampaignImagePrefetching) {
    private val ready = mutableSetOf<String>()

    fun snapshot(): Set<String> = ready.toSet()

    suspend fun prefetch(set: CampaignSet) {
        for (campaign in set.campaigns) {
            for (value in campaign.values.values) {
                val image = CampaignImage.fromJson(value) as? CampaignImage.Url ?: continue
                if (image.url in ready) continue
                if (images.prefetch(image.url)) ready.add(image.url)
            }
        }
    }
}
