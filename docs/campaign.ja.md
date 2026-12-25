# Campaign

Androidのアプリを再提出せずに、合う人に合う物をアプリの中で出す。出すかどうかは端末が決める。

[English](campaign.md)

キャンペーンには、アプリ自身の画面（プレースメント）の名前・そこに渡す値・きっかけの出来事・相手の条件・回数・比べるために出さない人（holdout）を書きます。
[Swiftのキャンペーン](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/campaign.ja.md) のKotlinの側です。どちらも同じ組を読み、同じ判定の表を通るので、同じ人はiOSでもAndroidでも同じ物を見て、holdoutの側も同じになります。

## 機能

- **出すのはアプリの画面だけ。** 出せるのはアプリが登録したプレースメントだけです。SDKは見た目を持ちません。`screen`のキャンペーンはバンドルを名指すだけで、出すのは`campaign-android`です
- **理由付きの純粋な判定。** `CampaignRules.decide` は時計・保存先・通信を読まず、出すキャンペーンか、キャンペーンごとの出さない理由を返します。順番は、古い組・使えない・期間外・きっかけ無し・回数・端末の条件・サーバーの条件・holdout・優先・文と画像です。全画面が出ていて待った後は、`CampaignRules.recheck` が組と回数を読み直します
- **バージョンはcoreが決める。** キャンペーンに書くのは、ビルドが持つべき中身（`requires` の機能のキー）で、バージョンの範囲は書きません。coreがOSごとにキャンペーンの `app_version` に解決します: `{ "min": "3.3.0", "exclude": ["4.0.0"] }`（持っている一番小さいバージョンと、持っていないバージョン）。端末は自分のバージョンがその範囲に入るかだけを見ます。範囲の無いOSと、読めないバージョンには出しません（結果は `inactive:app_version`）
- **出来事は型のまま。** 値は型を落としません（`CampaignValue`）。`3` と `3.0` は同じ数で、文字列の `"3"` は別の物です。比べると `type_mismatch` を記録します
- **サーバーの値は最後に聞く。** 端末の条件が全部通った後にだけ、アプリのサーバーに聞きます
- **どのキャンペーンにもholdout。** キャンペーンは`layer`と、そのレイヤーの中の出さない範囲`holdout`（`[from, to)`か`null`）を持ちます。位置は`floor(hash32("<project>:<割り当てのid>:<layer>:layer") × 1000 / 2³²)`で、実験と同じ位置です。範囲に入れば出さない側で、SwiftのSDKと同じ側になります。どちらの側も `campaign_eligible` を記録するので、2つの集まりを比べられます。記録にはその側を選んだ確率（`propensity`）と組のversion（`policy_version`）が付きます。組のpolicyの`global_holdout`が`true`のとき、人のidで数えたレイヤー`global`の位置が`[0, 50)`の人にはどのキャンペーンも出さず（結果は`global_holdout`）、`campaign_eligible`も記録しません。自分の端末は入りません
- **設定の値を使う。** `show.values`の文・文字列・整数・真偽の欄に`{ "param": "<key>" }`を書けます。エンジンに`params = config.campaignParams()`（`campaign-appgrowstack`）を渡すと、値は設定から決まるので、設定の実験でキャンペーンを変えられます。パラメーターに値が無いとき、文の欄は`text_key`の文を使います。キャンペーンを出した時に、使ったパラメーターごとに`experiment_exposed`（surface `screen`）を送ります。キャンペーンは自分の案を持たず、`campaign_eligible`は側だけを持ちます
- **遠隔の画面のプレースメント。** 型が`screen`のキャンペーンは、書いたプレースメントに1つの`screen`で答えます。組の`screens`の画面のidか、設定からidを取る`{ "param": "paywall.screen" }`を書きます。[画面](screens.ja.md)の`CampaignRuntime`が`engine.decideScreen(placement)`で決めて出します
- **出来事の後の画面。** `placements`が`["on_event"]`の`screen`のキャンペーンは`triggers`を持ち、きっかけの出来事が届いたら`review_ask`・`survey`のキャンペーンと同じ判定で選ばれます（出すのは優先の一番高い1件だけ）。`delay_seconds`（0〜30）だけ待った後、エンジンがその画面を`presentScreen`に渡します。`presentScreen`は`CampaignRuntime`が設定します。待つ間に`screen_viewed`の`screen`が変わるか、アプリが裏に回ったら出さず、`campaign_skipped`（`moved_on`）を記録します。パラメーターから取った画面のidが組の画面に無い時は`screen_missing`です
- **端末で数える。** きっかけの`count`（`eq`・`gte`・`lte`の1つと、1〜90の`within_days`）と、条件の`event_count`・`days_since_event`は、エンジンが出来事と`where`ごとに保存する数を読みます（日は端末の時間帯の日付で90日分）。判定する出来事は先に数えます。数え始めが遅くて答えられない数は判定せず、そのキャンペーンを`count_not_ready`で飛ばし、`campaign_skipped(count_not_ready)`をキャンペーンごとに1回だけ記録します。`campaign`で始まる出来事は数えません
- **訪問。** プロセスのライフサイクル（`ON_START`と`ON_STOP`）から`engine.enterForeground()`と`engine.enterBackground()`を呼びます。起動の時と、30分以上裏にあった後に戻った時に、エンジンが`session_started`（`cold`・`session_number`・`minutes_since_last`）を記録して判定します。アプリが`observe`に渡した`session_started`は使いません
- **ポップアップの間隔。** 組の`policy.min_minutes_between`（既定は10）の分だけ、ポップアップを続けて出しません。これと`max_per_session`・`max_per_day`が止めるのはSDKが開く物だけです。出来事のキャンペーンと、断った後に開く出す場所（`after_decline`・`after_abandon`・`after_fail`・`after_survey`・`on_event`）です。本人が開いた全画面・シート・真ん中の1枚・ペイウォールも間隔の数え始めにしますが、断ったペイウォールそのものは数えません。この3つが、まだ出していないキャンペーンを止め、端末で分かる条件に合っていれば、`campaign_skipped`（`limited_max_per_session`・`limited_max_per_day`・`limited_min_minutes_between`）をキャンペーンごとに1回だけ記録します。サーバーの値が要るキャンペーンでは記録しません
- **群れ。** 条件に`{ "segment": "<id>", "not": true }`を書け、`segments`で渡したidと比べます。取った組も保存した組も、署名が`CampaignSetFetching`の`signingKeys`と合わなければ使いません（`bad_signature`）
- **出さない側に倒れる。** 手元に組があれば、次の組を取得する間もすぐに判定します。通信できないときも手元の組を `cache_hours` まで使います。使える組が無いとき、出す場所は起動の最初の取得を1秒まで待ち、間に合わなければ何も出しません。イベントは最初の取得が終わってから判定します。読めない組が届いたら前の組を使います。知らないプレースメント・動き・値・演算子・紹介先や型のずれは、そのキャンペーンだけを飛ばして `campaign_rejected` を1回記録します
- **単体で動く。** `BundledCampaignSetFetcher` がアプリに同梱した組を読みます。ほかから取るときは、`CampaignSetFetching` を満たす別の物に差し替えます
- **中身はAndroidに依存しない。** `campaign-core` はKotlin/JVM（coroutinesとkotlinx.serialization）なので、headlessのテストからJVMで動かせます。テスト用の物は `campaign-testing` にあります

## はじめに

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

起動したときと前面に戻ったときに組を読み直し、アプリの計測が送っている出来事を渡し、プレースメントを自分のComposeの画面で出します。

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

アプリのテストでは、登録した物を `campaigns/manifest.json` と比べて確認します。

```kotlin
assertEquals(emptyList(), CampaignManifest.verify(campaigns.registry, manifestText))
```

### サーバーにつなぐ

この機能は単体で使えます。AppGrowStackのサーバーにつなぐときは、送り先をここで書く代わりに、[AppGrowStackのコネクタ](appgrowstack.ja.md)から対応するモジュールを足します。

## API

主な型。

| 型 | 役割 |
|---|---|
| `CampaignEngine` | 組を取り、出来事を聞き、決め、アプリに`CampaignPresentation`を渡す |
| `CampaignPlacement` | キャンペーンを出せるアプリの中の場所。画面は`CampaignOffer`を受ける |
| `CampaignAction` | キャンペーンの`on_tap`が名指す動き。エンジンに登録する |
| `CampaignSetFetching` | 組の取得元。`BundledCampaignSetFetcher`かコネクタ |
| `CampaignStorage`・`CampaignClock`・`CampaignImagePrefetching` | 保存（`FileCampaignStorage`）・時刻・画像のinterface |
| `ObservedEvent`・`CampaignEvent` | エンジンが聞く出来事と、アプリの計測に渡す記録 |
| `CampaignManifest` | アプリの`campaigns/manifest.json`。アプリが登録した物と比べて確認する |
| テスト用のフェイク | `FakeCampaignSetFetcher`・`FakeCampaignClock`・`InMemoryCampaignStorage`・`CampaignEventRecorder`・`FakeImagePrefetcher` |
