[English](screens.md) | 日本語

# Screens

Androidのアプリのペイウォール・オンボーディング・シート・カードを、新しいビルドを出さずに出す。画面は1つのHTMLのバンドルで、先に取ってsha256で保存し、通信できない閉じたWebViewで出す。値段はアプリのストアから取り、バンドルには書かない。

## できること

- **プレースメント。** `runtime.register("locked_feature", source = "limit", tappedAt = tappedAt)`は画面を出すsuspendの関数で、終わったら`PURCHASED`・`CLOSED`・`SKIPPED`（出す物が無い。アプリの画面を出す）を返す。`source`はペイウォールを開いたきっかけ（カタログの`PaywallSource`）で、`paywall_*`の記録に全部入る。渡さない時はプレースメントの名前を使う。`onAction`はmainのスレッドで呼ぶ（`RemoteScreenHost(callbacks = …)`で変えられる）。カードと帯は`RemoteScreenSlot(host, webViews, "home_top")`を画面に置く。バンドルが`ready`になるまで高さを取らず、高さは`heightRange`（既定は64〜160dp）に収める。`surface`のある画面は、上限に端末の文字の倍率を2回掛け（1倍より小さい時は1倍。文字が大きくなると、行の高さと行の数が両方増えるため）、表示中に設定が変わったら計算し直す。置く側のレイアウトは縦に伸びられる形にする。親の高さを固定すると、カードの下が切れる
- **facts。** `runtime.facts.provide("habit_name") { … }`は、判定する時と画面を開く時に毎回読む。`runtime.facts.provideCached("friends") { … }`は時間のかかる読み取り（suspend）の値を、`refresh()`か`runtime.facts.invalidate("friends")`まで持つ。`invalidate`は、見えているボタンのために持っている画面にも新しい値を送る。ページに渡すのは、バンドルに書いたfactsだけ
- **値段の段階。** `CampaignPricing`がその人の段階を渡す。組に無い段階・段階なし・インストールのidでの割り当て・EUとイギリスのストアでは、既定の段階を売る。`exposed`は、その人の段階を出した時だけ呼ぶ
- **断った合図。** ペイウォールを買わずに閉じたら、キャンペーンのエンジンが`paywall_declined`（`placement`・`campaign`・`screen`・`plan_selected`・`seconds`・`via`）を記録し、その引数を合図にして`CampaignRuntime`が`after_decline`を開く。購入のシートを取り消していたら`paywall_purchase_abandoned`（`product`）と`after_abandon`、購入が失敗していたら`paywall_purchase_failed`と`after_fail`。続きで買えたら最初の`register`は`PURCHASED`を返す。アプリの組み込みのペイウォールは`runtime.paywallClosed(CampaignPaywallClose(…), source)`で閉じ方を渡す。続きのプレースメントからさらに続きは開かない。`CampaignEngine.paywallDeclines`が断った回数を端末で数え、`paywall_declines`をfactsに書いた画面にはその数を渡す。ページが`track("plan_selected")`を送ると、合図の`plan_selected`が入る
- **出来事の後の画面。** キャンペーンが出来事で選んだ画面（`on_event`）は`CampaignRuntime`が出す。組み込みの画面は無いので、バンドルが無い時は`screen_failed(bundle_missing)`を記録して何も出さない。`presentation: "overlay"`の`banner`はアプリの上に重ねる帯（フォーカスを取らない`Popup`）で、下の画面はそのまま操作できる。上から出て、`dismiss.after_seconds`（3〜10、既定は6。`RemoteScreenSpec.dismissAfterSeconds`）で自分で閉じ、タップはブリッジの`action`を呼ぶ。枠の中の帯は`on_event`では出さず、重ねる帯は`on_event`だけで出す
- **バンドルは2回検証する。** 中身のsha256が名前と合う物だけを保存し、開くたびに検証し直す。無い・変わった・ホストが古い・3秒で`ready`が来ない・ブリッジが動かない時は`fallback`（別の画面か、何も出さない`skip`）を出す
- **外へ出られないWebView。** ページは保存したファイルから`default-src 'none'`で出し、`connect-src`を持たず、`script-src`は組の`script_sha256`だけを許す。ほかのリクエストは404、遷移は全部止める。Cookie・保存・ファイルの読み込みは無く、許可は全部断り、JSのダイアログは出さない
- **狭いブリッジ。** `window.agsScreenHost`は、バンドルの起点のメインフレームだけに開いた`WebMessageListener`（`addJavascriptInterface`は使わない）。送るのは`{id, method, args}`、返すのは`{id, ok, result | error}`で、断る理由は10。ページの値（`lang`・`region`・画面のfacts・商品・プレースメント・画面）は、ページのJSより前に`window.agsScreenContext`に置く。新しい値は`{push: "update", context}`で送り、閉じた後に使い回すページには`{push: "reset"}`を送る。`purchase`は割り当てたOfferingの商品だけ、`openURL`は書いたホストのhttpsだけ、`action`は書いた動きと型の合う引数だけ、`track`は`screen_action`（`screen`・`action`と、短い文字のprops5つまでを同じ階層に入れる。`screen`と`action`の名前のpropsは断る）。件の`flow`の段階（`RemoteScreenFlowStep(next, offerBanner)`）では、`next(name)`が`name`に書いた段階へ進め（`RemoteScreenHostEffect.Next`）、`openOffer()`が元のペイウォールの帯からオファーを開き直す（`RemoteScreenHostEffect.OpenOffer`）。書いていない名前・SDKが決める結果（`close`・`purchased`・`restored`・`failed`・`expired`）・流れの無い1枚の件は`unknown_step`で断る
- **キャンペーンのOffering。** キャンペーンの`paywall.offering`があれば、その人の値段の段階の代わりにそのOfferingを売る。画面は`RemoteScreenPurchases(purchasing, entitlements)`を通して買う。アプリの`StorePurchasing`からOfferingを読み、`RemoteScreenProduct.of(PurchasePackage)`で画面の値にする
- **お試しの値段。** `intro_offer`にストアのお試しの値段が入る。`has_intro_offer`は、その人がまだ使える時（`PurchasePackage.introEligible`）だけtrue
- **プレースメントの名前でペイウォールを出す。** `Paywall(runtime, host, purchases, entitlements, …)`か`stack.paywall(runtime, host, entitlements, record)`が、プレースメントの名前からペイウォールを出す。`paywall.register("onboarding_end") { openApp() }`はキャンペーンが許した時に機能を呼ぶ。`paywall.recommend("onboarding_end")`（アプリから勧めるペイウォール）はキャンペーンの条件に従い、`PaywallOutcome`（`Entitled`・`Purchased`・`Restored`・`Closed`・`Skipped`）を返す。`paywall.open("settings")`（本人がタップして開くペイウォール）は何も出さずに終わらない。条件で何も選ばれない時は、そのプレースメントの件を条件なしで出し、それも無ければ閉じられる最小のペイウォールを出す。返すのは`PaywallOpenOutcome`（`Entitled`・`Purchased`・`Restored`・`Closed`・`Unavailable`）で、`Skipped`は無い。選んだ画面を時間のうちに出せない時も最小のペイウォールを出し、それも出せなければ`Unavailable`を返す。`open`が出す最小のペイウォールには、いつも×が付く。アプリの画面に`MinimalPaywallHost(paywall, appName)`を置いておく。無いと最小のペイウォールを出す場所が無く、`open`は1秒待って`Unavailable`を返す。`Closed`は、画面が1度出て、終わった事を表す。人が閉じた時のほか、別の人に替わった時と、流れの次の画面を出せなかった時も返す。ボタンが見えた時に`prepare("settings")`を呼ぶと、`open`が出す画面を先に作る。条件に当たらない人の分も作る。`recommend`の`Skipped`は、当たる件が無いか、画面を時間のうちに出せなかった事を表す。もう権利のある人にはペイウォールを出さずに進める。`presentationResult`は出さずに何が出るか（`PaywallPreview`）を返し、`reportClosed`はアプリのペイウォールの閉じ方を渡す
- **買うまで進めないペイウォール。** キャンペーンの`paywall.gate: "purchase"`は、購入・復元・権利が届くまで機能を呼ばない。×は`close_button`が許す時だけ出す（`always`・`never`・続きが出る時だけの`if_follow_up`）。×が無い時は戻るボタンでも閉じない。続きは元の上に開き、続きを閉じると元に戻る。ほかの所から権利が届いたらすぐ閉じる。決まりは`PaywallRules`で、共通の表`paywall/gate`に合わせる
- **流れ。** キャンペーンの`flow`（`ScreenFlow`）は段階の組。`next(name)`は`name`に書いた段階へ進め、モーダルの段階は下の段階の上に重なり、`back`で下に戻る。`close`・`purchased`・`restored`・`failed`・`expired`は流れに書いた通りに進む。段階ごとに`paywall_step_shown`を記録する。決まりは`ScreenFlowRules`で、共通の表`paywall/flow`に合わせる
- **オファーの期限。** オファーの段階は期限を開く（`OfferWindows`）。期限は端末で始めて端末に持つので通信できなくても動き、その後サーバーに送って読み直す。期限の中でオファーに合う購入をしたら、使ったと記録する。画面の`context`には`offer`（`RemoteScreenOffer`の`id`・`state`・`ends_at`）が入り、×を出さない時は`closable`が`false`になる。段階はオファーのストアのオファー（`PurchaseOption.PlayOffer`）を売る。期限が切れたら流れは`expired`で進む。決まりは`OfferWindowRules`で、共通の表`paywall/offer-window`に合わせる
- **通信できない時のペイウォール。** 組を取れない時は、`stack.paywall(…, bundled = …)`が同梱の`appgrowstack-campaigns.json`（署名した組と、sha256ごとのバンドルのHTML）を読む。何も読めない時は、`fallback_gate: "purchase"`のプレースメントが最小のペイウォールを出す（`Paywall.minimal`。`campaign-android`の`MinimalPaywallHost`）。中身はアプリの名前・プラン・復元・規約のリンク。プランには、ストアの名前（`PurchasePackage.displayName`）・値段と期間・今日払う額を出し、お試しの値段があれば最初の期間とその後の値段も出す。更新するプランがあれば、自動で更新される事と解約の場所も出す。`RevenueCatPurchasing`は`displayName`を渡さないので、プランの種類から作った名前（「年額プラン」）を出す。リンクは組の`legal`を使う。組を1度も取れていない時のために、アプリのリンクを起動の時に`Paywall.fallbackLegal`で渡す。指定しなければ閉じられない。買わなくても使えるアプリは、閉じられるプレースメントの名前を`Paywall.closableMinimalPlacements`に渡す。×と戻る操作で閉じられ、`recommend`は`Closed`を返し、機能は呼ばない
- **プランの値段。** `RemoteScreenProduct`は`pricePerDay`（`price_per_day`）と、自動で更新しないパスの`period = RemoteScreenProduct.PASS`と`passLength`（`pass_length`）を持つ。`RemoteScreenProduct.pricePerDay(micros, currencyCode, days)`がストアの値段を1日あたりの文字にする。値段の数（`priceAmountMicros`・`price_amount_micros`）と通貨（`currencyCode`・`currency_code`・ISO 4217）も渡す。画面は、年額の行に月額×12の額を出すのに使う。RevenueCatでは`storeProduct.price.amountMicros`と`storeProduct.price.currencyCode`
- **購入は1回に1つ。** 購入の途中に来た2回目の`purchase`は同じ答えを返し、何も記録しない。2回タップしても買うのは1回で、`paywall_purchase_result`も1つだけ。メッセージは1つずつ順に扱う
- **ホストの判断は純粋な関数。** `RemoteScreenHostMachine.step(input)`がメッセージ・時刻・ネイティブの閉じる操作から、返事・すること・計測・状態を返す。WebViewなしでブリッジを全部テストできる
- **速い。** 起動の後にWebViewを1つ温める。画面の外で読み込み、`ready`の後に出す。値段はページと並行して読む。`screen_shown`に`register`からの`prepare_ms`・`webview_ms`・`page_ms`・`bridge_ms`・`ready_ms`と`warm`が付く
- **画面ごとに持ち続ける。** `runtime.visible("home_trial", source)`（`runtime.hidden("home_trial")`まで）か、開くボタンを出す所に置いた`RemoteScreenVisible(host, "home_trial")`が、キャンペーンを下見し（記録せず数えない）、画面の外で読み込み、CSSのアニメーションを止めて持つ。WebViewを作るので`RemoteScreenHostView`が画面に要る。WebViewは画面の中身・言語・Offeringごとに3つまで持ち、出した後も捨てない。閉じるとページを止めて`reset`を送るので、次のタップでは読み直さずに出す。同じ画面を使う別のプレースメントも同じページを使う。factsや値段が変わったら、読み直さずに`update`で送る。見えている物、次に多く出した物を残す。メモリーが足りない時・設定が変わった時・新しい組で中身が変わった時に捨てる。出すまで何も記録しない。出した時の`screen_shown`は`prepared: true`を持ち、`ready_ms`は`register`から出すまでを数える。画面の外にある間もWebViewのレンダラーの優先度は既定のまま（見えなくても下げない）にし、SDKは`onPause`も`pauseTimers`も呼ばないので、持っているページは動き続ける
- **タップの後に待たない。** タップするとすぐにシートを出す。シートが動き始めてから300msで`ready`にならないページは閉じて、アプリのペイウォールを出す（`skipped`）。そのページは次のタップのために持ち続ける。`Paywall`が開く画面は3秒まで待つ
- **タップから測る。** `register(…, tappedAt = TimeSource.Monotonic.markNow())`は、利用者がタップした時に取った`TimeMark`を受ける。渡さない時は、最長3秒まで画面を用意してから出す。キャンペーンが答えた`register`ごとに`campaign_presented`を1つ送る。中身は画面・`render`（`prepared`・`opened`・`fallback`）・`miss`（持っている画面を使えなかった理由。`none`・`key_mismatch`・`evicted`・`stale_set`・`failed`・`not_prepared`）・fallbackの時の`fallback_reason`（`not_ready`・`failed`・`no_presenter`）と、タップから`register`・判定・画面の用意・シートが動き始めた時・出しきった時までのミリ秒、factsを読むのにかかった時間。`RemoteScreenHostView`が`sheetStarted`・`awaitReady`・`sheetUp`を呼ぶ。自分のビューを使う時も同じ物を呼ぶ
- **ネイティブの枠。** ペイウォールと全画面はページの上にネイティブの×を重ねる。×の位置は画面の`close`で決める（`start`は左から右の言語で左上・右から左の言語で右上、`end`はその逆、無い時は右上）。シートは`ModalBottomSheet`。戻るで閉じる。`presentation: "sheet"`のペイウォールと全画面は、開ききった`ModalBottomSheet`に×を付けて出す。safe areaはCSSの変数（`--ags-safe-area-inset-top`ほか）、文字の大きさはWebViewのtext zoom、ダークモードは`prefers-color-scheme`で渡す
- **1人ずつに合わせて組む中身。** 組の画面に`surface`があれば、中身をAIのタスクから受け取る。SDKはページを作る時に、タスクの名前・言語・`send`に書いたfactsの値・`private`に書いたfactsの名前だけを送る。名前を送るのは値が文字列の時だけで、数・真偽・空・空白だけの値は名前も送らない。届いた分は、中身を読まずに`{push: "surface", state, operations}`でページへ渡す。最初に持っている分は`window.agsScreenContext.surface`に入れる。完成した中身は端末に取っておき、画面・タスク・言語・送った値・privateの名前が同じ間は使い回す。取っておくのは新しい20個までで、人が変わったら全部消す。保存先は`context.aiSurfaceStorage()`で、Androidの自動バックアップに入らないディレクトリ。人は`stack.adopt(…)`に渡した`person_id`で見分けるので、最初の画面より前に呼ぶ。同じ人でトークンだけが変わった時は、そのまま使う。頼む時は、その時のトークンを付ける。同じ中身を同時に2回頼まず、使っている最後の画面が閉じたら読むのをやめ、20秒で`failed`にする。1行が256KBを超える答え・全体が1MBを超える答え・UTF-8の形式が正しくない答えも`failed`にする。人のidやトークンが無い時・断られた時・通信できない時も`failed`にする。その時はページがバンドルの中身を出し、アプリには誤りを返さない。持っているページは、送る値・言語・人のどれかが変わったら作り直す。`runtime.prepareSurface("home_week_review")`は前もって中身を用意し、用意できたら`true`を返す。ページの`report()`は、出ている中身に`bad`の評価を送る。使うには、`stack.aiSurfaces(userToken, storage)`を`stack.remoteScreenHost(…)`の`aiSurfaces`に渡す。自分の`AiSurfaceSource`を使うなら`RemoteScreenHost(aiSurfaces = AiSurfaces(source, storage))`に渡す
- **factsが変わった時。** `surface` を持つカードが出ている間に、画面が読むfactsが変わると、中身を組み直す。新しい中身が用意できるまで前のカードを出しておき、できたら替える。新しい値で出す物が無ければカードを消す。本人が閉じたカードは閉じたままにする。替えても、出した回数は最初の1回だけ数える。本人が閉じたら `campaign_dismissed` を記録し、`after_dismiss_days` の日数を数え始める
- **出す場所が消えた時。** タブを替えると`RemoteScreenSlot`はcompositionから外れる。`surface`のあるカードは取っておき、場所が戻ると答えた所まで同じ形で出す。言語が変わっていれば組み直す。表示の回数には数えない。人が替わったら捨てる。戻った時は、最初から前と同じ`facts`を渡す。違う値を渡すと組み直す
- **答えている間。** 画面は質問を出し、選ばれた選択肢に合わせて次の中身を組める。最初の答えから、最後の答えの30分後までは、factsが変わってもカードを組み直さない
- **設定の変更。** ホストに `applies` と `onApply` を渡すと、本人がボタンをタップした時に、画面から設定を変えられる。使えるのは、ここに書いた名前と引数だけ。保存できた時だけ `DONE` を返す。`apply.before` には、画面が「今の値」として見せた値が入る。今の値と違う時は `REFUSED` を返す。元に戻す操作は、値を入れ替えたもう1回の `apply` として届く。アプリの処理は1回のタップにつき1回だけ呼び、カードが閉じても途中で止めない。`onApply` はメインスレッドで動き、例外は `FAILED` になる。用意しただけで画面に出ていないページからは変えられない

  ```kotlin
  applies = mapOf("set_week_times" to RemoteScreenAppAction(mapOf("habit" to RemoteScreenActionArg(STRING, true), "times" to RemoteScreenActionArg(INT, true)))),
  onApply = { apply -> habits.setWeekTimes(apply.args, expecting = apply.before) },
  ```
- **人が替わった時。** サインアウトの時は`stack.forgetPerson()`、別の人がサインインした時は`stack.adopt(…)`を呼ぶ。`forgetPerson()`は人のidだけを外し、価格・初回起動の日時・割り当ては残す。SDKはすぐに、取っておいた中身を消し、読んでいる途中の答えを止める。`surface`のある画面は、持っているページを捨て、開いていれば閉じる（結果は`CLOSED`で、閉じた回数には数えない）。`surface`のあるカードは作り直し、人がいない間はバンドルの中身を出す。factsは、次の中身を頼む前に読み直す。`surface`の無い画面は変えない。同じ人をもう一度`adopt`しても何もしない。どちらも、先にセッションを切り替えてから呼ぶ。`adopt`を先に呼ぶと、`userToken`がまだ前の人のトークンを返し、次の人の中身をそのトークンで頼むことがある。自分の`AiSurfaceSource`を使う時は、`person()`が変わった後に`host.personChanged()`を呼ぶ
- **測るが送らない。** `screen_shown`・`screen_action`・`screen_closed`・`screen_failed`と、ペイウォールの`paywall_shown`・`paywall_purchase_tapped`・`paywall_purchase_result`（`sheet_s`付き）・`paywall_closed`はアプリの`record`に渡す。欄はSwiftのSDKと同じ。`paywall_shown.nth`は`RemoteScreenHost(paywallCount = …)`から取る。起動をまたいで数えるならインストールの回数を渡す。SDKは自分では送らない
- **決まりは純粋。** `campaign-core`はKotlin/JVMなので、ブリッジとfallbackの決まりをheadlessのテストで回せる

## はじめに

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

AppGrowStackの接続で、プレースメントの名前からペイウォールを出す形。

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

1人ずつに合わせて組む中身を、画面の前に用意する形。

```kotlin
session.person?.let { stack.adopt(AppGrowStackIdentity(it.personId, it.merged, it.mergedFrom)) }
val aiSurfaces = stack.aiSurfaces(userToken = { session.userToken() }, storage = applicationContext.aiSurfaceStorage())
val host = stack.remoteScreenHost(purchasing, filesDir, record, entitlements, aiSurfaces = aiSurfaces)
val runtime = stack.campaignRuntime(campaigns, host, record)
runtime.facts.provideCached("streak") { CampaignValue.of(habits.streak()) }

scope.launch { runtime.prepareSurface("home_week_review") }
```

サインアウトと人の切り替え。先にセッションを切り替えてから、stackに伝える。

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

ボタンが見えている間、画面を持つ形。

```kotlin
TrialPanel(onClick = { open("home_trial") })
RemoteScreenVisible(host, "home_trial", source = "home")
```

## API

主な型。

| 型 | 役割 |
|---|---|
| `CampaignRuntime` | プレースメントの画面を決め、持ち、出して、終わり方を返す |
| `CampaignFacts`・`CampaignPricing` | キャンペーンと画面が読む値と、その人の値段の段階 |
| `CampaignScreenPresenting`・`RemoteScreenHost` | `CampaignRuntime`のために画面を出す物と、バンドルを出す実装 |
| `RemoteScreenRequest` | 出す画面1つ。バンドル・プレースメント・キャンペーン・Offering・facts |
| `RemoteScreenHostView`・`RemoteScreenSlot`・`RemoteScreenVisible`・`RemoteScreenWebViews`（`campaign-android`） | ComposeのビューとWebView |
| `RemoteScreenHostMachine`・`RemoteScreenHostRules` | WebViewなしのブリッジとホストの決まり |
| `RemoteScreenBundleFetching`・`RemoteScreenBundles` | sha256で取って端末に持つバンドル |
| `AiSurfaces`・`AiSurfaceSource`・`AiSurfaceStorage`・`AiSurfaceStreamReader` | 1人ずつに合わせて組む中身。1回だけ頼み、端末に取っておき、届いた順に読む |
| `RemoteScreenPurchases` | アプリの`StorePurchasing`を通して買う・戻し、画面の値を作る |
| `Paywall`・`PaywallRules`・`PaywallOutcome`・`PaywallPreview`・`MinimalPaywallModel` | プレースメントの名前で出すペイウォールと、その決まりと答え |
| `ScreenFlow`・`ScreenFlowRules` | キャンペーンの`flow`の段階 |
| `OfferWindows`・`OfferWindowRules`・`OfferWindowServer` | 端末に持ってサーバーに送る、オファーの期限 |
| `RemoteScreenEvent`・`CampaignPlacementResult` | アプリの計測に渡す記録と、プレースメントの終わり方 |
| `campaign-testing` | `FakeAiSurfaceSource`・`FakeCampaignScreens`・`FakeRemoteScreenBundleFetcher`・`FakeRemoteScreenPurchasing`・`FakeRemoteScreenSurface`・`RecordingRemoteScreenSink` |
