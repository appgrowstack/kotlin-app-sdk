package com.appgrowstack.notices

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val BASE = 1_765_000_000_000L

private fun notice(id: String, importance: NoticeImportance = NoticeImportance.NORMAL, read: Boolean = false, ago: Long = 3_600_000, kind: NoticeKind = NoticeKind.FEATURE) =
    Notice(id, kind, importance, "タイトル $id", "本文", publishedAt = BASE - ago, endsAt = BASE + 30L * 86_400_000, read = read)

private class FakeSource(var answer: NoticeFeed) : NoticeSource {
    var feeds = 0
    var failsRead = false
    val reads = mutableListOf<List<String>>()
    override suspend fun feed(): NoticeFeed { feeds++; return answer }
    override suspend fun markRead(ids: List<String>): Int {
        reads += ids
        if (failsRead) error("offline")
        return answer.notices.count { !it.read && it.id !in reads.flatten() }
    }
}

class AppNoticesTest {
    private var now = BASE

    @Test
    fun refreshLoadsNewestFirstAndCountsUnread() = runTest {
        val notices = AppNotices(FakeSource(NoticeFeed(listOf(notice("a", ago = 7_200_000), notice("b", read = true, ago = 60_000)), unread = 1)), now = { now })
        notices.refresh()
        assertEquals(listOf("b", "a"), notices.notices.map { it.id })
        assertEquals(1, notices.unreadCount)
    }

    @Test
    fun refreshWaitsFifteenMinutesUnlessForced() = runTest {
        val source = FakeSource(NoticeFeed(listOf(notice("a"))))
        val notices = AppNotices(source, now = { now })
        notices.refresh()
        now += 600_000
        notices.refresh()
        assertEquals(1, source.feeds)
        now += 301_000
        notices.refresh()
        assertEquals(2, source.feeds)
        notices.refresh(force = true)
        assertEquals(3, source.feeds)
    }

    @Test
    fun savedFeedShowsTheBadgeBeforeTheNetwork() = runTest {
        var text: String? = null
        val store = TextNoticeStore({ text }, { text = it })
        AppNotices(FakeSource(NoticeFeed(listOf(notice("a"), notice("b")))), store, now = { now }).refresh()
        val offline = AppNotices(FakeSource(NoticeFeed.EMPTY), store, now = { now })
        assertEquals(2, offline.unreadCount)
        assertNull(offline.card)
    }

    @Test
    fun markReadSendsOnlyUnreadAndFailureRefreshesNextTime() = runTest {
        val source = FakeSource(NoticeFeed(listOf(notice("a"), notice("b"), notice("c", read = true))))
        val notices = AppNotices(source, now = { now })
        notices.refresh()
        notices.markRead(listOf("a", "c"))
        assertEquals(listOf(listOf("a")), source.reads)
        assertEquals(1, notices.unreadCount)
        source.failsRead = true
        notices.markAllRead()
        assertEquals(0, notices.unreadCount)
        assertNotNull(notices.state.value.lastError)
        notices.refresh()
        assertEquals(2, source.feeds)
    }

    @Test
    fun openFromPushFetchesWhenUnknownAndRecords() = runTest {
        val events = mutableListOf<NoticeEvent>()
        val source = FakeSource(NoticeFeed.EMPTY)
        val notices = AppNotices(source, events = { events += it }, now = { now })
        notices.refresh()
        source.answer = NoticeFeed(listOf(notice("late")))
        notices.open("late")
        assertEquals("late", notices.state.value.presented?.id)
        assertEquals(true, notices.state.value.presented?.read)
        assertEquals(listOf<NoticeEvent>(NoticeEvent.Opened("late", NoticeKind.FEATURE, NoticeOpenSource.PUSH)), events)
        notices.closeDetail()
        assertNull(notices.state.value.presented)
    }

    @Test
    fun cardIsTheServersImportantUnreadAndStaysUntilDismissed() = runTest {
        val events = mutableListOf<NoticeEvent>()
        val source = FakeSource(NoticeFeed(listOf(notice("big", NoticeImportance.IMPORTANT), notice("small")), card = "big"))
        val notices = AppNotices(source, events = { events += it }, now = { now })
        notices.refresh()
        assertEquals("big", notices.card?.id)
        notices.cardShown()
        assertEquals("big", notices.card?.id)
        assertEquals(true, notices.notice("big")?.read)
        notices.cardDismissed()
        assertNull(notices.card)
        notices.refresh(force = true)
        assertNull(notices.card)
        assertEquals(listOf<NoticeEvent>(NoticeEvent.Shown("big", NoticeKind.FEATURE, NoticeSurface.CARD)), events)
    }

    @Test
    fun cardIgnoresNormalOrReadNotices() = runTest {
        val notices = AppNotices(FakeSource(NoticeFeed(listOf(notice("n"), notice("r", NoticeImportance.IMPORTANT, read = true)), card = "r")), now = { now })
        notices.refresh()
        assertNull(notices.card)
    }

    @Test
    fun endedNoticesAreDropped() = runTest {
        val notices = AppNotices(FakeSource(NoticeFeed(listOf(notice("a")))), now = { now + 31L * 86_400_000 })
        notices.refresh()
        assertTrue(notices.notices.isEmpty())
    }
}

class NoticeDecodingTest {
    @Test
    fun decodesTheDeviceAnswer() {
        val feed = NoticeFeed.decode(
            """{"notices":[{"id":"a","kind":"feature","importance":"important","title":"t","body":"b",
            "image":{"url":"https://api.appgrowstack.com/v1/notices/images/pk_x/ab","width":1200,"height":800,"alt":"a"},
            "link":{"kind":"route","route":"weekly_summary","label":"見る"},"published_at":1765000000000,"ends_at":1767600000000,"read":false},
            {"id":"sr","kind":"support_reply","importance":"normal","title":"t","body":"b","image":null,
            "link":{"kind":"url","url":"https://example.com/x","label":null},"published_at":1,"ends_at":2,"read":true},
            {"id":"x","kind":"someday","importance":"loud","title":"t","body":"b","image":null,"link":null,"published_at":1,"ends_at":2,"read":false}],
            "unread":2,"card":"a"}""",
        )
        assertEquals(2, feed.unread)
        assertEquals("a", feed.card)
        assertEquals(NoticeLink.Route("weekly_summary", "見る"), feed.notices[0].link)
        assertEquals(1.5f, feed.notices[0].image?.aspectRatio)
        assertEquals(NoticeKind.SUPPORT_REPLY, feed.notices[1].kind)
        assertEquals(NoticeLink.Url("https://example.com/x"), feed.notices[1].link)
        assertEquals(NoticeKind.ANNOUNCEMENT, feed.notices[2].kind)
        assertEquals(NoticeImportance.NORMAL, feed.notices[2].importance)
        assertEquals(feed, NoticeFeed.decode(feed.encode()))
    }

    @Test
    fun routeOfAPushNamesTheNotice() {
        assertEquals("auto_week", NoticeRoute.noticeId("notices/auto_week"))
        assertNull(NoticeRoute.noticeId("notices/"))
        assertNull(NoticeRoute.noticeId("support"))
        assertNull(NoticeRoute.noticeId("notices/a/b"))
    }

    @Test
    fun eventsCarryTheCatalogNames() {
        assertEquals("notice_shown", NoticeEvent.Shown("a", NoticeKind.FEATURE, NoticeSurface.LIST).name)
        assertEquals(mapOf("notice" to "a", "kind" to "maintenance", "from" to "push"), NoticeEvent.Opened("a", NoticeKind.MAINTENANCE, NoticeOpenSource.PUSH).props)
    }
}
