# Build environment

`AppEnvironment` (`environment-core`) decides once whether this build is the store build (`production`) or a build for testing (`sandbox`), and why. Every connector sends it, so the server can count only the store builds and still show the test builds when asked.

| Reason | Value | `channel` |
|---|---|---|
| `play_store` | `production` | `play` |
| `play_test` | `sandbox` | `play_test` |
| `debuggable`, `sideloaded` | `sandbox` | `debug` |

The order: a debuggable build is `debuggable`; the app says `playTest = true` for a test track build → `play_test`; an installer other than `com.android.vending` → `sideloaded`; otherwise `play_store`.

## Quick Start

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

`AppEnvironment.resolve(debuggable, playTest, installer)` is the pure rule, for tests.

## What is sent

- The header `AppGrowStack-Environment: <value>/<reason>` on every request (`sandbox/debuggable`).
- `environment` and `environment_reason` in the analytics envelope and in the session device.
- `channel` in the envelope, the session, the support context, campaigns and config comes from `environment.channel`. Apps no longer pass a channel.

## Preview a campaign

On a `sandbox` build only, a campaign can be shown without its limits, audience, holdout, the product-wide holdout and priority:

```kotlin
stack.preview(engine, "paywall-locked-feature=paywall_dark_v2,home-reward-card")
```

`=screen` swaps the screen for one in the set. Campaigns and screens that are not in the set are not shown. On a `production` build the call clears the preview. A preview records no `campaign_eligible`.
