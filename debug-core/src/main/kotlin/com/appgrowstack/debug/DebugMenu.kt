package com.appgrowstack.debug

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

public enum class DebugAnswer(public val wire: String) {
    SUCCESS("success"), CANCELLED("cancelled"), PENDING("pending"), FAILED("failed"), RESTORED("restored"), NOTHING("nothing");

    public companion object {
        public fun of(wire: String): DebugAnswer? = entries.firstOrNull { it.wire == wire }
    }
}

public sealed interface DebugQuestion {
    public val answers: List<DebugAnswer>

    public data class Purchase(val productId: String) : DebugQuestion {
        override val answers: List<DebugAnswer> = listOf(DebugAnswer.SUCCESS, DebugAnswer.CANCELLED, DebugAnswer.PENDING, DebugAnswer.FAILED)
    }

    public data object Restore : DebugQuestion {
        override val answers: List<DebugAnswer> = listOf(DebugAnswer.RESTORED, DebugAnswer.NOTHING, DebugAnswer.FAILED)
    }
}

public data class DebugContext(val kinds: List<DebugOverrideKind>, val clockOffsetS: Long?)

public class DebugMenu(
    public val host: DebugHost,
    private val storage: DebugStorage,
    public val resets: List<DebugReset> = emptyList(),
    public val scenarios: List<DebugScenario> = emptyList(),
    public val webDomain: String? = null,
    public val events: DebugEventLog = DebugEventLog(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    init {
        require(resets.map { it.id }.toSet().size == resets.size) { "DebugMenu: 消す項目の id が重なっている" }
        require(scenarios.map { it.id }.toSet().size == scenarios.size) { "DebugMenu: シナリオの id が重なっている" }
    }

    private val stored = MutableStateFlow(DebugOverrides.decode(storage.read()))
    private val seen = MutableStateFlow(DebugVisibility.of(host.reason, host.marks()))
    private val openFlow = MutableStateFlow(false)
    private val questionFlow = MutableStateFlow<DebugQuestion?>(null)
    private val turn = Any()
    private var pending: CompletableDeferred<DebugAnswer>? = null

    public val overrides: StateFlow<DebugOverrides> = stored.asStateFlow()

    public val visibility: StateFlow<DebugVisibility> = seen.asStateFlow()

    public val isOpen: StateFlow<Boolean> = openFlow.asStateFlow()

    public val question: StateFlow<DebugQuestion?> = questionFlow.asStateFlow()

    @Volatile
    public var unknownScenario: String? = null
        private set

    public val effective: DebugOverrides get() = effective(stored.value, seen.value)

    public val items: List<DebugItem>
        get() = DebugItems.visible(seen.value, resets.map { it.id }, scenarios, features)

    private val features: Set<DebugFeature>
        get() = buildSet {
            if (host.hasPurchases) add(DebugFeature.PURCHASES)
            if (host.campaigns() != null) addAll(listOf(DebugFeature.CAMPAIGNS, DebugFeature.EXPERIMENTS))
            if (host.offers() != null) add(DebugFeature.OFFERS)
            if (host.sessions() != null) add(DebugFeature.SESSIONS)
        }

    public val context: DebugContext?
        get() = effective.takeIf { it.isActive }?.let { DebugContext(it.kinds, it.clockOffsetS.takeIf { offset -> offset != 0L }) }

    init {
        host.apply(effective)
    }

    public fun entitlementOverride(): DebugEntitlementOverride? = effective.entitlement

    public fun summary(text: DebugText = DebugText.of()): String = text.summary(effective)

    public val isChanged: Boolean get() = effective.isActive

    public fun refreshVisibility() {
        val next = DebugVisibility.of(host.reason, host.marks())
        if (next == seen.value) return
        seen.value = next
        host.apply(effective)
    }

    public suspend fun refresh() {
        host.refresh()
        refreshVisibility()
        host.campaigns()?.refresh()
    }

    public suspend fun open(via: DebugOpening): Boolean {
        if (via == DebugOpening.LINK) {
            host.refresh()
            refreshVisibility()
        }
        if (!seen.value.opens(via)) return false
        if (via != DebugOpening.LINK) {
            host.refresh()
            refreshVisibility()
        }
        openFlow.value = true
        record(DebugEvents.OPENED, "via" to JsonPrimitive(via.wire))
        return true
    }

    public fun openLater(via: DebugOpening): Job = scope.launch { open(via) }

    public fun close() {
        openFlow.value = false
    }

    public fun handle(url: String): Boolean {
        when (val link = DebugLink.parse(url, webDomain) ?: return false) {
            DebugLink.Menu -> openLater(DebugOpening.LINK)
            is DebugLink.Preview -> if (seen.value.shows(DebugGroup.OVERRIDE) && host.handlePreview(link.url)) {
                record(DebugEvents.OVERRIDE_CHANGED, "kind" to JsonPrimitive("preview"))
            }
            is DebugLink.OwnerClaim -> scope.launch {
                if (host.claimOwner(link.url)) {
                    host.refresh()
                    refreshVisibility()
                    record(DebugEvents.OVERRIDE_CHANGED, "kind" to JsonPrimitive("owner_claim"))
                }
            }
        }
        return true
    }

    public suspend fun launch(request: DebugLaunchRequest) {
        request.scenario?.takeIf { seen.value.shows(DebugGroup.DEVELOPMENT) }?.let { applyScenario(it, exits = false) }
        if (request.opensMenu) open(DebugOpening.LAUNCH)
    }

    public fun overrideEntitlement(override: DebugEntitlementOverride?): Boolean =
        change("entitlement", JsonPrimitive(override?.kind?.wire ?: "actual"), override?.productId) { it.copy(entitlement = override) }

    public fun simulatePurchases(on: Boolean): Boolean =
        change("purchase", JsonPrimitive(if (on) "on" else "off")) { it.copy(purchaseSimulation = on) }

    public fun moveClock(op: DebugClockOp): Boolean {
        val now = host.deviceNowMs()
        val next = DebugClock.apply(now, stored.value.clockOffsetS, op)
        return change("clock", JsonPrimitive(next)) { it.copy(clockOffsetS = next) }
    }

    public fun pinExperiment(experiment: String, variant: String?): Boolean =
        change("experiment", JsonPrimitive(variant ?: "none"), experiment = experiment) {
            it.copy(experiments = if (variant == null) it.experiments - experiment else it.experiments + (experiment to variant))
        }

    public suspend fun switchSource(source: DebugSource?): Boolean {
        if (!change("source", JsonPrimitive(source?.wire ?: "production"), group = DebugGroup.DEVELOPMENT) { it.copy(source = source) }) return false
        listOf(DebugReset.CAMPAIGN_SET, DebugReset.CAMPAIGN_COUNTS, DebugReset.ENTITLEMENT_CACHE).forEach { host.resetSdk(it) }
        host.exit()
        return true
    }

    public fun setInternalDevice(on: Boolean): Boolean {
        val device = host.internalDevice ?: return false
        if (!seen.value.shows(DebugGroup.READ)) return false
        device.isOn = on
        record(DebugEvents.OVERRIDE_CHANGED, "kind" to JsonPrimitive("internal_device"), "value" to JsonPrimitive(if (on) "on" else "off"))
        return true
    }

    public suspend fun reset(id: String): Boolean {
        if (!seen.value.shows(DebugGroup.OVERRIDE)) return false
        val registered = resets.firstOrNull { it.id == id }
        when {
            registered != null && id == DebugReset.ONBOARDING -> {
                registered.reset()
                host.resetSdk(DebugReset.FIRST_LAUNCH)
                host.resetSdk(DebugReset.CAMPAIGN_COUNTS)
            }
            registered != null -> registered.reset()
            id in DebugReset.SDK -> resetSdk(id)
            else -> return false
        }
        record(DebugEvents.RESET, "id" to JsonPrimitive(id))
        return true
    }

    public suspend fun resetEverything(): Boolean {
        if (!seen.value.shows(DebugGroup.OVERRIDE)) return false
        record(DebugEvents.RESET, "id" to JsonPrimitive(DebugReset.EVERYTHING))
        resets.forEach { it.reset() }
        DebugReset.SDK.forEach { resetSdk(it) }
        host.renewInstall()
        host.exit()
        return true
    }

    public suspend fun clearOffers(): Boolean {
        if (!seen.value.shows(DebugGroup.OVERRIDE)) return false
        resetSdk(DebugReset.OFFERS)
        record(DebugEvents.RESET, "id" to JsonPrimitive(DebugReset.OFFERS))
        return true
    }

    public suspend fun applyScenario(id: String): Boolean = applyScenario(id, exits = true)

    public suspend fun presentPlacement(placement: String): Boolean = presenting { it.presentPlacement(placement) }

    public suspend fun presentCampaign(campaign: String, step: String? = null): Boolean = presenting { it.presentCampaign(campaign, step) }

    public suspend fun presentScreen(screen: String, placement: String?): Boolean = presenting { it.presentScreen(screen, placement) }

    public fun presentLink(url: String): Boolean = seen.value.shows(DebugGroup.OVERRIDE) && handle(url)

    public suspend fun ask(question: DebugQuestion): DebugAnswer {
        val answer = CompletableDeferred<DebugAnswer>()
        synchronized(turn) {
            pending?.complete(question.answers.last())
            pending = answer
            questionFlow.value = question
        }
        return try {
            answer.await()
        } finally {
            synchronized(turn) {
                if (pending === answer) {
                    pending = null
                    questionFlow.value = null
                }
            }
        }
    }

    public fun answer(answer: DebugAnswer): Boolean = synchronized(turn) {
        val question = questionFlow.value ?: return false
        if (answer !in question.answers) return false
        pending?.complete(answer) ?: false
    }

    public suspend fun simulatedPurchase(productId: String, grantsPremium: Boolean = true): DebugAnswer? {
        if (!effective.purchaseSimulation) return null
        val answer = ask(DebugQuestion.Purchase(productId))
        if (answer == DebugAnswer.SUCCESS && grantsPremium) overrideEntitlement(DebugEntitlementOverride(DebugEntitlementKind.PREMIUM, productId))
        return answer
    }

    public suspend fun simulatedRestore(): DebugAnswer? {
        if (!effective.purchaseSimulation) return null
        val answer = ask(DebugQuestion.Restore)
        if (answer == DebugAnswer.RESTORED) {
            val product = stored.value.entitlement?.productId ?: host.products().firstOrNull()
            overrideEntitlement(DebugEntitlementOverride(DebugEntitlementKind.PREMIUM, product))
        }
        return answer
    }

    public fun snapshot(): DebugSnapshot = DebugSnapshot(
        exportedAtMs = host.deviceNowMs(),
        zone = host.zone,
        sdk = host.sdk,
        state = host.state(),
        marks = host.marks(),
        entitlement = host.entitlement(),
        set = host.campaigns()?.set(),
        overrides = stored.value,
        readsOverrides = seen.value.readsOverrides,
        offers = host.offers()?.offers() ?: emptyList(),
        traces = host.campaigns()?.traces() ?: emptyList(),
        events = events.events,
    )

    public fun export(): String = DebugExport.json(snapshot()).toString()

    private suspend fun presenting(block: suspend (DebugCampaigns) -> Boolean): Boolean {
        if (!seen.value.shows(DebugGroup.OVERRIDE)) return false
        val campaigns = host.campaigns() ?: return false
        if (!block(campaigns)) return false
        close()
        return true
    }

    private suspend fun resetSdk(id: String) {
        when (id) {
            DebugReset.OVERRIDES -> {
                stored.value = DebugOverrides.NONE
                storage.write(null)
                host.apply(effective)
            }
            DebugReset.OFFERS -> host.offers()?.clear(server = host.marks().any { it in DebugVisibility.MARKS })
            else -> host.resetSdk(id)
        }
    }

    private suspend fun applyScenario(id: String, exits: Boolean): Boolean {
        val scenario = scenarios.firstOrNull { it.id == id }
        if (scenario == null) {
            unknownScenario = id
            return false
        }
        if (!seen.value.shows(scenario.builds.group)) return false
        scenario.apply(scenarioContext)
        record(DebugEvents.SCENARIO_APPLIED, "id" to JsonPrimitive(id))
        if (exits) host.exit()
        return true
    }

    private val scenarioContext = object : DebugScenarioContext {
        override fun fixClock(at: Instant) {
            moveClock(DebugClockOp.SetAt(at.toEpochMilli()))
        }

        override fun overrideEntitlement(override: DebugEntitlementOverride?) {
            this@DebugMenu.overrideEntitlement(override)
        }

        override fun simulatePurchases(on: Boolean) {
            this@DebugMenu.simulatePurchases(on)
        }

        override fun isolate() {
            change("isolate", JsonPrimitive("on"), group = DebugGroup.DEVELOPMENT) { it.copy(isolated = true) }
        }
    }

    private fun change(
        kind: String,
        value: JsonPrimitive,
        productId: String? = null,
        experiment: String? = null,
        group: DebugGroup = DebugGroup.OVERRIDE,
        update: (DebugOverrides) -> DebugOverrides,
    ): Boolean {
        if (!seen.value.shows(group)) return false
        val before = stored.value
        val next = update(before)
        if (next == before) return true
        stored.value = next
        storage.write(next.takeIf { it != DebugOverrides.NONE }?.encode())
        host.apply(effective)
        val props = buildList {
            add("kind" to JsonPrimitive(kind))
            add("value" to value)
            productId?.let { add("product_id" to JsonPrimitive(it)) }
            experiment?.let { add("experiment" to JsonPrimitive(it)) }
        }
        record(DebugEvents.OVERRIDE_CHANGED, *props.toTypedArray())
        return true
    }

    private fun record(name: String, vararg props: Pair<String, JsonPrimitive>) {
        host.record(name, props.toMap())
    }

    private fun effective(overrides: DebugOverrides, visibility: DebugVisibility): DebugOverrides = when {
        !visibility.readsOverrides -> DebugOverrides.NONE
        visibility.shows(DebugGroup.DEVELOPMENT) -> overrides
        else -> overrides.copy(source = null, isolated = false)
    }
}
