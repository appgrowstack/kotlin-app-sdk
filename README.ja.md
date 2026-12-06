<picture>
  <source media="(prefers-color-scheme: dark)" srcset="./docs/brand/logo-dark.svg">
  <img src="./docs/brand/logo.svg" alt="appgrowstack" height="36">
</picture>

# kotlin-app-sdk

Android と Kotlin/JVM のアプリに入れる SDK。アプリの中のキャンペーン・リモートの設定・リモートの画面・行動の記録・問い合わせ・リンクを持つ。機能ごとに別のモジュールで、それぞれ単独で動く。`*-appgrowstack` のモジュールは、機能を AppGrowStack のサーバーにつなぐ。

[English](README.md)

## 入れ方

モジュールは JitPack で出している。`settings.gradle.kts` に repository を足す。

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
    implementation("com.github.appgrowstack.kotlin-app-sdk:campaign-core:0.12.6")
}
```

## モジュールの一覧

| 機能 | モジュール | 説明 |
|---|---|---|
| キャンペーン | `campaign-core` | [docs/campaign.ja.md](docs/campaign.ja.md) |
| リモートの設定と実験 | `config-core`・`config-compose`・`experiment-core`・`config-testing` | [docs/config.ja.md](docs/config.ja.md) |
| リモートの画面 | `screens-core`・`screens-android`・`screens-testing` | [docs/screens.ja.md](docs/screens.ja.md) |
| 行動の記録 | `sessions-core`・`sessions-compose` | [docs/sessions.ja.md](docs/sessions.ja.md) |
| サインイン | `auth-core`・`auth-android` | [docs/auth.ja.md](docs/auth.ja.md) |
| 問い合わせ | `support-core` | [docs/support.ja.md](docs/support.ja.md) |
| リンク | `links-core` | [docs/links.ja.md](docs/links.ja.md) |
| お知らせ | `notices-core`・`notices-compose` | [docs/notices.ja.md](docs/notices.ja.md) |
| AppGrowStack のコネクタ | `appgrowstack-core`・`campaign-appgrowstack`・`config-appgrowstack`・`links-appgrowstack`・`notices-appgrowstack`・`screens-appgrowstack`・`sessions-appgrowstack`・`support-appgrowstack` | [docs/appgrowstack.ja.md](docs/appgrowstack.ja.md) |

## 動く環境

- JDK 17
- Android のモジュール: minSdk 26

## ライセンス

MIT。[LICENSE](LICENSE) を見る。変更は [CHANGELOG.md](CHANGELOG.md)。
