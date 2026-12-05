# Notices

Put a list of notices in the app that people can read later, show the unread count on a bell, and
show an important notice once at launch.

[Japanese](notices.ja.md)

News from the team, new features, maintenance and outages, and "support replied" all arrive in the
same list. The read state lives on the server, so it follows the person to a new phone.

## Features

- **A state you can collect.** `AppNotices.state` is a `StateFlow` of the list, the unread count,
  the launch card and the notice opened from a push
- **A bell with a badge** (`notices-compose`). `NoticeBell` goes at the end of the top bar. A red
  badge on its corner shows the unread count (`99+` above 99)
- **A list to read later.** `NoticeList` shows one row per notice: a round icon for the kind, the
  title (bold with a dot while unread), one line of the body and the date. Opening a notice marks
  it as read; opening the list alone does not. "Mark all as read" asks first in a bottom sheet
- **A detail screen.** `NoticeDetail` shows the date, title, image, body (short Markdown) and one
  button for the link. Images are drawn by the `image` slot you pass (any image loader)
- **An important notice at launch.** `ImportantNoticeCard` shows the server's card once: a bottom
  sheet with a large image for a new feature, a small dialog with "OK" for maintenance or a notice
  without an image. Showing or closing it marks it as read
- **Opens from a push.** A push whose `route` is `notices/<id>` opens that notice with
  `open(id, NoticeOpenSource.PUSH)`; show `state.presented` with `NoticeDetail`
- **Your theme.** `NoticeTheme` with `ProvideNoticeTheme`; unset colors come from the Material theme.
  Labels in English and Japanese
- **Counts what happens.** `notice_shown`, `notice_opened` and `notice_link_tapped` go to
  `NoticeEvents`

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

### Connecting to a server

`notices-core` takes any `NoticeSource` (`StaticNoticeSource` for notices bundled in the app). To read notices from an AppGrowStack server, use `stack.noticeSource()` from `notices-appgrowstack` ([AppGrowStack connectors](appgrowstack.md)).

## API

Main types.

| Type | What it is |
|---|---|
| `AppNotices` | `state`, `notices`, `unreadCount`, `card`, `refresh(force)`, `markRead(ids)`, `markAllRead()`, `open(id, from)`, `closeDetail()`, `cardShown()`, `cardDismissed()`, `shown(notice, surface)`, `linkTapped(notice)` |
| `Notice`, `NoticeKind`, `NoticeImportance`, `NoticeImage`, `NoticeLink`, `NoticeFeed` | One notice and the list the server returns |
| `NoticeSource`, `NoticeStore` | Where notices come from and where the last list is saved (`TextNoticeStore`, `MemoryNoticeStore`) |
| `NoticeEvents`, `NoticeEvent`, `NoticeRoute`, `NoticeFormat`, `NoticeCardStyle` | Events, push routes, badge and date text, and the card's shape |
| `NoticeBell`, `NoticeBadge`, `NoticeList`, `NoticeRow`, `NoticeDetail`, `ImportantNoticeCard`, `NoticeTheme` (`notices-compose`) | The Compose views and the theme |
