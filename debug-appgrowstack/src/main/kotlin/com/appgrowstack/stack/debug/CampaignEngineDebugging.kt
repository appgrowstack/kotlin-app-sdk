package com.appgrowstack.stack.debug

import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.campaign.CampaignScreenRef
import com.appgrowstack.debug.DebugCampaignRow
import com.appgrowstack.debug.DebugCampaigns
import com.appgrowstack.debug.DebugSetSource
import com.appgrowstack.debug.DebugSetView
import com.appgrowstack.environment.AppEnvironment
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

public class CampaignEngineDebugging(
    private val engine: CampaignEngine,
    private val publication: AppEnvironment.Value,
) : DebugCampaigns {
    override fun set(): DebugSetView? {
        val set = engine.set ?: return null
        val etag = engine.etag
        val source = when {
            etag?.startsWith(BUNDLED_ETAG) == true -> DebugSetSource.BUNDLED
            engine.loadResult == "fetched" -> DebugSetSource.NETWORK
            engine.loadResult == "not_modified" -> DebugSetSource.NOT_MODIFIED
            else -> DebugSetSource.CACHE
        }
        return DebugSetView(set.version, source, engine.fetchedAt?.let(Instant::ofEpochMilli), etag, publication)
    }

    override fun campaigns(): List<DebugCampaignRow> = engine.set?.campaigns.orEmpty().map { campaign ->
        DebugCampaignRow(
            id = campaign.id,
            type = campaign.type.code,
            status = campaign.status,
            paywall = (campaign.values["paywall"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
        )
    }

    override fun placements(): List<String> = engine.set?.campaigns.orEmpty()
        .flatMap { listOf(it.placement) + it.screen?.placements.orEmpty() }
        .distinct()

    override fun screens(): List<String> = engine.set?.campaigns.orEmpty()
        .mapNotNull { (it.screen?.screen as? CampaignScreenRef.Id)?.id }
        .distinct()

    override suspend fun refresh(): Unit = engine.refresh()

    override suspend fun presentPlacement(placement: String): Boolean {
        val chosen = engine.set?.campaigns.orEmpty()
            .filter { it.placement == placement || placement in it.screen?.placements.orEmpty() }
            .maxByOrNull { it.priority } ?: return false
        return engine.presentForDebug(chosen.id)
    }

    override suspend fun presentCampaign(campaign: String, step: String?): Boolean = engine.presentForDebug(campaign)

    private companion object {
        const val BUNDLED_ETAG = "\"bundled-"
    }
}
