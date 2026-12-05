package com.appgrowstack.auth

import kotlinx.coroutines.test.runTest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SealedSessionStoreTest {
    private class MapFile : SessionFile {
        val values = mutableMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun keys(): Set<String> = values.keys.toSet()
        override fun write(key: String, value: String) {
            values[key] = value
        }
        override fun remove(keys: Collection<String>) {
            values.keys.removeAll(keys.toSet())
        }
    }

    private class FakeKeystore : SessionSealingKey {
        var key: SecretKey? = null
        override fun existing(): SecretKey? = key
        override fun create(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
    }

    private val session = Session(
        user = AuthUser(id = "user-1", linkedProviders = listOf("anonymous"), createdAt = 1L),
        accessToken = "access-secret",
        accessTokenExpiresAt = 2L,
        refreshToken = "device.refresh-secret",
    )

    private val file = MapFile()
    private val keystore = FakeKeystore()
    private val unreadable = mutableListOf<String>()
    private fun store() = SealedSessionStore(file, keystore) { unreadable += it }

    @Test
    fun `保存した物を読み戻せて、ファイルにはトークンが平文で残らない`() = runTest {
        store().save(session)
        assertEquals(session, store().load())
        assertTrue(file.values.values.none { "refresh-secret" in it || "access-secret" in it })
    }

    @Test
    fun `書くたびに IV を新しくする（同じキーで IV を使い回さない）`() = runTest {
        val store = store()
        val ivs = (1..20).map {
            store.save(session)
            val bytes = Base64.Default.decode(file.values.getValue("session"))
            assertEquals(1, bytes[0].toInt())
            bytes.copyOfRange(2, 2 + bytes[1])
        }
        assertEquals(12, ivs.first().size)
        assertEquals(ivs.size, ivs.map { it.toList() }.toSet().size)
    }

    @Test
    fun `書き換えられた暗号文は読まずに null（中身はログに渡さない）`() = runTest {
        store().save(session)
        val bytes = Base64.Default.decode(file.values.getValue("session"))
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()
        file.values["session"] = Base64.Default.encode(bytes)
        assertNull(store().load())
        assertEquals(1, unreadable.size)
        assertTrue(unreadable.none { "secret" in it })
    }

    @Test
    fun `installId は入れ直すまで同じ`() = runTest {
        val first = store().installId()
        assertEquals(first, store().installId())
        assertEquals(first, file.values["install_id"])
    }

    @Test
    fun `キーの無い端末に移ってきたファイル（機種変更・バックアップの戻し）は installId ごと捨てる`() = runTest {
        val before = store()
        before.save(session)
        val copiedInstallId = before.installId()

        keystore.key = null
        val after = store()
        assertNull(after.load())
        assertTrue(file.values.isEmpty())
        val fresh = after.installId()
        assertNotEquals(copiedInstallId, fresh)
        assertTrue(keystore.key != null)
        assertEquals(fresh, store().installId())
    }

    @Test
    fun `installId だけが移ってきたときも作り直す`() = runTest {
        file.values["install_id"] = "copied-from-old-phone"
        assertNotEquals("copied-from-old-phone", store().installId())
    }

    @Test
    fun `clear はセッションだけを消し、installId は残す`() = runTest {
        val store = store()
        val id = store.installId()
        store.save(session)
        store.clear()
        assertNull(store.load())
        assertEquals(id, store().installId())
    }
}
