[English](config.md) | 日本語

# Config

Androidのアプリの値を、新しいビルドを出さずに変える。型の付いたフラグに、端末の値の規則と、人を重みの付いた案に分ける実験を書く。組は全員に同じで、値は端末が決めるので、人の値は端末から出ない。

[Swiftの設定](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/config.ja.md)のKotlinの側。どちらも同じ組を読み、同じ判定の表を通すので、同じ人はiOSでもAndroidでも同じ案になる。

## できること

- **型つきで読み、無ければアプリの既定。** `bool`・`int`・`double`・`string`・`json`。keyが無い・フラグが読めない・型が違うときはアプリの既定の値を返す。後の2つは`config_rejected`を1回記録する
- **端末の値の規則。** `eq`・`ne`・`in`・`not_in`・`gte`・`lte`・`exists`と`all`・`any`を、`platform`・`lang`・`region`・`days_since_first_seen`とアプリの値に当てる。上から最初に当たった規則を使う
- **バージョンはcoreが決める。** 規則と実験に書くのは、ビルドが持つべき中身（`requires`の機能のキー）で、バージョンの範囲は書かない。coreがOSごとに`app_version`に解決する: `{ "min": "2.4.0", "exclude": ["2.5.0"] }`。端末は`platform`と`app_version`がその範囲に入るかだけを見る。外れた規則は飛ばし、外れた実験は既定の値になり`config_exposed`を送らない。規則には`when`か`app_version`の少なくとも一方が要る
- **実験。** 重みの付いた2〜4つの案を`hash32("<project>:<person>:<id>:variant")`で整数のまま割り当てる。サーバーとSwiftのSDKと同じ式。最初の案が比べる元で、本人の端末はいつも最初の案になる。`config_exposed`（その案を選んだ確率`propensity`と、組のversionの`policy_version`つき）は起動ごとにkeyの最初の1回だけ。組の`global_holdout`が`true`のとき、`hash32("<project>:<person>:global_holdout") / 2³² < 0.05`の人は最初の案の値になり（sourceは`GLOBAL_HOLDOUT`）、`config_exposed`を送らない
- **群れ。** 規則に`{ "segment": "power_free", "not": true }`を書け、`segments`で渡した群れのidと比べる
- **割り当ての元が分かる。** 案は`ConfigAssignment.id`（ANDROID_ID、無ければインストールのid）で決まり、`config_exposed`に`assignment_source`（`android_id`・`install_id`）が付く
- **署名した組。** `verify`を渡すと取った組を確かめる。合わない組は保存せず`config_rejected`（`bad_signature`）を送る
- **起動の間は変わらない。** 組は起動の最初に読む。後で取れた組は次の起動から使う
- **単体で動く。** `BundledConfigSetSource`がアプリに同梱した組を読む。`ConfigSetSource`を差し替えればサーバーから取れる
- **Androidに頼らない。** `config-core`はKotlin/JVM（coroutinesとkotlinx.serialization）

## はじめに

```kotlin
val config = AppConfig(
    source = BundledConfigSetSource { assets.open("config.json").bufferedReader().use { it.readText() } },
    storage = FileConfigStorage(context.filesDir),
    bundled = { assets.open("config.json").bufferedReader().use { it.readText() } },
    assignment = { ConfigAssignment(androidId ?: installId, if (androidId != null) ConfigAssignmentSource.ANDROID_ID else ConfigAssignmentSource.INSTALL_ID) },
    segments = { mySegments },
    facts = { mapOf("platform" to JsonPrimitive("android"), "lang" to JsonPrimitive(lang), "is_premium" to JsonPrimitive(premium)) },
    isInternalDevice = { BuildConfig.DEBUG },
    record = { event -> analytics.track(event.name, event.params) },
)

lifecycleScope.launch {
    config.start()      // the set for this launch
    config.refresh()    // a newer set, used from the next launch
}

val hard = config.bool("paywall_hard", default = false)
val headline = config.string("paywall_headline", default = getString(R.string.paywall_headline))
```

## API

主な型。

| 型 | 役割 |
|---|---|
| `AppConfig` | キーごとの型の付いた値。起動の間は変わらない |
| `ConfigSetSource` | 組の取り先。`BundledConfigSetSource`かコネクタ |
| `ConfigStorage` | 起動をまたいで持つ最後の組とETag（`FileConfigStorage`・`InMemoryConfigStorage`） |
| `ConfigAssignment` | 案を割り当てるid |
| `ConfigEvent`・`ConfigRead`・`ConfigValueSource` | SDKがアプリの計測に渡す物と、値の出どころ |
| `config-testing` | `FakeConfigSetSource`・`ConfigEventRecorder` |
