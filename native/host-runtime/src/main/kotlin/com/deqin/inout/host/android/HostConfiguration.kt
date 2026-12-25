package com.deqin.inout.host.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.deqin.inout.host.core.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class HostConfiguration(val apiUrl: String, val accessToken: String, val hostId: String, val factoryId: String,
    val broker: BrokerConfig?, val rules: List<CaptureRule> = emptyList(), val printerResourceKeys: List<String> = emptyList(),
    val fileOrigins: Set<String> = emptySet(), val externalNetworkDeviceConfirmed: Boolean = false, val clientId: String = "")

/** Encryption protects at-rest tokens; business server remains the authorization authority. */
class HostSecrets(context: Context) {
    private val preferences = context.getSharedPreferences("inout_host_secrets", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("inout-host-config-v1", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("inout-host-config-v1",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun save(config: HostConfiguration) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,key())
        val encrypted = cipher.doFinal(json.toJson(config).toByteArray(Charsets.UTF_8))
        check(preferences.edit().putString("iv",Base64.encodeToString(cipher.iv,Base64.NO_WRAP))
            .putString("config",Base64.encodeToString(encrypted,Base64.NO_WRAP)).commit())
    }
    fun load(): HostConfiguration? {
        val encrypted = preferences.getString("config",null) ?: return null
        val iv = preferences.getString("iv",null) ?: error("CONFIG_IV_MISSING")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP)))
        return json.fromJson(cipher.doFinal(Base64.decode(encrypted,Base64.NO_WRAP)).toString(Charsets.UTF_8),HostConfiguration::class.java)
    }
    fun clear() { check(preferences.edit().clear().commit()) }
}
