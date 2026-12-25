# Actions

Every tap gives exactly one result: done, blocked with a reason, or failed with a reason. The SDK reports each result as `action_result`, so a button that does nothing can be found from the numbers instead of from a person who gave up.

[Japanese](actions.ja.md)

## Modules

| Module | Contents |
|---|---|
| `action-core` | `AppAction`, `ActionId`, `ActionReason`, `ActionReadiness`, `ActionResult`, `ActionFailure`, `ActionRecord`, `ActionReporter`, `ActionButtonState` |
| `action-compose` | `ActionButton` (Android) |
| `setup-appgrowstack` | `analytics.actionReporter()`, `ActionResultEvent`: sends each result to an `AnalyticsClient` |

```kotlin
dependencies {
    implementation("com.github.appgrowstack.kotlin-app-sdk:action-core:0.37.0")
    implementation("com.github.appgrowstack.kotlin-app-sdk:action-compose:0.37.0")
}
```

## The shape

- `readiness()` answers "can this run now": `Ready` or `Blocked(reason)`. The same function decides what the button shows and whether the tap runs, so the two cannot drift apart
- Read values in `readiness` from `mutableStateOf`. Read a parameter of a composable through `rememberUpdatedState`
- The reason of a tap that `readiness` stopped goes away from `ActionButton` once `readiness` is `Ready`. A button of your own reads the same state with `action.buttonState()`
- `run()` returns one `ActionResult`: `Done`, `Blocked(reason)` (nothing ran) or `Failed(reason)` (it ran and did not work). A thrown `ActionFailure` becomes its reason, an `IOException` becomes `OFFLINE` (`SocketTimeoutException`: `TIMEOUT`), anything else `UNKNOWN`
- `run()` always reports one `ActionRecord` (`action`, `result`, `reason`, `ms`). A second tap while it runs returns `Blocked(BUSY)` without running again
- Each action has a time limit (30 seconds by default). Past it, the work is cancelled and the result is `Failed(TIMEOUT)`
- `running` and `lastResult` are `StateFlow`s
- Reasons are a fixed set (`OFFLINE`, `LIMIT`, `NOT_ALLOWED`, `NO_DATA`, `SERVER`, `TIMEOUT`, `BUSY`, `NOT_SIGNED_IN`, `UNAVAILABLE`, `CANCELLED`, `UNKNOWN`) plus the app's own, made with `ActionReason.of("…")`

## Declaring actions in the catalog

Every action is written in the app's analytics catalog under `actions`, with the reasons it can give. The server watches every action listed there without further setup.

```yaml
actions:
  - id: ai_weekly
    description: Write this week's AI review
    reasons: [no_data, offline, limit, server, timeout, not_enough_practice]
```

## Building an action

```kotlin
val reporter = analytics.actionReporter()

val notEnoughPractice = ActionReason.of("not_enough_practice")

val weekly = AppAction(
    ActionId.of("ai_weekly"),
    reporter,
    readiness = {
        when {
            !store.practicedThisWeek -> ActionReadiness.Blocked(ActionReason.NO_DATA)
            !network.isOnline -> ActionReadiness.Blocked(ActionReason.OFFLINE)
            else -> ActionReadiness.Ready
        }
    },
) {
    val review = api.weeklyReview()
    store.weekly = review
    if (review.isFallback) ActionResult.Failed(ActionReason.SERVER) else ActionResult.Done
}

val result = weekly.run()
```

## The button

`ActionButton` runs the action, cannot be tapped twice while it runs, and shows the reason under the content when it is blocked or failed. The content is the app's; do not put anything clickable (such as `Button`) inside it, since `ActionButton` takes the click. The reason line cannot be left out; only its `reasonStyle` can change. The button has the test tag `action.<id>` and the reason `action.<id>.reason`. The button reads `readiness()` when it is composed, so keep the state it reads in Compose state or a collected flow.

```kotlin
ActionButton(
    weekly,
    message = { reason -> reasonText(reason) },
    reasonStyle = MaterialTheme.typography.bodySmall,
) { state ->
    Surface(shape = RoundedCornerShape(12.dp), color = if (state.blocked) Gray else Brand) {
        Text("Write my review", Modifier.padding(16.dp, 12.dp))
    }
}
```

## Paywalls behind a button

A paywall opened by a tap uses `paywall.open(…)`, which never ends silently (see [Remote screens](screens.md)). `recommend(…)` is only for paywalls the app offers on its own.

```kotlin
val openPass = AppAction(ActionId.of("open_pass"), reporter) {
    when (paywall.open("practice_limit")) {
        PaywallOpenOutcome.Unavailable -> ActionResult.Failed(ActionReason.UNAVAILABLE)
        else -> ActionResult.Done
    }
}
```

## Adopting in an app

1. Raise the SDK to 0.29.0 and add `action-core` and `action-compose`
2. List every button that does work under `actions` in the catalog, with the reasons it can give
3. Make one `ActionReporter` at startup that sends `ActionRecord.EVENT_NAME` with `record.params`
4. For each listed button, move the conditions that hid or disabled it and the early `return`s in its handler into one `readiness`, and make the handler return an `ActionResult`
5. Replace the button with `ActionButton`, and give it the app's text for each reason
6. Replace `present(…)` on `Paywall` with `open(…)` behind buttons and `recommend(…)` elsewhere
7. In the tests, run each action through `Done` and each `Blocked` reason once and check the records

## Example: an AI weekly review

```kotlin
class AiStore(private val ctx: AppContext) {
    var weekly by mutableStateOf<AiAnswer?>(null)
        private set

    val weeklyAction = AppAction(ActionId.of("ai_weekly"), ctx.actions, readiness = ::weeklyReadiness) { writeWeekly() }

    private fun weeklyReadiness(): ActionReadiness = when {
        !weeklyAvailable || consent != AiConsent.GRANTED -> ActionReadiness.Blocked(ActionReason.NOT_ALLOWED)
        !ctx.network.isOnline -> ActionReadiness.Blocked(ActionReason.OFFLINE)
        else -> ActionReadiness.Ready
    }

    private suspend fun writeWeekly(): ActionResult {
        val week = ctx.db.weeklyInput(ctx.today)
        if (week.sections.isEmpty()) return ActionResult.Blocked(ActionReason.NO_DATA)
        val answer = ctx.api.aiAsk(AiAskRequest("weekly", lang, week))
        weekly = AiAnswer("weekly", null, answer.text, fallback = answer.result != "ok")
        return if (answer.result == "ok") ActionResult.Done else ActionResult.Failed(ActionReason.SERVER)
    }
}

@Composable
fun WeeklyReviewCard(ai: AiStore) {
    ActionButton(ai.weeklyAction, message = ::aiProblemText) { state ->
        PrimaryButtonLook(stringResource(R.string.ai_weekly_cta), busy = state.running)
    }
}
```

## Testing

```kotlin
val records = mutableListOf<ActionRecord>()
val action = AppAction(ActionId.of("ai_weekly"), { records += it }) { ActionResult.Done }
action.run()
assertEquals(listOf(ActionOutcome.DONE), records.map { it.outcome })
```
