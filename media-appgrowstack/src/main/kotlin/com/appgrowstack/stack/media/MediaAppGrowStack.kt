package com.appgrowstack.stack.media

import com.appgrowstack.media.FileMediaCatalogStorage
import com.appgrowstack.media.MediaAppearance
import com.appgrowstack.media.MediaCatalogFetch
import com.appgrowstack.media.MediaCatalogSource
import com.appgrowstack.media.MediaCatalogStorage
import com.appgrowstack.media.MediaContext
import com.appgrowstack.media.MediaDownloadFailure
import com.appgrowstack.media.MediaDownloader
import com.appgrowstack.media.MediaFailure
import com.appgrowstack.media.MediaFileStore
import com.appgrowstack.media.MediaLibrary
import com.appgrowstack.media.MediaPrivateGrant
import com.appgrowstack.media.MediaPrivateUrlError
import com.appgrowstack.media.MediaPrivateUrlSource
import com.appgrowstack.media.MediaSdk
import com.appgrowstack.rules.SetSignature
import com.appgrowstack.stack.AppGrowStack
import com.appgrowstack.stack.AppGrowStackRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File

public class MediaCatalogFetchFailure(public val status: Int) : Exception("media catalog fetch failed: HTTP $status")

public class MediaCatalogSignatureFailure : Exception("media catalog signature does not match")

public class AppGrowStackMediaCatalogSource(private val stack: AppGrowStack) : MediaCatalogSource {
    override suspend fun fetch(etag: String?): MediaCatalogFetch = withContext(Dispatchers.IO) {
        val base = stack.request("GET", "/v1/media/catalogs/${stack.publicKey}", MediaSdk.NAME, MediaSdk.VERSION)
        val headers = base.headers.filterKeys { it != "Authorization" } + (if (etag != null) mapOf("If-None-Match" to etag) else emptyMap())
        val response = stack.send(AppGrowStackRequest(base.method, base.url, headers, null))
        val country = country(response.header(COUNTRY_HEADER))
        when (response.status) {
            200 -> {
                val text = response.body.toString(Charsets.UTF_8)
                if (!SetSignature.verify(text, stack.signingKeys)) throw MediaCatalogSignatureFailure()
                MediaCatalogFetch.Fetched(text, response.header("ETag"), country)
            }
            304 -> MediaCatalogFetch.NotModified(country)
            else -> throw MediaCatalogFetchFailure(response.status)
        }
    }

    public companion object {
        public const val COUNTRY_HEADER: String = "AppGrowStack-Country"
        private val COUNTRY = Regex("[A-Z]{2}")

        internal fun country(raw: String?): String? =
            raw?.trim()?.uppercase()?.takeIf { COUNTRY.matches(it) && it != "XX" && it != "T1" }
    }
}

public class AppGrowStackMediaPrivateUrls(
    private val stack: AppGrowStack,
    private val userToken: suspend () -> String?,
) : MediaPrivateUrlSource {
    override suspend fun urls(sha256s: List<String>): MediaPrivateGrant {
        val token = userToken()?.takeIf { it.isNotEmpty() } ?: throw MediaPrivateUrlError.NotEntitled()
        val urls = mutableMapOf<String, String>()
        var until = Long.MAX_VALUE
        for (chunk in sha256s.chunked(MAX_ITEMS)) {
            val grant = send(chunk, token)
            urls += grant.urls
            until = minOf(until, grant.untilMs)
        }
        return MediaPrivateGrant(urls, until)
    }

    private suspend fun send(items: List<String>, token: String): MediaPrivateGrant = withContext(Dispatchers.IO) {
        val body = JsonObject(mapOf("items" to JsonArray(items.map(::JsonPrimitive)))).toString().toByteArray(Charsets.UTF_8)
        val base = stack.request("POST", "/v1/media/private-urls", MediaSdk.NAME, MediaSdk.VERSION, body = body, contentType = "application/json")
        val response = stack.send(AppGrowStackRequest(base.method, base.url, base.headers + (USER_HEADER to token), body))
        when (response.status) {
            in 200..299 -> runCatching {
                val root = Json.parseToJsonElement(response.body.toString(Charsets.UTF_8)).jsonObject
                MediaPrivateGrant(
                    root.getValue("urls").jsonObject.mapValues { it.value.jsonPrimitive.content },
                    root.getValue("until").jsonPrimitive.long,
                )
            }.getOrElse { throw MediaPrivateUrlError.Failed(response.status) }
            401, 403 -> throw MediaPrivateUrlError.NotEntitled()
            else -> throw MediaPrivateUrlError.Failed(response.status)
        }
    }

    public companion object {
        public const val USER_HEADER: String = "AppGrowStack-User"
        public const val MAX_ITEMS: Int = 50
    }
}

public class AppGrowStackMediaDownloader(private val stack: AppGrowStack) : MediaDownloader {
    override suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
        val headers = mapOf("AppGrowStack-Client" to stack.clientHeader(MediaSdk.NAME, MediaSdk.VERSION))
        val response = stack.send(AppGrowStackRequest("GET", url, headers, null))
        if (response.status !in 200..299) throw MediaDownloadFailure(response.status)
        response.body
    }
}

public const val MEDIA_DIRECTORY_NAME: String = "appgrowstack-media"

public fun AppGrowStack.mediaSource(): AppGrowStackMediaCatalogSource = AppGrowStackMediaCatalogSource(this)

public fun AppGrowStack.mediaPrivateUrls(userToken: suspend () -> String?): AppGrowStackMediaPrivateUrls =
    AppGrowStackMediaPrivateUrls(this, userToken)

public fun AppGrowStack.mediaDownloader(): AppGrowStackMediaDownloader = AppGrowStackMediaDownloader(this)

public fun AppGrowStack.mediaContext(appearance: MediaAppearance = MediaAppearance.LIGHT, scale: Double = 2.0, avif: Boolean = true): MediaContext =
    MediaContext(app.lang, app.platform, segments.ids(), appearance, avif, scale)

public fun AppGrowStack.startMedia(
    cacheDir: File,
    filesDir: File,
    avif: Boolean,
    storage: MediaCatalogStorage = FileMediaCatalogStorage(File(filesDir, MEDIA_DIRECTORY_NAME)),
    files: MediaFileStore = MediaFileStore(File(cacheDir, MEDIA_DIRECTORY_NAME), clock = clock),
    userToken: (suspend () -> String?)? = null,
    appearance: () -> MediaAppearance = { MediaAppearance.LIGHT },
    scale: () -> Double = { 2.0 },
    record: (MediaFailure) -> Unit,
): MediaLibrary = MediaLibrary(
    source = mediaSource(),
    storage = storage,
    files = files,
    downloader = mediaDownloader(),
    privateUrls = userToken?.let { mediaPrivateUrls(it) },
    clock = clock,
    context = { mediaContext(appearance(), scale(), avif) },
    record = record,
).also { MediaLibrary.current = it }
