package com.appgrowstack.campaign

import com.appgrowstack.rules.SigningKey

public class PaywallBundledFile(public val set: CampaignSet, public val bundles: Map<String, ByteArray>) {
    public fun choice(placement: String, params: CampaignParams = CampaignParams.None): CampaignScreenChoice? =
        CampaignRules.firstScreenChoice(set, placement, params) { it.status == ACTIVE && it.audience == null }

    public companion object {
        private const val ACTIVE = "active"

        public fun parse(text: String, registry: CampaignRegistry, signingKeys: List<SigningKey>): PaywallBundledFile? {
            val file = try {
                BundledCampaignsFile.read(text, signingKeys)
            } catch (_: BundledCampaigns.Unusable) {
                return null
            }
            val set = (CampaignSetLoader.load(file.set, registry) as? CampaignSetLoader.Result.Loaded)?.set ?: return null
            return PaywallBundledFile(set, file.bundles)
        }
    }
}
