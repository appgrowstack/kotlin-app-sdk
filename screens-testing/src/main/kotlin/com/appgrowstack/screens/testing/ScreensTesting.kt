package com.appgrowstack.screens.testing

import com.appgrowstack.screens.ScreenBundleSource
import com.appgrowstack.screens.ScreenCloseHow
import com.appgrowstack.screens.ScreenDecider
import com.appgrowstack.screens.ScreenDecision
import com.appgrowstack.screens.ScreenDeclineSignal
import com.appgrowstack.screens.ScreenPresented
import com.appgrowstack.screens.ScreenEvent
import com.appgrowstack.screens.ScreenOrigin
import com.appgrowstack.screens.ScreenPage
import com.appgrowstack.screens.ScreenRun
import com.appgrowstack.screens.ScreenSurface
import com.appgrowstack.screens.ScreenProduct
import com.appgrowstack.screens.ScreenPurchaseResult
import com.appgrowstack.screens.ScreenRestoreResult
import com.appgrowstack.screens.ScreenStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.CopyOnWriteArrayList

public class FakeScreenDecider(
    public var decisions: Map<String, ScreenDecision> = emptyMap(),
    public var exposures: List<ScreenEvent> = emptyList(),
) : ScreenDecider {
    public val shown: MutableList<String> = CopyOnWriteArrayList()
    public val closed: MutableList<Pair<String, ScreenCloseHow>> = CopyOnWriteArrayList()

    public val peeked: MutableList<String> = CopyOnWriteArrayList()

    public val signals: MutableList<Pair<String, Map<String, JsonPrimitive>>> = CopyOnWriteArrayList()
    public val declined: MutableList<ScreenDeclineSignal> = CopyOnWriteArrayList()

    override suspend fun decide(placement: String): ScreenDecision = decisions[placement] ?: ScreenDecision.Skip("no_campaign")
    override suspend fun decide(placement: String, signal: Map<String, JsonPrimitive>): ScreenDecision {
        if (signal.isNotEmpty()) signals += placement to signal
        return decide(placement)
    }
    override suspend fun declined(signal: ScreenDeclineSignal) { declined += signal }
    override val declines: Int get() = declined.size
    override suspend fun peek(placement: String): ScreenDecision {
        peeked += placement
        return decisions[placement] ?: ScreenDecision.Skip("no_campaign")
    }
    override suspend fun shown(decision: ScreenDecision.Show, placement: String): List<ScreenEvent> {
        shown += decision.campaign
        return exposures
    }
    override suspend fun closed(decision: ScreenDecision.Show, placement: String, how: ScreenCloseHow) { closed += decision.campaign to how }

    public val presented: MutableList<Pair<String, ScreenPresented>> = CopyOnWriteArrayList()
    override suspend fun presented(decision: ScreenDecision.Show, placement: String, presented: ScreenPresented) {
        this.presented += placement to presented
    }
}

public class FakeScreenStore(
    public var products: Map<String?, List<ScreenProduct>> = emptyMap(),
    public var purchaseResult: ScreenPurchaseResult = ScreenPurchaseResult.PURCHASED,
    public var restoreResult: ScreenRestoreResult = ScreenRestoreResult.NOTHING,
) : ScreenStore {
    public val bought: MutableList<ScreenProduct> = CopyOnWriteArrayList()
    public val askedOfferings: MutableList<String?> = CopyOnWriteArrayList()
    public val boughtFrom: MutableList<String?> = CopyOnWriteArrayList()

    override suspend fun products(offering: String?): List<ScreenProduct> {
        askedOfferings += offering
        return products[offering].orEmpty()
    }

    override suspend fun purchase(product: ScreenProduct, offering: String?): ScreenPurchaseResult {
        bought += product
        boughtFrom += offering
        return purchaseResult
    }

    override suspend fun restore(): ScreenRestoreResult = restoreResult
}

public class FakeScreenBundleSource(public val bundles: Map<String, ByteArray>) : ScreenBundleSource {
    public val fetched: MutableList<String> = CopyOnWriteArrayList()
    override suspend fun fetch(sha256: String): ByteArray {
        fetched += sha256
        return bundles[sha256] ?: throw IllegalStateException("offline")
    }
}

public class ScreenEventRecorder {
    public val events: MutableList<ScreenEvent> = CopyOnWriteArrayList()
    public val record: (ScreenEvent) -> Unit = { events.add(it) }
    public fun named(name: String): List<ScreenEvent> = events.filter { it.name == name }
}

public class FakeScreenSurface(
    public val behavior: Behavior,
    override val warm: Boolean = false,
    private val advance: (Long) -> Unit = {},
    private val stepMs: Long = 0,
) : ScreenSurface {
    public sealed interface Behavior {
        public data class Ready(val height: Double? = null) : Behavior
        public data object Silent : Behavior
        public data object Broken : Behavior
        public data class ReadyFrom(val origin: ScreenOrigin) : Behavior
    }

    public var destroyed: Boolean = false
        private set
    override var isGone: Boolean = false
        private set
    public var resumed: Int = 0
        private set
    public var paused: Int = 0
        private set
    public var answersReset: Boolean = true
    public val replies: MutableList<String> = CopyOnWriteArrayList()
    public val delivered: MutableList<String> = CopyOnWriteArrayList()
    public val opened: MutableList<String> = CopyOnWriteArrayList()
    public var run: ScreenRun? = null
        private set
    public var context: JsonObject? = null
        private set
    private var readies = 0

    public val pushes: List<JsonObject>
        get() = delivered.mapNotNull { text -> (Json.parseToJsonElement(text) as? JsonObject)?.takeIf { "push" in it } }

    override suspend fun start(run: ScreenRun) {
        this.run = run
        context = run.context()
        when (behavior) {
            is Behavior.Ready -> {
                advance(stepMs)
                run.pageLoaded()
                advance(stepMs)
                sendReady(run, behavior.height)
            }
            Behavior.Silent -> Unit
            Behavior.Broken -> run.broken()
            is Behavior.ReadyFrom -> run.receive("""{"id":1,"method":"ready"}""", behavior.origin)?.let { replies += it }
        }
    }

    private suspend fun sendReady(run: ScreenRun, height: Double?) {
        readies += 1
        val message = height?.let { """{"id":$readies,"method":"ready","args":{"height":$it}}""" } ?: """{"id":$readies,"method":"ready"}"""
        run.receive(message, ScreenOrigin(true, ScreenPage.ORIGIN))?.let { replies += it }
    }

    override suspend fun deliver(message: String) {
        delivered += message
        val current = run ?: return
        val ready = behavior as? Behavior.Ready ?: return
        if (!answersReset) return
        val push = (Json.parseToJsonElement(message) as? JsonObject)?.get("push") as? JsonPrimitive
        if (push?.content == "reset") sendReady(current, ready.height)
    }

    public val haptics: MutableList<String> = CopyOnWriteArrayList()

    override fun pause() { paused += 1 }
    override fun resume() { resumed += 1 }
    override fun openUrl(url: String) { opened += url }
    override fun haptic(kind: String) { haptics += kind }
    override fun destroy() { destroyed = true }

    public fun processEnded() {
        isGone = true
        run?.gone()
    }
}
