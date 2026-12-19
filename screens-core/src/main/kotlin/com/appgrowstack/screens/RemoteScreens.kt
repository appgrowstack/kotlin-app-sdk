package com.appgrowstack.screens

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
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
    val offer: ScreenOffer? = null,
    val closable: Boolean = true,
)

public sealed interface ScreenOpen {
    public data class Ready(val plan: ScreenPlan) : ScreenOpen
    public data object Skipped : ScreenOpen
}

public enum class ScreenRender(public val code: String) { PREPARED("prepared"), OPENED("opened"), FALLBACK("fallback") }

public data class ScreenPresented(
    val screen: String,
    val render: ScreenRender,
    val miss: ScreenHeldMiss,
    val registerMs: Long,
    val decideMs: Long,
    val factsMs: Long? = null,
    val readyMs: Long? = null,
    val presentMs: Long? = null,
    val presentedMs: Long? = null,
    val fallbackReason: ScreenFallbackReason? = null,
)

internal class ScreenTrace(
    private val tapAtMs: Long,
    private val registerMs: Long,
    private val factsMs: Long?,
    private val decidedAtMs: Long,
    val render: ScreenRender,
    val miss: ScreenHeldMiss,
) {
    @Volatile var screen: String? = null
    @Volatile var readyAtMs: Long? = null
    @Volatile var presentAtMs: Long? = null
    @Volatile var presentedAtMs: Long? = null
    val reported = AtomicBoolean(false)

    private fun since(at: Long?): Long? = at?.let { maxOf(0L, it - tapAtMs) }

    fun presented(screen: String, render: ScreenRender, reason: ScreenFallbackReason? = null): ScreenPresented = ScreenPresented(
        screen = this.screen ?: screen,
        render = render,
        miss = miss,
        registerMs = registerMs,
        decideMs = maxOf(0L, decidedAtMs - tapAtMs),
        factsMs = factsMs,
        readyMs = if (render == ScreenRender.FALLBACK) null else since(readyAtMs),
        presentMs = since(presentAtMs),
        presentedMs = if (render == ScreenRender.FALLBACK) null else since(presentedAtMs),
        fallbackReason = if (render == ScreenRender.FALLBACK) reason else null,
    )
}

public sealed interface ScreenShowResult {
    public data object Purchased : ScreenShowResult
    public data object Restored : ScreenShowResult
    public data class Closed(val close: ScreenPaywallClose?) : ScreenShowResult
    public data class Next(val name: String) : ScreenShowResult
    public data object OpenOffer : ScreenShowResult
    public data class Failed(val reason: ScreenFallbackReason?) : ScreenShowResult
}

public class ScreenShowing internal constructor(
    public val presentation: ScreenPresentation?,
    internal val results: Channel<ScreenShowResult>,
) {
    public suspend fun next(): ScreenShowResult = results.receive()
}

public class ScreenPresentation internal constructor(
    public val run: ScreenRun,
    internal val onResult: (ScreenResult) -> Unit,
    internal val trace: ScreenTrace,
    internal val key: ScreenHeldKey,
    internal val registeredAtMs: Long,
    internal val facts: Map<String, JsonPrimitive> = emptyMap(),
    internal val source: String = run.plan.source,
    public val closable: Boolean = true,
    internal val results: Channel<ScreenShowResult>? = null,
) {
    public val plan: ScreenPlan get() = run.plan
    internal val finished = AtomicBoolean(false)
}

public class RemoteScreens(
    private val decider: ScreenDecider,
    placements: List<ScreenPlacement>,
    public val bundles: ScreenBundleStore,
    public val purchases: ScreenPurchases,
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
    private val bundleSource: ScreenBundleSource? = null,
) {
    public val placements: Map<String, ScreenPlacement> =
        (ScreenDeclineSignal.FOLLOW_UP_DEFAULTS + ON_EVENT_PLACEMENT).associateBy { it.name } + placements.associateBy { it.name }
    private val paywallNth: () -> Int = paywallCount ?: AtomicInteger().let { shown -> { shown.incrementAndGet() } }
    private val presentingFlow = MutableStateFlow<ScreenPresentation?>(null)
    private val stackFlow = MutableStateFlow<List<ScreenPresentation>>(emptyList())
    private val stackLock = Any()
    private val held = ScreenHeld<ScreenRun>()
    private val building = ConcurrentHashMap<ScreenHeldKey, CompletableDeferred<ScreenRun?>>()

    public val presenting: StateFlow<ScreenPresentation?> = presentingFlow.asStateFlow()

    public val stack: StateFlow<List<ScreenPresentation>> = stackFlow.asStateFlow()

    private fun push(presentation: ScreenPresentation, over: Boolean): Boolean = synchronized(stackLock) {
        if (!over && stackFlow.value.isNotEmpty()) return false
        stackFlow.value = stackFlow.value + presentation
        presentingFlow.value = presentation
        true
    }

    private fun remove(presentation: ScreenPresentation): Unit = synchronized(stackLock) {
        stackFlow.value = stackFlow.value.filter { it !== presentation }
        presentingFlow.value = stackFlow.value.lastOrNull()
    }

    @Volatile
    public var surfaces: ((ScreenPlan) -> ScreenSurface)? = null

    public val heldKeys: List<ScreenHeldKey> get() = held.keys

    private data class Decided(
        val spec: ScreenPlacement,
        val decision: ScreenDecision.Show,
        val facts: Map<String, JsonPrimitive>,
        val offer: ScreenOffer? = null,
        val closable: Boolean = true,
    )

    private class Lent(val run: ScreenRun?, val render: ScreenRender, val miss: ScreenHeldMiss, val reason: ScreenFallbackReason? = null)

    private fun key(decided: Decided): ScreenHeldKey = ScreenHeldKey(decided.decision.screen.sha256, lang(), decided.decision.offering)

    public fun register(
        placement: String,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = placement,
        tappedAt: TimeMark? = null,
        factsMs: Long? = null,
        onResult: (ScreenResult) -> Unit = {},
    ) {
        registerAfter(placement, emptyMap(), facts, source, tappedAt, factsMs, onResult)
    }

    public fun registerAfter(
        placement: String,
        signal: Map<String, JsonPrimitive>,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = placement,
        tappedAt: TimeMark? = null,
        factsMs: Long? = null,
        onResult: (ScreenResult) -> Unit = {},
    ) {
        val registeredAt = clock.millis()
        val sinceTap = tappedAt?.elapsedNow()?.inWholeMilliseconds?.coerceAtLeast(0L) ?: 0L
        scope.launch {
            val decided = if (presentingFlow.value != null) null else decided(placement, facts) { decider.decide(it, signal) }
            if (decided == null) return@launch deliver(onResult, ScreenResult.SKIPPED)
            val decidedAt = clock.millis()
            if (tappedAt == null) hold(decided, source)?.takeUnless { it.isReady }?.outcome()
            val key = key(decided)
            val lent = lend(decided, key, source, registeredAt)
            val trace = ScreenTrace(
                tapAtMs = registeredAt - sinceTap,
                registerMs = sinceTap,
                factsMs = factsMs?.coerceAtLeast(0L),
                decidedAtMs = decidedAt,
                render = lent.render,
                miss = lent.miss,
            )
            val run = lent.run
            if (run == null) {
                reportFallback(decided.decision, decided.spec.name, trace, decided.decision.screen.id, lent.reason ?: ScreenFallbackReason.FAILED)
                if (lent.reason != ScreenFallbackReason.NO_PRESENTER) scope.launch { hold(decided, source) }
                return@launch deliver(onResult, ScreenResult.SKIPPED)
            }
            val presentation = ScreenPresentation(run, onResult, trace, key, registeredAt, facts, source)
            run.onClose = { result -> finish(presentation, result) }
            run.onGone = { finish(presentation, ScreenResult.SKIPPED) }
            if (!push(presentation, over = false)) {
                run.onClose = {}
                run.onGone = {}
                giveBack(run, key)
                reportFallback(decided.decision, decided.spec.name, trace, run.plan.screen.id, ScreenFallbackReason.NO_PRESENTER)
                deliver(onResult, ScreenResult.SKIPPED)
            }
        }
    }

    private suspend fun lend(decided: Decided, key: ScreenHeldKey, source: String, registeredAt: Long): Lent {
        building[key]?.await()
        val lent = held.lend(key)
        val item = lent.item
        if (item != null && !item.isDone && !item.surface.isGone) {
            item.retarget(decided.spec, decided.decision, source, registeredAt)
            item.update(decided.facts, item.plan.products.await(), decided.offer, decided.closable)
            return Lent(item, ScreenRender.PREPARED, ScreenHeldMiss.NONE)
        }
        if (item != null) {
            held.giveBack(key).forEach(::destroy)
            held.remove(key, ScreenHeldMiss.FAILED)?.let(::destroy)
        }
        val miss = if (item == null) lent.miss else ScreenHeldMiss.FAILED
        val make = surfaces ?: return Lent(null, ScreenRender.FALLBACK, miss, ScreenFallbackReason.NO_PRESENTER)
        val run = open(decided, source, registeredAt, make, recordFailures = true)
            ?: return Lent(null, ScreenRender.FALLBACK, miss, ScreenFallbackReason.FAILED)
        held.lendNew(run, key).forEach(::destroy)
        return Lent(run, ScreenRender.OPENED, miss)
    }

    private suspend fun open(
        decided: Decided,
        source: String,
        registeredAt: Long,
        make: (ScreenPlan) -> ScreenSurface,
        recordFailures: Boolean,
        fetchesMissing: Boolean = false,
    ): ScreenRun? {
        val hold = ScreenHold()
        val plan = (start(decided, source, registeredAt, hold, fetchesMissing) as? ScreenOpen.Ready)?.plan?.copy(offer = decided.offer, closable = decided.closable)
        if (plan == null) {
            if (recordFailures) hold.records.filterIsInstance<ScreenHold.Record.Event>().forEach { record(it.event) }
            return null
        }
        return withContext(callbacks) {
            val session = session(plan).also { it.holding = true }
            ScreenRun(this@RemoteScreens, session, make(plan), scope, ScreenTimings(plan.registeredAtMs, preparedAtMs = plan.preparedAtMs), hold)
                .also { it.start() }
        }
    }

    public fun sheetStarted(presentation: ScreenPresentation) {
        val trace = presentation.trace
        if (trace.presentAtMs == null) trace.presentAtMs = clock.millis()
    }

    public suspend fun awaitReady(presentation: ScreenPresentation): Boolean {
        val run = presentation.run
        val trace = presentation.trace
        val deadline = (trace.presentAtMs ?: clock.millis()) + NOT_READY_WAIT_MILLIS
        val ready = run.waitReady(deadline)
        if (presentation.finished.get()) return false
        if (!ready) {
            reportFallback(presentation.plan.decision, presentation.plan.placement.name, trace, run.plan.screen.id, ScreenFallbackReason.NOT_READY)
            finish(presentation, ScreenResult.SKIPPED)
            return false
        }
        trace.screen = run.plan.screen.id
        if (trace.readyAtMs == null) trace.readyAtMs = clock.millis()
        run.reveal(presentation.registeredAtMs, prepared = trace.render == ScreenRender.PREPARED)
        reportShown(presentation)
        return true
    }

    public fun sheetUp(presentation: ScreenPresentation) {
        val trace = presentation.trace
        if (trace.presentedAtMs == null) trace.presentedAtMs = clock.millis()
        reportShown(presentation)
    }

    private fun reportShown(presentation: ScreenPresentation) {
        val trace = presentation.trace
        if (trace.readyAtMs == null || trace.presentedAtMs == null) return
        report(presentation.plan, trace, trace.render, null)
    }

    private fun reportFallback(decision: ScreenDecision.Show, placement: String, trace: ScreenTrace, screen: String, reason: ScreenFallbackReason) {
        if (!trace.reported.compareAndSet(false, true)) return
        val presented = trace.presented(screen, ScreenRender.FALLBACK, reason)
        scope.launch { runCatching { decider.presented(decision, placement, presented) } }
    }

    private fun report(plan: ScreenPlan, trace: ScreenTrace, render: ScreenRender, reason: ScreenFallbackReason?) {
        if (!trace.reported.compareAndSet(false, true)) return
        val presented = trace.presented(plan.screen.id, render, reason)
        scope.launch { runCatching { decider.presented(plan.decision, plan.placement.name, presented) } }
    }

    public fun visible(
        placement: String,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = placement,
    ) {
        scope.launch { holdNow(placement, facts, source) }
    }

    public fun dropHeld() {
        held.dropAll().forEach(::destroy)
    }

    public fun dropStale(keeping: Set<String>) {
        held.keepOnly(keeping).forEach(::destroy)
    }

    internal suspend fun holdNow(placement: String, facts: Map<String, JsonPrimitive>, source: String): ScreenRun? {
        if (surfaces == null) return null
        val decided = decided(placement, facts, decider::peek) ?: return null
        return hold(decided, source)
    }

    private suspend fun hold(decided: Decided, source: String): ScreenRun? {
        val make = surfaces ?: return null
        if (decided.decision.screen.kind.isInline) return null
        val key = key(decided)
        held.seen(key)
        building[key]?.let { return it.await() }
        held.item(key)?.let { run ->
            if (held.isLent(key)) return run
            if (!run.isDone && !run.surface.isGone) {
                run.update(decided.facts, products(decided.decision), decided.offer, decided.closable)
                return run
            }
            held.remove(key, ScreenHeldMiss.FAILED)?.let(::destroy)
        }
        val built = CompletableDeferred<ScreenRun?>()
        building.putIfAbsent(key, built)?.let { return it.await() }
        val run = try {
            open(decided, source, clock.millis(), make, recordFailures = false, fetchesMissing = true)
        } catch (error: Throwable) {
            built.complete(null)
            building.remove(key, built)
            throw error
        }
        if (run == null) {
            held.remove(key, ScreenHeldMiss.FAILED)
        } else {
            held.keep(run, key).forEach(::destroy)
            scope.launch {
                if (!run.outcome() && held.item(key) === run && !held.isLent(key)) held.remove(key, ScreenHeldMiss.FAILED)?.let(::destroy)
            }
        }
        built.complete(run)
        building.remove(key, built)
        return run
    }

    private suspend fun products(decision: ScreenDecision.Show): List<ScreenProduct> =
        if (decision.screen.kind.isInline) emptyList() else purchases.products(decision.offering)

    private suspend fun giveBack(run: ScreenRun, key: ScreenHeldKey) {
        run.reset()
        val failed = run.isDone || run.surface.isGone
        held.giveBack(key).forEach(::destroy)
        if (failed && held.item(key) === run) held.remove(key, ScreenHeldMiss.FAILED)?.let(::destroy)
    }

    private fun destroy(run: ScreenRun) {
        run.stop()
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
        if (decision.screen.isInline != spec.inline || decision.screen.kind !in spec.kinds) return null
        val withDeclines = if (ScreenDeclineSignal.DECLINES_FACT in facts) facts
        else facts + (ScreenDeclineSignal.DECLINES_FACT to JsonPrimitive(decider.declines))
        return Decided(spec, decision, withDeclines.filterKeys { it in spec.facts })
    }

    private suspend fun start(decided: Decided, source: String, registeredAtMs: Long, hold: ScreenHold? = null, fetchesMissing: Boolean = false): ScreenOpen {
        val decision = decided.decision
        val products = if (decision.screen.kind.isInline) CompletableDeferred(emptyList()) else scope.async { purchases.products(decision.offering) }
        return resolve(decided.spec, source, decision, decision.screen, products, decided.facts, registeredAtMs, emptySet(), hold, fetchesMissing)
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

    public suspend fun fallback(plan: ScreenPlan): ScreenOpen {
        val next = plan.decision.screens[plan.screen.fallback] ?: return ScreenOpen.Skipped
        return resolve(plan.placement, plan.source, plan.decision, next, plan.products, plan.facts, plan.registeredAtMs, plan.tried + plan.screen.id)
    }

    public suspend fun load(first: ScreenPlan, surface: (ScreenPlan) -> ScreenSurface): ScreenRun? {
        var plan = first
        while (true) {
            val run = ScreenRun(this, session(plan), surface(plan), scope, ScreenTimings(plan.registeredAtMs, preparedAtMs = plan.preparedAtMs))
            if (run.load()) return run
            run.stop()
            run.surface.destroy()
            plan = when (val next = fallback(plan)) {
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
                    val step = if (opened) {
                        held.step.copy(events = held.step.events.map { retargeted(it, shown.plan) }, paywallEvents = held.step.paywallEvents + paywall)
                    } else {
                        held.step
                    }
                    recordStep(held.session, step, timings)
                }
            }
        }
    }

    private fun retargeted(event: ScreenEvent, plan: ScreenPlan): ScreenEvent {
        if (event.name != "screen_shown") return event
        return ScreenEvent(event.name, JsonObject(event.params + mapOf(
            "placement" to JsonPrimitive(plan.placement.name),
            "campaign" to JsonPrimitive(plan.decision.campaign),
            "price_tier" to JsonPrimitive(plan.decision.priceTier),
            "set_version" to JsonPrimitive(plan.decision.setVersion),
        )))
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
        fetchesMissing: Boolean = false,
    ): ScreenOpen = withContext(Dispatchers.IO) {
        var screen = first
        val tried = triedBefore.toMutableSet()
        while (tried.add(screen.id)) {
            val failure = if (!ScreenHostRules.hostFits(screen.minHost)) {
                ScreenFailure.HOST_TOO_OLD
            } else {
                when (val opened = openBundle(screen.sha256, fetchesMissing)) {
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

    private suspend fun openBundle(sha256: String, fetchesMissing: Boolean): ScreenBundleOpen {
        val opened = bundles.open(sha256)
        val source = bundleSource
        if (!fetchesMissing || source == null || opened !is ScreenBundleOpen.Failed || opened.reason != ScreenFailure.BUNDLE_MISSING) return opened
        bundles.prefetch(listOf(sha256), source)
        return bundles.open(sha256)
    }

    public fun closeCorner(plan: ScreenPlan): ScreenClose.Corner = ScreenClose.corner(plan.screen.close, lang())

    public fun session(plan: ScreenPlan): ScreenSession =
        ScreenSession(plan, lang(), region(), actions, urlHosts, purchases, paywallNth, clock, plan.decision.flowStep)

    public suspend fun step(session: ScreenSession, input: ScreenInput): ScreenStep {
        val step = session.step(input)
        recordStep(session, step, null)
        return step
    }

    internal suspend fun recordStep(session: ScreenSession, step: ScreenStep, timings: ScreenTimings?) {
        val before = step.previous
        if (before == ScreenPhase.LOADING && step.phase == ScreenPhase.SHOWN) {
            runCatching { decider.shown(session.plan.decision, session.plan.placement.name) }.getOrDefault(emptyList()).forEach(record)
        }
        step.events.forEach { record(timings?.applied(it) ?: it) }
        step.paywallEvents.forEach(record)
        val close = step.effects.filterIsInstance<ScreenEffect.Close>().firstOrNull()
        if (before == ScreenPhase.SHOWN && step.phase == ScreenPhase.CLOSED && close != null) {
            runCatching { decider.closed(session.plan.decision, session.plan.placement.name, close.how) }
        }
    }

    public fun finish(presentation: ScreenPresentation, result: ScreenResult) {
        val trace = presentation.trace
        if (result == ScreenResult.SKIPPED && trace.readyAtMs == null) {
            reportFallback(presentation.plan.decision, presentation.plan.placement.name, trace, presentation.plan.screen.id, ScreenFallbackReason.NO_PRESENTER)
        } else {
            report(presentation.plan, trace, trace.render, null)
        }
        remove(presentation)
        if (!presentation.finished.compareAndSet(false, true)) return
        presentation.results?.let { results ->
            presentation.run.onClose = {}
            presentation.run.onGone = {}
            presentation.run.onNext = {}
            presentation.run.onOpenOffer = {}
            scope.launch { giveBack(presentation.run, presentation.key) }
            val failed = result == ScreenResult.SKIPPED && trace.readyAtMs == null
            results.trySend(if (failed) ScreenShowResult.Failed(ScreenFallbackReason.NOT_READY) else ScreenShowResult.Closed(null))
            return
        }
        presentation.run.onClose = {}
        presentation.run.onGone = {}
        val close = presentation.run.session.paywallClose.takeIf { result == ScreenResult.CLOSED }
        scope.launch { giveBack(presentation.run, presentation.key) }
        if (close == null) return deliver(presentation.onResult, result)
        paywallClosed(close, presentation.facts, presentation.source) { next ->
            presentation.onResult(if (next == ScreenResult.PURCHASED) ScreenResult.PURCHASED else ScreenResult.CLOSED)
        }
    }


    public suspend fun decision(placement: String, signal: Map<String, JsonPrimitive> = emptyMap()): ScreenDecision.Show? =
        decided(placement, emptyMap()) { decider.decide(it, signal) }?.decision

    public suspend fun peekDecision(placement: String, signal: Map<String, JsonPrimitive> = emptyMap()): ScreenDecision.Show? =
        decided(placement, emptyMap()) { decider.peek(it, signal) }?.decision

    public suspend fun declined(close: ScreenPaywallClose): ScreenDeclineSignal? {
        val signal = close.signal ?: return null
        record(signal.event)
        runCatching { decider.declined(signal) }
        return signal
    }

    public suspend fun show(
        placement: String,
        decision: ScreenDecision.Show,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        offer: ScreenOffer? = null,
        source: String = placement,
        closable: Boolean = true,
        over: Boolean = false,
    ): ScreenShowing {
        val results = Channel<ScreenShowResult>(Channel.UNLIMITED)
        val spec = placements[placement] ?: ScreenPlacement(placement, setOf(decision.screen.kind))
        val withDeclines = if (ScreenDeclineSignal.DECLINES_FACT in facts) facts else facts + (ScreenDeclineSignal.DECLINES_FACT to JsonPrimitive(decider.declines))
        val decided = Decided(spec, decision, withDeclines.filterKeys { it in spec.facts }, offer, closable)
        val registeredAt = clock.millis()
        val key = key(decided)
        val lent = lend(decided, key, source, registeredAt)
        val trace = ScreenTrace(registeredAt, 0, null, clock.millis(), lent.render, lent.miss)
        val run = lent.run
        if (run == null) {
            reportFallback(decision, spec.name, trace, decision.screen.id, lent.reason ?: ScreenFallbackReason.FAILED)
            results.trySend(ScreenShowResult.Failed(lent.reason ?: ScreenFallbackReason.FAILED))
            return ScreenShowing(null, results)
        }
        val presentation = ScreenPresentation(run, {}, trace, key, registeredAt, decided.facts, source, closable, results)
        wire(presentation, results)
        if (!push(presentation, over)) {
            unwire(run)
            giveBack(run, key)
            reportFallback(decision, spec.name, trace, run.plan.screen.id, ScreenFallbackReason.NO_PRESENTER)
            results.trySend(ScreenShowResult.Failed(ScreenFallbackReason.NO_PRESENTER))
            return ScreenShowing(null, results)
        }
        return ScreenShowing(presentation, results)
    }

    private fun wire(presentation: ScreenPresentation, results: Channel<ScreenShowResult>) {
        val run = presentation.run
        run.onClose = { result ->
            results.trySend(
                when (result) {
                    ScreenResult.PURCHASED -> if (run.session.restored) ScreenShowResult.Restored else ScreenShowResult.Purchased
                    ScreenResult.CLOSED -> ScreenShowResult.Closed(run.session.paywallClose)
                    ScreenResult.SKIPPED -> ScreenShowResult.Closed(null)
                },
            )
        }
        run.onGone = { results.trySend(ScreenShowResult.Failed(null)) }
        run.onNext = { name -> results.trySend(ScreenShowResult.Next(name)) }
        run.onOpenOffer = { results.trySend(ScreenShowResult.OpenOffer) }
    }

    private fun unwire(run: ScreenRun) {
        run.onClose = {}
        run.onGone = {}
        run.onNext = {}
        run.onOpenOffer = {}
    }

    public fun dismiss(showing: ScreenShowing) {
        val presentation = showing.presentation ?: return
        remove(presentation)
        if (!presentation.finished.compareAndSet(false, true)) return
        unwire(presentation.run)
        report(presentation.plan, presentation.trace, presentation.trace.render, null)
        if (!presentation.run.isDone) presentation.run.close(ScreenCloseHow.ACTION)
        scope.launch { giveBack(presentation.run, presentation.key) }
    }

    public suspend fun reopen(showing: ScreenShowing): Boolean {
        val presentation = showing.presentation ?: return false
        if (presentation.finished.get()) return false
        val run = presentation.run
        if (run.session.phase == ScreenPhase.SHOWN) return true
        run.reset()
        wire(presentation, showing.results)
        val ready = run.waitReady(clock.millis() + ScreenHostRules.READY_TIMEOUT_MILLIS)
        if (!ready) {
            dismiss(showing)
            return false
        }
        run.reveal(clock.millis(), prepared = true)
        return true
    }

    public fun paywallClosed(
        close: ScreenPaywallClose,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        source: String = close.placement,
        onResult: (ScreenResult) -> Unit = {},
    ) {
        val signal = close.signal ?: return deliver(onResult, ScreenResult.SKIPPED)
        scope.launch {
            record(signal.event)
            runCatching { decider.declined(signal) }
            if (close.placement in ScreenDeclineSignal.FOLLOW_UP_PLACEMENTS) return@launch deliver(onResult, ScreenResult.SKIPPED)
            registerAfter(signal.placement, signal.props, facts, source, onResult = onResult)
        }
    }

    internal fun act(name: String, args: JsonObject) {
        scope.launch(callbacks) { runCatching { onAction(name, args) } }
    }

    private fun deliver(onResult: (ScreenResult) -> Unit, result: ScreenResult) {
        scope.launch(callbacks) { onResult(result) }
    }

    public companion object {
        public const val NOT_READY_WAIT_MILLIS: Long = 300
        public const val ON_EVENT: String = "on_event"
        public val ON_EVENT_PLACEMENT: ScreenPlacement =
            ScreenPlacement(ON_EVENT, setOf(ScreenKind.MODAL, ScreenKind.SHEET, ScreenKind.BANNER, ScreenKind.FULLSCREEN, ScreenKind.PAYWALL))
    }
}
