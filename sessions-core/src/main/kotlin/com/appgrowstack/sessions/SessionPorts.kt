package com.appgrowstack.sessions

import java.io.File
import java.security.SecureRandom
import java.util.UUID

public fun interface SessionClock {
    public fun nowMs(): Long
}

public object SystemSessionClock : SessionClock {
    override fun nowMs(): Long = System.currentTimeMillis()
}

public interface SessionIdGenerator {
    public fun makeSessionId(): String

    public fun makeInstallId(): String
}

public object RandomSessionIds : SessionIdGenerator {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val random = SecureRandom()

    override fun makeSessionId(): String = "ses_" + (1..20).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
    override fun makeInstallId(): String = UUID.randomUUID().toString().lowercase()
}

public data class OpenSessionRecord(
    val device: SessionDevice,
    val nextSeq: Int,
    val lastKind: String,
    val lastT: Long,
    val pending: List<SessionEvent>,
    val scrolls: List<SessionEvent.Scroll> = emptyList(),
    val priorityEvents: List<SessionEvent> = emptyList(),
    val foregroundMs: Long? = 0,
    val foregroundSince: Long? = 0,
) {
    public fun foregroundMsAt(t: Long): Long? {
        val front = foregroundMs ?: return null
        return front + maxOf(0, t - (foregroundSince ?: t))
    }
}

public data class SessionReplayRecord(
    val sessionId: String,
    val startedAt: Long,
    val installId: String,
    val mode: SessionReplayMode = SessionReplayMode.BUFFER,
    val priority: Boolean = false,
    val uploadToken: String? = null,
    val answered: Boolean = false,
) {
    public val sends: Boolean get() = mode != SessionReplayMode.NONE && (mode == SessionReplayMode.RECORD || priority)

    public fun toJson(): Map<String, Any?> = linkedMapOf(
        "session_id" to sessionId, "started_at" to startedAt, "install_id" to installId, "mode" to mode.wire,
        "priority" to priority, "upload_token" to uploadToken, "answered" to answered,
    )

    public companion object {
        public fun fromJson(json: Map<String, Any?>): SessionReplayRecord = SessionReplayRecord(
            json["session_id"] as String, json["started_at"].asLong(), json["install_id"] as String,
            SessionReplayMode.of(json["mode"] as String), json["priority"] == true, json["upload_token"] as String?, json["answered"] == true,
        )
    }
}

public data class ClosedSessionRecord(
    val device: SessionDevice,
    val nextSeq: Int,
    val endT: Long,
    val reason: SessionEndReason,
    val lastKind: String?,
    val runningFlag: Boolean,
    val foregroundMs: Long? = null,
)

public data class SessionStoredState(
    val installId: String? = null,
    val hadSession: Boolean = false,
    val running: Boolean = false,
    val crashRecorded: Boolean = false,
    val open: OpenSessionRecord? = null,
    val lastClosed: ClosedSessionRecord? = null,
    val outbox: List<SessionBatch> = emptyList(),
    val replays: List<SessionReplayRecord> = emptyList(),
    val meteredDay: Long = 0,
    val meteredBytes: Long = 0,
) {
    public fun toJson(): Map<String, Any?> = linkedMapOf(
        "install_id" to installId,
        "had_session" to hadSession,
        "running" to running,
        "crash_recorded" to crashRecorded,
        "open" to open?.let {
            mapOf(
                "device" to it.device.toJson(), "next_seq" to it.nextSeq, "last_kind" to it.lastKind, "last_t" to it.lastT,
                "pending" to it.pending.map(SessionEvent::toJson), "scrolls" to it.scrolls.map(SessionEvent::toJson),
                "priority_events" to it.priorityEvents.map(SessionEvent::toJson),
                "foreground_ms" to it.foregroundMs, "foreground_since" to it.foregroundSince,
            )
        },
        "last_closed" to lastClosed?.let {
            mapOf(
                "device" to it.device.toJson(), "next_seq" to it.nextSeq, "end_t" to it.endT, "reason" to it.reason.wire,
                "last_kind" to it.lastKind, "running_flag" to it.runningFlag, "foreground_ms" to it.foregroundMs,
            )
        },
        "outbox" to outbox.map(SessionBatch::toJson),
        "replays" to replays.map(SessionReplayRecord::toJson),
        "metered_day" to meteredDay,
        "metered_bytes" to meteredBytes,
    )

    public companion object {
        public fun fromJson(json: Map<String, Any?>): SessionStoredState = SessionStoredState(
            installId = json["install_id"] as String?,
            hadSession = json["had_session"] == true,
            running = json["running"] == true,
            crashRecorded = json["crash_recorded"] == true,
            open = (json["open"] as Map<*, *>?)?.let {
                val m = it.asMap()
                OpenSessionRecord(
                    SessionDevice.fromJson(m["device"].asMap()), m["next_seq"].asInt(), m["last_kind"] as String, m["last_t"].asLong(),
                    m["pending"].asList().map { e -> SessionEvent.fromJson(e.asMap()) },
                    (m["scrolls"] as List<*>?)?.map { e -> SessionEvent.fromJson(e.asMap()) as SessionEvent.Scroll } ?: emptyList(),
                    (m["priority_events"] as List<*>?)?.map { e -> SessionEvent.fromJson(e.asMap()) } ?: emptyList(),
                    m["foreground_ms"]?.asLong(), m["foreground_since"]?.asLong(),
                )
            },
            lastClosed = (json["last_closed"] as Map<*, *>?)?.let {
                val m = it.asMap()
                ClosedSessionRecord(
                    SessionDevice.fromJson(m["device"].asMap()), m["next_seq"].asInt(), m["end_t"].asLong(),
                    SessionEndReason.of(m["reason"] as String), m["last_kind"] as String?, m["running_flag"] == true,
                    m["foreground_ms"]?.asLong(),
                )
            },
            outbox = (json["outbox"] as List<*>?)?.map { SessionBatch.fromJson(it.asMap()) } ?: emptyList(),
            replays = (json["replays"] as List<*>?)?.map { SessionReplayRecord.fromJson(it.asMap()) } ?: emptyList(),
            meteredDay = json["metered_day"]?.asLong() ?: 0,
            meteredBytes = json["metered_bytes"]?.asLong() ?: 0,
        )
    }
}

public interface SessionStateStore {
    public fun load(): SessionStoredState?
    public fun save(state: SessionStoredState)
    public fun setHangMarker(on: Boolean)
    public fun hangMarker(): Boolean
}

public class FileSessionStateStore(directory: File) : SessionStateStore {
    public val directory: File = File(directory, "sessions")
    private val file = File(this.directory, "state.json")
    private val hang = File(this.directory, "hang")

    override fun load(): SessionStoredState? = try {
        if (file.exists()) SessionStoredState.fromJson(SessionJson.parse(file.readText()).asMap()) else null
    } catch (_: Exception) {
        null
    }

    @Synchronized
    override fun save(state: SessionStoredState) {
        directory.mkdirs()
        val temporary = File(directory, "state.json.tmp")
        temporary.writeText(SessionJson.encode(state.toJson()))
        if (!temporary.renameTo(file)) {
            file.delete()
            temporary.renameTo(file)
        }
    }

    override fun setHangMarker(on: Boolean) {
        if (on) {
            directory.mkdirs()
            hang.writeText("")
        } else {
            hang.delete()
        }
    }

    override fun hangMarker(): Boolean = hang.exists()
}

public data class SessionExitInfo(
    val metricKitCrash: Boolean = false,
    val exitReason: String? = null,
    val androidApi: Int? = null,
    val exits: List<SessionProcessExit>? = null,
    val currentPid: Int? = null,
    val currentProcessName: String? = null,
) {
    public companion object {
        public val NONE: SessionExitInfo = SessionExitInfo()
    }
}

public data class SessionProcessExit(
    val reason: String,
    val timestampMs: Long,
    val pid: Int,
    val processName: String? = null,
)
