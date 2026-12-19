package com.appgrowstack.analytics

import com.appgrowstack.environment.AppEnvironment
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

public data class EnvelopeContext(
    val installId: String,
    val appVersion: String,
    val build: String,
    val environment: AppEnvironment,
    val lang: String,
    val region: String,
) {
    public companion object {
        private val TRADITIONAL = setOf("TW", "HK", "MO")

        public fun languageTag(locale: Locale): String {
            val code = locale.language.takeIf { it.isNotEmpty() } ?: return ""
            val script = locale.script
            if (code == "zh") return "zh-" + script.ifEmpty { if (locale.country in TRADITIONAL) "Hant" else "Hans" }
            return if (script.isEmpty()) code else "$code-$script"
        }
    }
}

public data class EnvelopeDebug(val overrides: List<String>, val clockOffsetS: Long?)

public data class BatchResponse(val status: Int, val retryAfter: String? = null)

public fun interface BatchTransport {
    public suspend fun post(endpoint: String, body: ByteArray, headers: Map<String, String>): BatchResponse
}

public class UrlConnectionBatchTransport(private val timeoutMillis: Int = 20_000) : BatchTransport {
    override suspend fun post(endpoint: String, body: ByteArray, headers: Map<String, String>): BatchResponse {
        val connection = URI(endpoint).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            connection.doOutput = true
            headers.forEach { (field, value) -> connection.setRequestProperty(field, value) }
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            (if (status >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes() }
            return BatchResponse(status, connection.getHeaderField("Retry-After"))
        } finally {
            connection.disconnect()
        }
    }
}

public data class BatchPolicy(
    val maxEvents: Int = 100,
    val maxBytes: Int = 65_536,
    val capacity: Int = 500,
    val flushThreshold: Int = 100,
    val minimumIntervalMs: Long = 60_000,
) {
    public companion object {
        public val STANDARD: BatchPolicy = BatchPolicy()
    }
}

public data class FlushReport(val status: Status, val delivered: Int, val discarded: Int, val remaining: Int) {
    public sealed interface Status {
        public data object Emptied : Status
        public data class Throttled(val untilMs: Long) : Status
        public data object Busy : Status
        public data class Deferred(val untilMs: Long) : Status
    }
}

internal sealed interface BatchOutcome {
    data object Delivered : BatchOutcome
    data object Rejected : BatchOutcome
    data class RetryLater(val afterMs: Long?) : BatchOutcome

    companion object {
        fun of(response: BatchResponse): BatchOutcome = when (response.status) {
            in 200..299 -> Delivered
            401, 403, 408, 429, in 500..599 -> RetryLater(response.retryAfter?.trim()?.toLongOrNull()?.let { maxOf(0L, it) * 1_000 })
            else -> Rejected
        }
    }
}
