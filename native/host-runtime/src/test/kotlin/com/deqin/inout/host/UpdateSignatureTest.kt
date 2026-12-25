package com.deqin.inout.host

import com.deqin.inout.host.android.verifyUpdateSignature
import java.security.KeyPairGenerator
import java.security.Signature
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSignatureTest {
    @Test fun verifiesOriginalBytesForApkAndWgt() {
        val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val keys = generator.generateKeyPair()
        val other = generator.generateKeyPair()
        for (type in listOf("APK", "WGT")) {
            val manifest = """{"packageType":"$type","versionName":"美志 0.1.27"}"""
            val signature = Signature.getInstance("SHA256withRSA").apply {
                initSign(keys.private)
                update(manifest.toByteArray(Charsets.UTF_8))
            }.sign()
            verifyUpdateSignature(manifest, keys.public.encoded, signature)
            assertTrue(runCatching { verifyUpdateSignature("$manifest ", keys.public.encoded, signature) }.isFailure)
            assertTrue(runCatching { verifyUpdateSignature(manifest, other.public.encoded, signature) }.isFailure)
            signature[0] = (signature[0].toInt() xor 1).toByte()
            assertTrue(runCatching { verifyUpdateSignature(manifest, keys.public.encoded, signature) }.isFailure)
        }
    }
}
