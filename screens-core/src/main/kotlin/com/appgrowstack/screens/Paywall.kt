package com.appgrowstack.screens

import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.EntitlementSource
import com.appgrowstack.purchases.PurchaseOption
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.RestoreOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Clock
import java.time.Duration
import java.time.Instant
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

public data class PaywallLegal(val terms: String, val privacy: String)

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

public class MinimalPaywall internal constructor(
    public val placement: String,
    public val products: List<ScreenProduct>,
    public val legal: PaywallLegal?,
    public val closable: Boolean,
    private val purchases: ScreenPurchases,
    internal val done: CompletableDeferred<PaywallShownKind>,
) {
    private val busyFlow = MutableStateFlow(false)

    @Volatile
    private var purchasing = false

    public val busy: StateFlow<Boolean> = busyFlow.asStateFlow()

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

public fun interface PaywallBundled {
    public suspend fun decision(placement: String): ScreenDecision.Show?
}

public class Paywall(
    public val screens: RemoteScreens,
    public val entitlements: EntitlementResolver,
    public val offerWindows: OfferWindows = OfferWindows(),
    private val placements: (String) -> PaywallPlacement = { PaywallPlacement(it) },
    private val legal: () -> PaywallLegal? = { null },
    private val bundled: PaywallBundled? = null,
    private val offerStep: suspend (offerId: String) -> ScreenDecision.Show? = { null },
    private val unconditional: suspend (placement: String) -> ScreenDecision.Show? = { null },
    private val facts: suspend () -> Map<String, JsonPrimitive> = { emptyMap() },
    private val record: (ScreenEvent) -> Unit = {},
    private val clock: Clock = screens.clock,
    private val callbacks: CoroutineContext = Dispatchers.Main,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    @Volatile
    public var closableMinimalPlacements: Set<String> = emptySet()

    private val minimalFlow = MutableStateFlow<MinimalPaywall?>(null)

    public val minimal: StateFlow<MinimalPaywall?> = minimalFlow.asStateFlow()

    private val tracesFlow = MutableStateFlow<List<PaywallTrace>>(emptyList())

    public val traces: StateFlow<List<PaywallTrace>> = tracesFlow.asStateFlow()

    init {
        screens.purchases.onPurchased = { offerWindows.purchased(it) }
    }

    public fun register(
        placement: String,
        signal: Map<String, JsonPrimitive> = emptyMap(),
        tappedAt: TimeMark? = null,
        feature: () -> Unit,
    ): Job = scope.launch {
        val resolved = resolve(placement, signal, tappedAt)
        if (resolved.featureCalled) withContext(callbacks) { feature() }
    }

    public suspend fun recommend(
        placement: String,
        signal: Map<String, JsonPrimitive> = emptyMap(),
        tappedAt: TimeMark? = null,
    ): PaywallOutcome = resolve(placement, signal, tappedAt).outcome

    public suspend fun open(
        placement: String,
        signal: Map<String, JsonPrimitive> = emptyMap(),
        tappedAt: TimeMark? = null,
    ): PaywallOpenOutcome {
        val chosen = resolve(placement, signal, tappedAt).outcome
        if (chosen != PaywallOutcome.Skipped) return PaywallOpenOutcome.of(chosen)
        val decision = unconditional(placement) ?: bundled?.decision(placement)
        if (decision != null) return PaywallOpenOutcome.of(presentUnconditionally(placement, decision))
        val startedAt = clock.millis()
        val kind = minimalKind(placement, closable = true)
        val input = PaywallGateInput(false, placements(placement).copy(fallbackGate = PaywallGate.PURCHASE), null, null, false, null, true)
        val result = PaywallShownResult(PaywallShownKind.SCREEN_FAILED, minimal = kind)
        val gate = PaywallRules.gate(input.copy(result = result))
        val outcome = outcomeOf(gate.outcome ?: PaywallOutcomeKind.CLOSED)
        resolved(placement, null, Resolved(outcome, gate.featureCalled, gate), startedAt)
        return PaywallOpenOutcome.of(outcome)
    }

    public suspend fun presentationResult(placement: String): PaywallPreview {
        val spec = placements(placement)
        val campaign = screens.peekDecision(placement)
        val input = PaywallGateInput(entitlements.current.isPremium, spec, campaign?.let(::valuesOf), bundled?.decision(placement)?.let(::valuesOf), false, null, minimalClosable(placement))
        val decision = PaywallRules.gate(input)
        return PaywallPreview(decision.shown, campaign?.campaign, decision.gate, decision.closeButtonShown)
    }

    public fun reportClosed(close: ScreenPaywallClose) {
        screens.paywallClosed(close)
    }

    private class Resolved(val outcome: PaywallOutcome, val featureCalled: Boolean, val decision: PaywallGateDecision)

    private sealed interface Ended {
        data object Purchased : Ended
        data object Restored : Ended
        data class Closed(val close: ScreenPaywallClose?) : Ended
        data object Failed : Ended
        data object Entitled : Ended
    }

    private fun minimalClosable(placement: String): Boolean = placement in closableMinimalPlacements

    private suspend fun entitledNow(): Boolean {
        val answer = entitlements.ready(EntitlementResolver.READY_TIMEOUT)
        if (answer != null) return answer.isPremium
        return runCatching { screens.purchases.purchasing.storeEntitlement() }.getOrNull() != null
    }

    private suspend fun resolve(placement: String, signal: Map<String, JsonPrimitive>, tappedAt: TimeMark?): Resolved {
        val startedAt = clock.millis() - (tappedAt?.elapsedNow()?.inWholeMilliseconds?.coerceAtLeast(0L) ?: 0L)
        val spec = placements(placement)
        val entitled = entitledNow()
        val campaign = if (entitled && !spec.forEntitled) null else screens.decision(placement, signal)
        val bundledDecision = if (campaign == null && !entitled && spec.fallbackGate == PaywallGate.PURCHASE) bundled?.decision(placement) else null
        val first = PaywallGateInput(entitled, spec, campaign?.let(::valuesOf), bundledDecision?.let(::valuesOf), false, null, minimalClosable(placement))
        val chosen = PaywallRules.shown(first)
        val resolved = if (chosen == null) {
            val decision = PaywallRules.gate(first)
            val outcome = if (decision.outcome == PaywallOutcomeKind.ENTITLED) PaywallOutcome.Entitled(entitlements.current.source) else PaywallOutcome.Skipped
            Resolved(outcome, decision.featureCalled, decision)
        } else {
            val (shown, values) = chosen
            val decision = campaign ?: bundledDecision
            val followUp = values.resolvedCloseButton == PaywallCloseButton.IF_FOLLOW_UP && decision != null && followUpMatches(placement, decision)
            val input = first.copy(followUp = followUp)
            val result = when (shown) {
                PaywallShown.MINIMAL -> PaywallShownResult(PaywallShownKind.SCREEN_FAILED, minimal = minimalKind(placement))
                else -> shownResult(placement, decision!!, values, input)
            }
            val gate = PaywallRules.gate(input.copy(result = result))
            Resolved(outcomeOf(gate.outcome ?: PaywallOutcomeKind.CLOSED), gate.featureCalled, gate)
        }
        resolved(placement, campaign?.campaign, resolved, startedAt)
        return resolved
    }

    public suspend fun presentUnconditionally(placement: String, decision: ScreenDecision.Show): PaywallOutcome {
        val startedAt = clock.millis()
        val values = valuesOf(decision)
        val followUp = values.resolvedCloseButton == PaywallCloseButton.IF_FOLLOW_UP && followUpMatches(placement, decision)
        val input = PaywallGateInput(false, placements(placement), values, null, followUp, null, minimalClosable(placement))
        val result = shownResult(placement, decision, values, input)
        val gate = PaywallRules.gate(input.copy(result = result))
        val resolved = Resolved(outcomeOf(gate.outcome ?: PaywallOutcomeKind.CLOSED), gate.featureCalled, gate)
        resolved(placement, decision.campaign, resolved, startedAt)
        return resolved.outcome
    }

    private fun resolved(placement: String, campaign: String?, resolved: Resolved, startedAt: Long) {
        val ms = maxOf(0L, clock.millis() - startedAt)
        val trace = PaywallTrace(
            placement, campaign, resolved.decision.shown, resolved.decision.gate, resolved.decision.closeButtonShown,
            resolved.outcome.kind, resolved.featureCalled, clock.instant(), ms,
        )
        tracesFlow.value = (tracesFlow.value + trace).takeLast(MAX_TRACES)
        record(ScreenEvent("paywall_gate_resolved", buildJsonObject {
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

    private suspend fun followUpMatches(placement: String, decision: ScreenDecision.Show): Boolean {
        val signal = ScreenPaywallClose(placement, ScreenPaywallOutcome.Declined, 0.0, decision.campaign, decision.screen.id).signal ?: return false
        return screens.peekDecision(signal.placement, signal.props) != null
    }

    private suspend fun shownResult(placement: String, decision: ScreenDecision.Show, values: PaywallValues, input: PaywallGateInput): PaywallShownResult {
        val gate = values.resolvedGate
        val closable = PaywallRules.closeShown(values.resolvedCloseButton, input.followUp)
        val watcher = entitledWatcher()
        try {
            val original = Run(placement, decision, closable, over = false)
            while (true) {
                when (val ended = original.await(watcher)) {
                    Ended.Purchased -> return PaywallShownResult(PaywallShownKind.PURCHASED).also { original.dismiss() }
                    Ended.Restored -> return PaywallShownResult(PaywallShownKind.RESTORED).also { original.dismiss() }
                    Ended.Entitled -> return PaywallShownResult(PaywallShownKind.ENTITLED_WHILE_SHOWN).also { original.dismiss() }
                    Ended.Failed -> {
                        original.dismiss()
                        if (gate == PaywallGate.NONE) return PaywallShownResult(PaywallShownKind.SCREEN_FAILED)
                        return PaywallShownResult(PaywallShownKind.SCREEN_FAILED, minimal = minimalKind(placement, watcher))
                    }
                    is Ended.Closed -> {
                        val signal = ended.close?.let { screens.declined(it) }
                        val followUp = signal?.takeIf { placement !in ScreenDeclineSignal.FOLLOW_UP_PLACEMENTS }
                            ?.let { screens.decision(it.placement, it.props)?.let { d -> it to d } }
                        if (gate == PaywallGate.NONE || followUp == null) original.dismiss()
                        if (followUp == null) return PaywallShownResult(PaywallShownKind.CLOSED)
                        val (followSignal, followDecision) = followUp
                        val over = gate == PaywallGate.PURCHASE
                        val follow = Run(followSignal.placement, followDecision, PaywallRules.closeShown(valuesOf(followDecision).resolvedCloseButton, false), over)
                        val followEnded = follow.await(watcher)
                        follow.dismiss()
                        when (followEnded) {
                            Ended.Purchased, Ended.Restored -> {
                                original.dismiss()
                                return PaywallShownResult(PaywallShownKind.CLOSED, followUp = PaywallFollowUpResult.PURCHASED)
                            }
                            Ended.Entitled -> {
                                original.dismiss()
                                return PaywallShownResult(PaywallShownKind.ENTITLED_WHILE_SHOWN)
                            }
                            else -> if (!over) return PaywallShownResult(PaywallShownKind.CLOSED, followUp = PaywallFollowUpResult.CLOSED)
                        }
                        if (!original.backFrom(follow)) {
                            original.dismiss()
                            return PaywallShownResult(PaywallShownKind.SCREEN_FAILED, minimal = minimalKind(placement, watcher))
                        }
                    }
                }
            }
        } finally {
            watcher.cancel()
        }
    }

    private class Watcher(val entitled: CompletableDeferred<Unit>, val job: Job) {
        fun cancel() = job.cancel()
    }

    private fun entitledWatcher(): Watcher {
        val entitled = CompletableDeferred<Unit>()
        val job = scope.launch {
            if (entitlements.current.isPremium) return@launch
            entitlements.updates.first { it.isPremium && !screens.purchases.busy }
            entitled.complete(Unit)
        }
        return Watcher(entitled, job)
    }

    private suspend fun minimalKind(placement: String, given: Watcher? = null, closable: Boolean = minimalClosable(placement)): PaywallShownKind {
        val watcher = given ?: entitledWatcher()
        val done = CompletableDeferred<PaywallShownKind>()
        val shown = MinimalPaywall(placement, screens.purchases.products(null), legal(), closable, screens.purchases, done)
        minimalFlow.value = shown
        try {
            return select {
                done.onAwait { it }
                watcher.entitled.onAwait { PaywallShownKind.ENTITLED_WHILE_SHOWN }
            }
        } finally {
            minimalFlow.compareAndSet(shown, null)
            if (given == null) watcher.cancel()
        }
    }

    private inner class Run(
        private val placement: String,
        private val decision: ScreenDecision.Show,
        private val closable: Boolean,
        private val over: Boolean,
    ) {
        private val flow = decision.flow
        private val showings = linkedMapOf<String, ScreenShowing>()
        private var single: ScreenShowing? = null
        private var stack: List<String> = emptyList()
        private var openedOffer: String? = null
        private var lastClose: ScreenPaywallClose? = null
        private var started = false

        suspend fun await(watcher: Watcher): Ended = if (flow == null) awaitSingle(watcher) else awaitFlow(flow, watcher)

        private suspend fun appFacts(): Map<String, JsonPrimitive> = runCatching { facts() }.getOrDefault(emptyMap())

        private suspend fun awaitSingle(watcher: Watcher): Ended {
            val showing = single ?: screens.show(placement, decision, appFacts(), offer(), closable = closable, over = over).also { single = it }
            while (true) {
                val next = select<ScreenShowResult?> {
                    showing.results.onReceive { it }
                    watcher.entitled.onAwait { null }
                } ?: return Ended.Entitled
                when (next) {
                    ScreenShowResult.Purchased -> return Ended.Purchased
                    ScreenShowResult.Restored -> return Ended.Restored
                    is ScreenShowResult.Closed -> return Ended.Closed(next.close)
                    is ScreenShowResult.Failed -> return Ended.Failed
                    is ScreenShowResult.Next -> Unit
                    ScreenShowResult.OpenOffer -> when (val ended = openOffer(watcher)) {
                        Ended.Purchased, Ended.Restored, Ended.Entitled -> return ended
                        else -> Unit
                    }
                }
            }
        }

        private suspend fun openOffer(watcher: Watcher): Ended? {
            val offerId = openedOffer ?: return null
            if (offerWindows.state(offerId) != OfferWindowState.OPEN) return null
            val stepDecision = offerStep(offerId) ?: return null
            val banner = Run(placement, stepDecision, closable = true, over = true)
            banner.via = VIA_BANNER
            val ended = banner.await(watcher)
            banner.dismiss()
            return ended
        }

        var via: String? = null

        private fun offer(): ScreenOffer? = openedOffer?.let(offerWindows::screenOffer)

        suspend fun backFrom(follow: Run): Boolean {
            val offerId = follow.openedOffer ?: follow.stepsOffer()
            if (offerId != null && offerWindows.state(offerId) == OfferWindowState.OPEN) openedOffer = offerId
            if (flow != null) {
                started = false
                return true
            }
            val showing = single ?: return false
            val presentation = showing.presentation ?: return false
            if (openedOffer != null) {
                presentation.run.session.flowStep = (presentation.run.session.flowStep ?: ScreenFlowStep()).copy(offerBanner = true)
            }
            if (!screens.reopen(showing)) return false
            presentation.run.update(presentation.run.plan.facts, presentation.run.plan.products.await(), offer())
            return true
        }

        private fun stepsOffer(): String? = flow?.steps?.values?.firstNotNullOfOrNull { it.offer }?.takeIf { offerWindows.window(it) != null }

        fun dismiss() {
            single?.let(screens::dismiss)
            showings.values.forEach(screens::dismiss)
            showings.clear()
            stack = emptyList()
        }

        private suspend fun awaitFlow(flow: ScreenFlow, watcher: Watcher): Ended {
            val kinds = decision.flowScreens.mapValues { it.value.kind }
            var input: ScreenFlowInput? = null
            var from: String? = null
            if (started) return Ended.Closed(lastClose)
            started = true
            while (true) {
                val move = ScreenFlowRules.step(flow, kinds, offerWindows.states(), stack, input)
                if (move.error != null) {
                    input = awaitStep(watcher) ?: return Ended.Entitled
                    continue
                }
                when (move.presentation) {
                    ScreenFlowPresentation.CLOSE -> {
                        dismiss()
                        return when {
                            move.outcome == ScreenFlowOutcome.PURCHASED && input == ScreenFlowInput.Sdk(ScreenFlowResult.RESTORED) -> Ended.Restored
                            move.outcome == ScreenFlowOutcome.PURCHASED -> Ended.Purchased
                            input == ScreenFlowInput.Sdk(ScreenFlowResult.FAILED) && stack.isEmpty() -> Ended.Failed
                            else -> Ended.Closed(lastClose)
                        }
                    }
                    ScreenFlowPresentation.POP -> {
                        val keep = move.stack.toSet()
                        showings.keys.filter { it !in keep }.forEach { id -> showings.remove(id)?.let(screens::dismiss) }
                        stack = move.stack
                        showings[move.to]?.let { if (!screens.reopen(it)) return Ended.Failed }
                    }
                    ScreenFlowPresentation.OVERLAY, ScreenFlowPresentation.REPLACE -> {
                        val to = move.to!!
                        if (move.presentation == ScreenFlowPresentation.REPLACE) {
                            showings.values.forEach(screens::dismiss)
                            showings.clear()
                        }
                        val shown = showStep(flow, to, from, input, overTop = move.presentation == ScreenFlowPresentation.OVERLAY || over)
                        if (shown == null) {
                            input = ScreenFlowInput.Sdk(ScreenFlowResult.FAILED)
                            stack = move.stack.dropLast(1)
                            if (stack.isEmpty()) {
                                dismiss()
                                return Ended.Failed
                            }
                            continue
                        }
                        showings[to] = shown
                        stack = move.stack
                    }
                    null -> return Ended.Closed(lastClose)
                }
                from = stack.lastOrNull()
                input = awaitStep(watcher) ?: return Ended.Entitled
            }
        }

        private suspend fun showStep(flow: ScreenFlow, id: String, from: String?, input: ScreenFlowInput?, overTop: Boolean): ScreenShowing? {
            val step = flow.steps[id] ?: return null
            val screen = decision.flowScreens[id] ?: return null
            val offer = step.offer?.let(offerWindows::offer)
            if (offer != null) {
                val existed = offerWindows.window(offer.id) != null
                offerWindows.open(offer.id)?.let { window ->
                    openedOffer = offer.id
                    if (!existed) record(ScreenEvent("offer_window_started", buildJsonObject {
                        put("offer", offer.id)
                        put("ends_at", window.endsAt.toString())
                        put("campaign", decision.campaign)
                        put("flow_step", id)
                    }))
                }
            }
            val stepDecision = decision.copy(
                screen = screen,
                offering = offer?.offering ?: step.offering ?: decision.offering,
                option = offer?.storeOfferAndroid?.let { PurchaseOption.PlayOffer(it) },
                flowStep = ScreenFlowStep(next = step.next.keys, offerBanner = false),
            )
            val showing = screens.show(placement, stepDecision, appFacts(), offer(), closable = closable, over = overTop)
            if (showing.presentation == null) return null
            record(ScreenEvent("paywall_step_shown", buildJsonObject {
                put("campaign", decision.campaign)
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
            val offer = decision.flow?.steps?.get(top)?.offer
            val endsIn = offer?.let(offerWindows::window)?.takeIf { it.state == OfferWindowState.OPEN }
                ?.let { Duration.between(clock.instant(), it.endsAt).toMillis().coerceAtLeast(0L) }
            while (true) {
                val next: Any? = select {
                    showing.results.onReceive { it }
                    watcher.entitled.onAwait { null }
                    if (endsIn != null) onTimeout(endsIn) { Expired }
                }
                when (next) {
                    null -> {
                        dismiss()
                        return null
                    }
                    Expired -> return ScreenFlowInput.Sdk(ScreenFlowResult.EXPIRED)
                    ScreenShowResult.Purchased -> return ScreenFlowInput.Sdk(ScreenFlowResult.PURCHASED)
                    ScreenShowResult.Restored -> return ScreenFlowInput.Sdk(ScreenFlowResult.RESTORED)
                    is ScreenShowResult.Closed -> {
                        lastClose = next.close ?: lastClose
                        return ScreenFlowInput.Sdk(ScreenFlowResult.CLOSE)
                    }
                    is ScreenShowResult.Failed -> return ScreenFlowInput.Sdk(ScreenFlowResult.FAILED)
                    is ScreenShowResult.Next -> return ScreenFlowInput.Bridge(next.name)
                    else -> Unit
                }
            }
        }
    }

    private object Expired

    public companion object {
        public const val VIA_BANNER: String = "banner"
        public const val MAX_TRACES: Int = 50

        public fun valuesOf(decision: ScreenDecision.Show): PaywallValues = decision.paywall ?: PaywallValues()
    }
}
