package com.appgrowstack.analytics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal sealed interface WireValue {
    val json: JsonPrimitive

    data class Text(val value: String) : WireValue { override val json: JsonPrimitive get() = JsonPrimitive(value) }
    data class Count(val value: Long) : WireValue { override val json: JsonPrimitive get() = JsonPrimitive(value) }
    data class Number(val value: Double) : WireValue { override val json: JsonPrimitive get() = JsonPrimitive(value) }
    data class Flag(val value: Boolean) : WireValue { override val json: JsonPrimitive get() = JsonPrimitive(value) }

    companion object {
        fun of(value: AnalyticsValue): WireValue = when (value) {
            is AnalyticsValue.Text -> Text(value.value)
            is AnalyticsValue.Count -> Count(value.value)
            is AnalyticsValue.Number -> Number(value.value)
            is AnalyticsValue.Flag -> Flag(value.value)
        }

        fun of(json: JsonPrimitive): WireValue = when {
            json.isString -> Text(json.content)
            json.booleanOrNull != null -> Flag(json.booleanOrNull!!)
            json.longOrNull != null -> Count(json.longOrNull!!)
            else -> Number(json.doubleOrNull ?: 0.0)
        }
    }
}

internal data class SpooledEvent(
    val id: String,
    val name: String,
    val occurredAt: Long,
    val props: Map<String, WireValue>,
    val appVersion: String,
    val build: String,
    val uid: String?,
    val debug: EnvelopeDebug? = null,
) {
    data class Origin(val appVersion: String, val build: String, val uid: String?, val debug: EnvelopeDebug? = null)

    val origin: Origin get() = Origin(appVersion, build, uid, debug)
}

internal object SpoolCodec {
    private const val FORMAT = 2

    fun encode(events: List<SpooledEvent>): String = JsonObject(mapOf(
        "format" to JsonPrimitive(FORMAT),
        "events" to JsonArray(events.map { event ->
            JsonObject(mapOf(
                "id" to JsonPrimitive(event.id),
                "name" to JsonPrimitive(event.name),
                "occurredAt" to JsonPrimitive(event.occurredAt),
                "props" to JsonObject(event.props.mapValues { it.value.json }),
                "appVersion" to JsonPrimitive(event.appVersion),
                "build" to JsonPrimitive(event.build),
                "uid" to (event.uid?.let(::JsonPrimitive) ?: JsonNull),
                "debug" to (event.debug?.let(::debugJson) ?: JsonNull),
            ))
        }),
    )).toString()

    fun decode(text: String?): List<SpooledEvent> = runCatching {
        val root = Json.parseToJsonElement(text ?: return emptyList()).jsonObject
        if (root["format"]?.jsonPrimitive?.int != FORMAT) return emptyList()
        root.getValue("events").jsonArray.map { element ->
            val o = element.jsonObject
            SpooledEvent(
                id = o.string("id"),
                name = o.string("name"),
                occurredAt = o.getValue("occurredAt").jsonPrimitive.long,
                props = o.getValue("props").jsonObject.mapValues { WireValue.of(it.value.jsonPrimitive) },
                appVersion = o.string("appVersion"),
                build = o.string("build"),
                uid = o["uid"]?.jsonPrimitive?.contentOrNull,
                debug = (o["debug"] as? JsonObject)?.let(::debugOf),
            )
        }
    }.getOrDefault(emptyList())

    fun debugJson(debug: EnvelopeDebug): JsonObject = JsonObject(sortedMapOf(
        "overrides" to JsonArray(debug.overrides.map(::JsonPrimitive)),
        "clock_offset_s" to (debug.clockOffsetS?.let(::JsonPrimitive) ?: JsonNull),
    ))

    private fun debugOf(o: JsonObject): EnvelopeDebug = EnvelopeDebug(
        overrides = (o["overrides"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList(),
        clockOffsetS = o["clock_offset_s"]?.jsonPrimitive?.longOrNull,
    )

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
}

internal object AtomicFile {
    fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(text)
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

internal class BatchLayout(private val policy: BatchPolicy) {
    class Batch(val body: ByteArray, val included: List<String>, val oversized: List<String>)

    fun header(app: String, context: EnvelopeContext, origin: SpooledEvent.Origin, sentAt: Long): Map<String, JsonElement> = buildMap {
        put("schema_version", JsonPrimitive(SCHEMA_VERSION))
        put("app", JsonPrimitive(app))
        put("install_id", JsonPrimitive(context.installId))
        put("app_version", JsonPrimitive(origin.appVersion))
        put("build", JsonPrimitive(origin.build))
        put("channel", JsonPrimitive(context.environment.channel))
        put("environment", JsonPrimitive(context.environment.value.wire))
        put("environment_reason", JsonPrimitive(context.environment.reason.wire))
        put("lang", JsonPrimitive(context.lang))
        put("region", JsonPrimitive(context.region))
        put("sent_at", JsonPrimitive(sentAt))
        origin.uid?.let { put("uid", JsonPrimitive(it)) }
        origin.debug?.let { put("context", JsonObject(mapOf("debug" to SpoolCodec.debugJson(it)))) }
    }

    fun batch(candidates: List<SpooledEvent>, header: Map<String, JsonElement>): Batch {
        val headerText = JsonObject(header.toSortedMap()).toString()
        val opening = headerText.dropLast(1).toByteArray() + ",\"events\":[".toByteArray()
        val closing = "]}".toByteArray()
        var size = opening.size + closing.size
        val pieces = mutableListOf<ByteArray>()
        val included = mutableListOf<String>()
        val oversized = mutableListOf<String>()
        for (event in candidates.take(policy.maxEvents)) {
            val piece = JsonObject(sortedMapOf(
                "id" to JsonPrimitive(event.id),
                "name" to JsonPrimitive(event.name),
                "occurred_at" to JsonPrimitive(event.occurredAt),
                "props" to JsonObject(event.props.toSortedMap().mapValues { it.value.json }),
            )).toString().toByteArray()
            val separator = if (pieces.isEmpty()) 0 else 1
            if (size + separator + piece.size > policy.maxBytes) {
                if (pieces.isEmpty() && opening.size + closing.size + piece.size > policy.maxBytes) {
                    oversized += event.id
                    continue
                }
                break
            }
            size += separator + piece.size
            pieces += piece
            included += event.id
        }
        val body = java.io.ByteArrayOutputStream(size)
        body.write(opening)
        pieces.forEachIndexed { index, piece ->
            if (index > 0) body.write(','.code)
            body.write(piece)
        }
        body.write(closing)
        return Batch(body.toByteArray(), included, oversized)
    }

    companion object {
        const val SCHEMA_VERSION: Int = 1
    }
}
