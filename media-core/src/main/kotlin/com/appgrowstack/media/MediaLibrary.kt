package com.appgrowstack.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Clock
import java.time.LocalDate

public class MediaLibrary(
    private val source: MediaCatalogSource,
    private val storage: MediaCatalogStorage,
    public val files: MediaFileStore,
    private val downloader: MediaDownloader = UrlConnectionMediaDownloader(),
    private val privateUrls: MediaPrivateUrlSource? = null,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val context: () -> MediaContext,
    private val record: (MediaFailure) -> Unit,
) {
    private val lock = Any()
    private var active: MediaCatalog? = storage.load()?.let { MediaCatalog.decode(it.text) }
    private val reported = mutableSetOf<MediaFailure>()
    private val grants = mutableMapOf<String, Pair<String, Long>>()
    private val inflight = mutableMapOf<String, CompletableDeferred<Result>>()

    private sealed interface Result {
        data class Ok(val file: File) : Result

        data class Failed(val reason: MediaFailureReason) : Result
    }

    private sealed interface Resolved {
        data class Found(val entry: MediaEntry, val pick: MediaPick) : Resolved

        data class Missing(val reason: MediaFailureReason) : Resolved
    }

    private sealed interface Signed {
        data class Url(val url: String) : Signed

        data class Refused(val reason: MediaFailureReason) : Signed
    }

    public val catalog: MediaCatalog? get() = synchronized(lock) { active }

    public val catalogVersion: Int get() = catalog?.version ?: 0

    public val country: String? get() = storage.country

    public suspend fun refresh(): Boolean {
        val saved = storage.load()
        val fetched = try {
            source.fetch(saved?.etag)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        return when (fetched) {
            is MediaCatalogFetch.NotModified -> {
                fetched.country?.let { storage.country = it }
                saved?.let { MediaCatalog.decode(it.text) }?.let { prefetch(it) }
                false
            }
            is MediaCatalogFetch.Fetched -> {
                val decoded = MediaCatalog.decode(fetched.text) ?: return false
                storage.save(MediaSavedCatalog(fetched.text, fetched.etag))
                fetched.country?.let { storage.country = it }
                val keep = synchronized(lock) {
                    if (active == null) active = decoded
                    decoded.fileNames + active!!.fileNames
                }
                withContext(Dispatchers.IO) { files.sweep(keep) }
                prefetch(decoded)
                true
            }
        }
    }

    public suspend fun prefetch() {
        val latest = storage.load()?.let { MediaCatalog.decode(it.text) } ?: catalog ?: return
        prefetch(latest)
    }

    public fun cleanUp(): List<String> {
        val keep = catalog?.fileNames.orEmpty() + storage.load()?.let { MediaCatalog.decode(it.text) }?.fileNames.orEmpty()
        return files.sweep(keep)
    }

    public fun device(appearance: MediaAppearance? = null, displayWidth: Double? = null, scale: Double? = null): MediaDevice {
        val context = context()
        return MediaDevice(
            today = LocalDate.now(clock).toString(),
            lang = context.lang,
            country = storage.country,
            segments = context.segments,
            platform = context.platform,
            appearance = appearance ?: context.appearance,
            avif = context.avif,
            scale = scale ?: context.scale,
            displayWidth = displayWidth,
        )
    }

    public fun entry(key: String): MediaEntry? = catalog?.media?.get(key)

    public fun pick(
        key: String,
        kind: MediaKind? = null,
        appearance: MediaAppearance? = null,
        displayWidth: Double? = null,
        scale: Double? = null,
    ): MediaPickResult = when (val found = resolve(key, kind, device(appearance, displayWidth, scale), catalog)) {
        is Resolved.Found -> MediaPickResult.Picked(found.pick)
        is Resolved.Missing -> MediaPickResult.Failed(found.reason)
    }

    public fun cachedFile(
        key: String,
        kind: MediaKind? = null,
        appearance: MediaAppearance? = null,
        displayWidth: Double? = null,
        scale: Double? = null,
    ): File? {
        val found = resolve(key, kind, device(appearance, displayWidth, scale), catalog) as? Resolved.Found ?: return null
        return stored(found.pick, found.entry)
    }

    public suspend fun file(
        key: String,
        kind: MediaKind? = null,
        appearance: MediaAppearance? = null,
        displayWidth: Double? = null,
        scale: Double? = null,
    ): MediaResult {
        val current = catalog
        val version = current?.version ?: 0
        return when (val found = resolve(key, kind, device(appearance, displayWidth, scale), current)) {
            is Resolved.Found -> {
                stored(found.pick, found.entry)?.let { return MediaResult.Ready(it) }
                when (val result = fetch(found.pick.file, found.entry, current!!)) {
                    is Result.Ok -> MediaResult.Ready(result.file)
                    is Result.Failed -> {
                        report(key, result.reason, version)
                        MediaResult.Fallback(result.reason)
                    }
                }
            }
            is Resolved.Missing -> {
                report(key, found.reason, version)
                MediaResult.Fallback(found.reason)
            }
        }
    }

    private fun resolve(key: String, kind: MediaKind?, device: MediaDevice, catalog: MediaCatalog?): Resolved {
        val entry = catalog?.media?.get(key) ?: return Resolved.Missing(MediaFailureReason.UNKNOWN_KEY)
        if (kind != null && kind != entry.kind) return Resolved.Missing(MediaFailureReason.KIND_MISMATCH)
        val pick = MediaPicker.pick(entry, device) ?: return Resolved.Missing(MediaFailureReason.NO_VARIANT)
        return Resolved.Found(entry, pick)
    }

    private fun stored(pick: MediaPick, entry: MediaEntry): File? {
        val wanted = pick.file.width ?: 0
        val larger = entry.variants[pick.variant].files
            .filter { it.type == pick.file.type && it.sha256 != pick.file.sha256 && (it.width ?: 0) >= wanted }
            .sortedBy { it.width ?: 0 }
        for (candidate in listOf(pick.file) + larger) {
            val name = candidate.fileName ?: continue
            val file = files.file(name) ?: continue
            files.touch(name)
            return file
        }
        return null
    }

    private suspend fun prefetch(catalog: MediaCatalog) {
        val device = device()
        for (key in catalog.media.keys.sorted()) {
            val entry = catalog.media.getValue(key)
            if (!entry.prefetch || entry.access != MediaAccess.PUBLIC) continue
            val pick = MediaPicker.pick(entry, device) ?: continue
            if (stored(pick, entry) != null) continue
            fetch(pick.file, entry, catalog)
        }
    }

    private suspend fun fetch(file: MediaFile, entry: MediaEntry, catalog: MediaCatalog): Result {
        val name = file.fileName ?: return Result.Failed(MediaFailureReason.DOWNLOAD_FAILED)
        files.file(name)?.let {
            files.touch(name)
            return Result.Ok(it)
        }
        val (deferred, owner) = synchronized(lock) {
            inflight[file.sha256]?.let { it to false } ?: CompletableDeferred<Result>().also { inflight[file.sha256] = it }.let { it to true }
        }
        if (!owner) return deferred.await()
        val result = try {
            download(file, name, entry, catalog)
        } catch (e: CancellationException) {
            synchronized(lock) { inflight.remove(file.sha256) }
            deferred.cancel(e)
            throw e
        }
        synchronized(lock) { inflight.remove(file.sha256) }
        deferred.complete(result)
        return result
    }

    private suspend fun download(file: MediaFile, name: String, entry: MediaEntry, catalog: MediaCatalog): Result {
        val url = when (entry.access) {
            MediaAccess.PUBLIC -> catalog.urlOf(file, entry) ?: return Result.Failed(MediaFailureReason.DOWNLOAD_FAILED)
            MediaAccess.PREMIUM -> when (val signed = privateUrl(file.sha256)) {
                is Signed.Url -> signed.url
                is Signed.Refused -> return Result.Failed(signed.reason)
            }
        }
        val bytes = try {
            downloader.download(url)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Result.Failed(MediaFailureReason.DOWNLOAD_FAILED)
        }
        if (MediaHash.sha256(bytes) != file.sha256) return Result.Failed(MediaFailureReason.HASH_MISMATCH)
        return try {
            Result.Ok(withContext(Dispatchers.IO) { files.write(bytes, name) })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.Failed(MediaFailureReason.DOWNLOAD_FAILED)
        }
    }

    private suspend fun privateUrl(sha256: String): Signed {
        val source = privateUrls ?: return Signed.Refused(MediaFailureReason.NOT_ENTITLED)
        val now = clock.millis()
        synchronized(lock) { grants[sha256] }?.let { (url, until) -> if (until - now > GRANT_MARGIN_MS) return Signed.Url(url) }
        return try {
            val grant = source.urls(listOf(sha256))
            synchronized(lock) { grant.urls.forEach { (key, url) -> grants[key] = url to grant.untilMs } }
            grant.urls[sha256]?.let { Signed.Url(it) } ?: Signed.Refused(MediaFailureReason.NOT_ENTITLED)
        } catch (e: CancellationException) {
            throw e
        } catch (_: MediaPrivateUrlError.NotEntitled) {
            Signed.Refused(MediaFailureReason.NOT_ENTITLED)
        } catch (_: Exception) {
            Signed.Refused(MediaFailureReason.DOWNLOAD_FAILED)
        }
    }

    private fun report(key: String, reason: MediaFailureReason, version: Int) {
        val failure = MediaFailure(key, reason, version)
        val first = synchronized(lock) { reported.add(failure) }
        if (first) record(failure)
    }

    public companion object {
        public const val GRANT_MARGIN_MS: Long = 30_000

        @Volatile
        public var current: MediaLibrary? = null
    }
}
