package com.appgrowstack.screens

import kotlinx.serialization.json.JsonPrimitive

public data class ScreenPreparedKey(
    val placement: String,
    val source: String,
    val decision: ScreenDecision.Show,
    val facts: Map<String, JsonPrimitive>,
)

public class ScreenPrepared<T : Any> {
    private data class Entry<T>(val key: ScreenPreparedKey, val item: T, val atMs: Long)

    private val entries = mutableListOf<Entry<T>>()

    public data class Taken<T>(val item: T?, val dropped: List<T>)

    public val count: Int get() = synchronized(entries) { entries.size }

    public fun has(key: ScreenPreparedKey, atMs: Long): Boolean = synchronized(entries) {
        entries.any { it.key == key && fresh(it, atMs) }
    }

    public fun keep(item: T, key: ScreenPreparedKey, atMs: Long): List<T> = synchronized(entries) {
        val dropped = drop { it.key.placement == key.placement || !fresh(it, atMs) }.toMutableList()
        entries += Entry(key, item, atMs)
        while (entries.size > LIMIT) dropped += entries.removeAt(0).item
        dropped
    }

    public fun take(key: ScreenPreparedKey, atMs: Long): Taken<T> = synchronized(entries) {
        val index = entries.indexOfFirst { it.key.placement == key.placement }
        if (index < 0) return@synchronized Taken(null, emptyList())
        val entry = entries.removeAt(index)
        if (entry.key == key && fresh(entry, atMs)) Taken(entry.item, emptyList()) else Taken(null, listOf(entry.item))
    }

    public fun dropAll(): List<T> = synchronized(entries) { drop { true } }

    public fun drop(otherThan: Int): List<T> = synchronized(entries) { drop { it.key.decision.setVersion != otherThan } }

    private fun drop(gone: (Entry<T>) -> Boolean): List<T> {
        val dropped = entries.filter(gone)
        entries.removeAll(gone)
        return dropped.map { it.item }
    }

    private fun fresh(entry: Entry<T>, atMs: Long): Boolean = atMs - entry.atMs < MAX_AGE_MS

    public companion object {
        public const val LIMIT: Int = 2
        public const val MAX_AGE_MS: Long = 180_000
    }
}
