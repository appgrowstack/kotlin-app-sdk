# 操作

タップは必ず結果を1つ返す。済んだ・理由付きで今はできない・理由付きで失敗した、のどれか。SDKは結果を `action_result` で送るので、何も起きないボタンを、あきらめた人からでなく数字から見つけられる。

[English](actions.md)

## モジュール

| モジュール | 中身 |
|---|---|
| `action-core` | `AppAction`・`ActionId`・`ActionReason`・`ActionReadiness`・`ActionResult`・`ActionFailure`・`ActionRecord`・`ActionReporter`・`ActionButtonState` |
| `action-compose` | `ActionButton`（Android） |
| `setup-appgrowstack` | `analytics.actionReporter()`・`ActionResultEvent`。結果を`AnalyticsClient`に送る |

```kotlin
dependencies {
    implementation("com.github.appgrowstack.kotlin-app-sdk:action-core:0.37.1")
    implementation("com.github.appgrowstack.kotlin-app-sdk:action-compose:0.37.1")
}
```

## 形

- `readiness()` は「今できるか」を `Ready` か `Blocked(理由)` で返す。ボタンに何を出すかと、タップで動くかを同じ関数で決めるので、2つがずれない
- `readiness` は `mutableStateOf` の値から読む。Composableの引数を読む時は `rememberUpdatedState` を通す
- `readiness` が止めた時の理由は、`Ready` になったら `ActionButton` から消える。自前のボタンは `action.buttonState()` で同じ状態を読む
- `run()` は `ActionResult` を1つ返す。`Done`・`Blocked(理由)`（何も実行しなかった）・`Failed(理由)`（実行したが失敗した）のどれか。投げた `ActionFailure` はその理由に、`IOException` は `OFFLINE`（`SocketTimeoutException` は `TIMEOUT`）に、ほかは `UNKNOWN` になる
- `run()` は必ず `ActionRecord`（`action`・`result`・`reason`・`ms`）を1件送る。実行中にもう一度押すと、実行せず `Blocked(BUSY)` を返す
- 操作ごとに時間の上限を持つ（既定は30秒）。過ぎたら処理を止めて `Failed(TIMEOUT)` にする
- `running` と `lastResult` は `StateFlow`
- 理由は決まった値（`OFFLINE`・`LIMIT`・`NOT_ALLOWED`・`NO_DATA`・`SERVER`・`TIMEOUT`・`BUSY`・`NOT_SIGNED_IN`・`UNAVAILABLE`・`CANCELLED`・`UNKNOWN`）と、`ActionReason.of("…")` で作るアプリの値

## カタログに操作を書く

操作は全部、アプリの計測のカタログの `actions` に、出しうる理由と一緒に書く。サーバーは、ここに書いた操作を登録なしで全部監視する。

```yaml
actions:
  - id: ai_weekly
    description: Write this week's AI review
    reasons: [no_data, offline, limit, server, timeout, not_enough_practice]
```

## 操作を作る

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

## ボタン

`ActionButton` は操作を実行し、実行中は重ねて押せず、`blocked` と `failed` の時は中身の下に理由を出す。中身はアプリが決める。中身にはクリックを受ける物（`Button` など）を置かない。理由の行は外せず、変えられるのは `reasonStyle` だけ。テストのタグは、ボタンが `action.<id>`、理由が `action.<id>.reason`。ボタンは作る時に `readiness()` を読むので、そこで読む状態はComposeの状態か、集めたflowに置く。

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

## ボタンの後ろのペイウォール

タップで開くペイウォールは `paywall.open(…)` を使う。何も出さずに終わることが無い（[リモート画面](screens.ja.md)）。`recommend(…)` はアプリから勧めるペイウォールだけに使う。

```kotlin
val openPass = AppAction(ActionId.of("open_pass"), reporter) {
    when (paywall.open("practice_limit")) {
        PaywallOpenOutcome.Unavailable -> ActionResult.Failed(ActionReason.UNAVAILABLE)
        else -> ActionResult.Done
    }
}
```

## アプリに取り込む手順

1. SDKを0.29.0に上げ、`action-core` と `action-compose` を足す
2. 処理をするボタンを全部カタログの `actions` に書き、出しうる理由も書く
3. 起動の時に、`ActionRecord.EVENT_NAME` と `record.params` を送る `ActionReporter` を1つ作る
4. 書いたボタンごとに、ボタンを隠す・押せなくする条件と、処理の途中の `return` を1つの `readiness` にまとめ、処理が `ActionResult` を返すようにする
5. ボタンを `ActionButton` に替え、理由ごとのアプリの文を渡す
6. `Paywall` の `present(…)` を、ボタンの後ろは `open(…)`、ほかは `recommend(…)` に替える
7. テストで、操作ごとに `Done` と各 `Blocked` の理由を1回ずつ通し、記録を確認する

## 例：AIの週のふりかえり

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

## テスト

```kotlin
val records = mutableListOf<ActionRecord>()
val action = AppAction(ActionId.of("ai_weekly"), { records += it }) { ActionResult.Done }
action.run()
assertEquals(listOf(ActionOutcome.DONE), records.map { it.outcome })
```
