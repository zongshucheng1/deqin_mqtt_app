package com.deqin.inout.host.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.URI
import java.util.Locale

/** Storage identity only, never an authorization or network-security decision. */
data class EvidenceScope private constructor(val apiUrl: String, val factoryId: String, val hostId: String) {
    val databaseName: String get() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            listOf("inout-evidence-scope-v2", apiUrl, factoryId, hostId).forEach { part ->
                val encoded = part.toByteArray(Charsets.UTF_8)
                output.writeInt(encoded.size)
                output.write(encoded)
            }
        }
        return "inout_execution_evidence_v2_${sha256(bytes.toByteArray())}.db"
    }

    companion object {
        fun of(apiUrl: String, factoryId: String, hostId: String): EvidenceScope {
            require(factoryId.isNotBlank() && hostId.isNotBlank()) { "EVIDENCE_SCOPE_REQUIRED" }
            require(listOf(factoryId, hostId).all { it.length <= 256 && it.none(Char::isISOControl) }) { "EVIDENCE_SCOPE_INVALID" }
            // Preserve raw path semantics: a reverse proxy may distinguish /a//b, /a/../b and /b.
            val uri = try { URI(apiUrl.trim()) } catch (_: Exception) { error("EVIDENCE_API_INVALID") }
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            require(scheme in setOf("https", "http") && !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                uri.port in -1..65535) { "EVIDENCE_API_INVALID" }
            val host = uri.host.lowercase(Locale.ROOT)
            val port = uri.port.takeUnless { it == -1 || (scheme == "https" && it == 443) || (scheme == "http" && it == 80) }
            val normalized = "$scheme://$host${port?.let { ":$it" }.orEmpty()}${uri.rawPath.orEmpty().trimEnd('/')}"
            return EvidenceScope(normalized, factoryId, hostId)
        }
    }
}
