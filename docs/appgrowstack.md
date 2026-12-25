# AppGrowStack connectors

Connect the SDK's features to an AppGrowStack server, adding only the connector modules of the features you use.

[Japanese](appgrowstack.ja.md)

Each feature of the SDK works on its own. The connectors add the parts that talk to the
AppGrowStack server: one `AppGrowStack` value in `appgrowstack-core`, and one connector module per
feature.

## Features

- **One value to connect.** `AppGrowStack` takes the public key, the environment, the install id and
  the app's clock once. Every connector module reads them from it
- **One module per feature.** Add only the connector modules of the features you use; each pulls in
  only its own feature's modules
- **Shared context.** The install id is lowercased in one place, and the first-seen date is the
  earliest one known. `storage` is required: pass `FileAppGrowStackStorage(context.filesDir)` so the
  first-seen date, the device id and the person survive a restart (it writes a temporary file and
  moves it over the old one). `clock` defaults to the device's time zone, which campaigns and config
  use for days and hours
- **Environments.** `AppGrowStackServer.Production`, `Staging` and `Local(baseUrl)`. Every
  request carries the public key and the `AppGrowStack-Client` header
- **The owner's own devices.** Every request also carries `AppGrowStack-Device` (`stack.deviceHash`)
  and `AppGrowStack-Install` (the install id), so appgrowstack can count only real users and keep the
  owner's own devices out of the numbers. Pass `deviceId = Settings.Secure.getString(contentResolver,
  Settings.Secure.ANDROID_ID)`: it stays the same when the app is installed again with the same signing
  key and when a new account is made. Only `sha256(public key + ":" + device id)` is sent; the raw id
  never leaves the device. The owner marks a device once by opening the owner link from the
  appgrowstack console (`https://<your domain>/app/owner-claim/<token>`) on that device. The app
  receives it as an App Link and passes it to `stack.claimOwner(url)` (suspend), which sends the token
  once and returns `true` when the server took it. `AppGrowStackOwnerClaim.token(url)` tells an owner
  link from the app's own links. Without a
  `deviceId`, a random id is kept in `AppGrowStackStorage.deviceId` (it then changes on reinstall)
- **One answer table.** `AppGrowStackAnswer` reads every status the same way in every connector:
  2xx is done, 401, 403, 408, 429 and 5xx are sent again later, and any other 4xx is dropped
- **One setup for the usual wiring.** `appGrowStackSetup(application, …)` (`setup-android-appgrowstack`)
  makes the stack, the session record, the recording and the attribution reporter, and gives the
  `record` functions that send campaign, screen, config and link events to your analytics
- **The signing keys are given once.** `signingKeys` takes the Ed25519 public keys that check the
  signature of a set, two only while a key is being replaced. Campaigns, paywalls, config and the
  media catalog all check with them, both when a set is fetched and when a stored one is read. It has
  no default. On `Production` an empty list stops a debuggable build, and in other builds
  `stack.remoteScreenHost` records `sdk_misconfigured` (`reason`: `signing_keys_missing`) once per
  launch. Pass `emptyList()` only for `Staging` and `Local`
- **The person's values, in one read.** `stack.me.refresh()` reads the segments, the price tier, the entitlement
  and the offer windows together (`GET /v1/people/me`), when any of them was read more than 15 minutes ago or never.
  Calls at the same time share one request. A value the server could not read keeps the previous one and its time,
  and is read again at the next call. `stack.me.saved` has every value with the time it was read, kept in
  `AppGrowStackStorage.me`. `stack.segments.ids()` goes to `segments = …` of the campaign engine and the config, and
  `priceTier()` picks the Offering from the set's `pricing`. The entitlement and the offer windows go to
  `stack.purchases(…)` and `stack.offerWindows(…)`. The answer to a purchase or to a started window applies at once,
  and a read that began before it cannot undo it. When the price tier comes from an experiment,
  `priceExposure(setVersion)` gives `experiment_exposed` (surface `price`, key `pricing.tier`) once per launch;
  `stack.campaignPricing` sends it when a paywall with that price is shown
- **Who the price is decided for.** Every read carries `AppGrowStack-Assignment` (the ANDROID_ID, else the install id)
  and `AppGrowStack-Storefront` (alpha-2) from the `storefront` given to `AppGrowStack` or `appGrowStackSetup`. The read
  waits for `storefront`. While it answers `null` the server gives the default tier
- **Kotlin/JVM only.** No Android dependency, so headless tests run the connectors on the JVM

### Connectors

| Module | Feature | What it adds |
|---|---|---|
| `appgrowstack-core` | none | `AppGrowStack`, `AppGrowStackApp`, `AppGrowStackServer`, `AppGrowStackStorage`, `FileAppGrowStackStorage` |
| `campaign-appgrowstack` | Campaigns | `stack.campaignSource(fallback)`: the set fetched from the server (ETag, 304), the bundled set until the first fetch succeeds. `stack.campaignContext`: the engine's context with the first-seen date. `config.campaignParams()`: the engine's `params`, so `{ "param": "<key>" }` in a campaign reads the config. `stack.remoteScreenHost(purchasing, directory, record, …)`: the host that shows remote screens, with bundles fetched by sha256 (`GET /v1/screens/bundles/<public key>/<sha256>`). With `aiSurfaces = stack.aiSurfaces(userToken, storage)`, screens with a `surface` get their content from `POST /v1/ai/surfaces`. Call `stack.forgetPerson()` when the person signs out. `stack.campaignRuntime(campaigns, host, record, …)`: the runtime that shows a placement's screen, selling the Offering the set's `pricing` gives the person's price tier (`stack.campaignPricing`). `stack.paywall(runtime, host, entitlements, record, bundled = …)`: paywalls by placement name, with timed offers kept on the server (`stack.offerWindows`) |
| `links-appgrowstack` | Links | `stack.attributionResolver()`: the install's source decided on the server (`POST /v1/links/attributions`). `stack.attributionReporter(storage, installReferrer)`: the `AttributionReporter` with the stack's install id, version and `firstSeenAt`, or `null` on sandbox builds |
| `media-appgrowstack` | Media | `stack.startMedia(cacheDir, filesDir, avif, ...)`: the `MediaLibrary` that reads the catalog (`GET /v1/media/catalogs/:key` with the ETag, the environment and the `AppGrowStack-Country` answer header), downloads public files from the catalog's `base_url` and premium files with signed URLs (`POST /v1/media/private-urls` with the user token in `AppGrowStack-User`). Catalogs whose signature does not match the stack's `signingKeys` are dropped |
| `notices-appgrowstack` | Notices | `stack.noticeSource()`: the notices for this install in its language, platform and app version (`GET /v1/notices`), and marking them as read (`POST /v1/notices/read`) |
| `notifications-appgrowstack` | Notifications | `stack.notificationOpens(store)`: reports the `send_id` of an opened push (`POST /v1/notify/opened`) and keeps the ones the server asked to send later. `stack.notificationOpenReporter()` sends one |
| `support-appgrowstack` | Support | `stack.supportTransport(uid, tokens)`: requests, screenshots, replies with the owner token and help articles on `/v1/support/*`, and `sendFeedback(text, campaign, choice, context, lang)` for what a person wrote in a survey or a feedback screen (`POST /v1/support/feedback`). `stack.supportContext(device)`: the context with the stack's recent activity |
| `sessions-appgrowstack` | Session records | `stack.sessionSink()`: the `SessionSink` that sends the light record's batches (`POST /v1/sessions/batches`) and hands back the server's replay decision, kept properties, `upload_token` and live offer. `stack.sessionReplaySink()`: the `SessionReplaySink` that sends the recording's segments (`PUT /v1/sessions/<session_id>/segments/<seq>`). `sessionEventProps(sessions)`: `session_id` and `screen` to add to each analytics event's props, so the server joins events to sessions |
| `setup-appgrowstack` | Analytics, actions, startup, campaigns, links, session records | `AppGrowStackSetup`: `start()`, `refresh()`, `links(…)`, `connect(campaigns)`, and `campaignRecord`, `remoteScreenRecord` and `configRecord` for an `AnalyticsClient`. `setup.tap`: the `AnalyticsClient` that passes the app's events to the campaigns, the recent activity and the session record. `analytics.actionReporter()` and `analytics.startup(steps, scope)`: `action_result` and `startup_stage` events. `links.campaignFacts`: the link facts for the engine's `deviceFacts`. Runs on the JVM |
| `setup-android-appgrowstack` | The same, on Android | `appGrowStackSetup(application, publicKey, signingKeys, installId, …)`: an `AppGrowStackSetup` made from the app's version, language, ANDROID_ID and files. `context.bundledCampaigns()`: reads `assets/appgrowstack-campaigns.json` (or the file in `subdirectory`) for `stack.paywall(…, bundled = …)` and `stack.bundledCampaignSource(filesDir, context.bundledCampaigns())`. The latter goes to `stack.campaignSource(fallback)`: it checks the signature and puts the screens of the file in the screen store, so the first launch without a connection shows the same screens |
| `config-appgrowstack` | Remote config | `stack.startConfig(storage, record, bundled)`: the started `RemoteConfigValues` with the stack's facts, segments and keys. `stack.configSource()`: the config set fetched from the server (`GET /v1/config/sets/<public key>`, ETag, 304). `stack.configFacts()`: the device values for the rules. `stack.configAssignment()`: the id variants follow (ANDROID_ID, else the install id) and its source |

## Quick Start

With the setup module:

```kotlin
import com.appgrowstack.rules.SigningKey
import com.appgrowstack.sessions.compose.SessionReplayOptions
import com.appgrowstack.stack.setup.android.appGrowStackSetup

val setup = appGrowStackSetup(
    application = this,
    publicKey = BuildConfig.APPGROWSTACK_PUBLIC_KEY,
    signingKeys = listOf(SigningKey.of("…", "…")!!),
    installId = installId,                // the id your analytics uses for this install
    uid = { auth.uid },
    replayOptions = SessionReplayOptions(noCaptureScreens = setOf("support")),
)
val stack = checkNotNull(setup.stack)     // null when the public key is blank

val analytics = MultiplexAnalytics(listOf(sink, setup.tap))
val links = setup.links(routes, analytics, FileAppLinksStorage(filesDir))
val campaigns = CampaignEngine(
    context = stack.campaignContext,
    person = stack::person,
    placements = emptyList(),
    storage = FileCampaignStorage(filesDir),
    record = setup.campaignRecord(analytics),
    fetcher = stack.campaignSource(),
    deviceFacts = { links.campaignFacts },
)
setup.connect(campaigns)
lifecycleScope.launch { setup.start() }   // on the main thread, once
```

Or make the stack yourself and add only the connectors you use:

```kotlin
import android.provider.Settings
import com.appgrowstack.rules.SigningKey
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.environment.android.current
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.campaign.BUNDLED_CAMPAIGNS_FILE
import com.appgrowstack.stack.campaign.bundledCampaignSource
import com.appgrowstack.stack.campaign.campaignSource
import com.appgrowstack.stack.config.configSource
import com.appgrowstack.stack.sessions.sessionReplaySink
import com.appgrowstack.stack.sessions.sessionSink

val stack = AppGrowStack(
    publicKey = "pk_…",
    signingKeys = listOf(SigningKey.of("…", "…")!!),
    server = AppGrowStackServer.Production,
    installId = installId,                // the id your analytics uses for this install
    deviceId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID),
    storage = FileAppGrowStackStorage(filesDir),
    app = AppGrowStackApp(
        version = BuildConfig.VERSION_NAME,
        build = BuildConfig.VERSION_CODE.toString(),
        environment = AppEnvironment.current(this, playTest = BuildConfig.PLAY_TEST),
        lang = "en",
    ),
)

// campaign-appgrowstack: pass it as CampaignEngine(fetcher = …)
val fetcher = stack.campaignSource(
    fallback = stack.bundledCampaignSource(filesDir) { assets.open(BUNDLED_CAMPAIGNS_FILE).bufferedReader().use { it.readText() } },
)

// sessions-appgrowstack: pass it as AppSessions(sink = …), and the recording's as SessionReplayRecorder(sink = …)
val sink = stack.sessionSink()
val replaySink = stack.sessionReplaySink()

// config-appgrowstack: pass it as RemoteConfigValues(source = …)
val source = stack.configSource()
```

## API

Main types.

| Type | What it is |
|---|---|
| `AppGrowStack` | The one value every connector module reads: public key, environment, install id, clock, device hash, `segments`, `signingKeys` and `misconfiguration` |
| `AppGrowStackServer`, `AppGrowStackApp` | Which server to talk to, and the build the connectors describe |
| `AppGrowStackStorage` | What is kept between launches. `FileAppGrowStackStorage` keeps it in a file; `MemoryAppGrowStackStorage` is for tests |
| `AppGrowStackHttp` | Sends the connectors' requests (`UrlConnectionAppGrowStackHttp` by default); pass a fake in tests |
| `AppGrowStackAnswer` | How every connector reads a response status |
| Connector types | `AppGrowStackCampaignSetFetcher`, `AppGrowStackConfigSetSource`, `AppGrowStackAttributionResolver`, `AppGrowStackSessionSink`, `AppGrowStackReplaySink`, `AppGrowStackSupportTransport`, `AppGrowStackScreenBundleFetcher` and `AppGrowStackNotificationOpenReporter`, each made by the `stack.…` call in the table above |
