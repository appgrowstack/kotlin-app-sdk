package com.appgrowstack.notices

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

public data class NoticesState(
    val notices: List<Notice> = emptyList(),
    val unreadCount: Int = 0,
    val card: Notice? = null,
    val presented: Notice? = null,
    val isRefreshing: Boolean = false,
    val lastError: String? = null,
)

public class AppNotices(
    private val source: NoticeSource,
    private val store: NoticeStore = MemoryNoticeStore(),
    private val events: NoticeEvents? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    public companion object {
        public const val REFRESH_INTERVAL_MS: Long = 15 * 60 * 1000L
    }

    private val mutable: MutableStateFlow<NoticesState>
    public val state: StateFlow<NoticesState>
    private var fetchedAt: Long?
    private val cardHandled = mutableSetOf<String>()
    private val shownThisLaunch = mutableSetOf<String>()
    private val refreshing = Mutex()

    init {
        val saved = store.saved
        val current = saved?.feed?.notices.orEmpty().filter { it.endsAt > now() }
        mutable = MutableStateFlow(NoticesState(notices = current, unreadCount = current.count { !it.read }))
        state = mutable.asStateFlow()
        fetchedAt = saved?.fetchedAt
    }

    public val notices: List<Notice> get() = state.value.notices
    public val unreadCount: Int get() = state.value.unreadCount
    public val card: Notice? get() = state.value.card

    public fun notice(id: String): Notice? = notices.firstOrNull { it.id == id }

    public suspend fun refresh(force: Boolean = false) {
        val last = fetchedAt
        if (!force && last != null && now() - last in 0 until REFRESH_INTERVAL_MS) return
        if (!refreshing.tryLock()) return
        try {
            mutable.value = mutable.value.copy(isRefreshing = true)
            val feed = source.feed()
            apply(feed)
            mutable.value = mutable.value.copy(lastError = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutable.value = mutable.value.copy(lastError = e.message ?: e.toString())
        } finally {
            mutable.value = mutable.value.copy(isRefreshing = false)
            refreshing.unlock()
        }
    }

    public suspend fun markRead(ids: List<String>) {
        val unread = ids.toSet().intersect(notices.filter { !it.read }.map { it.id }.toSet())
        if (unread.isEmpty()) return
        val updated = notices.map { if (it.id in unread) it.copy(read = true) else it }
        mutable.value = mutable.value.copy(
            notices = updated,
            unreadCount = updated.count { !it.read },
            presented = mutable.value.presented?.let { p -> updated.firstOrNull { it.id == p.id } ?: p },
        )
        save()
        try {
            val remaining = source.markRead(unread.sorted())
            mutable.value = mutable.value.copy(unreadCount = minOf(remaining, notices.count { !it.read }))
            save()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutable.value = mutable.value.copy(lastError = e.message ?: e.toString())
            fetchedAt = null
        }
    }

    public suspend fun markAllRead() {
        markRead(notices.filter { !it.read }.map { it.id })
    }

    public suspend fun open(id: String, from: NoticeOpenSource = NoticeOpenSource.PUSH) {
        if (notice(id) == null) refresh(force = true)
        val found = notice(id) ?: return
        mutable.value = mutable.value.copy(presented = found)
        events?.record(NoticeEvent.Opened(found.id, found.kind, from))
        markRead(listOf(found.id))
    }

    public fun closeDetail() {
        mutable.value = mutable.value.copy(presented = null)
    }

    public fun shown(notice: Notice, surface: NoticeSurface = NoticeSurface.LIST) {
        val key = "${surface.wire}:${notice.id}"
        if (!shownThisLaunch.add(key)) return
        events?.record(NoticeEvent.Shown(notice.id, notice.kind, surface))
    }

    public fun linkTapped(notice: Notice) {
        val link = notice.link ?: return
        events?.record(NoticeEvent.LinkTapped(notice.id, notice.kind, link.kindName))
    }

    public suspend fun cardShown() {
        val card = card ?: return
        shown(card, NoticeSurface.CARD)
        markRead(listOf(card.id))
    }

    public suspend fun cardDismissed() {
        val card = card ?: return
        cardHandled += card.id
        mutable.value = mutable.value.copy(card = null)
        markRead(listOf(card.id))
    }

    private fun apply(feed: NoticeFeed) {
        val at = now()
        val list = feed.notices.filter { it.endsAt > at }.sortedByDescending { it.publishedAt }
        var card = mutable.value.card
        if (card == null && feed.card != null && feed.card !in cardHandled) {
            card = list.firstOrNull { it.id == feed.card && !it.read && it.importance == NoticeImportance.IMPORTANT }
        }
        mutable.value = mutable.value.copy(notices = list, unreadCount = minOf(feed.unread, list.count { !it.read }), card = card)
        fetchedAt = at
        save()
    }

    private fun save() {
        store.saved = SavedNoticeFeed(NoticeFeed(notices, unreadCount, null), fetchedAt ?: now())
    }
}
