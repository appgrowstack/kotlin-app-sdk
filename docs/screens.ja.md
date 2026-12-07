[English](screens.md) | 日本語

# Screens

Androidのアプリのペイウォール・オンボーディング・シート・カードを、新しいビルドを出さずに出す。画面は1つのHTMLのバンドルで、先に取ってsha256で保存し、通信できない閉じたWebViewで出す。値段はアプリのストアから取り、バンドルには書かない。

## できること

- **プレースメント。** `screens.register("locked_feature", facts, source = "limit") { result -> }`は`purchased`・`closed`・`skipped`（出す物が無い。アプリの画面を出す）を返す。`source`はペイウォールを開いたきっかけ（カタログの`PaywallSource`）で、`paywall_*`の記録に全部入る。渡さない時はプレースメントの名前を使う。結果と`onAction`はmainのスレッドで返すので、そのままUIを変えられる（`RemoteScreens(callbacks = …)`で変えられる）。カードと帯は`RemoteScreenSlot(placement = "home_top")`を画面に置く。バンドルが`ready`になるまで高さを取らない
- **バンドルは2回検証する。** 中身のsha256が名前と合う物だけを保存し、開くたびに検証し直す。無い・変わった・ホストが古い・1.5秒で`ready`が来ない・ブリッジが動かない時は`fallback`（別の画面かアプリの画面）を出す
- **外へ出られないWebView。** ページは保存したファイルから`default-src 'none'`で出し、`connect-src`を持たず、`script-src`は組の`script_sha256`だけを許す。ほかのリクエストは404、遷移は全部止める。Cookie・保存・ファイルの読み込みは無く、許可は全部断り、JSのダイアログは出さない
- **狭いブリッジ。** `window.agsScreenHost`は、バンドルの起点のメインフレームだけに開いた`WebMessageListener`（`addJavascriptInterface`は使わない）。送るのは`{id, method, args}`、返すのは`{id, ok, result | error}`で、断る理由は9つ。`purchase`は割り当てたOfferingの商品だけ、`openURL`は書いたホストのhttpsだけ、`action`は書いた動きと型の合う引数だけ、`track`は`screen_action`（`screen`・`action`と、短い文字のprops5つまでを同じ階層に入れる。`screen`と`action`の名前のpropsは断る）
- **プレースメントのOffering。** 組の`placement_offerings`にあるプレースメントは、その人の値段の段階の代わりにそのOfferingを売る。`ScreenStore.products(offering)`と`purchase(product, offering)`にそのidが来る
- **プランの値段。** `ScreenProduct`は`pricePerDay`（`price_per_day`）と、自動で更新しないパスの`period = ScreenProduct.PASS`と`passLength`（`pass_length`）を持つ。`ScreenProduct.pricePerDay(micros, currencyCode, days)`がストアの値段を1日あたりの文字にする
- **購入は1回に1つ。** 購入の途中に来た2回目の`purchase`は同じ答えを返し、何も記録しない。2回タップしても買うのは1回で、`paywall_purchase_result`も1つだけ。メッセージは1つずつ順に扱う
- **ホストの判断は純粋な関数。** `ScreenSession.step(input)`がメッセージ・時刻・ネイティブの閉じる操作から、返事・すること・計測・状態を返す。WebViewなしでブリッジを全部テストできる
- **速い。** 起動の後にWebViewを1つ温める。画面の外で読み込み、`ready`の後に出す。値段はページと並行して読む。`screen_shown`に`register`からの`prepare_ms`・`webview_ms`・`page_ms`・`bridge_ms`・`ready_ms`と`warm`が付く
- **タップの前に用意する。** `screens.prepare("home_trial", facts, source)`か、開くボタンを出す所に置いた`PrepareRemoteScreen(screens, "home_trial")`が、キャンペーンを下見し（記録せず数えない）、画面の外で`ready`まで読み込み、CSSのアニメーションを止めて持つ。WebViewを作るので`RemoteScreenHost`が画面に要る。後の`register`が同じ判定・facts・sourceなら、すぐに出してアニメーションを始める。違えば捨てて今まで通り読む。持つのはプレースメントごとに1つ、全体で2つまで。3分たった時・メモリーが足りない時・設定が変わった時・新しい組で捨てる。出すまで何も記録しない。出した時の`screen_shown`は`prepared: true`を持ち、`ready_ms`は`register`から用意した画面を取るまで、前に済んだ段階は`0`になる
- **タップから測る。** `register(…, tappedAt = TimeSource.Monotonic.markNow(), factsMs = …)`は、利用者がタップした時に取った`TimeMark`と、アプリがfactsを読むのにかかったミリ秒を受ける。キャンペーンが答えた`register`ごとに、`ScreenDecider.presented`を通して`campaign_presented`を1つ送る。中身は画面・`render`（`prepared`・`opened`・`fallback`）・`miss`（用意した画面を使えなかった理由。`none`・`key_mismatch`・`expired`・`evicted`・`stale_set`・`failed`・`not_prepared`）と、タップから`register`・判定・画面の用意・シートが動き始めた時・出しきった時までのミリ秒。`RemoteScreenHost`が`ready`・`sheetStarted`・`sheetUp`を呼ぶ。自分のホストを使う時も同じ物を呼ぶ
- **ネイティブの枠。** ペイウォールと全画面はページの上にネイティブの×を重ねる。×の位置は画面の`close`で決める（`start`は左から右の言語で左上・右から左の言語で右上、`end`はその逆、無い時は右上）。シートは`ModalBottomSheet`。戻るで閉じる。`presentation: "sheet"`のペイウォールと全画面は、開ききった`ModalBottomSheet`に×を付けて出す。safe areaはCSSの変数（`--ags-safe-area-inset-top`ほか）、文字の大きさはWebViewのtext zoom、ダークモードは`prefers-color-scheme`で渡す
- **測るが送らない。** `screen_shown`・`screen_action`・`screen_closed`・`screen_failed`と、ペイウォールの`paywall_shown`・`paywall_purchase_tapped`・`paywall_purchase_result`（`sheet_s`付き）・`paywall_closed`はアプリの`record`に渡す。欄はSwiftのSDKと同じ。`paywall_shown.nth`は`RemoteScreens(paywallCount = …)`から取る。起動をまたいで数えるならインストールの回数を渡す。SDKは自分では送らない
- **決まりは純粋。** `screens-core`はKotlin/JVMなので、ブリッジとfallbackの決まりをheadlessのテストで回せる

## はじめに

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

タップの前に用意する形。

```kotlin
TrialPanel(onClick = { screens.register("home_trial", source = "home") })
PrepareRemoteScreen(screens, "home_trial", source = "home")
```

## API

主な型。

| 型 | 役割 |
|---|---|
| `RemoteScreens` | 差し込み口ごとにリモート画面を決め、取り、開く |
| `ScreenWebView`・`ScreenWebViews`（`screens-android`） | AndroidのWebViewのホスト |
| `ScreenSession`・`ScreenHostRules` | WebViewなしのブリッジとホストの決まり |
| `ScreenBundleSource`・`ScreenBundleStore` | sha256で取って端末に持つバンドル |
| `ScreenStore` | ホストが買う・戻すのに使うinterface。アプリの課金のコードが実装する |
| `ScreenEvent`・`ScreenResult` | アプリの計測に渡す記録と、画面の終わり方 |
| `screens-testing` | `FakeScreenBundleSource`・`FakeScreenDecider`・`FakeScreenStore`・`ScreenEventRecorder` |
