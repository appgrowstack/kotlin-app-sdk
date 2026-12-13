package com.appgrowstack.stack.links

import com.appgrowstack.links.Attribution
import com.appgrowstack.links.AttributionReporter
import com.appgrowstack.links.AttributionRequest
import com.appgrowstack.links.AttributionResolution
import com.appgrowstack.links.AttributionResolver
import com.appgrowstack.links.AttributionStorage
import com.appgrowstack.links.InstallReferrerSource
import com.appgrowstack.links.LinksSdk
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackAnswer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException

public class AppGrowStackAttributionResolver(private val stack: AppGrowStack) : AttributionResolver {
    private val json = Json { encodeDefaults = true; explicitNulls = false; ignoreUnknownKeys = true }

    override suspend fun resolve(request: AttributionRequest): AttributionResolution = withContext(Dispatchers.IO) {
        val body = json.encodeToString(AttributionRequest.serializer(), request.copy(installId = stack.installId, platform = stack.app.platform))
        val response = try {
            stack.send(stack.request("POST", "/v1/links/attributions", LinksSdk.NAME, LinksSdk.VERSION, body = body.toByteArray(Charsets.UTF_8), contentType = "application/json"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext AttributionResolution.RetryLater
        }
        when (AppGrowStackAnswer.of(response.status)) {
            AppGrowStackAnswer.Accepted -> runCatching { json.decodeFromString(Attribution.serializer(), response.body.toString(Charsets.UTF_8)) }
                .getOrNull()
                ?.let { AttributionResolution.Decided(it) }
                ?: AttributionResolution.RetryLater
            AppGrowStackAnswer.Rejected -> AttributionResolution.Rejected
            AppGrowStackAnswer.RetryLater -> AttributionResolution.RetryLater
        }
    }
}

public fun AppGrowStack.attributionResolver(): AppGrowStackAttributionResolver = AppGrowStackAttributionResolver(this)

public fun AppGrowStack.attributionReporter(
    storage: AttributionStorage,
    installReferrer: InstallReferrerSource = InstallReferrerSource.None,
): AttributionReporter? =
    if (app.environment.isSandbox) {
        null
    } else {
        AttributionReporter(installId, app.version, attributionResolver(), storage, installReferrer, firstOpenAt = firstSeenAt.toEpochMilli())
    }
