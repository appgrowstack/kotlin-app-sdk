package com.appgrowstack.campaign

import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.RestoreOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

public sealed interface RemoteScreenHostInput {
    public val atMs: Long

    public data class Message(override val atMs: Long, val text: String) : RemoteScreenHostInput
    public data class Tick(override val atMs: Long) : RemoteScreenHostInput
    public data class NativeClose(override val atMs: Long, val how: RemoteScreenCloseHow) : RemoteScreenHostInput
    public data class Background(override val atMs: Long) : RemoteScreenHostInput
    public data class Expire(override val atMs: Long) : RemoteScreenHostInput
    public data class Broken(override val atMs: Long) : RemoteScreenHostInput
    public data class Update(
        override val atMs: Long,
        val facts: Map<String, JsonPrimitive>,
        val products: List<RemoteScreenProduct>,
        val offer: RemoteScreenOffer? = null,
        val closable: Boolean = true,
    ) : RemoteScreenHostInput
    public data class Surface(override val atMs: Long, val arrived: AiSurfaceContent, val turn: Int? = null) : RemoteScreenHostInput
    public data class Reset(override val atMs: Long) : RemoteScreenHostInput
}

public sealed interface RemoteScreenHostPush {
    public val json: JsonObject

    public data class Update(val context: JsonObject) : RemoteScreenHostPush {
        override val json: JsonObject get() = buildJsonObject { put("push", "update"); put("context", context) }
    }

    public data class Surface(val arrived: AiSurfaceContent, val turn: Int? = null) : RemoteScreenHostPush {
        override val json: JsonObject
            get() = JsonObject(mapOf("push" to JsonPrimitive("surface")) + listOfNotNull(turn?.let { "turn" to JsonPrimitive(it) }) + arrived.toJson())
    }

    public data object Reset : RemoteScreenHostPush {
        override val json: JsonObject get() = buildJsonObject { put("push", "reset") }
    }
}

public sealed interface RemoteScreenHostEffect {
    public data class Show(val height: Double?) : RemoteScreenHostEffect
    public data class Purchase(val packageId: String) : RemoteScreenHostEffect
    public data object Restore : RemoteScreenHostEffect
    public data class Close(val how: RemoteScreenCloseHow, val result: RemoteScreenResult) : RemoteScreenHostEffect
    public data class Action(val name: String, val args: JsonObject) : RemoteScreenHostEffect
    public data class OpenUrl(val url: String) : RemoteScreenHostEffect
    public data class Haptic(val kind: String) : RemoteScreenHostEffect
    public data class Fallback(val reason: RemoteScreenFailure) : RemoteScreenHostEffect
    public data class Next(val name: String) : RemoteScreenHostEffect
    public data object OpenOffer : RemoteScreenHostEffect
    public data class Report(val turn: Int? = null) : RemoteScreenHostEffect
    public data class Turn(val n: Int, val step: String, val answers: JsonObject) : RemoteScreenHostEffect
    public data class Apply(val apply: RemoteScreenApply) : RemoteScreenHostEffect

    public fun toJson(): JsonObject = buildJsonObject {
        when (val e = this@RemoteScreenHostEffect) {
            is Show -> { put("do", "show"); put("height", e.height?.let { h -> if (h == Math.floor(h) && h < 1e15) JsonPrimitive(h.toLong()) else JsonPrimitive(h) } ?: JsonNull) }
            is Purchase -> { put("do", "purchase"); put("package_id", e.packageId) }
            Restore -> put("do", "restore")
            is Close -> { put("do", "close"); put("how", e.how.wire) }
            is Action -> { put("do", "action"); put("name", e.name); put("args", e.args) }
            is OpenUrl -> { put("do", "open_url"); put("url", e.url) }
            is Haptic -> { put("do", "haptic"); put("kind", e.kind) }
            is Fallback -> { put("do", "fallback"); put("reason", e.reason.wire) }
            is Next -> { put("do", "next"); put("name", e.name) }
            OpenOffer -> put("do", "open_offer")
            is Report -> { put("do", "report"); e.turn?.let { put("n", it) } }
            is Turn -> { put("do", "turn"); put("n", e.n); put("step", e.step); put("answers", e.answers) }
            is Apply -> { put("do", "apply"); put("name", e.apply.name); put("args", e.apply.args); put("before", e.apply.before); put("tap", e.apply.tap) }
        }
    }
}

public data class RemoteScreenOffer(
    val id: String,
    val state: OfferWindowState,
    val endsAt: Instant,
) {
    public fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("state", state.wire)
        put("ends_at", ENDS_AT.format(endsAt))
    }

    public companion object {
        private val ENDS_AT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

        public fun of(json: JsonObject): RemoteScreenOffer? {
            val id = (json["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val state = OfferWindowState.of((json["state"] as? JsonPrimitive)?.content) ?: return null
            val endsAt = (json["ends_at"] as? JsonPrimitive)?.content?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
            return RemoteScreenOffer(id, state, endsAt)
        }
    }
}

public data class RemoteScreenFlowStep(
    val next: Set<String> = emptySet(),
    val offerBanner: Boolean = false,
) {
    public companion object {
        public val NAME: Regex = Regex("[a-z][a-z0-9_]{0,31}")
        public val RESERVED: Set<String> = setOf("close", "purchased", "restored", "failed", "expired")
    }
}

public enum class RemoteScreenHostPhase(public val wire: String) { LOADING("loading"), SHOWN("shown"), CLOSED("closed"), FAILED("failed") }

public data class RemoteScreenHostStep(
    val reply: String?,
    val effects: List<RemoteScreenHostEffect>,
    val events: List<RemoteScreenEvent>,
    val phase: RemoteScreenHostPhase,
    val paywallEvents: List<RemoteScreenEvent> = emptyList(),
    val previous: RemoteScreenHostPhase = phase,
    val push: RemoteScreenHostPush? = null,
)

public class RemoteScreenHostMachine(
    plan: RemoteScreenPlan,
    private val lang: String,
    private val region: String?,
    private val actions: Map<String, RemoteScreenAppAction>,
    private val urlHosts: Set<String>,
    private val purchases: RemoteScreenPurchases,
    private val paywallNth: () -> Int = { 1 },
    private val clock: Clock = Clock.systemUTC(),
    surface: AiSurfaceContent? = null,
    private val applies: Map<String, RemoteScreenAppAction> = emptyMap(),
    private val onApply: suspend (RemoteScreenApply) -> RemoteScreenApplyResult = { RemoteScreenApplyResult.FAILED },
) {
    @Volatile
    public var surface: AiSurfaceContent? = surface
        private set

    private val flowStep: RemoteScreenFlowStep? get() = plan.request.paywall?.step

    public var plan: RemoteScreenPlan = plan
        private set

    public var paywallId: String = newPaywallId()
        private set

    public var startedAtMs: Long = 0
        private set

    public var phase: RemoteScreenHostPhase = RemoteScreenHostPhase.LOADING
        private set

    private val isPaywall = plan.screen.kind == RemoteScreenKind.PAYWALL
    private var shownAt = 0L
    private var lastProduct: RemoteScreenProduct? = null
    private var lastPurchase: PurchaseOutcome? = null

    public var restored: Boolean = false
        private set
    private var planSelected = false
    internal var holding: Boolean = false

    public var paywallClose: CampaignPaywallClose? = null
        private set
    private var paywallShownLater = false

    private val effects = mutableListOf<RemoteScreenHostEffect>()
    private val events = mutableListOf<RemoteScreenEvent>()
    private val paywallEvents = mutableListOf<RemoteScreenEvent>()

    private val turn = Mutex()
    private var buying: CompletableDeferred<String>? = null

    private val doneTaps = mutableSetOf<Int>()
    private val applying = ConcurrentHashMap<Int, CompletableDeferred<RemoteScreenApplyResult>>()
    private var asked: Asked? = null

    private class Asked(val id: JsonElement, val apply: RemoteScreenApply, val result: CompletableDeferred<RemoteScreenApplyResult>, val isFirst: Boolean)

    internal val isApplying: Boolean get() = applying.isNotEmpty()

    private class Refused(val code: String) : Exception(code)

    public suspend fun step(input: RemoteScreenHostInput): RemoteScreenHostStep {
        val inFlight = buying
        if (inFlight != null && input is RemoteScreenHostInput.Message) {
            val id = purchaseId(input.text)
            if (id != null) return RemoteScreenHostStep(answer(id, result = JsonPrimitive(inFlight.await())), emptyList(), emptyList(), phase)
        }
        val (step, asking) = turn.withLock { take(input) to asked.also { asked = null } }
        return if (asking == null) step else settle(step, asking)
    }

    private suspend fun settle(step: RemoteScreenHostStep, asked: Asked): RemoteScreenHostStep {
        if (!asked.isFirst) return step.copy(reply = answer(asked.id, result = JsonPrimitive(asked.result.await().wire)))
        var result = RemoteScreenApplyResult.FAILED
        try {
            if (!holding) result = onApply(asked.apply)
        } finally {
            withContext(NonCancellable) {
                turn.withLock {
                    val isSameShowing = applying.remove(asked.apply.tap, asked.result)
                    if (isSameShowing && result == RemoteScreenApplyResult.DONE) doneTaps += asked.apply.tap
                }
            }
            asked.result.complete(result)
        }
        val event = RemoteScreenEvents.action(plan, APPLY, mapOf("apply" to asked.apply.name, "result" to result.wire))
        return step.copy(reply = answer(asked.id, result = JsonPrimitive(result.wire)), events = step.events + event, phase = phase, previous = phase)
    }

    private fun purchaseId(text: String): JsonElement? {
        val obj = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        if ((obj["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content != "purchase") return null
        return (obj["id"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 1 }?.let { JsonPrimitive(it) }
    }

    private suspend fun take(input: RemoteScreenHostInput): RemoteScreenHostStep {
        val previous = phase
        effects.clear()
        events.clear()
        paywallEvents.clear()
        var push: RemoteScreenHostPush? = null
        val reply = when (input) {
            is RemoteScreenHostInput.Message -> message(input)
            is RemoteScreenHostInput.Tick -> {
                if (phase == RemoteScreenHostPhase.LOADING && input.atMs - startedAtMs >= RemoteScreenHostRules.READY_TIMEOUT_MILLIS) fail(RemoteScreenFailure.TIMEOUT)
                null
            }
            is RemoteScreenHostInput.Broken -> {
                if (phase == RemoteScreenHostPhase.LOADING) fail(RemoteScreenFailure.BRIDGE_ERROR)
                null
            }
            is RemoteScreenHostInput.NativeClose -> {
                if (phase == RemoteScreenHostPhase.LOADING || phase == RemoteScreenHostPhase.SHOWN) close(input.atMs, input.how)
                null
            }
            is RemoteScreenHostInput.Expire -> {
                if (phase == RemoteScreenHostPhase.SHOWN) phase = RemoteScreenHostPhase.CLOSED
                null
            }
            is RemoteScreenHostInput.Background -> {
                if (phase == RemoteScreenHostPhase.SHOWN && isPaywall) paywallEvents += RemoteScreenEvents.paywallBackgrounded(plan, paywallId, seconds(shownAt, input.atMs))
                null
            }
            is RemoteScreenHostInput.Update -> {
                plan = plan.copy(request = plan.request.updated(input.facts, input.offer, input.closable), products = CompletableDeferred(input.products))
                if (phase == RemoteScreenHostPhase.LOADING || phase == RemoteScreenHostPhase.SHOWN) push = RemoteScreenHostPush.Update(context())
                null
            }
            is RemoteScreenHostInput.Surface -> {
                push = surfaceArrived(input.arrived, input.turn)
                null
            }
            is RemoteScreenHostInput.Reset -> {
                if (phase == RemoteScreenHostPhase.CLOSED) {
                    phase = RemoteScreenHostPhase.LOADING
                    startedAtMs = input.atMs
                    shownAt = 0
                    lastProduct = null
                    lastPurchase = null
                    restored = false
                    planSelected = false
                    paywallClose = null
                    paywallShownLater = false
                    paywallId = newPaywallId()
                    doneTaps.clear()
                    applying.clear()
                    surface = surface?.copy(turns = emptyMap())
                    push = RemoteScreenHostPush.Reset
                }
                null
            }
        }
        return RemoteScreenHostStep(reply, effects.toList(), events.toList(), phase, paywallEvents.toList(), previous, push)
    }

    private fun surfaceArrived(arrived: AiSurfaceContent, turn: Int?): RemoteScreenHostPush? {
        if (phase == RemoteScreenHostPhase.CLOSED || phase == RemoteScreenHostPhase.FAILED) return null
        surface = surface?.adding(arrived, turn) ?: return null
        return RemoteScreenHostPush.Surface(arrived, turn)
    }

    private suspend fun message(input: RemoteScreenHostInput.Message): String {
        val obj = runCatching { Json.parseToJsonElement(input.text) }.getOrNull() as? JsonObject
            ?: return answer(JsonNull, error = "bad_message")
        val rawId = obj["id"]
        val id: JsonElement = (rawId as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 1 }
            ?.let { JsonPrimitive(it) } ?: return answer(JsonNull, error = "bad_message")
        val method = (obj["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return answer(id, error = "bad_message")
        val args = when (val a = obj["args"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> a
            else -> return answer(id, error = "bad_message")
        }
        if (method !in METHODS) return answer(id, error = "unknown_method")
        if (phase == RemoteScreenHostPhase.CLOSED || phase == RemoteScreenHostPhase.FAILED) return answer(id, error = "closed")
        return try {
            answer(id, result = call(id, method, args, input.atMs))
        } catch (refused: Refused) {
            answer(id, error = refused.code)
        }
    }

    private suspend fun call(id: JsonElement, method: String, args: JsonObject, at: Long): JsonElement = when (method) {
        "ready" -> ready(args, at)
        "purchase" -> purchase(args, at)
        "restore" -> restore(at)
        "close" -> {
            val how = when (val h = args["how"]) {
                null -> RemoteScreenCloseHow.ACTION
                else -> when (h.stringOrNull()) {
                    "close_button" -> RemoteScreenCloseHow.CLOSE_BUTTON
                    "action" -> RemoteScreenCloseHow.ACTION
                    else -> throw Refused("bad_args")
                }
            }
            close(at, how)
            JsonNull
        }
        "action" -> action(args)
        "openURL" -> openUrl(args)
        "haptic" -> {
            val kind = args["kind"]?.stringOrNull()?.takeIf { it in RemoteScreenHostRules.HAPTICS } ?: throw Refused("unknown_haptic")
            effects += RemoteScreenHostEffect.Haptic(kind)
            JsonNull
        }
        "track" -> track(args)
        "next" -> next(args)
        "openOffer" -> openOffer()
        "report" -> report(args)
        "turn" -> turn(args)
        "apply" -> apply(id, args)
        else -> throw Refused("unknown_method")
    }

    private suspend fun ready(args: JsonObject, at: Long): JsonElement {
        val asked = args["height"]?.let { h ->
            (h as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.takeIf { it >= 0 } ?: throw Refused("bad_args")
        }
        if (phase != RemoteScreenHostPhase.LOADING) return JsonNull
        phase = RemoteScreenHostPhase.SHOWN
        shownAt = at
        val range = plan.request.inlineHeight
        val height = range?.let { (asked ?: it.start).coerceIn(it) }
        effects += RemoteScreenHostEffect.Show(height)
        events += RemoteScreenEvents.shown(plan, at - startedAtMs)
        if (isPaywall) {
            if (holding) paywallShownLater = true else paywallEvents += RemoteScreenEvents.paywallShown(plan, paywallId, paywallNth())
        }
        return JsonNull
    }

    internal fun reveal(at: Long): List<RemoteScreenEvent> {
        holding = false
        if (phase == RemoteScreenHostPhase.SHOWN) shownAt = at
        if (!paywallShownLater) return emptyList()
        paywallShownLater = false
        return listOf(RemoteScreenEvents.paywallShown(plan, paywallId, paywallNth()))
    }

    internal fun retarget(next: RemoteScreenPlan) {
        plan = next
    }

    public suspend fun changes(facts: Map<String, JsonPrimitive>, products: List<RemoteScreenProduct>, offer: RemoteScreenOffer?, closable: Boolean): Boolean =
        screenFacts(facts) != screenFacts(plan.facts) || products != plan.products.await() || offer != plan.offer || closable != plan.closable

    private fun screenFacts(facts: Map<String, JsonPrimitive>) = facts.filterKeys { it in plan.screen.facts }

    public suspend fun context(): JsonObject = context(plan.products.await())

    @OptIn(ExperimentalCoroutinesApi::class)
    public fun contextNow(): JsonObject = context(if (plan.products.isCompleted) plan.products.getCompleted() else emptyList())

    private fun context(products: List<RemoteScreenProduct>): JsonObject {
        val plan = plan
        return buildJsonObject {
            put("lang", lang)
            put("region", region)
            put("facts", JsonObject(screenFacts(plan.facts)))
            plan.offer?.let { put("offer", it.toJson()) }
            if (!plan.closable) put("closable", false)
            surface?.let { put("surface", it.toJson()) }
            put("products", JsonArray(products.map { it.toJson() }))
            put("placement", plan.request.placement)
            put("screen", plan.screen.id)
        }
    }

    private suspend fun purchase(args: JsonObject, at: Long): JsonElement {
        val packageId = args["packageId"]?.stringOrNull() ?: throw Refused("bad_args")
        val product = plan.products.await().firstOrNull { it.packageId == packageId } ?: throw Refused("not_in_offering")
        lastProduct = product
        effects += RemoteScreenHostEffect.Purchase(packageId)
        if (isPaywall) paywallEvents += RemoteScreenEvents.purchaseTapped(plan, paywallId, product, seconds(shownAt, at))
        val tappedAtMs = clock.millis()
        val pending = CompletableDeferred<String>()
        buying = pending
        val result = try {
            purchases.purchase(packageId, plan.request.offering, plan.request.paywall?.purchaseOption)
        } finally {
            buying = null
        }
        pending.complete(result.wire)
        lastPurchase = result
        val sheetMs = maxOf(0L, clock.millis() - tappedAtMs)
        if (isPaywall) paywallEvents += RemoteScreenEvents.purchaseResult(plan, paywallId, product, result.wire, sheetMs / 1000)
        if (result is PurchaseOutcome.Purchased) close(at + sheetMs, RemoteScreenCloseHow.PURCHASED)
        return JsonPrimitive(result.wire)
    }

    private suspend fun restore(at: Long): JsonElement {
        effects += RemoteScreenHostEffect.Restore
        val result = purchases.restore()
        if (result is RestoreOutcome.Restored) close(at, RemoteScreenCloseHow.PURCHASED, restored = true)
        return JsonPrimitive(result.wire)
    }

    private fun action(args: JsonObject): JsonElement {
        val name = args["name"]?.stringOrNull() ?: throw Refused("bad_args")
        val spec = actions[name] ?: throw Refused("unknown_action")
        val given = values(args["args"])
        if (!fits(given, spec)) throw Refused("bad_args")
        effects += RemoteScreenHostEffect.Action(name, given)
        events += RemoteScreenEvents.action(plan, name, emptyMap())
        return JsonNull
    }

    private fun apply(id: JsonElement, args: JsonObject): JsonElement {
        val name = args["name"]?.stringOrNull() ?: throw Refused("bad_args")
        val tap = count(args["tap"]) ?: throw Refused("bad_args")
        val given = values(args["args"])
        val before = values(args["before"])
        val spec = applies[name] ?: throw Refused("unknown_action")
        if (!fits(given, spec) || !fits(JsonObject(given + before), spec)) throw Refused("bad_args")
        if (tap in doneTaps) return JsonPrimitive(RemoteScreenApplyResult.DONE.wire)
        val apply = RemoteScreenApply(name, given, before, tap)
        val running = applying[tap]
        asked = Asked(id, apply, running ?: CompletableDeferred<RemoteScreenApplyResult>().also { applying[tap] = it }, isFirst = running == null)
        effects += RemoteScreenHostEffect.Apply(apply)
        return JsonNull
    }

    private fun turn(args: JsonObject): JsonElement {
        val surface = surface ?: throw Refused("unknown_action")
        val n = count(args["n"])?.takeIf { it !in surface.turns } ?: throw Refused("bad_args")
        val step = args["step"]?.stringOrNull()?.takeIf { RemoteScreenHostRules.TRACK_NAME.matches(it) } ?: throw Refused("bad_args")
        val answers = args["answers"] as? JsonObject ?: throw Refused("bad_args")
        if (!answers.all { (name, value) -> RemoteScreenHostRules.TRACK_NAME.matches(name) && isAnswer(value) }) throw Refused("bad_args")
        this.surface = surface.copy(turns = surface.turns + (n to AiSurfaceContent(AiSurfaceState.LIVE)))
        effects += RemoteScreenHostEffect.Turn(n, step, answers)
        return JsonNull
    }

    private fun values(json: JsonElement?): JsonObject = when (json) {
        null -> JsonObject(emptyMap())
        is JsonObject -> json
        else -> throw Refused("bad_args")
    }

    private fun count(value: JsonElement?): Int? =
        value?.takeIf { fits(it, RemoteScreenActionArg.Kind.INT) }?.let { (it as JsonPrimitive).content.toDouble() }?.takeIf { it in 1.0..Int.MAX_VALUE.toDouble() }?.toInt()

    private fun isAnswer(value: JsonElement): Boolean = fits(value, RemoteScreenActionArg.Kind.STRING) || fits(value, RemoteScreenActionArg.Kind.INT)

    private fun fits(given: JsonObject, spec: RemoteScreenAppAction): Boolean =
        given.all { (key, value) -> spec.args[key]?.let { fits(value, it.kind) } ?: false } && spec.args.all { (key, arg) -> !arg.required || key in given }

    private fun fits(value: JsonElement, kind: RemoteScreenActionArg.Kind): Boolean {
        val p = value as? JsonPrimitive ?: return false
        if (p is JsonNull) return false
        return when (kind) {
            RemoteScreenActionArg.Kind.STRING -> p.isString
            RemoteScreenActionArg.Kind.BOOL -> !p.isString && p.content.toBooleanStrictOrNull() != null
            RemoteScreenActionArg.Kind.NUMBER -> !p.isString && p.content.toDoubleOrNull()?.isFinite() == true
            RemoteScreenActionArg.Kind.INT -> !p.isString && p.content.toDoubleOrNull()?.let { it.isFinite() && it == Math.floor(it) } == true
        }
    }

    private fun openUrl(args: JsonObject): JsonElement {
        val url = args["url"]?.stringOrNull() ?: throw Refused("bad_args")
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host?.lowercase()
        if (uri == null || uri.scheme?.lowercase() != "https" || host == null || uri.rawUserInfo != null ||
            host !in urlHosts.map { it.lowercase() }
        ) {
            throw Refused("host_not_allowed")
        }
        effects += RemoteScreenHostEffect.OpenUrl(url)
        return JsonNull
    }

    private fun track(args: JsonObject): JsonElement {
        val name = args["name"]?.stringOrNull()?.takeIf { RemoteScreenHostRules.TRACK_NAME.matches(it) } ?: throw Refused("bad_track")
        val props = when (val p = args["props"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> p
            else -> throw Refused("bad_track")
        }
        if (props.size > RemoteScreenHostRules.TRACK_PROPS || props.keys.any { it in RemoteScreenHostRules.TRACK_RESERVED }) throw Refused("bad_track")
        val strings = props.mapValues { (_, v) ->
            val text = v.stringOrNull() ?: throw Refused("bad_track")
            if (text.toByteArray(Charsets.UTF_8).size > RemoteScreenHostRules.TRACK_VALUE_BYTES) throw Refused("bad_track")
            text
        }
        events += RemoteScreenEvents.action(plan, name, strings)
        if (name == PLAN_SELECTED) planSelected = true
        return JsonNull
    }

    private fun next(args: JsonObject): JsonElement {
        val name = args["name"]?.stringOrNull()?.takeIf { RemoteScreenFlowStep.NAME.matches(it) } ?: throw Refused("bad_args")
        val step = flowStep ?: throw Refused("unknown_step")
        if (name in RemoteScreenFlowStep.RESERVED || name !in step.next) throw Refused("unknown_step")
        effects += RemoteScreenHostEffect.Next(name)
        return JsonNull
    }

    private fun openOffer(): JsonElement {
        if (flowStep?.offerBanner != true) throw Refused("unknown_step")
        effects += RemoteScreenHostEffect.OpenOffer
        return JsonNull
    }

    private fun report(args: JsonObject): JsonElement {
        val surface = surface ?: throw Refused("unknown_action")
        val turn = args["n"]?.let { n -> count(n)?.takeIf { it in surface.turns } ?: throw Refused("bad_args") }
        effects += RemoteScreenHostEffect.Report(turn)
        events += RemoteScreenEvents.action(plan, REPORT_SURFACE, emptyMap())
        return JsonNull
    }

    private fun close(at: Long, how: RemoteScreenCloseHow, restored: Boolean = false) {
        val wasShown = phase == RemoteScreenHostPhase.SHOWN
        phase = RemoteScreenHostPhase.CLOSED
        this.restored = restored
        val purchased = how == RemoteScreenCloseHow.PURCHASED
        effects += RemoteScreenHostEffect.Close(how, if (purchased) RemoteScreenResult.PURCHASED else RemoteScreenResult.CLOSED)
        if (wasShown) {
            events += RemoteScreenEvents.closed(plan, seconds(shownAt, at), how)
            if (isPaywall) {
                paywallEvents += RemoteScreenEvents.paywallClosed(plan, paywallId, how, restored, lastProduct, seconds(shownAt, at))
                paywallClose = CampaignPaywallClose(
                    placement = plan.request.placement,
                    outcome = outcome(how),
                    seconds = maxOf(0L, at - shownAt) / 1000.0,
                    campaign = plan.request.campaign,
                    screen = plan.screen.id,
                    planSelected = planSelected,
                    via = how.screenPaywallVia,
                )
            }
        }
    }

    private fun outcome(how: RemoteScreenCloseHow): CampaignPaywallOutcome {
        val plan = lastProduct?.planPeriod
        return when {
            how == RemoteScreenCloseHow.PURCHASED -> CampaignPaywallOutcome.Purchased
            lastPurchase == PurchaseOutcome.Pending -> CampaignPaywallOutcome.Pending
            lastPurchase == PurchaseOutcome.Cancelled && plan != null -> CampaignPaywallOutcome.Abandoned(plan)
            lastPurchase is PurchaseOutcome.Failed && plan != null -> CampaignPaywallOutcome.Failed(plan)
            else -> CampaignPaywallOutcome.Declined
        }
    }

    private fun fail(reason: RemoteScreenFailure) {
        phase = RemoteScreenHostPhase.FAILED
        effects += RemoteScreenHostEffect.Fallback(reason)
        events += RemoteScreenEvents.failed(plan.screen.id, reason)
    }

    private fun seconds(from: Long, to: Long): Long = maxOf(0L, (to - from) / 1000)

    private fun answer(id: JsonElement, result: JsonElement? = null, error: String? = null): String = buildJsonObject {
        put("id", id)
        put("ok", error == null)
        if (error != null) put("error", error) else put("result", result ?: JsonNull)
    }.toString()

    private companion object {
        const val PLAN_SELECTED = "plan_selected"
        const val REPORT_SURFACE = "report_surface"
        const val APPLY = "apply"
        val METHODS = setOf("ready", "purchase", "restore", "close", "action", "openURL", "haptic", "track", "next", "openOffer", "report", "turn", "apply")
    }
}

private fun newPaywallId(): String = ByteArray(4).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

public object RemoteScreenEvents {
    public fun shown(plan: RemoteScreenPlan, readyMs: Long): RemoteScreenEvent = RemoteScreenEvent("screen_shown", buildJsonObject {
        put("screen", plan.screen.id)
        put("sha256", plan.screen.sha256)
        put("placement", plan.request.placement)
        put("campaign", plan.request.campaign)
        put("price_tier", plan.request.priceTier)
        put("ready_ms", readyMs)
        put("set_version", plan.request.setVersion)
    })

    public fun action(plan: RemoteScreenPlan, name: String, props: Map<String, String>): RemoteScreenEvent = RemoteScreenEvent("screen_action", buildJsonObject {
        props.forEach { (key, value) -> put(key, value) }
        put("screen", plan.screen.id)
        put("action", name)
    })

    public fun closed(plan: RemoteScreenPlan, seconds: Long, how: RemoteScreenCloseHow): RemoteScreenEvent = RemoteScreenEvent("screen_closed", buildJsonObject {
        put("screen", plan.screen.id)
        put("seconds", seconds)
        put("how", how.wire)
    })

    public fun failed(screen: String, reason: RemoteScreenFailure): RemoteScreenEvent = RemoteScreenEvent("screen_failed", buildJsonObject {
        put("screen", screen)
        put("reason", reason.wire)
    })

    private fun paywall(plan: RemoteScreenPlan, pwId: String) = buildJsonObject {
        put("source", plan.source)
        put("pw_id", pwId)
        put("screen", plan.screen.id)
        put("placement", plan.request.placement)
    }

    internal fun paywallShown(plan: RemoteScreenPlan, pwId: String, nth: Int): RemoteScreenEvent =
        RemoteScreenEvent("paywall_shown", JsonObject(paywall(plan, pwId) + ("nth" to JsonPrimitive(nth))))

    internal fun purchaseTapped(plan: RemoteScreenPlan, pwId: String, product: RemoteScreenProduct, openSeconds: Long): RemoteScreenEvent =
        RemoteScreenEvent("paywall_purchase_tapped", JsonObject(paywall(plan, pwId) + mapOf("product" to JsonPrimitive(product.planPeriod), "open_s" to JsonPrimitive(openSeconds))))

    internal fun purchaseResult(plan: RemoteScreenPlan, pwId: String, product: RemoteScreenProduct, result: String, sheetSeconds: Long): RemoteScreenEvent =
        RemoteScreenEvent("paywall_purchase_result", JsonObject(paywall(plan, pwId) + mapOf(
            "product" to JsonPrimitive(product.planPeriod), "result" to JsonPrimitive(result), "sheet_s" to JsonPrimitive(sheetSeconds),
        )))

    internal fun paywallBackgrounded(plan: RemoteScreenPlan, pwId: String, openSeconds: Long): RemoteScreenEvent =
        RemoteScreenEvent("paywall_backgrounded", JsonObject(paywall(plan, pwId) + ("open_s" to JsonPrimitive(openSeconds))))

    internal fun paywallClosed(plan: RemoteScreenPlan, pwId: String, how: RemoteScreenCloseHow, restored: Boolean, product: RemoteScreenProduct?, openSeconds: Long): RemoteScreenEvent =
        RemoteScreenEvent("paywall_closed", JsonObject(paywall(plan, pwId) + buildMap {
            val purchased = how == RemoteScreenCloseHow.PURCHASED
            put("result", JsonPrimitive(if (restored) "restored" else if (purchased) "purchased" else "dismissed"))
            put("via", JsonPrimitive(how.paywallVia))
            if (purchased && !restored && product != null) put("product", JsonPrimitive(product.planPeriod))
            put("open_s", JsonPrimitive(openSeconds))
        }))
}
