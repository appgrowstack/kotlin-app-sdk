package com.appgrowstack.campaign

import com.appgrowstack.rules.SetSignature
import com.appgrowstack.rules.SigningKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class BundledCampaignsFile private constructor(val set: String, val bundles: Map<String, ByteArray>) {
    companion object {
        fun read(text: String, signingKeys: List<SigningKey>): BundledCampaignsFile {
            val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            val set = when (val raw = root?.get("set")) {
                is JsonPrimitive -> raw.takeIf { it.isString }?.content
                is JsonObject -> raw.toString()
                else -> null
            } ?: throw BundledCampaigns.Unusable(BundledCampaigns.Reason.MALFORMED)
            if (!SetSignature.verify(set, signingKeys)) throw BundledCampaigns.Unusable(BundledCampaigns.Reason.BAD_SIGNATURE)
            val bundles = (root?.get("bundles") as? JsonObject).orEmpty().mapNotNull { (sha, value) ->
                val html = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.encodeToByteArray()
                html?.takeIf { RemoteScreenBundles.sha256(it) == sha }?.let { sha to it }
            }.toMap()
            return BundledCampaignsFile(set, bundles)
        }
    }
}

public class BundledCampaigns(
    override val signingKeys: List<SigningKey>,
    private val screens: RemoteScreenBundles,
    private val read: () -> String?,
) : CampaignSetFetching {
    public enum class Reason { MISSING, MALFORMED, BAD_SIGNATURE }

    public class Unusable(public val reason: Reason) : Exception("bundled campaigns: $reason")

    override suspend fun fetch(etag: String?): CampaignFetchResult = withContext(Dispatchers.IO) {
        val file = BundledCampaignsFile.read(read() ?: throw Unusable(Reason.MISSING), signingKeys)
        screens.seed(file.bundles)
        BundledCampaignSetFetcher { file.set }.fetch(etag)
    }
}
