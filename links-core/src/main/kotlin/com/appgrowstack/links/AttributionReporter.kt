package com.appgrowstack.links

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

public class AttributionReporter(
    private val installId: String,
    private val appVersion: String,
    private val resolver: AttributionResolver,
    private val storage: AttributionStorage,
    private val installReferrer: InstallReferrerSource = InstallReferrerSource.None,
    firstOpenAt: Long? = null,
    private val urlGraceMillis: Long = DEFAULT_URL_GRACE_MILLIS,
    maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    public companion object {
        public const val DEFAULT_URL_GRACE_MILLIS: Long = 3_000

        public const val DEFAULT_MAX_ATTEMPTS: Int = 20
    }

    private val maxAttempts = maxAttempts.coerceAtLeast(1)

    public val isFirstLaunch: Boolean

    private val urlNoted = CompletableDeferred<Unit>()
    private val inFlight = Mutex()

    init {
        val stored = storage.firstOpenAt
        isFirstLaunch = stored == null
        val earliest = listOfNotNull(stored, firstOpenAt, if (stored == null) clock() else null).min()
        if (earliest != stored) storage.firstOpenAt = earliest
    }

    public val attribution: Attribution? get() = storage.attribution

    public fun noteOpenedUrl(url: String) {
        if (!isFirstLaunch || storage.isFinished || storage.openedUrl != null) return
        if (!url.startsWith("https://") || url.toByteArray(Charsets.UTF_8).size > 2048) return
        storage.openedUrl = url
        urlNoted.complete(Unit)
    }

    public suspend fun reportIfNeeded(): Attribution? {
        if (storage.isFinished) return storage.attribution
        if (!inFlight.tryLock()) return null
        try {
            if (isFirstLaunch && storage.openedUrl == null) {
                coroutineScope {
                    val timer = launch {
                        sleep(urlGraceMillis)
                        urlNoted.complete(Unit)
                    }
                    urlNoted.await()
                    timer.cancel()
                }
            }
            val referrer = when (val read = installReferrer.read()) {
                is InstallReferrer.Found -> read.referrer.take(1024)
                InstallReferrer.None -> null
                InstallReferrer.RetryLater -> return null
            }
            val request = AttributionRequest(
                installId = installId,
                appVersion = appVersion,
                firstOpenAt = storage.firstOpenAt ?: 0,
                playInstallReferrer = referrer,
                openedUrl = storage.openedUrl,
            )
            return when (val answer = resolver.resolve(request)) {
                is AttributionResolution.Decided -> {
                    storage.attribution = answer.attribution
                    finish()
                    answer.attribution
                }
                AttributionResolution.Rejected -> {
                    finish()
                    null
                }
                AttributionResolution.RetryLater -> {
                    storage.attempts += 1
                    if (storage.attempts >= maxAttempts) finish()
                    null
                }
            }
        } finally {
            inFlight.unlock()
        }
    }

    private fun finish() {
        storage.isFinished = true
        storage.openedUrl = null
    }
}
