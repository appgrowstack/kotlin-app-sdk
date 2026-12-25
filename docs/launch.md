# Launch

Run the app's launch as named stages with a time limit each, so one call that does not come back cannot stop the launch.

[Japanese](launch.ja.md)

## Module

```kotlin
dependencies {
    implementation("com.github.appgrowstack.kotlin-app-sdk:launch-core:0.34.0")
}
```

## Startup stages

`Startup` runs the stages in order. Each stage has a time limit; past it, the launch moves on and the stage keeps running in `scope`. Stages in `StartupStep.together` start at once. Each stage sends one `StartupStageRecord` (`stage`, `ms`, `result`: `ok`, `timeout` or `failed`), which the app sends as `startup_stage`. `records` and `isFinished` say what happened. Keep stage names lower snake case.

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

With `setup-appgrowstack`, `analytics.startup(steps, scope)` makes the same `Startup` and sends each stage as `startup_stage`.
