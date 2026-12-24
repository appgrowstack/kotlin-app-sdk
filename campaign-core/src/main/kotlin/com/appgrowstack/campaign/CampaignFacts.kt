package com.appgrowstack.campaign

import java.util.concurrent.ConcurrentHashMap

public class CampaignFacts {
    private val local = ConcurrentHashMap<String, () -> CampaignValue?>()
    private val reads = ConcurrentHashMap<String, suspend () -> CampaignValue?>()
    private val kept = ConcurrentHashMap<String, CampaignValue>()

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

    private suspend fun readAgain(names: List<String>) {
        for (name in names) {
            val value = reads[name]?.invoke()
            if (!reads.containsKey(name)) continue
            if (value == null) kept.remove(name) else kept[name] = value
        }
    }
}
