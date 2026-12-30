package com.appgrowstack.campaign

import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.RestoreOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.time.TimeMark

public sealed interface PaywallOutcome {
    public val kind: PaywallOutcomeKind

    public data class Entitled(val source: EntitlementSource) : PaywallOutcome {
        override val kind: PaywallOutcomeKind get() = PaywallOutcomeKind.ENTITLED
    }

    public data class Purchased(val productId: String?) : PaywallOutcome {
        override val kind: PaywallOutcomeKind get() = PaywallOutcomeKind.PURCHASED
    }

    public data object Restored : PaywallOutcome {
        override val kind: PaywallOutcomeKind get() = PaywallOutcomeKind.RESTORED
    }

    public data object Closed : PaywallOutcome {
        override val kind: PaywallOutcomeKind get() = PaywallOutcomeKind.CLOSED
    }

    public data object Skipped : PaywallOutcome {
        override val kind: PaywallOutcomeKind get() = PaywallOutcomeKind.SKIPPED
    }
}

public sealed interface PaywallOpenOutcome {
    public data class Entitled(val source: EntitlementSource) : PaywallOpenOutcome

    public data class Purchased(val productId: String?) : PaywallOpenOutcome

    public data object Restored : PaywallOpenOutcome

    public data object Closed : PaywallOpenOutcome

    public data object Unavailable : PaywallOpenOutcome

    public companion object {
        public fun of(outcome: PaywallOutcome): PaywallOpenOutcome = when (outcome) {
            is PaywallOutcome.Entitled -> Entitled(outcome.source)
            is PaywallOutcome.Purchased -> Purchased(outcome.productId)
            PaywallOutcome.Restored -> Restored
            PaywallOutcome.Closed -> Closed
            PaywallOutcome.Skipped -> Unavailable
        }
    }
}

public data class PaywallPreview(
    val shown: PaywallShown,
    val campaign: String?,
    val gate: PaywallGate?,
    val closeButtonShown: Boolean?,
) {
    val shows: Boolean get() = shown != PaywallShown.NOTHING
    val isHard: Boolean get() = gate == PaywallGate.PURCHASE
}

public data class PaywallTrace(
    val placement: String,
    val campaign: String?,
    val shown: PaywallShown,
    val gate: PaywallGate?,
    val closeButtonShown: Boolean?,
    val outcome: PaywallOutcomeKind,
    val featureCalled: Boolean,
    val at: Instant,
    val ms: Long,
)

public class MinimalPaywallModel internal constructor(
    public val placement: String,
    public val packages: List<PurchasePackage>,
    public val legal: CampaignLegal?,
    public val closable: Boolean,
    private val purchases: RemoteScreenPurchases,
    internal val done: CompletableDeferred<PaywallShownKind>,
) {
    private val busyFlow = MutableStateFlow(false)

    @Volatile
    private var purchasing = false

    public val busy: StateFlow<Boolean> = busyFlow.asStateFlow()

    public val products: List<RemoteScreenProduct> = packages.mapNotNull(purchases::product)

    public suspend fun purchase(packageId: String): String {
        busyFlow.value = true
        purchasing = true
        try {
            val outcome = purchases.purchase(packageId, null)
            if (outcome is PurchaseOutcome.Purchased) done.complete(PaywallShownKind.PURCHASED)
            return outcome.wire
        } finally {
            purchasing = false
            busyFlow.value = false
        }
    }

    public suspend fun restore(): String {
        busyFlow.value = true
        try {
            val outcome = purchases.restore()
            if (outcome is RestoreOutcome.Restored) done.complete(PaywallShownKind.RESTORED)
            return outcome.wire
        } finally {
            busyFlow.value = false
        }
    }

    public fun close() {
        if (closable && !purchasing) done.complete(PaywallShownKind.CLOSED)
    }
}

public class Paywall(
    public val runtime: CampaignRuntime,
    private val presenter: PaywallPresenting,
    private val purchases: RemoteScreenPurchases,
    public val entitlements: EntitlementResolver,
    public val offerWindows: OfferWindows = OfferWindows(),
    bundled: () -> String? = { null },
    private val forEntitled: Set<String> = PaywallPlacement.FOR_ENTITLED,
    private val record: (RemoteScreenEvent) -> Unit = {},
    private val clock: Clock = Clock.systemUTC(),
    private val callbacks: CoroutineContext = Dispatchers.Main,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val engine: CampaignEngine get() = runtime.engine

    private val bundledFile: PaywallBundledFile? by lazy {
        runCatching { bundled()?.let { PaywallBundledFile.parse(it, runtime.engine.registry, runtime.engine.signingKeys) } }.getOrNull()
    }

    public val campaignSet: CampaignSet? get() = engine.set ?: bundledFile?.set

    private fun placementOf(name: String): PaywallPlacement =
        PaywallPlacement(name, campaignSet?.placements?.get(name)?.fallbackGate ?: PaywallGate.NONE, forEntitled = name in forEntitled)

    @Volatile
    public var closableMinimalPlacements: Set<String> = emptySet()

    @Volatile
    public var fallbackLegal: CampaignLegal? = null

    private val isPresenting = AtomicBoolean(false)

    private val minimalFlow = MutableStateFlow<MinimalPaywallModel?>(null)

    public val minimal: StateFlow<MinimalPaywallModel?> = minimalFlow.asStateFlow()

    private val tracesFlow = MutableStateFlow<List<PaywallTrace>>(emptyList())

    public val traces: StateFlow<List<PaywallTrace>> = tracesFlow.asStateFlow()

    init {
        purchases.onPurchased = { offerWindows.purchased(it) }
        entitlements.current.facts().keys.forEach { name ->
            runtime.facts.provide(name) { CampaignValue.fromJson(entitlements.current.facts()[name]) }
        }
    }

    public fun register(
        placement: String,
        signal: Map<String, CampaignValue> = emptyMap(),
        tappedAt: TimeMark? = null,
        feature: () -> Unit,
    ): Job = scope.launch {
        val resolved = resolve(placement, signal, tappedAt)
        if (resolved.featureCalled) withContext(callbacks) { feature() }
    }

    public suspend fun recommend(
        placement: String,
        signal: Map<String, CampaignValue> = emptyMap(),
        tappedAt: TimeMark? = null,
    ): PaywallOutcome = resolve(placement, signal, tappedAt).outcome

    public suspend fun open(
        placement: String,
        signal: Map<String, CampaignValue> = emptyMap(),
        tappedAt: TimeMark? = null,
    ): PaywallOpenOutcome = whileFree(PaywallOpenOutcome.Unavailable) { openWhileFree(placement, signal, tappedAt) }

    private suspend fun openWhileFree(placement: String, signal: Map<String, CampaignValue>, tappedAt: TimeMark?): PaywallOpenOutcome {
        var chosen = decideAndShow(placement, signal, tappedAt, minimalClosable = true)
        if (chosen.outcome == PaywallOutcome.Skipped && chosen.decision.shown == PaywallShown.NOTHING && !needsNoPaywall(placement)) {
            (forced(placement) ?: bundledChoice(placement))?.let { chosen = presentShown(placement, it, minimalClosable = true, chosen.alreadyPremium) }
        }
        if (chosen.nothingCouldBeShown) return PaywallOpenOutcome.Unavailable
        if (chosen.outcome != PaywallOutcome.Skipped) return PaywallOpenOutcome.of(chosen.outcome)
        if (needsNoPaywall(placement)) return PaywallOpenOutcome.Entitled(entitlements.current.source)
        val startedAt = clock.millis()
        val watcher = entitledWatcher(chosen.alreadyPremium)
        val kind = try {
            minimalKind(placement, watcher, minimalClosable = true) ?: return PaywallOpenOutcome.Unavailable
        } finally {
            watcher.cancel()
        }
        val input = PaywallGateInput(false, placementOf(placement).copy(fallbackGate = PaywallGate.PURCHASE), null, null, false, null, true)
        val result = PaywallShownResult(PaywallShownKind.SCREEN_FAILED, minimal = kind)
        val gate = PaywallRules.gate(input.copy(result = result))
        val outcome = outcomeOf(gate.outcome ?: PaywallOutcomeKind.CLOSED)
        resolved(placement, null, Resolved(outcome, gate.featureCalled, gate, chosen.alreadyPremium), startedAt)
        return PaywallOpenOutcome.of(outcome)
    }

    private suspend fun <T> whileFree(otherwise: T, show: suspend () -> T): T {
        if (!isPresenting.compareAndSet(false, true)) return otherwise
        try {
            return show()
        } finally {
            isPresenting.set(false)
        }
    }

    private fun needsNoPaywall(placement: String): Boolean = entitlements.current.isPremium && placement !in forEntitled

    public suspend fun prepare(placement: String) {
        if (needsNoPaywall(placement)) return
        val request = requestToOpen(placement) ?: return
        if (!request.screen.isInline) runtime.screens.hold(request)
    }

    private suspend fun requestToOpen(placement: String): RemoteScreenRequest? {
        val set = engine.set
        val peeked = runtime.peek(placement, null, runtime.known())?.choice
        val shown = when {
            peeked != null && set != null -> Shown(peeked, set)
            placementOf(placement).fallbackGate == PaywallGate.PURCHASE -> bundledChoice(placement)
            else -> forced(placement) ?: bundledChoice(placement)
        } ?: return null
        val flow = shown.choice.flow ?: return runtime.request(shown.choice, null, runtime.known(), shown.set)
        val step = ScreenFlowRules.step(flow, emptyMap(), offerWindows.states(), emptyList(), null).to?.let { flow.steps[it] } ?: return null
        val first = CampaignRules.screen(step.screen, shown.set, engine.campaignParams) ?: return null
        val offering = step.offer?.let(offerWindows::offer)?.offering ?: step.offering
        return runtime.request(shown.choice.copy(screen = first.screen, params = first.params), null, runtime.known(), shown.set, offering)
    }

    public suspend fun presentationResult(placement: String): PaywallPreview {
        val spec = placementOf(placement)
        val campaign = runtime.peek(placement, null, runtime.known())?.choice
        val bundled = if (campaign == null) bundledFile?.choice(placement, engine.campaignParams) else null
        val followUp = campaign != null && valuesOf(campaign).resolvedCloseButton == PaywallCloseButton.IF_FOLLOW_UP && followUpMatches(placement, campaign)
        val input = PaywallGateInput(
            entitlements.current.isPremium, spec, campaign?.let(::valuesOf), bundled?.let(::valuesOf), followUp, null, minimalClosable(placement),
        )
        val decision = PaywallRules.gate(input)
        val shownCampaign = if (decision.shown == PaywallShown.BUNDLED) bundled else campaign
        return PaywallPreview(decision.shown, shownCampaign?.campaign, decision.gate, decision.closeButtonShown)
    }

    public suspend fun reportClosed(close: CampaignPaywallClose) {
        val signal = engine.paywallClosed(close) ?: return
        if (close.placement in CampaignDeclineSignal.FOLLOW_UP_PLACEMENTS) return
        val followUp = decided(signal.placement, signal.props) ?: return
        val watcher = entitledWatcher(alreadyPremium = entitlements.current.isPremium)
        try {
            val run = followUpRun(signal.placement, followUp, over = false)
            run.await(watcher)
            run.dismiss()
        } finally {
            watcher.cancel()
        }
    }

    private enum class Counting { CAMPAIGN, CONTINUED, PRESENTED_ONLY, NOTHING }

    private class Shown(val choice: CampaignScreenChoice, val set: CampaignSet, val counting: Counting = Counting.CAMPAIGN)

    private class Timing(val registeredAtMs: Long, val sinceTapMs: Long, val decidedAtMs: Long) {
        val tappedAtMs: Long get() = registeredAtMs - sinceTapMs
    }

    private suspend fun forced(placement: String, campaign: String? = null): Shown? =
        engine.forcedScreen(placement, campaign)?.let { choice -> engine.set?.let { Shown(choice, it) } }

    private suspend fun bundledChoice(placement: String): Shown? {
        val file = bundledFile ?: return null
        val choice = file.choice(placement, engine.campaignParams) ?: return null
        presenter.seed(file.bundles)
        return Shown(choice, file.set, Counting.PRESENTED_ONLY)
    }

    private suspend fun decided(placement: String, signal: Map<String, CampaignValue>): Shown? =
        runtime.resolve(placement, null, runtime.known(), signal)?.let { resolved -> engine.set?.let { Shown(resolved.choice, it) } }

    private class Resolved(val outcome: PaywallOutcome, val featureCalled: Boolean, val decision: PaywallGateDecision, val alreadyPremium: Boolean) {
        val nothingCouldBeShown: Boolean get() = decision.shown == PaywallShown.MINIMAL && decision.outcome == null
    }

    private sealed interface Ended {
        data object Purchased : Ended
        data object Restored : Ended
        data class Closed(val closes: List<CampaignPaywallClose>) : Ended
        data object Failed : Ended
        data object Entitled : Ended
    }

    private fun minimalClosable(placement: String): Boolean = placement in closableMinimalPlacements

    private suspend fun entitledNow(): Boolean {
        val answer = entitlements.ready(EntitlementResolver.READY_TIMEOUT)
        if (answer != null) return answer.isPremium
        val store = runCatching { purchases.purchasing.storeEntitlement() }.getOrNull()
        val lasts = store != null && store.expiresAt?.let { it > clock.instant() } != false
        return lasts || entitlements.current.isPremium
    }

    private suspend fun resolve(placement: String, signal: Map<String, CampaignValue>, tappedAt: TimeMark?): Resolved {
        val refused = Resolved(PaywallOutcome.Skipped, false, PaywallRules.nothing(PaywallOutcomeKind.SKIPPED), false)
        return whileFree(refused) { decideAndShow(placement, signal, tappedAt, minimalClosable(placement)) }
    }

    private suspend fun decideAndShow(placement: String, signal: Map<String, CampaignValue>, tappedAt: TimeMark?, minimalClosable: Boolean): Resolved {
        val startedAt = clock.millis()
        val registeredAtMs = runtime.screens.clock.millis()
        val sinceTapMs = tappedAt?.elapsedNow()?.inWholeMilliseconds?.coerceAtLeast(0L) ?: 0L
        val spec = placementOf(placement)
        val entitled = entitledNow()
        val campaign = if (entitled && !spec.forEntitled) null else decided(placement, signal)
        val bundled = if (campaign == null && !(entitled && !spec.forEntitled) && spec.fallbackGate == PaywallGate.PURCHASE) bundledChoice(placement) else null
        val first = PaywallGateInput(entitled, spec, campaign?.choice?.let(::valuesOf), bundled?.choice?.let(::valuesOf), false, null, minimalClosable)
        val chosen = PaywallRules.shown(first)
        val content = campaign ?: bundled
        val resolved = if (chosen == null) {
            val decision = PaywallRules.gate(first)
            val outcome = if (decision.outcome == PaywallOutcomeKind.ENTITLED) PaywallOutcome.Entitled(entitlements.current.source) else PaywallOutcome.Skipped
            Resolved(outcome, decision.featureCalled, decision, entitled)
        } else {
            val (shown, values) = chosen
            val timing = Timing(registeredAtMs, sinceTapMs, runtime.screens.clock.millis())
            val followUp = values.resolvedCloseButton == PaywallCloseButton.IF_FOLLOW_UP && content != null && followUpMatches(placement, content.choice)
            val input = first.copy(followUp = followUp)
            val watcher = entitledWatcher(alreadyPremium = entitled)
            val result = try {
                when (shown) {
                    PaywallShown.MINIMAL -> PaywallShownResult(PaywallShownKind.SCREEN_FAILED, minimal = minimalKind(placement, watcher, minimalClosable))
                    else -> shownResult(placement, content!!, values, input, watcher, timing)
                }
            } finally {
                watcher.cancel()
            }
            val gate = PaywallRules.gate(input.copy(result = result))
            Resolved(outcomeOf(gate.outcome ?: PaywallOutcomeKind.CLOSED), gate.featureCalled, gate, entitled)
        }
        resolved(placement, content?.choice?.campaign, resolved, startedAt)
        return resolved
    }

    public suspend fun presentUnconditionally(placement: String, campaign: String? = null, step: String? = null): PaywallOutcome {
        val forced = forced(placement, campaign) ?: return PaywallOutcome.Skipped
        val shown = if (step == null) forced else Shown(startingAt(forced, step) ?: return PaywallOutcome.Skipped, forced.set, forced.counting)
        return presentAlone(placement, shown)
    }

    private fun startingAt(shown: Shown, step: String): CampaignScreenChoice? {
        val flow = shown.choice.flow ?: return null
        val screen = flow.steps[step]?.let { CampaignRules.screen(it.screen, shown.set, engine.campaignParams) } ?: return null
        return shown.choice.copy(screen = screen.screen, flow = flow.copy(start = step))
    }

    public suspend fun present(screen: String, placement: String = DEBUG_CAMPAIGN): PaywallOutcome {
        val set = campaignSet ?: return PaywallOutcome.Skipped
        val chosen = set.screens[screen] ?: return PaywallOutcome.Skipped
        return presentAlone(placement, Shown(CampaignScreenChoice(DEBUG_CAMPAIGN, chosen, set.version, placement), set, Counting.NOTHING))
    }

    private suspend fun presentAlone(placement: String, shown: Shown): PaywallOutcome =
        whileFree(PaywallOutcome.Skipped) { presentShown(placement, shown, minimalClosable(placement), entitlements.current.isPremium).outcome }

    private suspend fun presentShown(placement: String, shown: Shown, minimalClosable: Boolean, alreadyPremium: Boolean): Resolved {
        val startedAt = clock.millis()
        val values = valuesOf(shown.choice)
        val followUp = values.resolvedCloseButton == PaywallCloseButton.IF_FOLLOW_UP && followUpMatches(placement, shown.choice)
        val input = PaywallGateInput(false, placementOf(placement), values, null, followUp, null, minimalClosable)
        val watcher = entitledWatcher(alreadyPremium)
        val result = try {
            shownResult(placement, shown, values, input, watcher)
        } finally {
            watcher.cancel()
        }
        val gate = PaywallRules.gate(input.copy(result = result))
        val resolved = Resolved(outcomeOf(gate.outcome ?: PaywallOutcomeKind.CLOSED), gate.featureCalled, gate, alreadyPremium)
        resolved(placement, shown.choice.campaign, resolved, startedAt)
        return resolved
    }

    private fun resolved(placement: String, campaign: String?, resolved: Resolved, startedAt: Long) {
        val ms = maxOf(0L, clock.millis() - startedAt)
        val trace = PaywallTrace(
            placement, campaign, resolved.decision.shown, resolved.decision.gate, resolved.decision.closeButtonShown,
            resolved.outcome.kind, resolved.featureCalled, clock.instant(), ms,
        )
        tracesFlow.value = (tracesFlow.value + trace).takeLast(MAX_TRACES)
        record(RemoteScreenEvent("paywall_gate_resolved", buildJsonObject {
            put("placement", placement)
            put("campaign", campaign)
            put("outcome", resolved.outcome.kind.wire)
            put("feature_called", resolved.featureCalled)
            put("ms", ms)
        }))
    }

    private fun outcomeOf(kind: PaywallOutcomeKind): PaywallOutcome = when (kind) {
        PaywallOutcomeKind.ENTITLED -> PaywallOutcome.Entitled(entitlements.current.source)
        PaywallOutcomeKind.PURCHASED -> PaywallOutcome.Purchased(entitlements.current.productId)
        PaywallOutcomeKind.RESTORED -> PaywallOutcome.Restored
        PaywallOutcomeKind.CLOSED -> PaywallOutcome.Closed
        PaywallOutcomeKind.SKIPPED -> PaywallOutcome.Skipped
    }

    private suspend fun followUpMatches(placement: String, choice: CampaignScreenChoice): Boolean {
        val signal = CampaignPaywallClose(placement, CampaignPaywallOutcome.Declined, 0.0, choice.campaign, choice.screen.id).signal ?: return false
        return runtime.peek(signal.placement, null, runtime.known(), signal.props) != null
    }

    private fun followUpRun(placement: String, shown: Shown, over: Boolean): Run =
        Run(placement, shown, PaywallRules.closeShown(valuesOf(shown.choice).resolvedCloseButton, false), over)

    private suspend fun shownResult(
        placement: String,
        shown: Shown,
        values: CampaignPaywall,
        input: PaywallGateInput,
        watcher: Watcher,
        timing: Timing? = null,
    ): PaywallShownResult {
        val gate = values.resolvedGate
        val closable = PaywallRules.closeShown(values.resolvedCloseButton, input.followUp)
        val original = Run(placement, shown, closable, over = false, timing)
        while (true) {
            when (val ended = original.await(watcher)) {
                Ended.Purchased -> return PaywallShownResult(PaywallShownKind.PURCHASED).also { original.dismiss() }
                Ended.Restored -> return PaywallShownResult(PaywallShownKind.RESTORED).also { original.dismiss() }
                Ended.Entitled -> return PaywallShownResult(PaywallShownKind.ENTITLED_WHILE_SHOWN).also { original.dismiss() }
                Ended.Failed -> {
                    original.dismiss()
                    recordDeclines(original.takeCloses())
                    if (gate == PaywallGate.NONE) return PaywallShownResult(if (original.wasShown) PaywallShownKind.CLOSED else PaywallShownKind.SCREEN_FAILED)
                    return PaywallShownResult(PaywallShownKind.SCREEN_FAILED, minimal = minimalKind(placement, watcher, input.minimalClosable))
                }
                is Ended.Closed -> {
                    val signal = recordDeclines(ended.closes)
                    val followUp = signal?.takeIf { placement !in CampaignDeclineSignal.FOLLOW_UP_PLACEMENTS }
                        ?.let { decided(it.placement, it.props)?.let { next -> it to next } }
                    if (gate == PaywallGate.NONE || followUp == null) original.dismiss()
                    if (followUp == null) return PaywallShownResult(PaywallShownKind.CLOSED)
                    val (followSignal, followShown) = followUp
                    val over = gate == PaywallGate.PURCHASE
                    val follow = followUpRun(followSignal.placement, followShown, over)
                    val followEnded = follow.await(watcher)
                    follow.dismiss()
                    when (followEnded) {
                        Ended.Purchased -> {
                            original.dismiss()
                            return PaywallShownResult(PaywallShownKind.PURCHASED)
                        }
                        Ended.Restored -> {
                            original.dismiss()
                            return PaywallShownResult(PaywallShownKind.RESTORED)
                        }
                        Ended.Entitled -> {
                            original.dismiss()
                            return PaywallShownResult(PaywallShownKind.ENTITLED_WHILE_SHOWN)
                        }
                        else -> if (!over) return PaywallShownResult(PaywallShownKind.CLOSED, followUp = PaywallFollowUpResult.CLOSED)
                    }
                    if (original.leftWithThePerson) {
                        original.dismiss()
                        return PaywallShownResult(PaywallShownKind.CLOSED)
                    }
                    if (!original.backFrom(follow)) {
                        original.dismiss()
                        return PaywallShownResult(PaywallShownKind.SCREEN_FAILED, minimal = minimalKind(placement, watcher, input.minimalClosable))
                    }
                }
            }
        }
    }

    private suspend fun recordDeclines(closes: List<CampaignPaywallClose>): CampaignDeclineSignal? =
        closes.mapNotNull { engine.paywallClosed(it) }.lastOrNull()

    private inner class Watcher(val entitled: CompletableDeferred<Unit>, private val job: Job, private val alreadyPremium: Boolean) {
        val isEntitled: Boolean get() = !alreadyPremium && entitlements.current.isPremium && !purchases.busy

        fun cancel() = job.cancel()
    }

    private fun entitledWatcher(alreadyPremium: Boolean): Watcher {
        val entitled = CompletableDeferred<Unit>()
        val job = scope.launch {
            if (alreadyPremium) return@launch
            entitlements.updates.first { it.isPremium && !purchases.busy }
            entitled.complete(Unit)
        }
        return Watcher(entitled, job, alreadyPremium)
    }

    private suspend fun minimalKind(placement: String, watcher: Watcher, minimalClosable: Boolean): PaywallShownKind? {
        if (watcher.isEntitled) return PaywallShownKind.ENTITLED_WHILE_SHOWN
        val hasPlace = withTimeoutOrNull(MINIMAL_HOST_WAIT_MILLIS) { minimalFlow.subscriptionCount.first { it > 0 } } != null
        if (watcher.isEntitled) return PaywallShownKind.ENTITLED_WHILE_SHOWN
        if (!hasPlace) return null
        val done = CompletableDeferred<PaywallShownKind>()
        val shown = MinimalPaywallModel(placement, purchases.packages(), campaignSet?.legal ?: fallbackLegal, minimalClosable, purchases, done)
        minimalFlow.value = shown
        try {
            return select {
                done.onAwait { it }
                watcher.entitled.onAwait { PaywallShownKind.ENTITLED_WHILE_SHOWN }
            }
        } finally {
            minimalFlow.compareAndSet(shown, null)
        }
    }

    private inner class Run(
        private val placement: String,
        private val shown: Shown,
        private val closable: Boolean,
        private val over: Boolean,
        private var timing: Timing? = null,
    ) {
        private val choice = shown.choice
        private val flow = choice.flow
        private val screens = flow?.steps.orEmpty().mapNotNull { (id, step) ->
            CampaignRules.screen(step.screen, shown.set, engine.campaignParams)?.let { id to it }
        }.toMap()
        private val requests = mutableMapOf<String, RemoteScreenRequest>()
        private val showings = linkedMapOf<String, PaywallStepHandle>()
        private var single: PaywallStepHandle? = null
        private var stack: List<String> = emptyList()
        private var openedOffer: String? = null
        private val closes = mutableListOf<CampaignPaywallClose>()
        private val closedSteps = mutableSetOf<String>()
        private var started = false
        private var visit: CampaignRuntime.PaywallVisit? = null
        private var closedBy = RemoteScreenCloseHow.CLOSE_BUTTON

        private val opened = mutableListOf<PaywallStepHandle>()

        val leftWithThePerson: Boolean get() = opened.any { it.leftWithThePerson }
        val wasShown: Boolean get() = opened.any { it.wasShown }

        suspend fun await(watcher: Watcher): Ended {
            val ended = if (flow == null) awaitSingle(watcher) else awaitFlow(flow, watcher)
            if (leftWithThePerson && (ended == Ended.Failed || ended is Ended.Closed)) return Ended.Closed(emptyList())
            if (ended == Ended.Purchased || ended == Ended.Restored) closedBy = RemoteScreenCloseHow.PURCHASED
            return ended
        }

        private fun closed() {
            closedBy = visit?.closedBy ?: closedBy
        }

        private suspend fun request(
            choice: CampaignScreenChoice,
            stepId: String? = null,
            step: RemoteScreenFlowStep? = null,
            offering: String? = null,
            option: PurchaseOption? = null,
        ): RemoteScreenRequest? {
            val values = valuesOf(choice)
            val context = RemoteScreenPaywallContext(values.resolvedGate, values.resolvedCloseButton, closable, stepId, step, option, offer())
            return runtime.request(choice, null, runtime.known(), shown.set, offering)?.copy(paywall = context)
        }

        private suspend fun open(chosen: CampaignScreenChoice, request: RemoteScreenRequest, overTop: Boolean): PaywallStepHandle {
            if (shown.counting == Counting.CAMPAIGN && visit == null) visit = runtime.startVisit(choice)
            val now = runtime.screens.clock.millis()
            val at = timing ?: Timing(now, 0, now)
            timing = null
            return presenter.openStep(request, overTop) { presented ->
                if (shown.counting == Counting.NOTHING) return@openStep
                if (presented.render != RemoteScreenRender.FALLBACK) chosen.params.forEach(engine.campaignParams::expose)
                engine.screenPresented(chosen, CampaignScreenMapping.presented(presented, at.sinceTapMs, null, at.tappedAtMs, at.decidedAtMs))
            }.also { opened += it }
        }

        private suspend fun awaitSingle(watcher: Watcher): Ended {
            val showing = single ?: open(choice, request(choice) ?: return Ended.Failed, over).also { single = it }
            while (true) {
                val next = select<PaywallStepEnd?> {
                    showing.ends.onReceive { it }
                    watcher.entitled.onAwait { null }
                } ?: return Ended.Entitled
                when (next) {
                    PaywallStepEnd.Purchased -> return Ended.Purchased
                    PaywallStepEnd.Restored -> return Ended.Restored
                    is PaywallStepEnd.Closed -> {
                        closed()
                        return Ended.Closed(listOfNotNull(next.close))
                    }
                    PaywallStepEnd.Failed -> return Ended.Failed
                    is PaywallStepEnd.Next -> Unit
                    PaywallStepEnd.OpenOffer -> when (val ended = openOffer(watcher)) {
                        Ended.Purchased, Ended.Restored, Ended.Entitled -> return ended
                        else -> Unit
                    }
                }
            }
        }

        private suspend fun openOffer(watcher: Watcher): Ended? {
            val offerId = openedOffer ?: return null
            if (offerWindows.state(offerId) != OfferWindowState.OPEN) return null
            val offerShown = offerStep(offerId) ?: return null
            val banner = Run(placement, offerShown, closable = true, over = true)
            banner.via = VIA_BANNER
            val ended = banner.await(watcher)
            banner.dismiss()
            return ended
        }

        private fun offerStep(offerId: String): Shown? {
            for (campaign in shown.set.campaigns) {
                val step = campaign.screen?.flow?.step(offerId) ?: continue
                val choice = CampaignRules.screenChoice(campaign, placement, shown.set, engine.campaignParams) ?: continue
                return startingAt(Shown(choice, shown.set), step)?.let { Shown(it, shown.set, Counting.CONTINUED) }
            }
            return null
        }

        var via: String? = null

        private fun offer(): RemoteScreenOffer? = openedOffer?.let(offerWindows::screenOffer)

        suspend fun backFrom(follow: Run): Boolean {
            val offerId = follow.openedOffer ?: follow.stepsOffer()
            if (offerId != null && offerWindows.state(offerId) == OfferWindowState.OPEN) openedOffer = offerId
            if (flow != null) {
                started = false
                return true
            }
            val showing = single ?: return false
            val banner = if (openedOffer == null) null else RemoteScreenFlowStep(offerBanner = true)
            return presenter.reopenStep(showing, request(choice, step = banner) ?: return false)
        }

        private fun stepsOffer(): String? = flow?.steps?.values?.firstNotNullOfOrNull { it.offer }?.takeIf { offerWindows.window(it) != null }

        suspend fun dismiss() {
            closeSteps()
            if (shown.counting == Counting.CONTINUED && closedBy == RemoteScreenCloseHow.PURCHASED) engine.screenFinished(choice, closedBy)
            val ending = visit ?: return
            visit = null
            runtime.endVisit(ending, closedBy.takeUnless { leftWithThePerson })
        }

        private suspend fun closeSteps() {
            single?.let { presenter.closeStep(it) }
            showings.keys.toList().asReversed().forEach { closeStep(it) }
            stack = emptyList()
        }

        private suspend fun closeStep(id: String) {
            val close = showings.remove(id)?.let { presenter.closeStep(it) }
            if (!closedSteps.remove(id) && close != null) closes += close
        }

        fun takeCloses(): List<CampaignPaywallClose> = closes.toList().also { closes.clear() }

        private suspend fun awaitFlow(flow: ScreenFlow, watcher: Watcher): Ended {
            val kinds = screens.mapNotNull { (id, chosen) -> RemoteScreenKind.of(chosen.screen.kind)?.let { id to it } }.toMap()
            var input: ScreenFlowInput? = null
            var from: String? = null
            if (started) return Ended.Closed(takeCloses())
            started = true
            while (true) {
                val move = ScreenFlowRules.step(flow, kinds, offerWindows.states(), stack, input)
                if (move.error != null) {
                    input = awaitStep(watcher) ?: return Ended.Entitled
                    continue
                }
                when (move.presentation) {
                    ScreenFlowPresentation.CLOSE -> {
                        closeSteps()
                        return when {
                            move.outcome == ScreenFlowCampaignResult.PURCHASED && input == ScreenFlowInput.Sdk(ScreenFlowResult.RESTORED) -> Ended.Restored
                            move.outcome == ScreenFlowCampaignResult.PURCHASED -> Ended.Purchased
                            input == ScreenFlowInput.Sdk(ScreenFlowResult.FAILED) && stack.isEmpty() -> Ended.Failed
                            else -> Ended.Closed(takeCloses())
                        }
                    }
                    ScreenFlowPresentation.POP -> {
                        val keep = move.stack.toSet()
                        showings.keys.filter { it !in keep }.forEach { closeStep(it) }
                        stack = move.stack
                        val back = move.to
                        showings[back]?.let { if (!presenter.reopenStep(it, requests.getValue(back!!))) return Ended.Failed }
                        closedSteps -= back.orEmpty()
                    }
                    ScreenFlowPresentation.OVERLAY, ScreenFlowPresentation.REPLACE -> {
                        val to = move.to!!
                        if (move.presentation == ScreenFlowPresentation.REPLACE) {
                            showings.keys.toList().asReversed().forEach { closeStep(it) }
                        }
                        val shown = showStep(flow, to, from, input, overTop = move.presentation == ScreenFlowPresentation.OVERLAY || over)
                        if (shown == null) {
                            input = ScreenFlowInput.Sdk(ScreenFlowResult.FAILED)
                            stack = move.stack.dropLast(1)
                            if (stack.isEmpty()) {
                                closeSteps()
                                return Ended.Failed
                            }
                            continue
                        }
                        showings[to] = shown
                        stack = move.stack
                    }
                    null -> return Ended.Closed(takeCloses())
                }
                from = stack.lastOrNull()
                input = awaitStep(watcher) ?: return Ended.Entitled
                if (showings[from]?.leftWithThePerson == true) return Ended.Closed(emptyList())
            }
        }

        private suspend fun showStep(flow: ScreenFlow, id: String, from: String?, input: ScreenFlowInput?, overTop: Boolean): PaywallStepHandle? {
            val step = flow.steps[id] ?: return null
            val chosen = screens[id] ?: return null
            val screen = chosen.screen
            val offer = step.offer?.let(offerWindows::offer)
            if (offer != null) {
                val existed = offerWindows.window(offer.id) != null
                offerWindows.open(offer.id)?.let { window ->
                    openedOffer = offer.id
                    if (!existed) record(RemoteScreenEvent("offer_window_started", buildJsonObject {
                        put("offer", offer.id)
                        put("ends_at", window.endsAt.toEpochMilli())
                        put("campaign", choice.campaign)
                        put("flow_step", id)
                    }))
                }
            }
            val stepChoice = choice.copy(screen = screen, params = chosen.params)
            val request = request(
                stepChoice,
                stepId = id,
                step = RemoteScreenFlowStep(next = step.next.keys, offerBanner = false),
                offering = offer?.offering ?: step.offering,
                option = offer?.storeOfferAndroid?.let { PurchaseOption.PlayOffer(it) },
            ) ?: return null
            val showing = open(stepChoice, request, overTop)
            if (!showing.isOpen) return null
            requests[id] = request
            record(RemoteScreenEvent("paywall_step_shown", buildJsonObject {
                put("campaign", choice.campaign)
                put("placement", placement)
                put("flow_step", id)
                put("screen", screen.id)
                put("from_step", from)
                put("via", via ?: when (input) {
                    null -> null
                    is ScreenFlowInput.Bridge -> input.name
                    is ScreenFlowInput.Sdk -> input.result.wire
                })
            }))
            return showing
        }

        private suspend fun awaitStep(watcher: Watcher): ScreenFlowInput? {
            val top = stack.lastOrNull() ?: return ScreenFlowInput.Sdk(ScreenFlowResult.CLOSE)
            val showing = showings[top] ?: return ScreenFlowInput.Sdk(ScreenFlowResult.FAILED)
            val offer = flow?.steps?.get(top)?.offer
            val endsIn = offer?.let(offerWindows::window)?.takeIf { it.state == OfferWindowState.OPEN }
                ?.let { Duration.between(clock.instant(), it.endsAt).toMillis().coerceAtLeast(0L) }
            while (true) {
                val next: Any? = select {
                    showing.ends.onReceive { it }
                    watcher.entitled.onAwait { null }
                    if (endsIn != null) onTimeout(endsIn) { Expired }
                }
                when (next) {
                    null -> {
                        closeSteps()
                        return null
                    }
                    Expired -> return ScreenFlowInput.Sdk(ScreenFlowResult.EXPIRED)
                    PaywallStepEnd.Purchased -> return ScreenFlowInput.Sdk(ScreenFlowResult.PURCHASED)
                    PaywallStepEnd.Restored -> return ScreenFlowInput.Sdk(ScreenFlowResult.RESTORED)
                    is PaywallStepEnd.Closed -> {
                        closed()
                        next.close?.let { closes += it }
                        closedSteps += top
                        return ScreenFlowInput.Sdk(ScreenFlowResult.CLOSE)
                    }
                    PaywallStepEnd.Failed -> return ScreenFlowInput.Sdk(ScreenFlowResult.FAILED)
                    is PaywallStepEnd.Next -> {
                        closedBy = RemoteScreenCloseHow.ACTION
                        return ScreenFlowInput.Bridge(next.name)
                    }
                    else -> Unit
                }
            }
        }
    }

    private object Expired

    public companion object {
        public const val VIA_BANNER: String = "banner"
        public const val MAX_TRACES: Int = 50
        private const val MINIMAL_HOST_WAIT_MILLIS: Long = 1_000

        public const val DEBUG_CAMPAIGN: String = "_set"

        internal fun valuesOf(choice: CampaignScreenChoice): CampaignPaywall = choice.paywall ?: CampaignPaywall()
    }
}
