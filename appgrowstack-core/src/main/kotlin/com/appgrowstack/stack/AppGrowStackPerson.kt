package com.appgrowstack.stack

import java.util.concurrent.CopyOnWriteArrayList

internal class AppGrowStackPersonBox(private val storage: AppGrowStackStorage) {
    @Volatile
    internal var id: String? = storage.personId?.let(AppGrowStackIdentity::validPersonId)
        private set
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Synchronized
    internal fun set(next: String?) {
        storage.personId = next
        if (id == next) return
        id = next
        listeners.forEach { it() }
    }

    internal fun listen(listener: () -> Unit) {
        listeners += listener
    }
}

public fun AppGrowStack.onPersonChange(listener: () -> Unit) {
    personBox.listen(listener)
}
