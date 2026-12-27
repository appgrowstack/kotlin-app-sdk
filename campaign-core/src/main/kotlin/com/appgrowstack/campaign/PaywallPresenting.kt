package com.appgrowstack.campaign

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

public sealed interface PaywallStepEnd {
    public data object Purchased : PaywallStepEnd
    public data object Restored : PaywallStepEnd
    public data class Closed(val close: CampaignPaywallClose?) : PaywallStepEnd
    public data class Next(val name: String) : PaywallStepEnd
    public data object OpenOffer : PaywallStepEnd
    public data object Failed : PaywallStepEnd
}

public class PaywallStepHandle internal constructor(
    internal val steps: Channel<PaywallStepEnd>,
    internal val showing: RemoteScreenShowing?,
    public val isOpen: Boolean = showing != null,
) {
    public constructor(ends: Channel<PaywallStepEnd>, isOpen: Boolean = true) : this(ends, null, isOpen)

    internal val leftWithThePerson: Boolean get() = showing?.leftWithThePerson == true
    internal val wasShown: Boolean get() = showing?.trace?.readyAtMs != null

    public val ends: ReceiveChannel<PaywallStepEnd> get() = steps
}

public interface PaywallPresenting {
    public suspend fun seed(bundles: Map<String, ByteArray>)
    public suspend fun openStep(request: RemoteScreenRequest, over: Boolean, presented: (RemoteScreenPresented) -> Unit): PaywallStepHandle
    public suspend fun reopenStep(handle: PaywallStepHandle, request: RemoteScreenRequest): Boolean
    public suspend fun closeStep(handle: PaywallStepHandle): CampaignPaywallClose?
}
