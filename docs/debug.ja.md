# デバッグのメニュー

開発者とテスターが、Premiumの上書き・件を出す・オンボーディングのやり直し・時計を進める・SDKの状態の確認を、アプリごとに作らずに使えるようにする。

[English](debug.md)

## できること

- **出す相手はビルドとサーバーのマークで決める。** `DebugVisibility.of(reason, marks)` は共通の判定の表 `debug/visibility` に従う。開発のビルドは全部。テストの配布（`play_test`）は読む項目と、サーバーが `internal_owner`・`internal_tester` のマークを付けた人にだけ上書きの項目。ストアのビルド（`play_store`・`sideloaded`）はマークのある人だけが開け、上書きは出さない
- **上書きを出さない所では、保存した上書きを読まない。** 上書きは端末に残るが、テストの配布から更新した後もストアのビルドでは読まない
- **時計は1つ。** `stack.clock` は `AppGrowStackClock`。メニューで時計を進めると、`stack.clock` を読むSDKの機能（件の日数・オファーの期間・権利の期限）が全部進む。イベントの時刻は本当の時刻のままで、差は `context.debug.clock_offset_s` に入る。共通の判定の表 `debug/clock` に従う
- **上書き中も計測を止めない。** 上書きが有効な間に送るイベントは、封筒に `context.debug`（`overrides`・`clock_offset_s`）を付け、別のバッチで送る。サーバーはその人を数から外せる
- **模擬の購入。** `debug.purchase.simulate` を入れている間、`EntitlementResolver.purchase` と `restore` はストアを呼ばずに「成功・取り消し・保留・失敗」（復元は「戻す物あり・無し・失敗」）を聞く。成功ならその商品のPremiumに上書きする。ストアにもサーバーにも何も届かない
- **シナリオは開発のビルドで動き、指定すればテストの配布でも動く。** `DebugScenarioBuilds.DEVELOPMENT_AND_TEST`を付けたシナリオは、テストの配布でもマークのある人のメニューに出る。ストアのビルドでは出ないし動かない。起動のextra・引数・環境の値・`isolate()`が働くのは開発のビルドだけ。シナリオは時計の固定・権利の上書き・模擬の購入・計測を止めるを選べる。メニュー、起動のextra `appgrowstack_scenario`、引数 `-AppGrowStackScenario` と環境の値 `APPGROWSTACK_SCENARIO` から起こす
- **変えている物はメニューの一番上に出す。** メニューの最初の行に今変えている物を出す（`DebugMenu.summary()`・`isChanged`）。アプリの画面の上には何も出さない

## はじめ方

```kotlin
val debugStorage = FileDebugStorage(filesDir)
val stack = AppGrowStack(
    publicKey = BuildConfig.APPGROWSTACK_KEY,
    signingKeys = signingKeys,
    server = debugServer(debugStorage, environment.reason),
    installId = installId,
    app = app,
    storage = FileAppGrowStackStorage(filesDir),
)

lateinit var purchases: AppGrowStackPurchases
lateinit var analytics: AnalyticsClient
lateinit var paywall: Paywall
val debug = stack.debugMenu(
    storage = debugStorage,
    resets = listOf(
        DebugReset(DebugReset.ONBOARDING, "Onboarding") { onboarding.reset() },
        DebugReset("records", "Records") { records.eraseAll() },
    ),
    scenarios = listOf(
        DebugScenario("offer_step", "Offer step") { context -> Scenarios.offerStep(context) },
        DebugScenario("last_minute", "One minute before the end", DebugScenarioBuilds.DEVELOPMENT_AND_TEST) { Trials.lastMinute() },
    ),
    webDomain = "example.app",
    entitlements = { purchases.entitlements },
    catalog = { catalog },
    campaignEngine = { campaigns },
    paywall = { paywall },
    analytics = { analytics },
)
purchases = stack.purchases(
    purchasing = Purchasing.playBilling(context) { foreground.activity },
    store = FileEntitlementStore(filesDir),
    catalog = { catalog },
    overriding = debug.entitlementOverriding,
    simulating = debug.purchaseSimulating(),
)
analytics = debug.tracking(
    AnalyticsBatchSink(app = "example", endpoint = endpoint, directory = filesDir, context = { envelope }, debug = debug::envelopeDebug),
)

appScope.launch { debug.launch(AppGrowStackDebugLaunch.extras(intent.extras.toMap())) }

setContent {
    DebugMenuHost(debug) { App() }
}

Text(appVersion, modifier = Modifier.debugMenuTrigger(debug))

override fun onNewIntent(intent: Intent) {
    if (intent.data?.let { debug.handle(it.toString()) } == true) return
}
```

## 出す相手

| ビルド | マーク無し | マーク有り |
|---|---|---|
| 開発（`debuggable`・`debug_build`・`simulator`・`xcode`・`development_signed`） | 全部。振る・7回タップ・リンク・起動で開く | 全部 |
| テストの配布（`play_test`・`testflight`） | 読む項目。振る・7回タップ・リンクを入れて開く | 読む項目と上書きの項目 |
| ストア（`play_store`・`app_store`・`sideloaded`） | 何も出さず、開かない | 読む項目。7回タップ・リンクを入れて開く |

メニューを開くと、グループと権利を読み直す。リンク `https://<web_domain>/app/debug` は、開くかを決める前にグループを読み直す。

## 項目

メニューはiOSの設定アプリと同じ作りにした。1項目1行で、左に色の付いたアイコン、右に今の値を出す。一番上の行に今変えている物を出し（「テスト用に変更中: Premium・日付 +3日」か「変更なし」）、アプリの画面の上には何も出さない。並びは使う頻度の順で、idと並びはSwiftとKotlinで同じ（`DebugItems`・`DebugSection`）。

アプリに無い物の項目は出さない。購入・実験・キャンペーン・オファー・行動の記録は、それぞれ自分の項目を持つ。`debugMenu(...)`に渡した物で決まる。機能の名前は`DebugFeature`にある。

| 区切り | id | 出る文言（日本語・英語） | 組 | 中身 |
|---|---|---|---|---|
| よく使う | `debug.entitlement.override` | 課金の状態・Subscription status | 上書き | 変えない・Premium・無料・期限切れとプラン |
|  | `debug.reset.onboarding` | オンボーディングをやり直す・Redo onboarding | 上書き | アプリがオンボーディングの消す項目を登録した時だけ。`first_launch`と`campaign.counts`も消す |
|  | `debug.clock.offset` | アプリの日付を進める・Move the app's date | 上書き | +1時間・+1日・+7日・+30日・日時を選ぶ・今日に戻す |
|  | `debug.purchase.simulate` | お金を払わずに購入を試す・Test purchases without paying | 上書き | 購入と復元はストアを呼ばずに結果を聞く |
|  | `debug.experiment.pin` | A/Bテストの案を選ぶ・Choose A/B test variants | 上書き | 実験ごとに案を1つ選ぶ |
|  | `debug.reset.overrides` | テスト用の変更を全部戻す・Undo all test changes | 上書き | メニューで変えた物を全部消す |
| 条件を無視して画面を出す | `debug.present.placement` | 場面を選んで出す・Show by placement | 上書き | 条件と上限を無視して、その場所で選ばれる件を出す |
|  | `debug.present.screen` | 画面を選んで出す・Show a screen | 上書き | 選んだ場所の値で画面を出す |
|  | `debug.present.campaign` | キャンペーンを選んで出す・Show a campaign | 上書き | 件、または流れの1段階を出す |
|  | `debug.present.link` | リンクを入れて開く・Open from a link | 上書き | `/app/preview/`のリンクを開く |
| 消す | `debug.reset.<id>` | <title>を消す・Erase <title> | 上書き | アプリの消す項目（titleは名詞で書く） |
|  | `debug.offers.clear` | オファーを全部やり直す・Reset all offers | 上書き | オファーの期間とオファーの件の回数を消す |
|  | `debug.reset.campaign.counts` | 画面を出した回数を消す・Erase screen show counts | 上書き |  |
|  | `debug.reset.first_launch` | 初めて開いた日を消す・Erase the first open date | 上書き |  |
|  | `debug.reset.campaign.sides` | A/Bテストの振り分けを消す・Erase A/B test groups | 上書き | holdoutの側と実験の割り当て |
|  | `debug.reset.offers` | オファーの残り期間を消す・Erase offer timers | 上書き |  |
|  | `debug.reset.entitlement.cache` | 保存した購入の確認を消す・Erase the saved purchase check | 上書き | 権利のキャッシュと送っていない取引 |
|  | `debug.reset.campaign.set` | サーバーから読んだ設定を消す・Erase settings from the server | 上書き | 手元の組とバンドル |
|  | `debug.reset.everything` | 全部消して最初から・Erase everything and start over | 上書き | 全部消し、install idを作り直してアプリを閉じる |
| この端末 | `debug.internal_device` | この端末を集計から外す・Leave this device out of analytics | 読む |  |
|  | `debug.export` | 今の状態をまとめてコピー・Copy the current state | 読む | 板・変更・直近20回の跡・直近50件のイベントを1つのJSON（`DebugExport`）にする |
| 中身を見る | `debug.board.entitlement` | 課金の状態の詳細・Subscription details | 読む | 権利の全部の項目・ストアだけの答え・遠隔の付与 |
|  | `debug.board.traces` | 画面を出した・出さなかった理由・Why a screen showed or not | 読む | 直近20回の判定の跡 |
|  | `debug.board.explain` | 今どの画面が出るか・Which screen would show now | 読む | 出さず記録もせずに判定だけ回す |
|  | `debug.board.events` | 送ったイベント・Sent events | 読む | 直近50件のイベント |
|  | `debug.board.campaigns` | キャンペーンの一覧・Campaigns | 読む |  |
|  | `debug.board.offers` | オファーの残り期間・Offer timers | 読む |  |
|  | `debug.board.set` | サーバーから読んだ設定・Settings from the server | 読む | 組のバージョン・読み方・時刻・ETag |
|  | `debug.board.sessions` | 操作の録画の状態・Session recording | 読む | 行動の記録を入れた時だけ |
|  | `debug.board.state` | アプリと端末の情報・App and device | 読む | ビルド・SDKのバージョン・id・マーク・グループ・時計の差・サーバー |
| 開発用 | `debug.source` | 接続先のサーバー・Server | 開発だけ | 本番・ステージング・手元。切り替えるとアプリを閉じる |
|  | `debug.scenario.<id>` | （シナリオのtitle）・(the scenario's title) | 開発だけ。`DEVELOPMENT_AND_TEST`なら上書き | アプリのシナリオ |

## API

| 型 | 中身 |
|---|---|
| `DebugMenu` | メニューの状態。`items`・`visibility`・`overrides`・`effective`・`isOpen`・`open(via)`・`handle(url)`・`launch(request)`・`overrideEntitlement`・`simulatePurchases`・`moveClock`・`pinExperiment`・`switchSource`・`reset(id)`・`resetEverything`・`clearOffers`・`applyScenario`・`present*`・`export()`・`summary()`・`isChanged`・`context` |
| `DebugVisibility`・`DebugBuildKind`・`DebugGroup`・`DebugOpening` | 誰にどの組を出し、どう開くか（`debug/visibility`） |
| `DebugClock`・`DebugClockOp` | 差を足す・決める・戻す（`debug/clock`） |
| `DebugItems`・`DebugFeature` | 項目のidと並びと、項目が要る機能 |
| `DebugReset`・`DebugScenario`・`DebugScenarioBuilds`・`DebugScenarioContext` | アプリが登録する物 |
| `DebugOverrides`・`DebugStorage`・`FileDebugStorage`・`MemoryDebugStorage` | 保存した上書き |
| `DebugCampaigns`・`DebugOffers`・`DebugSessions`・`DebugInternalDevice` | メニューが読む約束。ペイウォールや件の実行の層が `DebugCampaigns` を持つ |
| `DebugExport`・`DebugSnapshot` | 書き出すJSON |
| `DebugMenuHost`・`Modifier.debugMenuTrigger`・`DebugMenuScreen` | Composeのメニュー・7回タップ（`debug-compose`） |
| `AppGrowStack.debugMenu`・`entitlementOverriding`・`purchaseSimulating`・`envelopeDebug`・`tracking`・`debugServer`・`AppGrowStackDebugLaunch`・`CampaignEngineDebugging` | AppGrowStackへのつなぎ（`debug-appgrowstack`） |
| `PaywallDebugging`・`OfferWindowsDebugging` | メニューに出すペイウォールとオファーの期限。キャンペーンの判定・流れの段階・判定の跡・今の値で出るか・段階や画面を出す操作と、メニューの時計で読む期限（`debugMenu(paywall = …)`） |
