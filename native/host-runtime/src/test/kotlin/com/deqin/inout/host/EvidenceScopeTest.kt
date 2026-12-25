package com.deqin.inout.host

import com.deqin.inout.host.core.*
import org.junit.Assert.*
import org.junit.Test

class EvidenceScopeTest {
    @Test fun equivalentApiOriginsAndTrailingSlashReopenSameScope() {
        val scope = EvidenceScope.of(" https://API.example:443/v1/ ", "factory", "host")
        assertEquals("https://api.example/v1", scope.apiUrl)
        assertEquals(scope.databaseName, EvidenceScope.of("https://api.example/v1", "factory", "host").databaseName)
        assertEquals(EvidenceScope.of("http://127.0.0.1:80/", "f", "h").databaseName,
            EvidenceScope.of("http://127.0.0.1", "f", "h").databaseName)
    }
    @Test fun deploymentPathCaseSchemeAndNonDefaultPortRemainSeparate() {
        val urls = listOf("https://api.example/v1", "https://api.example/V1", "https://api.example/v2",
            "https://api.example:8443/v1", "http://api.example/v1", "https://other.example/v1")
        assertEquals(urls.size, urls.map { EvidenceScope.of(it,"f","h").databaseName }.toSet().size)
    }
    @Test fun factoryAndHostRemainDistinctEvenWhenIdsOverlapOrContainSeparators() {
        val scopes = listOf("a" to "b:c", "a:b" to "c", "a" to "c", "b" to "c", "a" to "C")
        assertEquals(scopes.size, scopes.map { EvidenceScope.of("https://api.example",it.first,it.second).databaseName }.toSet().size)
        assertTrue(EvidenceScope.of("https://api.example", "f", "h").databaseName.matches(Regex("inout_execution_evidence_v2_[0-9a-f]{64}\\.db")))
    }
    @Test fun rawEncodedDoubleSlashAndDotPathsRetainTheirEndpointIdentity() {
        assertEquals("https://api.example/Api%20Base", EvidenceScope.of("https://api.example/Api%20Base/", "f", "h").apiUrl)
        assertNotEquals(EvidenceScope.of("https://api.example/a/../v1", "f", "h"), EvidenceScope.of("https://api.example/v1", "f", "h"))
        assertNotEquals(EvidenceScope.of("https://api.example/a//v1", "f", "h"), EvidenceScope.of("https://api.example/a/v1", "f", "h"))
        assertEquals("https://[::1]:8443/v1", EvidenceScope.of("https://[::1]:8443/v1/", "f", "h").apiUrl)
    }
    @Test fun ambiguousOrSecretBearingApiIdentityIsRejected() {
        listOf("https://user:password@api.example", "https://api.example?token=secret", "https://api.example/#fragment",
            "file:///private", "/relative", "https://", "https://api.example:99999").forEach { url ->
            try { EvidenceScope.of(url,"f","h");fail("Invalid identity accepted") } catch (_: IllegalArgumentException) { }
            catch (_: IllegalStateException) { }
        }
    }
    @Test fun emptyOrControlBearingBindingIsRejectedWithoutDisclosingIdentity() {
        listOf("" to "h", "f" to "", "f\u0000x" to "h").forEach { (factory, host) ->
            try { EvidenceScope.of("https://api.example",factory,host);fail() }
            catch (error:IllegalArgumentException) { assertTrue(error.message!!.startsWith("EVIDENCE_SCOPE_")) }
        }
    }
    @Test fun isolatedLegacyEvidenceCannotAppearAsZeroOrRecovered() {
        val store = object: EvidenceStore by MemoryEvidence(), LegacyEvidenceState { override fun legacyEvidenceIsolated()=true }
        val result=HostDiagnostics.snapshot("h","f",emptyList(),emptyList(),store,HostHealth(false))
        assertFalse(result.evidence.countsAvailable)
        assertNull(result.evidence.pendingEventCount)
        assertNull(result.evidence.unsettledPrintCount)
        assertEquals("LEGACY_EVIDENCE_ISOLATED",result.faults.single().code)
    }
}
