package com.appgrowstack.sessions

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

public sealed interface SessionViewMarkKind {
    public data class Target(val name: String) : SessionViewMarkKind
    public data object Layer : SessionViewMarkKind
    public data object Mask : SessionViewMarkKind
}

public class SessionMarkBoard<Root : Any> {
    public data class Placed<Root : Any>(
        val kind: SessionViewMarkKind,
        val root: Root,
        val bounds: SessionRect,
        val layers: List<String> = emptyList(),
        val order: Long = 0,
    )

    private val placed = ConcurrentHashMap<Any, Placed<Root>>()
    private val composed = AtomicLong()

    public fun put(key: Any, value: Placed<Root>) { placed[key] = value }
    public fun remove(key: Any) { placed.remove(key) }
    public fun nextOrder(): Long = composed.incrementAndGet()

    public fun target(root: Root, x: Double, y: Double): String? {
        val marks = placed.values.filter { it.root === root }.sortedBy { it.order }.mapNotNull { mark ->
            val name = when (val kind = mark.kind) {
                is SessionViewMarkKind.Target -> kind.name
                SessionViewMarkKind.Layer -> null
                SessionViewMarkKind.Mask -> return@mapNotNull null
            }
            SessionRules.TapMark(name, mark.bounds, mark.layers)
        }
        return SessionRules.tapTarget(x, y, marks)
    }

    public fun masks(root: Root): List<SessionRect> =
        placed.values.filter { it.root === root && it.kind == SessionViewMarkKind.Mask }.map { it.bounds }
}
