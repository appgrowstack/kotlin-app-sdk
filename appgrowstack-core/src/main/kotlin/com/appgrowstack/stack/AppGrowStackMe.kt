package com.appgrowstack.stack

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant

public enum class AppGrowStackMePart(public val wire: String) {
    SEGMENTS("segments"),
    PRICE("price"),
    ENTITLEMENT("entitlement"),
    OFFER_WINDOWS("offer_windows");

    internal fun accepts(value: JsonElement?): Boolean = when (this) {
        SEGMENTS -> (value as? JsonObject)?.get("ids") is JsonArray
        PRICE, ENTITLEMENT -> value is JsonObject
        OFFER_WINDOWS -> value is JsonArray
    }
}

public data class AppGrowStackMeValue(val value: JsonElement, val readAt: Instant)

public data class AppGrowStackMeSaved(val parts: Map<AppGrowStackMePart, AppGrowStackMeValue> = emptyMap()) {
    public operator fun get(part: AppGrowStackMePart): AppGrowStackMeValue? = parts[part]

    public fun isFresh(now: Instant): Boolean = AppGrowStackMePart.entries.all { part ->
        parts[part]?.let { !now.isBefore(it.readAt) && Duration.between(it.readAt, now) <= FRESH_FOR } ?: false
    }

    public fun settled(
        answer: Map<AppGrowStackMePart, JsonElement>,
        now: Instant,
        keeping: Set<AppGrowStackMePart> = emptySet(),
    ): AppGrowStackMeSaved = AppGrowStackMeSaved(parts + (answer - keeping).mapValues { AppGrowStackMeValue(it.value, now) })

    public fun toJson(): JsonObject = JsonObject(
        parts.entries.associate { (part, saved) ->
            part.wire to buildJsonObject { put("value", saved.value); put("read_at", saved.readAt.toEpochMilli()) }
        },
    )

    public companion object {
        public val FRESH_FOR: Duration = Duration.ofMinutes(15)

        public fun parse(text: String): AppGrowStackMeSaved? = objectOf(text)?.let(::of)

        public fun of(json: JsonObject): AppGrowStackMeSaved = AppGrowStackMeSaved(
            AppGrowStackMePart.entries.mapNotNull { part ->
                val saved = json[part.wire] as? JsonObject ?: return@mapNotNull null
                val readAt = (saved["read_at"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                val value = saved["value"]?.takeIf(part::accepts) ?: return@mapNotNull null
                part to AppGrowStackMeValue(value, Instant.ofEpochMilli(readAt))
            }.toMap(),
        )

        internal fun answer(text: String): Map<AppGrowStackMePart, JsonElement>? = objectOf(text)?.let { root ->
            AppGrowStackMePart.entries.mapNotNull { part -> root[part.wire]?.takeIf(part::accepts)?.let { part to it } }.toMap()
        }

        private fun objectOf(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
    }
}

public class AppGrowStackMe internal constructor(private val stack: AppGrowStack, private val storage: AppGrowStackStorage) {
    private class Reading(val accepted: Boolean, val parts: Set<AppGrowStackMePart>, val person: Map<String, String>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val state = MutableStateFlow(storage.me?.let(AppGrowStackMeSaved::parse) ?: AppGrowStackMeSaved())
    private var reading: Deferred<Reading>? = null
    private var changedDuringReading: Set<AppGrowStackMePart> = emptySet()

    public val updates: StateFlow<AppGrowStackMeSaved> = state.asStateFlow()

    public val saved: AppGrowStackMeSaved get() = state.value

    public suspend fun refresh(force: Boolean = false): Set<AppGrowStackMePart> {
        if (!force && saved.isFresh(stack.clock.instant())) return emptySet()
        while (true) {
            val shared = synchronized(lock) { reading ?: begin(ownerClaim = null) }
            shared.start()
            val result = shared.await()
            if (result.person == stack.personHeaders()) return result.parts
        }
    }

    public fun put(entitlement: JsonObject) {
        val now = stack.clock.instant()
        replace(setOf(AppGrowStackMePart.ENTITLEMENT)) { it.settled(mapOf(AppGrowStackMePart.ENTITLEMENT to entitlement), now) }
    }

    public fun forget(parts: Set<AppGrowStackMePart> = AppGrowStackMePart.entries.toSet()) {
        replace(parts) { AppGrowStackMeSaved(it.parts - parts) }
    }

    internal suspend fun claimOwner(token: String): Boolean {
        while (true) {
            var own: Deferred<Reading>? = null
            val current = synchronized(lock) { reading ?: begin(ownerClaim = token).also { own = it } }
            current.start()
            val result = current.await()
            if (current === own) return result.accepted
        }
    }

    private fun begin(ownerClaim: String?): Deferred<Reading> {
        changedDuringReading = emptySet()
        lateinit var started: Deferred<Reading>
        started = scope.async(start = CoroutineStart.LAZY) {
            try {
                read(ownerClaim, stack.personHeaders())
            } finally {
                synchronized(lock) { if (reading === started) reading = null }
            }
        }
        reading = started
        return started
    }

    private suspend fun read(ownerClaim: String?, person: Map<String, String>): Reading = try {
        val storefront = stack.storefront()
        val base = stack.request("GET", PATH, AppGrowStackSdk.NAME, AppGrowStackSdk.VERSION)
        val headers = base.headers + person + buildMap {
            put("AppGrowStack-Assignment", "${stack.assignmentSource}:${stack.assignmentId}")
            storefront?.let { put("AppGrowStack-Storefront", it) }
            ownerClaim?.let { put(AppGrowStackOwnerClaim.HEADER, it) }
        }
        val sentAt = stack.clock.instant()
        val response = stack.send(AppGrowStackRequest(base.method, base.url, headers, null))
        if (AppGrowStackAnswer.of(response.status) != AppGrowStackAnswer.Accepted) {
            Reading(false, emptySet(), person)
        } else {
            val answer = AppGrowStackMeSaved.answer(response.body.toString(Charsets.UTF_8)).orEmpty()
                .filterKeys { it != AppGrowStackMePart.ENTITLEMENT || person == stack.personHeaders() }
            change { it.settled(answer, sentAt, keeping = changedDuringReading) }
            Reading(true, answer.keys, person)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Reading(false, emptySet(), person)
    }

    private fun replace(parts: Set<AppGrowStackMePart>, body: (AppGrowStackMeSaved) -> AppGrowStackMeSaved) = change { saved ->
        changedDuringReading = changedDuringReading + parts
        body(saved)
    }

    private fun change(body: (AppGrowStackMeSaved) -> AppGrowStackMeSaved): Unit = synchronized(lock) {
        val next = body(state.value)
        if (next == state.value) return
        storage.me = next.takeIf { it.parts.isNotEmpty() }?.toJson()?.toString()
        state.value = next
    }

    public companion object {
        public const val PATH: String = "/v1/people/me"
    }
}
