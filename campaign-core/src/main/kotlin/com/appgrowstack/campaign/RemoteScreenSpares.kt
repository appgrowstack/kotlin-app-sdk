package com.appgrowstack.campaign

public enum class RemoteScreenSpareSlot {
    PRESENTED,
    INLINE,
    ;

    public companion object {
        public fun of(kind: RemoteScreenKind): RemoteScreenSpareSlot = if (kind.isInline) INLINE else PRESENTED
    }
}

public class RemoteScreenSpares<T : Any>(private val make: (RemoteScreenSpareSlot) -> T) {
    private val spares = mutableMapOf<RemoteScreenSpareSlot, T>()

    public data class Taken<T>(val value: T, val warm: Boolean)

    public fun has(slot: RemoteScreenSpareSlot): Boolean = slot in spares

    public fun warm(slot: RemoteScreenSpareSlot) {
        if (slot !in spares) spares[slot] = make(slot)
    }

    public fun take(slot: RemoteScreenSpareSlot): Taken<T> {
        val spare = spares.remove(slot)
        return Taken(spare ?: make(slot), warm = spare != null)
    }
}
