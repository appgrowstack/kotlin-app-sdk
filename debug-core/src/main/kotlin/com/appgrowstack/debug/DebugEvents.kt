package com.appgrowstack.debug

import kotlinx.serialization.json.JsonPrimitive

public data class DebugLoggedEvent(val name: String, val atMs: Long, val props: Map<String, JsonPrimitive>, val debug: Boolean)

public class DebugEventLog(private val limit: Int = LIMIT) {
    private val items = ArrayDeque<DebugLoggedEvent>()

    public fun add(event: DebugLoggedEvent): Unit = synchronized(items) {
        items.addFirst(event)
        while (items.size > limit) items.removeLast()
    }

    public val events: List<DebugLoggedEvent> get() = synchronized(items) { items.toList() }

    public companion object {
        public const val LIMIT: Int = 50
    }
}

public object DebugEvents {
    public const val OPENED: String = "debug_menu_opened"
    public const val OVERRIDE_CHANGED: String = "debug_override_changed"
    public const val RESET: String = "debug_reset"
    public const val SCENARIO_APPLIED: String = "debug_scenario_applied"
}
