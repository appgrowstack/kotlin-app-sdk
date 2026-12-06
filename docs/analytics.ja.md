# 計測

出来事をファイルに溜め、全部のアプリで同じ1つの封筒で、自分のサーバーにまとめて送る。

[English](analytics.md)

## できること

- **呼ぶのは1つ。** アプリが呼ぶのは`AnalyticsClient.track(event)`だけ。`MultiplexAnalytics`は1つの出来事を
  いくつもの送り先に渡す
- **自分のサーバーにまとめて送る。** `AnalyticsBatchSink`は、渡したフォルダの`events.json`に出来事を残し
  （一時のファイルに書いてから古いファイルに置き換える）、1つのJSONの封筒で送る。中身は`schema_version`・
  `app`・`install_id`・`uid`・`app_version`・`build`・`channel`（`debug`・`play_test`・`play`）・`lang`・
  `region`・`sent_at`と`events`（`id`・`name`・ミリ秒の`occurred_at`・`props`）
- **iOSと同じまとめ方。** 1回に100件・64KBまで。残すのは500件まで。100件たまると自分で送り始め、
  送る間は60秒より詰めない。アプリのバージョン・ビルド・`uid`が違う出来事は別に送る
- **届かなかった物は残す。** `2xx`で消す。`401`・`403`・`408`・`429`・`5xx`とつながらない時は残して待つ
  （`Retry-After`を守る）。ほかの答えはもう一度送っても通らないので捨てる。1回に入らない大きさの出来事も捨てる
- **足す引数。** `extraProps`は`session_id`・`screen`などを、それを持たない出来事に足す

## はじめ方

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

| 型 | すること |
|---|---|
| `AnalyticsClient` | `track(event)`。`MultiplexAnalytics`はいくつもの送り先に渡す |
| `AnalyticsEvent`・`AnalyticsRecord`・`AnalyticsValue` | 出来事。`name`・`parameters`（`Text`・`Count`・`Number`・`Flag`）と、あれば`occurredAtMs` |
| `AnalyticsBatchSink` | 出来事をファイルに溜めてまとめて送る。`flush(ignoringInterval)`は`FlushReport`を返す。`save()`・`purge()`・`pendingCount` |
| `EnvelopeContext` | 封筒に載せる端末の値。`languageTag(locale)`は`ja`・`zh-Hans`・`zh-Hant`・`sr-Latn`を返す |
| `BatchPolicy` | `maxEvents`・`maxBytes`・`capacity`・`flushThreshold`・`minimumIntervalMs` |
| `BatchTransport` | まとめた物の送り方。既定は`UrlConnectionBatchTransport` |
| `FlushReport` | `status`（`Emptied`・`Throttled`・`Busy`・`Deferred`）・`delivered`・`discarded`・`remaining` |
