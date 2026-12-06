# Review

Show Google Play's in-app review and link to the store page to write a review.

[Japanese](review.ja.md)

## Features

- **When to ask is the campaign's.** The `review_ask` campaign template decides when (once a
  version, 60 days apart, after 7 days of use). Pass `CampaignAction.requestReview { … }` in
  `CampaignEngine(actions = …)` and its `request_review` action shows the prompt. The SDK has no second set
  of rules
- **One prompt at a time.** `ReviewRequests` gives `Requested`, or `Abandoned` with `no_host`,
  `already_pending`, `interrupted` or `failed`
- **Play's in-app review** (`review-android`). `PlayReviewPrompt` asks Play for the review flow and
  launches it on the activity you give
- **Write a review.** `WriteReviewLink.market(packageName)` and `web(packageName)` open the Play page

## Quick Start

```kotlin
val reviews = ReviewRequests(PlayReviewPrompt { foreground.activity })

val campaignActions = listOf(CampaignAction.requestReview { reviews.request() })

startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WriteReviewLink.market(packageName))))
```

## API

| Type | What it does |
|---|---|
| `ReviewRequests` | `request()` shows the prompt once at a time |
| `ReviewPrompt` | The prompt. `PlayReviewPrompt` (`review-android`) is Google Play's |
| `ReviewAskOutcome`, `ReviewAbandonment` | `Requested` or `Abandoned(reason)` |
| `WriteReviewLink` | `market(packageName)` and `web(packageName)` |
| `CampaignAction.requestReview` (`campaign-core`) | The `request_review` action of the `review_ask` template |
