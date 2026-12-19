package com.appgrowstack.screens

import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.RestoreOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

public sealed interface ScreenInput {
    public val atMs: Long

    public data class Message(override val atMs: Long, val text: String) : ScreenInput
    public data class Tick(override val atMs: Long) : ScreenInput
    public data class NativeClose(override val atMs: Long, val how: ScreenCloseHow) : ScreenInput
    public data class Background(override val atMs: Long) : ScreenInput
    public data class Expire(override val atMs: Long) : ScreenInput
    public data class Broken(override val atMs: Long) : ScreenInput
    public data class Update(
        override val atMs: Long,
        val facts: Map<String, JsonPrimitive>,
        val products: List<ScreenProduct>,
        val offer: ScreenOffer? = null,
        val closable: Boolean = true,
    ) : ScreenInput
    public data class Reset(override val atMs: Long) : ScreenInput
}

public sealed interface ScreenPush {
    public val json: JsonObject

    public data class Update(val context: JsonObject) : ScreenPush {
        override val json: JsonObject get() = buildJsonObject { put("push", "update"); put("context", context) }
    }

    public data object Reset : ScreenPush {
        override val json: JsonObject get() = buildJsonObject { put("push", "reset") }
    }
}

public sealed interface ScreenEffect {
    public data class Show(val height: Double?) : ScreenEffect
    public data class Purchase(val packageId: String) : ScreenEffect
    public data object Restore : ScreenEffect
    public data class Close(val how: ScreenCloseHow, val result: ScreenResult) : ScreenEffect
    public data class Action(val name: String, val args: JsonObject) : ScreenEffect
    public data class OpenUrl(val url: String) : ScreenEffect
    public data class Haptic(val kind: String) : ScreenEffect
    public data class Fallback(val reason: ScreenFailure) : ScreenEffect
    public data class Next(val name: String) : ScreenEffect
    public data object OpenOffer : ScreenEffect

    public fun toJson(): JsonObject = buildJsonObject {
        when (val e = this@ScreenEffect) {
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
        }
    }
}

public data class ScreenOffer(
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

        public fun of(json: JsonObject): ScreenOffer? {
            val id = (json["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val state = OfferWindowState.of((json["state"] as? JsonPrimitive)?.content) ?: return null
            val endsAt = (json["ends_at"] as? JsonPrimitive)?.content?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
            return ScreenOffer(id, state, endsAt)
        }
    }
}

public data class ScreenFlowStep(
    val next: Set<String> = emptySet(),
    val offerBanner: Boolean = false,
) {
    public companion object {
        public val NAME: Regex = Regex("[a-z][a-z0-9_]{0,31}")
        public val RESERVED: Set<String> = setOf("close", "purchased", "restored", "failed", "expired")
    }
}

public enum class ScreenPhase(public val wire: String) { LOADING("loading"), SHOWN("shown"), CLOSED("closed"), FAILED("failed") }

public data class ScreenStep(
    val reply: String?,
    val effects: List<ScreenEffect>,
    val events: List<ScreenEvent>,
    val phase: ScreenPhase,
    val paywallEvents: List<ScreenEvent> = emptyList(),
    val previous: ScreenPhase = phase,
    val push: ScreenPush? = null,
)

public class ScreenSession(
    plan: ScreenPlan,
    private val lang: String,
    private val region: String?,
    private val actions: Map<String, ScreenAction>,
    private val urlHosts: Set<String>,
    private val purchases: ScreenPurchases,
    private val paywallNth: () -> Int = { 1 },
    private val clock: Clock = Clock.systemUTC(),
    flowStep: ScreenFlowStep? = null,
) {
    public var flowStep: ScreenFlowStep? = flowStep
        internal set

    public var plan: ScreenPlan = plan
        private set

    public var paywallId: String = newPaywallId()
        private set

    public var startedAtMs: Long = 0
        private set

    public var phase: ScreenPhase = ScreenPhase.LOADING
        private set

    private val isPaywall = plan.screen.kind == ScreenKind.PAYWALL
    private var shownAt = 0L
    private var lastProduct: ScreenProduct? = null
    private var lastPurchase: PurchaseOutcome? = null

    public var restored: Boolean = false
        private set
    private var planSelected = false
    internal var holding: Boolean = false

    public var paywallClose: ScreenPaywallClose? = null
        private set
    private var paywallShownLater = false

    private val effects = mutableListOf<ScreenEffect>()
    private val events = mutableListOf<ScreenEvent>()
    private val paywallEvents = mutableListOf<ScreenEvent>()

    private val turn = Mutex()
    private var buying: CompletableDeferred<String>? = null

    private class Refused(val code: String) : Exception(code)

    public suspend fun step(input: ScreenInput): ScreenStep {
        val inFlight = buying
        if (inFlight != null && input is ScreenInput.Message) {
            val id = purchaseId(input.text)
            if (id != null) return ScreenStep(answer(id, result = JsonPrimitive(inFlight.await())), emptyList(), emptyList(), phase)
        }
        return turn.withLock { take(input) }
    }

    private fun purchaseId(text: String): JsonElement? {
        val obj = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        if ((obj["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content != "purchase") return null
        return (obj["id"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 1 }?.let { JsonPrimitive(it) }
    }

    private suspend fun take(input: ScreenInput): ScreenStep {
        val previous = phase
        effects.clear()
        events.clear()
        paywallEvents.clear()
        var push: ScreenPush? = null
        val reply = when (input) {
            is ScreenInput.Message -> message(input)
            is ScreenInput.Tick -> {
                if (phase == ScreenPhase.LOADING && input.atMs - startedAtMs >= ScreenHostRules.READY_TIMEOUT_MILLIS) fail(ScreenFailure.TIMEOUT)
                null
            }
            is ScreenInput.Broken -> {
                if (phase == ScreenPhase.LOADING) fail(ScreenFailure.BRIDGE_ERROR)
                null
            }
            is ScreenInput.NativeClose -> {
                if (phase == ScreenPhase.LOADING || phase == ScreenPhase.SHOWN) close(input.atMs, input.how)
                null
            }
            is ScreenInput.Expire -> {
                if (phase == ScreenPhase.SHOWN) phase = ScreenPhase.CLOSED
                null
            }
            is ScreenInput.Background -> {
                if (phase == ScreenPhase.SHOWN && isPaywall) paywallEvents += ScreenEvents.paywallBackgrounded(plan, paywallId, seconds(shownAt, input.atMs))
                null
            }
            is ScreenInput.Update -> {
                plan = plan.copy(facts = input.facts, products = CompletableDeferred(input.products), offer = input.offer, closable = input.closable)
                if (phase == ScreenPhase.LOADING || phase == ScreenPhase.SHOWN) push = ScreenPush.Update(context())
                null
            }
            is ScreenInput.Reset -> {
                if (phase == ScreenPhase.CLOSED) {
                    phase = ScreenPhase.LOADING
                    startedAtMs = input.atMs
                    shownAt = 0
                    lastProduct = null
                    lastPurchase = null
                    restored = false
                    planSelected = false
                    paywallClose = null
                    paywallShownLater = false
                    paywallId = newPaywallId()
                    push = ScreenPush.Reset
                }
                null
            }
        }
        return ScreenStep(reply, effects.toList(), events.toList(), phase, paywallEvents.toList(), previous, push)
    }

    private suspend fun message(input: ScreenInput.Message): String {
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
        if (phase == ScreenPhase.CLOSED || phase == ScreenPhase.FAILED) return answer(id, error = "closed")
        return try {
            answer(id, result = call(method, args, input.atMs))
        } catch (refused: Refused) {
            answer(id, error = refused.code)
        }
    }

    private suspend fun call(method: String, args: JsonObject, at: Long): JsonElement = when (method) {
        "ready" -> ready(args, at)
        "purchase" -> purchase(args, at)
        "restore" -> restore(at)
        "close" -> {
            val how = when (val h = args["how"]) {
                null -> ScreenCloseHow.ACTION
                else -> when (h.stringOrNull()) {
                    "close_button" -> ScreenCloseHow.CLOSE_BUTTON
                    "action" -> ScreenCloseHow.ACTION
                    else -> throw Refused("bad_args")
                }
            }
            close(at, how)
            JsonNull
        }
        "action" -> action(args)
        "openURL" -> openUrl(args)
        "haptic" -> {
            val kind = args["kind"]?.stringOrNull()?.takeIf { it in ScreenHostRules.HAPTICS } ?: throw Refused("unknown_haptic")
            effects += ScreenEffect.Haptic(kind)
            JsonNull
        }
        "track" -> track(args)
        "next" -> next(args)
        "openOffer" -> openOffer()
        else -> throw Refused("unknown_method")
    }

    private suspend fun ready(args: JsonObject, at: Long): JsonElement {
        val asked = args["height"]?.let { h ->
            (h as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.takeIf { it >= 0 } ?: throw Refused("bad_args")
        }
        if (phase != ScreenPhase.LOADING) return JsonNull
        phase = ScreenPhase.SHOWN
        shownAt = at
        val range = plan.placement.inlineHeight
        val height = range?.let { (asked ?: it.min).coerceIn(it.min, it.max) }
        effects += ScreenEffect.Show(height)
        events += ScreenEvents.shown(plan, at - startedAtMs)
        if (isPaywall) {
            if (holding) paywallShownLater = true else paywallEvents += ScreenEvents.paywallShown(plan, paywallId, paywallNth())
        }
        return JsonNull
    }

    internal fun reveal(at: Long): List<ScreenEvent> {
        holding = false
        if (phase == ScreenPhase.SHOWN) shownAt = at
        if (!paywallShownLater) return emptyList()
        paywallShownLater = false
        return listOf(ScreenEvents.paywallShown(plan, paywallId, paywallNth()))
    }

    internal fun retarget(next: ScreenPlan) {
        plan = next
    }

    public suspend fun changes(facts: Map<String, JsonPrimitive>, products: List<ScreenProduct>, offer: ScreenOffer?, closable: Boolean): Boolean =
        screenFacts(facts) != screenFacts(plan.facts) || products != plan.products.await() || offer != plan.offer || closable != plan.closable

    private fun screenFacts(facts: Map<String, JsonPrimitive>) = facts.filterKeys { it in plan.screen.facts }

    public suspend fun context(): JsonObject = context(plan.products.await())

    @OptIn(ExperimentalCoroutinesApi::class)
    public fun contextNow(): JsonObject = context(if (plan.products.isCompleted) plan.products.getCompleted() else emptyList())

    private fun context(products: List<ScreenProduct>): JsonObject {
        val plan = plan
        return buildJsonObject {
            put("lang", lang)
            put("region", region)
            put("facts", JsonObject(screenFacts(plan.facts)))
            plan.offer?.let { put("offer", it.toJson()) }
            if (!plan.closable) put("closable", false)
            put("products", JsonArray(products.map { it.toJson() }))
            put("placement", plan.placement.name)
            put("screen", plan.screen.id)
        }
    }

    private suspend fun purchase(args: JsonObject, at: Long): JsonElement {
        val packageId = args["packageId"]?.stringOrNull() ?: throw Refused("bad_args")
        val product = plan.products.await().firstOrNull { it.packageId == packageId } ?: throw Refused("not_in_offering")
        lastProduct = product
        effects += ScreenEffect.Purchase(packageId)
        if (isPaywall) paywallEvents += ScreenEvents.purchaseTapped(plan, paywallId, product, seconds(shownAt, at))
        val tappedAtMs = clock.millis()
        val pending = CompletableDeferred<String>()
        buying = pending
        val result = try {
            purchases.purchase(packageId, plan.decision.offering, plan.decision.option)
        } finally {
            buying = null
        }
        pending.complete(result.wire)
        lastPurchase = result
        val sheetMs = maxOf(0L, clock.millis() - tappedAtMs)
        if (isPaywall) paywallEvents += ScreenEvents.purchaseResult(plan, paywallId, product, result.wire, sheetMs / 1000)
        if (result is PurchaseOutcome.Purchased) close(at + sheetMs, ScreenCloseHow.PURCHASED)
        return JsonPrimitive(result.wire)
    }

    private suspend fun restore(at: Long): JsonElement {
        effects += ScreenEffect.Restore
        val result = purchases.restore()
        if (result is RestoreOutcome.Restored) close(at, ScreenCloseHow.PURCHASED, restored = true)
        return JsonPrimitive(result.wire)
    }

    private fun action(args: JsonObject): JsonElement {
        val name = args["name"]?.stringOrNull() ?: throw Refused("bad_args")
        val spec = actions[name] ?: throw Refused("unknown_action")
        val given = when (val a = args["args"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> a
            else -> throw Refused("bad_args")
        }
        if (given.keys.any { it !in spec.args }) throw Refused("bad_args")
        for ((key, arg) in spec.args) {
            val value = given[key]
            if (value == null) {
                if (arg.required) throw Refused("bad_args")
                continue
            }
            if (!fits(value, arg.type)) throw Refused("bad_args")
        }
        effects += ScreenEffect.Action(name, given)
        events += ScreenEvents.action(plan, name, emptyMap())
        return JsonNull
    }

    private fun fits(value: JsonElement, type: ScreenArgType): Boolean {
        val p = value as? JsonPrimitive ?: return false
        if (p is JsonNull) return false
        return when (type) {
            ScreenArgType.STRING -> p.isString
            ScreenArgType.BOOL -> !p.isString && p.content.toBooleanStrictOrNull() != null
            ScreenArgType.NUMBER -> !p.isString && p.content.toDoubleOrNull()?.isFinite() == true
            ScreenArgType.INT -> !p.isString && p.content.toDoubleOrNull()?.let { it.isFinite() && it == Math.floor(it) } == true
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
        effects += ScreenEffect.OpenUrl(url)
        return JsonNull
    }

    private fun track(args: JsonObject): JsonElement {
        val name = args["name"]?.stringOrNull()?.takeIf { ScreenHostRules.TRACK_NAME.matches(it) } ?: throw Refused("bad_track")
        val props = when (val p = args["props"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> p
            else -> throw Refused("bad_track")
        }
        if (props.size > ScreenHostRules.TRACK_PROPS || props.keys.any { it in ScreenHostRules.TRACK_RESERVED }) throw Refused("bad_track")
        val strings = props.mapValues { (_, v) ->
            val text = v.stringOrNull() ?: throw Refused("bad_track")
            if (text.toByteArray(Charsets.UTF_8).size > ScreenHostRules.TRACK_VALUE_BYTES) throw Refused("bad_track")
            text
        }
        events += ScreenEvents.action(plan, name, strings)
        if (name == PLAN_SELECTED) planSelected = true
        return JsonNull
    }

    private fun next(args: JsonObject): JsonElement {
        val name = args["name"]?.stringOrNull()?.takeIf { ScreenFlowStep.NAME.matches(it) } ?: throw Refused("bad_args")
        val step = flowStep ?: throw Refused("unknown_step")
        if (name in ScreenFlowStep.RESERVED || name !in step.next) throw Refused("unknown_step")
        effects += ScreenEffect.Next(name)
        return JsonNull
    }

    private fun openOffer(): JsonElement {
        if (flowStep?.offerBanner != true) throw Refused("unknown_step")
        effects += ScreenEffect.OpenOffer
        return JsonNull
    }

    private fun close(at: Long, how: ScreenCloseHow, restored: Boolean = false) {
        val wasShown = phase == ScreenPhase.SHOWN
        phase = ScreenPhase.CLOSED
        this.restored = restored
        val purchased = how == ScreenCloseHow.PURCHASED
        effects += ScreenEffect.Close(how, if (purchased) ScreenResult.PURCHASED else ScreenResult.CLOSED)
        if (wasShown) {
            events += ScreenEvents.closed(plan, seconds(shownAt, at), how)
            if (isPaywall) {
                paywallEvents += ScreenEvents.paywallClosed(plan, paywallId, how, restored, lastProduct, seconds(shownAt, at))
                paywallClose = ScreenPaywallClose(
                    placement = plan.placement.name,
                    outcome = outcome(how),
                    seconds = maxOf(0L, at - shownAt) / 1000.0,
                    campaign = plan.decision.campaign,
                    screen = plan.screen.id,
                    planSelected = planSelected,
                    via = how.screenPaywallVia,
                )
            }
        }
    }

    private fun outcome(how: ScreenCloseHow): ScreenPaywallOutcome {
        val plan = lastProduct?.planPeriod
        return when {
            how == ScreenCloseHow.PURCHASED -> ScreenPaywallOutcome.Purchased
            lastPurchase == PurchaseOutcome.Pending -> ScreenPaywallOutcome.Pending
            lastPurchase == PurchaseOutcome.Cancelled && plan != null -> ScreenPaywallOutcome.Abandoned(plan)
            lastPurchase is PurchaseOutcome.Failed && plan != null -> ScreenPaywallOutcome.Failed(plan)
            else -> ScreenPaywallOutcome.Declined
        }
    }

    private fun fail(reason: ScreenFailure) {
        phase = ScreenPhase.FAILED
        effects += ScreenEffect.Fallback(reason)
        events += ScreenEvents.failed(plan.screen.id, reason)
    }

    private fun seconds(from: Long, to: Long): Long = maxOf(0L, (to - from) / 1000)

    private fun answer(id: JsonElement, result: JsonElement? = null, error: String? = null): String = buildJsonObject {
        put("id", id)
        put("ok", error == null)
        if (error != null) put("error", error) else put("result", result ?: JsonNull)
    }.toString()

    private companion object {
        const val PLAN_SELECTED = "plan_selected"
        val METHODS = setOf("ready", "purchase", "restore", "close", "action", "openURL", "haptic", "track", "next", "openOffer")
    }
}

private fun newPaywallId(): String = ByteArray(4).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

public object ScreenEvents {
    public fun shown(plan: ScreenPlan, readyMs: Long): ScreenEvent = ScreenEvent("screen_shown", buildJsonObject {
        put("screen", plan.screen.id)
        put("sha256", plan.screen.sha256)
        put("placement", plan.placement.name)
        put("campaign", plan.decision.campaign)
        put("price_tier", plan.decision.priceTier)
        put("ready_ms", readyMs)
        put("set_version", plan.decision.setVersion)
    })

    public fun action(plan: ScreenPlan, name: String, props: Map<String, String>): ScreenEvent = ScreenEvent("screen_action", buildJsonObject {
        props.forEach { (key, value) -> put(key, value) }
        put("screen", plan.screen.id)
        put("action", name)
    })

    public fun closed(plan: ScreenPlan, seconds: Long, how: ScreenCloseHow): ScreenEvent = ScreenEvent("screen_closed", buildJsonObject {
        put("screen", plan.screen.id)
        put("seconds", seconds)
        put("how", how.wire)
    })

    public fun failed(screen: String, reason: ScreenFailure): ScreenEvent = ScreenEvent("screen_failed", buildJsonObject {
        put("screen", screen)
        put("reason", reason.wire)
    })

    private fun paywall(plan: ScreenPlan, pwId: String) = buildJsonObject {
        put("source", plan.source)
        put("pw_id", pwId)
        put("screen", plan.screen.id)
        put("placement", plan.placement.name)
    }

    internal fun paywallShown(plan: ScreenPlan, pwId: String, nth: Int): ScreenEvent =
        ScreenEvent("paywall_shown", JsonObject(paywall(plan, pwId) + ("nth" to JsonPrimitive(nth))))

    internal fun purchaseTapped(plan: ScreenPlan, pwId: String, product: ScreenProduct, openSeconds: Long): ScreenEvent =
        ScreenEvent("paywall_purchase_tapped", JsonObject(paywall(plan, pwId) + mapOf("product" to JsonPrimitive(product.planPeriod), "open_s" to JsonPrimitive(openSeconds))))

    internal fun purchaseResult(plan: ScreenPlan, pwId: String, product: ScreenProduct, result: String, sheetSeconds: Long): ScreenEvent =
        ScreenEvent("paywall_purchase_result", JsonObject(paywall(plan, pwId) + mapOf(
            "product" to JsonPrimitive(product.planPeriod), "result" to JsonPrimitive(result), "sheet_s" to JsonPrimitive(sheetSeconds),
        )))

    internal fun paywallBackgrounded(plan: ScreenPlan, pwId: String, openSeconds: Long): ScreenEvent =
        ScreenEvent("paywall_backgrounded", JsonObject(paywall(plan, pwId) + ("open_s" to JsonPrimitive(openSeconds))))

    internal fun paywallClosed(plan: ScreenPlan, pwId: String, how: ScreenCloseHow, restored: Boolean, product: ScreenProduct?, openSeconds: Long): ScreenEvent =
        ScreenEvent("paywall_closed", JsonObject(paywall(plan, pwId) + buildMap {
            val purchased = how == ScreenCloseHow.PURCHASED
            put("result", JsonPrimitive(if (restored) "restored" else if (purchased) "purchased" else "dismissed"))
            put("via", JsonPrimitive(how.paywallVia))
            if (purchased && !restored && product != null) put("product", JsonPrimitive(product.planPeriod))
            put("open_s", JsonPrimitive(openSeconds))
        }))
}
