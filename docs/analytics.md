# Analytics

Keep events in a file and send them in batches to your own server, in the one envelope every app
uses.

[Japanese](analytics.ja.md)

## Features

- **One client.** `AnalyticsClient.track(event)` is the one call the app makes. `MultiplexAnalytics`
  sends each event to several clients
- **Batches to your own server.** `AnalyticsBatchSink` keeps events in `events.json` in the folder
  you pass (written to a temporary file, then moved over the old one) and sends them as one JSON
  envelope: `schema_version`, `app`, `install_id`, `uid`, `app_version`, `build`, `channel`
  (`debug`, `play_test`, `play`), `lang`, `region`, `sent_at` and `events` (`id`, `name`,
  `occurred_at` in milliseconds, `props`)
- **Same batching as iOS.** Up to 100 events and 64 KB a batch, 500 kept, a flush starts by itself at
  100 events, and flushes are at least 60 seconds apart. Events from another app version, build or
  `uid` go in their own batch
- **Keeps what did not arrive.** `2xx` removes the batch. `401`, `403`, `408`, `429`, `5xx` and a
  failed connection keep it and wait (`Retry-After` is followed). Any other answer drops it, since
  sending it again cannot work. An event larger than one batch is dropped
- **Extra props.** `extraProps` adds values such as `session_id` and `screen` to every event that
  does not set them

## Quick Start

```kotlin
val analytics = AnalyticsBatchSink(
    app = "gohobi",
    endpoint = "https://api.example.com/v1/app-events",
    directory = File(context.filesDir, "analytics"),
    context = {
        EnvelopeContext(
            installId = installId,
            appVersion = BuildConfig.VERSION_NAME,
            build = BuildConfig.VERSION_CODE.toString(),
            environment = AppEnvironment.current(context),
            lang = EnvelopeContext.languageTag(Locale.getDefault()),
            region = Locale.getDefault().country,
        )
    },
    uid = { session.uid },
)

analytics.track(AnalyticsRecord("paywall_shown", mapOf("source" to AnalyticsValue.Text("onboarding"))))

lifecycleScope.launch { analytics.flush() }
```

## API

| Type | What it does |
|---|---|
| `AnalyticsClient` | `track(event)`. `MultiplexAnalytics` fans out to several clients |
| `AnalyticsEvent`, `AnalyticsRecord`, `AnalyticsValue` | An event: `name`, `parameters` (`Text`, `Count`, `Number`, `Flag`) and an optional `occurredAtMs` |
| `AnalyticsBatchSink` | Keeps events in a file and sends them in batches. `flush(ignoringInterval)` returns a `FlushReport`; `save()`, `purge()` and `pendingCount` |
| `EnvelopeContext` | The device values of the envelope. `languageTag(locale)` gives `ja`, `zh-Hans`, `zh-Hant`, `sr-Latn` |
| `BatchPolicy` | `maxEvents`, `maxBytes`, `capacity`, `flushThreshold`, `minimumIntervalMs` |
| `BatchTransport` | How a batch is posted. `UrlConnectionBatchTransport` is the default |
| `FlushReport` | `status` (`Emptied`, `Throttled`, `Busy`, `Deferred`), `delivered`, `discarded`, `remaining` |
