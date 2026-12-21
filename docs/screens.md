# Screens

Show paywalls, onboarding pages, sheets and cards in your Android app without shipping a new build.
Each screen is one HTML bundle, fetched ahead of time and kept by its sha256, then shown in a
locked-down WebView that cannot reach the network. Prices come from your store, never from the bundle.

## Features

- **Placements.** `screens.register("locked_feature", facts, source = "limit") { result -> }` gives `purchased`, `closed`
  or `skipped` (nothing to show: show your own screen). `source` is what opened the paywall (the catalog's
  `PaywallSource`) and goes into every `paywall_*` record; without it the placement is used. The result and `onAction` come on the main
  thread (`RemoteScreens(callbacks = …)` changes it), so they can update the UI. Cards and banners go in your layout with
  `RemoteScreenSlot(placement = "home_top")`, which takes no room until the bundle is ready
- **Decline signal.** When a paywall closes without a purchase, `RemoteScreens` records `paywall_declined` (`placement`,
  `campaign`, `screen`, `plan_selected`, `seconds`, `via`) and opens `after_decline` with those props as the signal;
  a cancelled purchase sheet records `paywall_purchase_abandoned` (`product`) and opens `after_abandon`, a failed purchase
  `paywall_purchase_failed` and `after_fail`. The `onResult` of the first placement gets `purchased` when the follow-up
  sold. Your own paywall reports its close with `screens.paywallClosed(ScreenPaywallClose(…), facts, source) { result -> }`.
  A follow-up placement never opens another one. The follow-up placements are registered for you (kind `paywall`, fact
  `paywall_declines`); `CampaignEngine.paywallDeclines` counts the declines on the device. A page can send
  `track("plan_selected")` so the signal carries `plan_selected`
- **Screens after an event.** `RemoteScreens` registers `on_event` (kinds `modal`, `sheet`, `banner`, `fullscreen`,
  `paywall`) for you, and `remoteScreens(engine, …)` opens it when a campaign picks a screen for an event. It has no
  built-in screen: a missing bundle records `screen_failed(bundle_missing)` and shows nothing. A `banner` with
  `presentation: "overlay"` is a strip over the top of the app (a non-focusable `Popup`), so the screen under it keeps
  taking touches. It slides in, closes itself after `dismiss.after_seconds` (3 to 10, default 6; `ScreenBundleRef.dismissAfterSeconds`)
  and its taps run the bridge's `action`. An inline banner is not shown on `on_event`, and an overlay banner only there
- **Bundles checked twice.** A bundle is kept only when its bytes hash to its name, and checked again
  each time it opens. A missing or changed bundle, a host too old for it, a bundle that is not
  `ready` within 1.5 s, or a broken bridge shows its `fallback` (another screen, or `skip` to show nothing)
- **A WebView that cannot leave.** The page is served from the stored file with
  `default-src 'none'`, no `connect-src`, and `script-src` allowing only the set's `script_sha256`; every other request gets a 404 and every navigation is
  stopped. No cookies, no storage, no file access; every permission is denied and JavaScript dialogs
  never show
- **A narrow bridge.** `window.agsScreenHost`, a `WebMessageListener` open only to the bundle's origin
  in the main frame (no `addJavascriptInterface`). Messages are `{id, method, args}` and replies
  `{id, ok, result | error}` with ten refusal codes. The page's values (`lang`, `region`, the screen's facts,
  the products, the placement and the screen) are in `window.agsScreenContext` before its script runs; new
  values come as `{push: "update", context}` and a reused page gets `{push: "reset"}` after it is closed. `purchase` sells only packages of the assigned
  Offering, `openURL` opens only your listed hosts over https, `action` runs only your listed actions
  with arguments of their types, and `track` sends `screen_action` (`screen`, `action` and up to five short string props side by side; a prop named `screen` or `action` is refused). In a step of a campaign `flow` (`ScreenSession(flowStep = ScreenFlowStep(next, offerBanner))`), `next(name)` moves to the step written for `name` (`ScreenEffect.Next`) and `openOffer()` opens the offer again from the original paywall's banner (`ScreenEffect.OpenOffer`); other names, the results the SDK decides (`close`, `purchased`, `restored`, `failed`, `expired`) and single-screen campaigns get `unknown_step`
- **Offering by campaign.** A campaign's `paywall.offering` sells that Offering instead of the person's
  price tier. The screen buys through `ScreenPurchases(purchasing, entitlements)`, which reads the Offering
  from your `StorePurchasing` and makes the screen values with `ScreenProduct.of(PurchasePackage)`
- **Intro offers.** `intro_offer` carries the store's intro price, and `has_intro_offer` is true only when
  the person can still use it (`PurchasePackage.introEligible`)
- **Paywall by placement name.** `Paywall(screens, entitlements, offerWindows, …)` or
  `stack.paywall(screens, engine, entitlements)` opens a paywall from a placement name.
  `paywall.register("onboarding_end") { openApp() }` runs the feature when the campaign allows it, and
  `paywall.recommend("onboarding_end")` (a paywall the app offers on its own) follows the campaign's conditions and
  returns `PaywallOutcome` (`Entitled`, `Purchased`, `Restored`, `Closed`, `Skipped`). `paywall.open("settings")`
  (a paywall the person tapped to open) never ends silently: when the conditions pick nothing it shows the
  placement's campaign without its conditions, then the minimal paywall with a close button, and returns
  `PaywallOpenOutcome` (`Entitled`, `Purchased`, `Restored`, `Closed`, `Unavailable`), which has no `Skipped`. A person who already has the entitlement goes on without a paywall. `presentationResult`
  says what would show (`PaywallPreview`) without showing it, and `reportClosed` passes how your own paywall
  was closed
- **Hard paywalls.** A campaign's `paywall.gate: "purchase"` runs the feature only after a purchase, a restore
  or the entitlement arriving. The close button shows only when `close_button` allows it
  (`always`, `never`, or `if_follow_up`: only when a follow-up would show); without it, back does nothing.
  A follow-up opens over the original, and the original comes back when the follow-up closes. The paywall
  closes as soon as the entitlement arrives from elsewhere. The rules are `PaywallRules` and follow the
  shared table `paywall/gate`
- **Flows.** A campaign `flow` (`ScreenFlow`) is a set of steps. `next(name)` moves to the step written for
  `name`, a modal step stacks over the one below and `back` returns to it, and `close`, `purchased`,
  `restored`, `failed` and `expired` move as the flow says. Each step sends `paywall_step_shown`. The rules are
  `ScreenFlowRules` and follow the shared table `paywall/flow`
- **Offer windows.** An offer step opens a timed window (`OfferWindows`). The window starts on the device and
  is kept locally, so it works offline, then is sent to the server and read back; a purchase that matches
  the offer in the window marks it used. The screen's `context` gets `offer` (`ScreenOffer`: `id`, `state`,
  `ends_at`), and `closable` is `false` when the native close button is hidden. The step sells the offer's store offer (`PurchaseOption.PlayOffer`). When the window ends the flow moves on
  `expired`. The rules are `OfferWindowRules` and follow the shared table `paywall/offer-window`
- **A paywall without the network.** When the set cannot be fetched, `stack.paywall(…, bundled = …)` reads the
  bundled `appgrowstack-campaigns.json` (the signed set and its bundles). When nothing can be read, a placement
  with `fallback_gate: "purchase"` shows a minimal paywall (`Paywall.minimal`; `MinimalPaywallHost` in
  `screens-android`): the app name, the products, restore and the legal links. It cannot be closed by default.
  An app that people can use without buying names the placements where it can be closed in
  `Paywall.closableMinimalPlacements`: the close button and the back gesture then close it, `present` returns
  `Closed`, and the feature does not run
- **Plan prices.** `ScreenProduct` carries `pricePerDay` (`price_per_day`) and, for a pass that does not
  renew, `period = ScreenProduct.PASS` with `passLength` (`pass_length`). `ScreenProduct.pricePerDay(micros,
  currencyCode, days)` formats the store price per day. Pass the price as a number too, `priceAmountMicros`
  (`price_amount_micros`) with `currencyCode` (`currency_code`, ISO 4217), so a screen can show what 12 months of
  the monthly plan would cost next to the yearly plan. With RevenueCat these are `storeProduct.price.amountMicros`
  and `storeProduct.price.currencyCode`
- **One purchase at a time.** A second `purchase` while one is running gets the same answer and
  records nothing, so a double tap buys once and sends one `paywall_purchase_result`. Messages are
  handled one at a time
- **A pure host step.** `ScreenSession.step(input)` turns a message, a tick or a native close into
  the reply, the effects, the events and the phase, so the whole bridge is tested without a WebView
- **Fast.** One WebView is warmed after launch; the screen loads off screen and appears only after
  `ready`; prices load while the page loads. `screen_shown` reports `prepare_ms`, `webview_ms`, `page_ms`,
  `bridge_ms` and `ready_ms` (each since `register`) and `warm`
- **Held per screen.** `screens.visible("home_trial", facts, source)`, or
  `RemoteScreenVisible(screens, "home_trial")` where the button that opens it is shown, peeks the campaign
  (nothing recorded or counted) and loads the screen off screen with its CSS animations paused.
  `RemoteScreenHost` must be in the composition, since it makes the WebView. The WebView is kept per screen
  content, language and Offering, up to three, and stays after it is shown: closing it pauses the page and
  sends `reset`, so the next tap shows it again without loading. Another placement with the same screen uses
  the same page. New facts or prices are pushed with `update` instead of loading again. The visible ones and
  then the most shown are kept; screens are dropped on low memory, on a configuration change and when a new
  set changes their content. Nothing is recorded until it is shown: `screen_shown` then says `prepared: true`
  and `ready_ms` counts from `register` to the screen being shown. The WebView keeps the default renderer
  priority while it is off screen, and the SDK does not call `onPause` or `pauseTimers` on it, so a held page
  keeps running
- **No wait after the tap.** A tap opens the sheet at once. A page that is not `ready` within 300 ms after the
  sheet starts is closed and your own paywall is shown instead (`skipped`); the page stays held for the next tap
- **Timed from the tap.** `register(…, tappedAt = TimeSource.Monotonic.markNow(), factsMs = …)` takes the mark made
  when the person tapped and the milliseconds the app spent reading the facts. Each `register` that a campaign
  answers sends one `campaign_presented` through `ScreenDecider.presented`: the screen, `render` (`prepared`,
  `opened` or `fallback`), `miss` (why no held screen was used: `none`, `key_mismatch`, `evicted`,
  `stale_set`, `failed` or `not_prepared`), for a fallback `fallback_reason` (`not_ready`, `failed` or
  `no_presenter`) and the milliseconds from the tap to `register`, the decision, the
  screen being ready, the sheet starting and the sheet being up. `RemoteScreenHost` calls `sheetStarted`,
  `awaitReady` and `sheetUp`; a host of your own calls them too
- **Native chrome.** Paywalls and full screens get a native close button over the page, at the top of
  the side the screen's `close` names (`start`: top left in left-to-right languages, top right in
  right-to-left ones; `end`: the other side; without `close`: top right); sheets use
  `ModalBottomSheet`; back closes. A paywall or full screen with `presentation: "sheet"` opens as a
  fully expanded `ModalBottomSheet` with the close button on it. The safe area is passed as CSS variables
  (`--ags-safe-area-inset-top` and the rest), the font scale as the WebView's text zoom, and dark
  mode through `prefers-color-scheme`
- **Measured, not sent.** `screen_shown`, `screen_action`, `screen_closed`, `screen_failed`, and for
  paywalls `paywall_shown`, `paywall_purchase_tapped`, `paywall_purchase_result` (with `sheet_s`) and `paywall_closed`
  go to your `record`, with the same fields as the Swift SDK. `paywall_shown.nth` comes from
  `RemoteScreens(paywallCount = …)`; pass the install's count to keep it across launches. The SDK sends nothing itself
- **Pure rules.** `screens-core` is Kotlin/JVM, so the bridge and fallback rules run in headless tests

## Quick Start

```kotlin
val webViews = ScreenWebViews(applicationContext).also { it.warm() }
val screens = RemoteScreens(
    decider = myDecider,               // which screen a placement shows
    placements = listOf(ScreenPlacement("locked_feature", setOf(ScreenKind.PAYWALL), facts = setOf("habit_name"))),
    bundles = ScreenBundleStore(filesDir),
    purchases = ScreenPurchases(purchasing, entitlements),
    record = { event -> analytics.log(event.name, event.params) },
    lang = { "ja" },
    actions = mapOf("start_trial" to ScreenAction()),
    urlHosts = setOf("example.com"),
)

setContent {
    AppTheme {
        Home()
        RemoteScreenHost(screens, webViews)
    }
}

screens.register("locked_feature", mapOf("habit_name" to JsonPrimitive(habit.name)), source = "limit") { result ->
    if (result == ScreenResult.SKIPPED) showOwnPaywall()
}
```

A paywall by placement name, with the AppGrowStack connector.

```kotlin
val paywall = stack.paywall(screens, engine, entitlements, bundled = { assets.open(BundledPaywallFile.RESOURCE).reader().readText() })

setContent {
    AppTheme {
        Home()
        RemoteScreenHost(screens, webViews)
        MinimalPaywallHost(paywall, appName = "My App", text = MinimalPaywallText.preferred())
    }
}

paywall.closableMinimalPlacements = setOf("settings", "feature_locked")

paywall.register("onboarding_end") { openHome() }
```

Held while the button is on screen.

```kotlin
TrialPanel(onClick = { screens.register("home_trial", source = "home") })
RemoteScreenVisible(screens, "home_trial", source = "home")
```

## API

Main types.

| Type | What it is |
|---|---|
| `RemoteScreens` | Decides, fetches and opens remote screens for placements |
| `ScreenWebView`, `ScreenWebViews` (`screens-android`) | The Android web view host |
| `ScreenSession`, `ScreenHostRules` | The bridge and the host rules, without a web view |
| `ScreenBundleSource`, `ScreenBundleStore` | Bundles fetched by sha256 and kept on the device |
| `ScreenPurchases` | Buys and restores through your `StorePurchasing` and makes the screen values |
| `Paywall`, `PaywallRules`, `PaywallOutcome`, `PaywallPreview`, `MinimalPaywall` | A paywall by placement name, its gate rules and its answers |
| `ScreenFlow`, `ScreenFlowRules` | The steps of a campaign `flow` |
| `OfferWindows`, `OfferWindowRules`, `OfferWindowServer` | Timed offer windows, kept on the device and sent to the server |
| `ScreenEvent`, `ScreenResult` | The measurements handed to your analytics, and how a screen ended |
| `screens-testing` | `FakeScreenBundleSource`, `FakeScreenDecider`, `FakeScreenPurchasing` and `ScreenEventRecorder` |
