# デバッグのメニュー

開発者とテスターが、Premiumの上書き・件を出す・オンボーディングのやり直し・時計を進める・SDKの状態の確認を、アプリごとに作らずに使えるようにする。

[English](debug.md)

## できること

- **出す相手はビルドとサーバーのマークで決める。** `DebugVisibility.of(reason, marks)` は共通の判定の表 `debug/visibility` に従う。開発のビルドは全部。テストの配布（`play_test`）は読む項目と、サーバーが `internal_owner`・`internal_tester` のマークを付けた人にだけ上書きの項目。ストアのビルド（`play_store`・`sideloaded`）はマークのある人だけが開け、上書きは出さない
- **上書きを出さない所では、保存した上書きを読まない。** 上書きは端末に残るが、テストの配布から更新した後もストアのビルドでは読まない
- **時計は1つ。** `stack.clock` は `AppGrowStackClock`。メニューで時計を進めると、`stack.clock` を読むSDKの機能（件の日数・オファーの期間・権利の期限）が全部進む。イベントの時刻は本当の時刻のままで、差は `context.debug.clock_offset_s` に入る。共通の判定の表 `debug/clock` に従う
- **上書き中も計測を止めない。** 上書きが有効な間に送るイベントは、封筒に `context.debug`（`overrides`・`clock_offset_s`）を付け、別のバッチで送る。サーバーはその人を数から外せる
- **模擬の購入。** `debug.purchase.simulate` を入れている間、`EntitlementResolver.purchase` と `restore` はストアを呼ばずに「成功・取り消し・保留・失敗」（復元は「戻す物あり・無し・失敗」）を聞く。成功ならその商品のPremiumに上書きする。ストアにもサーバーにも何も届かない
- **シナリオは開発のビルドだけで動く。** シナリオは時計の固定・権利の上書き・模擬の購入・計測を止める・帯を消すを選べる。メニュー、起動のextra `appgrowstack_scenario`、引数 `-AppGrowStackScenario` と環境の値 `APPGROWSTACK_SCENARIO` から起こす
- **上書き中の帯。** 上書きが1つでも有効な間、`DebugMenuHost` は画面の上に細い帯を出す。タップでメニューを開く

## はじめ方

```kotlin
val debugStorage = FileDebugStorage(filesDir)
val stack = AppGrowStack(
    publicKey = BuildConfig.APPGROWSTACK_KEY,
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
| テストの配布（`play_test`・`testflight`） | 読む項目。振る・7回タップ・リンクで開く | 読む項目と上書きの項目 |
| ストア（`play_store`・`app_store`・`sideloaded`） | 何も出さず、開かない | 読む項目。7回タップ・リンクで開く |

メニューを開くと、グループと権利を読み直す。リンク `https://<web_domain>/app/debug` は、開くかを決める前にグループを読み直す。

## 項目

idと並びはSwiftのSDKと同じ。

| id | 組 | 中身 |
|---|---|---|
| `debug.reset.onboarding` | 読む・上書き | オンボーディングをやり直す（アプリが `DebugReset.ONBOARDING` を登録した時だけ） |
| `debug.board.state` | 読む | ビルド・環境の理由・SDKのバージョン・install id・person id・端末のハッシュ・マーク・グループ・値段の段階・時計の差・取得先 |
| `debug.board.entitlement` | 読む | `Entitlement` の全部の項目・キャッシュの時刻・ストアだけの答え・遠隔の付与 |
| `debug.board.set` | 読む | 組のバージョン・読み方・時刻・ETag・公開先 |
| `debug.board.campaigns` | 読む | 件のid・種類・状態・`paywall` |
| `debug.board.traces` | 読む | 直近の判定の跡 |
| `debug.board.explain` | 読む | 出さず記録もせずに判定だけ回す |
| `debug.board.events` | 読む | 直近50件のイベント。`context.debug` の付いた物にマーク |
| `debug.board.sessions` | 読む | セッションの状態（行動の記録を入れた時だけ） |
| `debug.board.offers` | 読む | オファーの期間 |
| `debug.export` | 読む | 1つのJSON（`DebugExport`）をコピーする |
| `debug.internal_device` | 読む | この端末を集計から外す |
| `debug.entitlement.override` | 上書き | 実際のまま・Premium・無料・期限切れと商品 |
| `debug.purchase.simulate` | 上書き | ストアを通さずに買う・戻す |
| `debug.present.placement` | 上書き | 条件を飛ばしてプレースメントが選ぶ件を出す |
| `debug.present.campaign` | 上書き | 件を出す |
| `debug.present.screen` | 上書き | 画面を出す |
| `debug.present.link` | 上書き | `/app/preview/` のリンクを開く |
| `debug.reset.<id>` | 上書き | アプリの消す項目、続けて `campaign.counts`・`campaign.sides`・`campaign.set`・`entitlement.cache`・`offers`・`first_launch`・`overrides` |
| `debug.reset.everything` | 上書き | 全部を消し、installを作り直してアプリを閉じる |
| `debug.clock.offset` | 上書き | 1時間・1日・7日・30日を足す・日時を選ぶ・戻す |
| `debug.experiment.pin` | 上書き | 実験ごとに案を固定する |
| `debug.offers.clear` | 上書き | オファーの期間を消す |
| `debug.source` | 開発だけ | 本番・staging・手元 |
| `debug.scenario.<id>` | 開発だけ | アプリのシナリオ |

## API

| 型 | 中身 |
|---|---|
| `DebugMenu` | メニューの状態。`items`・`visibility`・`overrides`・`effective`・`isOpen`・`open(via)`・`handle(url)`・`launch(request)`・`overrideEntitlement`・`simulatePurchases`・`moveClock`・`pinExperiment`・`switchSource`・`reset(id)`・`resetEverything`・`clearOffers`・`applyScenario`・`present*`・`export()`・`banner()`・`context` |
| `DebugVisibility`・`DebugBuildKind`・`DebugGroup`・`DebugOpening` | 誰にどの組を出し、どう開くか（`debug/visibility`） |
| `DebugClock`・`DebugClockOp` | 差を足す・決める・戻す（`debug/clock`） |
| `DebugItems` | 項目のidと並び |
| `DebugReset`・`DebugScenario`・`DebugScenarioContext` | アプリが登録する物 |
| `DebugOverrides`・`DebugStorage`・`FileDebugStorage`・`MemoryDebugStorage` | 保存した上書き |
| `DebugCampaigns`・`DebugOffers`・`DebugSessions`・`DebugInternalDevice` | メニューが読む約束。ペイウォールや件の実行の層が `DebugCampaigns` を持つ |
| `DebugExport`・`DebugSnapshot` | 書き出すJSON |
| `DebugMenuHost`・`Modifier.debugMenuTrigger`・`DebugMenuScreen` | Composeのメニュー・帯・7回タップ（`debug-compose`） |
| `AppGrowStack.debugMenu`・`entitlementOverriding`・`purchaseSimulating`・`envelopeDebug`・`tracking`・`debugServer`・`AppGrowStackDebugLaunch`・`CampaignEngineDebugging` | AppGrowStackへのつなぎ（`debug-appgrowstack`） |
| `PaywallDebugging`・`OfferWindowsDebugging` | メニューに出すペイウォールとオファーの期限。キャンペーンの判定・流れの段階・判定の跡・今の値で出るか・段階や画面を出す操作と、メニューの時計で読む期限（`debugMenu(paywall = …)`） |
