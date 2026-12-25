package com.deqin.inout.host

import com.deqin.inout.host.security.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SessionTokenVaultTest {
    private val token = "new-session-token.must-never-be-persisted-in-plaintext"
    private class Storage : SessionCiphertextStorage {
        var ciphertext: String? = null
        var failure: String? = null
        override fun read(): String? { check(failure != "READ") { "private token details" }; return ciphertext }
        override fun write(ciphertext: String) { check(failure != "WRITE") { "private token details" }; this.ciphertext = ciphertext }
        override fun clear() { check(failure != "CLEAR") { "private token details" }; ciphertext = null }
    }
    private class Keys : SessionKeyProvider {
        var key: SecretKey? = newKey()
        var created = 0
        var failEncryption = false
        override fun forEncryption(): SecretKey {
            check(!failEncryption) { "private token details" }
            return key ?: newKey().also { key = it; created++ }
        }
        override fun forDecryption(): SecretKey = key ?: error("lost key private token details")
        companion object { private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
    }
    private fun vault(storage: Storage, keys: Keys) = SessionTokenVault(storage, AesGcmSessionCipher(keys))
    private fun failure(code: String, action: () -> Unit) {
        try { action(); fail("Expected explicit failure") }
        catch (error: IllegalStateException) {
            assertEquals(code, error.message)
            assertNull(error.cause)
            assertFalse(error.stackTraceToString().contains("private token details"))
            assertFalse(error.stackTraceToString().contains(token))
        }
    }

    @Test fun encryptedTokenSurvivesReopeningAndExplicitClear() {
        val storage = Storage(); val keys = Keys()
        assertEquals("", vault(storage, keys).getToken())
        vault(storage, keys).setToken(token)
        assertFalse(storage.ciphertext!!.contains(token))
        assertEquals(token, vault(storage, keys).getToken())
        vault(storage, keys).clearToken()
        assertNull(storage.ciphertext)
        assertEquals("", vault(storage, keys).getToken())
        assertNotNull(keys.key)
    }

    @Test fun sameTokenUsesFreshIvAndDifferentAuthenticatedCiphertext() {
        val storage = Storage(); val keys = Keys(); val vault = vault(storage, keys)
        vault.setToken(token); val first = storage.ciphertext!!
        vault.setToken(token); val second = storage.ciphertext!!
        assertNotEquals(first.split(':')[1], second.split(':')[1])
        assertNotEquals(first.split(':')[2], second.split(':')[2])
        assertEquals(token, vault.getToken())
    }

    @Test fun tamperedCiphertextFailsClosedWithoutClearingEvidenceOrExposingSecrets() {
        val storage = Storage(); val keys = Keys(); val vault = vault(storage, keys)
        vault.setToken(token)
        val parts = storage.ciphertext!!.split(':').toMutableList()
        val bytes = Base64.getDecoder().decode(parts[2]); bytes[0] = (bytes[0].toInt() xor 1).toByte()
        parts[2] = Base64.getEncoder().encodeToString(bytes); storage.ciphertext = parts.joinToString(":")
        val damaged = storage.ciphertext
        failure("SESSION_TOKEN_READ_FAILED") { vault.getToken() }
        assertEquals(damaged, storage.ciphertext)
    }

    @Test fun missingKeyCannotRegenerateOnReadOrSilentlyLogOut() {
        val storage = Storage(); val keys = Keys(); val vault = vault(storage, keys)
        vault.setToken(token); val encrypted = storage.ciphertext
        keys.key = null
        failure("SESSION_TOKEN_READ_FAILED") { vault.getToken() }
        assertNull(keys.key); assertEquals(0, keys.created); assertEquals(encrypted, storage.ciphertext)
        vault.clearToken(); assertEquals("", vault.getToken())
        vault.setToken(token); assertEquals(1, keys.created); assertEquals(token, vault.getToken())
    }

    @Test fun malformedOrUnsupportedEnvelopeIsAnExplicitReadFailure() {
        val storage = Storage(); val keys = Keys(); val vault = vault(storage, keys)
        for (damaged in listOf("", token, "2:AA==:AA==", "1:AA==:AA==", "1:bad-base64:bad-base64")) {
            storage.ciphertext = damaged
            failure("SESSION_TOKEN_READ_FAILED") { vault.getToken() }
        }
    }

    @Test fun readWriteAndClearPersistenceFailuresCannotBecomeSuccessOrPlaintextFallback() {
        val storage = Storage(); val keys = Keys(); val vault = vault(storage, keys)
        vault.setToken(token); val encrypted = storage.ciphertext
        storage.failure = "READ"; failure("SESSION_TOKEN_READ_FAILED") { vault.getToken() }
        storage.failure = "WRITE"; failure("SESSION_TOKEN_WRITE_FAILED") { vault.setToken("replacement-token") }
        assertEquals(encrypted, storage.ciphertext)
        storage.failure = "CLEAR"; failure("SESSION_TOKEN_CLEAR_FAILED") { vault.clearToken() }
        assertEquals(encrypted, storage.ciphertext)
        storage.failure = null; assertEquals(token, vault.getToken())
    }

    @Test fun encryptionFailureDoesNotReplaceLastCommittedSession() {
        val storage = Storage(); val keys = Keys(); val vault = vault(storage, keys)
        vault.setToken(token); val encrypted = storage.ciphertext
        keys.failEncryption = true
        failure("SESSION_TOKEN_WRITE_FAILED") { vault.setToken("replacement-token") }
        assertEquals(encrypted, storage.ciphertext)
        assertEquals(token, vault.getToken())
    }

    @Test fun blankOversizedOrHeaderUnsafeTokenNeverReachesStorage() {
        val storage = Storage(); val keys = Keys(); val vault = vault(storage, keys)
        for (invalid in listOf("", " ", "unsafe\r\nheader", "a".repeat(16385))) {
            try { vault.setToken(invalid); fail("Expected invalid token") }
            catch (error: IllegalArgumentException) { assertEquals("INVALID_SESSION_TOKEN", error.message) }
            assertNull(storage.ciphertext)
        }
    }
}
