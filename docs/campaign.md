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
  in the SDK: a `screen` campaign only names a bundle, which `screens-android` shows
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
- **A holdout for every campaign.** `hash32("<project>:<person>:<id>:holdout")`, the same as the
  Swift SDK. Both sides record `campaign_eligible`, so the two groups are comparable, with the
  chance of that side (`propensity`) and the set's version (`policy_version`). When the set's policy
  has `global_holdout: true`, a person with `hash32("<project>:<person>:global_holdout") / 2³² < 0.05`
  is shown no campaign (outcome `global_holdout`) and records no `campaign_eligible`. Your own devices
  are never in it
- **Two variants of a campaign.** A campaign may list two `variants` (`id`, `values`, optional
  `text_key`); each variant's values are laid over the campaign's and checked like `show`. On the shown
  side, the variant comes from `hash32("<project>:<person>:<id>:variant")` and the weights in the set's
  `allocations` (equal weights when there is none; a weight of 0 is a stopped variant). Your own devices
  get the first variant that is not stopped. `campaign_eligible`, `campaign_shown`, `campaign_tapped`,
  `campaign_dismissed` and `campaign_action_completed` carry `variant`, and `propensity` and
  `policy_version` are then the variant's and the allocation's
- **Placements for remote screens.** A campaign of type `screen` answers the placements it lists with
  one of its `variants` (a screen of the set's `screens`, by weight or `allocation: "auto"`).
  `engine.place(placement)` gives the screen to show, or why not. Events never trigger it
- **Segments.** An audience may test `{ "segment": "<id>", "not": true }` against the ids you pass in
  `segments`. `verify` drops a fetched set whose signature does not match (`bad_signature`)
- **Fails closed.** Offline, the set on hand is used for `cache_hours`, then nothing is shown. An
  unreadable set keeps the previous one. An unknown placement, action, fact, operator, target or a
  wrong type skips that campaign and is reported once as `campaign_rejected`
- **Works on its own.** `BundledCampaignSetFetcher` reads the set shipped in the app. Any
  `CampaignSetFetcher` can fetch it from elsewhere instead
- **No Android dependency in the core.** `campaign-core` is Kotlin/JVM (coroutines and
  kotlinx.serialization), so headless tests run it on the JVM. Test doubles are in
  `com.appgrowstack.campaign.testing`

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
| `CampaignSetFetcher` | Where sets come from: `BundledCampaignSetFetcher` or a connector |
| `CampaignStorage`, `CampaignClock`, `CampaignImagePrefetcher` | Ports for storage (`FileCampaignStorage`), time and images |
| `ObservedEvent`, `CampaignEvent` | The events the engine hears, and the measurements it hands to your analytics |
| `CampaignManifest` | Your `campaigns/manifest.json`, checked against what the app registered |
| Test doubles | `FakeCampaignSetFetcher`, `FakeCampaignClock`, `InMemoryCampaignStorage`, `CampaignEventRecorder` and `FakeImagePrefetcher` |
