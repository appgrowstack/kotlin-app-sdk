<picture>
  <source media="(prefers-color-scheme: dark)" srcset="./docs/brand/logo-dark.svg">
  <img src="./docs/brand/logo.svg" alt="appgrowstack" height="36">
</picture>

# kotlin-app-sdk

AndroidとKotlin/JVMのアプリに入れるSDK。アプリの中のキャンペーン・リモートの設定・リモートの画面とペイウォール・行動の記録・問い合わせ・リンク・お知らせ・通知・購入・評価・計測を持つ。機能ごとに別のモジュールで、それぞれ単独で動く。`*-appgrowstack` のモジュールは、機能をAppGrowStackのサーバーにつなぐ。

[English](README.md)

## 入れ方

モジュールはJitPackで出している。`settings.gradle.kts` にrepositoryを足す。

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

使うモジュールを足す。

```kotlin
dependencies {
    implementation("com.github.appgrowstack.kotlin-app-sdk:campaign-core:0.38.0")
}
```

バージョンを上げる前に、[CHANGELOG.md](CHANGELOG.md)のそのバージョンの「Before you update」を読む。

## モジュールの一覧

| 機能 | モジュール | 説明 |
|---|---|---|
| キャンペーン | `campaign-core`・`campaign-testing` | [docs/campaign.ja.md](docs/campaign.ja.md) |
| リモートの設定と実験 | `config-core`・`config-compose`・`experiment-core`・`config-testing` | [docs/config.ja.md](docs/config.ja.md) |
| ビルドの環境 | `environment-core`・`environment-android` | [docs/environment.ja.md](docs/environment.ja.md) |
| リモートの画面とペイウォール | `campaign-core`・`campaign-android`・`campaign-testing` | [docs/screens.ja.md](docs/screens.ja.md) |
| 行動の記録 | `sessions-core`・`sessions-compose` | [docs/sessions.ja.md](docs/sessions.ja.md) |
| サインイン | `auth-core`・`auth-android` | [docs/auth.ja.md](docs/auth.ja.md) |
| 問い合わせ | `support-core` | [docs/support.ja.md](docs/support.ja.md) |
| リンク | `links-core`・`links-android` | [docs/links.ja.md](docs/links.ja.md) |
| お知らせ | `notices-core`・`notices-compose` | [docs/notices.ja.md](docs/notices.ja.md) |
| メディア | `media-core`・`media-compose` | [docs/media.ja.md](docs/media.ja.md) |
| 通知 | `notifications-core`・`notifications-android`・`notifications-firebase` | [docs/notifications.ja.md](docs/notifications.ja.md) |
| 購入と権利 | `purchases-core`・`purchases-play`・`purchases-revenuecat`・`purchases-testing` | [docs/purchases.ja.md](docs/purchases.ja.md) |
| デバッグのメニュー | `debug-core`・`debug-compose`・`debug-appgrowstack` | [docs/debug.ja.md](docs/debug.ja.md) |
| 評価 | `review-core`・`review-android` | [docs/review.ja.md](docs/review.ja.md) |
| 計測 | `analytics-core` | [docs/analytics.ja.md](docs/analytics.ja.md) |
| 操作（タップごとに結果を1つ） | `action-core`・`action-compose` | [docs/actions.ja.md](docs/actions.ja.md) |
| 起動の段階 | `launch-core` | [docs/launch.ja.md](docs/launch.ja.md) |
| 組の条件・バージョン・署名 | `rules-core`（`campaign-core`と`config-core`が取り込む） | [docs/campaign.ja.md](docs/campaign.ja.md) |
| AppGrowStackのコネクタ | `setup-android-appgrowstack`・`setup-appgrowstack`・`appgrowstack-core`・`campaign-appgrowstack`・`config-appgrowstack`・`links-appgrowstack`・`media-appgrowstack`・`notices-appgrowstack`・`notifications-appgrowstack`・`purchases-appgrowstack`・`debug-appgrowstack`・`sessions-appgrowstack`・`support-appgrowstack` | [docs/appgrowstack.ja.md](docs/appgrowstack.ja.md) |

## 動く環境

- JDK 17
- Androidのモジュール: minSdk 26

## ライセンス

MIT。[LICENSE](LICENSE)を見る。変更は[CHANGELOG.md](CHANGELOG.md)。
