package com.appgrowstack.auth

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionManagerTest {
    private var clock = 1_000_000L
    private val worker = FakeWorker { clock }
    private val api = AuthApiClient(baseUrl = "https://worker.test", engine = worker.engine)
    private val store = InMemorySessionStore()

    private class Legacy(var uid: String?, private val refresh: Boolean = false) : LegacySessionSource {
        val asked = AtomicInteger(0)
        val cleared = AtomicInteger(0)
        override suspend fun legacyCredential(): LegacyCredential? {
            asked.incrementAndGet()
            val uid = uid ?: return null
            return if (refresh) LegacyCredential.RefreshToken("firebase-refresh-$uid") else LegacyCredential.IdToken("firebase-token-$uid")
        }

        override suspend fun clearLegacy() {
            cleared.incrementAndGet()
            uid = null
        }
    }

    private class FlakyStore : SessionStore {
        val inner = InMemorySessionStore()
        @Volatile
        var failSave = false
        override suspend fun load(): Session? = inner.load()
        override suspend fun save(session: Session) {
            if (failSave) throw java.io.IOException("disk full")
            inner.save(session)
        }
        override suspend fun clear() = inner.clear()
    }

    private fun manager(legacy: LegacySessionSource? = null, createsAnonymous: Boolean = true, store: SessionStore = this.store) =
        SessionManager(api = api, store = store, installId = { "install-1" }, legacy = legacy, createsAnonymous = createsAnonymous, now = { clock })

    @Test
    fun `新しい端末は匿名で始めて保存する`() = runTest {
        val session = manager().session()
        assertEquals(listOf("/v1/auth/anonymous"), worker.paths)
        assertEquals(session, store.load())
        assertEquals("anon-1", session.user.id)
    }

    @Test
    fun `保存したセッションの期限が5分より先なら通信しない`() = runTest {
        val saved = worker.existingSession(expiresAt = clock + SessionManager.REFRESH_MARGIN_MS + 1)
        store.save(saved)
        val sessions = manager()
        assertEquals(saved.accessToken, sessions.accessToken(rejected = null))
        assertEquals("u-saved", sessions.user.value?.id)
        assertTrue(worker.paths.isEmpty())
    }

    @Test
    fun `期限が5分を切っていれば使う前に再取得し、リフレッシュトークンは替えない`() = runTest {
        val saved = worker.existingSession(expiresAt = clock + SessionManager.REFRESH_MARGIN_MS)
        store.save(saved)
        val session = manager().session()
        assertEquals(listOf("/v1/auth/refresh"), worker.paths)
        assertNotEquals(saved.accessToken, session.accessToken)
        assertEquals(saved.refreshToken, session.refreshToken)
        assertEquals(session, store.load())
    }

    @Test
    fun `期限の前の再取得が届かなくても、期限が残っていれば今のトークンで続ける`() = runTest {
        val saved = worker.existingSession(expiresAt = clock + 60_000)
        store.save(saved)
        worker.offline = true
        assertEquals(saved.accessToken, manager().accessToken(rejected = null))
    }

    @Test
    fun `期限が切れていて届かなければ Offline`() = runTest {
        store.save(worker.existingSession(expiresAt = clock - 1))
        worker.offline = true
        assertEquals(AuthError.Offline, assertFailsWith<AuthError> { manager().session() })
    }

    @Test
    fun `同時に何本来ても匿名の人は1人だけ作る`() = runTest {
        val sessions = manager()
        val tokens = List(5) { async { sessions.accessToken(rejected = null) } }.awaitAll()
        assertEquals(listOf("/v1/auth/anonymous"), worker.paths)
        assertEquals(1, tokens.toSet().size)
    }

    @Test
    fun `古い Firebase のユーザーがいれば交換し、user id は Firebase の uid のまま`() = runTest {
        val legacy = Legacy("firebase-uid-1")
        val session = manager(legacy).session()
        assertEquals("firebase-uid-1", session.user.id)
        assertEquals(listOf("/v1/auth/firebase"), worker.paths)
        assertEquals("""{"idToken":"firebase-token-firebase-uid-1","installId":"install-1"}""", worker.calls.single().body.toString())

        manager(legacy).session()
        assertEquals(1, legacy.asked.get())
    }

    @Test
    fun `交換に失敗しても匿名を作らず、次の呼び出しでやり直す`() = runTest {
        val sessions = manager(Legacy("firebase-uid-1"))
        worker.firebaseDown = true
        assertEquals(AuthError.Server(503, "firebase_unavailable"), assertFailsWith<AuthError> { sessions.session() })
        worker.firebaseDown = false
        worker.offline = true
        assertEquals(AuthError.Offline, assertFailsWith<AuthError> { sessions.session() })
        assertNull(store.load())

        worker.offline = false
        assertEquals("firebase-uid-1", sessions.session().user.id)
        assertTrue("/v1/auth/anonymous" !in worker.paths)
    }

    @Test
    fun `古いユーザーの ID トークンを取れなくても匿名を作らない`() = runTest {
        val sessions = manager(LegacySessionSource { throw IllegalStateException("firebase is not reachable") })
        assertFailsWith<IllegalStateException> { sessions.session() }
        assertTrue(worker.paths.isEmpty())
        assertNull(store.load())
    }

    @Test
    fun `古いユーザーがいなければ匿名で始める`() = runTest {
        val legacy = Legacy(uid = null)
        assertEquals("anon-1", manager(legacy).session().user.id)
        assertEquals(listOf("/v1/auth/anonymous"), worker.paths)
    }

    @Test
    fun `端末に残ったリフレッシュトークンを refreshToken で交換し、保存してから古いログインを消す`() = runTest {
        val legacy = Legacy("firebase-uid-1", refresh = true)
        val session = manager(legacy).session()
        assertEquals("firebase-uid-1", session.user.id)
        assertEquals("""{"refreshToken":"firebase-refresh-firebase-uid-1","installId":"install-1"}""", worker.calls.single().body.toString())
        assertEquals(session, store.load())
        assertEquals(1, legacy.cleared.get())
    }

    @Test
    fun `Google がリフレッシュトークンを断ったら古いログインを消し、通常の始まり方に進む`() = runTest {
        val legacy = Legacy("firebase-uid-1", refresh = true)
        worker.firebaseRefreshRejected = true
        val session = manager(legacy).session()
        assertEquals("anon-1", session.user.id)
        assertEquals(listOf("/v1/auth/firebase", "/v1/auth/anonymous"), worker.paths)
        assertEquals(1, legacy.cleared.get())
    }

    @Test
    fun `消したアカウントの古いログインも消して通常の始まり方に進む`() = runTest {
        val legacy = Legacy("firebase-uid-1", refresh = true)
        worker.firebaseAccountDeleted = true
        assertEquals("anon-1", manager(legacy).session().user.id)
        assertEquals(1, legacy.cleared.get())
    }

    @Test
    fun `Google に届かない 503 では古いログインを残し、匿名を作らない`() = runTest {
        val legacy = Legacy("firebase-uid-1", refresh = true)
        worker.firebaseDown = true
        assertFailsWith<AuthError.Server> { manager(legacy).session() }
        assertEquals(0, legacy.cleared.get())
        assertTrue("/v1/auth/anonymous" !in worker.paths)
    }

    @Test
    fun `交換したセッションを保存できなければ Storage で返し、古いログインは消さない`() = runTest {
        val flaky = FlakyStore().apply { failSave = true }
        val legacy = Legacy("firebase-uid-1", refresh = true)
        val sessions = manager(legacy, store = flaky)
        val error = assertFailsWith<AuthError.Storage> { sessions.session() }
        assertIs<java.io.IOException>(error.cause)
        assertEquals(0, legacy.cleared.get())
        assertEquals("firebase-uid-1", sessions.session().user.id)
    }

    @Test
    fun `保存の IOException は外に出さず Storage に包む`() = runTest {
        val flaky = FlakyStore()
        val sessions = manager(store = flaky)
        val first = sessions.session()
        flaky.failSave = true
        assertFailsWith<AuthError.Storage> { sessions.accessToken(rejected = first.accessToken) }
    }

    @Test
    fun `古いログインが読めなければ LegacyUnreadable で返し、abandonLegacy の後は通常の始まり方に進む`() = runTest {
        val sessions = manager(LegacySessionSource { throw FirebaseStoredUserUnreadable(FirebaseStoredUserUnreadable.Kind.MasterKeyMissing) })
        assertEquals(AuthError.LegacyUnreadable("master_key_missing"), assertFailsWith<AuthError> { sessions.session() })
        assertTrue(worker.paths.isEmpty())
        sessions.abandonLegacy()
        assertEquals("anon-1", sessions.session().user.id)
    }

    @Test
    fun `匿名を作らない設定では、セッションも古いログインも無ければ SignedOut で何も送らない`() = runTest {
        val sessions = manager(Legacy(uid = null), createsAnonymous = false)
        assertEquals(AuthError.SignedOut, assertFailsWith<AuthError> { sessions.session() })
        assertTrue(worker.paths.isEmpty())
        assertNull(sessions.user.value)
    }

    @Test
    fun `匿名を作らない設定でも古いログインは交換する`() = runTest {
        assertEquals("firebase-uid-1", manager(Legacy("firebase-uid-1", refresh = true), createsAnonymous = false).session().user.id)
    }

    @Test
    fun `匿名を作らない設定で Google が断ったら、古いログインを消してサインアウトのまま`() = runTest {
        val legacy = Legacy("firebase-uid-1", refresh = true)
        worker.firebaseRefreshRejected = true
        assertEquals(AuthError.SignedOut, assertFailsWith<AuthError> { manager(legacy, createsAnonymous = false).session() })
        assertEquals(1, legacy.cleared.get())
        assertTrue("/v1/auth/anonymous" !in worker.paths)
    }

    @Test
    fun `匿名を作らない設定で再取得が 401 ならセッションを消してサインアウトのまま`() = runTest {
        store.save(worker.existingSession(userId = "owner-1", expiresAt = clock - 1))
        val sessions = manager(createsAnonymous = false)
        worker.refreshRevoked = true
        assertEquals(AuthError.SignedOut, assertFailsWith<AuthError> { sessions.session() })
        assertNull(store.load())
        assertNull(sessions.user.value)
        assertTrue("/v1/auth/anonymous" !in worker.paths)
    }

    @Test
    fun `匿名を作らない設定でもサインインはでき、サインアウトの後は SignedOut`() = runTest {
        val sessions = manager(createsAnonymous = false)
        assertEquals("new-1", sessions.signIn(ProviderCredential(Provider.Google, "g-sub", "raw-nonce")).id)
        assertEquals("new-1", sessions.session().user.id)
        sessions.signOut()
        assertEquals(AuthError.SignedOut, assertFailsWith<AuthError> { sessions.session() })
    }

    @Test
    fun `別の要求が取り直した後に古いトークンの 401 が来ても、もう一度は取り直さない`() = runTest {
        val sessions = manager()
        val rejected = sessions.accessToken(rejected = null)
        val renewed = sessions.accessToken(rejected = rejected)
        assertEquals(renewed, sessions.accessToken(rejected = rejected))
        assertEquals(listOf("/v1/auth/anonymous", "/v1/auth/refresh"), worker.paths)
        assertNotEquals(renewed, sessions.accessToken(rejected = renewed))
        assertEquals(2, worker.paths.count { it == "/v1/auth/refresh" })
    }

    @Test
    fun `401 の後の再取得は、同時に何本来ても1回にまとめる`() = runTest {
        val sessions = manager()
        val rejected = sessions.accessToken(rejected = null)
        val tokens = List(5) { async { sessions.accessToken(rejected = rejected) } }.awaitAll()
        assertEquals(listOf("/v1/auth/anonymous", "/v1/auth/refresh"), worker.paths)
        assertEquals(1, tokens.toSet().size)
        assertNotEquals(rejected, tokens.first())
    }

    @Test
    fun `authorized は 401 なら1回だけ再取得して送り直し、2回目の返事はそのまま返す`() = runTest {
        val sessions = manager()
        val sent = mutableListOf<String>()
        val status = sessions.authorized({ it == 401 }) { token ->
            sent += token
            401
        }
        assertEquals(401, status)
        assertEquals(2, sent.size)
        assertNotEquals(sent[0], sent[1])
        assertEquals(listOf("/v1/auth/anonymous", "/v1/auth/refresh"), worker.paths)
        assertEquals(sent[1], store.load()?.accessToken)
    }

    @Test
    fun `再取得が 401 ならセッションを消して匿名で始め直し、古いユーザーは交換しない`() = runTest {
        store.save(worker.existingSession(userId = "firebase-uid-1", expiresAt = clock - 1))
        val legacy = Legacy("firebase-uid-1")
        val sessions = manager(legacy)
        worker.refreshRevoked = true
        val session = sessions.session()
        assertEquals("anon-1", session.user.id)
        assertEquals(listOf("/v1/auth/refresh", "/v1/auth/anonymous"), worker.paths)
        assertEquals(0, legacy.asked.get())
        assertEquals("anon-1", sessions.user.value?.id)
        assertEquals(session, store.load())
    }

    @Test
    fun `今の人に Google をつなぐと id は変わらない`() = runTest {
        val sessions = manager()
        val anonymous = sessions.session()
        val result = sessions.link(ProviderCredential(Provider.Google, "g-sub", "raw-nonce"))
        val linked = assertIs<LinkResult.Linked>(result)
        assertEquals(anonymous.user.id, linked.user.id)
        assertEquals(setOf(Provider.Google), store.load()?.user?.providers)
        assertEquals(anonymous.accessToken, worker.calls.last().bearer)
    }

    @Test
    fun `別の人に付いていれば AlreadyInUse を返し、signInExisting でその人に入って前の端末を無効にする`() = runTest {
        worker.identities["apple:a-sub"] = "owner-1"
        val sessions = manager()
        val anonymous = sessions.session()
        val credential = ProviderCredential(Provider.Apple, "a-sub", "raw-nonce")
        val result = assertIs<LinkResult.AlreadyInUse>(sessions.link(credential))
        assertEquals("anon-1", store.load()?.user?.id)

        val user = sessions.signInExisting(result.credential)
        assertEquals("owner-1", user?.id)
        assertEquals("owner-1", sessions.user.value?.id)
        assertEquals("owner-1", store.load()?.user?.id)
        val exchange = worker.calls.first { it.path == "/v1/auth/apple" && it.body.toString().contains("sign_in_existing") }
        assertEquals(anonymous.accessToken, exchange.bearer)
        assertEquals("/v1/auth/sign-out", worker.paths.last())
        assertEquals(listOf(anonymous.accessToken), worker.signedOut)
    }

    @Test
    fun `signIn で同じ人のままなら前の端末をサインアウトしない`() = runTest {
        val sessions = manager()
        sessions.link(ProviderCredential(Provider.Google, "g-sub", "raw-nonce"))
        val user = sessions.signIn(ProviderCredential(Provider.Google, "g-sub", "raw-nonce"))
        assertEquals("anon-1", user.id)
        assertTrue(worker.signedOut.isEmpty())
    }

    @Test
    fun `前の端末のサインアウトが届かなくても切り替えは止めない`() = runTest {
        worker.identities["google:g-sub"] = "owner-1"
        val sessions = manager()
        sessions.session()
        worker.signOutDown = true
        assertEquals("owner-1", sessions.signIn(ProviderCredential(Provider.Google, "g-sub", "raw-nonce")).id)
        assertEquals("owner-1", store.load()?.user?.id)
    }

    @Test
    fun `signInExisting は期限の近いトークンを更新して付け、更新を断られたら残った期限の間は今のトークンを付ける`() = runTest {
        val credential = ProviderCredential(Provider.Apple, "nobody", "raw-nonce")
        fun sent() = worker.calls.last { it.path == "/v1/auth/apple" }.bearer
        store.save(worker.existingSession(expiresAt = clock + 60_000))
        assertNull(manager().signInExisting(credential))
        assertEquals(store.load()?.accessToken, sent())

        worker.refreshRevoked = true
        val ending = worker.existingSession(expiresAt = clock + 60_000)
        store.save(ending)
        assertNull(manager().signInExisting(credential))
        assertEquals(ending.accessToken, sent())
        assertEquals(ending, store.load())

        val ended = worker.existingSession(expiresAt = clock - 1)
        store.save(ended)
        assertNull(manager().signInExisting(credential))
        assertNull(sent())
        assertEquals(ended, store.load())
    }

    @Test
    fun `signInExisting はその人がいなければ null で、今のセッションも Worker も変えない`() = runTest {
        val sessions = manager()
        val anonymous = sessions.session()
        assertNull(sessions.signInExisting(ProviderCredential(Provider.Apple, "nobody", "raw-nonce")))
        assertEquals(anonymous, store.load())
        assertTrue(worker.identities.isEmpty())
        assertTrue(worker.signedOut.isEmpty())
    }

    @Test
    fun `findExisting は見つかった人のセッションを保存せずに持ち、commit で切り替えて前の端末を無効にする`() = runTest {
        worker.identities["google:g-sub"] = "owner-1"
        val sessions = manager()
        val anonymous = sessions.session()
        val pending = assertNotNull(sessions.findExisting(ProviderCredential(Provider.Google, "g-sub", "raw-nonce")))
        assertEquals("owner-1", pending.user.id)
        assertEquals(anonymous, store.load())
        assertEquals("anon-1", sessions.user.value?.id)
        assertTrue(worker.signedOut.isEmpty())

        assertEquals("owner-1", pending.commit().id)
        assertEquals("owner-1", store.load()?.user?.id)
        assertEquals("owner-1", sessions.user.value?.id)
        assertEquals(listOf(anonymous.accessToken), worker.signedOut)
        assertEquals("owner-1", pending.commit().id)
        assertEquals(1, worker.signedOut.size)
    }

    @Test
    fun `signInWith は外で受けたセッションに切り替え、保存し、前の端末を無効にする`() = runTest {
        worker.identities["google:g-sub"] = "owner-1"
        val sessions = manager()
        val anonymous = sessions.session()
        val elsewhere = manager(store = InMemorySessionStore())
        assertNotNull(elsewhere.findExisting(ProviderCredential(Provider.Google, "g-sub", "raw-nonce"))).commit()
        val received = elsewhere.session()

        assertEquals("owner-1", sessions.signInWith(received).id)
        assertEquals(received, store.load())
        assertEquals("owner-1", sessions.user.value?.id)
        assertTrue(anonymous.accessToken in worker.signedOut)
    }

    @Test
    fun `findExisting の cancel は受け取った端末を無効にし、今のセッションのまま`() = runTest {
        worker.identities["apple:a-sub"] = "owner-1"
        val sessions = manager()
        val anonymous = sessions.session()
        val pending = assertNotNull(sessions.findExisting(ProviderCredential(Provider.Apple, "a-sub", "raw-nonce")))
        assertNull(worker.calls.last { it.path == "/v1/auth/apple" }.bearer)
        pending.cancel()
        assertEquals(anonymous, store.load())
        assertEquals("anon-1", sessions.user.value?.id)
        assertEquals(1, worker.signedOut.size)
        assertNotEquals(anonymous.accessToken, worker.signedOut.single())
        pending.commit()
        assertEquals(anonymous, store.load())
    }

    @Test
    fun `findExisting はその人がいなければ null で、何も作らない`() = runTest {
        val sessions = manager()
        val anonymous = sessions.session()
        assertNull(sessions.findExisting(ProviderCredential(Provider.Google, "nobody", "raw-nonce")))
        assertEquals(anonymous, store.load())
        assertTrue(worker.identities.isEmpty())
    }

    @Test
    fun `409 の後は同じ Apple の Web のコードで findExisting し、確かめてから commit できる`() = runTest {
        worker.identities["apple:a-sub"] = "owner-1"
        worker.webCodes["code-2"] = "apple:a-sub"
        val sessions = manager()
        sessions.session()
        val result = assertIs<LinkResult.AlreadyInUse>(sessions.link(AppleWebCode("code-2", "verifier")))
        val pending = assertNotNull(sessions.findExisting(result.credential))
        assertTrue(worker.webCodes.isEmpty())
        assertEquals("owner-1", pending.commit().id)
    }

    @Test
    fun `外すと保存しているセッションの利用者を外した後の物にする`() = runTest {
        val sessions = manager()
        sessions.link(ProviderCredential(Provider.Google, "g-sub", "raw-nonce"))
        val user = sessions.unlink(Provider.Google)
        assertEquals(emptySet(), user.providers)
        assertEquals(user, store.load()?.user)
        assertEquals(user, sessions.user.value)
    }

    @Test
    fun `Apple の Web のコードでつなぎ、409 の後は同じコードで signInExisting できる`() = runTest {
        worker.identities["apple:a-sub"] = "owner-1"
        worker.webCodes["code-1"] = "apple:a-sub"
        val sessions = manager()
        val anonymous = sessions.session()
        val returned = assertIs<AppleWebReturn.Code>(AppleWebSignIn.parseReturn("https://example.com/auth/apple?code=code-1", "https://example.com/auth/apple", "verifier"))
        val result = assertIs<LinkResult.AlreadyInUse>(sessions.link(returned.credential))
        assertEquals(anonymous.accessToken, worker.calls.last().bearer)

        assertEquals("owner-1", sessions.signInExisting(result.credential)?.id)
        assertTrue("code-1" !in worker.webCodes)
        assertEquals(listOf(anonymous.accessToken), worker.signedOut)
    }

    @Test
    fun `Apple の Web のコードは start の codeVerifier を送り、合わない codeVerifier では使えない（他人のコードを渡されたとき）`() = runTest {
        val verifier = AppleWebSignIn.newCodeVerifier()
        worker.webCodes["code-3"] = "apple:a-sub"
        worker.webCodeChallenges["code-3"] = AppleWebSignIn.codeChallenge(verifier)
        val sessions = manager()
        sessions.session()
        assertEquals(
            AuthError.Unauthorized("invalid_code"),
            assertFailsWith<AuthError> { sessions.link(AppleWebCode("code-3", AppleWebSignIn.newCodeVerifier())) },
        )
        assertIs<LinkResult.Linked>(sessions.link(AppleWebCode("code-3", verifier)))
        assertEquals(verifier, worker.calls.last().body?.get("codeVerifier")?.jsonPrimitive?.content)
    }

    @Test
    fun `Apple・Google のトークンはハッシュ前の nonce と一緒に送る`() = runTest {
        val nonce = SignInNonce.create()
        val sessions = manager()
        sessions.link(ProviderCredential(Provider.Google, "g-sub", nonce.raw))
        assertEquals(nonce.raw, worker.calls.last().body?.get("nonce")?.jsonPrimitive?.content)
        assertEquals(SignInNonce.sha256Hex(nonce.raw), nonce.hashed)
        assertEquals("SignInNonce", nonce.toString())
        assertTrue(nonce.raw !in ProviderCredential(Provider.Google, "g-sub", nonce.raw).toString())
    }

    @Test
    fun `使えない Apple の Web のコードは再取得せずに Unauthorized`() = runTest {
        val sessions = manager()
        sessions.session()
        assertEquals(AuthError.Unauthorized("invalid_code"), assertFailsWith<AuthError> { sessions.link(AppleWebCode("expired", "verifier")) })
        assertTrue("/v1/auth/refresh" !in worker.paths)
    }

    @Test
    fun `サインアウトは Worker に伝えて端末から消し、次は匿名で始める`() = runTest {
        val legacy = Legacy("firebase-uid-1")
        val sessions = manager(legacy)
        val first = sessions.session()
        sessions.signOut()
        assertEquals(first.accessToken, worker.calls.last().bearer)
        assertEquals("/v1/auth/sign-out", worker.paths.last())
        assertNull(store.load())
        assertNull(sessions.user.value)
        assertNull(sessions.currentUser())

        assertEquals("anon-1", sessions.session().user.id)
        assertEquals(1, legacy.asked.get())
    }

    @Test
    fun `サインアウトが届かなくても端末から消す`() = runTest {
        val sessions = manager()
        sessions.session()
        worker.offline = true
        sessions.signOut()
        assertNull(store.load())
    }
}
