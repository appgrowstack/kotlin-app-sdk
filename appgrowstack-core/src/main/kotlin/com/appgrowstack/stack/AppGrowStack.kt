package com.appgrowstack.stack

import com.appgrowstack.rules.SetSignature
import com.appgrowstack.rules.SigningKey
import com.appgrowstack.environment.AppEnvironment

import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant

public class AppGrowStack(
    public val publicKey: String,
    signingKeys: List<SigningKey>,
    public val server: AppGrowStackServer = AppGrowStackServer.Production,
    installId: String,
    firstSeenAt: Instant? = null,
    public val app: AppGrowStackApp,
    clock: Clock = Clock.systemDefaultZone(),
    public val isInternalDevice: () -> Boolean = { false },
    private val storage: AppGrowStackStorage,
    deviceId: String? = null,
    public val storefront: suspend () -> String? = { null },
    private val http: AppGrowStackHttp = UrlConnectionAppGrowStackHttp(),
) {
    private val startedNanos = System.nanoTime()

    public val clock: AppGrowStackClock = clock as? AppGrowStackClock ?: AppGrowStackClock(clock)

    public val installId: String = installId.lowercase()

    public val firstSeenAt: Instant

    public val activity: AppGrowStackActivity = AppGrowStackActivity()

    internal val previewBox: AppGrowStackPreviewBox = AppGrowStackPreviewBox()

    public val deviceHash: String = Companion.deviceHash(publicKey, deviceId?.takeIf { it.isNotBlank() } ?: storedDeviceId(storage))

    private val androidId: String? = deviceId?.takeIf { it.isNotBlank() }

    public val assignmentId: String = androidId ?: this.installId

    public val assignmentSource: String = if (androidId != null) "android_id" else "install_id"

    public val segments: AppGrowStackSegments = AppGrowStackSegments(this)

    public val me: AppGrowStackMe = AppGrowStackMe(this, storage)

    public val signingKeys: List<SigningKey> = signingKeys.take(SetSignature.MAX_KEYS)

    public val misconfiguration: AppGrowStackMisconfiguration? =
        AppGrowStackMisconfiguration.SIGNING_KEYS_MISSING.takeIf { server == AppGrowStackServer.Production && signingKeys.isEmpty() }

    init {
        check(misconfiguration == null || app.environment.reason != AppEnvironment.Reason.DEBUGGABLE) {
            "AppGrowStack: signingKeys is empty on the production server, so a changed set would not be noticed"
        }
        val stored = storage.firstSeenAt
        val earliest = listOfNotNull(stored, firstSeenAt).minOrNull() ?: clock.instant()
        if (stored != earliest) storage.firstSeenAt = earliest
        this.firstSeenAt = earliest
    }

    public val startMs: Long = (System.nanoTime() - startedNanos) / 1_000_000

    internal val personBox: AppGrowStackPersonBox = AppGrowStackPersonBox(storage)

    public fun person(): String = personBox.id ?: installId

    public fun adoptedPerson(): String? = personBox.id

    public fun adopt(identity: AppGrowStackIdentity) {
        val id = AppGrowStackIdentity.validPersonId(identity.personId) ?: return
        personBox.set(id, identity.mergedFrom?.let(AppGrowStackIdentity::validPersonId))
    }

    public fun forgetPerson() {
        personBox.set(AppGrowStackPersonBox.SIGNED_OUT)
    }

    public fun forgetFirstSeen() {
        storage.firstSeenAt = null
    }

    public fun forgetLocalState() {
        storage.firstSeenAt = null
        me.forget()
        forgetPerson()
    }

    public fun clientHeader(sdk: String, version: String): String = "${app.platform}/${app.version}/$sdk/$version"

    public fun request(
        method: String,
        path: String,
        sdk: String,
        version: String,
        query: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
    ): AppGrowStackRequest {
        val q = if (query.isEmpty()) "" else "?" + query.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        val headers = buildMap {
            put("Authorization", "Bearer $publicKey")
            put("AppGrowStack-Client", clientHeader(sdk, version))
            put("AppGrowStack-Device", deviceHash)
            put("AppGrowStack-Install", installId)
            put("AppGrowStack-Environment", app.environment.header)
            if (contentType != null) put("Content-Type", contentType)
        }
        return AppGrowStackRequest(method, server.baseUrl.trimEnd('/') + path + q, headers, body)
    }

    public fun send(request: AppGrowStackRequest): AppGrowStackResponse = http.send(request)

    public fun open(request: AppGrowStackRequest): AppGrowStackStream = http.open(request)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    public companion object {
        public fun deviceHash(publicKey: String, deviceId: String): String =
            MessageDigest.getInstance("SHA-256").digest("$publicKey:$deviceId".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        private fun storedDeviceId(storage: AppGrowStackStorage): String =
            storage.deviceId ?: java.util.UUID.randomUUID().toString().also { storage.deviceId = it }
    }
}

public enum class AppGrowStackMisconfiguration(public val wire: String) {
    SIGNING_KEYS_MISSING("signing_keys_missing"),
}

public sealed interface AppGrowStackServer {
    public val baseUrl: String

    public data object Production : AppGrowStackServer {
        override val baseUrl: String = "https://api.appgrowstack.com"
    }

    public data object Staging : AppGrowStackServer {
        override val baseUrl: String = "https://api-staging.appgrowstack.com"
    }

    public data class Local(override val baseUrl: String) : AppGrowStackServer
}

public data class AppGrowStackApp(
    val version: String,
    val build: String,
    val environment: AppEnvironment,
    val lang: String,
    val region: String? = null,
    val platform: String = "android",
) {
    val channel: String get() = environment.channel
}

public interface AppGrowStackStorage {
    public var firstSeenAt: Instant?

    public var deviceId: String?
        get() = null
        set(@Suppress("UNUSED_PARAMETER") value) {}

    public var me: String?
        get() = null
        set(@Suppress("UNUSED_PARAMETER") value) {}

    public var personId: String?
        get() = null
        set(@Suppress("UNUSED_PARAMETER") value) {}
}

public class MemoryAppGrowStackStorage(
    override var firstSeenAt: Instant? = null,
    override var deviceId: String? = null,
    override var me: String? = null,
    override var personId: String? = null,
) : AppGrowStackStorage

public data class AppGrowStackIdentity(
    val personId: String,
    val merged: Boolean,
    val mergedFrom: String? = null,
) {
    public companion object {
        private val PERSON_ID = Regex("uid:[A-Za-z0-9._-]{1,128}|[a-z0-9-]{8,64}")

        public fun validPersonId(raw: String): String? = raw.takeIf { PERSON_ID.matches(it) }

        public fun fromJson(json: String): AppGrowStackIdentity? = runCatching {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(json).jsonObject
            AppGrowStackIdentity(
                personId = o.getValue("person_id").jsonPrimitive.content,
                merged = o.getValue("merged").jsonPrimitive.boolean,
                mergedFrom = o["merged_from"]?.jsonPrimitive?.contentOrNull,
            )
        }.getOrNull()
    }
}

public class AppGrowStackRequest(
    public val method: String,
    public val url: String,
    public val headers: Map<String, String>,
    public val body: ByteArray?,
)

public class AppGrowStackResponse(
    public val status: Int,
    public val body: ByteArray,
    public val headers: Map<String, String> = emptyMap(),
) {
    public fun header(name: String): String? = headers[name.lowercase()]
}

public fun interface AppGrowStackHttp {
    public fun send(request: AppGrowStackRequest): AppGrowStackResponse

    public fun open(request: AppGrowStackRequest): AppGrowStackStream = SentAppGrowStackStream { send(request) }
}

public class UrlConnectionAppGrowStackHttp(private val timeoutMillis: Int = 20_000) : AppGrowStackHttp {
    override fun send(request: AppGrowStackRequest): AppGrowStackResponse {
        val connection = URI(request.url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = request.method
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            request.headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            if (request.body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(request.body) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val headers = connection.headerFields.entries
                .filter { (name, values) -> name != null && values.isNotEmpty() }
                .associate { (name, values) -> name.lowercase() to values.first() }
            return AppGrowStackResponse(status, stream?.use { it.readBytes() } ?: ByteArray(0), headers)
        } finally {
            connection.disconnect()
        }
    }

    override fun open(request: AppGrowStackRequest): AppGrowStackStream = UrlConnectionAppGrowStackStream(request, timeoutMillis)
}
