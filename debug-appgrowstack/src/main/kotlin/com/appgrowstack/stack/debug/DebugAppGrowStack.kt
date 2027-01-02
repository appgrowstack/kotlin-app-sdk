package com.appgrowstack.stack.debug

import com.appgrowstack.analytics.AnalyticsClient
import com.appgrowstack.analytics.AnalyticsValue
import com.appgrowstack.analytics.EnvelopeDebug
import com.appgrowstack.campaign.CampaignEngine
import com.appgrowstack.debug.DebugAnswer
import com.appgrowstack.debug.DebugBuildKind
import com.appgrowstack.debug.DebugCampaigns
import com.appgrowstack.debug.DebugEntitlementKind
import com.appgrowstack.debug.DebugInternalDevice
import com.appgrowstack.debug.DebugLaunchRequest
import com.appgrowstack.debug.DebugLoggedEvent
import com.appgrowstack.debug.DebugMenu
import com.appgrowstack.debug.DebugOffers
import com.appgrowstack.debug.DebugOverrides
import com.appgrowstack.debug.DebugReset
import com.appgrowstack.debug.DebugScenario
import com.appgrowstack.debug.DebugSessions
import com.appgrowstack.debug.DebugSource
import com.appgrowstack.debug.DebugStorage
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.purchases.EntitlementOverride
import com.appgrowstack.purchases.EntitlementOverrideKind
import com.appgrowstack.purchases.EntitlementOverriding
import com.appgrowstack.purchases.EntitlementResolver
import com.appgrowstack.purchases.PurchaseCatalog
import com.appgrowstack.purchases.PurchaseFailure
import com.appgrowstack.purchases.PurchaseOutcome
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePlan
import com.appgrowstack.purchases.PurchaseSimulating
import com.appgrowstack.purchases.PurchaseStore
import com.appgrowstack.purchases.RestoreOutcome
import com.appgrowstack.purchases.StoreTransaction
import com.appgrowstack.campaign.OfferWindows
import com.appgrowstack.campaign.Paywall
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

public fun AppGrowStack.debugMenu(
    storage: DebugStorage,
    resets: List<DebugReset> = emptyList(),
    scenarios: List<DebugScenario> = emptyList(),
    webDomain: String? = null,
    entitlements: () -> EntitlementResolver? = { null },
    catalog: () -> PurchaseCatalog = { PurchaseCatalog.EMPTY },
    campaignEngine: () -> CampaignEngine? = { null },
    paywall: () -> Paywall? = { null },
    campaigns: (() -> DebugCampaigns?)? = null,
    offers: (() -> DebugOffers?)? = null,
    sessions: () -> DebugSessions? = { null },
    internalDevice: DebugInternalDevice? = null,
    analytics: () -> AnalyticsClient? = { null },
    renewInstall: suspend () -> Unit = {},
    exit: () -> Unit = { kotlin.system.exitProcess(0) },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
): DebugMenu {
    val stack = this
    var adapter: Triple<CampaignEngine, Paywall?, DebugCampaigns>? = null
    val campaignsPort: () -> DebugCampaigns? = campaigns ?: {
        campaignEngine()?.let { engine ->
            val shown = paywall()
            adapter?.takeIf { it.first === engine && it.second === shown }?.third
                ?: (shown?.let { PaywallDebugging(engine, it, stack.app.environment.value, scope) } ?: CampaignEngineDebugging(engine, stack.app.environment.value))
                    .also { adapter = Triple(engine, shown, it) }
        }
    }
    var offersAdapter: Pair<OfferWindows, OfferWindowsDebugging>? = null
    val offersPort: () -> DebugOffers? = offers ?: {
        paywall()?.offerWindows?.let { windows ->
            offersAdapter?.takeIf { it.first === windows }?.second ?: OfferWindowsDebugging(windows).also { offersAdapter = windows to it }
        }
    }
    val host = AppGrowStackDebugHost(
        stack, entitlements, catalog, campaignEngine, campaignsPort, offersPort, sessions, internalDevice, analytics, renewInstall, exit, scope,
    )
    val menu = DebugMenu(host, storage, resets, scenarios, webDomain, scope = scope)
    scope.launch { me.updates.collect { menu.refreshVisibility() } }
    return menu
}

public val DebugMenu.entitlementOverriding: EntitlementOverriding
    get() = EntitlementOverriding {
        entitlementOverride()?.let { o ->
            EntitlementOverride(
                when (o.kind) {
                    DebugEntitlementKind.PREMIUM -> EntitlementOverrideKind.PREMIUM
                    DebugEntitlementKind.FREE -> EntitlementOverrideKind.FREE
                    DebugEntitlementKind.EXPIRED -> EntitlementOverrideKind.EXPIRED
                },
                o.productId,
            )
        }
    }

public fun DebugMenu.purchaseSimulating(store: PurchaseStore = PurchaseStore.PLAY_STORE, now: () -> Instant = Instant::now): PurchaseSimulating =
    object : PurchaseSimulating {
        override suspend fun purchase(pkg: PurchasePackage): PurchaseOutcome? = when (simulatedPurchase(pkg.productId, grantsPremium = pkg.plan != PurchasePlan.CONSUMABLE)) {
            null -> null
            DebugAnswer.SUCCESS -> PurchaseOutcome.Purchased(
                StoreTransaction(store, pkg.productId, SIMULATED, now(), environment = SIMULATED, signed = "", basePlan = pkg.basePlan),
            )
            DebugAnswer.PENDING -> PurchaseOutcome.Pending
            DebugAnswer.CANCELLED -> PurchaseOutcome.Cancelled
            else -> PurchaseOutcome.Failed(PurchaseFailure.Store(SIMULATED))
        }

        override suspend fun restore(): RestoreOutcome? = when (simulatedRestore()) {
            null -> null
            DebugAnswer.RESTORED -> RestoreOutcome.Restored(emptyList())
            DebugAnswer.NOTHING -> RestoreOutcome.NothingToRestore
            else -> RestoreOutcome.Failed(PurchaseFailure.Store(SIMULATED))
        }
    }

public fun DebugMenu.envelopeDebug(): EnvelopeDebug? = context?.let { c -> EnvelopeDebug(c.kinds.map { it.wire }, c.clockOffsetS) }

public fun DebugMenu.tracking(client: AnalyticsClient, now: () -> Long = System::currentTimeMillis): AnalyticsClient = AnalyticsClient { event ->
    if (effective.isolated) return@AnalyticsClient
    events.add(DebugLoggedEvent(event.name, event.occurredAtMs ?: now(), event.parameters.mapValues { json(it.value) }, context != null))
    client.track(event)
}

public object AppGrowStackDebugLaunch {
    public const val MENU_ARGUMENT: String = "-AppGrowStackDebug"
    public const val SCENARIO_ARGUMENT: String = "-AppGrowStackScenario"
    public const val SCENARIO_ENVIRONMENT: String = "APPGROWSTACK_SCENARIO"
    public const val MENU_EXTRA: String = "appgrowstack_debug"
    public const val SCENARIO_EXTRA: String = "appgrowstack_scenario"

    public fun arguments(arguments: List<String>, environment: Map<String, String> = emptyMap()): DebugLaunchRequest {
        val index = arguments.indexOf(SCENARIO_ARGUMENT)
        val scenario = arguments.getOrNull(index + 1)?.takeIf { index >= 0 } ?: environment[SCENARIO_ENVIRONMENT]
        return DebugLaunchRequest(opensMenu = MENU_ARGUMENT in arguments, scenario = scenario?.takeIf { it.isNotBlank() })
    }

    public fun extras(extras: Map<String, Any?>): DebugLaunchRequest {
        val menu = when (val value = extras[MENU_EXTRA]) {
            is Boolean -> value
            is String -> value == "true" || value == "1"
            else -> false
        }
        return DebugLaunchRequest(opensMenu = menu, scenario = (extras[SCENARIO_EXTRA] as? String)?.takeIf { it.isNotBlank() })
    }
}

public fun debugServer(
    storage: DebugStorage,
    reason: AppEnvironment.Reason,
    default: AppGrowStackServer = AppGrowStackServer.Production,
): AppGrowStackServer {
    if (DebugBuildKind.of(reason) != DebugBuildKind.DEVELOPMENT) return default
    return when (val source = DebugOverrides.decode(storage.read()).source) {
        DebugSource.Staging -> AppGrowStackServer.Staging
        is DebugSource.Local -> AppGrowStackServer.Local(source.url)
        null -> default
    }
}

private const val SIMULATED = "simulated"

private fun json(value: AnalyticsValue): JsonPrimitive = when (value) {
    is AnalyticsValue.Text -> JsonPrimitive(value.value)
    is AnalyticsValue.Count -> JsonPrimitive(value.value)
    is AnalyticsValue.Number -> JsonPrimitive(value.value)
    is AnalyticsValue.Flag -> JsonPrimitive(value.value)
}

