package com.deqin.inout.host.core

import java.util.UUID
import java.time.Instant
import java.time.ZoneId

/** Serialized on one worker. The same transaction saves edge baseline and stable pending evidence. */
class CaptureEngine(private val store: EvidenceStore, private val bootId: String? = null,
    private val clock: () -> Long = System::currentTimeMillis) {
    class StorageUnavailable(cause: Exception) : IllegalStateException("CAPTURE_STORE_UNAVAILABLE", cause)
    private fun dayStart(): Long = Instant.ofEpochMilli(clock()).atZone(ZoneId.of("Asia/Shanghai"))
        .toLocalDate().atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()
    fun purgeExpired(): Int = store.purgeCaptureBefore(dayStart())
    private fun state(ruleId: String): SignalState? = try { store.state(ruleId) }
        catch (failure: Exception) { throw StorageUnavailable(failure) }
    fun reconnect(rule: CaptureRule) {
        try { state(rule.ruleId)?.let { store.saveState(it.copy(requiresBaseline = true, status = "GAP")) } }
        catch (failure: Exception) { throw StorageUnavailable(failure) }
    }
    fun receive(rule: CaptureRule, topic: String, payload: String, retained: Boolean = false,
        lease: Lease? = null, duplicate: Boolean = false): List<CaptureEvent> {
        require(rule.verified && rule.warehouse == "DRYING") { "UNVERIFIED_OR_UNSUPPORTED_CAPTURE_RULE" }
        require(topic == rule.topic) { "TOPIC_MISMATCH" }
        require(lease == null || lease.resourceKey == rule.resourceKey) { "LEASE_RESOURCE_MISMATCH" }
        // A DUP low must never re-arm a consumed high. Await a fresh trustworthy baseline.
        if (duplicate) { reconnect(rule); return emptyList() }
        try {
            require(payload.toByteArray(Charsets.UTF_8).size <= 262144) { "PAYLOAD_TOO_LARGE" }
            return process(rule,topic,payload,retained,lease)
        } catch(e: Exception) {
            if (e is StorageUnavailable) throw e
            val old=state(rule.ruleId) ?: SignalState(rule.ruleId,rule.version)
            try { store.saveState(old.copy(requiresBaseline=true,status="REVIEW_REQUIRED",lastMessageAtMs=clock())) }
            catch (failure: Exception) { throw StorageUnavailable(failure) }
            return emptyList()
        }
    }
    private fun process(rule: CaptureRule,topic: String,payload: String,retained: Boolean,lease: Lease?): List<CaptureEvent> {
        val updates = DryingDecoder.extract(payload, listOfNotNull(rule.epochField, rule.sequenceField).toSet())
        require(updates.isNotEmpty()) { "NO_RECOGNIZED_ALIASES" }
        val old = state(rule.ruleId) ?: SignalState(rule.ruleId, rule.version)
        val contextChanged = old.deliveryBootId != bootId || old.ruleVersion != rule.version ||
            old.deliveryLeaseId != lease?.leaseId || old.deliveryFence != (lease?.fencingToken ?: 0)
        val merged = (if (contextChanged) emptyMap() else old.snapshot) + updates
        val epoch = rule.epochField?.let { merged[it]?.let(DryingDecoder::scalar) }
        val sequence = rule.sequenceField?.let { merged[it]?.let(DryingDecoder::integer) }
        val identityMissing = rule.sequenceField != null && (sequence == null || (rule.epochField != null && epoch == null))
        val sequenceRewind = old.sequence != null && sequence != null && sequence < old.sequence && epoch == old.sourceEpoch
        if (!contextChanged && old.sequence != null && sequence == old.sequence && epoch == old.sourceEpoch && !old.requiresBaseline) {
            require(updates.all { old.snapshot[it.key] == it.value }) { "SEQUENCE_PAYLOAD_CONFLICT" }
            val replay=CaptureEvent(UUID.randomUUID().toString(),rule.ruleId,rule.version,rule.deviceId,rule.streamId,
                "SNAPSHOT",epoch,sequence,old.edgeGeneration,payload,merged,null,clock(),topic=topic)
            persist(old.copy(lastMessageAtMs=clock()), replay, lease)
            return emptyList()
        }
        val baseline = retained || old.requiresBaseline || contextChanged || epoch != old.sourceEpoch || identityMissing || sequenceRewind
        val next = SignalState(rule.ruleId, rule.version, merged, epoch, sequence, old.edgeGeneration,
            requiresBaseline = identityMissing || sequenceRewind, status = if (identityMissing || sequenceRewind) "REVIEW_REQUIRED" else "ACTIVE",lastMessageAtMs=clock())
        fun message(state: SignalState)=CaptureEvent(UUID.randomUUID().toString(),rule.ruleId,rule.version,rule.deviceId,
            rule.streamId,"SNAPSHOT",epoch,sequence,state.edgeGeneration,payload,merged,null,clock(),topic=topic,baseline=baseline)
        // Forward every durable incremental snapshot, including lows and the first baseline. The server
        // independently merges state and derives events; it never trusts these local normalized diagnostics.
        if (baseline) { persist(next, message(next), lease); return emptyList() }
        var generation = old.edgeGeneration
        val events = listOf("sd", "offon", "zf").filter { signal ->
            // Unknown previous bit is never treated as low. A later first bit establishes its baseline.
            old.snapshot[signal]?.let(DryingDecoder::integer) == 0L && merged[signal]?.let(DryingDecoder::integer) == 1L
        }.map { signal ->
            generation += 1
            val key = if (sequence != null && epoch != null) stableKey(rule.ruleId, rule.version, epoch, sequence, signal)
                else stableKey(rule.ruleId, rule.version, "edge", generation, signal)
            var error: String? = null
            try { if (signal != "zf") DryingDecoder.record(merged, signal, rule.dimensionDivisor) } catch (e: Exception) { error = e.message ?: "INVALID_PAYLOAD" }
            CaptureEvent(key, rule.ruleId, rule.version, rule.deviceId, rule.streamId, signal, epoch, sequence,
                generation, payload, merged, null, clock(), if (error == null) "PENDING" else "REVIEW_REQUIRED", error)
        }
        val finalState=next.copy(edgeGeneration=generation)
        persist(finalState, message(finalState), lease)
        return events
    }
    private fun persist(state: SignalState, event: CaptureEvent, lease: Lease?) {
        try {
            val previous = store.state(state.ruleId)
            val sequence = Math.addExact(previous?.deliverySequence ?: 0, 1)
            store.recordTransition(state.copy(deliverySequence=sequence, deliveryBootId=bootId,
                deliveryLeaseId=lease?.leaseId, deliveryFence=lease?.fencingToken ?: 0),
                listOf(event.copy(deliverySequence=sequence, deliveryBootId=bootId,
                    deliveryLeaseId=lease?.leaseId, deliveryFence=lease?.fencingToken ?: 0)))
        } catch (failure: Exception) { throw StorageUnavailable(failure) }
    }
    fun drain(identity: HostIdentity, lease: Lease, backend: BackendClient, currentRule: CaptureRule) {
        purgeExpired()
        for (event in store.pendingEvents()) {
            if ("${event.deviceId}:${event.streamId}" != lease.resourceKey) continue
            if (event.receivedAtMs < dayStart()) { purgeExpired(); return }
            lease.requireCurrent(identity, clock())
            // Query first so a prior HTTP timeout does not create a different request identity.
            val existing = backend.eventResult(identity, event.eventKey, event.ruleId)
            if (event.receivedAtMs < dayStart()) { purgeExpired(); return }
            if (event.deliveryBootId != identity.bootId || event.deliverySequence <= 0 ||
                event.deliveryLeaseId != lease.leaseId || event.deliveryFence != lease.fencingToken ||
                event.ruleId != currentRule.ruleId || event.ruleVersion != currentRule.version) {
                // Prior boot/lease/rule snapshots may recover committed results, never replay old edges.
                store.deleteEvent(event.eventKey)
                store.state(event.ruleId)?.takeIf {
                    it.deliveryBootId == event.deliveryBootId && it.deliveryLeaseId == event.deliveryLeaseId &&
                        it.deliveryFence == event.deliveryFence && it.ruleVersion == event.ruleVersion
                }?.let { store.saveState(it.copy(requiresBaseline=true,status="GAP")) }
                continue
            }
            val result = existing ?: backend.submitEvent(identity, lease, event)
            require(result in setOf("SNAPSHOT_ONLY", "APPLIED", "REVIEW_REQUIRED")) { "INVALID_CAPTURE_RESULT" }
            store.deleteEvent(event.eventKey)
        }
    }
}
