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
    signingKeys = signingKeys,
    server = AppGrowStackServer.Production,
    installId = installId,
    deviceId = deviceId,
    storage = FileAppGrowStackStorage(filesDir),
    app = AppGrowStackApp(version = BuildConfig.VERSION_NAME, build = BuildConfig.VERSION_CODE.toString(), environment = environment, lang = "en"),
)
```

`AppEnvironment.resolve(debuggable, playTest, installer)` is the pure rule, for tests.

## What is sent

- The header `AppGrowStack-Environment: <value>/<reason>` on every request (`sandbox/debuggable`).
- `environment` and `environment_reason` in the analytics envelope and in the session device.
- `channel` in the envelope, the session, the support context, campaigns and config comes from `environment.channel`. Apps no longer pass a channel.

## Preview a campaign or a variant

On a `sandbox` build only, a preview link shows a campaign without its limits, audience, holdout, the product-wide holdout and priority, and puts this device in an experiment variant. The appgrowstack console and `app-growth` CLI show the link as a QR code:

```text
https://example.com/app/preview/paywall-locked-feature=paywall_dark_v2,home-reward-card,experiment=paywall-copy:bold
```

The items are joined by `,`. `<campaign>` shows a campaign, `<campaign>=<screen>` swaps its screen for one in the set, and `experiment=<experiment>:<variant>` puts the device in that variant (rules, buckets, the schedule and the product-wide holdout are skipped). Items that cannot be read are dropped. Pass the link from your App Links handler:

```kotlin
override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    intent.data?.toString()?.let { if (stack.handlePreview(it)) return }
}
```

`handlePreview(url)` returns `false` and changes nothing on a `production` build or for another link. `stack.campaignRuntime(…)` applies the campaigns, and `stack.usePreview(config)` (`config-appgrowstack`) applies the variants to a `RemoteConfigValues`. Campaigns, screens and variants that are not in the set are not shown. Without the connectors, set `CampaignEngine.preview` and `RemoteConfigValues.preview` (`ConfigPreview`) yourself. A preview records no `campaign_eligible`. The forced variant still sends `experiment_exposed`, which a `sandbox` build keeps out of the numbers.
