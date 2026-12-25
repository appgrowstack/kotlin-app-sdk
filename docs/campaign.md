# Campaign

Show the right thing to the right person inside your Android app without shipping a new build, with the decision made on the device.

[Japanese](campaign.ja.md)

A campaign names one of your app's own screens (a placement), the values to fill it with, the event
that triggers it, who it is for, how often, and who is held out for comparison. It is the Kotlin
side of [the Swift campaigns](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/campaign.md): both read the same
sets and pass the same decision tables, so a person sees the same thing on iOS and Android and lands
on the same holdout side.

## Features

- **Your screens only.** A campaign can show only placements your app registered. No visual design
  in the SDK: a `screen` campaign only names a bundle, which `campaign-android` shows
- **A pure decision with reasons.** `CampaignRules.decide` reads no clock, storage or network and
  returns the campaign to show, or each campaign's reason not to: stale set, unusable, inactive,
  no trigger, limits, device conditions, server conditions, holdout, priority, text and images.
  After waiting for a busy screen, `CampaignRules.recheck` looks at the set and the counts again
- **Versions resolved for you.** You write what a campaign `requires` (feature keys), not version
  ranges. Core resolves it per OS into the campaign's `app_version`: `{ "min": "3.3.0", "exclude": ["4.0.0"] }`
  (the lowest version that has it, minus the versions that lack it). The device only checks its own
  version against that range; an OS with no range, or a version that does not read, gets nothing
  (outcome `inactive:app_version`)
- **Typed events.** Props keep their types (`CampaignValue`): `3` and `3.0` are the same number, the
  string `"3"` is not, and comparing it is reported as `type_mismatch`
- **Server facts asked last.** A fact from your own server is requested only after every device
  condition has passed
- **A holdout for every campaign.** Each campaign names a `layer` and a `holdout` range `[from, to)`
  of that layer, or `null`. The bucket is
  `floor(hash32("<project>:<assignment id>:<layer>:layer") × 1000 / 2³²)`, the same position
  experiments use, and the same as the Swift SDK. A bucket inside the range is held out. Both sides record `campaign_eligible`, so the two groups are comparable, with the
  chance of that side (`propensity`) and the set's version (`policy_version`). When the set's policy
  has `global_holdout: true`, a person whose bucket in the layer `global` (counted on the person id)
  is in `[0, 50)` is shown no campaign (outcome `global_holdout`) and records no `campaign_eligible`. Your own devices
  are never in it
- **Values from config.** A text, string, int or bool field of `show.values` may be
  `{ "param": "<key>" }`. Pass `params = config.campaignParams()` (`campaign-appgrowstack`) to the
  engine: the value comes from the config, so an experiment there changes the campaign. When the
  parameter has no value, a text field falls back to `text_key`. When the campaign is shown, each
  parameter it used sends `experiment_exposed` (surface `screen`). Campaigns have no variants of their
  own, and `campaign_eligible` carries only the side
- **Placements for remote screens.** A campaign of type `screen` answers the placements it lists with
  one `screen`: a screen id of the set's `screens`, or `{ "param": "paywall.screen" }` to take the id
  from the config. `CampaignRuntime` ([Screens](screens.md)) decides
  it with `engine.decideScreen(placement)` and shows it
- **Screens after an event.** A `screen` campaign whose `placements` is `["on_event"]` has `triggers` and is decided
  with the `review_ask` and `survey` campaigns when its event arrives (only the highest priority one shows). After
  `delay_seconds` (0 to 30) the engine hands the screen to `presentScreen`, which `CampaignRuntime` sets. When `screen_viewed`
  names another `screen`, or the app goes to the background, during the delay, nothing shows and `campaign_skipped`
  (`moved_on`) is recorded. A screen id from a parameter that the set has no screen for gives `screen_missing`
- **Counted on the device.** A trigger's `count` (`eq`, `gte` or `lte`, with `within_days` 1 to 90) and the audience's
  `event_count` and `days_since_event` read counts the engine keeps per event and `where` (days in the device's time
  zone, 90 days of them). The event being decided is counted first. A count that started too late to answer is not
  decided: the campaign is skipped with `count_not_ready`, and `campaign_skipped(count_not_ready)` is recorded once per
  campaign. Events starting with `campaign` are not counted
- **Visits.** Call `engine.enterForeground()` and `engine.enterBackground()` from the process lifecycle (`ON_START` and
  `ON_STOP`). At launch, and on return after 30 minutes or more away, the engine records `session_started` (`cold`,
  `session_number`, `minutes_since_last`) and decides it. A `session_started` the app passes to `observe` is ignored
- **Gaps between popups.** The set's `policy.min_minutes_between` (default 10) keeps minutes between any two popups.
  It, `max_per_session` and `max_per_day` stop only what the SDK opens: event campaigns and the placements opened
  after a decline (`after_decline`, `after_abandon`, `after_fail`, `after_survey`, `on_event`). A full screen, sheet,
  modal or paywall the person opened still starts the gap, except for the declined paywall itself. When one of the three stops a campaign
  this device has not shown yet, and the conditions the device can answer match, `campaign_skipped`
  (`limited_max_per_session`, `limited_max_per_day` or `limited_min_minutes_between`) is recorded once per campaign.
  A campaign that needs a server fact is not reported
- **Segments.** An audience may test `{ "segment": "<id>", "not": true }` against the ids you pass in
  `segments`. A set whose signature does not match the fetcher's `signingKeys` is
  dropped (`bad_signature`), fetched or stored
- **Fails closed.** The set on hand decides at once while the next one is fetched, and offline it is
  used for `cache_hours`. Without a usable set, a placement waits up to one second for the first
  fetch of the launch and then shows nothing; an event waits for that fetch to end. An unreadable
  set keeps the previous one. An unknown placement, action, fact, operator, target or a wrong type
  skips that campaign and is reported once as `campaign_rejected`
- **Works on its own.** `BundledCampaignSetFetcher` reads the set shipped in the app. Any
  `CampaignSetFetching` can fetch it from elsewhere instead
- **No Android dependency in the core.** `campaign-core` is Kotlin/JVM (coroutines and
  kotlinx.serialization), so headless tests run it on the JVM. Test doubles are in
  `campaign-testing`

## Quick Start

```kotlin
@Serializable
data class TrialOfferValues(
    val headline: String,
    val body: String,
    @SerialName("primary_label") val primaryLabel: String,
    @SerialName("secondary_label") val secondaryLabel: String,
    val image: CampaignImage? = null,
)

val trialOffer = CampaignPlacement.of(
    "trial_offer", TrialOfferValues.serializer(),
    mapOf(
        "headline" to CampaignField.text(maxChars = 24), "body" to CampaignField.text(maxChars = 120),
        "primary_label" to CampaignField.text(maxChars = 24), "secondary_label" to CampaignField.text(maxChars = 12),
        "image" to CampaignField.image(),
    ),
)

val campaigns = CampaignEngine(
    context = CampaignContext(appVersion, build, channel = "play", lang, region),
    person = { personId },
    placements = listOf(trialOffer, CampaignPlacement.system("review_ask")),
    facts = listOf(
        CampaignFact.device("is_premium", CampaignFactType.BOOL) { CampaignValue.of(premium.isPremium()) },
        CampaignFact.server("trial_eligible", CampaignFactType.BOOL) { CampaignValue.of(trial.serverEligible()) },
    ),
    actions = listOf(
        CampaignAction("start_trial") { request -> trialFlow.start(request.trigger) }, // returns a CampaignActionResult
        CampaignAction("request_review") { reviews.launch(); CampaignActionResult.COMPLETED },
    ),
    storage = FileCampaignStorage(context.filesDir),
    record = { event -> analytics.track(event.name, event.params) },
    // the set shipped in the app's assets
    fetcher = BundledCampaignSetFetcher { assets.open("campaigns.json").bufferedReader().use { it.readText() } },
    texts = { key -> strings[key] },
    isBusy = { router.hasFullScreen },
)
```

Refresh at launch and on return to the foreground, feed it the events your analytics already sends,
and present the placement with your own Compose UI:

```kotlin
lifecycleScope.launch { campaigns.refresh() }
campaigns.observe("paywall_closed", mapOf("result" to CampaignValue.of("continue_free")))

@Composable
fun CampaignHost(campaigns: CampaignEngine) {
    val presenting by campaigns.presenting.collectAsState()   // recomposes when a campaign is ready
    if (presenting == null) return
    campaigns.offer(trialOffer)?.let { offer ->
        TrialOfferSheet(offer.values, onPrimary = offer.tap, onClose = { offer.dismiss(CampaignDismissal.SECONDARY) })
    }
}
```

In your app's tests, check the registration against `campaigns/manifest.json`:

```kotlin
assertEquals(emptyList(), CampaignManifest.verify(campaigns.registry, manifestText))
```

### Connecting to a server

This feature works on its own. To connect it to an AppGrowStack server, add the matching connector module from [AppGrowStack connectors](appgrowstack.md) instead of wiring a server here.

## API

Main types.

| Type | What it is |
|---|---|
| `CampaignEngine` | Fetches the set, hears events, decides, and hands the app a `CampaignPresentation` |
| `CampaignPlacement` | A place in your app that can show a campaign. Your screen gets a `CampaignOffer` |
| `CampaignAction` | An action a campaign's `on_tap` can name; registered with the engine |
| `CampaignSetFetching` | Where sets come from: `BundledCampaignSetFetcher` or a connector |
| `CampaignStorage`, `CampaignClock`, `CampaignImagePrefetching` | Ports for storage (`FileCampaignStorage`), time and images |
| `ObservedEvent`, `CampaignEvent` | The events the engine hears, and the measurements it hands to your analytics |
| `CampaignManifest` | Your `campaigns/manifest.json`, checked against what the app registered |
| Test doubles | `FakeCampaignSetFetcher`, `FakeCampaignClock`, `InMemoryCampaignStorage`, `CampaignEventRecorder` and `FakeImagePrefetcher` |
