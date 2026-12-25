package com.deqin.inout.host.android

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/** The server signs the original UTF-8 bytes. Never parse and reserialize before verification. */
internal fun verifyUpdateSignature(content: String, publicKeyDer: ByteArray, signature: ByteArray) {
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(publicKeyDer))
    val verifier = Signature.getInstance("SHA256withRSA")
    verifier.initVerify(publicKey)
    verifier.update(content.toByteArray(Charsets.UTF_8))
    check(verifier.verify(signature))
}
