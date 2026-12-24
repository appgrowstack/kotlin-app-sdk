package com.appgrowstack.campaign

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.CopyOnWriteArrayList

internal class RequestBook(var requests: Map<String, RemoteScreenRequest> = emptyMap()) {
    val shown: MutableList<String?> = CopyOnWriteArrayList()
    val closed: MutableList<Pair<String?, RemoteScreenCloseHow>> = CopyOnWriteArrayList()
    val presented: MutableList<RemoteScreenPresented> = CopyOnWriteArrayList()
    var onShown: () -> Unit = {}

    fun attach(host: RemoteScreenHost): RemoteScreenHost = host.also {
        it.onShown = { request ->
            shown += request.campaign
            onShown()
        }
        it.onFinished = { request, how -> closed += request.campaign to how }
    }

    fun request(placement: String, facts: Map<String, JsonPrimitive> = emptyMap(), source: String? = null): RemoteScreenRequest =
        requests.getValue(placement).copy(placement = placement, facts = facts, source = source)

    fun present(
        scope: CoroutineScope,
        host: RemoteScreenHost,
        placement: String,
        facts: Map<String, JsonPrimitive> = emptyMap(),
        onResult: (RemoteScreenResult) -> Unit = {},
    ): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        onResult(host.present(request(placement, facts), host.clock.millis()) { presented += it })
    }
}
