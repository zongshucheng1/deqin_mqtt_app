package com.deqin.inout.host

import com.deqin.inout.host.core.*
import org.junit.Assert.*
import org.junit.Test

class HostCaptureScopeTest {
    private val drying = CaptureRule("dry", 1, "10", "drying", "/drying", true)
    private val peeling = CaptureRule("peel", 1, "20", "peeling", "/peeling", true, "PEELING")
    private val broker = BrokerConfig("broker.invalid", clientId = "host", topics = listOf("/drying", "/peeling"))

    @Test fun mixedFactoryOnlySubscribesAndroidDryingWithoutRemovingBackendRuleEvidence() {
        val rules = listOf(drying, peeling, drying.copy(ruleId = "disabled", verified = false))
        assertEquals(listOf(drying), HostCaptureScope.localRules(rules))
        assertEquals(listOf("/drying"), HostCaptureScope.broker(rules, broker)?.topics)
        assertEquals(listOf("/drying", "/peeling"), broker.topics)
        assertEquals(3, rules.size)
    }

    @Test fun backendPeelingOnlyNeedsNoAndroidBrokerAndDoesNotOwnCaptureLease() {
        assertTrue(HostCaptureScope.localRules(listOf(peeling)).isEmpty())
        assertNull(HostCaptureScope.broker(listOf(peeling), broker))
        assertNull(HostCaptureScope.broker(listOf(peeling), null))
        val result = HostDiagnostics.snapshot("host", "factory", listOf(peeling), listOf("printer"), MemoryEvidence(), HostHealth(false))
        assertEquals(listOf("PRINT"), result.leases.map { it.resourceType })
        assertEquals("EXTERNAL_INGESTION", result.binding.deviceStreams.single().stateStatus)
        assertEquals("NOT_CONFIGURED", result.connection.mqtt)
    }

    @Test fun topicScopingNeverAddsUnconfiguredSubscriptionsOrAcceptsUnknownWarehouses() {
        for (action in listOf<() -> Unit>(
            { HostCaptureScope.broker(listOf(drying), null) },
            { HostCaptureScope.broker(listOf(drying), broker.copy(topics = listOf("/peeling"))) },
            { HostCaptureScope.broker(listOf(peeling.copy(warehouse = "RAW_WOOD")), broker) }
        )) {
            try { action(); fail("Invalid capture scope must be rejected") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun backendManagedEvidenceCannotPretendToBeLocalCaptureOrAdvanceItsClock() {
        val store = MemoryEvidence()
        store.saveState(SignalState("dry", 1, status = "ACTIVE", requiresBaseline = false, lastMessageAtMs = 100))
        store.saveState(SignalState("peel", 1, status = "ACTIVE", requiresBaseline = false, lastMessageAtMs = 999))
        store.saveEvent(CaptureEvent("old-peeling", "peel", 1, "20", "peeling", "SNAPSHOT", null, null, 0, "{}", emptyMap(), null, 999))
        val result = HostDiagnostics.snapshot("host", "factory", listOf(drying, peeling), listOf("printer"), store, HostHealth(true))
        assertEquals("100", result.connection.lastMessageAtMs)
        assertEquals(0, result.evidence.pendingEventCount)
        val stream = result.binding.deviceStreams.single { it.ruleId == "peel" }
        assertEquals("EXTERNAL_INGESTION", stream.stateStatus)
        assertNull(stream.requiresBaseline)
        assertNull(stream.lastMessageAtMs)
        assertFalse(result.leases.any { it.resourceType == "CAPTURE" && it.resourceKey == peeling.resourceKey })
    }
}
