package com.appgrowstack.campaign

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

public class RemoteScreenPerson internal constructor(internal val version: Int, internal val id: String?) {
    override fun equals(other: Any?): Boolean = other is RemoteScreenPerson && other.version == version && other.id == id

    override fun hashCode(): Int = 31 * version + id.hashCode()

    override fun toString(): String = "RemoteScreenPerson($version)"
}

public class RemoteScreenPeople internal constructor(private val personId: () -> String?) {
    private val versionFlow = MutableStateFlow(0)
    internal val versions: StateFlow<Int> = versionFlow.asStateFlow()

    @Volatile
    internal var onChange: () -> Unit = {}

    @Volatile
    internal var refreshVisible: suspend () -> Unit = {}

    @Volatile
    internal var inlineAgain: (suspend (RemoteScreenRequest, Map<String, CampaignValue>) -> RemoteScreenRequest?)? = null

    internal val current: RemoteScreenPerson get() = RemoteScreenPerson(versionFlow.value, personId())

    internal fun changed() {
        onChange()
        versionFlow.update { it + 1 }
    }
}
