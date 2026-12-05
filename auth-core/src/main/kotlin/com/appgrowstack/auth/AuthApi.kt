package com.appgrowstack.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import java.io.IOException
import java.nio.channels.UnresolvedAddressException
import java.net.URI

public interface AuthApi {
    public suspend fun anonymous(installId: String): Session

    public suspend fun refresh(refreshToken: String): Session

    public suspend fun apple(identityToken: String, rawNonce: String, installId: String, accessToken: String?, mode: SignInMode): Session

    public suspend fun google(idToken: String, rawNonce: String, installId: String, accessToken: String?, mode: SignInMode): Session

    public suspend fun appleWebExchange(code: String, codeVerifier: String, installId: String, accessToken: String?, mode: SignInMode): Session

    public suspend fun unlink(provider: Provider, accessToken: String): AuthUser

    public suspend fun firebase(credential: LegacyCredential, installId: String): Session

    public suspend fun signOut(accessToken: String)
}

public fun requireSecureBaseUrl(baseUrl: String): String {
    val uri = runCatching { URI(baseUrl) }.getOrNull()
    val scheme = uri?.scheme?.lowercase()
    val host = uri?.host?.lowercase()
    require(host != null && uri.rawUserInfo == null && (scheme == "https" || (scheme == "http" && host in LOOPBACK_HOSTS))) {
        "baseUrl must be https"
    }
    return baseUrl.trimEnd('/')
}

private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]", "::1", "10.0.2.2")

public class AuthApiClient(
    baseUrl: String,
    engine: HttpClientEngine = CIO.create(),
    timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : AuthApi, AutoCloseable {
    private val base = requireSecureBaseUrl(baseUrl)
    private val http = HttpClient(engine) {
        expectSuccess = false
        install(HttpTimeout) { requestTimeoutMillis = timeoutMs }
    }

    override suspend fun anonymous(installId: String): Session =
        session("/v1/auth/anonymous", encode(InstallRequest.serializer(), InstallRequest(installId)), accessToken = null)

    override suspend fun refresh(refreshToken: String): Session =
        session("/v1/auth/refresh", encode(RefreshRequest.serializer(), RefreshRequest(refreshToken)), accessToken = null)

    override suspend fun apple(identityToken: String, rawNonce: String, installId: String, accessToken: String?, mode: SignInMode): Session =
        session("/v1/auth/apple", encode(AppleRequest.serializer(), AppleRequest(identityToken, rawNonce, installId, mode.wire)), accessToken)

    override suspend fun google(idToken: String, rawNonce: String, installId: String, accessToken: String?, mode: SignInMode): Session =
        session("/v1/auth/google", encode(IdTokenRequest.serializer(), IdTokenRequest(idToken, rawNonce, installId, mode.wire)), accessToken)

    override suspend fun appleWebExchange(code: String, codeVerifier: String, installId: String, accessToken: String?, mode: SignInMode): Session =
        session(
            "/v1/auth/apple/web/exchange",
            encode(AppleWebExchangeRequest.serializer(), AppleWebExchangeRequest(code, installId, codeVerifier, mode.wire)),
            accessToken,
        )

    override suspend fun unlink(provider: Provider, accessToken: String): AuthUser {
        val text = perform("/v1/auth/identities/${provider.wire}", body = null, accessToken = accessToken, method = HttpMethod.Delete)
        return decode(AuthUser.serializer(), text)
    }

    override suspend fun firebase(credential: LegacyCredential, installId: String): Session {
        val body = when (credential) {
            is LegacyCredential.IdToken -> FirebaseRequest(idToken = credential.token, installId = installId)
            is LegacyCredential.RefreshToken -> FirebaseRequest(refreshToken = credential.token, installId = installId)
        }
        return session("/v1/auth/firebase", encode(FirebaseRequest.serializer(), body), accessToken = null)
    }

    override suspend fun signOut(accessToken: String) {
        perform("/v1/auth/sign-out", body = null, accessToken = accessToken)
    }

    override fun close(): Unit = http.close()

    private fun <B> encode(serializer: KSerializer<B>, value: B): String = AuthJson.encodeToString(serializer, value)

    private suspend fun session(path: String, body: String, accessToken: String?): Session =
        decode(Session.serializer(), perform(path, body, accessToken))

    private fun <T> decode(serializer: KSerializer<T>, text: String): T {
        return try {
            AuthJson.decodeFromString(serializer, text)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            throw AuthError.MalformedResponse
        }
    }

    private suspend fun perform(path: String, body: String?, accessToken: String?, method: HttpMethod = HttpMethod.Post): String {
        val (status, text) = try {
            val response = http.request("$base$path") {
                this.method = method
                if (accessToken != null) header(HttpHeaders.Authorization, "Bearer $accessToken")
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            }
            response.status.value to response.bodyAsText()
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            throw AuthError.Offline
        } catch (_: UnresolvedAddressException) {
            throw AuthError.Offline
        }
        if (status in 200..299) return text
        val reason = runCatching { AuthJson.decodeFromString(ErrorBody.serializer(), text).error.reason }.getOrNull()
        throw when {
            status == 401 -> AuthError.Unauthorized(reason)
            status == 409 && reason == CREDENTIAL_ALREADY_IN_USE -> AuthError.CredentialAlreadyInUse
            status == 404 && reason == ACCOUNT_NOT_FOUND -> AuthError.AccountNotFound
            else -> AuthError.Server(status, reason ?: "unknown")
        }
    }

    public companion object {
        public const val DEFAULT_TIMEOUT_MS: Long = 20_000L
        public const val CREDENTIAL_ALREADY_IN_USE: String = "credential_already_in_use"
        public const val ACCOUNT_NOT_FOUND: String = "account_not_found"

        public const val INVALID_FIREBASE_REFRESH_TOKEN: String = "legacy_credential_rejected"

        public const val INVALID_FIREBASE_TOKEN: String = "invalid_firebase_token"

        public const val ACCOUNT_DELETED: String = "account_deleted"
    }
}
