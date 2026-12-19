package com.appgrowstack.campaign

import kotlinx.coroutines.CancellationException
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
    private val fetcher: CampaignSetFetcher,
    private val texts: (String) -> String? = { null },
    public var isBusy: () -> Boolean = { false },
    private val link: (String) -> Unit = {},
    private val clock: CampaignClock = SystemCampaignClock,
    images: CampaignImagePrefetcher = CampaignImagePrefetcher.Http,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val segments: () -> Set<String> = { emptySet() },
    private val verify: ((String) -> Boolean)? = null,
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

    private val presentingFlow = MutableStateFlow<CampaignPresentation?>(null)

    public val presenting: StateFlow<CampaignPresentation?> = presentingFlow.asStateFlow()

    public var set: CampaignSet? = null
        private set

    private val mutex = Mutex()
    private var state: CampaignStoredState? = null
    private var sessionShown = 0
    private val launchedAt = clock.now()
    private val imageCache = CampaignImageCache(images)
    private val pending = java.util.concurrent.CopyOnWriteArrayList<ObservedEvent>()
    private var waiting: Waiting? = null
    private val launchEvents = java.util.concurrent.CopyOnWriteArrayList<ObservedEvent>()
    private var eventScreen: CampaignPlacementDecision.Show? = null
    private var visiting = false

    @Volatile
    private var currentScreen: String? = null
    private val backgrounds = AtomicInteger()

    @Volatile
    private var backgroundedAt: Long? = null

    @Volatile
    public var screenOpener: ((placement: String, signal: Map<String, CampaignValue>) -> Unit)? = null

    private var lastLoad: LoadReport? = null

    private class Waiting(val campaign: Campaign, val trigger: String)

    private data class LoadReport(val version: Int, val result: CampaignsLoadResult)

    public suspend fun refresh() {
        prepare()
        val fetched = mutex.withLock {
            val current = state ?: return
            val result = try {
                fetcher.fetch(if (set == null) null else current.etag)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                reportLoad(if (set == null) CampaignsLoadResult.NONE else CampaignsLoadResult.CACHED, current)
                return@withLock null
            }
            var next = current
            var loaded: CampaignSet? = null
            var load = if (set == null) CampaignsLoadResult.NONE else CampaignsLoadResult.CACHED
            when (result) {
                CampaignFetchResult.NotModified -> if (set != null) {
                    next = next.copy(fetchedAt = clock.now())
                    load = CampaignsLoadResult.NOT_MODIFIED
                }
                is CampaignFetchResult.Fetched -> if (verify != null && !verify.invoke(result.body)) {
                    next = report(CampaignEvent.rejected("_set", CampaignSetLoader.versionOf(result.body), CampaignRejectReason.BAD_SIGNATURE), next)
                } else when (val read = CampaignSetLoader.load(result.body, registry)) {
                    is CampaignSetLoader.Result.Unusable -> next = report(CampaignEvent.rejected("_set", read.version, read.reason), next)
                    is CampaignSetLoader.Result.Loaded -> {
                        load = CampaignsLoadResult.FETCHED
                        read.rejections.forEach { next = report(CampaignEvent.rejected(it.campaign, read.set.version, it.reason), next) }
                        set = read.set
                        loaded = read.set
                        next = next.copy(etag = result.etag, fetchedAt = clock.now(), staleReportedVersion = null)
                        storage.saveSet(result.body)
                    }
                }
            }
            state = next
            storage.saveState(next)
            reportLoad(load, next)
            loaded
        }
        fetched?.let { imageCache.prefetch(it) }
        deliverPending()
    }

    private suspend fun deliverPending() {
        if (set == null || state?.fetchedAt == null) return
        while (pending.isNotEmpty()) handle(pending.removeAt(0))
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
            storage.loadSet()?.let { text ->
                (CampaignSetLoader.load(text, registry) as? CampaignSetLoader.Result.Loaded)?.let { set = it.set }
            }
            val start = CampaignLaunch.start(stored, context, clock.now())
            start.updatedFrom?.let { from ->
                record(CampaignEvent.appUpdated(from, context.appVersion))
                pending += ObservedEvent("app_updated", mapOf(
                    "from_version" to CampaignValue.of(from), "to_version" to CampaignValue.of(context.appVersion),
                ))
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
        val decides = !event.name.startsWith("survey_")
        val earlier = launchEvents.toList()
        if (decides && set?.let { CampaignRules.remembersInLaunch(it, event) } != false) launchEvents.add(event)
        prepare()
        val selection = mutex.withLock {
            val current = state ?: return
            val set = set ?: return
            val fetchedAt = current.fetchedAt ?: return
            if (!decides) {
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
        if (event.name != "campaign_rejected") {
            record(event)
            return state
        }
        val key = listOf("campaign", "set_version", "reason").joinToString("|") { (event.params[it]?.toJson()?.content).orEmpty() }
        if (key in state.reportedRejections) return state
        record(event)
        return state.copy(reportedRejections = state.reportedRejections + key)
    }

    private sealed interface Handoff {
        class System(val presentation: CampaignPresentation) : Handoff
        class Screen(val opener: (String, Map<String, CampaignValue>) -> Unit, val signal: Map<String, CampaignValue>) : Handoff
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
        while (isBusy() || presentingFlow.value != null) {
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
                val opener = screenOpener ?: return
                val bundle = shown.screen?.let { onHand.screens[it] } ?: return
                eventScreen = CampaignRules.screenShow(shown.campaign, bundle, input(onHand, current, now, event, launchEvents.toList()), shown.params)
                return@withLock Handoff.Screen(opener, event.props)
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
            is Handoff.Screen -> handoff.opener(CampaignSetLoader.ON_EVENT, handoff.signal)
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
        if (set == null || state?.fetchedAt == null) pending += event else handle(event)
    }

    @Volatile
    public var preview: CampaignPreview = CampaignPreview.None

    public suspend fun peek(placement: String): CampaignPlacementDecision = peek(placement, emptyMap())

    public suspend fun peek(placement: String, signal: Map<String, CampaignValue>): CampaignPlacementDecision {
        if (placement == CampaignSetLoader.ON_EVENT) return CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_CAMPAIGN)
        prepare()
        return mutex.withLock {
            val current = state ?: return@withLock CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_SET)
            val set = set ?: return@withLock CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_SET)
            rule(placement, set, current, signal).decision
        }
    }

    private suspend fun rule(placement: String, set: CampaignSet, current: CampaignStoredState, signal: Map<String, CampaignValue> = emptyMap()) =
        CampaignRules.decidePlacement(
            input(set, afterDecline(placement, current), current.fetchedAt ?: clock.now(), ObservedEvent("placement", mapOf("placement" to CampaignValue.of(placement)) + signal), emptyList()),
            placement,
        ) { name -> facts[name]?.let { fact -> catching { fact.read() }.getOrNull() } }

    public suspend fun place(placement: String): CampaignPlacementDecision = place(placement, emptyMap())

    private fun afterDecline(placement: String, state: CampaignStoredState): CampaignStoredState =
        if (placement in CampaignRules.SDK_PLACEMENTS && placement != CampaignSetLoader.ON_EVENT) {
            state.copy(history = state.history.copy(lastPopupAt = state.history.popupBeforeLast))
        } else {
            state
        }

    public suspend fun place(placement: String, signal: Map<String, CampaignValue>): CampaignPlacementDecision {
        if (placement == CampaignSetLoader.ON_EVENT) {
            return mutex.withLock { eventScreen.also { eventScreen = null } } ?: CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_CAMPAIGN)
        }
        prepare()
        return mutex.withLock {
            val current = state ?: return@withLock CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_SET)
            val set = set ?: return@withLock CampaignPlacementDecision.Skip(CampaignPlacementDecision.NO_SET)
            val result = rule(placement, set, current, signal)
            var next = current
            result.records.forEach { next = report(it, next) }
            val now = clock.now()
            for (eligible in result.eligible) {
                if (!context.internalDevice && eligible.campaign !in next.sides) {
                    next = next.copy(sides = next.sides + (eligible.campaign to eligible.side))
                }
                if (eligible.side == CampaignSide.HOLDOUT) {
                    next = next.copy(history = next.history.counting(eligible.campaign, now, context.appVersion))
                }
            }
            state = next
            storage.saveState(next)
            result.decision
        }
    }

    public suspend fun screenShown(campaign: String, placement: String, popup: Boolean, exposed: List<String> = emptyList()) {
        exposed.forEach(params::expose)
        val now = clock.now()
        val opened = placement in CampaignRules.SDK_PLACEMENTS
        update { history ->
            var next = history.counting(campaign, now, context.appVersion)
            if (popup) next = next.popupAt(now)
            if (opened) {
                sessionShown += 1
                next = next.copy(shownAt = next.shownAt.filter { now - it < 2 * 86_400_000L } + now)
            }
            next
        }
    }

    public fun screenPresented(campaign: String, setVersion: Int, placement: String, presented: CampaignScreenPresented) {
        record(CampaignEvent.presented(campaign, setVersion, placement, presented))
    }

    public suspend fun screenClosed(campaign: String, purchased: Boolean) {
        val now = clock.now()
        update { history -> history.updating(campaign) { if (purchased) it.copy(actionCompletedAt = now) else it.copy(dismissedAt = now) } }
    }

    public suspend fun screenClosed(campaign: String, setVersion: Int, placement: String, dismissal: CampaignDismissal?) {
        val now = clock.now()
        record(
            if (dismissal == null) CampaignEvent.actionCompleted(campaign, setVersion, placement, "purchase", CampaignActionResult.COMPLETED)
            else CampaignEvent.dismissed(campaign, setVersion, placement, dismissal),
        )
        update { history -> history.updating(campaign) { if (dismissal == null) it.copy(actionCompletedAt = now) else it.copy(dismissedAt = now) } }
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

    public suspend fun paywallDeclined(): Unit = mutex.withLock {
        val current = state ?: return@withLock
        val next = current.copy(paywallDeclines = current.paywallDeclines + 1)
        state = next
        storage.saveState(next)
    }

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
private const val VISIT_GAP_MS = 30 * 60_000L

private inline fun <T> catching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
