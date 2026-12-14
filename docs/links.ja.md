# Links

Androidで入れた人がどこから来たかを推し量らずに決め、自分のドメインからアプリへリンクし、別のアプリのGoogle Playのページを、そのアプリが読めるreferrer付きで開く。

[English](links.md)

[Swiftのリンク](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/links.ja.md)のKotlinの側。どちらも同じ手がかりを同じ形で送り、値を同じように揃え、同じ短いリンクを読む。

## できること

- **確かな手がかりだけ。** 最初の起動で使うのはPlay Install Referrerと、起動を開いたApp Linkだけ。IPアドレス・端末のフィンガープリント・タップの時刻・クリップボードは使わない。どちらも無ければ答えは `organic`
- **端末で決める。** `DeviceAttributionResolver` はreferrerのutmと短いリンクのcode、次に自分のドメインで開いたURLの短いリンクとutmを読む。Playの既定（`google-play`・`organic`）は手がかりにしない。サーバーに問い合わせるresolverに差し替えられる（`AttributionResolver`）
- **入れた人ごとに1回・決まるまでやり直す。** 最初の起動では開いたURLを少し待ってから決める。Playが答えない・通信できないときは次の起動でもう一度決める。最初の答えを持ち続けるので、後で開いたリンクで流入元は変わらない
- **自分のドメインの短いリンク。** `ShortLink` は `https://<domain>/l/<code>`（作った物）と `https://<domain>/go/<code>`（名前を付けた物）を作って読む。リンクを作るのはサーバーで、端末は作らない
- **Playの製品ページ。** `PlayStorePage` は `https://play.google.com/store/apps/details` と `market://details` を、相手のアプリのPlay Install Referrerに渡る `referrer` 付きで作って読む
- **本体はAndroidに依存しない。** `links-core` はKotlin/JVM（coroutinesとkotlinx.serialization）。`links-android` の `PlayInstallReferrerSource` がGoogleのライブラリでPlay Install Referrerを読むので、アプリは書かない。ページはアプリの `Intent` で開く

## はじめに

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

`PlayInstallReferrerSource`（`links-android`）はPlayが答えた時にreferrerを読む。Playが忙しい・切れたときは `RetryLater` になり、次の起動でもう一度読む。

短いリンクとPlayのページ:

```kotlin
val link = ShortLink.of("example.com", "spring-sale")!!    // https://example.com/go/spring-sale
ShortLink.parse(incomingUrl)?.let { route(it.code) }

val page = PlayStorePage("com.example.reading", referrer = "utm_source=newsletter&utm_medium=cross_promo")
context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page.marketUri)).setPackage("com.android.vending"))
```

アプリの中へのリンク:

`AppLinks` は `https://<domain>/app/<path>?c=<code>` からアプリの画面を開く。表はサーバーと同じ（決まった文字の多い行き先を先に選び、引数の型に合わない値は行き先にしない）。このバージョンが知らない行き先は始めの画面を開き、`unknown_route` を付けて数える。`needs` のある行き先は、`markReady` でその状態になったと伝えるまで `pendingDestination` に残る。起動し直しても残る。開くたびに `link_opened`（`kind = app`・`code`・`route`）を送り、`facts` はキャンペーンに `acq_*`・`last_link_*`・`days_since_link_open` を渡す。入れた後は、Play Install Referrerの `code` から `Attribution.destination` が返る。`deliver` はそれを1回だけ開き、`link_opened(kind = deferred)` を送る。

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

マニフェストには、`/app/` のApp Link（ドメインの `assetlinks.json` がアプリを指す）と、ほかのアプリの中のブラウザ向けの `routes.json` のカスタムスキームを書く。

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

主な型。

| 型 | 役割 |
|---|---|
| `AttributionReporter` | このインストールの流入元を、最初の起動で1回だけ伝える |
| `AttributionResolver` | 流入元を決める。端末の`DeviceAttributionResolver`かコネクタ |
| `AttributionStorage`・`InstallReferrerSource` | 保存（`FileAttributionStorage`）とPlayのinstall referrerのinterface |
| `ShortLink`・`PlayStorePage` | 自分のドメインの短いリンクと、referrer付きのPlayのページ |
| `AppLinks` | リンクからアプリの行き先を開き、`needs` を待ち、`link_opened` を数える |
| `AppRoutes`・`AppRoutesFile`・`AppRoute`・`AppRouteDestination` | `links/routes.json` の行き先と、URLと行き先の表（`match`・`url`・`preview`） |
| `AppLinksStorage` | `AppLinks` が持つ物（`FileAppLinksStorage`・`InMemoryAppLinksStorage`） |
| `PlayInstallReferrerSource` | Play Install Referrer（`links-android`） |
