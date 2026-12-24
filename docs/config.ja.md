[English](config.md) | 日本語

# Config

Androidのアプリの値を、新しいビルドを出さずに変える。型の付いたパラメーターに端末の値の規則を書き、人を重みの付いた案に分ける実験で、いくつかのパラメーターを一緒に変える。組は全員に同じで、値は端末が決めるので、人の値は端末から出ない。

[Swiftの設定](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/config.ja.md)のKotlinの側。どちらも同じ組を読み、同じ判定の表を通すので、同じ人はiOSでもAndroidでも同じ案になる。

## できること

- **型つきで読み、無ければアプリの既定。** `bool`・`int`・`double`・`string`・`json`・`text`・`color`。keyが無い・パラメーターが読めない・型が違うときはアプリの既定の値を返す。後の2つは`config_rejected`を1回記録する
- **`.`で区切ったキー。** キーは`a-z`・`0-9`・`_`の部分を`.`でつないだ4つまでの名前。`paywall.cta`・`onboarding.final.title`のように書く
- **言語ごとの文。** `text`の値は`{ "ja": "続ける", "en": "Continue" }`。端末の`lang`を先に見て、次に前の部分（`zh-Hant-TW`・`zh-Hant`・`zh`の順）を見る。どれも無ければアプリの既定の値（sourceは`FALLBACK_LANG`）で、露出は送らない
- **明るい時と暗い時の色。** `color`の値は`"#RRGGBB"`・`"#RRGGBBAA"`か`{ "light": "#…", "dark": "#…" }`。`color(key, default)`は両方を持つ`ConfigColor`を返す
- **端末の値の規則。** `eq`・`ne`・`in`・`not_in`・`gte`・`lte`・`exists`と`all`・`any`を、`platform`・`lang`・`region`・`days_since_first_seen`とアプリの値に当てる。上から最初に当たった規則を使い、規則に当たった人はそのキーの実験に入らない
- **バージョンはcoreが決める。** 規則と実験に書くのは、ビルドが持つべき中身（`requires`の機能のキー）で、バージョンの範囲は書かない。coreがOSごとに`app_version`に解決する: `{ "min": "2.4.0", "exclude": ["2.5.0"] }`。端末は`platform`と`app_version`がその範囲に入るかだけを見て、外れた規則と実験は飛ばす
- **レイヤーの中の実験。** 組の`experiments`は、それぞれ`layer`・`buckets`（1000のうちの`[from, to)`。書かなければ全部）・`when`・変えるキーの`values`を持つ重みの付いた2〜4つの`variants`・`starts_at`と`ends_at`を持つ。レイヤーの中の位置は`floor(hash32("<project>:<割り当てのid>:<layer>:layer") × 1000 / 2³²)`、案は`hash32("<project>:<割り当てのid>:<experiment>:variant")`と重みで整数のまま選ぶ。式は`experiment-core`にあり、サーバーとSwiftのSDKと同じ。最初の案が比べる元。本人の端末は、期間の中で`when`に当たる実験すべてで最初の案になる。`price_test: true`の実験では、割り当てのidがインストールのidの端末は最初の案になる。`"rotation": "weekly"`の実験では、`buckets`の中の人全員に同じ案を出し、`starts_at`から週ごとに案を替える（`ExperimentRotation`）
- **読むことは露出ではない。** 読む関数は何も送らない。`expose(key)`は、そのキーの値が実験から来たとき、`experiment_exposed`（`experiment`・`variant`・`layer`・`key`・`set_version`・`propensity`・`policy_version`・`assignment_source`・`surface`）を起動ごと実験ごとに1回送る。値で変わる物を見せた時に呼ぶ。`ParamText`と`paramColor`は自分で呼ぶ
- **製品全体のholdout。** 組の`global_holdout`が`true`のとき、人のidで数えたレイヤー`global`の位置が`[0, 50)`の人は最初の案の値になり（sourceは`GLOBAL_HOLDOUT`）、露出を送らない
- **群れ。** 規則と実験に`{ "segment": "power_free", "not": true }`を書け、`segments`で渡した群れのidと比べる
- **署名した組。** 取った組も保存した組も、`ConfigSetSource`の`signingKeys`で検証する。合わない組は使わず`config_rejected`（`bad_signature`）を送る
- **起動中は変わらない。** 組は起動の最初に読む。後で取れた組は次の起動から使う
- **Compose。** `config-compose`に`ParamText(param, default)`・`paramText(key, default)`・`paramColor(key, default)`がある。`LocalRemoteConfigValues`から読み、入っていなければアプリの既定の値を使い、表示した時に露出を送る
- **本体はAndroidに頼らない。** `config-core`と`experiment-core`はKotlin/JVM

## はじめに

```kotlin
val config = RemoteConfigValues(
    source = BundledConfigSetSource { assets.open("config.json").bufferedReader().use { it.readText() } },
    storage = FileConfigStorage(context.filesDir),
    bundled = { assets.open("config.json").bufferedReader().use { it.readText() } },
    assignment = { Assignment(androidId ?: installId, if (androidId != null) AssignmentSource.ANDROID_ID else AssignmentSource.INSTALL_ID) },
    segments = { mySegments },
    facts = { mapOf("platform" to JsonPrimitive("android"), "lang" to JsonPrimitive(lang), "is_premium" to JsonPrimitive(premium)) },
    isInternalDevice = { BuildConfig.DEBUG },
    record = { event -> analytics.track(event.name, event.params) },
)

lifecycleScope.launch {
    config.start()
    config.refresh()
}

val paywall = config.json("paywall", default = defaultPaywall)
config.expose("paywall")
```

Composeでは、`LocalRemoteConfigValues`に1回入れ、見せる所でパラメーターを読む。

```kotlin
CompositionLocalProvider(LocalRemoteConfigValues provides config) {
    Button(
        onClick = onContinue,
        colors = ButtonDefaults.buttonColors(containerColor = paramColor("paywall.cta_bg", Color(0xFFFF7A00))),
    ) {
        ParamText(param = "paywall.cta", default = R.string.paywall_cta)
    }
}
```

## API

主な型。

| 型 | 役割 |
|---|---|
| `RemoteConfigValues` | キーごとの`bool`・`int`・`double`・`string`・`json`・`text`・`color`・`read`。起動中は変わらない。`expose(key, surface)`が露出を送る |
| `ConfigColor` | 明るい時と暗い時の色（ARGBの`light`・`dark`、`argb(dark)`） |
| `ConfigSetSource` | 組の取得元。`BundledConfigSetSource`かコネクタ |
| `ConfigStorage` | 起動をまたいで持つ最後の組とETag（`FileConfigStorage`・`InMemoryConfigStorage`） |
| `ConfigRead`・`ConfigValueSource`・`ConfigExposure` | 値と、その出どころ（`FALLBACK`・`FALLBACK_LANG`・`RULE`・`EXPERIMENT`・`GLOBAL_HOLDOUT`・`DEFAULT`）と、元の実験 |
| `ConfigExposureSurface` | 見せた所。`PARAM`・`SCREEN`・`PRICE` |
| `ConfigEvent` | SDKがアプリの計測に渡す物。`experiment_exposed`と`config_rejected` |
| `Assignment`・`AssignmentSource`・`Experiment`（`experiment-core`） | 案を割り当てるidと、式（`hash32`・`layerBucket`・`variant`・`assign`・`holdoutSide`・`globalHoldoutSide`） |
| `LocalRemoteConfigValues`・`ParamText`・`paramText`・`paramColor`（`config-compose`） | Composeの文と色。`default`は`String`か`@StringRes`のid |
| `config-testing` | `FakeConfigSetSource`・`ConfigEventRecorder` |
