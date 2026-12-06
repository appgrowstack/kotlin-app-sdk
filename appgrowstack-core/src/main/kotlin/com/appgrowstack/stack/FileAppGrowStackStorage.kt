package com.appgrowstack.stack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant

public class FileAppGrowStackStorage(directory: File) : AppGrowStackStorage {
    public val file: File = File(directory, "appgrowstack/state.json")
    private val lock = Any()
    private val values: MutableMap<String, String> = read(file).toMutableMap()

    override var firstSeenAt: Instant?
        get() = get(FIRST_SEEN_AT)?.let(::instant)
        set(value) = put(FIRST_SEEN_AT, value?.toString())

    override var deviceId: String?
        get() = get(DEVICE_ID)
        set(value) = put(DEVICE_ID, value)

    override var segments: String?
        get() = get(SEGMENTS)
        set(value) = put(SEGMENTS, value)

    override var personId: String?
        get() = get(PERSON_ID)
        set(value) = put(PERSON_ID, value)

    override var segmentsFetchedAt: Instant?
        get() = get(SEGMENTS_FETCHED_AT)?.let(::instant)
        set(value) = put(SEGMENTS_FETCHED_AT, value?.toString())

    private fun get(key: String): String? = synchronized(lock) { values[key] }

    private fun put(key: String, value: String?) = synchronized(lock) {
        if (values[key] == value) return@synchronized
        if (value == null) values.remove(key) else values[key] = value
        write(file, JsonObject(values.toSortedMap().mapValues { JsonPrimitive(it.value) }).toString())
    }

    private companion object {
        const val FIRST_SEEN_AT = "first_seen_at"
        const val DEVICE_ID = "device_id"
        const val SEGMENTS = "segments"
        const val PERSON_ID = "person_id"
        const val SEGMENTS_FETCHED_AT = "segments_fetched_at"

        fun instant(text: String): Instant? = runCatching { Instant.parse(text) }.getOrNull()

        fun read(file: File): Map<String, String> = runCatching {
            if (!file.exists()) return emptyMap()
            Json.parseToJsonElement(file.readText()).jsonObject.mapNotNull { (key, value) ->
                value.jsonPrimitive.contentOrNull?.let { key to it }
            }.toMap()
        }.getOrDefault(emptyMap())

        fun write(file: File, text: String) {
            runCatching {
                file.parentFile.mkdirs()
                val temporary = File(file.parentFile, "${file.name}.tmp")
                temporary.writeText(text)
                try {
                    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }
}
