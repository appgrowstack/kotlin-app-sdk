# ビルドの環境

`AppEnvironment`（`environment-core`）は、このビルドがストアのビルド（`production`）か試すためのビルド（`sandbox`）かと、その理由を1か所で決めます。どのコネクタもこれを送るので、サーバーはストアのビルドだけを数え、頼まれたときだけ試すビルドも出せます。

| 理由 | 値 | `channel` |
|---|---|---|
| `play_store` | `production` | `play` |
| `play_test` | `sandbox` | `play_test` |
| `debuggable`・`sideloaded` | `sandbox` | `debug` |

決める順番: debuggableのビルドは `debuggable`。テストのトラックのビルドでアプリが `playTest = true` を渡せば `play_test`。入れたのが `com.android.vending` 以外なら `sideloaded`。それ以外は `play_store`。

## 使い方

```kotlin
import com.appgrowstack.environment.AppEnvironment
import com.appgrowstack.environment.android.current

val environment = AppEnvironment.current(context, playTest = BuildConfig.PLAY_TEST)
val stack = AppGrowStack(
    publicKey = "pk_…",
    signingKeys = signingKeys,
    server = AppGrowStackServer.Production,
    installId = installId,
    deviceId = deviceId,
    storage = FileAppGrowStackStorage(filesDir),
    app = AppGrowStackApp(version = BuildConfig.VERSION_NAME, build = BuildConfig.VERSION_CODE.toString(), environment = environment, lang = "en"),
)
```

`AppEnvironment.resolve(debuggable, playTest, installer)` は決まりだけの関数で、テストに使います。

## 送る物

- どのリクエストにもヘッダー `AppGrowStack-Environment: <値>/<理由>`（`sandbox/debuggable`）。
- 計測の封筒とセッションの端末に `environment` と `environment_reason`。
- 封筒・セッション・問い合わせ・キャンペーン・設定の `channel` は `environment.channel` から決まります。アプリはchannelを渡しません。

## キャンペーンと案を試しに出す

`sandbox` のビルドだけ、試しのリンクで、回数の上限・対象の条件・holdout・製品全体のholdout・優先度を飛ばしてキャンペーンを出し、この端末を実験の案に入れられます。リンクはappgrowstackのconsoleと `app-growth` のCLIがQRで出します。

```text
https://example.com/app/preview/paywall-locked-feature=paywall_dark_v2,home-reward-card,experiment=paywall-copy:bold
```

項目は `,` でつなぎます。`<キャンペーン>` でキャンペーンを出し、`<キャンペーン>=<画面>` でセットの中の別の画面に差し替え、`experiment=<実験>:<案>` で端末をその案に入れます（規則・バケット・期間・製品全体のholdoutは飛ばします）。読めない項目は捨てます。App Linksで受けたURLを渡します。

```kotlin
override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    intent.data?.toString()?.let { if (stack.handlePreview(it)) return }
}
```

`handlePreview(url)` は、`production` のビルドとほかのリンクでは何も変えずに `false` を返します。キャンペーンは `stack.campaignRuntime(…)` が、案は `stack.usePreview(config)`（`config-appgrowstack`）が `RemoteConfigValues` に入れます。セットに無いキャンペーン・画面・案は出しません。コネクタを使わないときは `CampaignEngine.preview` と `RemoteConfigValues.preview`（`ConfigPreview`）を自分で入れます。試しに出したときは `campaign_eligible` を記録しません。入れた案も `experiment_exposed` を送りますが、`sandbox` のビルドなので数に入りません。
