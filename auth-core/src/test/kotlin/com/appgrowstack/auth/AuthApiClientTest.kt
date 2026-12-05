package com.appgrowstack.auth

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.nio.channels.UnresolvedAddressException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class AuthApiClientTest {
    private var clock = 1_000L
    private val worker = FakeWorker { clock }
    private val api = AuthApiClient(baseUrl = "https://worker.test/", engine = worker.engine)

    private fun replying(status: HttpStatusCode, body: String) = AuthApiClient(
        baseUrl = "https://worker.test",
        engine = MockEngine { respond(body, status, headersOf(HttpHeaders.ContentType, "application/json")) },
    )

    @Test
    fun `宛先は https だけ。http はトークンが平文で流れるので作れない（loopback とエミュレータの 10・0・2・2 は除く）`() {
        assertFailsWith<IllegalArgumentException> { AuthApiClient(baseUrl = "http://api.example.com", engine = worker.engine) }
        assertFailsWith<IllegalArgumentException> { AuthApiClient(baseUrl = "api.example.com", engine = worker.engine) }
        assertFailsWith<IllegalArgumentException> { AuthApiClient(baseUrl = "ftp://api.example.com", engine = worker.engine) }
        AuthApiClient(baseUrl = "http://localhost:8787", engine = worker.engine).close()
        AuthApiClient(baseUrl = "http://127.0.0.1:8787", engine = worker.engine).close()
        AuthApiClient(baseUrl = "http://10.0.2.2:8787", engine = worker.engine).close()
    }

    @Test
    fun `anonymous は installId だけを送り、トークンを付けない`() = runTest {
        val session = api.anonymous("install-1")
        assertEquals("anon-1", session.user.id)
        assertEquals(clock + worker.accessTokenTtlMs, session.accessTokenExpiresAt)
        val call = worker.calls.single()
        assertEquals("/v1/auth/anonymous", call.path)
        assertNull(call.bearer)
        assertEquals("""{"installId":"install-1"}""", call.body.toString())
    }

    @Test
    fun `apple と google はトークンがあれば Bearer を付けてつなぐ`() = runTest {
        val anonymous = api.anonymous("install-1")
        val linked = api.google("g-sub", "raw-nonce", "install-1", anonymous.accessToken, SignInMode.LinkOrSignIn)
        assertEquals(anonymous.user.id, linked.user.id)
        assertEquals(setOf(Provider.Google), linked.user.providers)
        assertEquals(anonymous.accessToken, worker.calls.last().bearer)
        assertEquals("""{"idToken":"g-sub","nonce":"raw-nonce","installId":"install-1","mode":"link_or_sign_in"}""", worker.calls.last().body.toString())

        assertEquals(
            AuthError.AccountNotFound,
            assertFailsWith<AuthError> { api.apple("a-sub", "raw-nonce", "install-1", accessToken = null, mode = SignInMode.SignInExisting) },
        )
        assertNull(worker.calls.last().bearer)
        assertEquals("""{"identityToken":"a-sub","nonce":"raw-nonce","installId":"install-1","mode":"sign_in_existing"}""", worker.calls.last().body.toString())
    }

    @Test
    fun `401 は reason 付きの Unauthorized・409 は CredentialAlreadyInUse・ほかは Server`() = runTest {
        assertEquals(
            AuthError.Unauthorized("invalid_refresh_token"),
            assertFailsWith<AuthError> { api.refresh("unknown.secret") },
        )
        assertEquals(
            AuthError.CredentialAlreadyInUse,
            assertFailsWith<AuthError> {
                replying(HttpStatusCode.Conflict, """{"error":{"reason":"credential_already_in_use","message":"x"}}""").apple("t", "n", "i", "a", SignInMode.LinkOrSignIn)
            },
        )
        assertEquals(
            AuthError.Server(503, "unknown"),
            assertFailsWith<AuthError> { replying(HttpStatusCode.ServiceUnavailable, "<html>").anonymous("i") },
        )
    }

    @Test
    fun `形の違う返事は MalformedResponse・届かなければ Offline`() = runTest {
        assertEquals(AuthError.MalformedResponse, assertFailsWith<AuthError> { replying(HttpStatusCode.OK, "{}").anonymous("i") })
        worker.offline = true
        assertEquals(AuthError.Offline, assertFailsWith<AuthError> { api.anonymous("i") })
    }

    @Test
    fun `DNS が引けない（UnresolvedAddressException）も Offline`() = runTest {
        val api = AuthApiClient(baseUrl = "https://worker.test", engine = MockEngine { throw UnresolvedAddressException() })
        assertEquals(AuthError.Offline, assertFailsWith<AuthError> { api.anonymous("i") })
    }

    @Test
    fun `本物の CIO で引けない宛先へ送っても Offline`() = runBlocking {
        val api = AuthApiClient(baseUrl = "https://app-auth-offline-check.invalid")
        val error = runCatching { api.anonymous("i") }.exceptionOrNull()
        api.close()
        assertEquals(AuthError.Offline, error)
    }

    @Test
    fun `サインアウトは Bearer だけを送り、204 を受ける`() = runTest {
        val session = api.anonymous("install-1")
        api.signOut(session.accessToken)
        val call = worker.calls.last()
        assertEquals("/v1/auth/sign-out", call.path)
        assertEquals(session.accessToken, call.bearer)
        assertNull(call.body)
    }

    @Test
    fun `Apple の Web のコードは exchange に mode と一緒に送る`() = runTest {
        worker.webCodes["code-1"] = "apple:a-sub"
        val session = api.appleWebExchange("code-1", "verifier-1", "install-1", accessToken = null, mode = SignInMode.LinkOrSignIn)
        assertEquals(setOf(Provider.Apple), session.user.providers)
        val call = worker.calls.single()
        assertEquals("/v1/auth/apple/web/exchange", call.path)
        assertEquals("""{"code":"code-1","installId":"install-1","codeVerifier":"verifier-1","mode":"link_or_sign_in"}""", call.body.toString())
        assertEquals(
            AuthError.Unauthorized("invalid_code"),
            assertFailsWith<AuthError> { api.appleWebExchange("code-1", "verifier-1", "install-1", accessToken = null, mode = SignInMode.LinkOrSignIn) },
        )
    }

    @Test
    fun `外すと DELETE で外した後の利用者を受け、つないでいなければ 404`() = runTest {
        val linked = api.google("g-sub", "raw-nonce", "install-1", api.anonymous("install-1").accessToken, SignInMode.LinkOrSignIn)
        val user = api.unlink(Provider.Google, linked.accessToken)
        assertEquals(linked.user.id, user.id)
        assertEquals(listOf("anonymous"), user.linkedProviders)
        val call = worker.calls.last()
        assertEquals("DELETE", call.method)
        assertEquals("/v1/auth/identities/google", call.path)
        assertEquals(linked.accessToken, call.bearer)
        assertEquals(
            AuthError.Server(404, "identity_not_linked"),
            assertFailsWith<AuthError> { api.unlink(Provider.Google, linked.accessToken) },
        )
    }

    @Test
    fun `firebase は ID トークンなら idToken、リフレッシュトークンなら refreshToken だけを送る`() = runTest {
        assertEquals("uid-1", api.firebase(LegacyCredential.IdToken("firebase-token-uid-1"), "install-1").user.id)
        assertEquals("""{"idToken":"firebase-token-uid-1","installId":"install-1"}""", worker.calls.last().body.toString())
        assertEquals("uid-2", api.firebase(LegacyCredential.RefreshToken("firebase-refresh-uid-2"), "install-1").user.id)
        assertEquals("""{"refreshToken":"firebase-refresh-uid-2","installId":"install-1"}""", worker.calls.last().body.toString())
        assertNull(worker.calls.last().bearer)
    }

    @Test
    fun `firebase で Google が断ったら Unauthorized・消したアカウントは 410・届かなければ 503`() = runTest {
        val refresh = LegacyCredential.RefreshToken("firebase-refresh-uid-1")
        worker.firebaseRefreshRejected = true
        assertEquals(AuthError.Unauthorized("legacy_credential_rejected"), assertFailsWith<AuthError> { api.firebase(refresh, "i") })
        worker.firebaseRefreshRejected = false
        worker.firebaseAccountDeleted = true
        assertEquals(AuthError.Server(410, "account_deleted"), assertFailsWith<AuthError> { api.firebase(refresh, "i") })
        worker.firebaseAccountDeleted = false
        worker.firebaseDown = true
        assertEquals(AuthError.Server(503, "firebase_unavailable"), assertFailsWith<AuthError> { api.firebase(refresh, "i") })
    }

    @Test
    fun `LegacyCredential の toString はトークンを出さない`() {
        assertEquals("LegacyCredential.RefreshToken", LegacyCredential.RefreshToken("secret").toString())
        assertEquals("LegacyCredential.IdToken", LegacyCredential.IdToken("secret").toString())
    }
}
