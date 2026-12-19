# Debug menu

One menu for developers and testers: override Premium, show any campaign, start onboarding again, move the clock and read the SDK's state, without each app building its own.

[Japanese](debug.ja.md)

## Features

- **Who sees what is decided by the build and the server's mark.** `DebugVisibility.of(reason, marks)` follows the shared table `debug/visibility`. Development builds see everything. Test builds (`play_test`) see the read items, and the override items only for people the server marked `internal_owner` or `internal_tester`. Store builds (`play_store`, `sideloaded`) open only for marked people and never show overrides
- **Saved overrides are not read where overrides are not shown.** The override is kept on the device, but a store build does not read it, even after an update from a test build
- **One clock.** `stack.clock` is an `AppGrowStackClock`. Moving the clock in the menu moves every SDK part that reads `stack.clock` (campaign days, offer windows, entitlement expiry). Event times stay real; the offset goes to `context.debug.clock_offset_s`. It follows the shared table `debug/clock`
- **Counting goes on while overriding.** Every event sent while an override is active carries `context.debug` (`overrides`, `clock_offset_s`) in the envelope, in its own batch, so the server can leave the person out of counts
- **Simulated purchases.** With `debug.purchase.simulate` on, `EntitlementResolver.purchase` and `restore` ask "success, cancelled, pending, failed" (or "something to restore, nothing, failed") instead of calling the store; success overrides Premium with that product. Nothing reaches the store or the server
- **Scenarios run only in development builds.** A scenario can fix the clock, override the entitlement, turn on simulated purchases, stop sending events and hide the banner. It starts from the menu, from the launch extra `appgrowstack_scenario`, or from the argument `-AppGrowStackScenario` and the environment value `APPGROWSTACK_SCENARIO`
- **A banner while overriding.** `DebugMenuHost` shows a thin banner at the top while any override is active; a tap opens the menu

## Quick Start

```kotlin
val debugStorage = FileDebugStorage(filesDir)
val stack = AppGrowStack(
    publicKey = BuildConfig.APPGROWSTACK_KEY,
    server = debugServer(debugStorage, environment.reason),
    installId = installId,
    app = app,
    storage = FileAppGrowStackStorage(filesDir),
)

lateinit var purchases: AppGrowStackPurchases
lateinit var analytics: AnalyticsClient
lateinit var paywall: Paywall
val debug = stack.debugMenu(
    storage = debugStorage,
    resets = listOf(
        DebugReset(DebugReset.ONBOARDING, "Onboarding") { onboarding.reset() },
        DebugReset("records", "Records") { records.eraseAll() },
    ),
    scenarios = listOf(
        DebugScenario("offer_step", "Offer step") { context -> Scenarios.offerStep(context) },
    ),
    webDomain = "example.app",
    entitlements = { purchases.entitlements },
    catalog = { catalog },
    campaignEngine = { campaigns },
    paywall = { paywall },
    analytics = { analytics },
)
purchases = stack.purchases(
    purchasing = Purchasing.playBilling(context) { foreground.activity },
    store = FileEntitlementStore(filesDir),
    catalog = { catalog },
    overriding = debug.entitlementOverriding,
    simulating = debug.purchaseSimulating(),
)
analytics = debug.tracking(
    AnalyticsBatchSink(app = "example", endpoint = endpoint, directory = filesDir, context = { envelope }, debug = debug::envelopeDebug),
)

appScope.launch { debug.launch(AppGrowStackDebugLaunch.extras(intent.extras.toMap())) }

setContent {
    DebugMenuHost(debug) { App() }
}

Text(appVersion, modifier = Modifier.debugMenuTrigger(debug))

override fun onNewIntent(intent: Intent) {
    if (intent.data?.let { debug.handle(it.toString()) } == true) return
}
```

## Who sees what

| Build | No mark | Marked |
|---|---|---|
| Development (`debuggable`, `debug_build`, `simulator`, `xcode`, `development_signed`) | Everything; opens by shake, 7 taps, link and launch | Everything |
| Test (`play_test`, `testflight`) | Read items; opens by shake, 7 taps and link | Read and override items |
| Store (`play_store`, `app_store`, `sideloaded`) | Nothing; does not open | Read items; opens by 7 taps and link |

Opening the menu reads the groups and the entitlement again. The link `https://<web_domain>/app/debug` reads the groups before deciding whether to open.

## Items

The ids and their order are the same as the Swift SDK.

| id | Group | What it does |
|---|---|---|
| `debug.reset.onboarding` | read+override | Start onboarding again (only when the app registers `DebugReset.ONBOARDING`) |
| `debug.board.state` | read | Build, environment reason, SDK version, install id, person id, device hash, marks, groups, price tier, clock offset, source |
| `debug.board.entitlement` | read | Every field of `Entitlement`, cache time, the store's own answer, the remote grant |
| `debug.board.set` | read | Set version, how it was read, time, ETag, publication |
| `debug.board.campaigns` | read | Campaign id, type, status, `paywall` |
| `debug.board.traces` | read | Recent decision traces |
| `debug.board.explain` | read | Decide without showing or recording |
| `debug.board.events` | read | The last 50 events; `context.debug` ones are marked |
| `debug.board.sessions` | read | Session state (only with session records) |
| `debug.board.offers` | read | Offer windows |
| `debug.export` | read | Copy one JSON (`DebugExport`) |
| `debug.internal_device` | read | Leave this device out of counts |
| `debug.entitlement.override` | override | Actual, Premium, Free or Expired, with a product |
| `debug.purchase.simulate` | override | Buy and restore without the store |
| `debug.present.placement` | override | Show the campaign a placement would pick, skipping conditions |
| `debug.present.campaign` | override | Show a campaign |
| `debug.present.screen` | override | Show a screen |
| `debug.present.link` | override | Open a `/app/preview/` link |
| `debug.reset.<id>` | override | The app's resets, then `campaign.counts`, `campaign.sides`, `campaign.set`, `entitlement.cache`, `offers`, `first_launch`, `overrides` |
| `debug.reset.everything` | override | Erase everything, renew the install and close the app |
| `debug.clock.offset` | override | Add 1 hour, 1 day, 7 days, 30 days, pick a time, reset |
| `debug.experiment.pin` | override | Pin a variant per experiment |
| `debug.offers.clear` | override | Erase offer windows |
| `debug.source` | development | Production, staging or local |
| `debug.scenario.<id>` | development | The app's scenarios |

## API

| Type | What it does |
|---|---|
| `DebugMenu` | The menu's state: `items`, `visibility`, `overrides`, `effective`, `isOpen`, `open(via)`, `handle(url)`, `launch(request)`, `overrideEntitlement`, `simulatePurchases`, `moveClock`, `pinExperiment`, `switchSource`, `reset(id)`, `resetEverything`, `clearOffers`, `applyScenario`, `present*`, `export()`, `banner()`, `context` |
| `DebugVisibility`, `DebugBuildKind`, `DebugGroup`, `DebugOpening` | Who sees which group and how the menu opens (`debug/visibility`) |
| `DebugClock`, `DebugClockOp` | Adding, setting and resetting the offset (`debug/clock`) |
| `DebugItems` | Item ids and their order |
| `DebugReset`, `DebugScenario`, `DebugScenarioContext` | What the app registers |
| `DebugOverrides`, `DebugStorage`, `FileDebugStorage`, `MemoryDebugStorage` | The saved overrides |
| `DebugCampaigns`, `DebugOffers`, `DebugSessions`, `DebugInternalDevice` | Contracts the menu reads; a paywall or campaign runtime implements `DebugCampaigns` |
| `DebugExport`, `DebugSnapshot` | The exported JSON |
| `DebugMenuHost`, `Modifier.debugMenuTrigger`, `DebugMenuScreen` | The Compose menu, banner and 7-tap trigger (`debug-compose`) |
| `AppGrowStack.debugMenu`, `entitlementOverriding`, `purchaseSimulating`, `envelopeDebug`, `tracking`, `debugServer`, `AppGrowStackDebugLaunch`, `CampaignEngineDebugging` | The AppGrowStack connector (`debug-appgrowstack`) |
| `PaywallDebugging`, `OfferWindowsDebugging` | The paywall and its offer windows in the menu: gates, steps, traces, why a placement shows, showing a step or a screen, and the windows on the menu's clock (`debugMenu(paywall = …)`) |
