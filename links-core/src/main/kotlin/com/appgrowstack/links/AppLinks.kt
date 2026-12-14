package com.appgrowstack.links

public class AppLinks(
    public val routes: AppRoutes,
    private val attribution: AttributionReporter? = null,
    private val storage: AppLinksStorage = InMemoryAppLinksStorage(),
    private val openStart: () -> Unit = {},
    private val record: (LinkEvent) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val handlers = mutableMapOf<String, (AppRouteDestination) -> Unit>()
    private var state: AppLinksState = storage.load()
    private val ready = mutableSetOf<AppRouteNeed>()

    public val pendingDestination: AppRouteDestination? get() = synchronized(lock) { state.pending?.destination }

    public fun register(route: String, handler: (AppRouteDestination) -> Unit) {
        synchronized(lock) { handlers[route] = handler }
        openPendingIfReady()
    }

    public fun handle(url: String): Boolean {
        val match = routes.match(url) ?: return false
        if (url.startsWith("https://", ignoreCase = true)) attribution?.noteOpenedUrl(url)
        val destination = match.destination
        val route = destination?.let { routes.route(it.route) }
        if (destination == null || route == null) {
            recordOpened(LinkOpenKind.APP, match.code, null)
            remember(null, null)
            openStart()
            return true
        }
        recordOpened(LinkOpenKind.APP, match.code, route.id)
        remember(route.id, null)
        update { it.copy(pending = PendingLink(destination, LinkOpenKind.APP, match.code)) }
        openPendingIfReady()
        return true
    }

    public fun deliver(answer: Attribution?) {
        val destination = answer?.destination ?: return
        synchronized(lock) {
            if (state.deferredTaken) return
            update { it.copy(deferredTaken = true) }
        }
        if (routes.route(destination.route) == null) {
            recordOpened(LinkOpenKind.DEFERRED, answer.code, null)
            remember(null, answer.source)
            return
        }
        update { it.copy(pending = PendingLink(destination, LinkOpenKind.DEFERRED, answer.code), lastLinkChannel = answer.source) }
        openPendingIfReady()
    }

    public fun markReady(need: AppRouteNeed) {
        synchronized(lock) { ready += need }
        openPendingIfReady()
    }

    public fun markReady(needs: Set<AppRouteNeed>) {
        synchronized(lock) { ready += needs }
        openPendingIfReady()
    }

    public val facts: Map<String, LinkFactValue>
        get() {
            val out = mutableMapOf<String, LinkFactValue>()
            attribution?.attribution?.let { answer ->
                out["acq_channel"] = LinkFactValue.Text(if (answer.matchedBy == Attribution.MatchedBy.ORGANIC) "unknown" else answer.source.replace('_', '-'))
                out["acq_kind"] = LinkFactValue.Text(answer.medium ?: "unknown")
                out["acq_campaign"] = LinkFactValue.Text(answer.campaign ?: "unknown")
                out["acq_matched_by"] = LinkFactValue.Text(factMatchedBy(answer.matchedBy))
                answer.destination?.route?.let { out["acq_route"] = LinkFactValue.Text(it) }
            }
            val now = clock()
            synchronized(lock) {
                state.lastLinkRoute?.let { out["last_link_route"] = LinkFactValue.Text(it) }
                state.lastLinkChannel?.let { out["last_link_channel"] = LinkFactValue.Text(it) }
                state.lastLinkOpenedAt?.let { out["days_since_link_open"] = LinkFactValue.Count(((now - it) / 86_400_000L).toInt().coerceAtLeast(0)) }
            }
            return out
        }

    private fun factMatchedBy(matchedBy: Attribution.MatchedBy): String = when (matchedBy) {
        Attribution.MatchedBy.PLAY_INSTALL_REFERRER -> "play_referrer"
        Attribution.MatchedBy.OPENED_URL -> "opened_url"
        Attribution.MatchedBy.PASTED_URL -> "pasted_url"
        Attribution.MatchedBy.APPLE_ADS -> "apple_ads"
        Attribution.MatchedBy.ORGANIC -> "none"
    }

    private fun openPendingIfReady() {
        val (link, handler) = synchronized(lock) {
            val link = state.pending ?: return
            val route = routes.route(link.destination.route) ?: return
            val handler = handlers[route.id] ?: return
            if (!ready.containsAll(route.needs)) return
            update { it.copy(pending = null) }
            link to handler
        }
        if (link.kind == LinkOpenKind.DEFERRED) {
            recordOpened(LinkOpenKind.DEFERRED, link.code, link.destination.route)
            remember(link.destination.route, synchronized(lock) { state.lastLinkChannel })
        }
        handler(link.destination)
    }

    private fun recordOpened(kind: LinkOpenKind, code: String?, route: String?) {
        val parameters = mutableMapOf<String, LinkEventValue>("kind" to LinkEventValue.Text(kind.wire))
        code?.let { parameters["code"] = LinkEventValue.Text(it) }
        if (route != null) parameters["route"] = LinkEventValue.Text(route) else parameters["unknown_route"] = LinkEventValue.Flag(true)
        record(LinkEvent("link_opened", parameters))
    }

    private fun remember(route: String?, channel: String?) {
        val at = clock()
        update { it.copy(lastLinkRoute = route, lastLinkChannel = channel, lastLinkOpenedAt = at) }
    }

    private fun update(change: (AppLinksState) -> AppLinksState): AppLinksState = synchronized(lock) {
        state = change(state)
        storage.save(state)
        state
    }
}
