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
  `ready` within 1.5 s, or a broken bridge shows its `fallback` (another screen or your own)
- **A WebView that cannot leave.** The page is served from the stored file with
  `default-src 'none'`, no `connect-src`, and `script-src` allowing only the set's `script_sha256`; every other request gets a 404 and every navigation is
  stopped. No cookies, no storage, no file access; every permission is denied and JavaScript dialogs
  never show
- **A narrow bridge.** `window.agsScreenHost`, a `WebMessageListener` open only to the bundle's origin
  in the main frame (no `addJavascriptInterface`). Messages are `{id, method, args}` and replies
  `{id, ok, result | error}` with nine refusal codes. The page's values (`lang`, `region`, the screen's facts,
  the products, the placement and the screen) are in `window.agsScreenContext` before its script runs; new
  values come as `{push: "update", context}` and a reused page gets `{push: "reset"}` after it is closed. `purchase` sells only packages of the assigned
  Offering, `openURL` opens only your listed hosts over https, `action` runs only your listed actions
  with arguments of their types, and `track` sends `screen_action` (`screen`, `action` and up to five short string props side by side; a prop named `screen` or `action` is refused)
- **Offering by placement.** A placement listed in the set's `placement_offerings` sells that Offering
  instead of the person's price tier. `ScreenStore.products(offering)` and `purchase(product, offering)`
  get its id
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
    store = myStore,                   // your billing: products(offering), purchase(product, offering), restore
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
| `ScreenStore` | The port the host buys and restores through; your purchase code implements it |
| `ScreenEvent`, `ScreenResult` | The measurements handed to your analytics, and how a screen ended |
| `screens-testing` | `FakeScreenBundleSource`, `FakeScreenDecider`, `FakeScreenStore` and `ScreenEventRecorder` |
