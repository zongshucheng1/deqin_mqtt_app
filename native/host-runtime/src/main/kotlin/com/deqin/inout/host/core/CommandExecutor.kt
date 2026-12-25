package com.deqin.inout.host.core

import com.google.gson.JsonParser

/** Executes only server-created commands for the currently applied event generation. */
class CommandExecutor(private val identity: HostIdentity, private val store: EvidenceStore, private val backend: BackendClient,
    private val clock: () -> Long = System::currentTimeMillis) {
    fun execute(command: DeviceCommand, lease: Lease, publish: (String,String)->Unit) {
        require(store.commands().none { it.commandId == command.commandId && it.status in setOf("PUBLISHING","PUBLISHED","UNKNOWN","ACKNOWLEDGED","CANCELLED","EXPIRED") }) { "COMMAND_MAY_HAVE_PUBLISHED" }
        val state = store.state(command.ruleId) ?: error("COMMAND_NO_BASELINE")
        require(command.resetField in setOf("sd","zf") && command.targetTopic.isNotBlank())
        val root=JsonParser.parseString(command.payload).asJsonObject
        val fields=if(root.has(command.resetField)) root else {
            require(root.size()==1 && root.entrySet().single().value.isJsonObject) { "INVALID_RESET_ENVELOPE" }
            root.entrySet().single().value.asJsonObject
        }
        require(fields.keySet()==setOf(command.resetField)) { "UNRELATED_RESET_FIELDS" }
        val values = DryingDecoder.extract(command.payload)
        require(values[command.resetField]?.let(DryingDecoder::integer) == 0L) { "INVALID_RESET_PAYLOAD" }
        // Reset only one field. Sending a snapshot of both old button values can overwrite a later event.
        require(values.keys == setOf(command.resetField)) { "RESET_MUST_TARGET_ONE_FIELD" }
        require(!state.requiresBaseline && state.edgeGeneration == command.expectedEdgeGeneration && state.sourceEpoch == command.expectedSourceEpoch) { "STALE_RESET_GENERATION" }
        require(command.expiresAtMs > clock() && state.snapshot[command.resetField]?.let(DryingDecoder::integer) == 1L) { "RESET_EXPIRED_OR_ALREADY_LOW" }
        lease.requireCurrent(identity,clock()); require(backend.validateLease(identity,lease)) { "LEASE_FENCED" }
        var evidence = command.copy(status="PUBLISHING")
        store.saveCommand(evidence)
        try {
            // Claim already committed PUBLISHING on the server; re-reporting this state is not
            // an allowed command transition. Its returned version is the send-intent authority.
            publish(command.targetTopic,command.payload)
            evidence=evidence.copy(status="PUBLISHED"); store.saveCommand(evidence)
        } catch(e: Exception) { evidence=evidence.copy(status="UNKNOWN",error=(e.message ?: "PUBLISH_UNKNOWN").take(500)); store.saveCommand(evidence) }
        try { val version=backend.reportCommand(identity,lease,evidence); store.saveCommand(evidence.copy(version=version)) } catch(_:Exception) { }
    }
    fun observe(ruleId: String, lease: Lease) {
        for(command in store.commands().filter { it.ruleId == ruleId && it.status in setOf("PUBLISHED","UNKNOWN","PUBLISHING") }) {
            var evidence=command
            val authoritative=try { backend.commandStatus(identity,command.commandId) }catch(_:Exception){null}
            // A cached/retained/reconnect-baseline low is not a device acknowledgement. The server
            // alone verifies a fresh non-baseline low in the current event generation.
            if(authoritative in setOf("ACKNOWLEDGED","CANCELLED","EXPIRED")) {
                store.saveCommand(command.copy(status=authoritative!!,error=null));continue
            }
            if(command.status == "PUBLISHING") evidence=command.copy(status="UNKNOWN",error="PROCESS_INTERRUPTED")
            store.saveCommand(evidence)
            try { val version=backend.reportCommand(identity,lease,evidence); store.saveCommand(evidence.copy(version=version)) } catch(_:Exception) { }
        }
    }
}
