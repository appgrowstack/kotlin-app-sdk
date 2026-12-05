package com.appgrowstack.support

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

public interface SupportSeenStore {
    public fun seenAt(ticketId: String): Long?
    public fun markSeen(ticketId: String, replyAt: Long)
}

public class InMemorySupportSeenStore : SupportSeenStore {
    private val seen = mutableMapOf<String, Long>()
    override fun seenAt(ticketId: String): Long? = synchronized(seen) { seen[ticketId] }
    override fun markSeen(ticketId: String, replyAt: Long): Unit = synchronized(seen) { seen[ticketId] = replyAt }
}

public data class SupportState(
    val tickets: List<SupportTicket> = emptyList(),
    val articles: List<HelpArticle> = emptyList(),
    val isLoading: Boolean = false,
    val lastError: SupportError? = null,
    val unreadCount: Int = 0,
)

public class SupportCenter(
    public val transport: SupportTransport,
    articles: HelpArticleSource? = null,
    public var lang: String,
    private val context: (screen: String?) -> SupportContext,
    private val seen: SupportSeenStore = InMemorySupportSeenStore(),
) {
    private val articleSource: HelpArticleSource? = articles ?: (transport as? HelpArticleSource)
    private val stateFlow = MutableStateFlow(SupportState())

    public val state: StateFlow<SupportState> = stateFlow.asStateFlow()

    public val capabilities: SupportCapabilities get() = transport.capabilities

    public fun isUnread(ticket: SupportTicket): Boolean {
        val reply = ticket.latestReply ?: return false
        return reply.at > (seen.seenAt(ticket.id) ?: 0)
    }

    public fun markRead(ticket: SupportTicket) {
        val reply = ticket.latestReply ?: return
        seen.markSeen(ticket.id, reply.at)
        stateFlow.update { it.copy(unreadCount = it.tickets.count(::isUnread)) }
    }

    public suspend fun refresh() {
        stateFlow.update { it.copy(isLoading = true) }
        try {
            if (capabilities.replies) {
                try {
                    setTickets(transport.tickets())
                    stateFlow.update { it.copy(lastError = null) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SupportError) {
                    stateFlow.update { it.copy(lastError = e) }
                } catch (e: Exception) {
                    stateFlow.update { it.copy(lastError = SupportError.Transport(e.message ?: e.toString())) }
                }
            }
            loadArticles()
        } finally {
            stateFlow.update { it.copy(isLoading = false) }
        }
    }

    public suspend fun loadArticles() {
        val source = articleSource ?: return
        val loaded = try {
            source.articles(lang)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        stateFlow.update { it.copy(articles = loaded) }
    }

    public fun suggestions(text: String, limit: Int = 3): List<HelpArticle> = HelpSearch.search(text, state.value.articles, limit)

    public suspend fun submit(request: SupportRequest, screen: String? = null): SupportSubmission {
        val sending = if (capabilities.images) request else request.copy(images = emptyList())
        val submission = transport.submit(sending, context(screen), lang)
        if (capabilities.replies) runCatching { transport.tickets() }.onSuccess(::setTickets)
        return submission
    }

    public suspend fun reply(body: String, ticket: SupportTicket) {
        transport.reply(body, ticket.id)
        runCatching { transport.tickets() }.onSuccess(::setTickets)
    }

    private fun setTickets(tickets: List<SupportTicket>) {
        stateFlow.update { it.copy(tickets = tickets, unreadCount = tickets.count(::isUnread)) }
    }
}
