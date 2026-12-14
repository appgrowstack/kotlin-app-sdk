package com.appgrowstack.media

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MediaCasesTest {
    private val directory = File(requireNotNull(javaClass.getResource("/cases/media")) { "run scripts/sync-cases.sh" }.toURI())
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun everyCasePicksTheSameVariantAndFile() {
        val files = directory.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertTrue(files.size >= 15)
        for (file in files) {
            val root = json.parseToJsonElement(file.readText()).jsonObject
            val entry = json.decodeFromJsonElement(MediaEntry.serializer(), root.getValue("entry"))
            val d = root.getValue("device").jsonObject
            val device = MediaDevice(
                today = d.getValue("today").jsonPrimitive.content,
                lang = d["lang"].text(),
                country = d["country"].text(),
                segments = d.getValue("segments").jsonArray.map { it.jsonPrimitive.content }.toSet(),
                platform = d.getValue("platform").jsonPrimitive.content,
                appearance = MediaAppearance.of(d.getValue("appearance").jsonPrimitive.content)!!,
                avif = d.getValue("avif").jsonPrimitive.boolean,
                scale = d.getValue("scale").jsonPrimitive.double,
                displayWidth = (d["display_width"] as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull,
            )
            val expect = root.getValue("expect").jsonObject
            val pick = MediaPicker.pick(entry, device)
            assertEquals(expect["variant"]?.jsonPrimitive?.intOrNull, pick?.variant, file.name)
            assertEquals(expect["sha256"].text(), pick?.file?.sha256, file.name)
        }
    }

    private fun kotlinx.serialization.json.JsonElement?.text(): String? =
        if (this == null || this is JsonNull || this is JsonObject) null else jsonPrimitive.contentOrNull
}
