package com.appgrowstack.campaign

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

public class AiSurfaceStreamReader {
    public var call: String? = null
        private set
    public var state: AiSurfaceState = AiSurfaceState.LIVE
        private set

    private val line = ByteArrayOutputStream()
    private val data = mutableListOf<String>()
    private var received = 0L
    private var afterCarriageReturn = false
    private var described = false

    public fun push(bytes: ByteArray): List<JsonObject> {
        val operations = mutableListOf<JsonObject>()
        for (byte in bytes) {
            if (state != AiSurfaceState.LIVE) break
            received += 1
            if (received > TOTAL_BYTES) {
                fail()
                break
            }
            if (byte == LINE_FEED && afterCarriageReturn) {
                afterCarriageReturn = false
                continue
            }
            afterCarriageReturn = byte == CARRIAGE_RETURN
            if (byte == LINE_FEED || byte == CARRIAGE_RETURN) operations += endLine() else keep(byte)
        }
        return operations
    }

    public fun end(): AiSurfaceState {
        if (state == AiSurfaceState.LIVE) fail()
        return state
    }

    private fun keep(byte: Byte) {
        if (line.size() == LINE_BYTES) fail() else line.write(byte.toInt())
    }

    private fun fail() {
        state = AiSurfaceState.FAILED
        line.reset()
        data.clear()
    }

    private fun endLine(): List<JsonObject> {
        val text = text(line.toByteArray())
        line.reset()
        if (text == null) {
            fail()
            return emptyList()
        }
        if (text.isNotEmpty()) {
            if (text.startsWith(DATA)) data += text.removePrefix(DATA).removePrefix(" ")
            return emptyList()
        }
        if (data.isEmpty()) return emptyList()
        val event = data.joinToString("\n")
        data.clear()
        read(event)?.let { return it }
        fail()
        return emptyList()
    }

    private fun read(text: String): List<JsonObject>? {
        val event = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        if (!isPlainJson(event)) return null
        val type = event["type"].text() ?: return null
        return when (type) {
            "RUN_STARTED" -> started(event)
            "RUN_ERROR" -> null
            "RUN_FINISHED" -> finished()
            "ACTIVITY_SNAPSHOT", "ACTIVITY_DELTA" -> when {
                event["activityType"].text() != ACTIVITY_TYPE -> emptyList()
                call == null -> null
                type == "ACTIVITY_SNAPSHOT" -> snapshot(event["content"])
                else -> delta(event["patch"])
            }
            else -> emptyList()
        }
    }

    private fun started(event: JsonObject): List<JsonObject>? {
        val run = event["runId"].text()?.takeIf(CALL::matches) ?: return null
        val version = event["protocolVersion"].text() ?: return null
        if (call != null || !PROTOCOL.matches(version)) return null
        call = run
        return emptyList()
    }

    private fun finished(): List<JsonObject>? {
        if (!described) return null
        state = AiSurfaceState.DONE
        return emptyList()
    }

    private fun snapshot(content: JsonElement?): List<JsonObject>? {
        if (described) return null
        val operations = operations((content as? JsonObject)?.get("a2ui_operations"))?.takeIf { it.isNotEmpty() } ?: return null
        described = true
        return operations
    }

    private fun delta(patch: JsonElement?): List<JsonObject>? {
        if (!described || patch !is JsonArray) return null
        return patch.map { step ->
            val added = (step as? JsonObject)?.takeIf { it["op"].text() == "add" && it["path"].text() == "/a2ui_operations/-" }
            operation(added?.get("value")) ?: return null
        }
    }

    internal companion object {
        public const val LINE_BYTES: Int = 256 * 1024
        public const val TOTAL_BYTES: Long = 1024 * 1024
        private const val LINE_FEED = '\n'.code.toByte()
        private const val CARRIAGE_RETURN = '\r'.code.toByte()
        private const val DATA = "data:"
        private const val ACTIVITY_TYPE = "a2ui-surface"
        private val PROTOCOL = Regex("1\\.[0-9]+")
        private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        val CALL: Regex = Regex("aic_[A-Za-z0-9]{20}")

        fun operations(json: JsonElement?): List<JsonObject>? = (json as? JsonArray)?.map { operation(it) ?: return null }

        private fun text(bytes: ByteArray): String? = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }

        private fun operation(json: JsonElement?): JsonObject? = (json as? JsonObject)?.takeIf {
            it["version"].text() == "1.0" && (it["createSurface"] is JsonObject) != (it["updateComponents"] is JsonObject)
        }

        private fun isPlainJson(json: JsonElement): Boolean = when (json) {
            is JsonObject -> json.values.all(::isPlainJson)
            is JsonArray -> json.all(::isPlainJson)
            is JsonNull -> true
            is JsonPrimitive -> json.isString || json.content == "true" || json.content == "false" || NUMBER.matches(json.content)
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
