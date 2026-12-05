package com.appgrowstack.auth

import com.appgrowstack.auth.FirebaseStoredUserUnreadable.Kind
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

public class FirebaseStoredUserLegacySource(
    private val prefs: FirebaseAuthPrefs,
    private val masterKey: StorageMasterKey,
    applicationId: String,
    appName: String = DEFAULT_APP_NAME,
) : LegacySessionSource {
    private val persistenceKey = persistenceKey(appName, applicationId)
    private val storeFile = "$STORE_FILE_PREFIX$persistenceKey"
    private val cryptoFile = "$CRYPTO_FILE_PREFIX$persistenceKey"
    private val masterKeyAlias = "$MASTER_KEY_ALIAS_PREFIX$persistenceKey"

    public fun storedUser(): FirebaseStoredUser? {
        val stored = prefs.string(storeFile, KEY_USER) ?: return null
        if (stored.isEmpty()) return null
        val keys = lazy { keyset() }
        val user = parseObject(reveal(stored, keys), Kind.UserMalformed)
        val type = (user["type"] as? JsonPrimitive)?.content ?: return null
        if (!type.equals(DEFAULT_USER_TYPE, ignoreCase = true)) return null
        val infos = userInfos(user) ?: throw FirebaseStoredUserUnreadable(Kind.UserMalformed)
        val firebase = infos.firstOrNull { it.string("providerId") == FIREBASE_PROVIDER_ID } ?: infos.firstOrNull()
        val uid = firebase?.string("userId") ?: throw FirebaseStoredUserUnreadable(Kind.UserMalformed)
        val refreshToken = latestRefreshToken(uid, keys) ?: cachedRefreshToken(user)
            ?: throw FirebaseStoredUserUnreadable(Kind.RefreshTokenMissing)
        val providerIds = infos.mapNotNull { it.string("providerId") }.filter { it != FIREBASE_PROVIDER_ID }.distinct()
        return FirebaseStoredUser(
            uid = uid,
            refreshToken = refreshToken,
            isAnonymous = (user["anonymous"] as? JsonPrimitive)?.booleanOrNull ?: (providerIds.isEmpty() && firebase.string("email") == null),
            email = firebase.string("email"),
            displayName = firebase.string("displayName"),
            firebaseProviderIds = providerIds,
        )
    }

    override suspend fun legacyCredential(): LegacyCredential? = storedUser()?.let { LegacyCredential.RefreshToken(it.refreshToken) }

    override suspend fun clearLegacy() {
        val owned = prefs.keys(storeFile).filter { it == KEY_USER || it.startsWith(KEY_TOKEN_RESPONSE_PREFIX) }
        if (owned.isNotEmpty()) prefs.remove(storeFile, owned)
    }

    private fun latestRefreshToken(uid: String, keys: Lazy<List<TinkAesGcmKey>>): String? {
        val stored = prefs.string(storeFile, "$KEY_TOKEN_RESPONSE_PREFIX$uid") ?: return null
        return try {
            refreshTokenOf(parseObject(reveal(stored, keys), Kind.UserMalformed))
        } catch (_: FirebaseStoredUserUnreadable) {
            null
        }
    }

    private fun cachedRefreshToken(user: JsonObject): String? {
        val state = (user["cachedTokenState"] as? JsonPrimitive)?.content ?: return null
        return refreshTokenOf(parseObject(state, Kind.UserMalformed))
    }

    private fun refreshTokenOf(token: JsonObject): String? = (token["refresh_token"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() }

    private fun userInfos(user: JsonObject): List<JsonObject>? = try {
        user["userInfos"]?.jsonArray?.map { parseObject(it.jsonPrimitive.content, Kind.UserMalformed) }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

    private fun reveal(stored: String, keys: Lazy<List<TinkAesGcmKey>>): String {
        if (!stored.startsWith(ENCRYPTED_PREFIX)) return stored
        val sealed = try {
            Base64.Default.decode(stored.substring(ENCRYPTED_PREFIX.length))
        } catch (_: IllegalArgumentException) {
            throw FirebaseStoredUserUnreadable(Kind.ValueUndecryptable)
        }
        val plain = Tink.decrypt(keys.value, sealed) ?: throw FirebaseStoredUserUnreadable(Kind.ValueUndecryptable)
        return plain.decodeToString()
    }

    private fun keyset(): List<TinkAesGcmKey> {
        val hex = prefs.string(cryptoFile, KEY_KEYSET) ?: throw FirebaseStoredUserUnreadable(Kind.KeysetMissing)
        val bytes = try {
            hex.hexToByteArray()
        } catch (_: IllegalArgumentException) {
            throw FirebaseStoredUserUnreadable(Kind.KeysetMalformed)
        }
        Tink.parseKeyset(bytes)?.takeIf { it.isNotEmpty() }?.let { return it }
        val wrapped = Tink.encryptedKeysetPayload(bytes) ?: throw FirebaseStoredUserUnreadable(Kind.KeysetMalformed)
        val unwrapped = try {
            masterKey.decrypt(masterKeyAlias, wrapped)
        } catch (error: Exception) {
            throw FirebaseStoredUserUnreadable(Kind.KeysetUndecryptable, error)
        } ?: throw FirebaseStoredUserUnreadable(Kind.MasterKeyMissing)
        return Tink.parseKeyset(unwrapped)?.takeIf { it.isNotEmpty() } ?: throw FirebaseStoredUserUnreadable(Kind.KeysetMalformed)
    }

    private fun parseObject(text: String, kind: Kind): JsonObject = try {
        AuthJson.parseToJsonElement(text).jsonObject
    } catch (_: IllegalArgumentException) {
        throw FirebaseStoredUserUnreadable(kind)
    }

    public companion object {
        public const val DEFAULT_APP_NAME: String = "[DEFAULT]"
        public const val STORE_FILE_PREFIX: String = "com.google.firebase.auth.api.Store."
        public const val CRYPTO_FILE_PREFIX: String = "com.google.firebase.auth.api.crypto."
        public const val MASTER_KEY_ALIAS_PREFIX: String = "firebear_main_key_id_for_storage_crypto."
        public const val KEY_USER: String = "com.google.firebase.auth.FIREBASE_USER"
        public const val KEY_TOKEN_RESPONSE_PREFIX: String = "com.google.firebase.auth.GET_TOKEN_RESPONSE."
        public const val KEY_KEYSET: String = "StorageCryptoKeyset"
        public const val ENCRYPTED_PREFIX: String = "ENCRYPTED:"
        public const val DEFAULT_USER_TYPE: String = "com.google.firebase.auth.internal.DefaultFirebaseUser"
        public const val FIREBASE_PROVIDER_ID: String = "firebase"

        public fun persistenceKey(appName: String, applicationId: String): String {
            val url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            return url.encode(appName.encodeToByteArray()) + "+" + url.encode(applicationId.encodeToByteArray())
        }
    }
}

public data class FirebaseStoredUser(
    val uid: String,
    val refreshToken: String,
    val isAnonymous: Boolean,
    val email: String?,
    val displayName: String?,
    val firebaseProviderIds: List<String>,
) {
    val providers: Set<Provider>
        get() = firebaseProviderIds.mapNotNullTo(mutableSetOf()) {
            when (it) {
                "apple.com" -> Provider.Apple
                "google.com" -> Provider.Google
                else -> null
            }
        }

    override fun toString(): String = "FirebaseStoredUser(uid=$uid, isAnonymous=$isAnonymous, firebaseProviderIds=$firebaseProviderIds)"
}

public interface FirebaseAuthPrefs {
    public fun string(file: String, key: String): String?

    public fun keys(file: String): Set<String>

    public fun remove(file: String, keys: Collection<String>)
}

public fun interface StorageMasterKey {
    public fun decrypt(alias: String, ciphertext: ByteArray): ByteArray?
}

public class FirebaseStoredUserUnreadable(public val kind: Kind, cause: Throwable? = null) : LegacyCredentialUnreadable(kind.wire, cause) {
    public enum class Kind(public val wire: String) {
        KeysetMissing("keyset_missing"),

        KeysetMalformed("keyset_malformed"),

        MasterKeyMissing("master_key_missing"),

        KeysetUndecryptable("keyset_undecryptable"),

        ValueUndecryptable("value_undecryptable"),

        UserMalformed("user_malformed"),

        RefreshTokenMissing("refresh_token_missing"),
    }
}

internal class TinkAesGcmKey(val prefix: ByteArray, val key: ByteArray)

internal object Tink {
    private const val AES_GCM_TYPE_URL = "type.googleapis.com/google.crypto.tink.AesGcmKey"
    private const val STATUS_ENABLED = 1L
    private const val PREFIX_TINK = 1L
    private const val PREFIX_LEGACY = 2L
    private const val PREFIX_RAW = 3L
    private const val PREFIX_CRUNCHY = 4L
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun parseKeyset(bytes: ByteArray): List<TinkAesGcmKey>? = runCatching {
        Proto(bytes).fields().filter { it.number == 2 }.mapNotNull { key(it.bytes()) }
    }.getOrNull()

    fun encryptedKeysetPayload(bytes: ByteArray): ByteArray? = runCatching {
        Proto(bytes).fields().firstOrNull { it.number == 2 }?.bytes()
    }.getOrNull()

    fun decrypt(keys: List<TinkAesGcmKey>, sealed: ByteArray): ByteArray? {
        for (key in keys) {
            if (sealed.size < key.prefix.size + IV_BYTES + TAG_BITS / 8) continue
            if (!sealed.copyOfRange(0, key.prefix.size).contentEquals(key.prefix)) continue
            val body = sealed.copyOfRange(key.prefix.size, sealed.size)
            runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.key, "AES"), GCMParameterSpec(TAG_BITS, body, 0, IV_BYTES))
                return cipher.doFinal(body, IV_BYTES, body.size - IV_BYTES)
            }
        }
        return null
    }

    private fun key(bytes: ByteArray): TinkAesGcmKey? {
        var data: ByteArray? = null
        var status = 0L
        var id = 0L
        var prefixType = 0L
        for (field in Proto(bytes).fields()) {
            when (field.number) {
                1 -> data = field.bytes()
                2 -> status = field.varint
                3 -> id = field.varint
                4 -> prefixType = field.varint
            }
        }
        if (status != STATUS_ENABLED) return null
        val material = aesGcmKeyValue(data ?: return null) ?: return null
        val idBytes = byteArrayOf((id ushr 24).toByte(), (id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
        val prefix = when (prefixType) {
            PREFIX_TINK -> byteArrayOf(1) + idBytes
            PREFIX_LEGACY, PREFIX_CRUNCHY -> byteArrayOf(0) + idBytes
            PREFIX_RAW -> ByteArray(0)
            else -> return null
        }
        return TinkAesGcmKey(prefix, material)
    }

    private fun aesGcmKeyValue(keyData: ByteArray): ByteArray? {
        val fields = Proto(keyData).fields()
        val typeUrl = fields.firstOrNull { it.number == 1 }?.bytes()?.decodeToString()
        if (typeUrl != AES_GCM_TYPE_URL) return null
        val value = fields.firstOrNull { it.number == 2 }?.bytes() ?: return null
        val material = Proto(value).fields().firstOrNull { it.number == 3 }?.bytes() ?: return null
        return material.takeIf { it.size == 16 || it.size == 32 }
    }
}

private class Proto(private val bytes: ByteArray) {
    class Field(val number: Int, val varint: Long, private val source: ByteArray, private val start: Int, private val end: Int) {
        fun bytes(): ByteArray = source.copyOfRange(start, end)
    }

    fun fields(): List<Field> {
        val out = mutableListOf<Field>()
        var at = 0
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(at < bytes.size && shift < 64) { "truncated varint" }
                val b = bytes[at++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        while (at < bytes.size) {
            val tag = varint()
            val number = (tag ushr 3).toInt()
            require(number > 0) { "bad field number" }
            when ((tag and 7).toInt()) {
                0 -> out += Field(number, varint(), bytes, 0, 0)
                1 -> { require(at + 8 <= bytes.size); at += 8 }
                2 -> {
                    val length = varint()
                    require(length >= 0 && at + length <= bytes.size) { "truncated field" }
                    out += Field(number, 0, bytes, at, at + length.toInt())
                    at += length.toInt()
                }
                5 -> { require(at + 4 <= bytes.size); at += 4 }
                else -> throw IllegalArgumentException("unsupported wire type")
            }
        }
        return out
    }
}
