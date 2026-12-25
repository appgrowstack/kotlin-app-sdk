package com.appgrowstack.campaign

import com.appgrowstack.campaign.testing.CampaignEventRecorder
import com.appgrowstack.campaign.testing.FakeCampaignClock
import com.appgrowstack.campaign.testing.FakeCampaignSetFetcher
import kotlinx.coroutines.CoroutineScope

internal class ScreenSet(
    private val screens: List<RemoteScreenSpec>,
    var campaigns: List<String>,
    private val extra: Map<String, String> = emptyMap(),
    private val version: Int = 3,
    val recorder: CampaignEventRecorder = CampaignEventRecorder(),
) {
    constructor(base: ScreenSet, extra: Pair<String, String>) : this(base.screens, base.campaigns, base.extra + extra, base.version, base.recorder)

    val json: String
        get() = """
            {"schema_version":1,"project":"p","version":$version,"published_at":1,"policy":{},"targets":{},"campaigns":[],
             "screens":{${screens.joinToString(",", transform = ::screen)}},
             ${extra.entries.joinToString("") { "\"${it.key}\":${it.value}," }}
             "screen_campaigns":[${campaigns.joinToString(",")}]}
        """.trimIndent()

    private fun screen(spec: RemoteScreenSpec): String {
        val facts = spec.facts.joinToString(",") { "\"$it\"" }
        return """
            "${spec.id}":{"sha256":"${spec.sha256}","kind":"${spec.kind.wire}","fallback":"${spec.fallback}","min_host":{"android":"0.1.0"},"facts":[$facts],
             "bytes":100,"script_sha256":"${spec.scriptSha256}","presentation":"${spec.presentation.wire}","dismiss":{"after_seconds":${spec.dismissAfterSeconds}}${surface(spec)}}
        """.trimIndent()
    }

    private fun surface(spec: RemoteScreenSpec): String = spec.surface?.let { surface ->
        fun names(list: List<String>) = list.joinToString(",") { "\"$it\"" }
        ",\"surface\":{\"task\":\"${surface.task}\",\"send\":[${names(surface.send)}],\"private\":[${names(surface.privateNames)}]}"
    }.orEmpty()

    suspend fun engine(scope: CoroutineScope, params: CampaignParams = CampaignParams.None): CampaignEngine = CampaignEngine(
        context = CampaignContext(appVersion = "3.3.0", build = "330", channel = "play", lang = "ja", region = "JP"),
        person = { "user-6" },
        placements = emptyList(),
        storage = InMemoryCampaignStorage(),
        record = recorder.record,
        fetcher = FakeCampaignSetFetcher().apply { repeat(3) { enqueueSet(json) } },
        clock = FakeCampaignClock(1_800_000_000_000),
        scope = scope,
        params = params,
    ).also { it.refresh() }

    companion object {
        fun campaign(id: String, placement: String, content: String): String =
            """{"id":"$id","type":"screen","status":"active","placements":["$placement"],$content,"layer":"$id","holdout":null}"""

        fun screen(id: String): String = "\"screen\":\"$id\""
    }
}
