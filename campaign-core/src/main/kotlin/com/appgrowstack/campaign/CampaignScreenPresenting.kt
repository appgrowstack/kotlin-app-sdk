package com.appgrowstack.campaign

import java.time.Clock

public enum class CampaignPlacementResult(public val wire: String) { PURCHASED("purchased"), CLOSED("closed"), SKIPPED("skipped") }

public interface CampaignScreenPresenting {
    public val clock: Clock
    public val isPresenting: Boolean get() = false
    public val people: RemoteScreenPeople? get() = null
    public val lastPaywallClose: CampaignPaywallClose? get() = null
    public var inlineResolver: suspend (placement: String, facts: Map<String, CampaignValue>) -> RemoteScreenRequest?
    public var visibleResolver: suspend (placement: String, source: String?, facts: Map<String, CampaignValue>) -> RemoteScreenRequest?
    public var onShown: suspend (RemoteScreenRequest) -> Unit
    public var onFinished: suspend (RemoteScreenRequest, RemoteScreenCloseHow) -> Unit
    public suspend fun hold(request: RemoteScreenRequest)
    public suspend fun present(request: RemoteScreenRequest, registeredAtMs: Long, presented: (RemoteScreenPresented) -> Unit): RemoteScreenResult
    public suspend fun prepareSurface(request: RemoteScreenRequest): Boolean = false
    public fun dropStale(keeping: Set<String>)
    public suspend fun prefetch(screens: Collection<RemoteScreenSpec>)
}
