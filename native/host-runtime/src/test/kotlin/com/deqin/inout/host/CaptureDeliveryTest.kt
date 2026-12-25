package com.deqin.inout.host

import com.deqin.inout.host.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class CaptureDeliveryTest {
    private val now = Instant.parse("2026-11-24T00:00:00Z").toEpochMilli()
    private val identity = HostIdentity("80", "boot", "1")
    private val lease = Lease("90", "CAPTURE", "70:drying", 1, now + 100_000, "80", "boot")
    private val rule = CaptureRule("99", 1, "70", "drying", "/drying", true)

    @Test fun malformedNumericPayloadNeverEntersLongLivedSnapshot() {
        val store = MemoryEvidence()
        val engine = CaptureEngine(store, "boot") { now }
        engine.receive(rule, rule.topic, "{\"sd\":0}", lease=lease)
        engine.receive(rule, rule.topic, "{\"qty\":{\"private_raw\":\"do-not-retain\"}}")
        assertEquals(mapOf("sd" to "0"), store.state(rule.ruleId)!!.snapshot)
        assertTrue(store.state(rule.ruleId)!!.requiresBaseline)
        assertEquals(1, store.pendingEvents().size)
    }

    @Test fun timeoutKeepsExactKeySequenceAndSerialDeliveryUntilSnapshotIsConfirmed() {
        val store = MemoryEvidence()
        val engine = CaptureEngine(store, "boot") { now }
        engine.receive(rule, rule.topic, "{\"sd\":0}", lease=lease)
        engine.receive(rule, rule.topic, "{\"sd\":1}", lease=lease)
        val original = store.pendingEvents().first()
        assertEquals(listOf(1L, 2L), store.pendingEvents().map { it.deliverySequence })
        val received = mutableListOf<CaptureEvent>()
        val committed = mutableMapOf<String, String>()
        val backend = object : BackendClient by StubBackend() {
            override fun eventResult(identity: HostIdentity, key: String, ruleId: String) = committed[key]
            override fun submitEvent(identity: HostIdentity, lease: Lease, event: CaptureEvent): String {
                received.add(event)
                if (received.size == 1) throw IllegalStateException("lost response before commit")
                committed[event.eventKey] = "SNAPSHOT_ONLY"
                return "SNAPSHOT_ONLY"
            }
        }
        try { engine.drain(identity, lease, backend, rule); fail() } catch (_: IllegalStateException) { }
        assertEquals(original, store.pendingEvents().first())
        engine.drain(identity, lease, backend, rule)
        assertEquals(listOf(1L, 1L, 2L), received.map { it.deliverySequence })
        assertEquals(received[0], received[1])
        assertTrue(store.events.isEmpty())
        engine.drain(identity, lease, backend, rule)
        assertEquals(3, received.size)
    }

    @Test fun previousBootOnlyQueriesResultAndNewBootStartsBaseline() {
        val store = MemoryEvidence()
        CaptureEngine(store, "old") { now }.receive(rule, rule.topic, "{\"sd\":0}", lease=lease)
        var queries = 0
        val delegate = StubBackend()
        val backend = object : BackendClient by delegate {
            override fun eventResult(identity: HostIdentity, key: String, ruleId: String): String? { queries++; return null }
        }
        val engine = CaptureEngine(store, "boot") { now }
        engine.drain(identity, lease, backend, rule)
        assertEquals(1, queries)
        assertEquals(0, delegate.posts)
        assertTrue(store.events.isEmpty())
        assertTrue(engine.receive(rule, rule.topic, "{\"sd\":1}", lease=lease).isEmpty())
        assertTrue(store.pendingEvents().single().baseline)
        assertEquals(2L, store.pendingEvents().single().deliverySequence)
    }

    @Test fun beijingMidnightDeletesYesterdayAndRebuildsBaseline() {
        val store = MemoryEvidence()
        val midnight = Instant.parse("2026-11-23T16:00:00Z").toEpochMilli()
        CaptureEngine(store, "boot") { midnight - 1 }.receive(rule, rule.topic, "{\"sd\":0}", lease=lease)
        val engine = CaptureEngine(store, "boot") { midnight }
        assertEquals(1, engine.purgeExpired())
        assertTrue(store.pendingEvents().isEmpty())
        assertTrue(store.state(rule.ruleId)!!.requiresBaseline)
        assertTrue(engine.receive(rule, rule.topic, "{\"sd\":1}", lease=lease).isEmpty())
        assertEquals(0, engine.purgeExpired())
        assertEquals(1, store.pendingEvents().size)
    }

    @Test fun storageFailurePropagatesToMqttAcknowledgementBoundary() {
        val memory = MemoryEvidence()
        val broken = object : EvidenceStore by memory {
            override fun recordTransition(state: SignalState, events: List<CaptureEvent>) { error("CAPTURE_QUEUE_FULL") }
        }
        try { CaptureEngine(broken, "boot") { now }.receive(rule, rule.topic, "{\"sd\":0}", lease=lease); fail() }
        catch (error: CaptureEngine.StorageUnavailable) { assertEquals("CAPTURE_QUEUE_FULL", error.cause!!.message) }
        assertNull(memory.state(rule.ruleId))
        assertTrue(memory.events.isEmpty())
    }

    @Test fun queryThatCrossesMidnightCannotPostYesterdaysSnapshot() {
        val store = MemoryEvidence()
        val midnight = Instant.parse("2026-11-23T16:00:00Z").toEpochMilli()
        var clock = midnight - 1
        val engine = CaptureEngine(store, "boot") { clock }
        engine.receive(rule, rule.topic, "{\"sd\":0}", lease=lease)
        val delegate = StubBackend()
        val backend = object : BackendClient by delegate {
            override fun eventResult(identity: HostIdentity, key: String, ruleId: String): String? { clock=midnight; return null }
        }
        engine.drain(identity, lease, backend, rule)
        assertEquals(0, delegate.posts)
        assertTrue(store.events.isEmpty())
        assertTrue(store.state(rule.ruleId)!!.requiresBaseline)
    }

    @Test fun sameBootNewFenceRetiresOldLowHighAndPostsOnlyNewBaseline() {
        val store=MemoryEvidence();val engine=CaptureEngine(store,"boot") { now }
        engine.receive(rule,rule.topic,"{\"sd\":0}",lease=lease)
        engine.receive(rule,rule.topic,"{\"sd\":1}",lease=lease)
        val replacement=lease.copy(fencingToken=2)
        assertTrue(engine.receive(rule,rule.topic,"{\"sd\":1}",lease=replacement).isEmpty())
        val received=mutableListOf<CaptureEvent>();var queries=0
        val backend=object:BackendClient by StubBackend() {
            override fun eventResult(identity:HostIdentity,key:String,ruleId:String):String? { queries++;return null }
            override fun submitEvent(identity:HostIdentity,lease:Lease,event:CaptureEvent):String { received.add(event);return "SNAPSHOT_ONLY" }
        }
        engine.drain(identity,replacement,backend,rule)
        assertEquals(3,queries);assertEquals(1,received.size)
        assertTrue(received.single().baseline);assertEquals(3L,received.single().deliverySequence)
        assertEquals(2L,received.single().deliveryFence);assertTrue(store.events.isEmpty())
        // Retired evidence cannot alter the already established current context.
        assertTrue(engine.receive(rule,rule.topic,"{\"sd\":1}",lease=replacement).isEmpty())
    }

    @Test fun retiringOldTenureCannotEraseNewLowBaselineBeforeItsHighArrives() {
        val store=MemoryEvidence();val engine=CaptureEngine(store,"boot") { now }
        engine.receive(rule,rule.topic,"{\"sd\":0}",lease=lease)
        engine.receive(rule,rule.topic,"{\"sd\":1}",lease=lease)
        val replacement=lease.copy(leaseId="new-lease",fencingToken=2)
        engine.receive(rule,rule.topic,"{\"sd\":0}",lease=replacement)
        engine.drain(identity,replacement,StubBackend(),rule)
        assertFalse(store.state(rule.ruleId)!!.requiresBaseline)
        assertEquals(1,engine.receive(rule,rule.topic,"{\"sd\":1}",lease=replacement).size)
        assertFalse(store.pendingEvents().single().baseline)
    }

    @Test fun currentRuleVersionRetiresQueuedOldRuleWithoutBlockingNewBaseline() {
        val store=MemoryEvidence();val engine=CaptureEngine(store,"boot") { now }
        engine.receive(rule,rule.topic,"{\"sd\":0}",lease=lease)
        val updated=rule.copy(version=2)
        engine.receive(updated,updated.topic,"{\"sd\":1}",lease=lease)
        val received=mutableListOf<CaptureEvent>()
        val backend=object:BackendClient by StubBackend() {
            override fun submitEvent(identity:HostIdentity,lease:Lease,event:CaptureEvent):String { received.add(event);return "SNAPSHOT_ONLY" }
        }
        engine.drain(identity,lease,backend,updated)
        assertEquals(1,received.size);assertEquals(2,received.single().ruleVersion)
        assertTrue(received.single().baseline);assertTrue(store.events.isEmpty())
    }

    @Test fun duplicatedOldLowNeverRearmsAndFreshHighBecomesBaseline() {
        val store=MemoryEvidence();val engine=CaptureEngine(store,"boot") { now }
        engine.receive(rule,rule.topic,"{\"sd\":0}",lease=lease)
        engine.receive(rule,rule.topic,"{\"sd\":1}",lease=lease)
        val count=store.pendingEvents().size
        engine.receive(rule,rule.topic,"{\"sd\":0}",lease=lease,duplicate=true)
        assertEquals(count,store.pendingEvents().size)
        assertEquals("1",store.state(rule.ruleId)!!.snapshot["sd"])
        assertTrue(engine.receive(rule,rule.topic,"{\"sd\":1}",lease=lease).isEmpty())
        assertTrue(store.pendingEvents().last().baseline)
        engine.receive(rule,rule.topic,"{\"sd\":0}",lease=lease)
        assertEquals(1,engine.receive(rule,rule.topic,"{\"sd\":1}",lease=lease).size)
    }
}
