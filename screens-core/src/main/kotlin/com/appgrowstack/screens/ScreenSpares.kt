package com.appgrowstack.screens

public enum class ScreenSpareSlot {
    PRESENTED,
    INLINE,
    ;

    public companion object {
        public fun of(kind: ScreenKind): ScreenSpareSlot = if (kind.isInline) INLINE else PRESENTED
    }
}

public class ScreenSpares<T : Any>(private val make: (ScreenSpareSlot) -> T) {
    private val spares = mutableMapOf<ScreenSpareSlot, T>()

    public data class Taken<T>(val value: T, val warm: Boolean)

    public fun has(slot: ScreenSpareSlot): Boolean = slot in spares

    public fun warm(slot: ScreenSpareSlot) {
        if (slot !in spares) spares[slot] = make(slot)
    }

    public fun take(slot: ScreenSpareSlot): Taken<T> {
        val spare = spares.remove(slot)
        return Taken(spare ?: make(slot), warm = spare != null)
    }
}
