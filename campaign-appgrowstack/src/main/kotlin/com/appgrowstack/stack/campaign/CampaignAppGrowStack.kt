package com.appgrowstack.stack.campaign

import com.appgrowstack.campaign.BundledCampaigns
import com.appgrowstack.campaign.CampaignContext
import com.appgrowstack.campaign.CampaignFetchResult
import com.appgrowstack.campaign.CampaignSdk
import com.appgrowstack.campaign.CampaignSetFetchFailure
import com.appgrowstack.campaign.CampaignSetFetching
import com.appgrowstack.campaign.RemoteScreenBundles
import com.appgrowstack.rules.SigningKey
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

public class AppGrowStackCampaignSetFetcher(
    private val stack: AppGrowStack,
    private val fallback: CampaignSetFetching? = null,
) : CampaignSetFetching {
    override val signingKeys: List<SigningKey> get() = stack.signingKeys

    override suspend fun fetch(etag: String?): CampaignFetchResult =
        try {
            fromServer(etag)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (etag != null || fallback == null) throw e
            fallback.fetch(null)
        }

    private suspend fun fromServer(etag: String?): CampaignFetchResult = withContext(Dispatchers.IO) {
        val base = stack.request("GET", "/v1/campaigns/sets/${stack.publicKey}", CampaignSdk.NAME, CampaignSdk.VERSION)
        val headers = base.headers.filterKeys { it != "Authorization" } +
            (if (etag != null) mapOf("If-None-Match" to etag) else emptyMap())
        val response = stack.send(AppGrowStackRequest(base.method, base.url, headers, null))
        when (response.status) {
            200 -> CampaignFetchResult.Fetched(response.body.toString(Charsets.UTF_8), response.header("ETag"))
            304 -> CampaignFetchResult.NotModified
            else -> throw CampaignSetFetchFailure(response.status)
        }
    }
}

public fun AppGrowStack.campaignSource(fallback: CampaignSetFetching? = null): AppGrowStackCampaignSetFetcher =
    AppGrowStackCampaignSetFetcher(this, fallback)

public fun AppGrowStack.bundledCampaignSource(directory: File, read: () -> String?): BundledCampaigns =
    BundledCampaigns(signingKeys, RemoteScreenBundles(directory), read)

public val AppGrowStack.campaignContext: CampaignContext
    get() = CampaignContext(
        appVersion = app.version,
        build = app.build,
        channel = app.channel,
        lang = app.lang,
        region = app.region ?: "",
        timeZone = clock.zone,
        internalDevice = isInternalDevice(),
        platform = app.platform,
        firstSeenAt = firstSeenAt.toEpochMilli(),
        assignmentSource = assignmentSource,
        assignmentId = assignmentId,
    )
