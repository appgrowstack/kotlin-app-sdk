package com.appgrowstack.analytics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

public class AnalyticsBatchSink(
    private val app: String,
    private val endpoint: String,
    directory: File,
    private val context: () -> EnvelopeContext,
    private val authorize: suspend () -> Map<String, String> = { emptyMap() },
    private val uid: () -> String? = { null },
    private val extraProps: () -> Map<String, String> = { emptyMap() },
    private val debug: () -> EnvelopeDebug? = { null },
    private val policy: BatchPolicy = BatchPolicy.STANDARD,
    private val transport: BatchTransport = UrlConnectionBatchTransport(),
    private val makeId: () -> String = { UUID.randomUUID().toString().lowercase() },
    private val now: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : AnalyticsClient {
    private val file = SpoolFile(File(directory, "events.json"))
    private val layout = BatchLayout(policy)
    private val lock = Any()
    private val state = SpoolState(file.load().toMutableList()).also { it.trim(policy.capacity) }

    init {
        require(APP_NAME.matches(app)) { "AnalyticsBatchSink: app は snake_case の短い名前（$app）" }
    }

    override fun track(event: AnalyticsEvent) {
        val device = context()
        val spooled = SpooledEvent(
            id = makeId(),
            name = event.name,
            occurredAt = event.occurredAtMs ?: now(),
            props = props(event, extraProps()),
            appVersion = device.appVersion,
            build = device.build,
            uid = uid(),
            debug = debug(),
        )
        val startsFlush = synchronized(lock) {
            state.events += spooled
            state.trim(policy.capacity)
            state.generation += 1
            if (state.events.size < policy.flushThreshold || state.isAutoFlushPending) {
                false
            } else {
                state.isAutoFlushPending = true
                true
            }
        }
        scope.launch { save() }
        if (startsFlush) {
            scope.launch {
                try {
                    flush()
                } finally {
                    synchronized(lock) { state.isAutoFlushPending = false }
                }
            }
        }
    }

    public val pendingCount: Int get() = synchronized(lock) { state.events.size }

    public suspend fun flush(ignoringInterval: Boolean = false): FlushReport {
        val started = now()
        val claim = synchronized(lock) {
            val receiverWait = state.receiverNotBefore
            val wait = state.notBefore
            when {
                state.isFlushing -> FlushReport.Status.Busy
                receiverWait != null && started < receiverWait -> FlushReport.Status.Throttled(receiverWait)
                !ignoringInterval && wait != null && started < wait -> FlushReport.Status.Throttled(wait)
                else -> {
                    state.isFlushing = true
                    null
                }
            }
        }
        if (claim != null) return FlushReport(claim, 0, 0, pendingCount)

        var delivered = 0
        var discarded = 0
        var status: FlushReport.Status = FlushReport.Status.Emptied
        try {
            while (true) {
                val candidates = synchronized(lock) {
                    val origin = state.events.firstOrNull()?.origin
                    if (origin == null) emptyList() else state.events.take(policy.maxEvents).takeWhile { it.origin == origin }
                }
                val origin = candidates.firstOrNull()?.origin ?: break
                val batch = layout.batch(candidates, layout.header(app, context(), origin, now()))
                if (batch.oversized.isNotEmpty()) {
                    remove(batch.oversized)
                    discarded += batch.oversized.size
                }
                if (batch.included.isEmpty()) continue

                val attempt = now()
                synchronized(lock) { state.notBefore = attempt + policy.minimumIntervalMs }
                val outcome = try {
                    BatchOutcome.of(transport.post(endpoint, batch.body, headers()))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = FlushReport.Status.Deferred(attempt + policy.minimumIntervalMs)
                    break
                }
                when (outcome) {
                    BatchOutcome.Delivered -> {
                        remove(batch.included)
                        delivered += batch.included.size
                    }
                    BatchOutcome.Rejected -> {
                        remove(batch.included)
                        discarded += batch.included.size
                    }
                    is BatchOutcome.RetryLater -> {
                        val until = now() + maxOf(outcome.afterMs ?: 0L, policy.minimumIntervalMs)
                        synchronized(lock) {
                            state.notBefore = until
                            state.receiverNotBefore = until
                        }
                        status = FlushReport.Status.Deferred(until)
                        break
                    }
                }
            }
        } finally {
            synchronized(lock) { state.isFlushing = false }
        }
        save()
        return FlushReport(status, delivered, discarded, pendingCount)
    }

    public suspend fun purge() {
        synchronized(lock) {
            state.events.clear()
            state.notBefore = null
            state.receiverNotBefore = null
            state.generation += 1
        }
        save()
    }

    public suspend fun save() {
        file.persist { synchronized(lock) { state.generation to state.events.toList() } }
    }

    private suspend fun headers(): Map<String, String> = mapOf("Content-Type" to "application/json") + authorize()

    private fun remove(ids: List<String>) {
        val doomed = ids.toSet()
        synchronized(lock) {
            state.events.removeAll { it.id in doomed }
            state.generation += 1
        }
    }

    private companion object {
        val APP_NAME = Regex("[a-z][a-z0-9_]*")

        fun props(event: AnalyticsEvent, extra: Map<String, String>): Map<String, WireValue> {
            val props = event.parameters.mapValues { (_, value) -> WireValue.of(value) }.toMutableMap()
            extra.forEach { (key, value) -> if (value.isNotEmpty() && key !in props) props[key] = WireValue.Text(value) }
            return props
        }
    }
}

internal class SpoolState(val events: MutableList<SpooledEvent>) {
    var generation: Int = 0
    var isFlushing: Boolean = false
    var isAutoFlushPending: Boolean = false
    var notBefore: Long? = null
    var receiverNotBefore: Long? = null

    fun trim(capacity: Int) {
        if (events.size > capacity) events.subList(0, events.size - capacity).clear()
    }
}

internal class SpoolFile(val file: File) {
    private val writing = Mutex()
    private var writtenGeneration: Int? = null

    fun load(): List<SpooledEvent> = SpoolCodec.decode(runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull())

    suspend fun persist(snapshot: () -> Pair<Int, List<SpooledEvent>>) = writing.withLock {
        val (generation, events) = snapshot()
        if (generation == writtenGeneration) return@withLock
        val written = withContext(Dispatchers.IO) {
            runCatching {
                if (events.isEmpty()) {
                    file.delete()
                } else {
                    AtomicFile.write(file, SpoolCodec.encode(events))
                }
            }.isSuccess
        }
        if (written) writtenGeneration = generation
    }
}
