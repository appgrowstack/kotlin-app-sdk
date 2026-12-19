package com.appgrowstack.screens

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

public data class ScreenOrigin(val isMainFrame: Boolean, val origin: String) {
    public fun accepts(): Boolean = isMainFrame && origin.trimEnd('/') == ScreenPage.ORIGIN
}

public interface ScreenSurface {
    public val warm: Boolean
    public val isGone: Boolean get() = false
    public suspend fun start(run: ScreenRun)
    public suspend fun deliver(message: String)
    public fun pause() {}
    public fun resume() {}
    public fun openUrl(url: String)
    public fun haptic(kind: String)
    public fun destroy()
}

public data class ScreenTimings(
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

    public fun applied(event: ScreenEvent): ScreenEvent =
        if (event.name != "screen_shown") event else ScreenEvent(event.name, JsonObject(event.params + props))
}

public class ScreenRun internal constructor(
    private val screens: RemoteScreens,
    public val session: ScreenSession,
    public val surface: ScreenSurface,
    private val scope: CoroutineScope,
    timings: ScreenTimings,
    private var hold: ScreenHold? = null,
) {
    private var shown = CompletableDeferred<Double?>()
    private var failed = CompletableDeferred<Unit>()
    private val startedAt = screens.clock.millis()
    private var timeout: Job? = null

    public var timings: ScreenTimings = timings
        private set
    public var height: Double? = null
        private set
    public var onClose: (ScreenResult) -> Unit = {}
    public var onGone: () -> Unit = {}
    public var onNext: (String) -> Unit = {}
    public var onOpenOffer: () -> Unit = {}

    public val plan: ScreenPlan get() = session.plan
    public val isHeld: Boolean get() = hold != null
    public val isReady: Boolean get() = session.phase == ScreenPhase.SHOWN
    public val isDone: Boolean get() = session.phase == ScreenPhase.CLOSED || session.phase == ScreenPhase.FAILED

    private fun at(): Long = maxOf(0L, screens.clock.millis() - startedAt)

    public fun context(): JsonObject = session.contextNow()

    public suspend fun receive(text: String, origin: ScreenOrigin): String? {
        if (!origin.accepts()) return null
        if (timings.bridgeAtMs == null) timings = timings.copy(bridgeAtMs = screens.clock.millis())
        return input(ScreenInput.Message(at(), text))
    }

    public fun pageLoaded() {
        if (timings.pageAtMs == null) timings = timings.copy(pageAtMs = screens.clock.millis())
    }

    public fun broken() {
        scope.launch { input(ScreenInput.Broken(at())) }
    }

    public fun gone() {
        if (session.phase == ScreenPhase.SHOWN) onGone() else broken()
    }

    public fun close(how: ScreenCloseHow) {
        scope.launch { input(ScreenInput.NativeClose(at(), how)) }
    }

    public fun expire() {
        scope.launch { input(ScreenInput.Expire(at())) }
    }

    public fun backgrounded() {
        scope.launch { input(ScreenInput.Background(at())) }
    }

    public suspend fun update(
        facts: Map<String, JsonPrimitive>,
        products: List<ScreenProduct>,
        offer: ScreenOffer? = session.plan.offer,
        closable: Boolean = session.plan.closable,
    ) {
        if (!session.changes(facts, products, offer, closable)) return
        input(ScreenInput.Update(at(), facts, products, offer, closable))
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
        val products = plan.products
        if (!products.isCompleted) scope.launch { input(ScreenInput.Update(at(), plan.facts, products.await())) }
    }

    internal fun retarget(placement: ScreenPlacement, decision: ScreenDecision.Show, source: String, registeredAtMs: Long) {
        session.retarget(session.plan.copy(placement = placement, decision = decision, source = source, registeredAtMs = registeredAtMs))
    }

    internal suspend fun reset() {
        if (session.phase != ScreenPhase.CLOSED) return
        screens.onMain { surface.pause() }
        hold = ScreenHold()
        session.holding = true
        timings = ScreenTimings(screens.clock.millis(), warm = true)
        shown = CompletableDeferred()
        failed = CompletableDeferred()
        height = null
        onClose = {}
        onGone = {}
        onNext = {}
        onOpenOffer = {}
        input(ScreenInput.Reset(at()))
        armTimeout()
    }

    internal fun stop() {
        timeout?.cancel()
    }

    private fun armTimeout() {
        timeout?.cancel()
        if (session.phase != ScreenPhase.LOADING) return
        val started = session.startedAtMs
        timeout = scope.launch {
            delay(maxOf(0L, ScreenHostRules.READY_TIMEOUT_MILLIS - (at() - started)))
            input(ScreenInput.Tick(maxOf(at(), started + ScreenHostRules.READY_TIMEOUT_MILLIS)))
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

    private suspend fun input(input: ScreenInput): String? {
        val step = session.step(input)
        step.push?.let { surface.deliver(it.json.toString()) }
        if (step.previous == ScreenPhase.LOADING && step.phase == ScreenPhase.SHOWN) timings = timings.copy(readyAtMs = screens.clock.millis())
        val held = hold
        if (held != null) held.records += ScreenHold.Record.Step(session, step) else screens.recordStep(session, step, timings)
        for (effect in step.effects) {
            if (held != null && effect.waitsForSight) continue
            when (effect) {
                is ScreenEffect.Show -> {
                    height = effect.height
                    shown.complete(effect.height)
                }
                is ScreenEffect.Close -> onClose(effect.result)
                is ScreenEffect.Action -> screens.act(effect.name, effect.args)
                is ScreenEffect.OpenUrl -> runCatching { surface.openUrl(effect.url) }
                is ScreenEffect.Haptic -> surface.haptic(effect.kind)
                is ScreenEffect.Fallback -> failed.complete(Unit)
                is ScreenEffect.Next -> onNext(effect.name)
                ScreenEffect.OpenOffer -> onOpenOffer()
                is ScreenEffect.Purchase, ScreenEffect.Restore -> Unit
            }
        }
        if (input is ScreenInput.Expire && step.previous == ScreenPhase.SHOWN && step.phase == ScreenPhase.CLOSED) onClose(ScreenResult.SKIPPED)
        if (step.phase != ScreenPhase.LOADING) timeout?.cancel()
        return step.reply
    }
}

internal class ScreenHold {
    sealed interface Record {
        data class Event(val event: ScreenEvent) : Record
        data class Step(val session: ScreenSession, val step: ScreenStep) : Record
    }

    val records: MutableList<Record> = java.util.concurrent.CopyOnWriteArrayList()
}

private val ScreenEffect.waitsForSight: Boolean
    get() = this is ScreenEffect.Action || this is ScreenEffect.OpenUrl || this is ScreenEffect.Haptic
