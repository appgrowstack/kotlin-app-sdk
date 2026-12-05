package com.appgrowstack.auth

import kotlinx.coroutines.test.runTest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FirebaseStoredUserLegacySourceTest {
    private val applicationId = "1:123456789012:android:0123456789abcdef"
    private val key = FirebaseStoredUserLegacySource.persistenceKey("[DEFAULT]", applicationId)
    private val storeFile = "com.google.firebase.auth.api.Store.$key"
    private val cryptoFile = "com.google.firebase.auth.api.crypto.$key"
    private val alias = "firebear_main_key_id_for_storage_crypto.$key"

    private class MapPrefs : FirebaseAuthPrefs {
        val files = mutableMapOf<String, MutableMap<String, String>>()
        override fun string(file: String, key: String): String? = files[file]?.get(key)
        override fun keys(file: String): Set<String> = files[file]?.keys?.toSet() ?: emptySet()
        override fun remove(file: String, keys: Collection<String>) {
            files[file]?.keys?.removeAll(keys.toSet())
        }
        fun put(file: String, key: String, value: String) {
            files.getOrPut(file) { mutableMapOf() }[key] = value
        }
    }

    private class FakeMasterKey(private val expectedAlias: String, var present: Boolean = true) : StorageMasterKey {
        override fun decrypt(alias: String, ciphertext: ByteArray): ByteArray? {
            if (!present || alias != expectedAlias) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(MASTER_KEY, "AES"), GCMParameterSpec(128, ciphertext, 0, 12))
            return cipher.doFinal(ciphertext, 12, ciphertext.size - 12)
        }
    }

    private val prefs = MapPrefs()
    private val master = FakeMasterKey(alias)
    private fun source() = FirebaseStoredUserLegacySource(prefs, master, applicationId)

    private fun encryptedUser(keyset: String = TINK_ENCRYPTED_KEYSET, user: String = TINK_USER_CIPHERTEXT) {
        prefs.put(cryptoFile, "StorageCryptoKeyset", keyset)
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", "ENCRYPTED:$user")
    }

    @Test
    fun `persistenceKey は FirebaseApp と同じく base64url のパディングなしをプラスでつなぐ`() {
        assertEquals("W0RFRkFVTFRd+MToxMjM0NTY3ODkwMTI6YW5kcm9pZDowMTIzNDU2Nzg5YWJjZGVm", key)
    }

    @Test
    fun `保存が無ければ null`() = runTest {
        assertNull(source().legacyCredential())
    }

    @Test
    fun `Keystore で包んだ Tink の束でほどき、利用者の cachedTokenState のリフレッシュトークンを返す`() = runTest {
        encryptedUser()
        assertEquals(LegacyCredential.RefreshToken("AMf-cached-refresh"), source().legacyCredential())
    }

    @Test
    fun `GET_TOKEN_RESPONSE があればそちらのリフレッシュトークンを先に使う`() = runTest {
        encryptedUser()
        prefs.put(storeFile, "com.google.firebase.auth.GET_TOKEN_RESPONSE.fb-uid-1", "ENCRYPTED:$TINK_TOKEN_CIPHERTEXT")
        assertEquals(LegacyCredential.RefreshToken("AMf-latest-refresh"), source().legacyCredential())
    }

    @Test
    fun `GET_TOKEN_RESPONSE が読めなければ cachedTokenState に戻る`() = runTest {
        encryptedUser()
        prefs.put(storeFile, "com.google.firebase.auth.GET_TOKEN_RESPONSE.fb-uid-1", "ENCRYPTED:AAAA")
        assertEquals(LegacyCredential.RefreshToken("AMf-cached-refresh"), source().legacyCredential())
    }

    @Test
    fun `Keystore が使えなかった端末の平文の束でも読める`() = runTest {
        encryptedUser(keyset = TINK_CLEAR_KEYSET)
        master.present = false
        assertEquals(LegacyCredential.RefreshToken("AMf-cached-refresh"), source().legacyCredential())
    }

    @Test
    fun `前置きの無い RAW の鍵でもほどける`() = runTest {
        encryptedUser(keyset = RAW_ENCRYPTED_KEYSET, user = RAW_USER_CIPHERTEXT)
        assertEquals(LegacyCredential.RefreshToken("AMf-cached-refresh"), source().legacyCredential())
    }

    @Test
    fun `暗号化されていない古い形の JSON も読める`() = runTest {
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", USER_JSON)
        assertEquals(LegacyCredential.RefreshToken("AMf-cached-refresh"), source().legacyCredential())
    }

    @Test
    fun `storedUser は通信せずに暗号化された保存から uid と匿名かどうかを返し、toString にトークンを出さない`() {
        encryptedUser()
        val user = source().storedUser()
        assertEquals(
            FirebaseStoredUser(
                uid = "fb-uid-1",
                refreshToken = "AMf-cached-refresh",
                isAnonymous = true,
                email = null,
                displayName = null,
                firebaseProviderIds = emptyList(),
            ),
            user,
        )
        assertTrue("AMf-cached-refresh" !in user.toString())
    }

    @Test
    fun `storedUser はつないだ人のメール・表示名・手段を返す`() {
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", LINKED_USER_JSON)
        val user = source().storedUser()!!
        assertEquals("fb-uid-2", user.uid)
        assertEquals(false, user.isAnonymous)
        assertEquals("hanako@example.com", user.email)
        assertEquals("花子", user.displayName)
        assertEquals(listOf("google.com", "apple.com", "password"), user.firebaseProviderIds)
        assertEquals(setOf(Provider.Google, Provider.Apple), user.providers)
    }

    @Test
    fun `anonymous の項目が無い古い形は、手段もメールも無ければ匿名とみなす`() {
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", USER_JSON.replace(",\"anonymous\":true", ""))
        assertEquals(true, source().storedUser()!!.isAnonymous)
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", LINKED_USER_JSON.replace(",\"anonymous\":false", ""))
        assertEquals(false, source().storedUser()!!.isAnonymous)
    }

    @Test
    fun `読めないときの例外は、ほどいた中身（リフレッシュトークン）や鍵の束を cause の文に持たない`() {
        fun messages(error: Throwable) = generateSequence(error) { it.cause }.mapNotNull { it.message }.joinToString("\n")
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", """{"cachedTokenState":"{\\"refresh_token\\":\\"AMf-secret-refresh\\"}", broken""")
        val malformed = assertFailsWith<FirebaseStoredUserUnreadable> { source().storedUser() }
        assertEquals(FirebaseStoredUserUnreadable.Kind.UserMalformed, malformed.kind)
        assertTrue("AMf-secret-refresh" !in messages(malformed), messages(malformed))
        prefs.put(cryptoFile, "StorageCryptoKeyset", "0a0b0c0d0e0f-plain-keyset-material")
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", "ENCRYPTED:$TINK_USER_CIPHERTEXT")
        val keyset = assertFailsWith<FirebaseStoredUserUnreadable> { source().storedUser() }
        assertEquals(FirebaseStoredUserUnreadable.Kind.KeysetMalformed, keyset.kind)
        assertTrue("plain-keyset-material" !in messages(keyset), messages(keyset))
    }

    @Test
    fun `FirebaseStoredUser の toString はメールと表示名も出さない`() {
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", LINKED_USER_JSON)
        val text = source().storedUser()!!.toString()
        assertTrue("hanako@example.com" !in text && "花子" !in text, text)
        assertTrue("fb-uid-2" in text)
    }

    @Test
    fun `storedUser も保存が無ければ null・読めなければ legacyCredential と同じ理由で投げる`() {
        assertNull(source().storedUser())
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", "ENCRYPTED:$TINK_USER_CIPHERTEXT")
        assertEquals(FirebaseStoredUserUnreadable.Kind.KeysetMissing, assertFailsWith<FirebaseStoredUserUnreadable> { source().storedUser() }.kind)
    }

    @Test
    fun `type が DefaultFirebaseUser でなければ firebase-auth と同じくユーザーなし`() = runTest {
        prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", USER_JSON.replace("DefaultFirebaseUser", "Other"))
        assertNull(source().legacyCredential())
    }

    @Test
    fun `読めないときは理由を分けて投げる`() = runTest {
        suspend fun kind(block: () -> Unit): FirebaseStoredUserUnreadable.Kind {
            prefs.files.clear()
            master.present = true
            block()
            return assertFailsWith<FirebaseStoredUserUnreadable> { source().legacyCredential() }.kind
        }
        assertEquals(FirebaseStoredUserUnreadable.Kind.KeysetMissing, kind {
            prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", "ENCRYPTED:$TINK_USER_CIPHERTEXT")
        })
        assertEquals(FirebaseStoredUserUnreadable.Kind.MasterKeyMissing, kind {
            encryptedUser()
            master.present = false
        })
        assertEquals(FirebaseStoredUserUnreadable.Kind.KeysetMalformed, kind { encryptedUser(keyset = "zz") })
        assertEquals(FirebaseStoredUserUnreadable.Kind.KeysetUndecryptable, kind {
            encryptedUser(keyset = TINK_ENCRYPTED_KEYSET.replaceRange(20, 22, if (TINK_ENCRYPTED_KEYSET.substring(20, 22) == "00") "01" else "00"))
        })
        assertEquals(FirebaseStoredUserUnreadable.Kind.ValueUndecryptable, kind {
            encryptedUser(user = RAW_USER_CIPHERTEXT)
        })
        assertEquals(FirebaseStoredUserUnreadable.Kind.UserMalformed, kind {
            prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", USER_JSON.replace("fb-uid-1", ""))
        })
        assertEquals(FirebaseStoredUserUnreadable.Kind.RefreshTokenMissing, kind {
            prefs.put(storeFile, "com.google.firebase.auth.FIREBASE_USER", USER_JSON.replace("AMf-cached-refresh", ""))
        })
        assertEquals("master_key_missing", FirebaseStoredUserUnreadable(FirebaseStoredUserUnreadable.Kind.MasterKeyMissing).reason)
    }

    @Test
    fun `clearLegacy は利用者とトークンの項目だけを消す`() = runTest {
        encryptedUser()
        prefs.put(storeFile, "com.google.firebase.auth.GET_TOKEN_RESPONSE.fb-uid-1", "ENCRYPTED:$TINK_TOKEN_CIPHERTEXT")
        prefs.put(storeFile, "other", "keep")
        source().clearLegacy()
        assertEquals(setOf("other"), prefs.keys(storeFile))
        assertTrue(prefs.keys(cryptoFile).isNotEmpty())
        assertNull(source().legacyCredential())
    }

    private companion object {
        val MASTER_KEY = ByteArray(32) { (it + 1).toByte() }
        const val LINKED_USER_JSON = "{\"cachedTokenState\":\"{\\\"refresh_token\\\":\\\"AMf-linked-refresh\\\"}\",\"applicationName\":\"[DEFAULT]\",\"type\":\"com.google.firebase.auth.internal.DefaultFirebaseUser\",\"userInfos\":[\"{\\\"userId\\\":\\\"fb-uid-2\\\",\\\"providerId\\\":\\\"firebase\\\",\\\"email\\\":\\\"hanako@example.com\\\",\\\"displayName\\\":\\\"花子\\\",\\\"isEmailVerified\\\":true}\",\"{\\\"userId\\\":\\\"1098\\\",\\\"providerId\\\":\\\"google.com\\\",\\\"email\\\":\\\"hanako@example.com\\\"}\",\"{\\\"userId\\\":\\\"001.abc\\\",\\\"providerId\\\":\\\"apple.com\\\"}\",\"{\\\"userId\\\":\\\"hanako@example.com\\\",\\\"providerId\\\":\\\"password\\\"}\"],\"anonymous\":false,\"version\":\"2\"}"
        const val USER_JSON = "{\"cachedTokenState\":\"{\\\"refresh_token\\\":\\\"AMf-cached-refresh\\\",\\\"access_token\\\":\\\"eyJ.x.y\\\",\\\"expires_in\\\":3600,\\\"token_type\\\":\\\"Bearer\\\",\\\"issued_at\\\":1763280000000}\",\"applicationName\":\"[DEFAULT]\",\"type\":\"com.google.firebase.auth.internal.DefaultFirebaseUser\",\"userInfos\":[\"{\\\"userId\\\":\\\"fb-uid-1\\\",\\\"providerId\\\":\\\"firebase\\\",\\\"isEmailVerified\\\":false}\"],\"anonymous\":true,\"version\":\"2\",\"userMetadata\":{\"lastSignInTimestamp\":1,\"creationTimestamp\":1}}"
        const val TINK_ENCRYPTED_KEYSET = "12860181c4af73d315c00b100fe853b940ca279734216e9ab9500b4333f8e99fe6b786b284e2bd90261e4a9401781e6105050ac7ee206cfd109d869dd82a31a5ecad838692755f7e60c27e8723804af4e2f8e998cce736030fa12a78b57e94ea662420b7eccbf1aa82d53ca0ee99142e1fc3c8042478bcce02b65fe1bd26af4a7beb840fd503e511c51a4208e9f09e0b123b0a30747970652e676f6f676c65617069732e636f6d2f676f6f676c652e63727970746f2e74696e6b2e41657347636d4b6579100118e9f09e0b2001"
        const val TINK_CLEAR_KEYSET = "08e9f09e0b12630a580a30747970652e676f6f676c65617069732e636f6d2f676f6f676c652e63727970746f2e74696e6b2e41657347636d4b657912221a20361794b15a76d8b3dea8f3132c074f8d07ea5d5cb7c46cb3f88a97a2898a522e1801100118e9f09e0b2001"
        const val TINK_USER_CIPHERTEXT = "AQFnuGk8fXBrz8OxguNpi7o3nN3aE1uYi1+pLb0NksAI3BGlhREYFka52lMUisoy3iaVOvKIE/Lj87Nx5o1r+tczwO2lMeY7tF43YKjjhCagL06K5m8LqlminJdZxvXi49BdT5HJnm3q29Bg7EXo6FSxbndAW+lwfxelnHNkUyN2Pqfg+339h60iqbHau02VGrC+C8zb43g72cq019dum4M428jM5O/4J11twyjBAioN30wAkmajD8kDisYKeO4zyWuYZXQZPBGQN5nhFW3aBtaFcuk0SzZ/om01yLLhTxM13jIrEB8qjBRVt4DfAeF2zFeai7Xps73WqGmVrIsfTWGG+/fbNTGqwlsHm4FNH5RiGFBQ0TKueqLxaUR1wYIR9KEvyGFgcaWCqTRaSK8JzIBSrAwmWQQx0WbKqiiddFYQbzXcyzIQ50ve/ishz6MCZWQ2KiF5dwcaRIoNByaSNB5W2mD7HnVTdLlLix9gzrywlt91XKXg3nrB0tcp+S9NfPt1TiDNqmeXvF6EGYdxVDtsmR/vkTKGcSZHmYk+WcfrdGVaUQCFv++qvqUKBandBpxyIuYZfwwY5+kYlBSx2TfHhDY5WDSrvbSqEBKB43jcBeLBvw1vteKqlpq8cXvWxog0EQ=="
        const val TINK_TOKEN_CIPHERTEXT = "AQFnuGlEl2h+p7ihZBDelfO2iA3PqbFOUH4inIQAFImHdMOHJpdnwsO7SW4Cz4GQ64Ixwk7DEJmKSe+fLtg5NSvaJgmKDJ5KSwDHmFr3FNO8cLX1c+D+pjj+BceX21i/M+NpQfRb3REiehgKyoLsJP6WV4m0pbrxloo40n8S5OqcXpthIcsWBrxNYJk4DvbtXl7G4Y+opceraW72ZCh6Xv6r"
        const val RAW_ENCRYPTED_KEYSET = "1288016d80144ae0df38b448634b0ebe3c4024448870c9a8292b1087f828b92173766672bc77bc5c8f35866693583815deacbae0519f7319617d28b8022156b61ae9616f700162f9ced6e3fcce96ff5ff6f3ab04e334af02769830e2c75903703130af2b3af39550abaccbb2b144d73c393c73aefc9ae964c25a540883bdf0e84c821244d0442abe7f44031a440893faa0aa04123c0a30747970652e676f6f676c65617069732e636f6d2f676f6f676c652e63727970746f2e74696e6b2e41657347636d4b657910011893faa0aa042003"
        const val RAW_USER_CIPHERTEXT = "apj9ov1r/w5of7lUZK0oy0j+5j/XDskZO5LKr043FvSC8vhKBtjbRTZ7bX0uNAbh35qfCSy7MW7GswLMUFAqV2nrXSNZFAuuKLfd/IYhrLMYf0gYh79dkr/GTawfL+rcqXTLqyeK+Lgy51eqVQpje4Gcqz5sFmqgCqbXAAz7tnFH0e0kR5VB4P8XJmIIHhimmtXxX+LIwXmcOZWA0UPi/Xyi9vOfnidw6JL/jZQ4sg/yJnzrLWczhw40lcGgWcb/9UTiBdCmjKB21e9v0q9lqh7+yBmgtreBIVL/w+TDtluF3YOzd3FCxxgsAb6TX7Mvpk/EKthb6urcV3TJEJXyVq0LdVSlTGQXor/WeNM0UCmq+4lqS75jsjV6IfIfcmET2jB8w6HJLTqnLwq/LMDjnN8sAg8qz1cCrDQBO48wt/ieSd2V6bfuLMaUZxSviDHXOVY4Xmnvtxl9ELjeyJTba5d7PMQy5Rt8WsBInczVVPgdqLeSUjfiwiX8gN6jH3GgGyIjX0ZdT406Q2HuO5swTLHHLxpo7a1RCaqhnjWYo9hV4X4wC5wgReCbIu7Mx2/TOWFrGPLlAZfpQnD6B3urwP18MhvmLpMFdxsGC6BWG06ez1uzkdpfNwzEDhm12z8="
    }
}
