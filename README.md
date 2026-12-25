<picture>
  <source media="(prefers-color-scheme: dark)" srcset="./docs/brand/logo-dark.svg">
  <img src="./docs/brand/logo.svg" alt="appgrowstack" height="36">
</picture>

# kotlin-app-sdk

On-device SDK for Android and Kotlin/JVM apps: in-app campaigns, remote config, remote screens and paywalls, session records, support, links, notices, notifications, purchases, review and analytics. Each feature is a separate module that works on its own. The `*-appgrowstack` modules connect a feature to an AppGrowStack server.

[Japanese](README.ja.md)

## Installation

The modules are published through JitPack. Add the repository in `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Then add the modules you use:

```kotlin
dependencies {
    implementation("com.github.appgrowstack.kotlin-app-sdk:campaign-core:0.36.0")
}
```

Before you move to a new version, read "Before you update" of that version in [CHANGELOG.md](CHANGELOG.md).

## Modules

| Feature | Modules | Guide |
|---|---|---|
| Campaigns | `campaign-core`, `campaign-testing` | [docs/campaign.md](docs/campaign.md) |
| Remote config and experiments | `config-core`, `config-compose`, `experiment-core`, `config-testing` | [docs/config.md](docs/config.md) |
| Build environment | `environment-core`, `environment-android` | [docs/environment.md](docs/environment.md) |
| Remote screens and paywalls | `campaign-core`, `campaign-android`, `campaign-testing` | [docs/screens.md](docs/screens.md) |
| Session records | `sessions-core`, `sessions-compose` | [docs/sessions.md](docs/sessions.md) |
| Sign-in | `auth-core`, `auth-android` | [docs/auth.md](docs/auth.md) |
| Support | `support-core` | [docs/support.md](docs/support.md) |
| Links | `links-core`, `links-android` | [docs/links.md](docs/links.md) |
| Notices | `notices-core`, `notices-compose` | [docs/notices.md](docs/notices.md) |
| Media | `media-core`, `media-compose` | [docs/media.md](docs/media.md) |
| Notifications | `notifications-core`, `notifications-android`, `notifications-firebase` | [docs/notifications.md](docs/notifications.md) |
| Purchases and entitlements | `purchases-core`, `purchases-play`, `purchases-revenuecat`, `purchases-testing` | [docs/purchases.md](docs/purchases.md) |
| Debug menu | `debug-core`, `debug-compose`, `debug-appgrowstack` | [docs/debug.md](docs/debug.md) |
| Review | `review-core`, `review-android` | [docs/review.md](docs/review.md) |
| Analytics | `analytics-core` | [docs/analytics.md](docs/analytics.md) |
| Actions (one result per tap) | `action-core`, `action-compose` | [docs/actions.md](docs/actions.md) |
| Startup stages | `launch-core` | [docs/launch.md](docs/launch.md) |
| Conditions, versions and signatures of sets | `rules-core` (comes with `campaign-core` and `config-core`) | [docs/campaign.md](docs/campaign.md) |
| AppGrowStack connectors | `setup-android-appgrowstack`, `setup-appgrowstack`, `appgrowstack-core`, `campaign-appgrowstack`, `config-appgrowstack`, `links-appgrowstack`, `media-appgrowstack`, `notices-appgrowstack`, `notifications-appgrowstack`, `purchases-appgrowstack`, `debug-appgrowstack`, `sessions-appgrowstack`, `support-appgrowstack` | [docs/appgrowstack.md](docs/appgrowstack.md) |

## Requirements

- JDK 17
- Android modules: minSdk 26

## License

MIT. See [LICENSE](LICENSE). Changes are in [CHANGELOG.md](CHANGELOG.md).
