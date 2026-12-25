package com.deqin.inout.host.core

import com.google.gson.Gson
import java.security.MessageDigest

val json = Gson()
class BackendProtocolException(val statusCode:Int,val reasonCode:String):IllegalStateException(reasonCode)
fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
fun stableKey(vararg parts: Any?): String = sha256(parts.joinToString("\u0000") { it?.toString().orEmpty() }.toByteArray(Charsets.UTF_8))

data class HostIdentity(val hostId: String, val bootId: String, val factoryId: String)
data class Lease(val leaseId: String, val resourceType: String, val resourceKey: String, val fencingToken: Long,
    val expiresAtMs: Long, val hostId: String, val bootId: String) {
    fun requireCurrent(identity: HostIdentity, now: Long) {
        require(hostId == identity.hostId && bootId == identity.bootId && expiresAtMs > now + 5_000) { "LEASE_EXPIRED_OR_FENCED" }
    }
}
data class CaptureRule(val ruleId: String, val version: Int, val deviceId: String, val streamId: String,
    val topic: String, val verified: Boolean = false, val warehouse: String = "DRYING", val dimensionDivisor: String = "10",
    val epochField: String? = null, val sequenceField: String? = null) {
    val resourceKey: String get() = "$deviceId:$streamId"
}
data class CaptureEvent(val eventKey: String, val ruleId: String, val ruleVersion: Int, val deviceId: String,
    val streamId: String, val signal: String, val sourceEpoch: String?, val sequence: Long?, val edgeGeneration: Long,
    val rawPayload: String, val mergedValues: Map<String, String>, val occurredAtMs: Long?, val receivedAtMs: Long,
    val status: String = "PENDING", val error: String? = null, val topic: String = "", val baseline: Boolean = false,
    val deliverySequence: Long = 0, val deliveryBootId: String? = null,
    val deliveryLeaseId: String? = null, val deliveryFence: Long = 0)
data class SignalState(val ruleId: String, val ruleVersion: Int, val snapshot: Map<String, String> = emptyMap(),
    val sourceEpoch: String? = null, val sequence: Long? = null, val edgeGeneration: Long = 0,
    val requiresBaseline: Boolean = true, val status: String = "NO_BASELINE",val lastMessageAtMs:Long?=null,
    val deliverySequence: Long = 0, val deliveryBootId: String? = null,
    val deliveryLeaseId: String? = null, val deliveryFence: Long = 0)
data class PrintJob(val jobId: String, val claimToken: String, val version: Int, val labelId: String,
    val contentSha256: String, val downloadUrl: String, val endpointUri: String, val protocol: String,
    val paperCode: String, val copies: Int, val configFingerprint: String, val verifiedFingerprint: String,
    val paperWidthMm: Double = 210.0, val paperHeightMm: Double = 297.0,
    val horizontalOffsetMm: Double = 0.0, val verticalOffsetMm: Double = 0.0, val submissionKey: String? = null)
data class RemoteReceipt(val remoteJobId: String?, val remoteJobUri: String?, val state: Int?, val message: String,
    // Gson restores older ledger JSON without invoking defaults; a missing kind must stay copy-safe.
    val deliveryKind:String?="PRINTER_JOB",val bytesSent:Int?=null,val payloadSha256:String?=null,val targetEndpoint:String?=null)

/** USB bulk writes have transport evidence, never a printer job acknowledgement or completion. */
fun RemoteReceipt.validUsbBytesFor(endpoint:String):Boolean = deliveryKind=="USB_BYTES" &&
    endpoint.matches(Regex("usb://2867-152d/app_[A-Za-z0-9_-]{16,60}/[a-f0-9]{64}")) &&
    remoteJobId==null && remoteJobUri==null && state==null && bytesSent!=null &&
    bytesSent in 1..(16*1024*1024) && payloadSha256?.matches(Regex("[a-f0-9]{64}"))==true && targetEndpoint==endpoint
data class Attempt(val job: PrintJob, val lease: Lease, val submissionKey: String,
    val phase: String = "BEFORE_SEND", val status: String = "PREPARING", val receipt: RemoteReceipt? = null,
    val error: String? = null, val reportPending: Boolean = true)
data class DeviceCommand(val commandId: String, val ruleId: String, val eventKey: String, val version: Int,
    val targetTopic: String, val payload: String, val resetField: String, val expectedSourceEpoch: String?,
    val expectedEdgeGeneration: Long, val expiresAtMs: Long, val status: String = "PENDING", val error: String? = null)

/** Local evidence only. Server owns business records, leases, jobs and device-command outbox. */
interface EvidenceStore {
    fun state(ruleId: String): SignalState?
    fun saveState(state: SignalState)
    fun recordTransition(state: SignalState, events: List<CaptureEvent>)
    fun pendingEvents(): List<CaptureEvent>
    fun saveEvent(event: CaptureEvent)
    fun deleteEvent(key: String)
    fun purgeCaptureBefore(cutoffMs: Long): Int
    fun saveAttempt(attempt: Attempt)
    fun attempts(): List<Attempt>
    fun saveCommand(command: DeviceCommand)
    fun commands(): List<DeviceCommand>
    /** Supervised test prints also carry physical send uncertainty, outside the business queue. */
    fun unsettledTestPrintCount(hostId:String):Int=0
}
interface BackendClient {
    fun bindHost(identity: HostIdentity)
    fun heartbeat(identity: HostIdentity)
    fun claim(identity: HostIdentity, type: String, resourceKey: String): Lease
    fun renew(identity: HostIdentity, lease: Lease): Lease
    fun submitEvent(identity: HostIdentity, lease: Lease, event: CaptureEvent): String
    fun eventResult(identity: HostIdentity, key: String): String?
    fun eventResult(identity: HostIdentity, key: String, ruleId: String): String? = eventResult(identity, key)
    fun claimPrint(identity: HostIdentity, lease: Lease): PrintJob?
    fun reportPrint(identity: HostIdentity, attempt: Attempt): Int
    /** Network round-trip, not just local expiry, immediately before external side effects. */
    fun validateLease(identity: HostIdentity, lease: Lease): Boolean
    fun claimCommand(identity: HostIdentity, lease: Lease): DeviceCommand?
    fun reportCommand(identity: HostIdentity, lease: Lease, command: DeviceCommand): Int
    /** Safe management DTO supplies the server's authoritative result; null is unknown, never ACK. */
    fun commandStatus(identity:HostIdentity,commandId:String):String?=null
}
interface PrinterTransport {
    fun submit(job: PrintJob, document: ByteArray, onSending: () -> Unit): RemoteReceipt
    fun status(job: PrintJob, receipt: RemoteReceipt): RemoteReceipt
}
interface DocumentFetcher { fun fetch(url: String, expectedSha256: String): ByteArray }
