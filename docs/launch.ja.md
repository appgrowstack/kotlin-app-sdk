# 起動

起動を、上限の時間を持つ名前の付いた段階で回す。返らない呼び出しが1つあっても起動を止めない。

[English](launch.md)

## モジュール

```kotlin
dependencies {
    implementation("com.github.appgrowstack.kotlin-app-sdk:launch-core:0.34.0")
}
```

## 起動の段階

`Startup` は段階を順に回す。段階ごとに時間の上限があり、過ぎたら起動は先へ進み、その段階は `scope` の中で動き続ける。`StartupStep.together` の段階は同時に始める。段階ごとに `StartupStageRecord`（`stage`・`ms`・`result` は `ok`・`timeout`・`failed`）を1件渡すので、アプリは `startup_stage` で送る。何が起きたかは `records` と `isFinished` で分かる。段階の名前は英小文字と `_` にする。

```kotlin
val startup = Startup(
    listOf(
        StartupStep.stage("session", 2.seconds) { session.start() },
        StartupStep.together(
            StartupStage("notifications", 1.seconds) { notifications.refreshPermission() },
            StartupStage("catalog", 3.seconds) { purchases.loadCatalog() },
            StartupStage("campaigns", 3.seconds) { engine.refresh() },
        ),
        StartupStep.stage("home", 1.seconds) { home.load() },
    ),
    scope = applicationScope,
) { record -> analytics.track(AnalyticsRecord(StartupStageRecord.EVENT_NAME, record.params.toAnalyticsValues())) }

startup.run()
```

`setup-appgrowstack`を使う時は、`analytics.startup(steps, scope)`が同じ`Startup`を作り、段階ごとに`startup_stage`を送る。
