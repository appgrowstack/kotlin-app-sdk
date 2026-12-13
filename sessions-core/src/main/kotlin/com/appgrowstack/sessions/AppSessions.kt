package com.appgrowstack.sessions

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.max

public class AppSessions(
    public val sink: SessionSink,
    private val deviceInfo: () -> SessionDeviceInfo,
    private val store: SessionStateStore,
    private val clock: SessionClock = SystemSessionClock,
    private val ids: SessionIdGenerator = RandomSessionIds,
    configuration: Configuration = Configuration(),
    private val sender: Executor = Executors.newSingleThreadExecutor { Thread(it, "app-sessions.sender").apply { isDaemon = true } },
    public val replay: SessionReplayRecorder? = null,
    private val liveTransport: SessionLiveTransport? = null,
) {
    public data class Configuration(
        val keepProps: Map<String, List<String>> = emptyMap(),
        val marks: SessionMarkRules = SessionMarkRules.STANDARD,
        val flushIntervalMs: Long = 30_000,
        val maxPendingEvents: Int = 5000,
        val maxOutboxBatches: Int = 200,
        val maxEventsPerBatch: Int = 500,
        val backHintMs: Long = 1000,
        val liveFlushIntervalMs: Long = 5_000,
    )

    private val lock = Any()
    public var configuration: Configuration = configuration
        private set
    private var state = SessionStoredState()
    private var started = false
    private var backgroundAt: Long? = null
    private var lastFlushAt = 0L
    private var flushing = false
    private var dirty = false
    private var disabled = false
    private var window: SessionRect
    private var navigator = Navigator()
    private val stack = mutableListOf<String>()
    private var rage: RageDetector
    private var backHint: Pair<SessionBackVia, Long>? = null
    private var dismissByAppAt: Long? = null
    private var lastScreen: String? = null
    private val scrolls = sortedMapOf<String, SessionRules.ScrollDepth>()
    private val noCaptureHolds = mutableSetOf<NoCaptureHold>()

    private var lastFingerprint: String? = null
    private val deadCandidates = mutableListOf<DeadCandidate>()
    private val afterTaps = mutableListOf<SessionRules.After>()
    private var counts = ReplayCounts()
    private val frameCost = SessionReplayFrameCost()
    private val pace = SessionReplayPace()
    private var stoppedForSession: SessionReplayStopReason? = null
    private var paused: SessionReplayStopReason? = null
    private var stoppedToReport: SessionReplayStopReason? = null
    private var segmentWaiting = false
    private var live: SessionLiveLink? = null

    public var replayStopsOnSlowFrames: Boolean
        get() = synchronized(lock) { frameCost.stopP95Ms != null }
        set(value) = synchronized(lock) { frameCost.stopP95Ms = if (value) STOP_P95_MS else null }

    @Volatile public var network: SessionNetwork = SessionNetwork.UNMETERED

    init {
        val screen = deviceInfo().screen
        window = SessionRect(0.0, 0.0, screen.w, screen.h)
        rage = RageDetector(window.size)
    }

    @Volatile public var replayMode: SessionReplayMode = SessionReplayMode.BUFFER
        private set

    public val currentSessionId: String? get() = synchronized(lock) { state.open?.device?.sessionId }
    public val currentSessionStartedAt: Long? get() = synchronized(lock) { state.open?.device?.startedAt }
    public val previousSessionStartedAt: Long? get() = synchronized(lock) { state.lastClosed?.device?.startedAt }
    public val currentScreen: String? get() = synchronized(lock) { navigator.current }
    public val isCapturing: Boolean get() = synchronized(lock) { capturingNow() && lastFingerprint != null }

    public val replayActive: Boolean get() = synchronized(lock) { capturingNow() }

    public val replayStopped: SessionReplayStopReason? get() = synchronized(lock) { stoppedForSession ?: paused }

    public var replayLowPower: Boolean
        get() = synchronized(lock) { pace.lowPower }
        set(value) = synchronized(lock) { pace.lowPower = value }

    public val replayGaps: SessionReplayShots.Gaps
        get() = synchronized(lock) {
            val link = live
            if (link != null && link.open) {
                SessionReplayShots.Gaps(minOf(1000L, link.frameIntervalMs), pace.eventGapMs(live = true, nowMs = clock.nowMs()))
            } else {
                SessionReplayShots.Gaps(pace.intervalMs(live = false), pace.eventGapMs(live = false, nowMs = clock.nowMs()))
            }
        }

    public fun uploadToken(sessionId: String): String? = synchronized(lock) { replayRecord(sessionId)?.uploadToken }

    public val liveOpen: Boolean get() = synchronized(lock) { live?.open == true }
    public val noCaptureHeld: Boolean get() = synchronized(lock) { noCaptureHolds.isNotEmpty() }
    public val waitingBatches: Int get() = synchronized(lock) { state.outbox.size + if (state.open?.pending?.isNotEmpty() == true) 1 else 0 }

    public fun start(exit: SessionExitInfo = SessionExitInfo.NONE) {
        synchronized(lock) {
            if (!closePreviousLocked(exit)) return
            begin(state.lastClosed?.reason ?: SessionEndReason.UNKNOWN, state.lastClosed?.device?.sessionId)
            save()
        }
        flush()
    }

    public fun closePrevious(exit: SessionExitInfo = SessionExitInfo.NONE) {
        synchronized(lock) {
            if (!closePreviousLocked(exit)) return
            state = state.copy(running = false)
            save()
        }
        flush()
    }

    private fun closePreviousLocked(exit: SessionExitInfo): Boolean {
        if (started) return false
        started = true
        current = this
        state = store.load() ?: SessionStoredState()
        val hung = store.hangMarker()
        store.setHangMarker(false)
        val open = state.open
        if (open != null) {
            val lastKind = if (hung) "hang" else open.lastKind
            val exitReason = when (val exits = exit.exits) {
                null -> exit.exitReason
                else -> SessionRules.previousExit(exits, open.device.startedAt, exit.currentPid, exit.currentProcessName)?.reason
            }
            val decision = SessionRules.endReason(
                SessionRules.EndInput(
                    platform = open.device.info.platform, androidApi = exit.androidApi, previousRecord = true,
                    runningFlag = state.running, lastEvent = lastKind, metricKitCrash = exit.metricKitCrash,
                    exitReason = exitReason, crashHandler = state.crashRecorded,
                ),
            )
            close(open, open.lastT, decision.reason, lastKind, state.running, open.scrolls)
        }
        state = state.copy(crashRecorded = false)
        replay?.let { recorder ->
            val kept = state.replays.map { it.sessionId }.toSet()
            recorder.sessionIds().filter { it !in kept }.forEach(recorder::removeSession)
            recorder.sweep(clock.nowMs(), sendingIds())
        }
        return true
    }

    public fun enterBackground() {
        synchronized(lock) {
            if (state.open == null || backgroundAt != null) return
            closeRage()
            val now = clock.nowMs()
            val at = t(now)
            val front = state.open?.foregroundMsAt(at)
            record(SessionEvent.Background(at, front))
            state = state.copy(open = state.open?.copy(foregroundMs = front, foregroundSince = null))
            backgroundAt = now
            state = state.copy(running = false)
            live?.close()
            deadCandidates.clear()
            afterTaps.clear()
            lastFingerprint = null
            if (replay?.closeOpen() == true) segmentClosed(t(now))
            save()
        }
        flush()
    }

    public fun enterForeground() {
        synchronized(lock) {
            if (!started) return
            val now = clock.nowMs()
            expireIfTimedOut(now)
            if (state.open == null) {
                val resumed = backgroundAt != null
                begin(state.lastClosed?.reason ?: SessionEndReason.UNKNOWN, state.lastClosed?.device?.sessionId)
                lastScreen?.let { enterScreen(it, if (resumed) SessionScreenVia.UNKNOWN else SessionScreenVia.LAUNCH) }
            } else if (backgroundAt != null) {
                backgroundAt = null
                record(SessionEvent.Foreground(t(now)))
                state = state.copy(running = true, open = state.open?.copy(foregroundSince = t(now)))
            } else {
                return
            }
            save()
        }
        flush()
    }

    private fun expireIfTimedOut(now: Long) {
        val open = state.open ?: return
        val at = backgroundAt ?: return
        if (now - at < SessionRules.BACKGROUND_TIMEOUT_MS) return
        val endT = maxOf(0, at - open.device.startedAt)
        close(open, endT, SessionEndReason.BACKGROUND_TIMEOUT, "background", false, pendingScrolls(endT))
        save()
    }

    public fun tick() {
        val due = synchronized(lock) {
            val open = state.open
            if (open == null || backgroundAt != null) return
            val now = t(clock.nowMs())
            rage.expire(now)?.let(::recordRage)
            resolveDead(now)
            if (replay?.closeIfDue(open.device.sessionId, now) == true) segmentClosed(now)
            if (dirty) save()
            val interval = if (live?.open == true) configuration.liveFlushIntervalMs else configuration.flushIntervalMs
            clock.nowMs() - lastFlushAt >= interval && (state.open?.pending?.isNotEmpty() == true || segmentWaiting)
        }
        if (due) flush()
    }

    public fun screen(name: String, op: SessionRules.NavigationOp? = null, by: SessionBackVia? = null): Unit = synchronized(lock) {
        val now = clock.nowMs()
        expireIfTimedOut(now)
        lastScreen = name
        if (state.open == null || name == navigator.current) return
        val move = op ?: when {
            navigator.current == null -> SessionRules.NavigationOp.LAUNCH
            stack.size >= 2 && stack[stack.size - 2] == name -> SessionRules.NavigationOp.POP
            else -> SessionRules.NavigationOp.PUSH
        }
        leaveScreen(now)
        var via = by
        val hint = backHint
        val goingBack = move == SessionRules.NavigationOp.POP || move == SessionRules.NavigationOp.DISMISS
        if (via == null && goingBack && hint != null && now - hint.second <= configuration.backHintMs) via = hint.first
        backHint = null
        val byApp = goingBack && dismissByAppAt?.let { now - it <= configuration.backHintMs } == true
        dismissByAppAt = null
        val events = navigator.move(SessionRules.NavigationStep(t(now), move, name, via))
        when (move) {
            SessionRules.NavigationOp.LAUNCH, SessionRules.NavigationOp.TAB -> { stack.clear(); stack.add(name) }
            SessionRules.NavigationOp.PUSH, SessionRules.NavigationOp.SHEET -> stack.add(name)
            SessionRules.NavigationOp.POP, SessionRules.NavigationOp.DISMISS -> {
                if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                if (stack.lastOrNull() != name) { if (stack.isEmpty()) stack.add(name) else stack[stack.lastIndex] = name }
            }
        }
        for (event in events) {
            when (event) {
                is SessionRules.NavigationEvent.Screen ->
                    record(SessionEvent.Screen(event.t, event.screen, event.via, window.w, window.h, window.size.orientation))
                is SessionRules.NavigationEvent.Back -> record(SessionEvent.Back(event.t, event.screen, event.via))
                is SessionRules.NavigationEvent.QuickBack -> if (!byApp) record(SessionEvent.QuickBack(event.t, event.screen, event.ms))
            }
        }
    }

    public fun noteDismissByApp(): Unit = synchronized(lock) { dismissByAppAt = clock.nowMs() }

    public fun noteBack(via: SessionBackVia): Unit = synchronized(lock) { backHint = via to clock.nowMs() }

    public fun updateWindow(frame: SessionRect): Unit = synchronized(lock) {
        if (frame.w <= 0 || frame.h <= 0) return
        window = frame
        rage.window = frame.size
    }

    public fun tap(x: Double, y: Double, window: SessionRect? = null, target: String? = null): Unit = synchronized(lock) {
        if (state.open == null || backgroundAt != null) return
        if (window != null) updateWindow(window)
        val now = t(clock.nowMs())
        val frame = this.window
        val position = SessionRules.normalizeTap(x, y, frame)
        record(SessionEvent.Tap(now, position.x, position.y, screenName, target))
        rage.add(SessionRules.Tap(now, x - frame.x, y - frame.y))?.let(::recordRage)
        val fingerprint = lastFingerprint
        if (fingerprint != null && capturingNow()) deadCandidates.add(DeadCandidate(now, position.x, position.y, screenName, fingerprint))
    }

    public fun scroll(sample: SessionRules.ScrollSample, list: String? = null): Unit = synchronized(lock) {
        if (state.open == null) return
        val key = list ?: ""
        val previous = scrolls[key]
        val rows = listOfNotNull(previous?.maxRow, sample.row)
        val depth = SessionRules.ScrollDepth(max(previous?.maxRatio ?: 0, sample.ratio), rows.maxOrNull())
        if (depth != previous) {
            scrolls[key] = depth
            dirty = true
        }
    }

    public fun scrollRow(row: Int, list: String): Unit = synchronized(lock) {
        if (state.open == null || row < 0) return
        val previous = scrolls[list]
        val depth = SessionRules.ScrollDepth(previous?.maxRatio ?: 0, max(previous?.maxRow ?: row, row))
        if (depth != previous) {
            scrolls[list] = depth
            dirty = true
        }
    }

    public fun keyboard(shown: Boolean): Unit = synchronized(lock) {
        expireIfTimedOut(clock.nowMs())
        if (state.open == null) return
        record(SessionEvent.Keyboard(t(clock.nowMs()), shown))
    }

    public fun observe(name: String, props: Map<String, SessionValue?> = emptyMap(), source: SessionRules.EventSource? = null): Unit = synchronized(lock) {
        expireIfTimedOut(clock.nowMs())
        if (name == "screen_viewed") {
            val screen = (props["screen"] as? SessionValue.Text)?.value
            if (screen != null && SCREEN_NAME.matches(screen)) screen(screen)
        }
        if (state.open == null) return
        val now = t(clock.nowMs())
        val from = source ?: if (name in SessionRules.COMMON_CATALOG) SessionRules.EventSource.COMMON else SessionRules.EventSource.APP
        val kept = SessionRules.keepProps(from, name, props, configuration.keepProps)
        val limited = kept.props.toSortedMap().entries.take(32).associate { it.key to it.value }
        record(SessionEvent.App(now, name, limited, kept.propsDropped))
        configuration.marks.mark(name, props, now)?.let(::record)
    }

    public fun mark(kind: SessionMarkKind, ref: String, side: String? = null): Unit = synchronized(lock) {
        expireIfTimedOut(clock.nowMs())
        if (state.open == null || ref.isEmpty()) return
        record(SessionEvent.Mark(t(clock.nowMs()), kind, ref.take(80), side))
    }

    public fun hang(startedAtMs: Long, ms: Long): Unit = synchronized(lock) {
        store.setHangMarker(false)
        if (state.open == null || ms < 2000) return
        record(SessionEvent.Hang(t(startedAtMs), ms))
        save()
    }

    public fun recordUncaughtCrash(): Unit = synchronized(lock) {
        state = state.copy(crashRecorded = true)
        save()
    }

    public fun crashReport(error: Throwable): SessionCrashReport {
        val open = state.open?.device
        return SessionCrashRules.fromThrowable(error, clock.nowMs(), open?.sessionId)
            .copy(appVersion = open?.info?.appVersion, build = open?.info?.build)
    }

    public fun crashDiagnostic(report: SessionCrashReport, id: String = SessionDiagnostic.makeId(), appBinary: String? = null): SessionDiagnostic = synchronized(lock) {
        val info = deviceInfo()
        val installId = (info.installId ?: state.installId ?: ids.makeInstallId()).lowercase()
        if (state.installId == null) {
            state = state.copy(installId = installId)
            save()
        }
        SessionDiagnostic(
            id = id, kind = SessionDiagnosticKind.CRASH, installId = installId, platform = info.platform,
            appVersion = report.appVersion ?: info.appVersion, build = (report.build ?: info.build).take(32),
            osVersion = info.osVersion.take(64).ifEmpty { "unknown" }, deviceModel = info.deviceModel.take(64).ifEmpty { "unknown" },
            sdkVersion = info.sdkVersion, appBinary = appBinary?.take(128), periodFrom = report.atMs, periodTo = report.atMs,
            sessionId = report.sessionId, stack = SessionCrashRules.stack(report.frames), meta = SessionCrashRules.meta(report),
        )
    }

    public fun previousSessionCrashReported() {
        synchronized(lock) {
            val closed = state.lastClosed ?: return
            val decision = SessionRules.endReason(
                SessionRules.EndInput(
                    platform = closed.device.info.platform, previousRecord = true, runningFlag = closed.runningFlag,
                    lastEvent = closed.lastKind, lateMetricKitCrash = true,
                ),
            )
            val revised = decision.revised ?: return
            if (revised == closed.reason) return
            appendToOutbox(SessionBatch(closed.device, closed.nextSeq, listOf(SessionEvent.End(closed.endT, revised, closed.foregroundMs))))
            state = state.copy(lastClosed = closed.copy(nextSeq = closed.nextSeq + 1, reason = revised))
            save()
        }
        flush()
    }

    public fun holdNoCapture(): NoCaptureHold = synchronized(lock) {
        NoCaptureHold { hold -> synchronized(lock) { noCaptureHolds.remove(hold) } }.also { noCaptureHolds.add(it) }
    }

    public fun replayImage(w: Int, h: Int, masked: Boolean, fingerprint: String, mainMs: Double, mime: String, encode: () -> ByteArray) {
        val recorder = replay ?: return
        val (id, t, link) = synchronized(lock) {
            if (!capturingNow()) return
            val t = t(clock.nowMs())
            if (!noteFrame(t, mainMs)) return
            Triple(state.open!!.device.sessionId, t, live)
        }
        val changed = recorder.wantsImage(id, fingerprint, t)
        val forLive = link != null && link.wantsFrame() && (changed || link.needsImage)
        val bytes = if (changed || forLive) {
            runCatching { encode() }.getOrNull() ?: return
        } else {
            null
        }
        val frame = if (bytes != null) SessionReplayFrame.Image(t, w, h, masked, mime, bytes) else SessionReplayFrame.Same(t, w, h, masked)
        val added = recorder.add(id, frame, fingerprint)
        if (bytes != null && forLive) link?.frame(t, w, h, masked, mime, bytes)
        synchronized(lock) {
            if (state.open?.device?.sessionId != id) return
            if (bytes != null) counts.captured++ else counts.same++
            pace.sent(if (changed && bytes != null) bytes.size.toLong() else 0L, clock.nowMs())
            lastFingerprint = fingerprint
            if (deadCandidates.isNotEmpty()) afterTaps.add(SessionRules.After(t, SessionRules.AfterKind.FRAME, fingerprint))
            resolveDead(t)
            afterAdd(added, t)
        }
    }

    public fun replayBlank(w: Int, h: Int, reason: SessionBlankReason, mainMs: Double = 0.0) {
        val recorder = replay ?: return
        val (id, t) = synchronized(lock) {
            if (!capturingNow()) return
            val t = t(clock.nowMs())
            if (!noteFrame(t, mainMs)) return
            state.open!!.device.sessionId to t
        }
        val added = recorder.add(id, SessionReplayFrame.Blank(t, w, h, reason), null)
        synchronized(lock) {
            if (state.open?.device?.sessionId != id) return
            when (reason) {
                SessionBlankReason.MASKING_FAILED -> counts.maskingFailed++
                SessionBlankReason.NO_CAPTURE -> counts.noCapture++
                SessionBlankReason.SECURE -> counts.secure++
                SessionBlankReason.UNSUPPORTED -> Unit
            }
            lastFingerprint = null
            afterAdd(added, t)
        }
    }

    public fun replayPaused(reason: SessionReplayStopReason?): Unit = synchronized(lock) {
        if (paused == reason) return
        paused = reason
        if (reason != null) stoppedToReport = reason
    }

    public fun flush() {
        sender.execute { sendAll() }
    }

    private fun sendAll() {
        synchronized(lock) {
            if (flushing) return
            flushing = true
            lastFlushAt = clock.nowMs()
            batchPending()
            save()
        }
        try {
            while (true) {
                val batch = synchronized(lock) { state.outbox.firstOrNull() } ?: break
                val reply = try {
                    sink.send(batch)
                } catch (_: Exception) {
                    break
                }
                synchronized(lock) {
                    val same = { b: SessionBatch -> b.session.sessionId == batch.session.sessionId }
                    state = state.copy(outbox = state.outbox.filterNot { same(it) && it.seq == batch.seq })
                    val current = batch.session.sessionId == state.open?.device?.sessionId
                    when (reply) {
                        is SessionSinkReply.Accepted -> {
                            accepted(batch, reply, current)
                            reply.keepProps?.let { configuration = configuration.copy(keepProps = it) }
                        }
                        SessionSinkReply.Disabled -> {
                            state = state.copy(outbox = state.outbox.filterNot(same))
                            dropReplay(batch.session.sessionId)
                            if (current) {
                                disabled = true
                                state = state.copy(open = state.open?.copy(pending = emptyList()))
                                live?.close()
                            }
                        }
                    }
                    save()
                }
            }
            uploadSegments()
        } finally {
            synchronized(lock) { flushing = false }
        }
    }

    private fun uploadSegments() {
        val recorder = replay ?: return
        synchronized(lock) {
            segmentWaiting = false
            val current = state.open?.device?.sessionId
            val kept = state.replays.filter { it.sessionId == current || recorder.segments(it.sessionId).isNotEmpty() }
            if (kept.size != state.replays.size) {
                state = state.copy(replays = kept)
                save()
            }
        }
        while (true) {
            val kind = network.current()
            if (kind == SessionNetworkKind.NONE) return
            val (record, seq) = synchronized(lock) { nextUpload(recorder, kind) } ?: return
            val bytes = recorder.read(record.sessionId, seq)
            if (bytes == null) {
                synchronized(lock) { recorder.remove(record.sessionId, seq) }
                continue
            }
            val reply = try {
                recorder.sink.upload(SessionReplayUpload(record.sessionId, seq, record.installId, record.uploadToken, bytes))
            } catch (_: Exception) {
                return
            }
            synchronized(lock) {
                when (reply) {
                    SessionReplayUploadReply.UPLOADED -> {
                        recorder.remove(record.sessionId, seq)
                        if (kind == SessionNetworkKind.METERED) state = state.copy(meteredBytes = state.meteredBytes + bytes.size)
                    }
                    SessionReplayUploadReply.REJECTED -> recorder.remove(record.sessionId, seq)
                    SessionReplayUploadReply.FORBIDDEN -> {
                        recorder.removeSession(record.sessionId)
                        updateReplay(record.sessionId) { it.copy(mode = SessionReplayMode.NONE, uploadToken = null) }
                        if (record.sessionId == state.open?.device?.sessionId) replayMode = SessionReplayMode.NONE
                    }
                }
                save()
            }
        }
    }

    private fun nextUpload(recorder: SessionReplayRecorder, kind: SessionNetworkKind): Pair<SessionReplayRecord, Int>? {
        val day = clock.nowMs() / 86_400_000
        if (state.meteredDay != day) state = state.copy(meteredDay = day, meteredBytes = 0)
        for (record in state.replays) {
            val seq = recorder.segments(record.sessionId).firstOrNull() ?: continue
            when (SessionReplayUploadRules.step(record, kind, state.meteredBytes, recorder.size(record.sessionId, seq), recorder.limits.meteredDailyBytes)) {
                SessionReplayUploadRules.Step.SEND -> return record to seq
                SessionReplayUploadRules.Step.SKIP_SESSION -> continue
                SessionReplayUploadRules.Step.STOP -> return null
            }
        }
        return null
    }

    private val screenName: String get() = navigator.current ?: "unknown"

    private fun t(now: Long): Long {
        val start = state.open?.device?.startedAt ?: return 0
        return max(0, now - start)
    }

    private fun begin(previousEnd: SessionEndReason, previousId: String?) {
        val now = clock.nowMs()
        val info = deviceInfo()
        val installId = (info.installId ?: state.installId ?: ids.makeInstallId()).lowercase()
        val device = SessionDevice(ids.makeSessionId(), now, installId, info)
        val first = !state.hadSession
        state = state.copy(
            installId = installId, hadSession = true, running = true,
            open = SessionEvent.Start(0, previousEnd, previousId, first).let { start ->
                OpenSessionRecord(device, 0, "start", 0, listOf(start), priorityEvents = listOf(start))
            },
        )
        disabled = false
        backgroundAt = null
        dismissByAppAt = null
        replayMode = SessionReplayMode.BUFFER
        live?.close()
        live = null
        lastFingerprint = null
        deadCandidates.clear()
        afterTaps.clear()
        counts = ReplayCounts()
        frameCost.reset()
        pace.reset()
        stoppedForSession = null
        stoppedToReport = null
        replay?.let {
            it.begin(device.sessionId)
            state = state.copy(replays = state.replays + SessionReplayRecord(device.sessionId, now, installId))
        }
        navigator = Navigator()
        stack.clear()
        scrolls.clear()
        backHint = null
        rage = RageDetector(window.size)
        save()
    }

    private fun close(open: OpenSessionRecord, endT: Long, reason: SessionEndReason, lastKind: String?, runningFlag: Boolean, scrolls: List<SessionEvent.Scroll>) {
        val front = open.foregroundMsAt(endT)
        val end = SessionEvent.End(endT, reason, front)
        var pending = open.pending
        if (!disabled) pending = pending + listOfNotNull(replayStats(endT)) + scrolls.map { it.copy(t = endT) } + end
        state = state.copy(open = open.copy(pending = pending))
        batchPending()
        val next = state.open?.nextSeq ?: open.nextSeq
        state = state.copy(open = null, lastClosed = ClosedSessionRecord(open.device, next, endT, reason, lastKind, runningFlag, front))
        closeReplay(open, end)
        lastFingerprint = null
        deadCandidates.clear()
        afterTaps.clear()
    }

    private fun closeReplay(open: OpenSessionRecord, end: SessionEvent.End) {
        val recorder = replay ?: return
        val id = open.device.sessionId
        val reason = end.reason
        live?.close()
        recorder.closeOpen()
        val hits = SessionRules.priorityHits(open.priorityEvents + end)
        val crashed = reason == SessionEndReason.CRASHED || reason == SessionEndReason.HUNG || reason == SessionEndReason.KILLED
        if (hits.isNotEmpty() || crashed) updateReplay(id) { it.copy(priority = true) }
        val record = replayRecord(id)
        if (record == null || !record.sends) dropReplay(id)
        else segmentWaiting = true
    }

    private fun leaveScreen(now: Long) {
        closeRage()
        if (navigator.current == null) return
        pendingScrolls(t(now)).forEach(::record)
        scrolls.clear()
    }

    private fun enterScreen(name: String, via: SessionScreenVia) {
        val now = t(clock.nowMs())
        navigator.enter(name, now)
        if (stack.isEmpty()) stack.add(name)
        record(SessionEvent.Screen(now, name, via, window.w, window.h, window.size.orientation))
    }

    private fun pendingScrolls(at: Long): List<SessionEvent.Scroll> {
        val screen = navigator.current ?: return emptyList()
        return scrolls.map { (key, depth) -> SessionEvent.Scroll(at, screen, key.ifEmpty { null }, depth.maxRatio, depth.maxRow) }
    }

    private fun closeRage() { rage.finish()?.let(::recordRage) }

    private fun recordRage(found: SessionRules.Rage) {
        record(SessionEvent.Rage(found.t, found.x, found.y, found.count, screenName))
    }

    private fun record(event: SessionEvent) {
        if (disabled) return
        val open = state.open ?: return
        var pending = open.pending + event
        if (pending.size > configuration.maxPendingEvents) pending = pending.takeLast(configuration.maxPendingEvents)
        val relevant = forPriority(event)
        val priorityEvents = if (relevant) (open.priorityEvents + event).takeLast(MAX_PRIORITY_EVENTS) else open.priorityEvents
        state = state.copy(open = open.copy(pending = pending, lastKind = event.kind, lastT = max(open.lastT, event.t), priorityEvents = priorityEvents))
        dirty = true
        if (deadCandidates.isNotEmpty()) {
            when (event) {
                is SessionEvent.Screen -> afterTaps.add(SessionRules.After(event.t, SessionRules.AfterKind.SCREEN))
                is SessionEvent.App -> afterTaps.add(SessionRules.After(event.t, SessionRules.AfterKind.EVENT))
                else -> Unit
            }
        }
        live?.event(event)
        if (relevant) checkPriority()
    }

    private class DeadCandidate(val t: Long, val x: Int, val y: Int, val screen: String, val fingerprint: String)

    private class ReplayCounts {
        var captured = 0
        var same = 0
        var maskingFailed = 0
        var noCapture = 0
        var secure = 0
        val mainMs = mutableListOf<Double>()
        val empty: Boolean get() = captured + same + maskingFailed + noCapture + secure == 0
    }

    private fun capturingNow(): Boolean =
        replay != null && state.open != null && backgroundAt == null && !disabled && replayMode != SessionReplayMode.NONE &&
            stoppedForSession == null && paused == null

    private fun replayRecord(id: String): SessionReplayRecord? = state.replays.firstOrNull { it.sessionId == id }

    private fun updateReplay(id: String, change: (SessionReplayRecord) -> SessionReplayRecord) {
        state = state.copy(replays = state.replays.map { if (it.sessionId == id) change(it) else it })
    }

    private fun sendingIds(): Set<String> = state.replays.filter { it.sends }.map { it.sessionId }.toSet()

    private fun dropReplay(id: String) {
        replay?.removeSession(id)
        state = state.copy(replays = state.replays.filterNot { it.sessionId == id })
    }

    private fun accepted(batch: SessionBatch, reply: SessionSinkReply.Accepted, current: Boolean) {
        val id = batch.session.sessionId
        if (replay == null) {
            if (current && reply.replay != null && replayMode != SessionReplayMode.NONE) replayMode = reply.replay
        } else {
            updateReplay(id) { record ->
                var r = record
                if (batch.seq == 0 || reply.uploadToken != null) r = r.copy(answered = true)
                if (reply.uploadToken != null) r = r.copy(uploadToken = reply.uploadToken)
                if (reply.replay != null && r.mode != SessionReplayMode.NONE) r = r.copy(mode = reply.replay)
                r
            }
            val record = replayRecord(id)
            if (record?.mode == SessionReplayMode.NONE) {
                replay.removeSession(id)
                if (current) stopReplay(SessionReplayStopReason.DISABLED)
            }
            if (current && record != null) replayMode = record.mode
            if (record?.sends == true) segmentWaiting = true
        }
        if (current && reply.live != null) openLive(reply.live)
    }

    private fun openLive(offer: SessionLiveOffer) {
        val transport = liveTransport ?: return
        val open = state.open ?: return
        if (live != null || backgroundAt != null || disabled) return
        val link = SessionLiveLink(
            transport, offer, open.device.sessionId,
            hello = { synchronized(lock) { Triple(screenName, window.w, window.h) } },
            nowMs = clock::nowMs,
            onEnd = { ended -> synchronized(lock) { if (live === ended) live = null } },
        )
        live = link
        try {
            link.start()
        } catch (_: Exception) {
            live = null
        }
    }

    private fun noteFrame(t: Long, mainMs: Double): Boolean {
        val recorder = replay ?: return false
        if (t >= recorder.limits.sessionMs) {
            stopReplay(SessionReplayStopReason.SESSION_LIMIT)
            return false
        }
        if (mainMs > 0 && mainMs.isFinite()) {
            if (counts.mainMs.size < 2000) counts.mainMs.add(mainMs)
            pace.spent(mainMs, clock.nowMs())
            if (frameCost.add(mainMs) == SessionReplayFrameCost.Verdict.DEGRADED) {
                stopReplay(SessionReplayStopReason.DEGRADED)
                return false
            }
        }
        return true
    }

    private fun afterAdd(added: SessionReplayRecorder.Added, t: Long) {
        if (added.closed) segmentClosed(t)
        if (added.sessionLimit) stopReplay(SessionReplayStopReason.SESSION_LIMIT)
    }

    private fun segmentClosed(t: Long) {
        val recorder = replay ?: return
        val id = state.open?.device?.sessionId ?: return
        val record = replayRecord(id) ?: return
        if (record.sends) segmentWaiting = true
        else recorder.trim(id, t - recorder.limits.bufferMs)
        if (recorder.sweep(clock.nowMs(), sendingIds()) && record.sends) stopReplay(SessionReplayStopReason.STORAGE)
    }

    private fun stopReplay(reason: SessionReplayStopReason) {
        if (stoppedForSession != null) return
        stoppedForSession = reason
        stoppedToReport = reason
        if (replay?.closeOpen() == true) state.open?.let { segmentClosed(it.lastT) }
    }

    private fun checkPriority() {
        val open = state.open ?: return
        val record = replayRecord(open.device.sessionId) ?: return
        if (record.priority || record.mode == SessionReplayMode.NONE) return
        if (SessionRules.priorityHits(open.priorityEvents).isEmpty()) return
        updateReplay(record.sessionId) { it.copy(priority = true) }
        segmentWaiting = true
    }

    private fun resolveDead(now: Long) {
        if (deadCandidates.isEmpty()) return
        val due = deadCandidates.filter { now > it.t + SessionRules.DEAD_WINDOW_MS }
        if (due.isEmpty()) return
        deadCandidates.removeAll(due)
        val after = afterTaps.toList()
        for (c in due) {
            if (SessionRules.isDead(true, c.t, c.fingerprint, after)) record(SessionEvent.Dead(c.t, c.x, c.y, c.screen))
        }
        val oldest = deadCandidates.minOfOrNull { it.t }
        if (oldest == null) afterTaps.clear() else afterTaps.removeAll { it.t <= oldest }
    }

    private fun replayStats(t: Long): SessionEvent.ReplayStats? {
        if (replay == null) return null
        val c = counts
        val stopped = stoppedToReport
        if (c.empty && stopped == null) return null
        counts = ReplayCounts()
        stoppedToReport = null
        return SessionEvent.ReplayStats(
            t, c.captured, SessionEvent.ReplayStats.Dropped(c.same, c.maskingFailed, c.noCapture, c.secure),
            percentile(c.mainMs, 0.5), percentile(c.mainMs, 0.95), stopped,
        )
    }

    private fun batchPending() {
        if (state.open != null) replayStats(t(clock.nowMs()))?.let(::record)
        val open = state.open ?: return
        if (open.pending.isEmpty()) return
        var seq = open.nextSeq
        open.pending.chunked(max(1, configuration.maxEventsPerBatch)).forEach { chunk ->
            appendToOutbox(SessionBatch(open.device, seq, chunk))
            seq++
        }
        state = state.copy(open = state.open?.copy(pending = emptyList(), nextSeq = seq))
    }

    private fun appendToOutbox(batch: SessionBatch) {
        var outbox = state.outbox + batch
        if (outbox.size > configuration.maxOutboxBatches) outbox = outbox.takeLast(configuration.maxOutboxBatches)
        state = state.copy(outbox = outbox)
    }

    private fun save() {
        val open = state.open
        if (open != null) state = state.copy(open = open.copy(scrolls = pendingScrolls(open.lastT)))
        dirty = try {
            store.save(state)
            false
        } catch (_: Exception) {
            true
        }
    }

    public companion object {
        private val SCREEN_NAME = Regex("^[a-z][a-z0-9_]{0,47}$")
        private const val MAX_PRIORITY_EVENTS = 200

        private fun forPriority(event: SessionEvent): Boolean = when (event) {
            is SessionEvent.Start, is SessionEvent.Rage, is SessionEvent.Dead, is SessionEvent.Hang -> true
            is SessionEvent.Mark -> event.markKind != SessionMarkKind.CAMPAIGN_ELIGIBLE && event.markKind != SessionMarkKind.NOTIFY_OPENED
            is SessionEvent.App -> event.name == "paywall_closed"
            else -> false
        }

        private const val STOP_P95_MS = 100.0

        private fun percentile(values: List<Double>, p: Double): Double {
            if (values.isEmpty()) return 0.0
            val sorted = values.sorted()
            val rank = kotlin.math.ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }

        @Volatile public var current: AppSessions? = null
            private set
    }
}
