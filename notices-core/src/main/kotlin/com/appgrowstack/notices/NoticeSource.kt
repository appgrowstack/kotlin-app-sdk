package com.appgrowstack.notices

public interface NoticeSource {
    public suspend fun feed(): NoticeFeed
    public suspend fun markRead(ids: List<String>): Int
}

public data class SavedNoticeFeed(val feed: NoticeFeed, val fetchedAt: Long)

public interface NoticeStore {
    public var saved: SavedNoticeFeed?
}

public class MemoryNoticeStore(initial: SavedNoticeFeed? = null) : NoticeStore {
    private var stored: SavedNoticeFeed? = initial
    override var saved: SavedNoticeFeed?
        get() = synchronized(this) { stored }
        set(value) = synchronized(this) { stored = value }
}

public class TextNoticeStore(private val read: () -> String?, private val write: (String?) -> Unit) : NoticeStore {
    override var saved: SavedNoticeFeed?
        get() {
            val text = read() ?: return null
            val at = text.substringBefore('\n').toLongOrNull() ?: return null
            return runCatching { SavedNoticeFeed(NoticeFeed.decode(text.substringAfter('\n')), at) }.getOrNull()
        }
        set(value) = write(value?.let { "${it.fetchedAt}\n${it.feed.encode()}" })
}

public class StaticNoticeSource(private val notices: List<Notice>) : NoticeSource {
    override suspend fun feed(): NoticeFeed = NoticeFeed(notices)
    override suspend fun markRead(ids: List<String>): Int = notices.count { !it.read && it.id !in ids }
}
