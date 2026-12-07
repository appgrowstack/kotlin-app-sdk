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
- **Bundles checked twice.** A bundle is kept only when its bytes hash to its name, and checked again
  each time it opens. A missing or changed bundle, a host too old for it, a bundle that is not
  `ready` within 1.5 s, or a broken bridge shows its `fallback` (another screen or your own)
- **A WebView that cannot leave.** The page is served from the stored file with
  `default-src 'none'`, no `connect-src`, and `script-src` allowing only the set's `script_sha256`; every other request gets a 404 and every navigation is
  stopped. No cookies, no storage, no file access; every permission is denied and JavaScript dialogs
  never show
- **A narrow bridge.** `window.agsScreenHost`, a `WebMessageListener` open only to the bundle's origin
  in the main frame (no `addJavascriptInterface`). Messages are `{id, method, args}` and replies
  `{id, ok, result | error}` with nine refusal codes. `purchase` sells only packages of the assigned
  Offering, `openURL` opens only your listed hosts over https, `action` runs only your listed actions
  with arguments of their types, and `track` sends `screen_action` (`screen`, `action` and up to five short string props side by side; a prop named `screen` or `action` is refused)
- **Offering by placement.** A placement listed in the set's `placement_offerings` sells that Offering
  instead of the person's price tier. `ScreenStore.products(offering)` and `purchase(product, offering)`
  get its id
- **Plan prices.** `ScreenProduct` carries `pricePerDay` (`price_per_day`) and, for a pass that does not
  renew, `period = ScreenProduct.PASS` with `passLength` (`pass_length`). `ScreenProduct.pricePerDay(micros,
  currencyCode, days)` formats the store price per day
- **One purchase at a time.** A second `purchase` while one is running gets the same answer and
  records nothing, so a double tap buys once and sends one `paywall_purchase_result`. Messages are
  handled one at a time
- **A pure host step.** `ScreenSession.step(input)` turns a message, a tick or a native close into
  the reply, the effects, the events and the phase, so the whole bridge is tested without a WebView
- **Fast.** One WebView is warmed after launch; the screen loads off screen and appears only after
  `ready`; prices load while the page loads. `screen_shown` reports `prepare_ms`, `webview_ms`, `page_ms`,
  `bridge_ms` and `ready_ms` (each since `register`) and `warm`
- **Prepared before the tap.** `screens.prepare("home_trial", facts, source)`, or
  `PrepareRemoteScreen(screens, "home_trial")` where the button that opens it is shown, peeks the campaign
  (nothing recorded or counted) and loads the screen off screen up to `ready` with its CSS animations paused.
  `RemoteScreenHost` must be in the composition, since it makes the WebView. A later `register` with the same
  decision, facts and source shows it at once and starts the animations; anything else drops it and loads as
  before. One per placement, two in all, dropped after three minutes, on low memory, on a configuration change
  or on a new set. Nothing is recorded until it is shown: `screen_shown` then says `prepared: true`, `ready_ms`
  counts from `register` to the prepared screen being taken, and the steps done before are `0`
- **Timed from the tap.** `register(…, tappedAt = TimeSource.Monotonic.markNow(), factsMs = …)` takes the mark made
  when the person tapped and the milliseconds the app spent reading the facts. Each `register` that a campaign
  answers sends one `campaign_presented` through `ScreenDecider.presented`: the screen, `render` (`prepared`,
  `opened` or `fallback`), `miss` (why nothing prepared was used: `none`, `key_mismatch`, `expired`, `evicted`,
  `stale_set`, `failed` or `not_prepared`) and the milliseconds from the tap to `register`, the decision, the
  screen being ready, the sheet starting and the sheet being up. `RemoteScreenHost` calls `ready`, `sheetStarted`
  and `sheetUp`; a host of your own calls them too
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

Prepared before the tap.

```kotlin
TrialPanel(onClick = { screens.register("home_trial", source = "home") })
PrepareRemoteScreen(screens, "home_trial", source = "home")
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
