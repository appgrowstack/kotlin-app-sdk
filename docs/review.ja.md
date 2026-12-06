# 評価

Google Playのアプリ内の評価を出し、評価を書くストアのページへのリンクを作る。

[English](review.md)

## できること

- **いつ聞くかはキャンペーンが決める。** 型`review_ask`のキャンペーンが、同じバージョンで1回・60日空ける・
  7日使ってからを決める。`CampaignAction.requestReview { … }`を`CampaignEngine(actions = …)`に渡すと、その
  `request_review`の動きが評価を出す。SDKにもう1組の決まりは持たない
- **1回に1つ。** `ReviewRequests`は`Requested`か、`no_host`・`already_pending`・`interrupted`・`failed`の
  `Abandoned`を返す
- **Playのアプリ内の評価**（`review-android`）。`PlayReviewPrompt`はPlayに評価の流れを頼み、渡した
  Activityの上で出す
- **評価を書く。** `WriteReviewLink.market(packageName)`と`web(packageName)`がPlayのページを開く

## はじめ方

```kotlin
val reviews = ReviewRequests(PlayReviewPrompt { foreground.activity })

val campaignActions = listOf(CampaignAction.requestReview { reviews.request() })

startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WriteReviewLink.market(packageName))))
```

## API

| 型 | すること |
|---|---|
| `ReviewRequests` | `request()`は評価を1回に1つだけ出す |
| `ReviewPrompt` | 評価を出す物。`PlayReviewPrompt`（`review-android`）がGoogle Playの物 |
| `ReviewAskOutcome`・`ReviewAbandonment` | `Requested`か`Abandoned(reason)` |
| `WriteReviewLink` | `market(packageName)`と`web(packageName)` |
| `CampaignAction.requestReview`（`campaign-core`） | 型`review_ask`の`request_review`の動き |
