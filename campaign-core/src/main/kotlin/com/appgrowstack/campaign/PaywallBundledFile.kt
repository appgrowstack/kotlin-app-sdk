package com.appgrowstack.campaign

import com.appgrowstack.rules.SetSignature
import com.appgrowstack.rules.SigningKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public class PaywallBundledFile(public val set: CampaignSet, public val bundles: Map<String, ByteArray>) {
    public fun choice(placement: String, params: CampaignParams = CampaignParams.None): CampaignScreenChoice? =
        CampaignRules.firstScreenChoice(set, placement, params) { it.status == ACTIVE && it.audience == null }

    public companion object {
        private const val ACTIVE = "active"

        public fun parse(text: String, registry: CampaignRegistry, signingKeys: List<SigningKey>): PaywallBundledFile? {
            val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
            val setText = when (val raw = root["set"]) {
                is JsonPrimitive -> raw.takeIf { it.isString }?.content
                is JsonObject -> raw.toString()
                else -> null
            } ?: return null
            if (!SetSignature.verify(setText, signingKeys)) return null
            val set = (CampaignSetLoader.load(setText, registry) as? CampaignSetLoader.Result.Loaded)?.set ?: return null
            val bundles = (root["bundles"] as? JsonObject).orEmpty().mapNotNull { (sha, value) ->
                val html = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.encodeToByteArray()
                html?.takeIf { RemoteScreenBundles.sha256(it) == sha }?.let { sha to it }
            }.toMap()
            return PaywallBundledFile(set, bundles)
        }
    }
}
