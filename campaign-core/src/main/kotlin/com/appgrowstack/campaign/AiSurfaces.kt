package com.appgrowstack.campaign

import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

public interface AiSurfaceSource {
    public fun person(): String?
    public suspend fun userToken(): String?
    public fun compose(request: AiSurfaceRequest, userToken: String): Flow<ByteArray>
    public suspend fun reportBad(call: String, userToken: String)
}

internal data class AiSurfaceProgress(
    val content: AiSurfaceContent = AiSurfaceContent(AiSurfaceState.LIVE),
    val call: String? = null,
) {
    val isOver: Boolean get() = content.state != AiSurfaceState.LIVE

    fun failed(): AiSurfaceProgress = copy(content = content.copy(state = AiSurfaceState.FAILED))
}

internal class AiSurfaceReading(
    val request: AiSurfaceRequest,
    val progress: StateFlow<AiSurfaceProgress>,
    private val looked: Job,
    private val work: Job,
    private val job: Job,
) {
    val call: String? get() = progress.value.call

    suspend fun awaitLookup(withinMillis: Long) {
        withTimeoutOrNull(withinMillis) { looked.join() }
    }

    fun stop() {
        work.cancel()
        job.cancel()
    }
}

public class AiSurfaces(
    private val source: AiSurfaceSource,
    private val storage: AiSurfaceStorage = MemoryAiSurfaceStorage(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private class Flight(val key: String, val screen: String, val person: String) {
        val progress = MutableStateFlow(AiSurfaceProgress())
        var readers = 0
        lateinit var job: Job
    }

    private sealed interface Found {
        class Kept(val entry: AiSurfaceSaved.Entry) : Found
        class Composing(val flight: Flight) : Found
    }

    private val turn = Mutex()
    private var saved: AiSurfaceSaved? = null
    private val flightsLock = Any()
    private val flights = mutableMapOf<String, Flight>()

    internal fun open(screenSha256: String, request: AiSurfaceRequest, person: String? = person()): AiSurfaceReading {
        val progress = MutableStateFlow(AiSurfaceProgress())
        val looked = Job()
        val work = scope.launch {
            try {
                if (person != null) follow(person, screenSha256, request, progress, looked) else forgetOthers()
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
            }
        }
        val job = scope.launch {
            withTimeoutOrNull(TIMEOUT_MILLIS) { work.join() }
            progress.advance { it.failed() }
            looked.complete()
        }
        job.invokeOnCompletion { work.cancel() }
        return AiSurfaceReading(request, progress, looked, work, job)
    }

    internal suspend fun prepare(screenSha256: String, request: AiSurfaceRequest, person: String? = person()): Boolean {
        val reading = open(screenSha256, request, person)
        return try {
            reading.progress.first { it.isOver }.content.state == AiSurfaceState.DONE
        } finally {
            reading.stop()
        }
    }

    internal fun report(call: String) {
        quietly { source.userToken()?.takeIf { it.isNotEmpty() }?.let { source.reportBad(call, it) } }
    }

    internal fun person(): String? = runCatching { source.person() }.getOrNull()?.takeIf { it.isNotEmpty() }

    internal suspend fun hasFinished(screenSha256: String, request: AiSurfaceRequest): Boolean = turn.withLock {
        val person = person()
        person != null && loaded().takeIf { it.person == person }?.entry(request.key(screenSha256)) != null
    }

    internal fun personChanged() {
        stopOthers(person())
        quietly { forgetOthers() }
    }

    internal fun keepOnly(sha256s: Set<String>) {
        quietly {
            forgetOthers()
            turn.withLock { store(loaded().keepingScreens(sha256s)) }
        }
    }

    private fun quietly(work: suspend () -> Unit) {
        scope.launch {
            try {
                withTimeoutOrNull(TIMEOUT_MILLIS) { work() }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
            }
        }
    }

    private suspend fun follow(person: String, screen: String, request: AiSurfaceRequest, progress: MutableStateFlow<AiSurfaceProgress>, looked: CompletableJob) {
        if (forgetOthers() != person) return
        when (val found = find(screen, request, person)) {
            is Found.Kept -> {
                progress.advance { AiSurfaceProgress(AiSurfaceContent(AiSurfaceState.DONE, found.entry.operations), found.entry.call) }
                looked.complete()
            }
            is Found.Composing -> try {
                looked.complete()
                found.flight.progress.transformWhile { emit(it); !it.isOver }.collect { now -> progress.advance { now } }
            } finally {
                leave(found.flight)
            }
        }
    }

    private suspend fun forgetOthers(): String? = turn.withLock {
        val next = person()
        if (loaded().person != next) store(AiSurfaceSaved(next))
        stopOthers(next)
        next
    }

    private fun stopOthers(person: String?) {
        synchronized(flightsLock) { flights.values.filter { it.person != person }.onEach { flights.remove(it.key) } }.forEach { flight ->
            flight.progress.advance { it.failed() }
            flight.job.cancel()
        }
    }

    private suspend fun find(screen: String, request: AiSurfaceRequest, person: String): Found = turn.withLock {
        val key = request.key(screen)
        val kept = loaded().takeIf { it.person == person }?.entry(key)
        if (kept != null) Found.Kept(kept) else Found.Composing(join(key, screen, request, person))
    }

    private fun join(key: String, screen: String, request: AiSurfaceRequest, person: String): Flight {
        val flight = synchronized(flightsLock) {
            val running = flights[key]?.takeIf { it.person == person }
                ?: Flight(key, screen, person).also {
                    it.job = scope.launch(start = CoroutineStart.LAZY) { compose(it, request) }
                    flights[key] = it
                }
            running.readers += 1
            running
        }
        flight.job.start()
        return flight
    }

    private fun leave(flight: Flight) {
        val isLast = synchronized(flightsLock) {
            flight.readers -= 1
            (flight.readers == 0).also { if (it) flights.remove(flight.key, flight) }
        }
        if (isLast) flight.job.cancel()
    }

    private suspend fun compose(flight: Flight, request: AiSurfaceRequest) {
        val reader = AiSurfaceStreamReader()
        val operations = mutableListOf<JsonObject>()
        try {
            withTimeoutOrNull(TIMEOUT_MILLIS) {
                val token = source.userToken()?.takeIf { it.isNotEmpty() && person() == flight.person } ?: return@withTimeoutOrNull
                source.compose(request, token).takeWhile { bytes ->
                    operations += reader.push(bytes)
                    flight.progress.advance { it.copy(content = it.content.copy(operations = operations.toList()), call = reader.call) }
                    reader.state == AiSurfaceState.LIVE
                }.collect()
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
        }
        val state = reader.end()
        withContext(NonCancellable) {
            turn.withLock {
                val call = reader.call
                if (state == AiSurfaceState.DONE && call != null && person() == flight.person) {
                    val kept = loaded().takeIf { it.person == flight.person } ?: AiSurfaceSaved(flight.person)
                    store(kept.adding(AiSurfaceSaved.Entry(flight.key, flight.screen, call, operations.toList())))
                }
                synchronized(flightsLock) { flights.remove(flight.key, flight) }
            }
            flight.progress.advance { it.copy(content = AiSurfaceContent(state, operations.toList()), call = reader.call) }
        }
    }

    private suspend fun loaded(): AiSurfaceSaved = saved ?: AiSurfaceSaved.parse(
        try {
            storage.load()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        },
    ).also { saved = it }

    private suspend fun store(next: AiSurfaceSaved) {
        if (next == saved) return
        val hadText = saved?.toText() != null
        saved = next
        val text = next.toText()
        if (text == null && !hadText) return
        withContext(NonCancellable) { runCatching { storage.save(text) } }
    }

    private inline fun MutableStateFlow<AiSurfaceProgress>.advance(next: (AiSurfaceProgress) -> AiSurfaceProgress) {
        update { if (it.isOver) it else next(it) }
    }

    public companion object {
        public const val TIMEOUT_MILLIS: Long = 20_000
    }
}
