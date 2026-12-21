[English](screens.md) | 日本語

# Screens

Androidのアプリのペイウォール・オンボーディング・シート・カードを、新しいビルドを出さずに出す。画面は1つのHTMLのバンドルで、先に取ってsha256で保存し、通信できない閉じたWebViewで出す。値段はアプリのストアから取り、バンドルには書かない。

## できること

- **プレースメント。** `screens.register("locked_feature", facts, source = "limit") { result -> }`は`purchased`・`closed`・`skipped`（出す物が無い。アプリの画面を出す）を返す。`source`はペイウォールを開いたきっかけ（カタログの`PaywallSource`）で、`paywall_*`の記録に全部入る。渡さない時はプレースメントの名前を使う。結果と`onAction`はmainのスレッドで返すので、そのままUIを変えられる（`RemoteScreens(callbacks = …)`で変えられる）。カードと帯は`RemoteScreenSlot(placement = "home_top")`を画面に置く。バンドルが`ready`になるまで高さを取らない
- **断った合図。** ペイウォールを買わずに閉じたら、`RemoteScreens`が`paywall_declined`（`placement`・`campaign`・`screen`・
  `plan_selected`・`seconds`・`via`）を記録し、その引数を合図にして`after_decline`を開く。購入のシートを取り消していたら
  `paywall_purchase_abandoned`（`product`）と`after_abandon`、購入が失敗していたら`paywall_purchase_failed`と`after_fail`。
  続きで買えたら最初のプレースメントの`onResult`は`purchased`になる。アプリの組み込みのペイウォールは
  `screens.paywallClosed(ScreenPaywallClose(…), facts, source) { result -> }`で閉じ方を渡す。続きのプレースメントから
  さらに続きは開かない。続きのプレースメントはSDKが登録する（型`paywall`・fact`paywall_declines`）。
  `CampaignEngine.paywallDeclines`が断った回数を端末で数える。ページが`track("plan_selected")`を送ると、合図の`plan_selected`が入る
- **出来事の後の画面。** `RemoteScreens`が`on_event`（型`modal`・`sheet`・`banner`・`fullscreen`・`paywall`）を登録し、キャンペーンが出来事で画面を選んだら`remoteScreens(engine, …)`がそれを開く。組み込みの画面は無いので、バンドルが無い時は`screen_failed(bundle_missing)`を記録して何も出さない。`presentation: "overlay"`の`banner`はアプリの上に重ねる帯（フォーカスを取らない`Popup`）で、下の画面はそのまま操作できる。上から出て、`dismiss.after_seconds`（3〜10、既定は6。`ScreenBundleRef.dismissAfterSeconds`）で自分で閉じ、タップはブリッジの`action`を呼ぶ。枠の中の帯は`on_event`では出さず、重ねる帯は`on_event`だけで出す
- **バンドルは2回検証する。** 中身のsha256が名前と合う物だけを保存し、開くたびに検証し直す。無い・変わった・ホストが古い・1.5秒で`ready`が来ない・ブリッジが動かない時は`fallback`（別の画面か、何も出さない`skip`）を出す
- **外へ出られないWebView。** ページは保存したファイルから`default-src 'none'`で出し、`connect-src`を持たず、`script-src`は組の`script_sha256`だけを許す。ほかのリクエストは404、遷移は全部止める。Cookie・保存・ファイルの読み込みは無く、許可は全部断り、JSのダイアログは出さない
- **狭いブリッジ。** `window.agsScreenHost`は、バンドルの起点のメインフレームだけに開いた`WebMessageListener`（`addJavascriptInterface`は使わない）。送るのは`{id, method, args}`、返すのは`{id, ok, result | error}`で、断る理由は10。ページの値（`lang`・`region`・画面のfacts・商品・プレースメント・画面）は、ページのJSより前に`window.agsScreenContext`に置く。新しい値は`{push: "update", context}`で送り、閉じた後に使い回すページには`{push: "reset"}`を送る。`purchase`は割り当てたOfferingの商品だけ、`openURL`は書いたホストのhttpsだけ、`action`は書いた動きと型の合う引数だけ、`track`は`screen_action`（`screen`・`action`と、短い文字のprops5つまでを同じ階層に入れる。`screen`と`action`の名前のpropsは断る）。件の`flow`の段階（`ScreenSession(flowStep = ScreenFlowStep(next, offerBanner))`）では、`next(name)`が`name`に書いた段階へ進め（`ScreenEffect.Next`）、`openOffer()`が元のペイウォールの帯からオファーを開き直す（`ScreenEffect.OpenOffer`）。書いていない名前・SDKが決める結果（`close`・`purchased`・`restored`・`failed`・`expired`）・流れの無い1枚の件は`unknown_step`で断る
- **キャンペーンのOffering。** キャンペーンの`paywall.offering`があれば、その人の値段の段階の代わりにそのOfferingを売る。画面は`ScreenPurchases(purchasing, entitlements)`を通して買う。アプリの`StorePurchasing`からOfferingを読み、`ScreenProduct.of(PurchasePackage)`で画面の値にする
- **お試しの値段。** `intro_offer`にストアのお試しの値段が入る。`has_intro_offer`は、その人がまだ使える時（`PurchasePackage.introEligible`）だけtrue
- **プレースメントの名前でペイウォールを出す。** `Paywall(screens, entitlements, offerWindows, …)`か`stack.paywall(screens, engine, entitlements)`が、プレースメントの名前からペイウォールを出す。`paywall.register("onboarding_end") { openApp() }`はキャンペーンが許した時に機能を呼ぶ。`paywall.recommend("onboarding_end")`（アプリから勧めるペイウォール）はキャンペーンの条件に従い、`PaywallOutcome`（`Entitled`・`Purchased`・`Restored`・`Closed`・`Skipped`）を返す。`paywall.open("settings")`（本人がタップして開くペイウォール）は何も出さずに終わらない。条件で何も選ばれない時は、そのプレースメントの件を条件なしで出し、それも無ければ閉じられる最小のペイウォールを出す。返すのは`PaywallOpenOutcome`（`Entitled`・`Purchased`・`Restored`・`Closed`・`Unavailable`）で、`Skipped`は無い。もう権利のある人にはペイウォールを出さずに進める。`presentationResult`は出さずに何が出るか（`PaywallPreview`）を返し、`reportClosed`はアプリのペイウォールの閉じ方を渡す
- **買うまで進めないペイウォール。** キャンペーンの`paywall.gate: "purchase"`は、購入・復元・権利が届くまで機能を呼ばない。×は`close_button`が許す時だけ出す（`always`・`never`・続きが出る時だけの`if_follow_up`）。×が無い時は戻るボタンでも閉じない。続きは元の上に開き、続きを閉じると元に戻る。ほかの所から権利が届いたらすぐ閉じる。決まりは`PaywallRules`で、共通の表`paywall/gate`に合わせる
- **流れ。** キャンペーンの`flow`（`ScreenFlow`）は段階の組。`next(name)`は`name`に書いた段階へ進め、モーダルの段階は下の段階の上に重なり、`back`で下に戻る。`close`・`purchased`・`restored`・`failed`・`expired`は流れに書いた通りに進む。段階ごとに`paywall_step_shown`を記録する。決まりは`ScreenFlowRules`で、共通の表`paywall/flow`に合わせる
- **オファーの期限。** オファーの段階は期限を開く（`OfferWindows`）。期限は端末で始めて端末に持つので通信できなくても動き、その後サーバーに送って読み直す。期限の中でオファーに合う購入をしたら、使ったと記録する。画面の`context`には`offer`（`ScreenOffer`の`id`・`state`・`ends_at`）が入り、×を出さない時は`closable`が`false`になる。段階はオファーのストアのオファー（`PurchaseOption.PlayOffer`）を売る。期限が切れたら流れは`expired`で進む。決まりは`OfferWindowRules`で、共通の表`paywall/offer-window`に合わせる
- **通信できない時のペイウォール。** 組を取れない時は、`stack.paywall(…, bundled = …)`が同梱の`appgrowstack-campaigns.json`（署名した組とバンドル）を読む。何も読めない時は、`fallback_gate: "purchase"`のプレースメントが最小のペイウォールを出す（`Paywall.minimal`。`screens-android`の`MinimalPaywallHost`）。中身はアプリの名前・商品・復元・規約のリンク。指定しなければ閉じられない。買わなくても使えるアプリは、閉じられるプレースメントの名前を`Paywall.closableMinimalPlacements`に渡す。×と戻る操作で閉じられ、`present`は`Closed`を返し、機能は呼ばない
- **プランの値段。** `ScreenProduct`は`pricePerDay`（`price_per_day`）と、自動で更新しないパスの`period = ScreenProduct.PASS`と`passLength`（`pass_length`）を持つ。`ScreenProduct.pricePerDay(micros, currencyCode, days)`がストアの値段を1日あたりの文字にする。値段の数（`priceAmountMicros`・`price_amount_micros`）と通貨（`currencyCode`・`currency_code`・ISO 4217）も渡す。画面は、年額の行に月額×12の額を出すのに使う。RevenueCatでは`storeProduct.price.amountMicros`と`storeProduct.price.currencyCode`
- **購入は1回に1つ。** 購入の途中に来た2回目の`purchase`は同じ答えを返し、何も記録しない。2回タップしても買うのは1回で、`paywall_purchase_result`も1つだけ。メッセージは1つずつ順に扱う
- **ホストの判断は純粋な関数。** `ScreenSession.step(input)`がメッセージ・時刻・ネイティブの閉じる操作から、返事・すること・計測・状態を返す。WebViewなしでブリッジを全部テストできる
- **速い。** 起動の後にWebViewを1つ温める。画面の外で読み込み、`ready`の後に出す。値段はページと並行して読む。`screen_shown`に`register`からの`prepare_ms`・`webview_ms`・`page_ms`・`bridge_ms`・`ready_ms`と`warm`が付く
- **画面ごとに持ち続ける。** `screens.visible("home_trial", facts, source)`か、開くボタンを出す所に置いた`RemoteScreenVisible(screens, "home_trial")`が、キャンペーンを下見し（記録せず数えない）、画面の外で読み込み、CSSのアニメーションを止めて持つ。WebViewを作るので`RemoteScreenHost`が画面に要る。WebViewは画面の中身・言語・Offeringごとに3つまで持ち、出した後も捨てない。閉じるとページを止めて`reset`を送るので、次のタップでは読み直さずに出す。同じ画面を使う別のプレースメントも同じページを使う。factsや値段が変わったら、読み直さずに`update`で送る。見えている物、次に多く出した物を残す。メモリーが足りない時・設定が変わった時・新しい組で中身が変わった時に捨てる。出すまで何も記録しない。出した時の`screen_shown`は`prepared: true`を持ち、`ready_ms`は`register`から出すまでを数える。画面の外にある間もWebViewのレンダラーの優先度は既定のまま（見えなくても下げない）にし、SDKは`onPause`も`pauseTimers`も呼ばないので、持っているページは動き続ける
- **タップの後に待たない。** タップするとすぐにシートを出す。シートが動き始めてから300msで`ready`にならないページは閉じて、アプリのペイウォールを出す（`skipped`）。そのページは次のタップのために持ち続ける
- **タップから測る。** `register(…, tappedAt = TimeSource.Monotonic.markNow(), factsMs = …)`は、利用者がタップした時に取った`TimeMark`と、アプリがfactsを読むのにかかったミリ秒を受ける。キャンペーンが答えた`register`ごとに、`ScreenDecider.presented`を通して`campaign_presented`を1つ送る。中身は画面・`render`（`prepared`・`opened`・`fallback`）・`miss`（持っている画面を使えなかった理由。`none`・`key_mismatch`・`evicted`・`stale_set`・`failed`・`not_prepared`）・fallbackの時の`fallback_reason`（`not_ready`・`failed`・`no_presenter`）と、タップから`register`・判定・画面の用意・シートが動き始めた時・出しきった時までのミリ秒。`RemoteScreenHost`が`sheetStarted`・`awaitReady`・`sheetUp`を呼ぶ。自分のホストを使う時も同じ物を呼ぶ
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
    purchases = ScreenPurchases(purchasing, entitlements),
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

AppGrowStackの接続で、プレースメントの名前からペイウォールを出す形。

```kotlin
val paywall = stack.paywall(screens, engine, entitlements, bundled = { assets.open(BundledPaywallFile.RESOURCE).reader().readText() })

setContent {
    AppTheme {
        Home()
        RemoteScreenHost(screens, webViews)
        MinimalPaywallHost(paywall, appName = "My App", text = MinimalPaywallText.preferred())
    }
}

paywall.closableMinimalPlacements = setOf("settings", "feature_locked")

paywall.register("onboarding_end") { openHome() }
```

ボタンが見えている間、画面を持つ形。

```kotlin
TrialPanel(onClick = { screens.register("home_trial", source = "home") })
RemoteScreenVisible(screens, "home_trial", source = "home")
```

## API

主な型。

| 型 | 役割 |
|---|---|
| `RemoteScreens` | 差し込み口ごとにリモート画面を決め、取り、開く |
| `ScreenWebView`・`ScreenWebViews`（`screens-android`） | AndroidのWebViewのホスト |
| `ScreenSession`・`ScreenHostRules` | WebViewなしのブリッジとホストの決まり |
| `ScreenBundleSource`・`ScreenBundleStore` | sha256で取って端末に持つバンドル |
| `ScreenPurchases` | アプリの`StorePurchasing`を通して買う・戻し、画面の値を作る |
| `Paywall`・`PaywallRules`・`PaywallOutcome`・`PaywallPreview`・`MinimalPaywall` | プレースメントの名前で出すペイウォールと、その決まりと答え |
| `ScreenFlow`・`ScreenFlowRules` | キャンペーンの`flow`の段階 |
| `OfferWindows`・`OfferWindowRules`・`OfferWindowServer` | 端末に持ってサーバーに送る、オファーの期限 |
| `ScreenEvent`・`ScreenResult` | アプリの計測に渡す記録と、画面の終わり方 |
| `screens-testing` | `FakeScreenBundleSource`・`FakeScreenDecider`・`FakeScreenPurchasing`・`ScreenEventRecorder` |
