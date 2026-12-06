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
    server = AppGrowStackServer.Production,
    installId = installId,
    deviceId = deviceId,
    app = AppGrowStackApp(version = BuildConfig.VERSION_NAME, build = BuildConfig.VERSION_CODE.toString(), environment = environment, lang = "en"),
)
```

`AppEnvironment.resolve(debuggable, playTest, installer)` は決まりだけの関数で、テストに使います。

## 送る物

- どのリクエストにもヘッダー `AppGrowStack-Environment: <値>/<理由>`（`sandbox/debuggable`）。
- 計測の封筒とセッションの端末に `environment` と `environment_reason`。
- 封筒・セッション・問い合わせ・キャンペーン・設定の `channel` は `environment.channel` から決まります。アプリはchannelを渡しません。

## キャンペーンを試しに出す

`sandbox` のビルドだけ、回数の上限・対象の条件・holdout・製品全体のholdout・優先度を飛ばしてキャンペーンを出せます。

```kotlin
stack.preview(engine, "paywall-locked-feature=paywall_dark_v2,home-reward-card")
```

`=画面` で、セットの中の別の画面に差し替えます。セットに無いキャンペーンと画面は出しません。`production` のビルドでは試しの指定を消します。試しに出したときは `campaign_eligible` を記録しません。
