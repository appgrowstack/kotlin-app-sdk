package com.appgrowstack.campaign

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

public interface AiSurfaceStorage {
    public suspend fun load(): String?
    public suspend fun save(text: String?)
}

public class MemoryAiSurfaceStorage(@Volatile private var text: String? = null) : AiSurfaceStorage {
    override suspend fun load(): String? = text
    override suspend fun save(text: String?) {
        this.text = text
    }
}

public class FileAiSurfaceStorage(noBackupDirectory: File) : AiSurfaceStorage {
    public val file: File = File(File(noBackupDirectory, "ai-surfaces"), "surfaces.json")

    override suspend fun load(): String? = withContext(Dispatchers.IO) { file.takeIf { it.isFile }?.readText() }

    override suspend fun save(text: String?): Unit = withContext(Dispatchers.IO) {
        val temp = File(file.path + ".tmp")
        if (text == null) {
            file.delete()
            temp.delete()
            return@withContext
        }
        file.parentFile.mkdirs()
        temp.writeText(text)
        if (!temp.renameTo(file)) {
            file.writeText(text)
            temp.delete()
        }
    }
}

internal data class AiSurfaceSaved(val person: String? = null, val entries: List<Entry> = emptyList()) {
    data class Entry(val key: String, val screen: String, val call: String, val operations: List<JsonObject>)

    fun entry(key: String): Entry? = entries.firstOrNull { it.key == key }

    fun adding(entry: Entry): AiSurfaceSaved = copy(entries = (entries.filter { it.key != entry.key } + entry).takeLast(LIMIT))

    fun keepingScreens(sha256s: Set<String>): AiSurfaceSaved = copy(entries = entries.filter { it.screen in sha256s })

    fun toText(): String? = person?.takeIf { entries.isNotEmpty() }?.let {
        buildJsonObject {
            put("person", it)
            put("entries", JsonArray(entries.map { entry ->
                buildJsonObject {
                    put("key", entry.key)
                    put("screen", entry.screen)
                    put("call", entry.call)
                    put("operations", JsonArray(entry.operations))
                }
            }))
        }.toString()
    }

    companion object {
        const val LIMIT = 20

        fun parse(text: String?): AiSurfaceSaved {
            val root = text?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject ?: return AiSurfaceSaved()
            val person = root["person"].text() ?: return AiSurfaceSaved()
            return AiSurfaceSaved(person, (root["entries"] as? JsonArray).orEmpty().mapNotNull(::entry))
        }

        private fun entry(json: JsonElement): Entry? {
            val entry = json as? JsonObject ?: return null
            return Entry(
                key = entry["key"].text() ?: return null,
                screen = entry["screen"].text() ?: return null,
                call = entry["call"].text() ?: return null,
                operations = AiSurfaceStreamReader.operations(entry["operations"]) ?: return null,
            )
        }

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
