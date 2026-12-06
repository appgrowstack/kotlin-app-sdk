# Notices

アプリの中に後から読み返せるお知らせの一覧を置き、ベルに未読の数を出し、大事なお知らせを起動時に1回だけ見せる。

[English](notices.md)

運営からのお知らせ・新しい機能・メンテナンスと障害・問い合わせの返事が、同じ一覧に届きます。
既読はサーバーが持つので、機種を替えても続きます。

## 機能

- **集められる状態。** `AppNotices.state` は一覧・未読の数・起動時の枚・プッシュから開いたお知らせの `StateFlow` です
- **ベルとバッジ**（`notices-compose`）。`NoticeBell` は上のバーの端に置きます。角の赤いバッジに未読の数を出します（99より上は `99+`）
- **後から読める一覧。** `NoticeList` は1件を1行で出します。種類の丸いアイコン・タイトル（未読のときは太字と点）・本文の1行・日付。1件を開くと既読になり、一覧を開いただけでは既読にしません。「すべて既読」は下からのシートで先に確認します
- **詳しい画面。** `NoticeDetail` は日付・タイトル・画像・本文（短いMarkdown）・リンクのボタン1つを出します。画像は渡した `image` の枠が表示します（どの画像の読み込みでもよい）
- **起動時の大事なお知らせ。** `ImportantNoticeCard` がサーバーの枚を1回出します。新しい機能は大きな画像の下からのシート、メンテナンスと画像の無い物は「OK」の小さなダイアログ。出すか閉じると既読になります
- **プッシュから開く。** `route` が `notices/<id>` のプッシュは、`open(id, NoticeOpenSource.PUSH)` で開き、`state.presented` を `NoticeDetail` で出します
- **アプリのテーマ。** `ProvideNoticeTheme` で `NoticeTheme` を渡します。渡さない色はMaterialのテーマから取ります。文言は英語と日本語
- **計測。** `notice_shown`・`notice_opened`・`notice_link_tapped` を `NoticeEvents` に渡します

## Quick Start

```kotlin
val notices = AppNotices(
    source = stack.noticeSource(),
    store = TextNoticeStore({ prefs.getString("notices", null) }, { prefs.edit().putString("notices", it).apply() }),
    events = NoticeEvents { event -> analytics.track(event.name, event.props) },
)

@Composable
fun HomeTopBar(onOpenList: () -> Unit) {
    ProvideNoticeTheme(NoticeTheme(cornerRadius = 16.dp)) {
        TopAppBar(
            title = { Text("Home") },
            actions = { NoticeBell(notices, onClick = onOpenList) },
        )
        ImportantNoticeCard(notices, onLink = { link -> router.open(link) }, image = { image, modifier -> AsyncImage(image.url, null, modifier) })
    }
}

@Composable
fun NoticesScreen(onOpen: (Notice) -> Unit) {
    NoticeList(notices, onOpen = onOpen)
}

fun onPushTapped(route: String, scope: CoroutineScope) {
    val id = NoticeRoute.noticeId(route) ?: return
    scope.launch { notices.open(id, NoticeOpenSource.PUSH) }
}
```

### サーバーにつなぐ

`notices-core` はどの `NoticeSource` でも受けます（アプリに同梱するお知らせは `StaticNoticeSource`）。AppGrowStackのサーバーから読むときは、`notices-appgrowstack` の `stack.noticeSource()` を使います（[AppGrowStackのコネクタ](appgrowstack.ja.md)）。

## API

主な型。

| 型 | 中身 |
|---|---|
| `AppNotices` | `state`・`notices`・`unreadCount`・`card`・`refresh(force)`・`markRead(ids)`・`markAllRead()`・`open(id, from)`・`closeDetail()`・`cardShown()`・`cardDismissed()`・`shown(notice, surface)`・`linkTapped(notice)` |
| `Notice`・`NoticeKind`・`NoticeImportance`・`NoticeImage`・`NoticeLink`・`NoticeFeed` | お知らせ1件と、サーバーが返す一覧 |
| `NoticeSource`・`NoticeStore` | お知らせの取得元と、最後の一覧の保存先（`TextNoticeStore`・`MemoryNoticeStore`） |
| `NoticeEvents`・`NoticeEvent`・`NoticeRoute`・`NoticeFormat`・`NoticeCardStyle` | 出来事・プッシュの道・バッジと日付の文字・枚の形 |
| `NoticeBell`・`NoticeBadge`・`NoticeList`・`NoticeRow`・`NoticeDetail`・`ImportantNoticeCard`・`NoticeTheme`（`notices-compose`） | Composeの画面とテーマ |
