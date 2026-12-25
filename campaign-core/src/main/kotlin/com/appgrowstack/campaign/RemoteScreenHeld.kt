package com.appgrowstack.campaign

public data class RemoteScreenHeldKey(val sha256: String, val lang: String, val offering: String?, val surface: String? = null) {
    internal fun differsOnlyInSurface(other: RemoteScreenHeldKey): Boolean = surface != other.surface && copy(surface = other.surface) == other
}

public enum class RemoteScreenHeldMiss(public val code: String) {
    NONE("none"),
    KEY_MISMATCH("key_mismatch"),
    EVICTED("evicted"),
    STALE_SET("stale_set"),
    FAILED("failed"),
    NOT_PREPARED("not_prepared"),
}

public enum class RemoteScreenFallbackReason(public val code: String) {
    NOT_READY("not_ready"),
    FAILED("failed"),
    NO_PRESENTER("no_presenter"),
}

public class RemoteScreenHeld<T : Any> {
    private data class Entry<T>(val key: RemoteScreenHeldKey, val item: T, val order: Int)

    public data class Lent<T>(val item: T?, val miss: RemoteScreenHeldMiss)

    private val entries = mutableListOf<Entry<T>>()
    private val visible = mutableListOf<RemoteScreenHeldKey>()
    private val shown = mutableMapOf<RemoteScreenHeldKey, Int>()
    private val lent = mutableSetOf<RemoteScreenHeldKey>()
    private val gone = mutableMapOf<String, RemoteScreenHeldMiss>()
    private var counter = 0

    public val count: Int get() = synchronized(this) { entries.size }

    public val keys: List<RemoteScreenHeldKey> get() = synchronized(this) { entries.map { it.key } }

    public fun item(key: RemoteScreenHeldKey): T? = synchronized(this) { entries.firstOrNull { it.key == key }?.item }

    public fun isLent(key: RemoteScreenHeldKey): Boolean = synchronized(this) { key in lent }

    public fun timesShown(key: RemoteScreenHeldKey): Int = synchronized(this) { shown[key] ?: 0 }

    public fun seen(key: RemoteScreenHeldKey): Unit = synchronized(this) {
        visible.remove(key)
        visible.add(0, key)
        while (visible.size > LIMIT) visible.removeAt(visible.lastIndex)
    }

    public fun keep(item: T, key: RemoteScreenHeldKey): List<T> = synchronized(this) {
        val dropped = entries.filter { it.key == key }.map { it.item }.toMutableList()
        entries.removeAll { it.key == key }
        counter += 1
        entries += Entry(key, item, counter)
        gone.remove(key.sha256)
        dropped += trim()
        dropped
    }

    public fun lend(key: RemoteScreenHeldKey): Lent<T> = synchronized(this) {
        shown[key] = (shown[key] ?: 0) + 1
        val entry = entries.firstOrNull { it.key == key }
        when {
            entry != null -> {
                lent += key
                Lent(entry.item, RemoteScreenHeldMiss.NONE)
            }
            entries.any { it.key.sha256 == key.sha256 } -> Lent(null, RemoteScreenHeldMiss.KEY_MISMATCH)
            else -> Lent(null, gone[key.sha256] ?: RemoteScreenHeldMiss.NOT_PREPARED)
        }
    }

    public fun lendNew(item: T, key: RemoteScreenHeldKey): List<T> = synchronized(this) {
        lent += key
        keep(item, key)
    }

    public fun giveBack(key: RemoteScreenHeldKey): List<T> = synchronized(this) {
        lent -= key
        trim()
    }

    public fun remove(key: RemoteScreenHeldKey, miss: RemoteScreenHeldMiss? = null): T? = synchronized(this) {
        if (miss != null) gone[key.sha256] = miss
        val index = entries.indexOfFirst { it.key == key }
        if (index < 0) return@synchronized null
        lent -= key
        entries.removeAt(index).item
    }

    public fun dropAll(): List<T> = synchronized(this) { drop(RemoteScreenHeldMiss.EVICTED) { it.key !in lent } }

    public fun keepOnly(sha256s: Set<String>): List<T> = synchronized(this) {
        drop(RemoteScreenHeldMiss.STALE_SET) { it.key.sha256 !in sha256s && it.key !in lent }
    }

    internal fun dropLeft(hasLeft: (T) -> Boolean): List<T> = synchronized(this) {
        drop(RemoteScreenHeldMiss.KEY_MISMATCH) { it.key !in lent && hasLeft(it.item) }
    }

    internal fun dropOtherSurfaces(key: RemoteScreenHeldKey): List<T> = synchronized(this) {
        visible.removeAll { it.differsOnlyInSurface(key) }
        drop(RemoteScreenHeldMiss.KEY_MISMATCH) { it.key.differsOnlyInSurface(key) && it.key !in lent }
    }

    private fun drop(miss: RemoteScreenHeldMiss, isGone: (Entry<T>) -> Boolean): List<T> {
        val dropped = entries.filter(isGone)
        entries.removeAll(isGone)
        dropped.forEach { gone[it.key.sha256] = miss }
        return dropped.map { it.item }
    }

    private fun rank(entry: Entry<T>): Triple<Int, Int, Int> {
        val seenAt = visible.indexOf(entry.key).let { if (it < 0) Int.MAX_VALUE else it }
        return Triple(seenAt, -(shown[entry.key] ?: 0), -entry.order)
    }

    private fun trim(): List<T> {
        val dropped = mutableListOf<T>()
        while (entries.size > LIMIT) {
            val worst = entries.filter { it.key !in lent }.maxWithOrNull(compareBy<Entry<T>>({ rank(it).first }, { rank(it).second }, { rank(it).third }))
                ?: break
            entries.remove(worst)
            gone[worst.key.sha256] = RemoteScreenHeldMiss.EVICTED
            dropped += worst.item
        }
        return dropped
    }

    public companion object {
        public const val LIMIT: Int = 3
    }
}
