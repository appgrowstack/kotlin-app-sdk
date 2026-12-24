package com.appgrowstack.campaign

import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeMark

public class CampaignRuntime(
    public val engine: CampaignEngine,
    public val screens: CampaignScreenPresenting,
    public val facts: CampaignFacts = CampaignFacts(),
    private val pricing: CampaignPricing = CampaignPricing.NONE,
) {
    private class Storefront(val country: String?)

    private class Visible(val source: String?)

    internal class Resolved(val choice: CampaignScreenChoice, val request: RemoteScreenRequest)

    internal class PaywallVisit(val choice: CampaignScreenChoice) {
        val shown = AtomicBoolean(false)

        @Volatile
        var closedBy: RemoteScreenCloseHow = RemoteScreenCloseHow.CLOSE_BUTTON
    }

    private val choices = ConcurrentHashMap<String, CampaignScreenChoice>()
    private val visits = ConcurrentHashMap<String, PaywallVisit>()
    private val visiblePlacements = ConcurrentHashMap<String, Visible>()

    @Volatile
    private var storefront: Storefront? = null

    init {
        screens.onShown = ::shown
        screens.onFinished = ::finished
        screens.inlineResolver = { placement, given ->
            resolve(placement, null, facts.values + given)?.request?.takeIf { it.screen.isInline }
        }
        screens.visibleResolver = { placement, source, given ->
            peek(placement, source, facts.values + given)?.request?.takeUnless { it.screen.kind.isInline }
        }
        engine.presentScreen = { present(it) }
        facts.onChange = ::refreshVisible
    }

    public suspend fun register(
        placement: String,
        source: String? = null,
        signal: Map<String, CampaignValue> = emptyMap(),
        tappedAt: TimeMark? = null,
    ): CampaignPlacementResult {
        if (screens.isPresenting) return CampaignPlacementResult.SKIPPED
        val registeredAtMs = screens.clock.millis()
        val sinceTapMs = tappedAt?.elapsedNow()?.inWholeMilliseconds?.coerceAtLeast(0L) ?: 0L
        val values = facts.values
        val factsMs = screens.clock.millis() - registeredAtMs
        val resolved = resolve(placement, source, values, signal)?.takeUnless { it.request.screen.isInline } ?: return CampaignPlacementResult.SKIPPED
        val decidedAtMs = screens.clock.millis()
        if (tappedAt == null) holdBriefly(resolved.request)
        return present(resolved, source, registeredAtMs, sinceTapMs, factsMs, decidedAtMs)
    }

    public suspend fun present(choice: CampaignScreenChoice): CampaignPlacementResult {
        if (screens.isPresenting) return CampaignPlacementResult.SKIPPED
        val registeredAtMs = screens.clock.millis()
        val request = request(choice, null, facts.values)?.takeUnless { it.screen.isInline } ?: return CampaignPlacementResult.SKIPPED
        remember(choice)
        holdBriefly(request)
        return present(Resolved(choice, request), null, registeredAtMs, 0, null, registeredAtMs)
    }

    private suspend fun holdBriefly(request: RemoteScreenRequest) {
        withTimeoutOrNull(HOLD_WAIT_MS) { screens.hold(request) }
    }

    private suspend fun present(
        resolved: Resolved,
        source: String?,
        registeredAtMs: Long,
        sinceTapMs: Long,
        factsMs: Long?,
        decidedAtMs: Long,
    ): CampaignPlacementResult {
        val tappedAtMs = registeredAtMs - sinceTapMs
        val result = screens.present(resolved.request, registeredAtMs) { presented ->
            engine.screenPresented(resolved.choice, CampaignScreenMapping.presented(presented, sinceTapMs, factsMs, tappedAtMs, decidedAtMs))
        }
        return when (result) {
            RemoteScreenResult.PURCHASED -> CampaignPlacementResult.PURCHASED
            RemoteScreenResult.SKIPPED -> CampaignPlacementResult.SKIPPED
            RemoteScreenResult.CLOSED -> {
                val followUp = screens.lastPaywallClose?.let { paywallClosed(it, source) }
                if (followUp == CampaignPlacementResult.PURCHASED) CampaignPlacementResult.PURCHASED else CampaignPlacementResult.CLOSED
            }
        }
    }

    public suspend fun paywallClosed(close: CampaignPaywallClose, source: String? = null): CampaignPlacementResult {
        val signal = engine.paywallClosed(close) ?: return CampaignPlacementResult.SKIPPED
        if (close.placement in CampaignDeclineSignal.FOLLOW_UP_PLACEMENTS) return CampaignPlacementResult.SKIPPED
        return register(signal.placement, source, signal.props)
    }

    public suspend fun visible(placement: String, source: String? = null) {
        visiblePlacements[placement] = Visible(source)
        holdPeeked(placement, source)
    }

    public fun hidden(placement: String) {
        visiblePlacements.remove(placement)
    }

    public suspend fun refresh() {
        storefront = null
        pricing.refresh(country())
        facts.reload()
        engine.refresh()
        val set = engine.set ?: return
        val specs = CampaignScreenMapping.specs(set).values
        screens.dropStale(specs.map { it.sha256 }.toSet())
        screens.prefetch(specs)
        refreshVisible()
    }

    public suspend fun priceTier(): RemoteScreenPriceTier? {
        val set = engine.set ?: return null
        return RemoteScreenPricing.tier(CampaignScreenMapping.ladder(set.pricing), pricing.personTier(), pricing.assignmentSource, country())
    }

    public fun preview(preview: CampaignPreview) {
        engine.preview = preview
    }

    internal suspend fun resolve(
        placement: String,
        source: String?,
        values: Map<String, CampaignValue>,
        signal: Map<String, CampaignValue> = emptyMap(),
    ): Resolved? = resolved(engine.decideScreen(placement, values, signal), source, values)?.also { remember(it.choice) }

    internal suspend fun peek(
        placement: String,
        source: String?,
        values: Map<String, CampaignValue>,
        signal: Map<String, CampaignValue> = emptyMap(),
    ): Resolved? = resolved(engine.peekScreen(placement, values, signal), source, values)

    private suspend fun resolved(decision: CampaignScreenDecision, source: String?, values: Map<String, CampaignValue>): Resolved? {
        val choice = (decision as? CampaignScreenDecision.Show)?.choice ?: return null
        return request(choice, source, values)?.let { Resolved(choice, it) }
    }

    internal suspend fun request(
        choice: CampaignScreenChoice,
        source: String?,
        values: Map<String, CampaignValue>,
        given: CampaignSet? = null,
        offering: String? = null,
    ): RemoteScreenRequest? {
        val set = given ?: engine.set ?: return null
        val wantsDeclines = PAYWALL_DECLINES_FACT in choice.screen.facts && PAYWALL_DECLINES_FACT !in values
        val declines = if (wantsDeclines) mapOf(PAYWALL_DECLINES_FACT to CampaignValue.of(engine.paywallDeclines)) else emptyMap()
        return CampaignScreenMapping.request(
            choice, set, source, values + declines, pricing.personTier(), pricing.assignmentSource, country(), offering,
        )
    }

    internal fun remember(choice: CampaignScreenChoice) {
        choices[key(choice.placement, choice.campaign)] = choice
    }

    private fun choiceOf(request: RemoteScreenRequest): CampaignScreenChoice? = choices[key(request.placement, request.campaign)]

    internal fun startVisit(choice: CampaignScreenChoice): PaywallVisit = PaywallVisit(choice).also { visits[key(choice.placement, choice.campaign)] = it }

    internal suspend fun endVisit(visit: PaywallVisit, closedBy: RemoteScreenCloseHow) {
        visits.remove(key(visit.choice.placement, visit.choice.campaign), visit)
        if (visit.shown.get()) engine.screenFinished(visit.choice, closedBy)
    }

    private fun visitOf(request: RemoteScreenRequest): PaywallVisit? = visits[key(request.placement, request.campaign)]

    private suspend fun finished(request: RemoteScreenRequest, how: RemoteScreenCloseHow) {
        if (request.paywall == null) choiceOf(request)?.let { engine.screenFinished(it, how) } else visitOf(request)?.closedBy = how
    }

    private suspend fun shown(request: RemoteScreenRequest) {
        if (request.paywall == null) {
            engine.screenShown(choiceOf(request) ?: return)
        } else {
            val visit = visitOf(request) ?: return
            if (visit.shown.compareAndSet(false, true)) engine.screenShown(visit.choice.copy(params = emptyList()))
        }
        val tier = request.priceTier
        if (request.screen.kind == RemoteScreenKind.PAYWALL && tier != null && tier == pricing.personTier()) pricing.exposed(tier)
    }

    private suspend fun refreshVisible() {
        visiblePlacements.toMap().forEach { (placement, visible) -> holdPeeked(placement, visible.source) }
    }

    private suspend fun holdPeeked(placement: String, source: String?) {
        val request = peek(placement, source, facts.values)?.request ?: return
        if (!request.screen.kind.isInline) screens.hold(request)
    }

    private suspend fun country(): String? =
        (storefront ?: Storefront(pricing.storefront()).also { storefront = it }).country

    private fun key(placement: String, campaign: String?): String = "$placement\u001F${campaign.orEmpty()}"

    public companion object {
        public const val PAYWALL_DECLINES_FACT: String = "paywall_declines"
        internal const val HOLD_WAIT_MS: Long = 3000
    }
}
