package com.appgrowstack.screens

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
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
    public suspend fun start(run: ScreenRun)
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
    private val shown = CompletableDeferred<Double?>()
    private val failed = CompletableDeferred<Unit>()
    private val startedAt = screens.clock.millis()

    public var timings: ScreenTimings = timings
        private set
    public var height: Double? = null
        private set
    public var onClose: (ScreenResult) -> Unit = {}

    public val plan: ScreenPlan get() = session.plan
    public val isHeld: Boolean get() = hold != null

    private fun at(): Long = maxOf(0L, screens.clock.millis() - startedAt)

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

    public fun close(how: ScreenCloseHow) {
        scope.launch { input(ScreenInput.NativeClose(at(), how)) }
    }

    internal suspend fun load(): Boolean {
        timings = timings.copy(webViewAtMs = screens.clock.millis(), warm = surface.warm)
        surface.start(this)
        val outcome = withTimeoutOrNull(maxOf(0L, ScreenHostRules.READY_TIMEOUT_MILLIS - at())) {
            select<Boolean> {
                shown.onAwait { true }
                failed.onAwait { false }
            }
        }
        if (outcome == true) return true
        if (outcome == null && !failed.isCompleted) input(ScreenInput.Tick(maxOf(at(), ScreenHostRules.READY_TIMEOUT_MILLIS)))
        return false
    }

    internal suspend fun reveal(registeredAtMs: Long) {
        val held = hold ?: return
        hold = null
        timings = timings.copy(registeredAtMs = registeredAtMs, readyAtMs = screens.clock.millis(), prepared = true)
        val paywall = session.reveal(at())
        screens.replay(held, session, timings, paywall)
        screens.onMain { surface.resume() }
    }

    private suspend fun input(input: ScreenInput): String? {
        val step = session.step(input)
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
                is ScreenEffect.Purchase, ScreenEffect.Restore -> Unit
            }
        }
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
