# Debug menu

One menu for developers and testers: override Premium, show any campaign, start onboarding again, move the clock and read the SDK's state, without each app building its own.

[Japanese](debug.ja.md)

## Features

- **Who sees what is decided by the build and the server's mark.** `DebugVisibility.of(reason, marks)` follows the shared table `debug/visibility`. Development builds see everything. Test builds (`play_test`) see the read items, and the override items only for people the server marked `internal_owner` or `internal_tester`. Store builds (`play_store`, `sideloaded`) open only for marked people and never show overrides
- **Saved overrides are not read where overrides are not shown.** The override is kept on the device, but a store build does not read it, even after an update from a test build
- **One clock.** `stack.clock` is an `AppGrowStackClock`. Moving the clock in the menu moves every SDK part that reads `stack.clock` (campaign days, offer windows, entitlement expiry). Event times stay real; the offset goes to `context.debug.clock_offset_s`. It follows the shared table `debug/clock`
- **Counting goes on while overriding.** Every event sent while an override is active carries `context.debug` (`overrides`, `clock_offset_s`) in the envelope, in its own batch, so the server can leave the person out of counts
- **Simulated purchases.** With `debug.purchase.simulate` on, `EntitlementResolver.purchase` and `restore` ask "success, cancelled, pending, failed" (or "something to restore, nothing, failed") instead of calling the store; success overrides Premium with that product. Nothing reaches the store or the server
- **Scenarios run in development builds, and in test builds when you say so.** With `DebugScenarioBuilds.DEVELOPMENT_AND_TEST` a scenario is also in the menu of a test build, for a person with a mark. A store build never shows or runs one. The launch extra, the argument, the environment value and `isolate()` work only in development builds. A scenario can fix the clock, override the entitlement, turn on simulated purchases and stop sending events. It starts from the menu, from the launch extra `appgrowstack_scenario`, or from the argument `-AppGrowStackScenario` and the environment value `APPGROWSTACK_SCENARIO`
- **Changes show at the top of the menu.** The first line of the menu says what is changed (`DebugMenu.summary()`, `isChanged`). Nothing is drawn over the app

## Quick Start

```kotlin
val debugStorage = FileDebugStorage(filesDir)
val stack = AppGrowStack(
    publicKey = BuildConfig.APPGROWSTACK_KEY,
    signingKeys = signingKeys,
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
        DebugScenario("last_minute", "One minute before the end", DebugScenarioBuilds.DEVELOPMENT_AND_TEST) { Trials.lastMinute() },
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

The menu is laid out like the iOS Settings app: one line per item, a colored icon on the left, the current value on the right. The top line says what is changed ("Changed for testing: Premium · Date +3d" or "No changes"); nothing is drawn over the app. Items are ordered by how often they are used, and the ids and order are the same in Swift and Kotlin (`DebugItems`, `DebugSection`).

Items that need something the app does not have are left out: purchases, experiments, campaigns, offers and session records each bring their own items. What the app passes to `debugMenu(...)` decides it. `DebugFeature` names them.

| Section | id | Label | Group | What it does |
|---|---|---|---|---|
| Common | `debug.entitlement.override` | Subscription status | override | Don't change, Premium, Free or Expired, and the plan |
|  | `debug.reset.onboarding` | Redo onboarding | override | Only when the app registers the onboarding reset; also erases `first_launch` and `campaign.counts` |
|  | `debug.clock.offset` | Move the app's date | override | +1 hour, +1 day, +7 days, +30 days, a chosen date, back to today |
|  | `debug.purchase.simulate` | Test purchases without paying | override | Buy and restore ask for the result instead of calling the store |
|  | `debug.experiment.pin` | Choose A/B test variants | override | One variant per experiment |
|  | `debug.reset.overrides` | Undo all test changes | override | Erases every change made in the menu |
| Show a screen now (ignores conditions) | `debug.present.placement` | Show by placement | override | Shows the campaign a placement would pick, ignoring conditions and limits |
|  | `debug.present.screen` | Show a screen | override | A screen with a chosen placement's values |
|  | `debug.present.campaign` | Show a campaign | override | A campaign, or one step of its flow |
|  | `debug.present.link` | Open from a link | override | Opens a `/app/preview/` link |
| Erase | `debug.reset.<id>` | Erase <title> | override | The app's resets (the title is a noun) |
|  | `debug.offers.clear` | Reset all offers | override | Erases offer windows and the offer campaigns' counts |
|  | `debug.reset.campaign.counts` | Erase screen show counts | override |  |
|  | `debug.reset.first_launch` | Erase the first open date | override |  |
|  | `debug.reset.campaign.sides` | Erase A/B test groups | override | Holdout sides and experiment assignments |
|  | `debug.reset.offers` | Erase offer timers | override |  |
|  | `debug.reset.entitlement.cache` | Erase the saved purchase check | override | The entitlement cache and unsent transactions |
|  | `debug.reset.campaign.set` | Erase settings from the server | override | The local set and bundles |
|  | `debug.reset.everything` | Erase everything and start over | override | Erases everything, renews the install id and closes the app |
| This device | `debug.internal_device` | Leave this device out of analytics | read |  |
|  | `debug.export` | Copy the current state | read | One JSON (`DebugExport`) with the boards, the changes, the last 20 traces and the last 50 events |
| Inspect | `debug.board.entitlement` | Subscription details | read | Every field of the entitlement, the store's own answer, the remote grant |
|  | `debug.board.traces` | Why a screen showed or not | read | The last 20 decision traces |
|  | `debug.board.explain` | Which screen would show now | read | Decides without showing or recording |
|  | `debug.board.events` | Sent events | read | The last 50 events |
|  | `debug.board.campaigns` | Campaigns | read |  |
|  | `debug.board.offers` | Offer timers | read |  |
|  | `debug.board.set` | Settings from the server | read | Set version, how it was read, time, ETag |
|  | `debug.board.sessions` | Session recording status | read | Only with session records |
|  | `debug.board.state` | App and device | read | Build, SDK version, ids, marks, groups, clock offset, server |
| Development | `debug.source` | Server | development | Production, staging or local; switching closes the app |
|  | `debug.scenario.<id>` | (the scenario's title) | development, or override with `DEVELOPMENT_AND_TEST` | The app's scenarios |

## API

| Type | What it does |
|---|---|
| `DebugMenu` | The menu's state: `items`, `visibility`, `overrides`, `effective`, `isOpen`, `open(via)`, `handle(url)`, `launch(request)`, `overrideEntitlement`, `simulatePurchases`, `moveClock`, `pinExperiment`, `switchSource`, `reset(id)`, `resetEverything`, `clearOffers`, `applyScenario`, `present*`, `export()`, `summary()`, `isChanged`, `context` |
| `DebugVisibility`, `DebugBuildKind`, `DebugGroup`, `DebugOpening` | Who sees which group and how the menu opens (`debug/visibility`) |
| `DebugClock`, `DebugClockOp` | Adding, setting and resetting the offset (`debug/clock`) |
| `DebugItems`, `DebugFeature` | Item ids, their order, and what an item needs |
| `DebugReset`, `DebugScenario`, `DebugScenarioBuilds`, `DebugScenarioContext` | What the app registers |
| `DebugOverrides`, `DebugStorage`, `FileDebugStorage`, `MemoryDebugStorage` | The saved overrides |
| `DebugCampaigns`, `DebugOffers`, `DebugSessions`, `DebugInternalDevice` | Contracts the menu reads; a paywall or campaign runtime implements `DebugCampaigns` |
| `DebugExport`, `DebugSnapshot` | The exported JSON |
| `DebugMenuHost`, `Modifier.debugMenuTrigger`, `DebugMenuScreen` | The Compose menu and 7-tap trigger (`debug-compose`) |
| `AppGrowStack.debugMenu`, `entitlementOverriding`, `purchaseSimulating`, `envelopeDebug`, `tracking`, `debugServer`, `AppGrowStackDebugLaunch`, `CampaignEngineDebugging` | The AppGrowStack connector (`debug-appgrowstack`) |
| `PaywallDebugging`, `OfferWindowsDebugging` | The paywall and its offer windows in the menu: gates, steps, traces, why a placement shows, showing a step or a screen, and the windows on the menu's clock (`debugMenu(paywall = …)`) |
