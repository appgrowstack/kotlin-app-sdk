# Config

Change values in your Android app without shipping a new build: typed parameters with rules on
device values, and experiments that split people into weighted variants and change several
parameters together. The set is the same for everyone and the device picks the value, so no personal
data leaves the device.

The Kotlin side of [the Swift config](https://github.com/appgrowstack/swift-app-sdk/blob/main/docs/config.md). Both read
the same sets and pass the same decision tables, so a person gets the same variant on iOS and
Android.

## Features

- **Typed reads with your default.** `bool`, `int`, `double`, `string`, `json`, `text` and `color`. A
  missing key, a broken parameter or a different type gives your default; the last two are reported
  once as `config_rejected`
- **Keys with dots.** A key is up to four parts of `a-z`, `0-9` and `_` joined by `.`, such as
  `paywall.cta` or `onboarding.final.title`
- **Text per language.** A `text` value is `{ "en": "Continue", "es": "Continuar" }`. The device's `lang`
  is tried first, then its first parts (`zh-Hant-TW`, `zh-Hant`, `zh`). When none is there, your
  default is used (source `FALLBACK_LANG`) and no exposure is sent
- **Colors for light and dark.** A `color` value is `"#RRGGBB"`, `"#RRGGBBAA"` or
  `{ "light": "#…", "dark": "#…" }`. `color(key, default)` returns a `ConfigColor` with both
- **Rules on device values.** `eq`, `ne`, `in`, `not_in`, `gte`, `lte`, `exists` with `all` / `any`,
  on `platform`, `lang`, `region`, `days_since_first_seen` and your own values. The first rule that
  matches wins, and a person a rule matches is not in an experiment for that key
- **Versions resolved for you.** A rule or an experiment states what it `requires` (feature keys),
  not version ranges. Core resolves it per OS into `app_version`: `{ "min": "2.4.0", "exclude": ["2.5.0"] }`.
  The device only checks its `platform` and `app_version` against that range: a rule or an experiment
  outside it is skipped
- **Experiments in layers.** The set's `experiments` each have a `layer`, `buckets` (`[from, to)` of
  1000, all of them when left out), `when`, 2 to 4 weighted `variants` with the `values` of the keys
  they change, and `starts_at` / `ends_at`. The position in a layer is
  `floor(hash32("<project>:<assignment id>:<layer>:layer") × 1000 / 2³²)`; the variant is picked by
  `hash32("<project>:<assignment id>:<experiment>:variant")` and the weights in whole numbers. The
  formulas are in `experiment-core`, the same as the server and the Swift SDK. The first variant is
  the baseline. Your own devices get it in every running experiment whose `when` matches. With
  `price_test: true`, a device whose assignment id is the install id gets the first variant. With
  `"rotation": "weekly"`, everyone inside `buckets` gets the same variant, which changes each week from
  `starts_at` (`ExperimentRotation`)
- **Reading is not exposure.** The read functions send nothing. `expose(key)` sends
  `experiment_exposed` (`experiment`, `variant`, `layer`, `key`, `set_version`, `propensity`,
  `policy_version`, `assignment_source`, `surface`) once per experiment per launch, when the key's
  value came from an experiment. Call it when you show what the value changed. `ParamText` and
  `paramColor` call it for you
- **Global holdout.** When the set has `global_holdout: true`, a person whose bucket in the layer
  `global` (counted on the person id) is in `[0, 50)` gets the first variant (source
  `GLOBAL_HOLDOUT`) and sends no exposure
- **Segments.** A rule or an experiment may test `{ "segment": "power_free", "not": true }` against
  the segment ids you pass in `segments`
- **Signed sets.** A set is checked with the source's `signingKeys`, when it is fetched and when
  the stored one is read. One that fails is not used and `config_rejected` (`bad_signature`) is sent
- **Stable while the app runs.** The set is read at launch; a set fetched later is used from the next
  launch
- **Compose.** `config-compose` has `ParamText(param, default)`, `paramText(key, default)` and
  `paramColor(key, default)`. They read `LocalRemoteConfigValues`, fall back to your default when it is not
  set, and send the exposure when they are shown
- **No Android dependency in the core.** `config-core` and `experiment-core` are Kotlin/JVM

## Quick Start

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

In Compose, put the config in `LocalRemoteConfigValues` once and read parameters where they are shown:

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

Main types.

| Type | What it is |
|---|---|
| `RemoteConfigValues` | `bool`, `int`, `double`, `string`, `json`, `text`, `color` and `read` by key, fixed for the launch. `expose(key, surface)` sends the exposure |
| `ConfigColor` | A color for light and dark (`light`, `dark` as ARGB, `argb(dark)`) |
| `ConfigSetSource` | Where sets come from: `BundledConfigSetSource` or a connector |
| `ConfigStorage` | The last set and its ETag between launches (`FileConfigStorage`, `InMemoryConfigStorage`) |
| `ConfigRead`, `ConfigValueSource`, `ConfigExposure` | A value, where it came from (`FALLBACK`, `FALLBACK_LANG`, `RULE`, `EXPERIMENT`, `GLOBAL_HOLDOUT`, `DEFAULT`) and the experiment behind it |
| `ConfigExposureSurface` | Where it was shown: `PARAM`, `SCREEN` or `PRICE` |
| `ConfigEvent` | What the SDK hands to your analytics: `experiment_exposed` and `config_rejected` |
| `Assignment`, `AssignmentSource`, `Experiment` (`experiment-core`) | The id variants follow, and the formulas: `hash32`, `layerBucket`, `variant`, `assign`, `holdoutSide`, `globalHoldoutSide` |
| `LocalRemoteConfigValues`, `ParamText`, `paramText`, `paramColor` (`config-compose`) | Text and colors in Compose. `default` is a `String` or a `@StringRes` id |
| `config-testing` | `FakeConfigSetSource` and `ConfigEventRecorder` |
