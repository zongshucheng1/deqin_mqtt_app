package com.deqin.inout.host.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.deqin.inout.host.security.AesGcmSessionCipher
import com.deqin.inout.host.security.SessionCiphertextStorage
import com.deqin.inout.host.security.SessionKeyProvider
import com.deqin.inout.host.security.SessionTokenVault
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Synchronous session storage, intentionally separate from fixed-host configuration/credentials. */
object SessionBridge {
    private const val KEY_ALIAS = "inout-app-session-token-v1"
    private val lock = Any()

    private fun vault(context: Context): SessionTokenVault {
        val preferences = context.applicationContext.getSharedPreferences("inout_app_session_v1", Context.MODE_PRIVATE)
        val storage = object : SessionCiphertextStorage {
            override fun read(): String? = preferences.getString("ciphertext", null)
            override fun write(ciphertext: String) {
                check(preferences.edit().putString("ciphertext", ciphertext).commit())
            }
            override fun clear() { check(preferences.edit().remove("ciphertext").commit()) }
        }
        val keys = object : SessionKeyProvider {
            private fun existing(): SecretKey? {
                val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                if (!store.containsAlias(KEY_ALIAS)) return null
                return store.getKey(KEY_ALIAS, null) as? SecretKey ?: error("SESSION_KEY_UNAVAILABLE")
            }
            override fun forDecryption(): SecretKey = existing() ?: error("SESSION_KEY_MISSING")
            override fun forEncryption(): SecretKey = existing() ?: KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
            ).apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build())
            }.generateKey()
        }
        return SessionTokenVault(storage, AesGcmSessionCipher(keys))
    }

    @JvmStatic fun getSessionToken(context: Context): String = synchronized(lock) {
        try { vault(context).getToken() }
        catch (_: Exception) { throw IllegalStateException("SESSION_TOKEN_READ_FAILED") }
    }
    @JvmStatic fun setSessionToken(context: Context, token: String) { synchronized(lock) {
        try { vault(context).setToken(token) }
        catch (_: Exception) { throw IllegalStateException("SESSION_TOKEN_WRITE_FAILED") }
    } }
    @JvmStatic fun clearSessionToken(context: Context) { synchronized(lock) {
        try { vault(context).clearToken() }
        catch (_: Exception) { throw IllegalStateException("SESSION_TOKEN_CLEAR_FAILED") }
    } }
}
