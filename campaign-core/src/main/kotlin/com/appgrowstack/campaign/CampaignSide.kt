package com.appgrowstack.campaign

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public enum class CampaignSide(public val code: String) {
    @SerialName("treatment") TREATMENT("treatment"),
    @SerialName("holdout") HOLDOUT("holdout"),
}
