package com.appgrowstack.stack.config

import com.appgrowstack.config.ConfigEvent
import com.appgrowstack.config.ConfigFetchResult
import com.appgrowstack.config.ConfigStorage
import com.appgrowstack.config.ConfigPreview
import com.appgrowstack.config.ConfigSdk
import com.appgrowstack.config.ConfigSetFetchFailure
import com.appgrowstack.config.ConfigSetSource
import com.appgrowstack.config.RemoteConfigValues
import com.appgrowstack.experiment.Assignment
import com.appgrowstack.experiment.AssignmentSource
import com.appgrowstack.rules.SigningKey
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackRequest
import com.appgrowstack.stack.onPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import java.time.temporal.ChronoUnit

public class AppGrowStackConfigSetSource(
    private val stack: AppGrowStack,
    private val fallback: ConfigSetSource? = null,
) : ConfigSetSource {
    override val signingKeys: List<SigningKey> get() = stack.signingKeys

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

public suspend fun AppGrowStack.startConfig(
    storage: ConfigStorage,
    record: (ConfigEvent) -> Unit,
    bundled: (() -> String)? = null,
    source: ConfigSetSource = configSource(),
    facts: () -> Map<String, JsonPrimitive> = { emptyMap() },
): RemoteConfigValues = RemoteConfigValues(
    source = source,
    storage = storage,
    bundled = bundled,
    assignment = { configAssignment() },
    facts = { configFacts() + facts() },
    isInternalDevice = isInternalDevice,
    clock = clock,
    record = record,
    segments = { segments.ids() },
).also { it.start() }

public fun AppGrowStack.configFacts(): Map<String, JsonPrimitive> = buildMap {
    put("platform", JsonPrimitive(app.platform))
    put("app_version", JsonPrimitive(app.version))
    put("build", JsonPrimitive(app.build))
    put("channel", JsonPrimitive(app.channel))
    put("lang", JsonPrimitive(app.lang))
    app.region?.let { put("region", JsonPrimitive(it)) }
    val zone = clock.zone
    val days = ChronoUnit.DAYS.between(firstSeenAt.atZone(zone).toLocalDate(), clock.instant().atZone(zone).toLocalDate()).coerceAtLeast(0)
    put("days_since_first_seen", JsonPrimitive(days))
}

public fun AppGrowStack.configAssignment(): Assignment = Assignment(
    assignmentId,
    if (assignmentSource == "android_id") AssignmentSource.ANDROID_ID else AssignmentSource.INSTALL_ID,
)

public fun AppGrowStack.usePreview(config: RemoteConfigValues) {
    onPreview { link -> config.preview = ConfigPreview(link.variants) }
}
