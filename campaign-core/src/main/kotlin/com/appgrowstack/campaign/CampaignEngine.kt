package com.appgrowstack.campaign

import com.appgrowstack.rules.SetSignature
import com.appgrowstack.rules.SigningKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

public class CampaignEngine(
    private val context: CampaignContext,
    private val person: () -> String,
    placements: List<CampaignPlacement<*>>,
    facts: List<CampaignFact> = emptyList(),
    actions: List<CampaignAction> = emptyList(),
    assets: Set<String> = emptySet(),
    private val storage: CampaignStorage,
    private val record: (CampaignEvent) -> Unit,
    private val fetcher: CampaignSetFetching,
    private val texts: (String) -> String? = { null },
    public var isBusy: () -> Boolean = { false },
    private val link: (String) -> Unit = {},
    private val clock: CampaignClock = SystemCampaignClock,
    images: CampaignImagePrefetching = CampaignImagePrefetching.Http,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val segments: () -> Set<String> = { emptySet() },
    private val params: CampaignParams = CampaignParams.None,
    private val deviceFacts: () -> Map<String, CampaignValue> = { emptyMap() },
) {
    private val placements = placements.associateBy { it.name }
    private val facts = facts.associateBy { it.name }
    private val actions = actions.associateBy { it.name }

    public val registry: CampaignRegistry = CampaignRegistry(
        placements = placements.associate { it.name to it.spec },
        actions = actions.associate { it.name to it.arguments },
        facts = facts.associate { it.name to CampaignRegistry.FactSpec(it.type, it.source) },
        assets = assets,
    )

    public val signingKeys: List<SigningKey> get() = fetcher.signingKeys

    private val presentingFlow = MutableStateFlow<CampaignPresentation?>(null)

    public val presenting: StateFlow<CampaignPresentation?> = presentingFlow.asStateFlow()

    public var set: CampaignSet? = null
        private set

    private val mutex = Mutex()
    private var state: CampaignStoredState? = null
    private var sessionShown = 0
    private val launchedAt = clock.now()
    private val imageCache = CampaignImageCache(images)
    private val pending = java.util.concurrent.ConcurrentLinkedQueue<Heard>()
    private val fetchMutex = Mutex()
    private val launchFetch = CompletableDeferred<Unit>()

    @Volatile
    private var fetchStarted = false
    private var waiting: Waiting? = null
    private val launchEvents = java.util.concurrent.CopyOnWriteArrayList<ObservedEvent>()
    private var visiting = false

    @Volatile
    private var showingScreen = false

    @Volatile
    private var currentScreen: String? = null
    private val backgrounds = AtomicInteger()

    @Volatile
    private var backgroundedAt: Long? = null

    @Volatile
    public var presentScreen: (suspend (CampaignScreenChoice) -> Unit)? = null

    private var lastLoad: LoadReport? = null

    private class Heard(val event: ObservedEvent, val earlier: List<ObservedEvent>? = null)

    private class Waiting(val campaign: Campaign, val trigger: String)

    private data class LoadReport(val version: Int, val result: CampaignsLoadResult)

    public suspend fun refresh() {
        prepare()
        fetchStarted = true
        val fetched = try {
            fetchMutex.withLock { fetchOnce() }
        } finally {
            launchFetch.complete(Unit)
        }
        fetched?.let { imageCache.prefetch(it) }
        deliverPending()
    }

    private suspend fun fetchOnce(): CampaignSet? {
        val etag = mutex.withLock { if (set == null) null else state?.etag }
        val result = try {
            fetcher.fetch(etag)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return mutex.withLock {
            val current = state ?: return@withLock null
            if (result == null) {
                reportLoad(if (set == null) CampaignsLoadResult.NONE else CampaignsLoadResult.CACHED, current)
                return@withLock null
            }
            var next = current
            var loaded: CampaignSet? = null
            var load = if (set == null) CampaignsLoadResult.NONE else CampaignsLoadResult.CACHED
            val received = received(result)
            when (val read = received?.read) {
                null -> if (set != null) {
                    next = next.copy(fetchedAt = clock.now())
                    load = CampaignsLoadResult.NOT_MODIFIED
                }
                is CampaignSetLoader.Result.Unusable -> next = report(CampaignEvent.rejected("_set", read.version, read.reason), next)
                is CampaignSetLoader.Result.Loaded -> {
                    load = CampaignsLoadResult.FETCHED
                    read.rejections.forEach { next = report(CampaignEvent.rejected(it.campaign, read.set.version, it.reason), next) }
                    set = read.set
                    loaded = read.set
                    next = next.copy(etag = received.etag.takeIf { received.isSigned }, fetchedAt = clock.now(), staleReportedVersion = null)
                    if (received.isSigned) storage.saveSet(received.body)
                }
            }
            state = next
            storage.saveState(next)
            reportLoad(load, next)
            loaded
        }
    }

    private fun hasUsableSet(): Boolean {
        val set = set ?: return false
        val fetchedAt = state?.fetchedAt ?: return false
        return clock.now() - fetchedAt <= set.policy.cacheHours * 3_600_000
    }

    private suspend fun awaitUsableSet() {
        if (hasUsableSet() || !fetchStarted) return
        withTimeoutOrNull(FETCH_WAIT_MS) { launchFetch.await() }
    }

    private class ReceivedSet(val body: String, val etag: String?, val isSigned: Boolean, val read: CampaignSetLoader.Result)

    private fun received(result: CampaignFetchResult): ReceivedSet? = when (result) {
        CampaignFetchResult.NotModified -> null
        is CampaignFetchResult.Fetched -> {
            val isSigned = SetSignature.verify(result.body, signingKeys)
            ReceivedSet(
                result.body, result.etag, isSigned,
                if (isSigned) CampaignSetLoader.load(result.body, registry)
                else CampaignSetLoader.Result.Unusable(CampaignSetLoader.versionOf(result.body), CampaignRejectReason.BAD_SIGNATURE),
            )
        }
        is CampaignFetchResult.Bundled ->
            ReceivedSet(result.body, result.etag, SetSignature.verify(result.body, signingKeys), CampaignSetLoader.load(result.body, registry))
    }

    private suspend fun deliverPending() {
        if (set == null || state?.fetchedAt == null) {
            pending.removeAll { it.event.name !in KEPT_UNTIL_A_SET }
            return
        }
        while (true) {
            val heard = pending.poll() ?: return
            if (heard.earlier == null) handle(heard.event) else decide(heard.event, heard.earlier)
        }
    }

    private fun reportLoad(result: CampaignsLoadResult, state: CampaignStoredState) {
        val version = if (result == CampaignsLoadResult.NONE) 0 else set?.version ?: 0
        val report = LoadReport(version, result)
        if (report == lastLoad) return
        lastLoad = report
        val fetchedAt = if (result == CampaignsLoadResult.NONE) null else state.fetchedAt
        val age = fetchedAt?.let { maxOf(0L, (clock.now() - it) / 1000) } ?: 0L
        record(CampaignEvent.loaded(version, result, age))
    }

    private suspend fun prepare() {
        mutex.withLock {
            if (state != null) return
            val stored = storage.loadState()
            storage.loadSet()?.takeIf { SetSignature.verify(it, signingKeys) }?.let { text ->
                (CampaignSetLoader.load(text, registry) as? CampaignSetLoader.Result.Loaded)?.let { set = it.set }
            }
            val start = CampaignLaunch.start(stored, context, clock.now())
            start.updatedFrom?.let { from ->
                record(CampaignEvent.appUpdated(from, context.appVersion))
                pending += Heard(ObservedEvent(APP_UPDATED, mapOf(
                    "from_version" to CampaignValue.of(from), "to_version" to CampaignValue.of(context.appVersion),
                )))
            }
            state = start.state
            storage.saveState(start.state)
        }
        set?.let { imageCache.prefetch(it) }
    }

    public fun observe(name: String, props: Map<String, CampaignValue> = emptyMap()) {
        val event = ObservedEvent(name, props)
        scope.launch { receive(event) }
    }

    public suspend fun receive(event: ObservedEvent) {
        if (event.name != SESSION_STARTED) handle(event)
    }

    private suspend fun handle(event: ObservedEvent) {
        if (event.name.startsWith(CampaignCounts.UNCOUNTED_PREFIX)) return
        if (event.name == SCREEN_VIEWED) (event.props["screen"] as? CampaignValue.StringValue)?.let { currentScreen = it.value }
        val earlier = launchEvents.toList()
        if (event.decides && set?.let { CampaignRules.remembersInLaunch(it, event) } != false) launchEvents.add(event)
        prepare()
        if (!hasUsableSet() && !launchFetch.isCompleted) {
            pending += Heard(event, earlier)
            if (launchFetch.isCompleted) deliverPending()
            return
        }
        decide(event, earlier)
    }

    private val ObservedEvent.decides: Boolean get() = !name.startsWith("survey_")

    private suspend fun decide(event: ObservedEvent, earlier: List<ObservedEvent>) {
        val selection = mutex.withLock {
            val current = state ?: return
            val set = set ?: return
            val fetchedAt = current.fetchedAt ?: return
            if (!event.decides) {
                val counted = current.copy(history = counted(current, set, event, emptyList()))
                state = counted
                storage.saveState(counted)
                return
            }
            val decision = CampaignRules.decide(input(set, current, fetchedAt, event, earlier)) { name ->
                facts[name]?.let { fact -> catching { fact.read() }.getOrNull() }
            }
            val unready = decision.records.filter { it.name == "campaign_skipped" && it.params["reason"] == CampaignValue.of(CampaignSkipReason.COUNT_NOT_READY.code) }
                .mapNotNull { (it.params["campaign"] as? CampaignValue.StringValue)?.value }
            var next = current.copy(history = counted(current, set, event, unready))
            for (measured in decision.records) {
                if (measured.name == "campaigns_stale") {
                    if (next.staleReportedVersion == set.version) continue
                    next = next.copy(staleReportedVersion = set.version)
                    record(measured)
                } else {
                    next = report(measured, next)
                }
            }
            val now = clock.now()
            for (eligible in decision.eligible) {
                if (!context.internalDevice && eligible.campaign !in next.sides) {
                    next = next.copy(sides = next.sides + (eligible.campaign to eligible.side))
                }
                if (eligible.side == CampaignSide.HOLDOUT) {
                    next = next.copy(history = next.history.counting(eligible.campaign, now, context.appVersion))
                }
            }
            state = next
            storage.saveState(next)
            decision.shown
        } ?: return
        waitAndShow(selection, event)
    }

    private fun counted(state: CampaignStoredState, set: CampaignSet, event: ObservedEvent, reported: List<String>): CampaignHistory =
        state.history.copy(
            counts = CampaignCounting.updated(state.history.counts, set, event, clock.now(), context.timeZone, state.firstSeenAt, reported),
        )

    private fun input(set: CampaignSet, state: CampaignStoredState, fetchedAt: Long, event: ObservedEvent, heard: List<ObservedEvent>): CampaignDecisionInput {
        val now = clock.now()
        return CampaignDecisionInput(
            set = set, registry = registry, fetchedAt = fetchedAt, now = now, context = context, person = person(),
            daysSinceFirstSeen = days(state.firstSeenAt, now), history = state.history, sessionShown = sessionShown,
            event = event, launchEvents = heard.filter { CampaignRules.remembersInLaunch(set, it) },
            sessionSeconds = (now - launchedAt) / 1000, texts = texts, imagesReady = imageCache.snapshot(),
            sides = state.sides, segments = segments(), params = params, preview = preview,
            deviceFacts = deviceFacts(),
        )
    }

    private fun report(event: CampaignEvent, state: CampaignStoredState): CampaignStoredState {
        fun param(name: String) = event.params[name]?.toJson()?.content.orEmpty()
        val key = when {
            event.name == "campaign_rejected" -> listOf("campaign", "set_version", "reason").joinToString("|", transform = ::param)
            event.name == "campaign_skipped" && CampaignSkipReason.isProductLimit(param("reason")) -> "limited|${param("campaign")}"
            else -> {
                record(event)
                return state
            }
        }
        if (key in state.reportedRejections) return state
        record(event)
        return state.copy(reportedRejections = state.reportedRejections + key)
    }

    private sealed interface Handoff {
        class System(val presentation: CampaignPresentation) : Handoff
        class Screen(val present: suspend (CampaignScreenChoice) -> Unit, val choice: CampaignScreenChoice) : Handoff
    }

    private suspend fun waitAndShow(selection: CampaignSelection, event: ObservedEvent) {
        val version = set?.version ?: return
        val campaign = selection.campaign
        val mine = Waiting(campaign, selection.trigger.id)
        mutex.withLock {
            waiting?.let { current ->
                if (CampaignRules.compareRank(campaign, current.campaign) < 0) {
                    record(CampaignEvent.skipped(current.campaign.id, version, current.trigger, CampaignSkipReason.LOWER_PRIORITY))
                } else {
                    record(CampaignEvent.skipped(campaign.id, version, selection.trigger.id, CampaignSkipReason.LOWER_PRIORITY))
                    return
                }
            }
            waiting = mine
        }
        if (!delay(selection, mine, version)) return
        val deadline = clock.now() + selection.trigger.waitSeconds * 1000L
        while (isBusy() || presentingFlow.value != null || showingScreen) {
            if (clock.now() >= deadline) {
                mutex.withLock {
                    if (waiting === mine) {
                        waiting = null
                        CampaignRules.busy(selection, version).records.forEach(record)
                    }
                }
                return
            }
            clock.sleep(250)
            if (waiting !== mine) return
        }
        val handoff = mutex.withLock {
            if (waiting !== mine) return
            waiting = null
            val current = state ?: return
            val now = clock.now()
            val onHand = set
            val recheck = if (onHand == null) {
                CampaignRecheck.NotShown(
                    CampaignOutcome.Skipped(CampaignSkipReason.WITHDRAWN),
                    listOf(CampaignEvent.skipped(campaign.id, version, selection.trigger.id, CampaignSkipReason.WITHDRAWN)),
                )
            } else {
                CampaignRules.recheck(selection, input(onHand, current, now, event, launchEvents.toList()))
            }
            val shown = when (recheck) {
                is CampaignRecheck.NotShown -> {
                    var next = current
                    recheck.records.forEach { next = report(it, next) }
                    state = next
                    storage.saveState(next)
                    return
                }
                is CampaignRecheck.Show -> recheck.selection
            }
            val setVersion = onHand!!.version
            if (shown.campaign.type == CampaignType.SCREEN) {
                val present = presentScreen ?: return
                val bundle = shown.screen?.let { onHand.screens[it] } ?: return
                return@withLock Handoff.Screen(present, CampaignRules.eventChoice(shown, bundle, onHand, params))
            }
            val presentation = CampaignPresentation(
                id = UUID.randomUUID().toString(), campaign = shown.campaign.id, setVersion = setVersion,
                trigger = shown.trigger.id, placement = shown.campaign.placement, values = shown.values,
                event = event, onTap = shown.campaign.onTap, params = shown.params,
            )
            val placement = placements[shown.campaign.placement]
            if (placement != null && runCatching { placement.decode(shown.values) }.isFailure) {
                val next = report(CampaignEvent.rejected(shown.campaign.id, setVersion, CampaignRejectReason.TYPE_MISMATCH), current)
                state = next
                storage.saveState(next)
                return
            }
            sessionShown += 1
            var history = current.history.counting(shown.campaign.id, now, context.appVersion).popupAt(now)
            history = history.copy(shownAt = history.shownAt.filter { now - it < 2 * 86_400_000L } + now)
            val next = current.copy(history = history)
            state = next
            storage.saveState(next)
            shown.params.forEach(params::expose)
            record(CampaignEvent.shown(shown.campaign.id, setVersion, shown.trigger.id, shown.campaign.placement))
            val isSystem = placement?.kind == CampaignPlacementKind.SYSTEM ||
                registry.placements[shown.campaign.placement]?.kind == CampaignPlacementKind.SYSTEM
            if (isSystem) Handoff.System(presentation) else {
                presentingFlow.value = presentation
                null
            }
        } ?: return
        when (handoff) {
            is Handoff.System -> complete(handoff.presentation)
            is Handoff.Screen -> {
                showingScreen = true
                scope.launch {
                    try {
                        handoff.present(handoff.choice)
                    } finally {
                        showingScreen = false
                    }
                }
            }
        }
    }

    private suspend fun delay(selection: CampaignSelection, mine: Waiting, version: Int): Boolean {
        val seconds = selection.trigger.delaySeconds
        if (seconds <= 0) return true
        val screen = currentScreen
        val leftAt = backgrounds.get()
        val until = clock.now() + seconds * 1000L
        while (clock.now() < until) {
            clock.sleep(minOf(250L, until - clock.now()))
            if (waiting !== mine) return false
            if (currentScreen != screen || backgrounds.get() != leftAt) {
                mutex.withLock {
                    if (waiting === mine) {
                        waiting = null
                        CampaignRules.movedOn(selection, version).records.forEach(record)
                    }
                }
                return false
            }
        }
        return true
    }

    public fun enterForeground(): Job = scope.launch { startVisit() }

    public fun enterBackground(): Job {
        val now = clock.now()
        backgrounds.incrementAndGet()
        backgroundedAt = now
        return scope.launch {
            prepare()
            mutex.withLock {
                val current = state ?: return@withLock
                val next = current.copy(lastBackgroundAt = now)
                state = next
                storage.saveState(next)
            }
        }
    }

    private suspend fun startVisit() {
        prepare()
        val event = mutex.withLock {
            val current = state ?: return
            val now = clock.now()
            val cold = !visiting
            if (!cold) {
                val left = backgroundedAt ?: return
                if (now - left < VISIT_GAP_MS) {
                    backgroundedAt = null
                    return
                }
            }
            visiting = true
            backgroundedAt = null
            sessionShown = 0
            val number = current.sessionNumber + 1
            val props = buildMap {
                put("cold", CampaignValue.of(cold))
                put("session_number", CampaignValue.of(number))
                val last = current.lastBackgroundAt
                if (current.sessionNumber > 0 && last != null) put("minutes_since_last", CampaignValue.of(maxOf(0L, (now - last) / 60_000L)))
            }
            val next = current.copy(sessionNumber = number)
            state = next
            storage.saveState(next)
            ObservedEvent(SESSION_STARTED, props)
        }
        record(CampaignEvent(event.name, event.props))
        if (set == null || state?.fetchedAt == null) pending += Heard(event) else handle(event)
    }

    @Volatile
    public var preview: CampaignPreview = CampaignPreview.None

    public val campaignParams: CampaignParams get() = params

    public suspend fun peekScreen(
        placement: String,
        facts: Map<String, CampaignValue> = emptyMap(),
        signal: Map<String, CampaignValue> = emptyMap(),
    ): CampaignScreenDecision {
        if (placement == CampaignSetLoader.ON_EVENT) return CampaignScreenDecision.None
        prepare()
        awaitUsableSet()
        return mutex.withLock {
            val current = state ?: return@withLock CampaignScreenDecision.None
            val set = set ?: return@withLock CampaignScreenDecision.None
            rule(placement, set, current, facts, signal).decision
        }
    }

    public suspend fun decideScreen(
        placement: String,
        facts: Map<String, CampaignValue> = emptyMap(),
        signal: Map<String, CampaignValue> = emptyMap(),
    ): CampaignScreenDecision {
        if (placement == CampaignSetLoader.ON_EVENT) return CampaignScreenDecision.None
        prepare()
        awaitUsableSet()
        return mutex.withLock {
            val current = state ?: return@withLock CampaignScreenDecision.None
            val set = set ?: return@withLock CampaignScreenDecision.None
            val ruling = rule(placement, set, current, facts, signal)
            var next = current
            ruling.records.forEach { next = report(it, next) }
            val now = clock.now()
            for (eligible in ruling.eligible) {
                if (!context.internalDevice && eligible.campaign !in next.sides) {
                    next = next.copy(sides = next.sides + (eligible.campaign to eligible.side))
                }
                if (eligible.side == CampaignSide.HOLDOUT) {
                    next = next.copy(history = next.history.counting(eligible.campaign, now, context.appVersion))
                }
            }
            state = next
            storage.saveState(next)
            ruling.decision
        }
    }

    private suspend fun rule(
        placement: String,
        set: CampaignSet,
        current: CampaignStoredState,
        given: Map<String, CampaignValue>,
        signal: Map<String, CampaignValue>,
    ): CampaignScreenRuling {
        val fetchedAt = current.fetchedAt ?: return CampaignScreenRuling(CampaignScreenDecision.None, emptyMap(), emptyList(), emptyList())
        val event = ObservedEvent(placement, given + signal)
        return CampaignRules.decideScreen(
            input(set, afterDecline(placement, current), fetchedAt, event, launchEvents.toList()), placement,
        ) { name -> given[name] ?: facts[name]?.let { fact -> catching { fact.read() }.getOrNull() } }
    }

    private fun afterDecline(placement: String, state: CampaignStoredState): CampaignStoredState =
        if (placement in CampaignDeclineSignal.FOLLOW_UP_PLACEMENTS) {
            state.copy(history = state.history.copy(lastPopupAt = state.history.popupBeforeLast))
        } else {
            state
        }

    public suspend fun forcedScreen(placement: String, campaign: String? = null): CampaignScreenChoice? {
        prepare()
        awaitUsableSet()
        val set = set ?: return null
        return CampaignRules.firstScreenChoice(set, placement, params) { it.status == "active" && (campaign == null || it.id == campaign) }
    }

    public suspend fun screenShown(choice: CampaignScreenChoice) {
        choice.params.forEach(params::expose)
        val now = clock.now()
        update { history ->
            var next = history.counting(choice.campaign, now, context.appVersion)
            if (choice.screen.isPopup) next = next.popupAt(now)
            if (choice.placement in CampaignRules.SDK_PLACEMENTS) {
                sessionShown += 1
                next = next.copy(shownAt = next.shownAt.filter { now - it < 2 * 86_400_000L } + now)
            }
            next
        }
        record(CampaignEvent.shown(choice.campaign, choice.setVersion, choice.trigger, choice.placement))
    }

    public fun screenPresented(choice: CampaignScreenChoice, presented: CampaignScreenPresented) {
        record(CampaignEvent.presented(choice, presented))
    }

    public suspend fun screenFinished(choice: CampaignScreenChoice, closedBy: RemoteScreenCloseHow) {
        val now = clock.now()
        val dismissal = closedBy.dismissal
        record(
            if (dismissal == null) CampaignEvent.actionCompleted(choice.campaign, choice.setVersion, choice.trigger, "purchase", CampaignActionResult.COMPLETED)
            else CampaignEvent.dismissed(choice.campaign, choice.setVersion, choice.trigger, dismissal),
        )
        update { history -> history.updating(choice.campaign) { if (dismissal == null) it.copy(actionCompletedAt = now) else it.copy(dismissedAt = now) } }
    }

    public suspend fun paywallClosed(close: CampaignPaywallClose): CampaignDeclineSignal? {
        val signal = close.signal ?: return null
        prepare()
        record(signal.event)
        mutex.withLock {
            val current = state ?: return@withLock
            val next = current.copy(paywallDeclines = current.paywallDeclines + 1)
            state = next
            storage.saveState(next)
        }
        return signal
    }

    public suspend fun tap(presentation: CampaignPresentation) {
        if (!close(presentation)) return
        val target = if (presentation.onTap is CampaignTap.Link) "link" else "action"
        record(CampaignEvent.tapped(presentation.campaign, presentation.setVersion, presentation.trigger, target))
        complete(presentation)
    }

    private suspend fun complete(presentation: CampaignPresentation) {
        val (name, result) = when (val onTap = presentation.onTap) {
            is CampaignTap.Link -> {
                link(onTap.url)
                "link" to CampaignActionResult.COMPLETED
            }
            is CampaignTap.Action -> onTap.name to (actions[onTap.name]?.let { action ->
                catching {
                    action.run(CampaignActionRequest(presentation.campaign, presentation.setVersion, presentation.trigger, presentation.event, onTap.arguments))
                }.getOrDefault(CampaignActionResult.FAILED)
            } ?: CampaignActionResult.FAILED)
        }
        record(CampaignEvent.actionCompleted(presentation.campaign, presentation.setVersion, presentation.trigger, name, result))
        if (result != CampaignActionResult.COMPLETED) return
        update { it.updating(presentation.campaign) { record -> record.copy(actionCompletedAt = clock.now()) } }
    }

    public suspend fun answer(presentation: CampaignPresentation, choice: String) {
        if (!CampaignSurvey.isChoice(choice, presentation.values) || !close(presentation)) return
        record(CampaignEvent("survey_answered", mapOf(
            "campaign" to CampaignValue.of(presentation.campaign),
            "set_version" to CampaignValue.of(presentation.setVersion),
            "choice" to CampaignValue.of(choice),
        )))
        record(CampaignEvent.tapped(presentation.campaign, presentation.setVersion, presentation.trigger, "action"))
        complete(presentation)
    }

    public suspend fun dismiss(presentation: CampaignPresentation, via: CampaignDismissal) {
        if (!close(presentation)) return
        record(CampaignEvent.dismissed(presentation.campaign, presentation.setVersion, presentation.trigger, via))
        update { it.updating(presentation.campaign) { record -> record.copy(dismissedAt = clock.now()) } }
    }

    private fun close(presentation: CampaignPresentation): Boolean {
        val current = presentingFlow.value ?: return false
        if (current.id != presentation.id) return false
        return presentingFlow.compareAndSet(current, null)
    }

    public val paywallDeclines: Int get() = state?.paywallDeclines ?: 0

    private suspend fun update(change: (CampaignHistory) -> CampaignHistory) = mutex.withLock {
        val current = state ?: return@withLock
        val next = current.copy(history = change(current.history))
        state = next
        storage.saveState(next)
    }

    public fun <V> offer(placement: CampaignPlacement<V>): CampaignOffer<V>? {
        val presentation = presentingFlow.value ?: return null
        if (presentation.placement != placement.name) return null
        val values = runCatching { placement.decode(presentation.values) }.getOrNull() ?: return null
        return CampaignOffer(
            presentation = presentation,
            values = values,
            tap = { scope.launch { tap(presentation) } },
            dismiss = { via -> scope.launch { dismiss(presentation, via) } },
            answer = { choice -> scope.launch { answer(presentation, choice) } },
        )
    }

    public suspend fun presentForDebug(campaign: String): Boolean {
        prepare()
        val set = set ?: return false
        val found = set.campaigns.firstOrNull { it.id == campaign } ?: return false
        val now = clock.now()
        val input = CampaignDecisionInput(
            set = set, registry = registry, fetchedAt = now, now = now, context = context, person = person(),
            daysSinceFirstSeen = 0, history = CampaignHistory(), sessionShown = 0, event = ObservedEvent("debug"),
            texts = texts, imagesReady = imageCache.snapshot(), params = params,
        )
        val values = CampaignRules.resolveValues(found, input) ?: return false
        presentingFlow.value = CampaignPresentation(
            id = UUID.randomUUID().toString(), campaign = found.id, setVersion = set.version, trigger = "debug",
            placement = found.placement, values = values, event = input.event, onTap = found.onTap,
        )
        return true
    }

    public suspend fun carryOverDismissal(campaign: String, at: Long) {
        prepare()
        update { history ->
            val current = history.record(campaign).dismissedAt ?: Long.MIN_VALUE
            if (at > current) history.updating(campaign) { it.copy(dismissedAt = at) } else history
        }
    }

    public suspend fun resetState(parts: Set<CampaignStatePart>) {
        prepare()
        mutex.withLock {
            val current = state ?: return@withLock
            var next = current
            if (CampaignStatePart.COUNTS in parts) {
                next = next.copy(history = CampaignHistory(), paywallDeclines = 0)
                sessionShown = 0
            }
            if (CampaignStatePart.SIDES in parts) next = next.copy(sides = emptyMap())
            if (CampaignStatePart.SET in parts) {
                set = null
                lastLoad = null
                next = next.copy(etag = null, fetchedAt = null, staleReportedVersion = null, reportedRejections = emptySet())
                storage.saveSet("")
            }
            if (CampaignStatePart.FIRST_LAUNCH in parts) {
                next = next.copy(firstSeenAt = clock.now(), lastAppVersion = null, sessionNumber = 0, lastBackgroundAt = null)
            }
            state = next
            storage.saveState(next)
        }
    }

    public val loadResult: String? get() = lastLoad?.result?.code

    public val fetchedAt: Long? get() = state?.fetchedAt

    public val etag: String? get() = state?.etag

    public val history: CampaignHistory get() = state?.history ?: CampaignHistory()

    public val sides: Map<String, CampaignSide> get() = state?.sides ?: emptyMap()

    private fun days(start: Long, end: Long): Int {
        val zone = context.timeZone
        val from = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        val to = Instant.ofEpochMilli(end).atZone(zone).toLocalDate()
        return maxOf(0, ChronoUnit.DAYS.between(from, to).toInt())
    }
}

public enum class CampaignStatePart { COUNTS, SIDES, SET, FIRST_LAUNCH }

private const val SCREEN_VIEWED = "screen_viewed"
private const val SESSION_STARTED = "session_started"
private const val APP_UPDATED = "app_updated"
private val KEPT_UNTIL_A_SET = setOf(SESSION_STARTED, APP_UPDATED)
private const val FETCH_WAIT_MS = 1000L
private const val VISIT_GAP_MS = 30 * 60_000L

private inline fun <T> catching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
