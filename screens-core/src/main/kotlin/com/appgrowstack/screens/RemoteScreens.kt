package com.appgrowstack.screens

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.time.TimeMark
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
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

public enum class ScreenRender(public val code: String) { PREPARED("prepared"), OPENED("opened"), FALLBACK("fallback") }

public data class ScreenPresented(
    val screen: String,
    val render: ScreenRender,
    val miss: ScreenPreparedMiss,
    val registerMs: Long,
    val decideMs: Long,
    val factsMs: Long? = null,
    val readyMs: Long? = null,
    val presentMs: Long? = null,
    val presentedMs: Long? = null,
)

internal class ScreenTrace(
    private val tapAtMs: Long,
    private val registerMs: Long,
    private val factsMs: Long?,
    private val decidedAtMs: Long,
    val render: ScreenRender,
    val miss: ScreenPreparedMiss,
) {
    @Volatile var screen: String? = null
    @Volatile var readyAtMs: Long? = null
    @Volatile var presentAtMs: Long? = null
    val reported = AtomicBoolean(false)

    private fun since(at: Long?): Long? = at?.let { maxOf(0L, it - tapAtMs) }

    fun presented(screen: String, render: ScreenRender, presentedAtMs: Long?): ScreenPresented = ScreenPresented(
        screen = this.screen ?: screen,
        render = render,
        miss = miss,
        registerMs = registerMs,
        decideMs = maxOf(0L, decidedAtMs - tapAtMs),
        factsMs = factsMs,
        readyMs = since(readyAtMs),
        presentMs = since(presentAtMs),
        presentedMs = since(presentedAtMs),
    )
}

public class ScreenPresentation internal constructor(
    public val plan: ScreenPlan,
    internal val onResult: (ScreenResult) -> Unit,
    public val prepared: ScreenRun? = null,
    internal val trace: ScreenTrace? = null,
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
    private val prepared = ScreenPrepared<ScreenRun>()
    private val preparing = ConcurrentHashMap<String, Job>()

    public val presenting: StateFlow<ScreenPresentation?> = presentingFlow.asStateFlow()

    @Volatile
    public var surfaces: ((ScreenPlan) -> ScreenSurface)? = null

    public val preparedCount: Int get() = prepared.count

    private data class Decided(val spec: ScreenPlacement, val decision: ScreenDecision.Show, val facts: Map<String, JsonPrimitive>) {
        fun key(source: String) = ScreenPreparedKey(spec.name, source, decision, facts)
    }

    public fun register(
        placement: String,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = placement,
        tappedAt: TimeMark? = null,
        factsMs: Long? = null,
        onResult: (ScreenResult) -> Unit = {},
    ) {
        val registeredAt = clock.millis()
        val sinceTap = tappedAt?.elapsedNow()?.inWholeMilliseconds?.coerceAtLeast(0L) ?: 0L
        scope.launch {
            val decided = if (presentingFlow.value != null) null else decided(placement, facts, decider::decide)
            if (decided == null) return@launch deliver(onResult, ScreenResult.SKIPPED)
            val decidedAt = clock.millis()
            val taken = takePrepared(decided.key(source), registeredAt)
            val ready = taken.item
            val trace = ScreenTrace(
                tapAtMs = registeredAt - sinceTap,
                registerMs = sinceTap,
                factsMs = factsMs?.coerceAtLeast(0L),
                decidedAtMs = decidedAt,
                render = if (ready != null) ScreenRender.PREPARED else ScreenRender.OPENED,
                miss = taken.miss,
            )
            if (ready != null) trace.readyAtMs = clock.millis()
            val plan = ready?.plan ?: (start(decided, source, registeredAt) as? ScreenOpen.Ready)?.plan
            if (plan == null) {
                reportFallback(decided.decision, decided.spec.name, trace, decided.decision.screen.id)
                return@launch deliver(onResult, ScreenResult.SKIPPED)
            }
            val presentation = ScreenPresentation(plan, onResult, ready, trace)
            if (!presentingFlow.compareAndSet(null, presentation)) {
                ready?.let(::destroy)
                reportFallback(decided.decision, decided.spec.name, trace, plan.screen.id)
                deliver(onResult, ScreenResult.SKIPPED)
            }
        }
    }

    public fun ready(presentation: ScreenPresentation, run: ScreenRun) {
        val trace = presentation.trace ?: return
        trace.screen = run.plan.screen.id
        if (trace.readyAtMs == null) trace.readyAtMs = clock.millis()
    }

    public fun sheetStarted(presentation: ScreenPresentation) {
        val trace = presentation.trace ?: return
        if (trace.presentAtMs == null) trace.presentAtMs = clock.millis()
    }

    public fun sheetUp(presentation: ScreenPresentation) {
        val trace = presentation.trace ?: return
        report(presentation.plan, trace, trace.render, clock.millis())
    }

    private fun reportFallback(decision: ScreenDecision.Show, placement: String, trace: ScreenTrace, screen: String) {
        if (!trace.reported.compareAndSet(false, true)) return
        val presented = trace.presented(screen, ScreenRender.FALLBACK, null)
        scope.launch { runCatching { decider.presented(decision, placement, presented) } }
    }

    private fun report(plan: ScreenPlan, trace: ScreenTrace, render: ScreenRender, presentedAtMs: Long?) {
        if (!trace.reported.compareAndSet(false, true)) return
        val presented = trace.presented(plan.screen.id, render, presentedAtMs)
        scope.launch { runCatching { decider.presented(plan.decision, plan.placement.name, presented) } }
    }

    public fun prepare(
        placement: String,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = placement,
    ) {
        if (preparing.containsKey(placement)) return
        val job = scope.launch(start = CoroutineStart.LAZY) { prepareNow(placement, facts, source) }
        if (preparing.putIfAbsent(placement, job) != null) return
        job.invokeOnCompletion { preparing.remove(placement, job) }
        job.start()
    }

    public fun dropPrepared() {
        prepared.dropAll().forEach(::destroy)
    }

    public fun dropPrepared(otherThan: Int) {
        prepared.drop(otherThan).forEach(::destroy)
    }

    internal suspend fun prepareNow(placement: String, facts: Map<String, JsonPrimitive>, source: String): ScreenRun? {
        val make = surfaces ?: return null
        if (presentingFlow.value != null) return null
        val decided = decided(placement, facts, decider::peek) ?: return null
        if (decided.decision.screen.kind.isInline) return null
        val key = decided.key(source)
        if (prepared.has(key, clock.millis())) return null
        val hold = ScreenHold()
        val plan = (start(decided, source, clock.millis(), hold) as? ScreenOpen.Ready)?.plan
        val run = plan?.let { withContext(callbacks) { load(it, make, hold) } }
        if (run == null) {
            prepared.failed(placement)
            return null
        }
        prepared.keep(run, key, clock.millis()).forEach(::destroy)
        return run
    }

    private suspend fun takePrepared(key: ScreenPreparedKey, registeredAt: Long): ScreenPrepared.Taken<ScreenRun> {
        preparing[key.placement]?.join()
        val taken = prepared.take(key, clock.millis())
        taken.dropped.forEach(::destroy)
        val run = taken.item ?: return taken
        if (run.session.phase != ScreenPhase.SHOWN) {
            destroy(run)
            return ScreenPrepared.Taken(null, ScreenPreparedMiss.FAILED, emptyList())
        }
        run.reveal(registeredAt)
        return taken
    }

    private fun destroy(run: ScreenRun) {
        onMain { run.surface.destroy() }
    }

    internal fun onMain(block: () -> Unit) {
        scope.launch(callbacks) { block() }
    }

    private suspend fun decided(
        placement: String,
        facts: Map<String, JsonPrimitive>,
        decide: suspend (String) -> ScreenDecision,
    ): Decided? {
        val spec = placements[placement] ?: return null
        val decision = decide(placement) as? ScreenDecision.Show ?: return null
        if (decision.screen.kind.isInline != spec.inline || decision.screen.kind !in spec.kinds) return null
        return Decided(spec, decision, facts.filterKeys { it in spec.facts })
    }

    private suspend fun start(decided: Decided, source: String, registeredAtMs: Long, hold: ScreenHold? = null): ScreenOpen {
        val decision = decided.decision
        val products = if (decision.screen.kind.isInline) CompletableDeferred(emptyList()) else scope.async { runCatching { store.products(decision.offering) }.getOrDefault(emptyList()) }
        return resolve(decided.spec, source, decision, decision.screen, products, decided.facts, registeredAtMs, emptySet(), hold)
    }

    public suspend fun open(
        placement: String,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = placement,
        registeredAtMs: Long = clock.millis(),
    ): ScreenOpen {
        val decided = decided(placement, facts, decider::decide) ?: return ScreenOpen.Skipped
        return start(decided, source, registeredAtMs)
    }

    public suspend fun fallback(plan: ScreenPlan): ScreenOpen = fallback(plan, null)

    private suspend fun fallback(plan: ScreenPlan, hold: ScreenHold?): ScreenOpen {
        val next = plan.decision.screens[plan.screen.fallback] ?: return ScreenOpen.Skipped
        return resolve(plan.placement, plan.source, plan.decision, next, plan.products, plan.facts, plan.registeredAtMs, plan.tried + plan.screen.id, hold)
    }

    public suspend fun load(first: ScreenPlan, surface: (ScreenPlan) -> ScreenSurface): ScreenRun? = load(first, surface, null)

    private suspend fun load(first: ScreenPlan, surface: (ScreenPlan) -> ScreenSurface, hold: ScreenHold?): ScreenRun? {
        var plan = first
        while (true) {
            val session = session(plan).also { it.holding = hold != null }
            val run = ScreenRun(this, session, surface(plan), scope, ScreenTimings(plan.registeredAtMs, preparedAtMs = plan.preparedAtMs), hold)
            if (run.load()) return run
            run.surface.destroy()
            plan = when (val next = fallback(plan, hold)) {
                is ScreenOpen.Ready -> next.plan
                ScreenOpen.Skipped -> return null
            }
        }
    }

    internal suspend fun replay(hold: ScreenHold, shown: ScreenSession, timings: ScreenTimings, paywall: List<ScreenEvent>) {
        for (held in hold.records) {
            when (held) {
                is ScreenHold.Record.Event -> record(held.event)
                is ScreenHold.Record.Step -> {
                    val opened = held.session === shown && held.step.previous == ScreenPhase.LOADING && held.step.phase == ScreenPhase.SHOWN
                    val step = if (opened) held.step.copy(paywallEvents = held.step.paywallEvents + paywall) else held.step
                    recordStep(held.session, step, timings)
                }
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
        hold: ScreenHold? = null,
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
            val failed = ScreenEvents.failed(screen.id, failure)
            if (hold != null) hold.records += ScreenHold.Record.Event(failed) else record(failed)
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
        presentation.trace?.let { trace ->
            val render = if (result == ScreenResult.SKIPPED && trace.presentAtMs == null) ScreenRender.FALLBACK else trace.render
            report(presentation.plan, trace, render, null)
        }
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
