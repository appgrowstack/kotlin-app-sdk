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
- **Signed sets.** `AppGrowStack(signingKeys = …)` takes up to two Ed25519 public keys; pass
  `stack.setVerifier` as `verify` to the campaign engine and the config so a set whose `signature`
  does not match is not used
- **Segments and the price tier.** `stack.segments.refreshIfStale()` reads `GET /v1/people/me/segments`
  at most once an hour; `ids()` goes to `segments = …` of the campaign engine and the config, and
  `priceTier()` picks the Offering from the set's `pricing`. When the price tier comes from an
  experiment (`price_experiment`), `priceExposure(setVersion)` gives `experiment_exposed` (surface
  `price`, key `pricing.tier`) once per launch; `remoteScreens` sends it when a paywall with that price
  is shown
- **Kotlin/JVM only.** No Android dependency, so headless tests run the connectors on the JVM

### Connectors

| Module | Feature | What it adds |
|---|---|---|
| `appgrowstack-core` | none | `AppGrowStack`, `AppGrowStackApp`, `AppGrowStackServer`, `AppGrowStackStorage`, `FileAppGrowStackStorage` |
| `campaign-appgrowstack` | Campaigns | `stack.campaignSource(fallback)`: the set fetched from the server (ETag, 304), the bundled set until the first fetch succeeds. `stack.campaignContext`: the engine's context with the first-seen date. `config.campaignParams()`: the engine's `params`, so `{ "param": "<key>" }` in a campaign reads the config |
| `links-appgrowstack` | Links | `stack.attributionResolver()`: the install's source decided on the server (`POST /v1/links/attributions`). `stack.attributionReporter(storage, installReferrer)`: the `AttributionReporter` with the stack's install id, version and `firstSeenAt`, or `null` on sandbox builds |
| `media-appgrowstack` | Media | `stack.startMedia(cacheDir, filesDir, avif, ...)`: the `MediaLibrary` that reads the catalog (`GET /v1/media/catalogs/:key` with the ETag, the environment and the `AppGrowStack-Country` answer header), downloads public files from the catalog's `base_url` and premium files with signed URLs (`POST /v1/media/private-urls` with the user token in `AppGrowStack-User`). Catalogs whose signature does not match the stack's `signingKeys` are dropped |
| `notices-appgrowstack` | Notices | `stack.noticeSource()`: the notices for this install in its language, platform and app version (`GET /v1/notices`), and marking them as read (`POST /v1/notices/read`) |
| `notifications-appgrowstack` | Notifications | `stack.notificationOpens(store)`: reports the `send_id` of an opened push (`POST /v1/notify/opened`) and keeps the ones the server asked to send later. `stack.notificationOpenReporter()` sends one |
| `support-appgrowstack` | Support | `stack.supportTransport(uid, tokens)`: requests, screenshots, replies with the owner token and help articles on `/v1/support/*`, and `sendFeedback(text, campaign, choice, context, lang)` for what a person wrote in a survey or a feedback screen (`POST /v1/support/feedback`). `stack.supportContext(device)`: the context with the stack's recent activity |
| `sessions-appgrowstack` | Session records | `stack.sessionSink()`: the `SessionSink` that sends the light record's batches (`POST /v1/sessions/batches`) and hands back the server's replay decision, kept properties, `upload_token` and live offer. `stack.sessionReplaySink()`: the `SessionReplaySink` that sends the recording's segments (`PUT /v1/sessions/<session_id>/segments/<seq>`). `sessionEventProps(sessions)`: `session_id` and `screen` to add to each analytics event's props, so the server joins events to sessions |
| `config-appgrowstack` | Remote config | `stack.configSource()`: the config set fetched from the server (`GET /v1/config/sets/<public key>`, ETag, 304). `stack.configFacts()`: the device values for the rules. `stack.configAssignment()`: the id variants follow (ANDROID_ID, else the install id) and its source |
| `screens-appgrowstack` | Campaigns, remote screens | `stack.remoteScreens(engine, placements, store, directory, record, actions, urlHosts, onAction, config)`: remote screens decided by `screen` campaigns, selling the Offering the set's `pricing` gives the person's price tier. Before `screen_shown` it sends the exposures of the screen's parameters and of the price tier. `screens.prefetch(engine, stack.screenBundleSource())`: the set's bundles by sha256 (`GET /v1/screens/bundles/<public key>/<sha256>`) |

## Quick Start

```kotlin
import android.provider.Settings
import com.appgrowstack.campaign.BundledCampaignSetFetcher
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackApp
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.environment.android.current
import com.appgrowstack.stack.AppGrowStackServer
import com.appgrowstack.stack.campaign.campaignSource
import com.appgrowstack.stack.config.configSource
import com.appgrowstack.stack.sessions.sessionReplaySink
import com.appgrowstack.stack.sessions.sessionSink

val stack = AppGrowStack(
    publicKey = "pk_…",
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
    fallback = BundledCampaignSetFetcher { assets.open("campaigns.json").bufferedReader().use { it.readText() } },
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
| `AppGrowStack` | The one value every connector module reads: public key, environment, install id, clock, device hash, `segments` and `setVerifier` |
| `AppGrowStackServer`, `AppGrowStackApp` | Which server to talk to, and the build the connectors describe |
| `AppGrowStackStorage` | What is kept between launches. `FileAppGrowStackStorage` keeps it in a file; `MemoryAppGrowStackStorage` is for tests |
| `AppGrowStackHttp` | Sends the connectors' requests (`UrlConnectionAppGrowStackHttp` by default); pass a fake in tests |
| `AppGrowStackAnswer` | How every connector reads a response status |
| Connector types | `AppGrowStackCampaignSetFetcher`, `AppGrowStackConfigSetSource`, `AppGrowStackAttributionResolver`, `AppGrowStackSessionSink`, `AppGrowStackReplaySink`, `AppGrowStackSupportTransport`, `AppGrowStackScreenBundleSource` and `AppGrowStackNotificationOpenReporter`, each made by the `stack.…` call in the table above |
