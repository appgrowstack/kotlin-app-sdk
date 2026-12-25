package com.appgrowstack.campaign

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AiSurfaceStreamCasesTest {
    private val cases = File(javaClass.getResource("/cases/surfaces/stream")!!.toURI()).listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }

    private fun read(chunks: List<ByteArray>): JsonObject {
        val reader = AiSurfaceStreamReader()
        val operations = chunks.flatMap(reader::push)
        return JsonObject(mapOf(
            "operations" to JsonArray(operations),
            "state" to JsonPrimitive(reader.end().wire),
            "call" to (reader.call?.let(::JsonPrimitive) ?: JsonNull),
        ))
    }

    private fun String.characters(): List<String> = codePoints().toArray().map { String(Character.toChars(it)) }

    @Test
    fun everyStreamCaseInItsChunksByCharacterAndByByte() {
        assertEquals(16, cases.size)
        for (file in cases) {
            val case = Json.parseToJsonElement(file.readText()).jsonObject
            val chunks = case.getValue("chunks").jsonArray.map { it.jsonPrimitive.content }
            val text = chunks.joinToString("")
            val expected = case.getValue("expect")
            assertEquals(expected, read(chunks.map { it.toByteArray() }), file.name)
            assertEquals(expected, read(text.characters().map { it.toByteArray() }), "${file.name} by character")
            assertEquals(expected, read(text.toByteArray().map { byteArrayOf(it) }), "${file.name} by byte")
        }
    }

    @Test
    fun aValueThatIsNotJsonFails() {
        val broken = """{"version":"1.0","createSurface":{"surfaceId":alert(1)}}"""
        val text = "data: {\"type\":\"RUN_STARTED\",\"runId\":\"aic_A1b2C3d4E5f6G7h8I9j0\",\"protocolVersion\":\"1.0\"}\n\n" +
            "data: {\"type\":\"ACTIVITY_SNAPSHOT\",\"activityType\":\"a2ui-surface\",\"content\":{\"a2ui_operations\":[$broken]}}\n\n"
        val reader = AiSurfaceStreamReader()
        assertTrue(reader.push(text.toByteArray()).isEmpty())
        assertEquals(AiSurfaceState.FAILED, reader.state)
    }

    private val started = "data: {\"type\":\"RUN_STARTED\",\"runId\":\"aic_A1b2C3d4E5f6G7h8I9j0\",\"protocolVersion\":\"1.0\"}\n\n"

    @Test
    fun aLineOverTheLimitFails() {
        val reader = AiSurfaceStreamReader()
        reader.push(started.toByteArray())
        reader.push(ByteArray(AiSurfaceStreamReader.LINE_BYTES) { ':'.code.toByte() })
        assertEquals(AiSurfaceState.LIVE, reader.state)
        reader.push(byteArrayOf(':'.code.toByte()))
        assertEquals(AiSurfaceState.FAILED, reader.state)
    }

    @Test
    fun anAnswerOverTheLimitFailsEvenInShortLines() {
        val reader = AiSurfaceStreamReader()
        reader.push(started.toByteArray())
        val rest = AiSurfaceStreamReader.TOTAL_BYTES.toInt() - started.length
        reader.push(ByteArray(rest) { if (it % 100 == 99) '\n'.code.toByte() else ':'.code.toByte() })
        assertEquals(AiSurfaceState.LIVE, reader.state)
        reader.push("\n".toByteArray())
        assertEquals(AiSurfaceState.FAILED, reader.state)
    }

    @Test
    fun brokenUtf8Fails() {
        val reader = AiSurfaceStreamReader()
        reader.push(started.toByteArray())
        reader.push("data: {\"type\":\"OTHER\",\"text\":\"".toByteArray() + byteArrayOf(0xE3.toByte(), 0x81.toByte()) + "\"}\n\n".toByteArray())
        assertEquals(AiSurfaceState.FAILED, reader.state)
    }
}
