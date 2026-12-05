package com.appgrowstack.auth.android

import android.content.Context
import com.appgrowstack.auth.FirebaseAuthPrefs
import com.appgrowstack.auth.FirebaseStoredUserLegacySource
import com.appgrowstack.auth.StorageMasterKey
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

public fun firebaseStoredUserLegacySource(
    context: Context,
    applicationId: String,
    appName: String = FirebaseStoredUserLegacySource.DEFAULT_APP_NAME,
): FirebaseStoredUserLegacySource = FirebaseStoredUserLegacySource(
    prefs = SharedPreferencesFirebaseAuthPrefs(context),
    masterKey = KeystoreStorageMasterKey(),
    applicationId = applicationId,
    appName = appName,
)

public class SharedPreferencesFirebaseAuthPrefs(context: Context) : FirebaseAuthPrefs {
    private val context = context.applicationContext

    override fun string(file: String, key: String): String? = prefs(file).getString(key, null)

    override fun keys(file: String): Set<String> = prefs(file).all.keys

    override fun remove(file: String, keys: Collection<String>) {
        val editor = prefs(file).edit()
        keys.forEach { editor.remove(it) }
        if (!editor.commit()) throw IOException("failed to write $file")
    }

    private fun prefs(file: String) = context.getSharedPreferences(file, Context.MODE_PRIVATE)
}

public class KeystoreStorageMasterKey : StorageMasterKey {
    override fun decrypt(alias: String, ciphertext: ByteArray): ByteArray? {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = keyStore.getKey(alias, null) as? SecretKey ?: return null
        require(ciphertext.size > IV_BYTES + TAG_BITS / 8) { "ciphertext too short" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, ciphertext, 0, IV_BYTES))
        cipher.updateAAD(ByteArray(0))
        return cipher.doFinal(ciphertext, IV_BYTES, ciphertext.size - IV_BYTES)
    }

    private companion object {
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
