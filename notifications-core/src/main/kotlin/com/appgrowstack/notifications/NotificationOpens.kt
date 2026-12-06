package com.appgrowstack.notifications

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

public class NotificationOpens(
    private val reportOpened: suspend (sendId: String) -> Unit,
    private val store: PendingOpenStore = InMemoryPendingOpenStore(),
    limit: Int = DEFAULT_PENDING_LIMIT,
    private val onFailure: (Exception) -> Unit = {},
) {
    private val limit = maxOf(1, limit)
    private val lock = Any()
    private val retrying = Mutex()

    public val pendingSendIds: List<String> get() = synchronized(lock) { store.load() }

    public suspend fun opened(open: NotificationOpen) {
        val sendId = open.sendId ?: return
        if (!report(sendId)) {
            add(sendId)
            return
        }
        remove(sendId)
        if (pendingSendIds.isNotEmpty()) retryPending()
    }

    public suspend fun retryPending() {
        if (!retrying.tryLock()) return
        try {
            for (sendId in pendingSendIds) {
                if (!report(sendId)) return
                remove(sendId)
            }
        } finally {
            retrying.unlock()
        }
    }

    private suspend fun report(sendId: String): Boolean = try {
        reportOpened(sendId)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        onFailure(error)
        false
    }

    private fun add(sendId: String) = synchronized(lock) {
        store.save((store.load().filter { it != sendId } + sendId).takeLast(limit))
    }

    private fun remove(sendId: String) = synchronized(lock) {
        val ids = store.load()
        if (sendId in ids) store.save(ids.filter { it != sendId })
    }

    public companion object {
        public const val DEFAULT_PENDING_LIMIT: Int = 20
    }
}
