package com.appgrowstack.config

import com.appgrowstack.experiment.Assignment
import com.appgrowstack.rules.SetSignature
import com.appgrowstack.rules.SigningKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import java.io.File
import java.time.Clock

public sealed interface ConfigFetchResult {
    public data class Fetched(val text: String, val etag: String?) : ConfigFetchResult

    public data class Bundled(val text: String, val etag: String?) : ConfigFetchResult

    public data object NotModified : ConfigFetchResult
}

public interface ConfigSetSource {
    public val signingKeys: List<SigningKey>

    public suspend fun fetch(etag: String?): ConfigFetchResult
}

public class ConfigSetFetchFailure(public val status: Int) : Exception("config set fetch failed: HTTP $status")

public class BundledConfigSetSource(private val read: () -> String) : ConfigSetSource {
    override val signingKeys: List<SigningKey> get() = emptyList()

    private val text: String by lazy(read)
    public val etag: String by lazy { "\"bundled-%016x\"".format(fnv64(text.toByteArray(Charsets.UTF_8))) }

    override suspend fun fetch(etag: String?): ConfigFetchResult =
        if (etag == this.etag) ConfigFetchResult.NotModified else ConfigFetchResult.Bundled(text, this.etag)
}

public interface ConfigStorage {
    public suspend fun load(): Pair<String, String?>?
    public suspend fun save(text: String, etag: String?)
}

public class FileConfigStorage(directory: File) : ConfigStorage {
    public val directory: File = File(directory, "config")

    override suspend fun load(): Pair<String, String?>? = withContext(Dispatchers.IO) {
        val set = File(directory, "set.json").takeIf { it.exists() }?.readText() ?: return@withContext null
        set to File(directory, "etag").takeIf { it.exists() }?.readText()
    }

    override suspend fun save(text: String, etag: String?): Unit = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val temp = File(directory, "set.json.tmp")
        temp.writeText(text)
        if (!temp.renameTo(File(directory, "set.json"))) {
            File(directory, "set.json").writeText(text)
            temp.delete()
        }
        if (etag == null) File(directory, "etag").delete() else File(directory, "etag").writeText(etag)
    }
}

public class InMemoryConfigStorage(private var stored: Pair<String, String?>? = null) : ConfigStorage {
    private val lock = Mutex()
    override suspend fun load(): Pair<String, String?>? = lock.withLock { stored }
    override suspend fun save(text: String, etag: String?): Unit = lock.withLock { stored = text to etag }
}

public class RemoteConfigValues(
    private val source: ConfigSetSource,
    private val storage: ConfigStorage = InMemoryConfigStorage(),
    private val bundled: (() -> String)? = null,
    private val assignment: () -> Assignment,
    private val facts: () -> Map<String, JsonPrimitive>,
    private val isInternalDevice: () -> Boolean = { false },
    private val clock: Clock = Clock.systemUTC(),
    private val record: (ConfigEvent) -> Unit = {},
    private val segments: () -> Set<String> = { emptySet() },
) {
    @Volatile
    private var session: ConfigSession? = null

    @Volatile
    public var preview: ConfigPreview = ConfigPreview.None
        set(value) {
            field = value
            session?.preview = value
        }

    public suspend fun start() {
        if (session != null) return
        val saved = storage.load()?.first
        val stored = saved?.takeIf(::isSigned)
        if (saved != null && stored == null) rejectSignature(saved)
        val bundledText = bundled?.invoke()
        val current = facts()
        session = ConfigSession(
            setText = stored ?: bundledText,
            storedText = if (stored != null) bundledText else null,
            facts = { current[it] },
            assignment = assignment(),
            internal = isInternalDevice(),
            now = clock.instant(),
            record = record,
            segments = segments(),
        ).also { it.preview = preview }
    }

    public suspend fun refresh(): Boolean {
        val etag = storage.load()?.takeIf { isSigned(it.first) }?.second
        val result = try {
            source.fetch(etag)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return false
        }
        return when (result) {
            ConfigFetchResult.NotModified -> false
            is ConfigFetchResult.Fetched -> {
                if (!isSigned(result.text)) {
                    rejectSignature(result.text)
                    return false
                }
                save(result.text, result.etag)
            }
            is ConfigFetchResult.Bundled -> isSigned(result.text) && save(result.text, result.etag)
        }
    }

    private fun isSigned(text: String): Boolean = SetSignature.verify(text, source.signingKeys)

    private fun rejectSignature(text: String) = record(
        ConfigEvent(ConfigSession.REJECTED, buildJsonObject {
            put("key", "_set"); put("reason", "bad_signature"); put("set_version", ConfigSession.versionOf(text))
        }),
    )

    private suspend fun save(text: String, etag: String?): Boolean {
        if (!ConfigSession.isUsable(text)) return false
        storage.save(text, etag)
        return true
    }

    public val setVersion: Int get() = session?.setVersion ?: 0

    public fun read(key: String, type: ConfigFlagType, default: JsonElement): ConfigRead =
        session?.read(key, type, default) ?: ConfigRead(key, default, ConfigValueSource.FALLBACK)

    public fun expose(key: String, surface: ConfigExposureSurface = ConfigExposureSurface.PARAM) {
        session?.expose(key, surface)
    }

    public fun bool(key: String, default: Boolean): Boolean =
        (read(key, ConfigFlagType.BOOL, JsonPrimitive(default)).value as JsonPrimitive).content == "true"

    public fun int(key: String, default: Long): Long =
        (read(key, ConfigFlagType.INT, JsonPrimitive(default)).value as JsonPrimitive).double.toLong()

    public fun double(key: String, default: Double): Double =
        (read(key, ConfigFlagType.DOUBLE, JsonPrimitive(default)).value as JsonPrimitive).doubleOrNull ?: default

    public fun string(key: String, default: String): String =
        (read(key, ConfigFlagType.STRING, JsonPrimitive(default)).value as JsonPrimitive).content

    public fun json(key: String, default: JsonElement): JsonElement = read(key, ConfigFlagType.JSON, default).value

    public fun text(key: String, default: String): String =
        (read(key, ConfigFlagType.TEXT, JsonPrimitive(default)).value as? JsonPrimitive)?.content ?: default

    public fun color(key: String, default: ConfigColor): ConfigColor =
        ConfigColor.parse(read(key, ConfigFlagType.COLOR, default.toJson()).value) ?: default
}

internal fun fnv64(bytes: ByteArray): Long {
    var hash = -0x340d631b7bdddcdbL
    for (byte in bytes) hash = (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L
    return hash
}
