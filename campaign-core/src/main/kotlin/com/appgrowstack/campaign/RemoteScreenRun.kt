package com.appgrowstack.campaign

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

public data class RemoteScreenOrigin(val isMainFrame: Boolean, val origin: String) {
    public fun accepts(): Boolean = isMainFrame && origin.trimEnd('/') == RemoteScreenPage.ORIGIN
}

public interface RemoteScreenSurface {
    public val warm: Boolean
    public val isGone: Boolean get() = false
    public suspend fun start(run: RemoteScreenRun)
    public suspend fun deliver(message: String)
    public fun pause() {}
    public fun resume() {}
    public fun openUrl(url: String)
    public fun haptic(kind: String)
    public fun destroy()
}

public data class RemoteScreenTimings(
    val registeredAtMs: Long,
    val preparedAtMs: Long? = null,
    val webViewAtMs: Long? = null,
    val pageAtMs: Long? = null,
    val bridgeAtMs: Long? = null,
    val readyAtMs: Long? = null,
    val warm: Boolean = false,
    val prepared: Boolean = false,
) {
    private fun since(at: Long?) = at?.let { JsonPrimitive(maxOf(0L, it - registeredAtMs)) } ?: JsonNull

    public val props: Map<String, kotlinx.serialization.json.JsonElement>
        get() = linkedMapOf(
            "prepare_ms" to since(preparedAtMs),
            "webview_ms" to since(webViewAtMs),
            "page_ms" to since(pageAtMs),
            "bridge_ms" to since(bridgeAtMs),
            "ready_ms" to since(readyAtMs),
            "warm" to JsonPrimitive(warm),
            "prepared" to JsonPrimitive(prepared),
        )

    public fun applied(event: RemoteScreenEvent): RemoteScreenEvent =
        if (event.name != "screen_shown") event else RemoteScreenEvent(event.name, JsonObject(event.params + props))
}

public class RemoteScreenRun internal constructor(
    private val screens: RemoteScreenHost,
    public val session: RemoteScreenHostMachine,
    public val surface: RemoteScreenSurface,
    private val scope: CoroutineScope,
    timings: RemoteScreenTimings,
    private var hold: RemoteScreenHold? = null,
    internal val reading: AiSurfaceReading? = null,
) {
    private var shown = CompletableDeferred<Double?>()
    private var failed = CompletableDeferred<Unit>()
    private val startedAt = screens.clock.millis()
    private var timeout: Job? = null
    private var composing: Job? = null
    @Volatile private var stoppedComposing = false
    @Volatile private var answeredAtMs: Long? = null
    private val turns = ConcurrentHashMap<Int, Turn>()

    private class Turn(val reading: AiSurfaceReading, val following: Job)
    private val pushing = Mutex()

    public var timings: RemoteScreenTimings = timings
        private set
    public var height: Double? = null
        private set
    public var onClose: (RemoteScreenResult) -> Unit = {}
    public var onGone: () -> Unit = {}
    public var onNext: (String) -> Unit = {}
    public var onOpenOffer: () -> Unit = {}

    internal val person: RemoteScreenPerson? = session.plan.request.person

    public val plan: RemoteScreenPlan get() = session.plan
    public val isHeld: Boolean get() = hold != null
    public val isReady: Boolean get() = session.phase == RemoteScreenHostPhase.SHOWN
    public val isDone: Boolean get() = session.phase == RemoteScreenHostPhase.CLOSED || session.phase == RemoteScreenHostPhase.FAILED

    internal val hasFailedSurface: Boolean get() = reading != null && session.surface?.state == AiSurfaceState.FAILED
    internal val hasUnfinishedSurface: Boolean get() = stoppedComposing && session.surface?.state == AiSurfaceState.LIVE

    internal val isAnswering: Boolean
        get() = !isDone && (session.isApplying || answeredAtMs?.let { screens.clock.millis() - it < RemoteScreenHostRules.ANSWERING_MILLIS } ?: false)

    private fun at(): Long = maxOf(0L, screens.clock.millis() - startedAt)

    public fun context(): JsonObject = session.contextNow()

    public suspend fun receive(text: String, origin: RemoteScreenOrigin): String? {
        if (!origin.accepts()) return null
        if (timings.bridgeAtMs == null) timings = timings.copy(bridgeAtMs = screens.clock.millis())
        return withContext(NonCancellable) { input(RemoteScreenHostInput.Message(at(), text)) }
    }

    public fun pageLoaded() {
        if (timings.pageAtMs == null) timings = timings.copy(pageAtMs = screens.clock.millis())
    }

    public fun broken() {
        scope.launch { input(RemoteScreenHostInput.Broken(at())) }
    }

    public fun gone() {
        if (session.phase == RemoteScreenHostPhase.SHOWN) onGone() else broken()
    }

    public fun close(how: RemoteScreenCloseHow) {
        scope.launch { input(RemoteScreenHostInput.NativeClose(at(), how)) }
    }

    internal suspend fun leave() {
        if (!isDone) input(RemoteScreenHostInput.NativeClose(at(), RemoteScreenCloseHow.ACTION))
    }

    public fun expire() {
        scope.launch { input(RemoteScreenHostInput.Expire(at())) }
    }

    public fun backgrounded() {
        scope.launch { input(RemoteScreenHostInput.Background(at())) }
    }

    public suspend fun update(
        facts: Map<String, JsonPrimitive>,
        products: List<RemoteScreenProduct>,
        offer: RemoteScreenOffer? = session.plan.offer,
        closable: Boolean = session.plan.closable,
    ) {
        if (!session.changes(facts, products, offer, closable)) return
        input(RemoteScreenHostInput.Update(at(), facts, products, offer, closable))
    }

    public suspend fun waitReady(untilMs: Long): Boolean {
        if (isReady) return true
        if (isDone) return false
        val ready = shown
        val gone = failed
        return withTimeoutOrNull(maxOf(0L, untilMs - screens.clock.millis())) {
            select<Boolean> {
                ready.onAwait { true }
                gone.onAwait { false }
            }
        } ?: isReady
    }

    internal suspend fun load(): Boolean {
        start()
        return outcome()
    }

    internal suspend fun outcome(): Boolean {
        val ready = shown
        val gone = failed
        return select {
            ready.onAwait { true }
            gone.onAwait { false }
        }
    }

    internal suspend fun start() {
        timings = timings.copy(webViewAtMs = screens.clock.millis(), warm = surface.warm)
        surface.start(this)
        armTimeout()
        startComposing()
        val products = plan.products
        if (!products.isCompleted) scope.launch { products.await().let { input(RemoteScreenHostInput.Update(at(), plan.facts, it, plan.offer, plan.closable)) } }
    }

    internal suspend fun take(request: RemoteScreenRequest, registeredAtMs: Long = plan.registeredAtMs) {
        session.retarget(plan.copy(request = request.updated(plan.facts, plan.offer, plan.closable), registeredAtMs = registeredAtMs))
        update(request.facts, plan.products.await(), request.paywall?.offer, request.showsCloseButton)
    }

    internal suspend fun reset() {
        if (session.phase != RemoteScreenHostPhase.CLOSED) return
        screens.onMain { surface.pause() }
        hold = RemoteScreenHold()
        session.holding = true
        timings = RemoteScreenTimings(screens.clock.millis(), warm = true)
        shown = CompletableDeferred()
        failed = CompletableDeferred()
        height = null
        answeredAtMs = null
        onClose = {}
        onGone = {}
        onNext = {}
        onOpenOffer = {}
        input(RemoteScreenHostInput.Reset(at()))
        giveUpUnfinishedSurface()
        armTimeout()
    }

    internal fun stop() {
        timeout?.cancel()
        stopComposing()
    }

    public fun stopComposing() {
        turns.values.forEach { it.reading.stop(); it.following.cancel() }
        turns.clear()
        if (reading == null) return
        stoppedComposing = true
        reading.stop()
        composing?.cancel()
    }

    private fun startComposing() {
        val reading = reading ?: return
        if (isDone || session.surface?.state != AiSurfaceState.LIVE) return
        composing = follow(reading, turn = null)
    }

    private fun follow(reading: AiSurfaceReading, turn: Int?): Job = scope.launch {
        reading.progress.transformWhile { emit(it.content); !it.isOver }.collect { content ->
            val before = if (turn == null) session.surface else session.surface?.turns?.get(turn)
            val arrived = content.operations.drop(before?.operations.orEmpty().size)
            if (arrived.isNotEmpty() || content.state != AiSurfaceState.LIVE) {
                input(RemoteScreenHostInput.Surface(at(), AiSurfaceContent(content.state, arrived), turn))
            }
        }
    }

    private suspend fun ask(turn: RemoteScreenHostEffect.Turn) {
        val first = reading?.call
        val asked = first?.let { AiSurfaceTurn(turn.step, turn.answers, thread = it, after = callBefore(turn.answers) ?: it) }
        val answer = asked?.let { screens.composeTurn(plan, reading.request.copy(turn = it), person) }
        if (answer == null) {
            input(RemoteScreenHostInput.Surface(at(), AiSurfaceContent(AiSurfaceState.FAILED), turn.n))
        } else {
            turns[turn.n] = Turn(answer, follow(answer, turn.n))
        }
    }

    private fun callBefore(answers: JsonObject): String? = turns.values.map { it.reading }
        .filter { it.call != null && it.earlierAnswers.size < answers.size && it.earlierAnswers.all { (name, value) -> answers[name] == value } }
        .maxByOrNull { it.earlierAnswers.size }?.call

    private val AiSurfaceReading.earlierAnswers: JsonObject get() = request.turn?.answers ?: JsonObject(emptyMap())

    private suspend fun giveUpUnfinishedSurface() {
        if (hasUnfinishedSurface) input(RemoteScreenHostInput.Surface(at(), AiSurfaceContent(AiSurfaceState.FAILED)))
    }

    private suspend fun advance(input: RemoteScreenHostInput): RemoteScreenHostStep = when (input) {
        is RemoteScreenHostInput.Update, is RemoteScreenHostInput.Surface, is RemoteScreenHostInput.Reset -> pushing.withLock {
            session.step(input).also { step -> step.push?.let { surface.deliver(it.json.toString()) } }
        }
        else -> session.step(input)
    }

    private fun armTimeout() {
        timeout?.cancel()
        if (session.phase != RemoteScreenHostPhase.LOADING) return
        val started = session.startedAtMs
        timeout = scope.launch {
            delay(maxOf(0L, RemoteScreenHostRules.READY_TIMEOUT_MILLIS - (at() - started)))
            input(RemoteScreenHostInput.Tick(maxOf(at(), started + RemoteScreenHostRules.READY_TIMEOUT_MILLIS)))
        }
    }

    internal suspend fun reveal(registeredAtMs: Long, prepared: Boolean) {
        val held = hold ?: return
        hold = null
        timings = timings.copy(registeredAtMs = registeredAtMs, readyAtMs = screens.clock.millis(), prepared = prepared)
        val paywall = session.reveal(at())
        screens.replay(held, session, timings, paywall)
        screens.onMain { surface.resume() }
    }

    private suspend fun input(input: RemoteScreenHostInput): String? {
        val wasHeld = hold != null
        val step = advance(input)
        if (isDone) stopComposing()
        if (step.effects.any { it is RemoteScreenHostEffect.Apply || it is RemoteScreenHostEffect.Turn } || step.events.any(::isAnswer)) answeredAtMs = screens.clock.millis()
        if (step.previous == RemoteScreenHostPhase.LOADING && step.phase == RemoteScreenHostPhase.SHOWN) timings = timings.copy(readyAtMs = screens.clock.millis())
        val held = hold.takeIf { wasHeld }
        if (held != null) held.records += RemoteScreenHold.Record.Step(session, step) else screens.recordStep(session, step, timings)
        for (effect in step.effects) {
            if (held != null && effect.waitsForSight) continue
            when (effect) {
                is RemoteScreenHostEffect.Show -> {
                    height = effect.height
                    shown.complete(effect.height)
                }
                is RemoteScreenHostEffect.Close -> onClose(effect.result)
                is RemoteScreenHostEffect.Action -> screens.act(effect.name, effect.args)
                is RemoteScreenHostEffect.OpenUrl -> runCatching { surface.openUrl(effect.url) }
                is RemoteScreenHostEffect.Haptic -> surface.haptic(effect.kind)
                is RemoteScreenHostEffect.Fallback -> failed.complete(Unit)
                is RemoteScreenHostEffect.Next -> onNext(effect.name)
                RemoteScreenHostEffect.OpenOffer -> onOpenOffer()
                is RemoteScreenHostEffect.Report -> (if (effect.turn == null) reading else turns[effect.turn]?.reading)?.call?.let(screens::reportSurface)
                is RemoteScreenHostEffect.Turn -> ask(effect)
                is RemoteScreenHostEffect.Purchase, RemoteScreenHostEffect.Restore, is RemoteScreenHostEffect.Apply -> Unit
            }
        }
        if (input is RemoteScreenHostInput.Expire && step.previous == RemoteScreenHostPhase.SHOWN && step.phase == RemoteScreenHostPhase.CLOSED) onClose(RemoteScreenResult.SKIPPED)
        if (step.phase != RemoteScreenHostPhase.LOADING) timeout?.cancel()
        return step.reply
    }

    private fun isAnswer(event: RemoteScreenEvent): Boolean = event.name == "screen_action" && event.params["action"] == JsonPrimitive("surface_answer")
}

internal class RemoteScreenHold {
    sealed interface Record {
        data class Event(val event: RemoteScreenEvent) : Record
        data class Step(val session: RemoteScreenHostMachine, val step: RemoteScreenHostStep) : Record
    }

    val records: MutableList<Record> = java.util.concurrent.CopyOnWriteArrayList()
}

private val RemoteScreenHostEffect.waitsForSight: Boolean
    get() = this is RemoteScreenHostEffect.Action || this is RemoteScreenHostEffect.OpenUrl || this is RemoteScreenHostEffect.Haptic ||
        this is RemoteScreenHostEffect.Report || this is RemoteScreenHostEffect.Turn
