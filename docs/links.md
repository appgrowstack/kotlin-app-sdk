# Links

Know where an Android install came from without guessing, link to your app from your own domain, and
open another app's Google Play page with a referrer it can read.

The Kotlin side of [the Swift links](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/links.md). Both send the
same clues in the same shape, normalize values the same way, and read the same short links.

## Features

- **Deterministic clues only.** The first launch uses the Play Install Referrer and the App Link that
  opened it. No IP address, device fingerprint, click timing or clipboard. With neither clue the
  answer is `organic`
- **Decided on the device.** `DeviceAttributionResolver` reads the referrer's utm and short link
  code, then the short link and utm of the opening URL on your domains. Play's own default
  (`google-play` / `organic`) is not a clue. A resolver that asks a server instead is a drop-in
  replacement (`AttributionResolver`)
- **Once per install, retried until decided.** The reporter waits briefly on the first launch for the
  opening URL, then resolves. Play not answering or offline: it is resolved again on the next launch.
  The first answer is kept, so a later link never rewrites the source
- **Short links on your own domain.** `ShortLink` builds and reads `https://<domain>/l/<code>`
  (generated) and `https://<domain>/go/<code>` (named). Links are made on a server, never by the
  device
- **Play product pages.** `PlayStorePage` builds and reads `https://play.google.com/store/apps/details`
  and `market://details` with the `referrer` the other app's Play Install Referrer hands over
- **No Android dependency in the core.** `links-core` is Kotlin/JVM (coroutines and kotlinx.serialization).
  `links-android` has `PlayInstallReferrerSource`, the Play Install Referrer over Google's library, so
  the app writes none. Pages open with the app's own `Intent`

## Quick Start

```kotlin
val attribution = AttributionReporter(
    installId = installId,                         // the id your analytics uses for this install
    appVersion = BuildConfig.VERSION_NAME,
    resolver = DeviceAttributionResolver(setOf("example.com")),
    storage = FileAttributionStorage(context.filesDir),
    installReferrer = PlayInstallReferrerSource(context),   // links-android
)

// In the launcher activity: the App Link that opened the app.
intent?.data?.toString()?.let(attribution::noteOpenedUrl)

// Every launch; it resolves only until decided.
lifecycleScope.launch {
    attribution.reportIfNeeded()?.let { analytics.installAttributed(it) }
}
```

`PlayInstallReferrerSource` (`links-android`) reads the referrer once Play answers; Play busy or
disconnected gives `RetryLater`, so the next launch reads it again.

Short links and Play pages:

```kotlin
val link = ShortLink.of("example.com", "spring-sale")!!    // https://example.com/go/spring-sale
ShortLink.parse(incomingUrl)?.let { route(it.code) }

val page = PlayStorePage("com.example.reading", referrer = "utm_source=newsletter&utm_medium=cross_promo")
context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page.marketUri)).setPackage("com.android.vending"))
```

Deep links into the app:

`AppLinks` opens a screen of the app from `https://<domain>/app/<path>?c=<code>`, with the same table as
the server (the route with the most fixed words first; a value that does not fit the parameter's type
is no route). A route this version does not know opens the start screen and is counted with
`unknown_route`. A route with `needs` waits in `pendingDestination` until `markReady` says the state is
there, even across launches. Each opening sends `link_opened` (`kind = app`, `code`, `route`), and
`facts` gives `acq_*`, `last_link_*` and `days_since_link_open` for campaigns. After install, the Play
Install Referrer's `code` comes back as `Attribution.destination`; `deliver` opens it once, with
`link_opened(kind = deferred)`.

```kotlin
val links = AppLinks(
    routes = AppRoutes("example.com", AppRoutesFile.parse(context.assets.open("routes.json").reader().readText())),
    attribution = attribution,
    storage = FileAppLinksStorage(context.filesDir),
    openStart = { navController.popBackStack(Home, inclusive = false) },
    record = { event -> log(event.name, event.parameters) },
)
links.register("habit_template") { navController.navigate(NewHabit(it.params.getValue("template"))) }
links.register("rewards") { navController.navigate(Rewards) }

// In the activity: onCreate and onNewIntent.
intent?.data?.toString()?.let(links::handle)

lifecycleScope.launch { links.deliver(attribution.reportIfNeeded()) }
links.markReady(AppRouteNeed.ONBOARDED)        // when onboarding ends, and at every launch after it
```

The manifest: an App Link for `/app/` (the domain's `assetlinks.json` names the app) and the custom
scheme of `routes.json` for the browsers inside other apps.

```xml
<activity android:name=".MainActivity" android:exported="true" android:launchMode="singleTask">
    <intent-filter android:autoVerify="true">
        <action android:name="android.intent.action.VIEW" />
        <category android:name="android.intent.category.DEFAULT" />
        <category android:name="android.intent.category.BROWSABLE" />
        <data android:scheme="https" android:host="example.com" android:pathPrefix="/app/" />
    </intent-filter>
    <intent-filter>
        <action android:name="android.intent.action.VIEW" />
        <category android:name="android.intent.category.DEFAULT" />
        <category android:name="android.intent.category.BROWSABLE" />
        <data android:scheme="example" android:host="app" />
    </intent-filter>
</activity>
```

## API

Main types.

| Type | What it is |
|---|---|
| `AttributionReporter` | Reports where this install came from, once, on the first launch |
| `AttributionResolver` | Decides the source: `DeviceAttributionResolver` on the device, or a connector |
| `AttributionStorage`, `InstallReferrerSource` | Ports for what is kept (`FileAttributionStorage`) and the Play install referrer |
| `ShortLink`, `PlayStorePage` | A short link on your own domain, and a Play store page with a referrer |
| `AppLinks` | Opens the app's routes from links, waits for `needs`, and counts `link_opened` |
| `AppRoutes`, `AppRoutesFile`, `AppRoute`, `AppRouteDestination` | The routes of `links/routes.json`, and the URL to route table (`match`, `url`, `preview`) |
| `AppLinksStorage` | What `AppLinks` keeps (`FileAppLinksStorage`, `InMemoryAppLinksStorage`) |
| `PlayInstallReferrerSource` | The Play Install Referrer (`links-android`) |
