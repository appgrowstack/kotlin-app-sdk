package com.appgrowstack.auth

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64

public object AppleWebSignIn {
    public fun newCodeVerifier(random: SecureRandom = SecureRandom()): String = randomBase64Url(random)

    public fun codeChallenge(codeVerifier: String): String =
        Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode(MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII)))

    public fun startUrl(baseUrl: String, installId: String, codeVerifier: String): String =
        "${requireSecureBaseUrl(baseUrl)}/v1/auth/apple/web/start?installId=${URLEncoder.encode(installId, "UTF-8")}" +
            "&platform=android&codeChallenge=${codeChallenge(codeVerifier)}"

    public fun isReturn(url: String, returnUrl: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val expected = URI(returnUrl)
        require(expected.scheme.equals("https", ignoreCase = true) && expected.host != null) { "returnUrl must be https" }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.rawUserInfo != null || !uri.host.equals(expected.host, ignoreCase = true)) return false
        if (effectivePort(uri) != effectivePort(expected)) return false
        return (uri.rawPath ?: "") == (expected.rawPath ?: "")
    }

    public fun parseReturn(url: String, returnUrl: String, codeVerifier: String): AppleWebReturn? {
        if (!isReturn(url, returnUrl)) return null
        val query = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
        val params = runCatching {
            query.split('&').filter { it.isNotEmpty() }.associate { part ->
                val name = part.substringBefore('=')
                val value = part.substringAfter('=', missingDelimiterValue = "")
                URLDecoder.decode(name, "UTF-8") to URLDecoder.decode(value, "UTF-8")
            }
        }.getOrNull() ?: return null
        params["code"]?.takeIf { it.isNotEmpty() }?.let { return AppleWebReturn.Code(AppleWebCode(it, codeVerifier)) }
        params["error"]?.let { return AppleWebReturn.Failed(AppleWebFailure.fromWire(it)) }
        return null
    }

    private fun effectivePort(uri: URI): Int = if (uri.port == -1) 443 else uri.port
}

public class PendingAppleWebSignIn(
    private val file: SessionFile,
    private val baseUrl: String,
    private val returnUrl: String,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    private val lock = Any()

    init {
        requireSecureBaseUrl(baseUrl)
        AppleWebSignIn.isReturn(returnUrl, returnUrl)
    }

    public fun start(installId: String): String = synchronized(lock) {
        val verifier = AppleWebSignIn.newCodeVerifier(random)
        file.write(KEY_STARTED_AT, now().toString())
        file.write(KEY_VERIFIER, verifier)
        AppleWebSignIn.startUrl(baseUrl, installId, verifier)
    }

    public fun receive(url: String): AppleWebReturn? = synchronized(lock) {
        if (!AppleWebSignIn.isReturn(url, returnUrl)) return null
        val verifier = file.read(KEY_VERIFIER)
        val startedAt = file.read(KEY_STARTED_AT)?.toLongOrNull()
        file.remove(listOf(KEY_VERIFIER, KEY_STARTED_AT))
        if (verifier == null || startedAt == null || now() - startedAt !in 0..MAX_AGE_MS) return null
        AppleWebSignIn.parseReturn(url, returnUrl, verifier)
    }

    public companion object {
        public const val MAX_AGE_MS: Long = 10 * 60 * 1000L
        private const val KEY_VERIFIER = "apple_web_code_verifier"
        private const val KEY_STARTED_AT = "apple_web_started_at"
    }
}

public sealed interface AppleWebReturn {
    public data class Code(val credential: AppleWebCode) : AppleWebReturn

    public data class Failed(val failure: AppleWebFailure) : AppleWebReturn
}

public enum class AppleWebFailure(public val wire: String?) {
    InvalidState("invalid_state"),

    InvalidAppleToken("invalid_apple_token"),

    UserCancelled("user_cancelled_authorize"),

    AppleError("apple_error"),

    Unknown(null),
    ;

    public companion object {
        public fun fromWire(value: String): AppleWebFailure = entries.firstOrNull { it.wire == value } ?: Unknown
    }
}
