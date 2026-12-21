package com.appgrowstack.sessions

import java.io.File
import java.security.SecureRandom

public enum class SessionDiagnosticKind(public val wire: String) {
    HANG("hang"),
    CPU_EXCEPTION("cpu_exception"),
    LAUNCH("launch"),
    CRASH("crash"),
    ;

    public companion object {
        public fun of(wire: String?): SessionDiagnosticKind? = entries.firstOrNull { it.wire == wire }
    }
}

public data class SessionDiagnostic(
    val id: String,
    val kind: SessionDiagnosticKind,
    val installId: String,
    val platform: SessionPlatform,
    val appVersion: String,
    val build: String,
    val osVersion: String,
    val deviceModel: String,
    val sdkVersion: String,
    val appBinary: String?,
    val periodFrom: Long,
    val periodTo: Long,
    val sessionId: String? = null,
    val stackTrim: String = "none",
    val stack: Map<String, Any?>,
    val meta: Map<String, Any?>? = null,
) {
    public fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id,
        "kind" to kind.wire,
        "install_id" to installId,
        "platform" to platform.wire,
        "app_version" to appVersion,
        "build" to build,
        "os_version" to osVersion,
        "device_model" to deviceModel,
        "sdk_version" to sdkVersion,
        "period_from" to periodFrom,
        "period_to" to periodTo,
        "stack_trim" to stackTrim,
        "stack" to stack,
    ).apply {
        appBinary?.let { put("app_binary", it) }
        sessionId?.let { put("session_id", it) }
        meta?.takeIf { it.isNotEmpty() }?.let { put("meta", it) }
    }

    public fun jsonText(): String = SessionJson.encode(toJson())

    public companion object {
        public fun fromJson(json: Map<String, Any?>): SessionDiagnostic = SessionDiagnostic(
            id = json["id"] as String,
            kind = SessionDiagnosticKind.of(json["kind"] as String?) ?: error("unknown kind"),
            installId = json["install_id"] as String,
            platform = SessionPlatform.entries.first { it.wire == json["platform"] },
            appVersion = json["app_version"] as String,
            build = json["build"] as String,
            osVersion = json["os_version"] as String,
            deviceModel = json["device_model"] as String,
            sdkVersion = json["sdk_version"] as String,
            appBinary = json["app_binary"] as String?,
            periodFrom = json["period_from"].asLong(),
            periodTo = json["period_to"].asLong(),
            sessionId = json["session_id"] as String?,
            stackTrim = json["stack_trim"] as String? ?: "none",
            stack = json["stack"].asMap(),
            meta = (json["meta"] as Map<*, *>?)?.entries?.associate { (k, v) -> k.toString() to v },
        )

        private val random = SecureRandom()
        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

        public fun makeId(): String = "dgn_" + (1..20).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
    }
}

public enum class SessionCrashExit(public val wire: String) {
    CRASH("crash"),
    CRASH_NATIVE("crash_native"),
    ANR("anr"),
    ;

    public companion object {
        public fun of(wire: String?): SessionCrashExit? = entries.firstOrNull { it.wire == wire }

        public fun ofReason(reason: String): SessionCrashExit? = when (reason) {
            "REASON_CRASH" -> CRASH
            "REASON_CRASH_NATIVE" -> CRASH_NATIVE
            "REASON_ANR" -> ANR
            else -> null
        }
    }
}

public data class SessionCrashReport(
    val exit: SessionCrashExit,
    val atMs: Long,
    val exception: String? = null,
    val cause: String? = null,
    val signal: Int? = null,
    val frames: List<String> = emptyList(),
    val sessionId: String? = null,
    val appVersion: String? = null,
    val build: String? = null,
) {
    public fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>("exit" to exit.wire, "at" to atMs, "frames" to frames).apply {
        exception?.let { put("exception", it) }
        cause?.let { put("cause", it) }
        signal?.let { put("signal", it) }
        sessionId?.let { put("session_id", it) }
        appVersion?.let { put("app_version", it) }
        build?.let { put("build", it) }
    }

    public companion object {
        public fun fromJson(json: Map<String, Any?>): SessionCrashReport = SessionCrashReport(
            exit = SessionCrashExit.of(json["exit"] as String?) ?: error("unknown exit"),
            atMs = json["at"].asLong(),
            exception = json["exception"] as String?,
            cause = json["cause"] as String?,
            signal = (json["signal"] as Number?)?.toInt(),
            frames = (json["frames"] as List<*>?)?.map { it.toString() } ?: emptyList(),
            sessionId = json["session_id"] as String?,
            appVersion = json["app_version"] as String?,
            build = json["build"] as String?,
        )
    }
}

public data class SessionCrashExitRecord(
    val reason: String,
    val timestampMs: Long,
    val status: Int,
    val trace: String? = null,
)

public object SessionCrashRules {
    public const val MAX_FRAMES: Int = 64
    public const val MAX_FRAME_CHARS: Int = 300
    public const val MAX_NAME_CHARS: Int = 200
    public const val FIRST_LOOK_BACK_MS: Long = 7L * 24 * 3_600_000

    public fun fromThrowable(error: Throwable, atMs: Long, sessionId: String?): SessionCrashReport {
        val chain = generateSequence(error) { e -> e.cause?.takeIf { it !== e } }.take(16).toList()
        val root = chain.last()
        return SessionCrashReport(
            exit = SessionCrashExit.CRASH,
            atMs = atMs,
            exception = error.javaClass.name.take(MAX_NAME_CHARS),
            cause = if (root === error) null else root.javaClass.name.take(MAX_NAME_CHARS),
            frames = root.stackTrace.take(MAX_FRAMES).map(::frameText),
            sessionId = sessionId,
        )
    }

    public fun frameText(e: StackTraceElement): String {
        val where = when {
            e.isNativeMethod -> "Native Method"
            e.fileName != null && e.lineNumber >= 0 -> "${e.fileName}:${e.lineNumber}"
            e.fileName != null -> e.fileName
            else -> "Unknown Source"
        }
        return "${e.className}.${e.methodName}($where)".take(MAX_FRAME_CHARS)
    }

    private val NATIVE_FRAME = Regex("""^native: #\d+ pc ([0-9a-fA-F]+)\s+(\S+)(?:\s+\((.+?)\))?""")

    public fun anrMainFrames(trace: String): List<String> {
        val lines = trace.lineSequence().iterator()
        var inMain = false
        val out = mutableListOf<String>()
        while (lines.hasNext() && out.size < MAX_FRAMES) {
            val line = lines.next()
            if (!inMain) {
                if (line.startsWith("\"main\"")) inMain = true
                continue
            }
            if (line.isBlank()) break
            val text = line.trim()
            when {
                text.startsWith("at ") -> out += text.removePrefix("at ").take(MAX_FRAME_CHARS)
                text.startsWith("native: #") -> NATIVE_FRAME.find(text)?.let { m ->
                    val lib = m.groupValues[2].substringAfterLast('/')
                    val symbol = m.groupValues[3]
                    out += (if (symbol.isNotEmpty()) "$lib ($symbol)" else "$lib +0x${m.groupValues[1].trimStart('0').ifEmpty { "0" }}").take(MAX_FRAME_CHARS)
                }
            }
        }
        return out
    }

    public fun fromExit(exit: SessionCrashExitRecord): SessionCrashReport? {
        val kind = SessionCrashExit.ofReason(exit.reason) ?: return null
        return SessionCrashReport(
            exit = kind,
            atMs = exit.timestampMs,
            signal = if (kind == SessionCrashExit.CRASH_NATIVE && exit.status > 0) exit.status else null,
            frames = if (kind == SessionCrashExit.ANR) exit.trace?.let(::anrMainFrames).orEmpty() else emptyList(),
        )
    }

    public fun newExits(exits: List<SessionCrashExitRecord>, seenUpToMs: Long?, nowMs: Long, javaCrashReported: Boolean): List<SessionCrashExitRecord> {
        val after = seenUpToMs ?: (nowMs - FIRST_LOOK_BACK_MS)
        return exits
            .filter { it.timestampMs > after && SessionCrashExit.ofReason(it.reason) != null }
            .filter { !(javaCrashReported && it.reason == "REASON_CRASH") }
            .sortedBy { it.timestampMs }
    }

    public fun stack(frames: List<String>): Map<String, Any?> {
        var chain: Map<String, Any?>? = null
        for (frame in frames.take(MAX_FRAMES).asReversed()) {
            chain = linkedMapOf<String, Any?>("symbol" to frame).apply { chain?.let { put("subFrames", listOf(it)) } }
        }
        val thread = linkedMapOf<String, Any?>("threadAttributed" to true, "callStackRootFrames" to listOfNotNull(chain))
        return linkedMapOf("callStackPerThread" to true, "callStacks" to listOf(thread))
    }

    public fun meta(report: SessionCrashReport): Map<String, Any?> = linkedMapOf<String, Any?>("exit" to report.exit.wire).apply {
        report.exception?.let { put("exception", it.take(MAX_NAME_CHARS)) }
        report.cause?.let { put("cause", it.take(MAX_NAME_CHARS)) }
        report.signal?.let { put("signal", it) }
    }
}

public enum class SessionDiagnosticReply { STORED, DROPPED }

public fun interface SessionDiagnosticSink {
    public fun send(diagnostic: SessionDiagnostic): SessionDiagnosticReply
}

public class SessionDiagnosticOutbox(
    public val sink: SessionDiagnosticSink,
    directory: File,
    public val maxFiles: Int = 20,
    public val maxAgeMs: Long = 7L * 24 * 3_600_000,
    private val clock: SessionClock = SystemSessionClock,
) {
    public val directory: File = File(directory, "sessions/diagnostics")
    private val files = SessionDiagnosticFiles(this.directory, maxFiles)
    private val recovered by lazy { files.recover() }

    @Synchronized
    public fun add(diagnostic: SessionDiagnostic) {
        recovered
        runCatching { files.add(diagnostic, clock.nowMs()) }
    }

    @Synchronized
    public fun waitingIds(): List<String> {
        recovered
        return files.waiting().map(SessionDiagnosticFiles::id)
    }

    @Synchronized
    public fun flush() {
        recovered
        val now = clock.nowMs()
        for (name in files.waiting()) {
            if (now - SessionDiagnosticFiles.addedAt(name) > maxAgeMs) {
                files.remove(name)
                continue
            }
            val diagnostic = files.read(name) ?: continue
            files.startSending(name)
            try {
                sink.send(diagnostic)
            } catch (e: Exception) {
                files.keepForLater(name)
                return
            }
            files.sent(name)
        }
    }
}

internal class SessionDiagnosticFiles(private val directory: File, private val maxFiles: Int) {
    fun recover() {
        for (name in names()) {
            when {
                name.endsWith(READING) || name.endsWith(KEPT + RETRIED + SENDING) -> remove(name)
                name.endsWith(KEPT + SENDING) -> rename(name, name.removeSuffix(SENDING) + RETRIED)
            }
        }
    }

    fun add(diagnostic: SessionDiagnostic, atMs: Long) {
        directory.mkdirs()
        File(directory, "$atMs-${diagnostic.id}$KEPT").writeText(diagnostic.jsonText())
        val waiting = waiting()
        waiting.take(maxOf(0, waiting.size - maxFiles)).forEach(::remove)
    }

    fun waiting(): List<String> =
        names().filter { it.endsWith(KEPT) || it.endsWith(KEPT + RETRIED) }.sortedWith(compareBy(::addedAt, { it }))

    fun read(name: String): SessionDiagnostic? {
        if (!rename(name, name + READING)) return null
        val file = File(directory, name + READING)
        val diagnostic = if (file.length() > MAX_FILE_BYTES) null else {
            runCatching { SessionDiagnostic.fromJson(SessionJson.parse(file.readText()).asMap()) }.getOrNull()
        }
        if (diagnostic == null) remove(name + READING)
        return diagnostic
    }

    fun startSending(name: String) { rename(name + READING, name + SENDING) }

    fun keepForLater(name: String) { rename(name + SENDING, name) }

    fun sent(name: String) { remove(name + SENDING) }

    fun remove(name: String) { File(directory, name).delete() }

    private fun rename(name: String, other: String): Boolean = File(directory, name).renameTo(File(directory, other))

    private fun names(): List<String> = directory.list()?.toList() ?: emptyList()

    companion object {
        private const val KEPT = ".json"
        private const val READING = ".reading"
        private const val SENDING = ".sending"
        private const val RETRIED = ".retried"
        private const val MAX_FILE_BYTES = 256L * 1024

        fun addedAt(name: String): Long = name.substringBefore('-').toLongOrNull() ?: 0L

        fun id(name: String): String = name.substringAfter('-').substringBefore('.')
    }
}

public class SessionCrashStore(directory: File) {
    private val dir = File(directory, "sessions")
    private val crash = File(dir, "crash.json")
    private val reading = File(dir, "crash.json.reading")
    private val seen = File(dir, "crash-exits-seen")

    public fun write(report: SessionCrashReport) {
        dir.mkdirs()
        crash.writeText(SessionJson.encode(report.toJson()))
    }

    @Synchronized
    public fun take(): SessionCrashReport? {
        reading.delete()
        if (!crash.renameTo(reading)) return null
        val report = runCatching { SessionCrashReport.fromJson(SessionJson.parse(reading.readText()).asMap()) }.getOrNull()
        reading.delete()
        return report
    }

    @Synchronized
    public fun seenUpToMs(): Long? = runCatching { seen.readText().trim().toLong() }.getOrNull()

    @Synchronized
    public fun markSeen(upToMs: Long) {
        dir.mkdirs()
        seen.writeText(upToMs.toString())
    }
}
