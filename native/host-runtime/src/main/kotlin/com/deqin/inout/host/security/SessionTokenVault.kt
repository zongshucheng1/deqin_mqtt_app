package com.deqin.inout.host.security

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The only value persisted by this port is an authenticated ciphertext envelope. */
interface SessionCiphertextStorage {
    fun read(): String?
    fun write(ciphertext: String)
    fun clear()
}

interface SessionKeyProvider {
    fun forEncryption(): SecretKey
    /** A missing/deleted key must fail, never silently generate a replacement on read. */
    fun forDecryption(): SecretKey
}

class AesGcmSessionCipher(private val keys: SessionKeyProvider) {
    companion object {
        private val AAD = "deqin.app.session-token.v1".toByteArray(Charsets.UTF_8)
    }
    fun encrypt(token: String): String {
        val plaintext = token.toByteArray(Charsets.UTF_8)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            // Let the provider generate a fresh, unpredictable IV for every write.
            cipher.init(Cipher.ENCRYPT_MODE, keys.forEncryption())
            cipher.updateAAD(AAD)
            val encrypted = cipher.doFinal(plaintext)
            check(cipher.iv.size == 12)
            return "1:" + Base64.getEncoder().encodeToString(cipher.iv) + ":" +
                Base64.getEncoder().encodeToString(encrypted)
        } finally { plaintext.fill(0) }
    }
    fun decrypt(envelope: String): String {
        require(envelope.length <= 65536)
        val parts = envelope.split(':')
        require(parts.size == 3 && parts[0] == "1")
        val iv = Base64.getDecoder().decode(parts[1])
        val ciphertext = Base64.getDecoder().decode(parts[2])
        require(iv.size == 12 && ciphertext.size >= 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keys.forDecryption(), GCMParameterSpec(128, iv))
        cipher.updateAAD(AAD)
        val plaintext = cipher.doFinal(ciphertext)
        return try { plaintext.toString(Charsets.UTF_8) } finally { plaintext.fill(0) }
    }
}

/** No plaintext fallback, token cache, logging or exception cause that could expose secrets. */
class SessionTokenVault(private val storage: SessionCiphertextStorage, private val cipher: AesGcmSessionCipher) {
    private fun valid(token: String) = token.isNotBlank() && token.length <= 16384 && token.none { it <= ' ' || it == '\u007f' }
    fun getToken(): String = try {
        storage.read()?.let { envelope -> cipher.decrypt(envelope).also { check(valid(it)) } } ?: ""
    } catch (_: Exception) { throw IllegalStateException("SESSION_TOKEN_READ_FAILED") }

    fun setToken(token: String) {
        require(valid(token)) { "INVALID_SESSION_TOKEN" }
        try { storage.write(cipher.encrypt(token)) }
        catch (_: Exception) { throw IllegalStateException("SESSION_TOKEN_WRITE_FAILED") }
    }

    fun clearToken() {
        try { storage.clear() }
        catch (_: Exception) { throw IllegalStateException("SESSION_TOKEN_CLEAR_FAILED") }
    }
}
