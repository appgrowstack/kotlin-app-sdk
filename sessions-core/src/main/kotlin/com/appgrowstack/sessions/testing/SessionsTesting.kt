package com.appgrowstack.sessions.testing

import com.appgrowstack.environment.AppEnvironment

import com.appgrowstack.sessions.SessionBatch
import com.appgrowstack.sessions.SessionClock
import com.appgrowstack.sessions.SessionDeviceInfo
import com.appgrowstack.sessions.SessionEvent
import com.appgrowstack.sessions.SessionIdGenerator
import com.appgrowstack.sessions.SessionLiveConnection
import com.appgrowstack.sessions.SessionLiveListener
import com.appgrowstack.sessions.SessionLiveOffer
import com.appgrowstack.sessions.SessionLiveTransport
import com.appgrowstack.sessions.SessionReplaySegment
import com.appgrowstack.sessions.SessionReplaySink
import com.appgrowstack.sessions.SessionReplayUpload
import com.appgrowstack.sessions.SessionReplayUploadReply
import com.appgrowstack.sessions.SessionPlatform
import com.appgrowstack.sessions.SessionScreen
import com.appgrowstack.sessions.SessionSink
import com.appgrowstack.sessions.SessionSinkReply
import com.appgrowstack.sessions.SessionStateStore
import com.appgrowstack.sessions.SessionStoredState
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

public class FakeSessionClock(start: Long = 1_795_230_000_000) : SessionClock {
    private val millis = AtomicLong(start)
    override fun nowMs(): Long = millis.get()
    public fun advance(ms: Long) { millis.addAndGet(ms) }
    public fun set(nowMs: Long) { millis.set(nowMs) }
}

public class SequenceSessionIds : SessionIdGenerator {
    private val sessions = AtomicInteger()
    private val installs = AtomicInteger()
    override fun makeSessionId(): String = "ses_test" + sessions.incrementAndGet().toString().padStart(16, '0')
    override fun makeInstallId(): String = "install-" + installs.incrementAndGet().toString().padStart(4, '0')
}

public class InMemorySessionStateStore(initial: SessionStoredState? = null) : SessionStateStore {
    @Volatile public var stored: SessionStoredState? = initial
        private set
    @Volatile private var hang = false
    override fun load(): SessionStoredState? = stored
    override fun save(state: SessionStoredState) { stored = state }
    override fun setHangMarker(on: Boolean) { hang = on }
    override fun hangMarker(): Boolean = hang
}

public class RecordingSessionSink : SessionSink {
    public val batches: MutableList<SessionBatch> = CopyOnWriteArrayList()
    private val replies = ConcurrentLinkedQueue<SessionSinkReply>()
    @Volatile public var failing: Boolean = false

    public fun enqueue(reply: SessionSinkReply) { replies.add(reply) }

    override fun send(batch: SessionBatch): SessionSinkReply {
        if (failing) throw IllegalStateException("offline")
        batches.add(batch)
        return replies.poll() ?: SessionSinkReply.Accepted()
    }

    public val events: List<Pair<String, SessionEvent>> get() = batches.flatMap { b -> b.events.map { b.session.sessionId to it } }
}

public class RecordingSessionReplaySink : SessionReplaySink {
    public val uploads: MutableList<SessionReplayUpload> = CopyOnWriteArrayList()
    private val replies = ConcurrentLinkedQueue<SessionReplayUploadReply>()
    @Volatile public var failing: Boolean = false

    public fun enqueue(reply: SessionReplayUploadReply) { replies.add(reply) }

    override fun upload(segment: SessionReplayUpload): SessionReplayUploadReply {
        if (failing) throw IllegalStateException("offline")
        uploads.add(segment)
        return replies.poll() ?: SessionReplayUploadReply.UPLOADED
    }

    public val segments: List<SessionReplaySegment> get() = uploads.map { SessionReplaySegment.decode(it.bytes) }
}

public class RecordingLiveTransport(private val openAtOnce: Boolean = true) : SessionLiveTransport {
    public val texts: MutableList<String> = CopyOnWriteArrayList()
    public val binaries: MutableList<ByteArray> = CopyOnWriteArrayList()
    public val offers: MutableList<SessionLiveOffer> = CopyOnWriteArrayList()
    @Volatile public var listener: SessionLiveListener? = null
        private set
    @Volatile public var closed: Boolean = false
        private set

    override fun open(offer: SessionLiveOffer, listener: SessionLiveListener): SessionLiveConnection {
        offers.add(offer)
        this.listener = listener
        closed = false
        if (openAtOnce) listener.opened()
        return object : SessionLiveConnection {
            override fun sendText(text: String): Boolean { texts.add(text); return true }
            override fun sendBinary(bytes: ByteArray): Boolean { binaries.add(bytes); return true }
            override fun close() { closed = true }
        }
    }

    public fun connect() { listener?.opened() }

    public fun receive(text: String) { listener?.message(text) }
}

public val DirectExecutor: Executor = Executor { it.run() }

public fun SessionDeviceInfo.Companion.test(installId: String? = null, uid: String? = null, platform: SessionPlatform = SessionPlatform.ANDROID): SessionDeviceInfo =
    SessionDeviceInfo(
        installId = installId, uid = uid, platform = platform, appVersion = "1.8.0", build = "42", environment = AppEnvironment(AppEnvironment.Reason.DEBUGGABLE),
        lang = "ja", region = "JP", timeZone = "Asia/Tokyo", osVersion = "15", deviceModel = "Pixel 9",
        screen = SessionScreen(393.0, 852.0, 3.0),
    )
