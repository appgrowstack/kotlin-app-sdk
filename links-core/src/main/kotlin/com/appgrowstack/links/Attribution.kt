package com.appgrowstack.links

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public data class AttributionRequest(
    @SerialName("install_id") val installId: String,
    val platform: String = "android",
    @SerialName("app_version") val appVersion: String,
    @SerialName("first_open_at") val firstOpenAt: Long,
    @SerialName("play_install_referrer") val playInstallReferrer: String? = null,
    @SerialName("opened_url") val openedUrl: String? = null,
    @SerialName("apple_ads_token") val appleAdsToken: String? = null,
)

@Serializable
public data class Attribution(
    @SerialName("matched_by") val matchedBy: MatchedBy,
    val source: String,
    val medium: String? = null,
    val campaign: String? = null,
    val code: String? = null,
    val destination: AppRouteDestination? = null,
) {
    @Serializable
    public enum class MatchedBy {
        @SerialName("play_install_referrer") PLAY_INSTALL_REFERRER,
        @SerialName("opened_url") OPENED_URL,
        @SerialName("pasted_url") PASTED_URL,
        @SerialName("apple_ads") APPLE_ADS,
        @SerialName("organic") ORGANIC,
    }

    public companion object {
        public val Organic: Attribution = Attribution(MatchedBy.ORGANIC, "organic")
    }
}

public sealed interface AttributionResolution {
    public data class Decided(val attribution: Attribution) : AttributionResolution

    public data object RetryLater : AttributionResolution

    public data object Rejected : AttributionResolution
}

public fun interface AttributionResolver {
    public suspend fun resolve(request: AttributionRequest): AttributionResolution
}
