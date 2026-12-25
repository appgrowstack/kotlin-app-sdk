package com.appgrowstack.stack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

internal class AppGrowStackPersonBox(private val storage: AppGrowStackStorage) {
    @Volatile
    internal var header: String? = storage.personId?.let { if (it == SIGNED_OUT) it else AppGrowStackIdentity.validPersonId(it) }
        private set

    internal val id: String? get() = header?.takeIf { it != SIGNED_OUT }

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val mergedInto = mutableMapOf<String, String>()

    private var asked = MergesAsked()

    internal class MergesAsked(val people: MutableSet<String> = mutableSetOf())

    internal class MergesToAsk(val into: String, val from: Set<String>, val asked: MergesAsked)

    @Synchronized
    internal fun merged(from: Set<String>): Set<String> = from.filter { mergedInto[it] == id && id != null }.toSet()

    @Synchronized
    internal fun mergesToAsk(from: Set<String>): MergesToAsk? {
        val into = id ?: return null
        return MergesToAsk(into, from - into - merged(from) - asked.people, asked)
    }

    @Synchronized
    internal fun settle(asking: MergesToAsk, from: Collection<String>, merged: Set<String>) {
        asking.asked.people += from
        if (id == asking.into) from.filter { it in merged }.forEach { mergedInto[it] = asking.into }
    }

    @Synchronized
    internal fun set(next: String, mergedFrom: String? = null) {
        storage.personId = next
        asked = MergesAsked()
        mergedInto -= next
        mergedFrom?.takeIf { it != next }?.let { mergedInto[it] = next }
        if (header == next) return
        header = next
        listeners.forEach { it() }
    }

    internal fun listen(listener: () -> Unit) {
        listeners += listener
    }

    internal companion object {
        const val SIGNED_OUT = "none"
    }
}

public fun AppGrowStack.onPersonChange(listener: () -> Unit) {
    personBox.listen(listener)
}

public fun AppGrowStack.findMergedPeople(from: Set<String>): Set<String> {
    val asking = personBox.mergesToAsk(from) ?: return emptySet()
    for (people in asking.from.sorted().chunked(MERGES_PER_REQUEST)) {
        val merged = askMerged(asking.into, people) ?: break
        personBox.settle(asking, people, merged)
    }
    return personBox.merged(from)
}

private const val MERGES_PER_REQUEST = 20

private fun AppGrowStack.askMerged(into: String, from: List<String>): Set<String>? {
    val body = buildJsonObject {
        put("person_id", into)
        put("from", JsonArray(from.map(::JsonPrimitive)))
    }
    val request = request(
        "POST", "/v1/people/me/merges", AppGrowStackSdk.NAME, AppGrowStackSdk.VERSION,
        body = body.toString().toByteArray(Charsets.UTF_8), contentType = "application/json",
    )
    val response = try {
        send(request)
    } catch (_: IOException) {
        return null
    }
    return when (AppGrowStackAnswer.of(response.status)) {
        AppGrowStackAnswer.Accepted -> mergedFrom(response.body.toString(Charsets.UTF_8))
        AppGrowStackAnswer.Rejected -> emptySet()
        AppGrowStackAnswer.RetryLater -> null
    }
}

private fun mergedFrom(json: String): Set<String>? = runCatching {
    Json.parseToJsonElement(json).jsonObject.getValue("merged_from").jsonArray.map { it.jsonPrimitive.content }.toSet()
}.getOrNull()

public fun AppGrowStack.personHeaders(): Map<String, String> = personBox.header?.let { mapOf("AppGrowStack-Person" to it) }.orEmpty()
