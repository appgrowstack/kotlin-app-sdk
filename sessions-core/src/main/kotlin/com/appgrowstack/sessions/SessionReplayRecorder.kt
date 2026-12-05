package com.appgrowstack.sessions

import java.io.File

public class SessionReplayRecorder(
    directory: File,
    public val sink: SessionReplaySink,
    public val limits: Limits = Limits(),
) {
    public data class Limits(
        val segmentMs: Long = 60_000,
        val segmentImageBytes: Int = 900 * 1024,
        val segmentFrames: Int = SessionReplaySegment.MAX_FRAMES,
        val totalBytes: Long = 50L * 1024 * 1024,
        val maxAgeMs: Long = 7L * 24 * 60 * 60 * 1000,
        val sessionMs: Long = 30L * 60 * 1000,
        val sessionBytes: Long = 20L * 1024 * 1024,
        val bufferMs: Long = 60_000,
        val meteredDailyBytes: Long = 3L * 1024 * 1024,
    )

    public val directory: File = File(directory, "sessions/replay")

    private val lock = Any()
    private var sessionId: String? = null
    private var nextSeq = 0
    private val frames = mutableListOf<SessionReplayFrame>()
    private var openImageBytes = 0
    private var sessionBytes = 0L
    private var lastFingerprint: String? = null
    private val closedTo = sortedMapOf<Int, Long>()
    private var wroteUnreported = false

    internal data class Added(val closed: Boolean, val sessionLimit: Boolean)

    internal fun begin(id: String): Unit = synchronized(lock) {
        writeOpen()
        wroteUnreported = false
        sessionId = id
        nextSeq = 0
        sessionBytes = 0
        lastFingerprint = null
        closedTo.clear()
    }

    internal fun wantsImage(id: String, fingerprint: String, t: Long): Boolean = synchronized(lock) {
        if (id != sessionId) return false
        if (frames.isNotEmpty() && (t - frames.first().t >= limits.segmentMs || frames.size >= limits.segmentFrames)) writeOpen()
        frames.isEmpty() || lastFingerprint == null || fingerprint != lastFingerprint
    }

    internal fun add(id: String, frame: SessionReplayFrame, fingerprint: String?): Added = synchronized(lock) {
        if (id != sessionId) return Added(false, false)
        append(frame, fingerprint)
        val closed = wroteUnreported
        wroteUnreported = false
        Added(closed, sessionBytes + openImageBytes > limits.sessionBytes)
    }

    private fun append(frame: SessionReplayFrame, fingerprint: String?) {
        if (frames.isNotEmpty() && (frame.t - frames.first().t >= limits.segmentMs || frames.size >= limits.segmentFrames)) writeOpen()
        if (frame is SessionReplayFrame.Image) {
            if (frame.bytes.size > limits.segmentImageBytes) return
            if (openImageBytes + frame.bytes.size > limits.segmentImageBytes) writeOpen()
        }
        if (frame is SessionReplayFrame.Same && frames.isEmpty()) return
        frames.add(frame)
        if (frame is SessionReplayFrame.Image) openImageBytes += frame.bytes.size
        lastFingerprint = if (frame is SessionReplayFrame.Blank) null else fingerprint
        if (frames.size >= limits.segmentFrames) writeOpen()
    }

    internal fun closeIfDue(id: String, t: Long): Boolean = synchronized(lock) {
        if (id != sessionId || frames.isEmpty() || t - frames.first().t < limits.segmentMs) return false
        writeOpen().also { wroteUnreported = false }
    }

    internal fun closeOpen(): Boolean = synchronized(lock) { writeOpen().also { wroteUnreported = false } }

    internal fun discardOpen(): Unit = synchronized(lock) {
        frames.clear()
        openImageBytes = 0
        lastFingerprint = null
    }

    public val openFrames: Int get() = synchronized(lock) { frames.size }

    public fun sessionIds(): List<String> = synchronized(lock) {
        directory.listFiles { f -> f.isDirectory }?.map { it.name }?.sorted() ?: emptyList()
    }

    public fun segments(id: String): List<Int> = synchronized(lock) {
        File(directory, id).listFiles { f -> f.name.endsWith(".agsr") }
            ?.mapNotNull { it.name.removeSuffix(".agsr").toIntOrNull() }?.sorted() ?: emptyList()
    }

    public fun totalBytes(): Long = synchronized(lock) { allFiles().sumOf { it.length() } }

    internal fun size(id: String, seq: Int): Long = synchronized(lock) { file(id, seq).length() }

    internal fun read(id: String, seq: Int): ByteArray? = synchronized(lock) {
        runCatching { file(id, seq).takeIf { it.exists() }?.readBytes() }.getOrNull()
    }

    internal fun remove(id: String, seq: Int): Unit = synchronized(lock) {
        file(id, seq).delete()
        if (id == sessionId) closedTo.remove(seq)
        removeIfEmpty(id)
    }

    internal fun removeSession(id: String): Unit = synchronized(lock) {
        if (id == sessionId) {
            frames.clear()
            openImageBytes = 0
            lastFingerprint = null
            closedTo.clear()
        }
        File(directory, id).deleteRecursively()
    }

    internal fun trim(id: String, keepFromT: Long): Unit = synchronized(lock) {
        if (id != sessionId) return
        closedTo.filter { it.value < keepFromT }.keys.toList().forEach {
            file(id, it).delete()
            closedTo.remove(it)
        }
        removeIfEmpty(id)
    }

    internal fun sweep(nowMs: Long, sending: Set<String>): Boolean = synchronized(lock) {
        var tookCurrent = false
        val files = allFiles().toMutableList()
        files.filter { nowMs - it.lastModified() > limits.maxAgeMs }.forEach { f ->
            f.delete()
            files.remove(f)
            if (f.parentFile.name == sessionId) { closedTo.remove(seqOf(f)); tookCurrent = true }
        }
        var total = files.sumOf { it.length() }
        val order = files.sortedWith(compareBy<File>({ it.parentFile.name in sending }, { it.lastModified() }, { it.parentFile.name }, { seqOf(it) }))
        for (f in order) {
            if (total <= limits.totalBytes) break
            total -= f.length()
            f.delete()
            if (f.parentFile.name == sessionId) { closedTo.remove(seqOf(f)); tookCurrent = true }
        }
        sessionIds().forEach(::removeIfEmpty)
        tookCurrent
    }

    private fun file(id: String, seq: Int) = File(File(directory, id), "$seq.agsr")

    private fun seqOf(f: File): Int = f.name.removeSuffix(".agsr").toIntOrNull() ?: -1

    private fun allFiles(): List<File> =
        directory.listFiles { f -> f.isDirectory }?.flatMap { d -> d.listFiles { f -> f.name.endsWith(".agsr") }?.toList() ?: emptyList() } ?: emptyList()

    private fun removeIfEmpty(id: String) {
        if (id == sessionId) return
        val dir = File(directory, id)
        if (dir.listFiles()?.isEmpty() == true) dir.delete()
    }

    private fun writeOpen(): Boolean {
        val id = sessionId ?: return false
        if (frames.isEmpty()) return false
        val segment = SessionReplaySegment(id, nextSeq, frames.toList())
        frames.clear()
        openImageBytes = 0
        nextSeq++
        val bytes = segment.encode()
        if (bytes.size > SessionReplaySegment.MAX_BYTES) return false
        return try {
            val dir = File(directory, id)
            dir.mkdirs()
            val temporary = File(dir, "${segment.seq}.agsr.tmp")
            temporary.writeBytes(bytes)
            val target = file(id, segment.seq)
            if (!temporary.renameTo(target)) {
                target.delete()
                temporary.renameTo(target)
            }
            sessionBytes += bytes.size
            closedTo[segment.seq] = segment.tTo
            wroteUnreported = true
            true
        } catch (_: Exception) {
            false
        }
    }
}
