package com.appgrowstack.screens

import kotlinx.serialization.json.JsonPrimitive

public data class ScreenPreparedKey(
    val placement: String,
    val source: String,
    val decision: ScreenDecision.Show,
    val facts: Map<String, JsonPrimitive>,
)

public enum class ScreenPreparedMiss(public val code: String) {
    NONE("none"),
    KEY_MISMATCH("key_mismatch"),
    EXPIRED("expired"),
    EVICTED("evicted"),
    STALE_SET("stale_set"),
    FAILED("failed"),
    NOT_PREPARED("not_prepared"),
}

public class ScreenPrepared<T : Any> {
    private data class Entry<T>(val key: ScreenPreparedKey, val item: T, val atMs: Long)

    private val entries = mutableListOf<Entry<T>>()
    private val gone = mutableMapOf<String, ScreenPreparedMiss>()

    public data class Taken<T>(val item: T?, val miss: ScreenPreparedMiss, val dropped: List<T>)

    public val count: Int get() = synchronized(entries) { entries.size }

    public fun has(key: ScreenPreparedKey, atMs: Long): Boolean = synchronized(entries) {
        entries.any { it.key == key && fresh(it, atMs) }
    }

    public fun keep(item: T, key: ScreenPreparedKey, atMs: Long): List<T> = synchronized(entries) {
        gone.remove(key.placement)
        val dropped = drop(null) { it.key.placement == key.placement }.toMutableList()
        dropped += drop(ScreenPreparedMiss.EXPIRED) { !fresh(it, atMs) }
        entries += Entry(key, item, atMs)
        while (entries.size > LIMIT) {
            val evicted = entries.removeAt(0)
            gone[evicted.key.placement] = ScreenPreparedMiss.EVICTED
            dropped += evicted.item
        }
        dropped
    }

    public fun failed(placement: String): Unit = synchronized(entries) {
        if (entries.none { it.key.placement == placement }) gone[placement] = ScreenPreparedMiss.FAILED
    }

    public fun take(key: ScreenPreparedKey, atMs: Long): Taken<T> = synchronized(entries) {
        val index = entries.indexOfFirst { it.key.placement == key.placement }
        if (index < 0) return@synchronized Taken(null, gone.remove(key.placement) ?: ScreenPreparedMiss.NOT_PREPARED, emptyList())
        val entry = entries.removeAt(index)
        gone.remove(key.placement)
        when {
            entry.key != key -> Taken(null, ScreenPreparedMiss.KEY_MISMATCH, listOf(entry.item))
            !fresh(entry, atMs) -> Taken(null, ScreenPreparedMiss.EXPIRED, listOf(entry.item))
            else -> Taken(entry.item, ScreenPreparedMiss.NONE, emptyList())
        }
    }

    public fun dropAll(): List<T> = synchronized(entries) { drop(ScreenPreparedMiss.EVICTED) { true } }

    public fun drop(otherThan: Int): List<T> = synchronized(entries) {
        drop(ScreenPreparedMiss.STALE_SET) { it.key.decision.setVersion != otherThan }
    }

    private fun drop(miss: ScreenPreparedMiss?, isGone: (Entry<T>) -> Boolean): List<T> {
        val dropped = entries.filter(isGone)
        entries.removeAll(isGone)
        if (miss != null) dropped.forEach { gone[it.key.placement] = miss }
        return dropped.map { it.item }
    }

    private fun fresh(entry: Entry<T>, atMs: Long): Boolean = atMs - entry.atMs < MAX_AGE_MS

    public companion object {
        public const val LIMIT: Int = 2
        public const val MAX_AGE_MS: Long = 180_000
    }
}
