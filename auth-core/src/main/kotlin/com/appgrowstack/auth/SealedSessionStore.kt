package com.appgrowstack.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64

public class SealedSessionStore(
    private val file: SessionFile,
    private val key: SessionSealingKey,
    private val onUnreadable: (String) -> Unit = {},
) : SessionStore {
    private val lock = Any()

    private var checkedOrigin = false

    override suspend fun load(): Session? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            dropFilesFromAnotherDevice()
            file.read(KEY_SESSION)?.let { stored ->
                try {
                    AuthJson.decodeFromString(Session.serializer(), open(stored))
                } catch (error: Exception) {
                    onUnreadable(error.javaClass.simpleName)
                    null
                }
            }
        }
    }

    override suspend fun save(session: Session) {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                dropFilesFromAnotherDevice()
                file.write(KEY_SESSION, seal(AuthJson.encodeToString(Session.serializer(), session)))
            }
        }
    }

    override suspend fun clear() {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                file.remove(listOf(KEY_SESSION))
            }
        }
    }

    public suspend fun installId(): String = withContext(Dispatchers.IO) {
        synchronized(lock) {
            dropFilesFromAnotherDevice()
            file.read(KEY_INSTALL_ID) ?: UUID.randomUUID().toString().also { id ->
                sealingKey()
                file.write(KEY_INSTALL_ID, id)
            }
        }
    }

    private fun dropFilesFromAnotherDevice() {
        if (checkedOrigin) return
        val keyMissing = try {
            key.existing() == null
        } catch (_: Exception) {
            return
        }
        val owned = file.keys().filter { it in OWNED_KEYS }
        if (keyMissing && owned.isNotEmpty()) file.remove(owned)
        checkedOrigin = true
    }

    private fun sealingKey(): SecretKey = key.existing() ?: key.create()

    private fun seal(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, sealingKey())
        val iv = cipher.iv
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.Default.encode(byteArrayOf(FORMAT_VERSION, iv.size.toByte()) + iv + sealed)
    }

    private fun open(stored: String): String {
        val bytes = Base64.Default.decode(stored)
        require(bytes.size > 2 && bytes[0] == FORMAT_VERSION) { "unknown format" }
        val ivSize = bytes[1].toInt()
        val start = 2 + ivSize
        require(ivSize > 0 && bytes.size > start) { "truncated" }
        val existing = key.existing() ?: throw IllegalStateException("no key")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, existing, GCMParameterSpec(GCM_TAG_BITS, bytes, 2, ivSize))
        return cipher.doFinal(bytes, start, bytes.size - start).toString(Charsets.UTF_8)
    }

    public companion object {
        public const val KEY_SESSION: String = "session"
        public const val KEY_INSTALL_ID: String = "install_id"
        private val OWNED_KEYS = setOf(KEY_SESSION, KEY_INSTALL_ID)
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val FORMAT_VERSION: Byte = 1
    }
}

public interface SessionFile {
    public fun read(key: String): String?
    public fun keys(): Set<String>
    public fun write(key: String, value: String)
    public fun remove(keys: Collection<String>)
}

public interface SessionSealingKey {
    public fun existing(): SecretKey?

    public fun create(): SecretKey
}
