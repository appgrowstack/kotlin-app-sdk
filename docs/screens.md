# Screens

Show paywalls, onboarding pages, sheets and cards in your Android app without shipping a new build.
Each screen is one HTML bundle, fetched ahead of time and kept by its sha256, then shown in a
locked-down WebView that cannot reach the network. Prices come from your store, never from the bundle.

## Features

- **Placements.** `runtime.register("locked_feature", source = "limit", tappedAt = tappedAt)` is a suspend function that shows
  the screen and gives `PURCHASED`, `CLOSED` or `SKIPPED` (nothing to show: show your own screen) once it is over. `source` is
  what opened the paywall (the catalog's `PaywallSource`) and goes into every `paywall_*` record; without it the placement is
  used. `onAction` runs on the main thread (`RemoteScreenHost(callbacks = …)` changes it). Cards and banners go in your layout
  with `RemoteScreenSlot(host, webViews, "home_top")`, which takes no room until the bundle is ready; its height stays within
  `heightRange` (64 to 160 dp by default). For a screen with a `surface`, the upper limit is multiplied twice by the device's text size
  (never by less than 1), because larger text makes both taller lines and more lines, and follows it when the setting changes. Let the place you put the slot in grow in height: a parent with a fixed height
  cuts off the bottom of the card
- **Facts.** `runtime.facts.provide("habit_name") { … }` reads a value each time a campaign is decided or a screen is opened.
  `runtime.facts.provideCached("friends") { … }` keeps the value of a slow (suspend) read until `refresh()` or
  `runtime.facts.invalidate("friends")`, which also pushes the new values to the screens held for visible buttons. A page gets
  only the facts its bundle lists
- **Price tier.** `CampaignPricing` names the person's tier. A tier the set does not have, no tier, an assignment by the install
  id, or a storefront in the EU or the UK sells the default tier. `exposed` is called only when the person's own tier was shown
- **Decline signal.** When a paywall closes without a purchase, the campaign engine records `paywall_declined` (`placement`,
  `campaign`, `screen`, `plan_selected`, `seconds`, `via`) and the runtime opens `after_decline` with those props as the signal;
  a cancelled purchase sheet records `paywall_purchase_abandoned` (`product`) and opens `after_abandon`, a failed purchase
  `paywall_purchase_failed` and `after_fail`. The first `register` gives `PURCHASED` when the follow-up sold. Your own paywall
  reports its close with `runtime.paywallClosed(CampaignPaywallClose(…), source)`. A follow-up placement never opens another
  one. `CampaignEngine.paywallDeclines` counts the declines on the device, and a screen that lists the fact `paywall_declines`
  gets that number. A page can send `track("plan_selected")` so the signal carries `plan_selected`
- **Screens after an event.** `CampaignRuntime` shows the screen a campaign picks for an event (`on_event`). It has no
  built-in screen: a missing bundle records `screen_failed(bundle_missing)` and shows nothing. A `banner` with
  `presentation: "overlay"` is a strip over the top of the app (a non-focusable `Popup`), so the screen under it keeps
  taking touches. It slides in, closes itself after `dismiss.after_seconds` (3 to 10, default 6; `RemoteScreenSpec.dismissAfterSeconds`)
  and its taps run the bridge's `action`. An inline banner is not shown on `on_event`, and an overlay banner only there
- **Bundles checked twice.** A bundle is kept only when its bytes hash to its name, and checked again
  each time it opens. A missing or changed bundle, a host too old for it, a bundle that is not
  `ready` within 3 s, or a broken bridge shows its `fallback` (another screen, or `skip` to show nothing)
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
  with arguments of their types, and `track` sends `screen_action` (`screen`, `action` and up to five short string props side by side; a prop named `screen` or `action` is refused). In a step of a campaign `flow` (`RemoteScreenFlowStep(next, offerBanner)`), `next(name)` moves to the step written for `name` (`RemoteScreenHostEffect.Next`) and `openOffer()` opens the offer again from the original paywall's banner (`RemoteScreenHostEffect.OpenOffer`); other names, the results the SDK decides (`close`, `purchased`, `restored`, `failed`, `expired`) and single-screen campaigns get `unknown_step`
- **Offering by campaign.** A campaign's `paywall.offering` sells that Offering instead of the person's
  price tier. The screen buys through `RemoteScreenPurchases(purchasing, entitlements)`, which reads the Offering
  from your `StorePurchasing` and makes the screen values with `RemoteScreenProduct.of(PurchasePackage)`
- **Intro offers.** `intro_offer` carries the store's intro price, and `has_intro_offer` is true only when
  the person can still use it (`PurchasePackage.introEligible`)
- **Paywall by placement name.** `Paywall(runtime, host, purchases, entitlements, …)` or
  `stack.paywall(runtime, host, entitlements, record)` opens a paywall from a placement name.
  `paywall.register("onboarding_end") { openApp() }` runs the feature when the campaign allows it, and
  `paywall.recommend("onboarding_end")` (a paywall the app offers on its own) follows the campaign's conditions and
  returns `PaywallOutcome` (`Entitled`, `Purchased`, `Restored`, `Closed`, `Skipped`). `paywall.open("settings")`
  (a paywall the person tapped to open) never ends silently: when the conditions pick nothing it shows the
  placement's campaign without its conditions, then the minimal paywall with a close button, and returns
  `PaywallOpenOutcome` (`Entitled`, `Purchased`, `Restored`, `Closed`, `Unavailable`), which has no `Skipped`. When the picked screen cannot be shown in time, `open` goes on to the minimal paywall, and returns `Unavailable` when that cannot be shown either. The minimal paywall that `open` shows always has a close button. Keep `MinimalPaywallHost(paywall, appName)` in your content: without it the minimal paywall has no place to appear, and `open` returns `Unavailable` after 1 second. `Closed` means that something was shown and is gone: the person closed it, another person signed in, or a later step of a flow could not open. `prepare("settings")`, called when the button appears, makes the screen that `open` would show, also for a person whom the conditions leave out. `Skipped` from `recommend` means that no campaign was picked or that its screen could not be shown in time. A person who already has the entitlement goes on without a paywall. `presentationResult`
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
  the offer in the window marks it used. The screen's `context` gets `offer` (`RemoteScreenOffer`: `id`, `state`,
  `ends_at`), and `closable` is `false` when the native close button is hidden. The step sells the offer's store offer (`PurchaseOption.PlayOffer`). When the window ends the flow moves on
  `expired`. The rules are `OfferWindowRules` and follow the shared table `paywall/offer-window`
- **A paywall without the network.** When the set cannot be fetched, `stack.paywall(…, bundled = …)` reads the
  bundled `appgrowstack-campaigns.json` (the signed set and the HTML of its bundles by sha256). When nothing can be read, a placement
  with `fallback_gate: "purchase"` shows a minimal paywall (`Paywall.minimal`; `MinimalPaywallHost` in
  `campaign-android`): the app name, the plans, restore and the legal links. Each plan has its name in
  the store (`PurchasePackage.displayName`), its price and period, what is paid today and, with an intro offer, the first
  period and the price after it. A plan that renews also gets the text about automatic renewal and where to cancel.
  `RevenueCatPurchasing` gives no `displayName`, so the name is made from the plan ("Yearly plan").
  The links come from the set's `legal`; pass your own at launch with
  `Paywall.fallbackLegal` for the time when no set was ever read. It cannot be closed by default.
  An app that people can use without buying names the placements where it can be closed in
  `Paywall.closableMinimalPlacements`: the close button and the back gesture then close it, `recommend` returns
  `Closed`, and the feature does not run
- **Plan prices.** `RemoteScreenProduct` carries `pricePerDay` (`price_per_day`) and, for a pass that does not
  renew, `period = RemoteScreenProduct.PASS` with `passLength` (`pass_length`). `RemoteScreenProduct.pricePerDay(micros,
  currencyCode, days)` formats the store price per day. Pass the price as a number too, `priceAmountMicros`
  (`price_amount_micros`) with `currencyCode` (`currency_code`, ISO 4217), so a screen can show what 12 months of
  the monthly plan would cost next to the yearly plan. With RevenueCat these are `storeProduct.price.amountMicros`
  and `storeProduct.price.currencyCode`
- **One purchase at a time.** A second `purchase` while one is running gets the same answer and
  records nothing, so a double tap buys once and sends one `paywall_purchase_result`. Messages are
  handled one at a time
- **A pure host step.** `RemoteScreenHostMachine.step(input)` turns a message, a tick or a native close into
  the reply, the effects, the events and the phase, so the whole bridge is tested without a WebView
- **Fast.** One WebView is warmed after launch; the screen loads off screen and appears only after
  `ready`; prices load while the page loads. `screen_shown` reports `prepare_ms`, `webview_ms`, `page_ms`,
  `bridge_ms` and `ready_ms` (each since `register`) and `warm`
- **Held per screen.** `runtime.visible("home_trial", source)` until `runtime.hidden("home_trial")`, or
  `RemoteScreenVisible(host, "home_trial")` where the button that opens it is shown, peeks the campaign
  (nothing recorded or counted) and loads the screen off screen with its CSS animations paused.
  `RemoteScreenHostView` must be in the composition, since it makes the WebView. The WebView is kept per screen
  content, language and Offering, up to three, and stays after it is shown: closing it pauses the page and
  sends `reset`, so the next tap shows it again without loading. Another placement with the same screen uses
  the same page. New facts or prices are pushed with `update` instead of loading again. The visible ones and
  then the most shown are kept; screens are dropped on low memory, on a configuration change and when a new
  set changes their content. Nothing is recorded until it is shown: `screen_shown` then says `prepared: true`
  and `ready_ms` counts from `register` to the screen being shown. The WebView keeps the default renderer
  priority while it is off screen, and the SDK does not call `onPause` or `pauseTimers` on it, so a held page
  keeps running
- **No wait after the tap.** A tap opens the sheet at once. A page that is not `ready` within 300 ms after the
  sheet starts is closed and your own paywall is shown instead (`skipped`); the page stays held for the next tap. A screen opened by `Paywall` waits up to 3 seconds
- **Timed from the tap.** `register(…, tappedAt = TimeSource.Monotonic.markNow())` takes the mark made when the person tapped.
  Without it the screen is prepared first, for up to 3 seconds, and then shown. Each `register` that a campaign answers sends
  one `campaign_presented`: the screen, `render` (`prepared`, `opened` or `fallback`), `miss` (why no held screen was used:
  `none`, `key_mismatch`, `evicted`, `stale_set`, `failed` or `not_prepared`), for a fallback `fallback_reason` (`not_ready`,
  `failed` or `no_presenter`) and the milliseconds from the tap to `register`, the decision, the screen being ready, the sheet
  starting and the sheet being up, with the time spent reading facts. `RemoteScreenHostView` calls `sheetStarted`, `awaitReady`
  and `sheetUp`; a view of your own calls them too
- **Native chrome.** Paywalls and full screens get a native close button over the page, at the top of
  the side the screen's `close` names (`start`: top left in left-to-right languages, top right in
  right-to-left ones; `end`: the other side; without `close`: top right); sheets use
  `ModalBottomSheet`; back closes. A paywall or full screen with `presentation: "sheet"` opens as a
  fully expanded `ModalBottomSheet` with the close button on it. The safe area is passed as CSS variables
  (`--ags-safe-area-inset-top` and the rest), the font scale as the WebView's text zoom, and dark
  mode through `prefers-color-scheme`
- **Content composed for the person.** A screen whose set entry has a `surface` gets its content from an AI task. When the page
  is made, the SDK sends the task, the language, the facts named in `send` and only the names of the facts in `private`
  whose value is written text (a number, a flag, an empty or a blank text sends no name),
  and pushes what arrives to the page (`{push: "surface", state, operations}`) without reading it. The part already there is in
  `window.agsScreenContext.surface`. A finished surface is kept on the device and used again while the screen, the task, the
  language, the sent values and the private names stay the same; the last 20 are kept, and all are erased when the
  person changes. They are kept in `context.aiSurfaceStorage()`, a directory that Android leaves out of automatic backup. The person is the `person_id` given to `stack.adopt(…)`: call it before the first screen. A new token for the same person
  keeps everything, and each request carries the token of that moment. The same surface is requested once at a time, reading stops when the last screen using it closes, and after 20
  seconds it is `failed`. An answer with a line over 256 KB, over 1 MB in all or with broken UTF-8 is `failed`. No person, no token, a refusal and no connection are `failed` too: the page shows the content in its bundle, and your
  app gets no error. A held page is made again when a sent value, the language or the person changes. `runtime.prepareSurface("home_week_review")` composes ahead of time and
  returns `true` when the content is ready. The page's `report()` sends a `bad` rating for the content shown. Pass
  `stack.aiSurfaces(userToken, storage)` as `aiSurfaces` to `stack.remoteScreenHost(…)`, or your own `AiSurfaceSource` in `RemoteScreenHost(aiSurfaces = AiSurfaces(source, storage))`
- **When facts change.** While a card with a `surface` is shown, changing one of the facts its screen reads composes it
  again. The card stays as it is until the new one is ready, then it is replaced. It is removed when there is nothing to show
  for the new values, and a card that the person closed stays closed. A replacement
  is not counted: the card is shown once. When the person closes it, `campaign_dismissed` is recorded and the days of
  `after_dismiss_days` start
- **When the slot goes away.** Switching tabs takes `RemoteScreenSlot` out of the composition. A card with a `surface`
  is kept and shows again as it was when the slot comes back, with its answers. It is composed again when the language
  changed. It is not counted again. It is thrown away when the person changes. Give the slot the same facts from its first
  composition: other values compose the card again
- **While the person answers.** A page can ask a question, and compose the next contents from the option the person
  tapped. From the first answer until 30 minutes after the last one, changed facts do not compose the card again
- **Changing a setting.** Pass `applies` and `onApply` to the host to let a page change a setting when the person taps its
  button. The page can only use the names and arguments you declare. Return `DONE` only when the change is saved.
  `apply.before` has the values the page showed as current: return `REFUSED` when they no longer match. Undo arrives as
  another `apply` with the values swapped. `onApply` runs on the main thread, once per tap, and is not cancelled when the
  card is closed. An exception counts as `FAILED`. A held page cannot change anything

  ```kotlin
  applies = mapOf("set_week_times" to RemoteScreenAppAction(mapOf("habit" to RemoteScreenActionArg(STRING, true), "times" to RemoteScreenActionArg(INT, true)))),
  onApply = { apply -> habits.setWeekTimes(apply.args, expecting = apply.before) },
  ```
- **When the person changes.** Call `stack.forgetPerson()` when they sign out and `stack.adopt(…)` when someone else signs in.
  `forgetPerson()` removes only the person's id: the price, the first-seen date and the assignments stay. At once, the SDK erases the kept content,
  stops the answers being read, throws away the held pages of screens with a `surface` and closes the ones that are open (`CLOSED`, without
  counting a dismissal). A card with a `surface` is made again, with the content in its bundle while there is no person. The facts are read again
  before the next content is asked for. Screens without a `surface` stay as they are. Adopting the same person again changes nothing. Switch
  your session before calling either: if `adopt` comes first, `userToken` can still return the previous person's token, and the
  next person's content is asked for with it. With your own `AiSurfaceSource`, call `host.personChanged()` after its `person()` changes
- **Measured, not sent.** `screen_shown`, `screen_action`, `screen_closed`, `screen_failed`, and for
  paywalls `paywall_shown`, `paywall_purchase_tapped`, `paywall_purchase_result` (with `sheet_s`) and `paywall_closed`
  go to your `record`, with the same fields as the Swift SDK. `paywall_shown.nth` comes from
  `RemoteScreenHost(paywallCount = …)`; pass the install's count to keep it across launches. The SDK sends nothing itself
- **Pure rules.** `campaign-core` is Kotlin/JVM, so the bridge and fallback rules run in headless tests

## Quick Start

```kotlin
val webViews = RemoteScreenWebViews(applicationContext).also { it.warm() }
val host = RemoteScreenHost(
    bundles = RemoteScreenBundles(filesDir),
    purchases = RemoteScreenPurchases(purchasing, entitlements),
    record = { event -> analytics.log(event.name, event.params) },
    lang = { "ja" },
    actions = mapOf("start_trial" to RemoteScreenAppAction()),
    urlHosts = setOf("example.com"),
    bundleFetcher = myBundles,         // where bundles are downloaded from
)
val runtime = CampaignRuntime(campaigns, host)
runtime.facts.provide("habit_name") { CampaignValue.of(habit.name) }

setContent {
    AppTheme {
        Home()
        RemoteScreenHostView(host, webViews)
    }
}

scope.launch { runtime.refresh() }

val tappedAt = TimeSource.Monotonic.markNow()
scope.launch {
    if (runtime.register("locked_feature", source = "limit", tappedAt = tappedAt) == CampaignPlacementResult.SKIPPED) showOwnPaywall()
}
```

A paywall by placement name, with the AppGrowStack connector.

```kotlin
val host = stack.remoteScreenHost(purchasing, filesDir, record, entitlements)
val runtime = stack.campaignRuntime(campaigns, host, record)
val paywall = stack.paywall(runtime, host, entitlements, record, bundled = { assets.open(BUNDLED_CAMPAIGNS_FILE).reader().readText() })

setContent {
    AppTheme {
        Home()
        RemoteScreenHostView(host, webViews)
        MinimalPaywallHost(paywall, appName = "My App", text = MinimalPaywallText.preferred())
    }
}

paywall.closableMinimalPlacements = setOf("settings", "feature_locked")
paywall.fallbackLegal = CampaignLegal(terms = "https://example.com/terms", privacy = "https://example.com/privacy")

paywall.register("onboarding_end") { openHome() }
```

Content composed for the person, prepared ahead of the screen.

```kotlin
session.person?.let { stack.adopt(AppGrowStackIdentity(it.personId, it.merged, it.mergedFrom)) }
val aiSurfaces = stack.aiSurfaces(userToken = { session.userToken() }, storage = applicationContext.aiSurfaceStorage())
val host = stack.remoteScreenHost(purchasing, filesDir, record, entitlements, aiSurfaces = aiSurfaces)
val runtime = stack.campaignRuntime(campaigns, host, record)
runtime.facts.provideCached("streak") { CampaignValue.of(habits.streak()) }

scope.launch { runtime.prepareSurface("home_week_review") }
```

Signing out and changing the person. Switch the session first, then tell the stack.

```kotlin
suspend fun signOut() {
    session.signOut()
    stack.forgetPerson()
}

suspend fun switchTo(account: Account) {
    session.signIn(account)
    session.person?.let { stack.adopt(AppGrowStackIdentity(it.personId, it.merged, it.mergedFrom)) }
}
```

Held while the button is on screen.

```kotlin
TrialPanel(onClick = { open("home_trial") })
RemoteScreenVisible(host, "home_trial", source = "home")
```

## API

Main types.

| Type | What it is |
|---|---|
| `CampaignRuntime` | Decides, holds and shows the screen of a placement, and gives how it ended |
| `CampaignFacts`, `CampaignPricing` | The values campaigns and screens read, and the person's price tier |
| `CampaignScreenPresenting`, `RemoteScreenHost` | What shows a screen for the runtime, and the one that shows bundles |
| `RemoteScreenRequest` | One screen to show: the bundle, the placement, the campaign, the Offering and the facts |
| `RemoteScreenHostView`, `RemoteScreenSlot`, `RemoteScreenVisible`, `RemoteScreenWebViews` (`campaign-android`) | The Compose views and the web views |
| `RemoteScreenHostMachine`, `RemoteScreenHostRules` | The bridge and the host rules, without a web view |
| `RemoteScreenBundleFetching`, `RemoteScreenBundles` | Bundles fetched by sha256 and kept on the device |
| `AiSurfaces`, `AiSurfaceSource`, `AiSurfaceStorage`, `AiSurfaceStreamReader` | Content composed for the person: requested once, kept on the device and read as it arrives |
| `RemoteScreenPurchases` | Buys and restores through your `StorePurchasing` and makes the screen values |
| `Paywall`, `PaywallRules`, `PaywallOutcome`, `PaywallPreview`, `MinimalPaywallModel` | A paywall by placement name, its gate rules and its answers |
| `ScreenFlow`, `ScreenFlowRules` | The steps of a campaign `flow` |
| `OfferWindows`, `OfferWindowRules`, `OfferWindowServer` | Timed offer windows, kept on the device and sent to the server |
| `RemoteScreenEvent`, `CampaignPlacementResult` | The measurements handed to your analytics, and how a placement ended |
| `campaign-testing` | `FakeAiSurfaceSource`, `FakeCampaignScreens`, `FakeRemoteScreenBundleFetcher`, `FakeRemoteScreenPurchasing`, `FakeRemoteScreenSurface` and `RecordingRemoteScreenSink` |
