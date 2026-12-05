package com.appgrowstack.auth

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class FakeWorker(private val now: () -> Long) {
    data class Call(val method: String, val path: String, val bearer: String?, val body: JsonObject?)

    val calls: MutableList<Call> = Collections.synchronizedList(mutableListOf())
    val paths: List<String> get() = synchronized(calls) { calls.map { it.path } }

    var accessTokenTtlMs = 24 * 60 * 60 * 1000L

    @Volatile
    var offline = false

    @Volatile
    var refreshRevoked = false

    @Volatile
    var firebaseDown = false

    @Volatile
    var firebaseRefreshRejected = false

    @Volatile
    var firebaseAccountDeleted = false

    @Volatile
    var signOutDown = false

    val identities: MutableMap<String, String> = Collections.synchronizedMap(mutableMapOf())

    val webCodes: MutableMap<String, String> = Collections.synchronizedMap(mutableMapOf())

    val webCodeChallenges: MutableMap<String, String> = Collections.synchronizedMap(mutableMapOf())

    val signedOut: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private val issued = AtomicInteger(0)
    private val users = AtomicInteger(0)

    private val devices: MutableMap<String, String> = Collections.synchronizedMap(mutableMapOf())

    private val tokens: MutableMap<String, String> = Collections.synchronizedMap(mutableMapOf())

    val engine = MockEngine { request ->
        val text = request.body.toByteArray().decodeToString()
        val body = if (text.isEmpty()) null else AuthJson.parseToJsonElement(text).jsonObject
        val bearer = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
        val path = request.url.encodedPath
        calls += Call(request.method.value, path, bearer, body)
        if (offline) throw IOException("offline")
        val (status, payload) = handle(request.method.value, path, bearer, body)
        respond(payload, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    fun existingSession(userId: String = "u-saved", expiresAt: Long = now() + accessTokenTtlMs): Session {
        val n = issued.incrementAndGet()
        val refresh = "device-$n.secret"
        devices[refresh] = userId
        tokens["access-$n"] = userId
        return Session(AuthUser(userId, emptyList(), createdAt = 0), "access-$n", expiresAt, refresh)
    }

    private fun handle(method: String, path: String, bearer: String?, body: JsonObject?): Pair<HttpStatusCode, String> = when {
        method == "DELETE" && path.startsWith("/v1/auth/identities/") -> unlink(path.substringAfterLast('/'), bearer)
        else -> post(path, bearer, body)
    }

    private fun post(path: String, bearer: String?, body: JsonObject?): Pair<HttpStatusCode, String> = when (path) {
        "/v1/auth/anonymous" -> HttpStatusCode.OK to issue("anon-${users.incrementAndGet()}")
        "/v1/auth/refresh" -> {
            val refresh = body.string("refreshToken")
            val userId = devices[refresh]
            if (refreshRevoked || userId == null) {
                HttpStatusCode.Unauthorized to error("invalid_refresh_token")
            } else {
                HttpStatusCode.OK to issue(userId, refresh)
            }
        }
        "/v1/auth/firebase" -> firebase(body)
        "/v1/auth/apple" -> if (body.string("nonce").isEmpty()) HttpStatusCode.BadRequest to error("bad_request") else
            provider("apple:" + body.string("identityToken"), bearer, body.string("mode"))
        "/v1/auth/google" -> if (body.string("nonce").isEmpty()) HttpStatusCode.BadRequest to error("bad_request") else
            provider("google:" + body.string("idToken"), bearer, body.string("mode"))
        "/v1/auth/apple/web/exchange" -> {
            val code = body.string("code")
            val subject = webCodes[code]
            val challenge = webCodeChallenges[code]
            if (body.string("codeVerifier").isEmpty()) {
                HttpStatusCode.BadRequest to error("bad_request")
            } else if (subject == null || (challenge != null && challenge != AppleWebSignIn.codeChallenge(body.string("codeVerifier")))) {
                HttpStatusCode.Unauthorized to error("invalid_code")
            } else {
                provider(subject, bearer, body.string("mode")).also { (status, _) -> if (status == HttpStatusCode.OK) webCodes.remove(code) }
            }
        }
        "/v1/auth/sign-out" -> if (signOutDown) HttpStatusCode.ServiceUnavailable to error("unavailable") else {
            val userId = bearer?.let { tokens.remove(it) }
            if (bearer == null || userId == null) {
                HttpStatusCode.Unauthorized to error("invalid_token")
            } else {
                signedOut += bearer
                HttpStatusCode.NoContent to ""
            }
        }
        else -> HttpStatusCode.NotFound to error("not_found")
    }

    private fun firebase(body: JsonObject?): Pair<HttpStatusCode, String> {
        val idToken = body.string("idToken")
        val refreshToken = body.string("refreshToken")
        return when {
            idToken.isEmpty() == refreshToken.isEmpty() -> HttpStatusCode.BadRequest to error("bad_request")
            firebaseDown -> HttpStatusCode.ServiceUnavailable to error("firebase_unavailable")
            refreshToken.isNotEmpty() && firebaseRefreshRejected -> HttpStatusCode.Unauthorized to error("legacy_credential_rejected")
            firebaseAccountDeleted -> HttpStatusCode.Gone to error("account_deleted")
            refreshToken.isNotEmpty() -> HttpStatusCode.OK to issue(refreshToken.removePrefix("firebase-refresh-"))
            else -> HttpStatusCode.OK to issue(idToken.removePrefix("firebase-token-"))
        }
    }

    private fun provider(subject: String, bearer: String?, mode: String): Pair<HttpStatusCode, String> {
        val owner = identities[subject]
        if (mode == "sign_in_existing") {
            return if (owner == null) HttpStatusCode.NotFound to error("account_not_found") else HttpStatusCode.OK to issue(owner)
        }
        if (bearer == null) {
            val userId = owner ?: "new-${users.incrementAndGet()}".also { identities[subject] = it }
            return HttpStatusCode.OK to issue(userId)
        }
        val userId = tokens[bearer] ?: return HttpStatusCode.Unauthorized to error("invalid_token")
        if (owner != null && owner != userId) return HttpStatusCode.Conflict to error("credential_already_in_use")
        identities[subject] = userId
        return HttpStatusCode.OK to issue(userId)
    }

    private fun unlink(provider: String, bearer: String?): Pair<HttpStatusCode, String> {
        val userId = bearer?.let { tokens[it] } ?: return HttpStatusCode.Unauthorized to error("invalid_token")
        val subject = synchronized(identities) { identities.entries.firstOrNull { it.value == userId && it.key.startsWith("$provider:") }?.key }
            ?: return HttpStatusCode.NotFound to error("identity_not_linked")
        identities.remove(subject)
        return HttpStatusCode.OK to user(userId)
    }

    private fun issue(userId: String, refresh: String? = null): String {
        val n = issued.incrementAndGet()
        val refreshToken = refresh ?: "device-$n.secret"
        devices[refreshToken] = userId
        tokens["access-$n"] = userId
        return """{"user":${user(userId)},""" +
            """"accessToken":"access-$n","accessTokenExpiresAt":${now() + accessTokenTtlMs},"refreshToken":"$refreshToken"}"""
    }

    private fun user(userId: String): String {
        val linked = synchronized(identities) { identities.filterValues { it == userId }.keys.map { it.substringBefore(':') }.distinct().sorted() }
            .ifEmpty { listOf("anonymous") }
        val quoted = linked.joinToString(",") { "\"" + it + "\"" }
        return """{"id":"$userId","linkedProviders":[$quoted],"createdAt":1}"""
    }

    private fun error(reason: String) = """{"error":{"reason":"$reason","message":"x"}}"""

    private fun JsonObject?.string(key: String): String = this?.get(key)?.jsonPrimitive?.content ?: ""
}
