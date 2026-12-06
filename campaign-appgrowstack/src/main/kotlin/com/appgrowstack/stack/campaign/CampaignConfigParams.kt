package com.appgrowstack.stack.campaign

import com.appgrowstack.campaign.CampaignParamType
import com.appgrowstack.campaign.CampaignParams
import com.appgrowstack.campaign.CampaignValue
import com.appgrowstack.config.RemoteConfigValues
import com.appgrowstack.config.ConfigExposureSurface
import com.appgrowstack.config.ConfigFlagType
import com.appgrowstack.config.ConfigValueSource
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

public class ConfigCampaignParams(private val config: RemoteConfigValues) : CampaignParams {
    override fun read(key: String, type: CampaignParamType): CampaignValue? {
        val flagType = when (type) {
            CampaignParamType.TEXT -> ConfigFlagType.TEXT
            CampaignParamType.STRING -> ConfigFlagType.STRING
            CampaignParamType.INT -> ConfigFlagType.INT
            CampaignParamType.BOOL -> ConfigFlagType.BOOL
        }
        val read = config.read(key, flagType, JsonNull)
        if (read.source == ConfigValueSource.FALLBACK || read.source == ConfigValueSource.FALLBACK_LANG) return null
        val value = read.value as? JsonPrimitive ?: return null
        return when (type) {
            CampaignParamType.TEXT, CampaignParamType.STRING -> value.takeIf { it.isString }?.let { CampaignValue.of(it.content) }
            CampaignParamType.INT, CampaignParamType.BOOL -> CampaignValue.fromJson(value)
        }
    }

    override fun expose(key: String) {
        config.expose(key, ConfigExposureSurface.SCREEN)
    }
}

public fun RemoteConfigValues.campaignParams(): CampaignParams = ConfigCampaignParams(this)
