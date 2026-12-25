package com.appgrowstack.campaign

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

internal class KnownFacts(val person: RemoteScreenPerson?, val values: Map<String, CampaignValue>)

public class CampaignFacts {
    private val local = ConcurrentHashMap<String, () -> CampaignValue?>()
    private val reads = ConcurrentHashMap<String, suspend () -> CampaignValue?>()
    private val kept = ConcurrentHashMap<String, CampaignValue>()

    private val reading = Mutex()

    @Volatile
    private var person = 0

    @Volatile
    private var isForgotten = false

    @Volatile
    internal var onChange: suspend () -> Unit = {}

    public fun provide(name: String, read: () -> CampaignValue?) {
        reads.remove(name)
        kept.remove(name)
        local[name] = read
    }

    public fun provideCached(name: String, read: suspend () -> CampaignValue?) {
        local.remove(name)
        reads[name] = read
    }

    public suspend fun invalidate(vararg names: String) {
        readAgain(names.filter(reads::containsKey))
        onChange()
    }

    public suspend fun reload(): Unit = readAgain(reads.keys.toList())

    public val values: Map<String, CampaignValue>
        get() = kept + local.mapNotNull { (name, read) -> read()?.let { name to it } }

    internal fun forget(): Unit = synchronized(kept) {
        person += 1
        kept.clear()
        isForgotten = true
    }

    internal suspend fun current(): Map<String, CampaignValue> {
        if (isForgotten) reading.withLock { while (isForgotten) readForThisPerson() }
        return values
    }

    private suspend fun readForThisPerson() {
        val before = person
        withTimeoutOrNull(READ_WAIT_MILLIS) {
            for (name in reads.keys.toList()) {
                try {
                    readAgain(listOf(name))
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                }
            }
        }
        synchronized(kept) { if (person == before) isForgotten = false }
    }

    private suspend fun readAgain(names: List<String>) {
        for (name in names) {
            val before = person
            val value = reads[name]?.invoke()
            synchronized(kept) {
                if (reads.containsKey(name) && person == before) {
                    if (value == null) kept.remove(name) else kept[name] = value
                }
            }
        }
    }

    private companion object {
        const val READ_WAIT_MILLIS = 3_000L
    }
}
