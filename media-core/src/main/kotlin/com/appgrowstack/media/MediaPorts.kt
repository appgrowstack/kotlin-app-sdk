package com.appgrowstack.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

public sealed interface MediaCatalogFetch {
    public data class Fetched(val text: String, val etag: String?, val country: String?) : MediaCatalogFetch

    public data class NotModified(val country: String?) : MediaCatalogFetch
}

public fun interface MediaCatalogSource {
    public suspend fun fetch(etag: String?): MediaCatalogFetch
}

public data class MediaSavedCatalog(val text: String, val etag: String?)

public interface MediaCatalogStorage {
    public fun load(): MediaSavedCatalog?

    public fun save(catalog: MediaSavedCatalog)

    public var country: String?
}

public class InMemoryMediaCatalogStorage(
    private var saved: MediaSavedCatalog? = null,
    override var country: String? = null,
) : MediaCatalogStorage {
    @Synchronized
    override fun load(): MediaSavedCatalog? = saved

    @Synchronized
    override fun save(catalog: MediaSavedCatalog) {
        saved = catalog
    }
}

public class FileMediaCatalogStorage(public val directory: File) : MediaCatalogStorage {
    private val catalogFile get() = File(directory, "catalog.json")
    private val etagFile get() = File(directory, "etag")
    private val countryFile get() = File(directory, "country")

    @Synchronized
    override fun load(): MediaSavedCatalog? {
        val text = catalogFile.takeIf { it.exists() }?.readText() ?: return null
        return MediaSavedCatalog(text, read(etagFile))
    }

    @Synchronized
    override fun save(catalog: MediaSavedCatalog) {
        directory.mkdirs()
        catalogFile.writeText(catalog.text)
        write(etagFile, catalog.etag)
    }

    override var country: String?
        @Synchronized get() = read(countryFile)
        @Synchronized set(value) {
            directory.mkdirs()
            write(countryFile, value)
        }

    private fun read(file: File): String? = file.takeIf { it.exists() }?.readText()?.takeIf { it.isNotEmpty() }

    private fun write(file: File, value: String?) {
        if (value == null) file.delete() else file.writeText(value)
    }
}

public fun interface MediaDownloader {
    public suspend fun download(url: String): ByteArray
}

public class MediaDownloadFailure(public val status: Int) : Exception("media download failed: HTTP $status")

public class UrlConnectionMediaDownloader(private val timeoutMillis: Int = 60_000) : MediaDownloader {
    override suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            val status = connection.responseCode
            if (status !in 200..299) throw MediaDownloadFailure(status)
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}

public data class MediaPrivateGrant(val urls: Map<String, String>, val untilMs: Long)

public sealed class MediaPrivateUrlError(message: String) : Exception(message) {
    public class NotEntitled : MediaPrivateUrlError("not entitled")

    public class Failed(public val status: Int) : MediaPrivateUrlError("private urls failed: HTTP $status")
}

public fun interface MediaPrivateUrlSource {
    public suspend fun urls(sha256s: List<String>): MediaPrivateGrant
}

public object MediaHash {
    public fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

public object MediaBundled {
    public fun name(key: String): String = "media_" + key.replace('.', '_')
}
