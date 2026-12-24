package com.appgrowstack.campaign

import com.appgrowstack.rules.SigningKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

@Serializable
public data class CampaignStoredState(
    val fetchedAt: Long? = null,
    val etag: String? = null,
    val firstSeenAt: Long,
    val history: CampaignHistory = CampaignHistory(),
    val reportedRejections: Set<String> = emptySet(),
    val staleReportedVersion: Int? = null,
    val lastAppVersion: String? = null,
    val sides: Map<String, CampaignSide> = emptyMap(),
    val paywallDeclines: Int = 0,
    val sessionNumber: Int = 0,
    val lastBackgroundAt: Long? = null,
)

public interface CampaignStorage {
    public suspend fun loadSet(): String?
    public suspend fun saveSet(text: String)
    public suspend fun loadState(): CampaignStoredState?
    public suspend fun saveState(state: CampaignStoredState)
}

public class FileCampaignStorage(directory: File) : CampaignStorage {
    public val directory: File = File(directory, "campaigns")
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun loadSet(): String? = read("set.json")
    override suspend fun saveSet(text: String): Unit = write("set.json", text)
    override suspend fun loadState(): CampaignStoredState? =
        read("state.json")?.let { runCatching { json.decodeFromString(CampaignStoredState.serializer(), it) }.getOrNull() }
    override suspend fun saveState(state: CampaignStoredState): Unit =
        write("state.json", json.encodeToString(CampaignStoredState.serializer(), state))

    private suspend fun read(name: String): String? = withContext(Dispatchers.IO) {
        File(directory, name).takeIf { it.exists() }?.readText()
    }

    private suspend fun write(name: String, text: String): Unit = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val temp = File(directory, "$name.tmp")
        temp.writeText(text)
        if (!temp.renameTo(File(directory, name))) {
            File(directory, name).writeText(text)
            temp.delete()
        }
    }
}

public class InMemoryCampaignStorage(
    private var set: String? = null,
    private var state: CampaignStoredState? = null,
) : CampaignStorage {
    private val lock = Mutex()
    override suspend fun loadSet(): String? = lock.withLock { set }
    override suspend fun saveSet(text: String): Unit = lock.withLock { set = text }
    override suspend fun loadState(): CampaignStoredState? = lock.withLock { state }
    override suspend fun saveState(state: CampaignStoredState): Unit = lock.withLock { this.state = state }
}

public sealed interface CampaignFetchResult {
    public data object NotModified : CampaignFetchResult
    public data class Fetched(val body: String, val etag: String?) : CampaignFetchResult
    public data class Bundled(val body: String, val etag: String?) : CampaignFetchResult
}

public interface CampaignSetFetching {
    public val signingKeys: List<SigningKey>

    public suspend fun fetch(etag: String?): CampaignFetchResult
}

public class CampaignSetFetchFailure(public val status: Int) : Exception("campaign set: HTTP $status")

public class BundledCampaignSetFetcher(private val load: () -> String) : CampaignSetFetching {
    override val signingKeys: List<SigningKey> get() = emptyList()

    private val text: String by lazy(load)

    public val etag: String get() = "\"bundled-%016x\"".format(fnv64(text.toByteArray(Charsets.UTF_8)))

    override suspend fun fetch(etag: String?): CampaignFetchResult =
        if (etag == this.etag) CampaignFetchResult.NotModified else CampaignFetchResult.Bundled(text, this.etag)
}

public interface CampaignClock {
    public fun now(): Long
    public suspend fun sleep(millis: Long)
}

public object SystemCampaignClock : CampaignClock {
    override fun now(): Long = System.currentTimeMillis()
    override suspend fun sleep(millis: Long): Unit = delay(millis)
}

public fun interface CampaignImagePrefetching {
    public suspend fun prefetch(url: String): Boolean

    public companion object {
        public val Http: CampaignImagePrefetching = CampaignImagePrefetching { url ->
            withContext(Dispatchers.IO) {
                runCatching {
                    val connection = URI(url).toURL().openConnection() as HttpURLConnection
                    try {
                        connection.connectTimeout = 30_000
                        connection.readTimeout = 30_000
                        connection.responseCode == 200
                    } finally {
                        connection.disconnect()
                    }
                }.getOrDefault(false)
            }
        }
    }
}

internal fun fnv64(bytes: ByteArray): Long {
    var hash = -0x340d631b7bdddcdbL
    for (byte in bytes) hash = (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L
    return hash
}
