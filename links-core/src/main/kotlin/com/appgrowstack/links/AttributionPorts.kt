package com.appgrowstack.links

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

public interface AttributionStorage {
    public var firstOpenAt: Long?
    public var openedUrl: String?
    public var attribution: Attribution?
    public var isFinished: Boolean

    public var attempts: Int
}

public class InMemoryAttributionStorage(
    override var firstOpenAt: Long? = null,
    override var openedUrl: String? = null,
    override var attribution: Attribution? = null,
    override var isFinished: Boolean = false,
    override var attempts: Int = 0,
) : AttributionStorage

public class FileAttributionStorage(directory: File) : AttributionStorage {
    @Serializable
    private data class Stored(
        val firstOpenAt: Long? = null,
        val openedUrl: String? = null,
        val attribution: Attribution? = null,
        val isFinished: Boolean = false,
        val attempts: Int = 0,
    )

    private val file = File(File(directory, "app_links"), "attribution.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    private fun read(): Stored = file.takeIf { it.exists() }
        ?.let { runCatching { json.decodeFromString(Stored.serializer(), it.readText()) }.getOrNull() }
        ?: Stored()

    private fun update(change: (Stored) -> Stored): Unit = synchronized(lock) {
        val next = change(read())
        file.parentFile.mkdirs()
        val temp = File(file.parentFile, "attribution.json.tmp")
        temp.writeText(json.encodeToString(Stored.serializer(), next))
        if (!temp.renameTo(file)) file.writeText(temp.readText())
    }

    override var firstOpenAt: Long?
        get() = synchronized(lock) { read().firstOpenAt }
        set(value) = update { it.copy(firstOpenAt = value) }

    override var openedUrl: String?
        get() = synchronized(lock) { read().openedUrl }
        set(value) = update { it.copy(openedUrl = value) }

    override var attribution: Attribution?
        get() = synchronized(lock) { read().attribution }
        set(value) = update { it.copy(attribution = value) }

    override var isFinished: Boolean
        get() = synchronized(lock) { read().isFinished }
        set(value) = update { it.copy(isFinished = value) }

    override var attempts: Int
        get() = synchronized(lock) { read().attempts }
        set(value) = update { it.copy(attempts = value) }
}

public sealed interface InstallReferrer {
    public data class Found(val referrer: String) : InstallReferrer

    public data object None : InstallReferrer

    public data object RetryLater : InstallReferrer
}

public fun interface InstallReferrerSource {
    public suspend fun read(): InstallReferrer

    public companion object {
        public val None: InstallReferrerSource = InstallReferrerSource { InstallReferrer.None }
    }
}
