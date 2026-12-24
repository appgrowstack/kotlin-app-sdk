package com.appgrowstack.campaign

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
) {
    private var shown = CompletableDeferred<Double?>()
    private var failed = CompletableDeferred<Unit>()
    private val startedAt = screens.clock.millis()
    private var timeout: Job? = null

    public var timings: RemoteScreenTimings = timings
        private set
    public var height: Double? = null
        private set
    public var onClose: (RemoteScreenResult) -> Unit = {}
    public var onGone: () -> Unit = {}
    public var onNext: (String) -> Unit = {}
    public var onOpenOffer: () -> Unit = {}

    public val plan: RemoteScreenPlan get() = session.plan
    public val isHeld: Boolean get() = hold != null
    public val isReady: Boolean get() = session.phase == RemoteScreenHostPhase.SHOWN
    public val isDone: Boolean get() = session.phase == RemoteScreenHostPhase.CLOSED || session.phase == RemoteScreenHostPhase.FAILED

    private fun at(): Long = maxOf(0L, screens.clock.millis() - startedAt)

    public fun context(): JsonObject = session.contextNow()

    public suspend fun receive(text: String, origin: RemoteScreenOrigin): String? {
        if (!origin.accepts()) return null
        if (timings.bridgeAtMs == null) timings = timings.copy(bridgeAtMs = screens.clock.millis())
        return input(RemoteScreenHostInput.Message(at(), text))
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
        onClose = {}
        onGone = {}
        onNext = {}
        onOpenOffer = {}
        input(RemoteScreenHostInput.Reset(at()))
        armTimeout()
    }

    internal fun stop() {
        timeout?.cancel()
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
        val step = session.step(input)
        step.push?.let { surface.deliver(it.json.toString()) }
        if (step.previous == RemoteScreenHostPhase.LOADING && step.phase == RemoteScreenHostPhase.SHOWN) timings = timings.copy(readyAtMs = screens.clock.millis())
        val held = hold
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
                is RemoteScreenHostEffect.Purchase, RemoteScreenHostEffect.Restore -> Unit
            }
        }
        if (input is RemoteScreenHostInput.Expire && step.previous == RemoteScreenHostPhase.SHOWN && step.phase == RemoteScreenHostPhase.CLOSED) onClose(RemoteScreenResult.SKIPPED)
        if (step.phase != RemoteScreenHostPhase.LOADING) timeout?.cancel()
        return step.reply
    }
}

internal class RemoteScreenHold {
    sealed interface Record {
        data class Event(val event: RemoteScreenEvent) : Record
        data class Step(val session: RemoteScreenHostMachine, val step: RemoteScreenHostStep) : Record
    }

    val records: MutableList<Record> = java.util.concurrent.CopyOnWriteArrayList()
}

private val RemoteScreenHostEffect.waitsForSight: Boolean
    get() = this is RemoteScreenHostEffect.Action || this is RemoteScreenHostEffect.OpenUrl || this is RemoteScreenHostEffect.Haptic
