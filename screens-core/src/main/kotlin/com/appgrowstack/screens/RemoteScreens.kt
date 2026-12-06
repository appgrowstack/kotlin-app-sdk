package com.appgrowstack.screens

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

public data class ScreenPlan(
    val placement: ScreenPlacement,
    val decision: ScreenDecision.Show,
    val screen: ScreenBundleRef,
    val file: File,
    val products: Deferred<List<ScreenProduct>>,
    val facts: Map<String, JsonPrimitive>,
    val registeredAtMs: Long,
    val preparedAtMs: Long = registeredAtMs,
    val tried: Set<String> = emptySet(),
    val source: String = placement.name,
)

public sealed interface ScreenOpen {
    public data class Ready(val plan: ScreenPlan) : ScreenOpen
    public data object Skipped : ScreenOpen
}

public class ScreenPresentation internal constructor(
    public val plan: ScreenPlan,
    internal val onResult: (ScreenResult) -> Unit,
) {
    internal val finished = AtomicBoolean(false)
}

public class RemoteScreens(
    private val decider: ScreenDecider,
    placements: List<ScreenPlacement>,
    public val bundles: ScreenBundleStore,
    private val store: ScreenStore,
    private val record: (ScreenEvent) -> Unit,
    private val lang: () -> String,
    private val region: () -> String? = { null },
    private val actions: Map<String, ScreenAction> = emptyMap(),
    private val urlHosts: Set<String> = emptySet(),
    public val onAction: suspend (name: String, args: JsonObject) -> Unit = { _, _ -> },
    public val clock: Clock = Clock.systemUTC(),
    paywallCount: (() -> Int)? = null,
    private val callbacks: CoroutineContext = Dispatchers.Main,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    public val placements: Map<String, ScreenPlacement> = placements.associateBy { it.name }
    private val paywallNth: () -> Int = paywallCount ?: AtomicInteger().let { shown -> { shown.incrementAndGet() } }
    private val presentingFlow = MutableStateFlow<ScreenPresentation?>(null)

    public val presenting: StateFlow<ScreenPresentation?> = presentingFlow.asStateFlow()

    public fun register(
        placement: String,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = placement,
        onResult: (ScreenResult) -> Unit = {},
    ) {
        val registeredAt = clock.millis()
        scope.launch {
            val open = if (presentingFlow.value != null) ScreenOpen.Skipped else open(placement, facts, source, registeredAt)
            when (open) {
                ScreenOpen.Skipped -> deliver(onResult, ScreenResult.SKIPPED)
                is ScreenOpen.Ready -> {
                    val presentation = ScreenPresentation(open.plan, onResult)
                    if (!presentingFlow.compareAndSet(null, presentation)) deliver(onResult, ScreenResult.SKIPPED)
                }
            }
        }
    }

    public suspend fun open(
        placement: String,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = placement,
        registeredAtMs: Long = clock.millis(),
    ): ScreenOpen {
        val spec = placements[placement] ?: return ScreenOpen.Skipped
        val decision = decider.decide(placement) as? ScreenDecision.Show ?: return ScreenOpen.Skipped
        if (decision.screen.kind.isInline != spec.inline || decision.screen.kind !in spec.kinds) return ScreenOpen.Skipped
        val products = if (decision.screen.kind.isInline) CompletableDeferred(emptyList()) else scope.async { runCatching { store.products(decision.offering) }.getOrDefault(emptyList()) }
        val allowed = facts.filterKeys { it in spec.facts }
        return resolve(spec, source, decision, decision.screen, products, allowed, registeredAtMs, emptySet())
    }

    public suspend fun fallback(plan: ScreenPlan): ScreenOpen {
        val next = plan.decision.screens[plan.screen.fallback] ?: return ScreenOpen.Skipped
        return resolve(plan.placement, plan.source, plan.decision, next, plan.products, plan.facts, plan.registeredAtMs, plan.tried + plan.screen.id)
    }

    public suspend fun load(first: ScreenPlan, surface: (ScreenPlan) -> ScreenSurface): ScreenRun? {
        var plan = first
        while (true) {
            val run = ScreenRun(this, session(plan), surface(plan), scope, ScreenTimings(plan.registeredAtMs, preparedAtMs = plan.preparedAtMs))
            if (run.load()) return run
            run.surface.destroy()
            plan = when (val next = fallback(plan)) {
                is ScreenOpen.Ready -> next.plan
                ScreenOpen.Skipped -> return null
            }
        }
    }

    private suspend fun resolve(
        spec: ScreenPlacement,
        source: String,
        decision: ScreenDecision.Show,
        first: ScreenBundleRef,
        products: Deferred<List<ScreenProduct>>,
        facts: Map<String, JsonPrimitive>,
        registeredAtMs: Long,
        triedBefore: Set<String>,
    ): ScreenOpen = withContext(Dispatchers.IO) {
        var screen = first
        val tried = triedBefore.toMutableSet()
        while (tried.add(screen.id)) {
            val failure = if (!ScreenHostRules.hostFits(screen.minHost)) {
                ScreenFailure.HOST_TOO_OLD
            } else {
                when (val opened = bundles.open(screen.sha256)) {
                    is ScreenBundleOpen.Failed -> opened.reason
                    is ScreenBundleOpen.Ready -> if (screen.kind == ScreenKind.PAYWALL && products.await().isEmpty()) {
                        ScreenFailure.NO_PRODUCTS
                    } else {
                        return@withContext ScreenOpen.Ready(
                            ScreenPlan(spec, decision, screen, opened.file, products, facts, registeredAtMs, clock.millis(), tried, source),
                        )
                    }
                }
            }
            record(ScreenEvents.failed(screen.id, failure))
            screen = decision.screens[screen.fallback] ?: return@withContext ScreenOpen.Skipped
        }
        ScreenOpen.Skipped
    }

    public fun closeCorner(plan: ScreenPlan): ScreenClose.Corner = ScreenClose.corner(plan.screen.close, lang())

    public fun session(plan: ScreenPlan): ScreenSession =
        ScreenSession(plan, lang(), region(), actions, urlHosts, store, paywallNth, clock)

    public suspend fun step(session: ScreenSession, input: ScreenInput): ScreenStep {
        val step = session.step(input)
        recordStep(session, step, null)
        return step
    }

    internal suspend fun recordStep(session: ScreenSession, step: ScreenStep, timings: ScreenTimings?) {
        val before = step.previous
        val campaign = session.plan.decision.campaign
        if (before == ScreenPhase.LOADING && step.phase == ScreenPhase.SHOWN) {
            runCatching { decider.shown(session.plan.decision) }.getOrDefault(emptyList()).forEach(record)
        }
        step.events.forEach { record(timings?.applied(it) ?: it) }
        step.paywallEvents.forEach(record)
        if (before == ScreenPhase.SHOWN && step.phase == ScreenPhase.CLOSED) {
            val purchased = step.effects.any { it is ScreenEffect.Close && it.result == ScreenResult.PURCHASED }
            runCatching { decider.closed(campaign, purchased) }
        }
    }

    public fun finish(presentation: ScreenPresentation, result: ScreenResult) {
        presentingFlow.compareAndSet(presentation, null)
        if (presentation.finished.compareAndSet(false, true)) deliver(presentation.onResult, result)
    }

    internal fun act(name: String, args: JsonObject) {
        scope.launch(callbacks) { runCatching { onAction(name, args) } }
    }

    private fun deliver(onResult: (ScreenResult) -> Unit, result: ScreenResult) {
        scope.launch(callbacks) { onResult(result) }
    }
}
