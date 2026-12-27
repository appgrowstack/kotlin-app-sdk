package com.appgrowstack.campaign

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

public data class RemoteScreenPlan(
    val request: RemoteScreenRequest,
    val screen: RemoteScreenSpec,
    val file: File,
    val products: Deferred<List<RemoteScreenProduct>>,
    val registeredAtMs: Long,
    val preparedAtMs: Long = registeredAtMs,
    val tried: Set<String> = emptySet(),
) {
    val facts: Map<String, JsonPrimitive> get() = request.facts
    val source: String get() = request.source ?: request.placement
    val offer: RemoteScreenOffer? get() = request.paywall?.offer
    val closable: Boolean get() = request.showsCloseButton
}

public sealed interface RemoteScreenOpen {
    public data class Ready(val plan: RemoteScreenPlan) : RemoteScreenOpen
    public data object Skipped : RemoteScreenOpen
}

public enum class RemoteScreenRender(public val code: String) { PREPARED("prepared"), OPENED("opened"), FALLBACK("fallback") }

public data class RemoteScreenPresented(
    val screen: String,
    val render: RemoteScreenRender,
    val miss: RemoteScreenHeldMiss,
    val fallbackReason: RemoteScreenFallbackReason? = null,
    val readyAtMs: Long? = null,
    val presentAtMs: Long? = null,
    val presentedAtMs: Long? = null,
)

internal class RemoteScreenTrace(val render: RemoteScreenRender, private val miss: RemoteScreenHeldMiss, private val report: (RemoteScreenPresented) -> Unit) {
    @Volatile var readyAtMs: Long? = null
    @Volatile var presentAtMs: Long? = null
    @Volatile var presentedAtMs: Long? = null
    private val reported = AtomicBoolean(false)

    val isPrepared: Boolean get() = render == RemoteScreenRender.PREPARED

    fun shown(screen: String) {
        if (reported.compareAndSet(false, true)) report(RemoteScreenPresented(screen, render, miss, null, readyAtMs, presentAtMs, presentedAtMs))
    }

    fun fellBack(screen: String, reason: RemoteScreenFallbackReason) {
        if (reported.compareAndSet(false, true)) report(RemoteScreenPresented(screen, RemoteScreenRender.FALLBACK, miss, reason, presentAtMs = presentAtMs))
    }
}

public class RemoteScreenShowing internal constructor(
    public val run: RemoteScreenRun,
    internal val trace: RemoteScreenTrace,
    internal val key: RemoteScreenHeldKey,
    internal val registeredAtMs: Long,
    internal val readyWaitMillis: Long,
    internal val onEnd: (RemoteScreenResult) -> Unit,
) {
    public val plan: RemoteScreenPlan get() = run.plan
    public val closable: Boolean get() = plan.closable
    internal val finished = AtomicBoolean(false)

    @Volatile
    internal var leftWithThePerson = false
}

public class RemoteScreenHost(
    public val bundles: RemoteScreenBundles,
    public val purchases: RemoteScreenPurchases,
    private val record: (RemoteScreenEvent) -> Unit,
    private val lang: () -> String,
    private val region: () -> String? = { null },
    private val actions: Map<String, RemoteScreenAppAction> = emptyMap(),
    private val urlHosts: Set<String> = emptySet(),
    public val onAction: suspend (name: String, args: JsonObject) -> Unit = { _, _ -> },
    override val clock: Clock = Clock.systemUTC(),
    paywallCount: (() -> Int)? = null,
    private val callbacks: CoroutineContext = Dispatchers.Main,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val bundleFetcher: RemoteScreenBundleFetching? = null,
    private val aiSurfaces: AiSurfaces? = null,
    private val applies: Map<String, RemoteScreenAppAction> = emptyMap(),
    public val onApply: suspend (RemoteScreenApply) -> RemoteScreenApplyResult = { RemoteScreenApplyResult.FAILED },
) : CampaignScreenPresenting, PaywallPresenting {
    @Volatile
    override var inlineResolver: suspend (String, Map<String, CampaignValue>) -> RemoteScreenRequest? = { _, _ -> null }

    @Volatile
    override var visibleResolver: suspend (String, String?, Map<String, CampaignValue>) -> RemoteScreenRequest? = { _, _, _ -> null }

    @Volatile
    override var onShown: suspend (RemoteScreenRequest) -> Unit = {}

    @Volatile
    override var onFinished: suspend (RemoteScreenRequest, RemoteScreenCloseHow) -> Unit = { _, _ -> }

    @Volatile
    override var lastPaywallClose: CampaignPaywallClose? = null
        private set

    override val people: RemoteScreenPeople = RemoteScreenPeople { aiSurfaces?.person() }

    override val isPresenting: Boolean get() = presentingFlow.value != null

    private val paywallNth: () -> Int = paywallCount ?: AtomicInteger().let { shown -> { shown.incrementAndGet() } }
    private val presentingFlow = MutableStateFlow<RemoteScreenShowing?>(null)
    private val stackFlow = MutableStateFlow<List<RemoteScreenShowing>>(emptyList())
    private val stackLock = Any()
    private val held = RemoteScreenHeld<RemoteScreenRun>()
    private val setAside = ConcurrentHashMap<String, InlineCard>()
    private val building = ConcurrentHashMap<RemoteScreenHeldKey, CompletableDeferred<RemoteScreenRun?>>()

    public val presenting: StateFlow<RemoteScreenShowing?> = presentingFlow.asStateFlow()

    public val stack: StateFlow<List<RemoteScreenShowing>> = stackFlow.asStateFlow()

    private fun push(presentation: RemoteScreenShowing, over: Boolean): Boolean = synchronized(stackLock) {
        if (!over && stackFlow.value.isNotEmpty()) return false
        stackFlow.value = stackFlow.value + presentation
        presentingFlow.value = presentation
        true
    }

    private fun remove(presentation: RemoteScreenShowing): Unit = synchronized(stackLock) {
        stackFlow.value = stackFlow.value.filter { it !== presentation }
        presentingFlow.value = stackFlow.value.lastOrNull()
    }

    @Volatile
    public var surfaces: ((RemoteScreenPlan) -> RemoteScreenSurface)? = null

    public val heldKeys: List<RemoteScreenHeldKey> get() = held.keys

    private class Lent(val run: RemoteScreenRun?, val render: RemoteScreenRender, val miss: RemoteScreenHeldMiss, val reason: RemoteScreenFallbackReason? = null)

    private fun key(request: RemoteScreenRequest): RemoteScreenHeldKey {
        val lang = lang()
        val surface = request.screen.surface?.request(lang, request.facts)?.key(request.screen.sha256)?.let { "${request.person?.version}:$it" }
        return RemoteScreenHeldKey(request.screen.sha256, lang, request.offering, surface)
    }

    private fun dropOtherSurfaces(key: RemoteScreenHeldKey) {
        if (key.surface != null) held.dropOtherSurfaces(key).forEach(::destroy)
    }

    private fun RemoteScreenRequest.forSomeone(): RemoteScreenRequest = if (person != null) this else copy(person = people.current)

    private fun isForThisPerson(screen: RemoteScreenSpec, person: RemoteScreenPerson?): Boolean = screen.surface == null || person == people.current

    private fun isForThisPerson(run: RemoteScreenRun): Boolean = isForThisPerson(run.plan.screen, run.person)

    public fun personChanged() {
        people.changed()
        aiSurfaces?.personChanged()
        held.dropLeft { !isForThisPerson(it) }.forEach(::destroy)
        setAside.forEach { (placement, card) -> dropSetAsideOfOthers(placement, card) }
        stackFlow.value.filterNot { isForThisPerson(it.run) }.forEach(::leaveWithThePerson)
        scope.launch { people.refreshVisible() }
    }

    private fun dropSetAsideOfOthers(placement: String, card: InlineCard) {
        if (!isForThisPerson(card.run) && setAside.remove(placement, card)) destroy(card.run)
    }

    private fun leaveWithThePerson(presentation: RemoteScreenShowing) {
        presentation.leftWithThePerson = true
        finish(presentation, RemoteScreenResult.CLOSED)
    }

    private fun shouldAskAgain(run: RemoteScreenRun): Boolean = run.hasFailedSurface && people.current.id != null

    private suspend fun canBeMadeAgain(run: RemoteScreenRun, request: RemoteScreenRequest): Boolean {
        if (!run.hasFailedSurface) return false
        val surface = request.screen.surface?.request(lang(), request.facts) ?: return false
        return withTimeoutOrNull(SURFACE_LOOKUP_WAIT_MILLIS) { aiSurfaces?.hasFinished(request.screen.sha256, surface) } ?: false
    }

    override suspend fun prepareSurface(request: RemoteScreenRequest): Boolean {
        val screen = request.screen
        val spec = screen.surface ?: return false
        if (!RemoteScreenHostRules.hostFits(screen.minHost)) return false
        return aiSurfaces?.prepare(screen.sha256, spec.request(lang(), request.facts), request.forSomeone().person?.id) ?: false
    }

    private suspend fun compose(plan: RemoteScreenPlan): AiSurfaceReading? {
        val spec = plan.screen.surface ?: return null
        val person = plan.request.person
        if (!isForThisPerson(plan.screen, person)) return null
        val reading = aiSurfaces?.open(plan.screen.sha256, spec.request(lang(), plan.facts), person?.id) ?: return null
        try {
            reading.awaitLookup(SURFACE_LOOKUP_WAIT_MILLIS)
        } catch (error: Throwable) {
            reading.stop()
            throw error
        }
        return reading
    }

    private suspend fun prepareRun(plan: RemoteScreenPlan, make: (RemoteScreenPlan) -> RemoteScreenSurface, hold: RemoteScreenHold?): RemoteScreenRun {
        val reading = compose(plan)
        try {
            val content = plan.screen.surface?.let { reading?.progress?.value?.content ?: AiSurfaceContent(AiSurfaceState.FAILED) }
            val session = session(plan, content).also { it.holding = hold != null }
            return RemoteScreenRun(
                this, session, make(plan), scope, RemoteScreenTimings(plan.registeredAtMs, preparedAtMs = plan.preparedAtMs), hold, reading,
            )
        } catch (error: Throwable) {
            reading?.stop()
            throw error
        }
    }

    internal fun composeTurn(plan: RemoteScreenPlan, request: AiSurfaceRequest, person: RemoteScreenPerson?): AiSurfaceReading? =
        if (isForThisPerson(plan.screen, person)) aiSurfaces?.open(plan.screen.sha256, request, person?.id) else null

    internal fun reportSurface(call: String) {
        aiSurfaces?.report(call)
    }

    override suspend fun present(request: RemoteScreenRequest, registeredAtMs: Long, presented: (RemoteScreenPresented) -> Unit): RemoteScreenResult {
        lastPaywallClose = null
        val result = CompletableDeferred<RemoteScreenResult>()
        val opened = show(request, registeredAtMs, presented, over = false) { result.complete(it) }
        opened.failure?.let { reason ->
            if (reason != RemoteScreenFallbackReason.NO_PRESENTER) scope.launch { heldRun(request) }
            return RemoteScreenResult.SKIPPED
        }
        return result.await()
    }

    private class Opened(val showing: RemoteScreenShowing?, val failure: RemoteScreenFallbackReason?)

    private suspend fun show(
        asked: RemoteScreenRequest,
        registeredAtMs: Long,
        presented: (RemoteScreenPresented) -> Unit,
        over: Boolean,
        steps: Channel<PaywallStepEnd>? = null,
        onEnd: (RemoteScreenResult) -> Unit,
    ): Opened {
        val request = asked.forSomeone()
        val key = key(request)
        val lent = if (isForThisPerson(request.screen, request.person)) {
            lend(request, key, registeredAtMs, limitsWait = steps != null)
        } else {
            Lent(null, RemoteScreenRender.FALLBACK, RemoteScreenHeldMiss.KEY_MISMATCH)
        }
        val trace = RemoteScreenTrace(lent.render, lent.miss, presented)
        val run = lent.run
        if (run == null) {
            val reason = lent.reason ?: RemoteScreenFallbackReason.FAILED
            trace.fellBack(request.screen.id, reason)
            return Opened(null, reason)
        }
        val showing = RemoteScreenShowing(
            run, trace, key, registeredAtMs, if (steps == null) NOT_READY_WAIT_MILLIS else RemoteScreenHostRules.READY_TIMEOUT_MILLIS, onEnd,
        )
        if (steps != null) wire(run, steps) else {
            run.onClose = { result -> finish(showing, result) }
            run.onGone = { finish(showing, RemoteScreenResult.SKIPPED) }
        }
        if (push(showing, over)) {
            if (!isForThisPerson(run)) leaveWithThePerson(showing)
            return Opened(showing, null)
        }
        unwire(run)
        giveBack(run, key)
        trace.fellBack(run.plan.screen.id, RemoteScreenFallbackReason.NO_PRESENTER)
        return Opened(null, RemoteScreenFallbackReason.NO_PRESENTER)
    }

    private suspend fun lend(request: RemoteScreenRequest, key: RemoteScreenHeldKey, registeredAtMs: Long, limitsWait: Boolean): Lent {
        val making = building[key]
        if (!limitsWait) {
            making?.await()
        } else if (making != null && withTimeoutOrNull(RemoteScreenHostRules.READY_TIMEOUT_MILLIS) { making.join() } == null) {
            return Lent(null, RemoteScreenRender.FALLBACK, RemoteScreenHeldMiss.FAILED, RemoteScreenFallbackReason.NOT_READY)
        }
        dropOtherSurfaces(key)
        val lent = held.lend(key)
        val item = lent.item
        if (item != null && !item.isDone && !item.surface.isGone && isForThisPerson(item) && !canBeMadeAgain(item, request)) {
            item.take(request, registeredAtMs)
            return Lent(item, RemoteScreenRender.PREPARED, RemoteScreenHeldMiss.NONE)
        }
        if (item != null) {
            held.giveBack(key).forEach(::destroy)
            held.remove(key, RemoteScreenHeldMiss.FAILED)?.let(::destroy)
        }
        val miss = if (item == null) lent.miss else RemoteScreenHeldMiss.FAILED
        val make = surfaces ?: return Lent(null, RemoteScreenRender.FALLBACK, miss, RemoteScreenFallbackReason.NO_PRESENTER)
        val run = start(request, registeredAtMs, make, recordFailures = true)
            ?: return Lent(null, RemoteScreenRender.FALLBACK, miss, RemoteScreenFallbackReason.FAILED)
        held.lendNew(run, key).forEach(::destroy)
        return Lent(run, RemoteScreenRender.OPENED, miss)
    }

    private suspend fun start(
        request: RemoteScreenRequest,
        registeredAtMs: Long,
        make: (RemoteScreenPlan) -> RemoteScreenSurface,
        recordFailures: Boolean,
        fetchesMissing: Boolean = false,
    ): RemoteScreenRun? {
        val hold = RemoteScreenHold()
        val plan = (open(request, registeredAtMs, hold, fetchesMissing) as? RemoteScreenOpen.Ready)?.plan
        if (plan == null) {
            if (recordFailures) hold.records.filterIsInstance<RemoteScreenHold.Record.Event>().forEach { record(it.event) }
            return null
        }
        return withContext(callbacks) {
            val run = prepareRun(plan, make, hold)
            try {
                run.start()
            } catch (error: Throwable) {
                run.stopComposing()
                throw error
            }
            run
        }
    }

    public fun sheetStarted(presentation: RemoteScreenShowing) {
        val trace = presentation.trace
        if (trace.presentAtMs == null) trace.presentAtMs = clock.millis()
    }

    public suspend fun awaitReady(presentation: RemoteScreenShowing): Boolean {
        val run = presentation.run
        val trace = presentation.trace
        val deadline = (trace.presentAtMs ?: clock.millis()) + presentation.readyWaitMillis
        val ready = run.waitReady(deadline)
        if (presentation.finished.get()) return false
        if (!ready) {
            trace.fellBack(run.plan.screen.id, RemoteScreenFallbackReason.NOT_READY)
            finish(presentation, RemoteScreenResult.SKIPPED)
            return false
        }
        if (trace.readyAtMs == null) trace.readyAtMs = clock.millis()
        run.reveal(presentation.registeredAtMs, prepared = trace.isPrepared)
        reportShown(presentation)
        return true
    }

    public fun sheetUp(presentation: RemoteScreenShowing) {
        val trace = presentation.trace
        if (trace.presentedAtMs == null) trace.presentedAtMs = clock.millis()
        reportShown(presentation)
    }

    private fun reportShown(presentation: RemoteScreenShowing) {
        val trace = presentation.trace
        if (trace.readyAtMs != null && trace.presentedAtMs != null) trace.shown(presentation.plan.screen.id)
    }

    public suspend fun visible(placement: String, source: String? = null, facts: Map<String, CampaignValue> = emptyMap()) {
        visibleResolver(placement, source, facts)?.let { hold(it) }
    }

    public suspend fun whileVisible(placement: String, source: String? = null, facts: Map<String, CampaignValue> = emptyMap()) {
        people.versions.collectLatest { visible(placement, source, facts) }
    }

    public fun dropHeld() {
        held.dropAll().forEach(::destroy)
    }

    override fun dropStale(keeping: Set<String>) {
        held.keepOnly(keeping).forEach(::destroy)
    }

    override suspend fun prefetch(screens: Collection<RemoteScreenSpec>) {
        val hashes = screens.map { it.sha256 }.toSet()
        bundleFetcher?.let { bundles.prefetch(hashes, it) }
        bundles.prune(hashes)
        aiSurfaces?.keepOnly(hashes)
    }

    override suspend fun hold(request: RemoteScreenRequest) {
        heldRun(request)?.takeUnless { it.isReady }?.outcome()
    }

    internal suspend fun heldRun(request: RemoteScreenRequest): RemoteScreenRun? = scope.async { buildHeld(request.forSomeone()) }.await()

    private suspend fun buildHeld(request: RemoteScreenRequest): RemoteScreenRun? {
        val make = surfaces ?: return null
        if (request.screen.kind.isInline || !isForThisPerson(request.screen, request.person)) return null
        val key = key(request)
        held.seen(key)
        dropOtherSurfaces(key)
        building[key]?.let { return it.await() }
        held.item(key)?.let { run ->
            if (held.isLent(key)) return run
            if (!run.isDone && !run.surface.isGone && !shouldAskAgain(run) && isForThisPerson(run)) {
                run.update(request.facts, purchases.products(request.offering), request.paywall?.offer, request.showsCloseButton)
                return run
            }
            if (held.item(key) === run) held.remove(key, RemoteScreenHeldMiss.FAILED)?.let(::destroy)
        }
        val built = CompletableDeferred<RemoteScreenRun?>()
        building.putIfAbsent(key, built)?.let { return it.await() }
        var run = try {
            start(request, clock.millis(), make, recordFailures = false, fetchesMissing = true)
        } catch (error: Throwable) {
            built.complete(null)
            building.remove(key, built)
            throw error
        }
        if (run == null) {
            held.remove(key, RemoteScreenHeldMiss.FAILED)
        } else {
            val kept = run
            held.keep(kept, key).forEach(::destroy)
            if (isForThisPerson(kept)) {
                scope.launch {
                    if (!kept.outcome() && held.item(key) === kept && !held.isLent(key)) held.remove(key, RemoteScreenHeldMiss.FAILED)?.let(::destroy)
                }
            } else {
                held.remove(key, RemoteScreenHeldMiss.KEY_MISMATCH)?.let(::destroy)
                run = null
            }
        }
        built.complete(run)
        building.remove(key, built)
        return run
    }

    private suspend fun giveBack(run: RemoteScreenRun, key: RemoteScreenHeldKey) {
        val unfinished = run.hasUnfinishedSurface || shouldAskAgain(run) || !isForThisPerson(run)
        if (!unfinished) run.reset()
        held.giveBack(key).forEach(::destroy)
        val failed = unfinished || run.isDone || run.surface.isGone || !isForThisPerson(run)
        if (failed && held.item(key) === run) held.remove(key, RemoteScreenHeldMiss.FAILED)?.let(::destroy)
    }

    private fun destroy(run: RemoteScreenRun) {
        run.stop()
        onMain { run.surface.destroy() }
    }

    internal fun onMain(block: () -> Unit) {
        scope.launch(callbacks) { block() }
    }

    public suspend fun openInline(
        placement: String,
        height: ClosedFloatingPointRange<Double>,
        facts: Map<String, CampaignValue> = emptyMap(),
    ): RemoteScreenOpen = inlineResolver(placement, facts)?.let { open(it.copy(inlineHeight = height)) } ?: RemoteScreenOpen.Skipped

    public suspend fun open(request: RemoteScreenRequest, registeredAtMs: Long = clock.millis()): RemoteScreenOpen =
        open(request, registeredAtMs, hold = null, fetchesMissing = false)

    private suspend fun open(request: RemoteScreenRequest, registeredAtMs: Long, hold: RemoteScreenHold?, fetchesMissing: Boolean): RemoteScreenOpen {
        val products = if (request.screen.kind.isInline) CompletableDeferred(emptyList()) else scope.async { purchases.products(request.offering) }
        return resolve(request.forSomeone(), request.screen, products, registeredAtMs, emptySet(), hold, fetchesMissing)
    }

    public suspend fun fallback(plan: RemoteScreenPlan): RemoteScreenOpen {
        val next = plan.request.screens[plan.screen.fallback] ?: return RemoteScreenOpen.Skipped
        return resolve(plan.request, next, plan.products, plan.registeredAtMs, plan.tried + plan.screen.id)
    }

    public suspend fun load(first: RemoteScreenPlan, surface: (RemoteScreenPlan) -> RemoteScreenSurface): RemoteScreenRun? {
        var plan = first
        while (true) {
            val run = prepareRun(plan, surface, hold = null)
            val isReady = try {
                run.load()
            } catch (error: Throwable) {
                run.stop()
                run.surface.destroy()
                throw error
            }
            if (isReady) return run
            run.stop()
            run.surface.destroy()
            plan = when (val next = fallback(plan)) {
                is RemoteScreenOpen.Ready -> next.plan
                RemoteScreenOpen.Skipped -> return null
            }
        }
    }

    public suspend fun whileInline(
        placement: String,
        height: ClosedFloatingPointRange<Double>,
        textScale: () -> Double = { 1.0 },
        facts: suspend () -> Map<String, CampaignValue> = { emptyMap() },
        factChanges: Flow<Map<String, CampaignValue>> = emptyFlow(),
        surface: (RemoteScreenPlan) -> RemoteScreenSurface,
        show: (RemoteScreenRun?) -> Unit,
    ) {
        val latest = MutableStateFlow<Map<String, CampaignValue>?>(null)
        coroutineScope {
            val reading = launch { factChanges.collect { latest.value = it } }
            InlineSlot(this@RemoteScreenHost, placement, facts, latest, surface, show) { it.inlineHeight(height, textScale()) }.run()
            reading.cancel()
        }
    }

    private class InlineCard(val run: RemoteScreenRun, val given: Map<String, CampaignValue>, val lang: String) {
        val closed = CompletableDeferred<Unit>()
        val isClosed: Boolean get() = closed.isCompleted || run.isDone

        fun reads(facts: Map<String, CampaignValue>, otherThan: Map<String, CampaignValue> = given): Boolean =
            run.plan.screen.facts.any { facts[it] != otherThan[it] }
    }

    private enum class InlineEnd { PERSON_LEFT, NEW_FACTS }

    private class InlineSlot(
        private val host: RemoteScreenHost,
        private val placement: String,
        private val facts: suspend () -> Map<String, CampaignValue>,
        private val latest: MutableStateFlow<Map<String, CampaignValue>?>,
        private val surface: (RemoteScreenPlan) -> RemoteScreenSurface,
        private val show: (RemoteScreenRun?) -> Unit,
        private val heightOf: (RemoteScreenSpec) -> ClosedFloatingPointRange<Double>,
    ) {
        private val people = host.people
        private var last: RemoteScreenRequest? = null
        private var shown: InlineCard? = null
        private var made: InlineCard? = null
        private var wasSetAside = false

        suspend fun run() {
            try {
                while (true) {
                    val card = cardSetAside() ?: firstCard() ?: return
                    present(card)
                    if (!stayUpToDate()) return
                    leave()
                }
            } catch (left: CancellationException) {
                setAside()
                throw left
            } finally {
                made?.let(::destroy)
                leave()
            }
        }

        private fun cardSetAside(): InlineCard? {
            val card = host.setAside.remove(placement) ?: return null
            if (!card.isClosed && host.isForThisPerson(card.run)) {
                last = card.run.plan.request
                if (!card.run.surface.isGone && card.lang == host.lang()) return card
                wasSetAside = true
            }
            destroy(card)
            return null
        }

        private fun setAside() {
            val card = shown?.takeIf { it.run.plan.screen.surface != null && !it.isClosed && host.isForThisPerson(it.run) } ?: return
            shown = null
            show(null)
            host.setAside.put(placement, card)?.let(::destroy)
            host.dropSetAsideOfOthers(placement, card)
        }

        private suspend fun firstCard(): InlineCard? {
            while (true) {
                val version = people.versions.value
                latest.value = null
                make(facts())
                made?.let { return it }
                if (people.versions.value == version) return null
            }
        }

        private suspend fun make(given: Map<String, CampaignValue>) {
            val request = host.inlineRequest(last, placement, given)?.let { it.copy(inlineHeight = heightOf(it.screen), replacesShown = shown != null || wasSetAside) }
            val plan = (request?.let { host.open(it) } as? RemoteScreenOpen.Ready)?.plan ?: return
            last = plan.request
            val lang = host.lang()
            made = host.load(plan) { surface(it) }?.let { InlineCard(it, given, lang) }
        }

        private fun present(card: InlineCard) {
            val before = shown
            shown = card
            made = null
            wasSetAside = false
            card.run.onClose = { close(card) }
            card.run.onGone = { close(card) }
            show(card.run.takeIf(host::isForThisPerson))
            before?.let(::destroy)
        }

        private fun close(card: InlineCard) {
            card.closed.complete(Unit)
            show(null)
        }

        private fun leave() {
            val card = shown ?: return
            shown = null
            show(null)
            destroy(card)
        }

        private fun destroy(card: InlineCard) {
            card.run.onClose = {}
            card.run.onGone = {}
            card.run.stop()
            card.run.surface.destroy()
        }

        private suspend fun stayUpToDate(): Boolean {
            while (true) {
                val card = shown ?: return false
                if (card.run.plan.screen.surface == null) awaitCancellation()
                if (untilOutdated(card) == InlineEnd.PERSON_LEFT) return !card.isClosed
                val hasNext = makeWhileShown(card)
                if (card.isClosed || card.run.isAnswering || !host.isForThisPerson(card.run)) {
                    made?.let(::destroy)
                    made = null
                    continue
                }
                if (!hasNext) return false
                made?.let(::present)
            }
        }

        private suspend fun untilOutdated(card: InlineCard): InlineEnd = merge(
            people.versions.filter { !host.isForThisPerson(card.run) }.map { InlineEnd.PERSON_LEFT },
            latest.filterNotNull().filter { !card.isClosed && !card.run.isAnswering && card.reads(it) }.map { InlineEnd.NEW_FACTS },
        ).first()

        private suspend fun makeWhileShown(card: InlineCard): Boolean = coroutineScope {
            val making = async { makeWithLatest(card) }
            val leaving = launch {
                people.versions.first { !host.isForThisPerson(card.run) }
                show(null)
                making.cancel()
            }
            val closing = launch {
                card.closed.await()
                making.cancel()
            }
            try {
                making.await()
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                false
            } finally {
                leaving.cancel()
                closing.cancel()
            }
        }

        private suspend fun makeWithLatest(card: InlineCard): Boolean {
            while (true) {
                val given = latest.value ?: card.given
                make(given)
                if (made != null) return true
                if (!card.reads(latest.value ?: given, otherThan = given)) return false
            }
        }
    }

    private suspend fun inlineRequest(last: RemoteScreenRequest?, placement: String, facts: Map<String, CampaignValue>): RemoteScreenRequest? {
        val again = people.inlineAgain
        return if (last == null || again == null) inlineResolver(placement, facts) else again(last, facts)
    }

    internal suspend fun replay(hold: RemoteScreenHold, shown: RemoteScreenHostMachine, timings: RemoteScreenTimings, paywall: List<RemoteScreenEvent>) {
        for (held in hold.records) {
            when (held) {
                is RemoteScreenHold.Record.Event -> record(held.event)
                is RemoteScreenHold.Record.Step -> {
                    val opened = held.session === shown && held.step.previous == RemoteScreenHostPhase.LOADING && held.step.phase == RemoteScreenHostPhase.SHOWN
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

    private fun retargeted(event: RemoteScreenEvent, plan: RemoteScreenPlan): RemoteScreenEvent {
        if (event.name != "screen_shown") return event
        return RemoteScreenEvent(event.name, JsonObject(event.params + mapOf(
            "placement" to JsonPrimitive(plan.request.placement),
            "campaign" to JsonPrimitive(plan.request.campaign),
            "price_tier" to JsonPrimitive(plan.request.priceTier),
            "set_version" to JsonPrimitive(plan.request.setVersion),
        )))
    }

    private suspend fun resolve(
        request: RemoteScreenRequest,
        first: RemoteScreenSpec,
        products: Deferred<List<RemoteScreenProduct>>,
        registeredAtMs: Long,
        triedBefore: Set<String>,
        hold: RemoteScreenHold? = null,
        fetchesMissing: Boolean = false,
    ): RemoteScreenOpen = withContext(Dispatchers.IO) {
        var screen = first
        val tried = triedBefore.toMutableSet()
        while (tried.add(screen.id)) {
            val failure = if (!RemoteScreenHostRules.hostFits(screen.minHost)) {
                RemoteScreenFailure.HOST_TOO_OLD
            } else {
                when (val opened = openBundle(screen.sha256, fetchesMissing)) {
                    is RemoteScreenBundleOpen.Failed -> opened.reason
                    is RemoteScreenBundleOpen.Ready -> if (screen.kind == RemoteScreenKind.PAYWALL && products.await().isEmpty()) {
                        RemoteScreenFailure.NO_PRODUCTS
                    } else {
                        return@withContext RemoteScreenOpen.Ready(
                            RemoteScreenPlan(request, screen, opened.file, products, registeredAtMs, clock.millis(), tried),
                        )
                    }
                }
            }
            val failed = RemoteScreenEvents.failed(screen.id, failure)
            if (hold != null) hold.records += RemoteScreenHold.Record.Event(failed) else record(failed)
            screen = request.screens[screen.fallback] ?: return@withContext RemoteScreenOpen.Skipped
        }
        RemoteScreenOpen.Skipped
    }

    private suspend fun openBundle(sha256: String, fetchesMissing: Boolean): RemoteScreenBundleOpen {
        val opened = bundles.open(sha256)
        val fetcher = bundleFetcher
        if (!fetchesMissing || fetcher == null || opened !is RemoteScreenBundleOpen.Failed || opened.reason != RemoteScreenFailure.BUNDLE_MISSING) return opened
        bundles.prefetch(listOf(sha256), fetcher)
        return bundles.open(sha256)
    }

    public fun closeCorner(plan: RemoteScreenPlan): RemoteScreenClose.Corner = RemoteScreenClose.corner(plan.screen.close, lang())

    public fun session(plan: RemoteScreenPlan, surface: AiSurfaceContent? = null): RemoteScreenHostMachine =
        RemoteScreenHostMachine(plan, lang(), region(), actions, urlHosts, purchases, paywallNth, clock, surface, applies, ::ask)

    public suspend fun step(session: RemoteScreenHostMachine, input: RemoteScreenHostInput): RemoteScreenHostStep {
        val step = session.step(input)
        recordStep(session, step, null)
        return step
    }

    internal suspend fun recordStep(session: RemoteScreenHostMachine, step: RemoteScreenHostStep, timings: RemoteScreenTimings?) {
        val before = step.previous
        if (before == RemoteScreenHostPhase.LOADING && step.phase == RemoteScreenHostPhase.SHOWN) {
            if (!session.plan.request.replacesShown) runCatching { onShown(session.plan.request) }
        }
        step.events.forEach { record(timings?.applied(it) ?: it) }
        step.paywallEvents.forEach(record)
        val close = step.effects.filterIsInstance<RemoteScreenHostEffect.Close>().firstOrNull()
        if (before == RemoteScreenHostPhase.SHOWN && step.phase == RemoteScreenHostPhase.CLOSED && close != null) {
            runCatching { onFinished(session.plan.request, close.how) }
        }
    }

    public fun finish(presentation: RemoteScreenShowing, result: RemoteScreenResult) {
        val trace = presentation.trace
        val neverReady = (result == RemoteScreenResult.SKIPPED || presentation.leftWithThePerson) && trace.readyAtMs == null
        if (neverReady) trace.fellBack(presentation.plan.screen.id, RemoteScreenFallbackReason.NO_PRESENTER) else trace.shown(presentation.plan.screen.id)
        remove(presentation)
        if (!presentation.finished.compareAndSet(false, true)) return
        unwire(presentation.run)
        lastPaywallClose = presentation.run.session.paywallClose.takeIf { result == RemoteScreenResult.CLOSED }
        scope.launch { giveBack(presentation.run, presentation.key) }
        presentation.onEnd(result)
    }

    override suspend fun seed(bundles: Map<String, ByteArray>) {
        this.bundles.seed(bundles)
    }

    override suspend fun openStep(request: RemoteScreenRequest, over: Boolean, presented: (RemoteScreenPresented) -> Unit): PaywallStepHandle {
        val steps = Channel<PaywallStepEnd>(Channel.UNLIMITED)
        val opened = show(request, clock.millis(), presented, over, steps) { result ->
            steps.trySend(if (result == RemoteScreenResult.SKIPPED) PaywallStepEnd.Failed else PaywallStepEnd.Closed(null))
        }
        if (opened.failure != null) steps.trySend(PaywallStepEnd.Failed)
        return PaywallStepHandle(steps, opened.showing)
    }

    override suspend fun reopenStep(handle: PaywallStepHandle, request: RemoteScreenRequest): Boolean {
        val presentation = handle.showing ?: return false
        if (presentation.finished.get()) return false
        val run = presentation.run
        if (run.session.phase != RemoteScreenHostPhase.SHOWN) {
            run.reset()
            wire(run, handle.steps)
            if (!run.waitReady(clock.millis() + RemoteScreenHostRules.READY_TIMEOUT_MILLIS)) {
                closeStep(handle)
                return false
            }
            run.reveal(clock.millis(), prepared = true)
        }
        run.take(request)
        return true
    }

    override suspend fun closeStep(handle: PaywallStepHandle): CampaignPaywallClose? {
        val presentation = handle.showing ?: return null
        remove(presentation)
        if (!presentation.finished.compareAndSet(false, true)) return null
        unwire(presentation.run)
        presentation.trace.shown(presentation.plan.screen.id)
        presentation.run.leave()
        val close = presentation.run.session.paywallClose
        scope.launch { giveBack(presentation.run, presentation.key) }
        return close
    }

    private fun wire(run: RemoteScreenRun, steps: Channel<PaywallStepEnd>) {
        run.onClose = { result ->
            steps.trySend(
                when (result) {
                    RemoteScreenResult.PURCHASED -> if (run.session.restored) PaywallStepEnd.Restored else PaywallStepEnd.Purchased
                    RemoteScreenResult.CLOSED -> PaywallStepEnd.Closed(run.session.paywallClose)
                    RemoteScreenResult.SKIPPED -> PaywallStepEnd.Closed(null)
                },
            )
        }
        run.onGone = { steps.trySend(PaywallStepEnd.Failed) }
        run.onNext = { name -> steps.trySend(PaywallStepEnd.Next(name)) }
        run.onOpenOffer = { steps.trySend(PaywallStepEnd.OpenOffer) }
    }

    private fun unwire(run: RemoteScreenRun) {
        run.onClose = {}
        run.onGone = {}
        run.onNext = {}
        run.onOpenOffer = {}
    }

    private suspend fun ask(apply: RemoteScreenApply): RemoteScreenApplyResult =
        scope.async(callbacks) { runCatching { onApply(apply) }.getOrDefault(RemoteScreenApplyResult.FAILED) }.await()

    internal fun act(name: String, args: JsonObject) {
        scope.launch(callbacks) { runCatching { onAction(name, args) } }
    }

    public companion object {
        public const val NOT_READY_WAIT_MILLIS: Long = 300
        private const val SURFACE_LOOKUP_WAIT_MILLIS: Long = 100
    }
}
