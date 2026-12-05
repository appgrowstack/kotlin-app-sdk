package com.appgrowstack.campaign

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public enum class CampaignParamType(public val wire: String) { TEXT("text"), STRING("string"), INT("int"), BOOL("bool") }

public interface CampaignParams {
    public fun read(key: String, type: CampaignParamType): CampaignValue?

    public fun expose(key: String)

    public companion object {
        public val None: CampaignParams = object : CampaignParams {
            override fun read(key: String, type: CampaignParamType): CampaignValue? = null
            override fun expose(key: String) {}
        }

        public fun keyOf(json: JsonElement?): String? {
            val obj = json as? JsonObject ?: return null
            if (obj.keys != setOf("param")) return null
            return (obj["param"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(CampaignNames::isParamKey)
        }
    }
}
