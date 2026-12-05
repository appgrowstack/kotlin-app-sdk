package com.appgrowstack.auth.android

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.appgrowstack.auth.SealedSessionStore
import com.appgrowstack.auth.Session
import com.appgrowstack.auth.SessionFile
import com.appgrowstack.auth.SessionSealingKey
import com.appgrowstack.auth.SessionStore
import java.io.IOException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

public class KeystoreSessionStore(
    context: Context,
    fileName: String = DEFAULT_FILE_NAME,
    keyAlias: String = DEFAULT_KEY_ALIAS,
) : SessionStore {
    private val sealed = SealedSessionStore(
        file = SharedPreferencesSessionFile(context.applicationContext.getSharedPreferences(fileName, Context.MODE_PRIVATE), fileName),
        key = KeystoreSealingKey(keyAlias),
        onUnreadable = { kind -> Log.w(TAG, "saved session is unreadable: $kind") },
    )

    override suspend fun load(): Session? = sealed.load()

    override suspend fun save(session: Session): Unit = sealed.save(session)

    override suspend fun clear(): Unit = sealed.clear()

    public suspend fun installId(): String = sealed.installId()

    public companion object {
        public const val DEFAULT_FILE_NAME: String = "app_auth_session"
        public const val DEFAULT_KEY_ALIAS: String = "app_auth_session_key"
        private const val TAG = "AppAuth"
    }
}

internal class SharedPreferencesSessionFile(private val prefs: SharedPreferences, private val name: String) : SessionFile {
    override fun read(key: String): String? = prefs.getString(key, null)

    override fun keys(): Set<String> = prefs.all.keys

    override fun write(key: String, value: String) {
        if (!prefs.edit().putString(key, value).commit()) throw IOException("failed to write $name")
    }

    override fun remove(keys: Collection<String>) {
        val editor = prefs.edit()
        keys.forEach { editor.remove(it) }
        if (!editor.commit()) throw IOException("failed to write $name")
    }
}

private class KeystoreSealingKey(private val alias: String) : SessionSealingKey {
    override fun existing(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
    }

    override fun create(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
    }
}
