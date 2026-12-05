package com.appgrowstack.stack.config

import com.appgrowstack.config.ConfigAssignment
import com.appgrowstack.config.ConfigAssignmentSource
import com.appgrowstack.config.ConfigFetchResult
import com.appgrowstack.config.ConfigSdk
import com.appgrowstack.config.ConfigSetFetchFailure
import com.appgrowstack.config.ConfigSetSource
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import java.time.temporal.ChronoUnit

public class AppGrowStackConfigSetSource(
    private val stack: AppGrowStack,
    private val fallback: ConfigSetSource? = null,
) : ConfigSetSource {
    override suspend fun fetch(etag: String?): ConfigFetchResult = try {
        fromServer(etag)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (etag != null || fallback == null) throw e
        fallback.fetch(null)
    }

    private suspend fun fromServer(etag: String?): ConfigFetchResult = withContext(Dispatchers.IO) {
        val base = stack.request("GET", "/v1/config/sets/${stack.publicKey}", ConfigSdk.NAME, ConfigSdk.VERSION)
        val headers = base.headers.filterKeys { it != "Authorization" } +
            (if (etag != null) mapOf("If-None-Match" to etag) else emptyMap())
        val response = stack.send(AppGrowStackRequest(base.method, base.url, headers, null))
        when (response.status) {
            200 -> ConfigFetchResult.Fetched(response.body.toString(Charsets.UTF_8), response.header("ETag"))
            304 -> ConfigFetchResult.NotModified
            else -> throw ConfigSetFetchFailure(response.status)
        }
    }
}

public fun AppGrowStack.configSource(fallback: ConfigSetSource? = null): AppGrowStackConfigSetSource =
    AppGrowStackConfigSetSource(this, fallback)

public fun AppGrowStack.configFacts(): Map<String, JsonPrimitive> = buildMap {
    put("platform", JsonPrimitive(app.platform))
    put("app_version", JsonPrimitive(app.version))
    put("build", JsonPrimitive(app.build))
    put("channel", JsonPrimitive(app.channel.wire))
    put("lang", JsonPrimitive(app.lang))
    app.region?.let { put("region", JsonPrimitive(it)) }
    val zone = clock.zone
    val days = ChronoUnit.DAYS.between(firstSeenAt.atZone(zone).toLocalDate(), clock.instant().atZone(zone).toLocalDate()).coerceAtLeast(0)
    put("days_since_first_seen", JsonPrimitive(days))
}

public fun AppGrowStack.configAssignment(): ConfigAssignment = ConfigAssignment(
    assignmentId,
    if (assignmentSource == "android_id") ConfigAssignmentSource.ANDROID_ID else ConfigAssignmentSource.INSTALL_ID,
)
