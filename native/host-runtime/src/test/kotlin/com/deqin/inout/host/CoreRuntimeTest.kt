package com.deqin.inout.host

import com.deqin.inout.host.core.*
import org.junit.Assert.*
import org.junit.Test

class MemoryEvidence : EvidenceStore {
    val states = mutableMapOf<String,SignalState>(); val events = mutableMapOf<String,CaptureEvent>(); val execution = mutableMapOf<String,Attempt>()
    val commandEvidence=mutableMapOf<String,DeviceCommand>()
    override fun state(ruleId: String) = states[ruleId]
    override fun saveState(state: SignalState) { states[state.ruleId] = state }
    override fun recordTransition(state: SignalState, events: List<CaptureEvent>) { saveState(state); events.forEach(::saveEvent) }
    override fun pendingEvents() = events.values.filter { it.status == "PENDING" }
    override fun saveEvent(event: CaptureEvent) { events[event.eventKey] = event }
    override fun deleteEvent(key: String) { events.remove(key) }
    override fun purgeCaptureBefore(cutoffMs: Long): Int {
        val expired = events.values.filter { it.receivedAtMs < cutoffMs }.toList()
        expired.forEach { deleteEvent(it.eventKey); state(it.ruleId)?.takeIf { s -> (s.lastMessageAtMs ?: 0) < cutoffMs }
            ?.let { s -> saveState(s.copy(requiresBaseline=true,status="GAP")) } }
        return expired.size
    }
    override fun saveAttempt(attempt: Attempt) { execution[attempt.submissionKey] = attempt }
    override fun attempts() = execution.values.toList()
    override fun saveCommand(command: DeviceCommand) { commandEvidence[command.commandId]=command }
    override fun commands()=commandEvidence.values.toList()
}
class StubBackend : BackendClient {
    override fun bindHost(identity:HostIdentity) { }
    override fun heartbeat(identity:HostIdentity) { }
    var valid = true; var reports = mutableListOf<Attempt>(); var posts = 0
    override fun claim(identity: HostIdentity,type: String,resourceKey: String) = error("unused")
    override fun renew(identity: HostIdentity,lease: Lease) = lease
    override fun validateLease(identity: HostIdentity,lease: Lease) = valid
    override fun eventResult(identity: HostIdentity,key: String): String? = null
    override fun submitEvent(identity: HostIdentity,lease: Lease,event: CaptureEvent): String { posts++; return "APPLIED" }
    override fun claimPrint(identity: HostIdentity,lease: Lease): PrintJob? = null
    override fun reportPrint(identity: HostIdentity,attempt: Attempt): Int { reports.add(attempt); return attempt.job.version + 1 }
    override fun claimCommand(identity:HostIdentity,lease:Lease):DeviceCommand?=null
    override fun reportCommand(identity:HostIdentity,lease:Lease,command:DeviceCommand)=command.version+1
}
class CoreRuntimeTest {
    private val now = 1_000_000L
    private val identity = HostIdentity("host1","boot1","factory1")
    private val lease = Lease("lease1","PRINT","printer1",12,now+100_000,"host1","boot1")
    private val rule = CaptureRule("r1",1,"d1","drying","/drying",true)
    private val baseline = """{"cust":"客户","l":[26000],"w":[12700],"h":[18],"mr":80,"gr":1,"bis":0,"tm":0,"sqty":200,"qty":500,"sd":0,"offon":0,"zf":0}"""
    @Test fun initialHighAndRetainedMessagesNeverCreateInventory() {
        val store = MemoryEvidence(); val engine = CaptureEngine(store) { now }
        assertTrue(engine.receive(rule,rule.topic,baseline.replace("\"sd\":0","\"sd\":1")).isEmpty())
        engine.receive(rule,rule.topic,"{\"sd\":0}")
        assertTrue(engine.receive(rule,rule.topic,"{\"sd\":1}",true).isEmpty())
        assertEquals(3,store.events.size)
        assertTrue(store.events.values.all { it.signal == "SNAPSHOT" })
    }
    @Test fun incrementalRisingEdgesPersistAndDoNotDuplicate() {
        val store=MemoryEvidence(); val engine=CaptureEngine(store) { now }
        engine.receive(rule,rule.topic,baseline)
        val first=engine.receive(rule,rule.topic,"{\"d\":{\"sd\":[1],\"sqty\":[201]}}")
        assertEquals(1,first.size); assertEquals("sd",first[0].signal)
        val record=DryingDecoder.record(first[0].mergedValues,"sd","10")
        assertEquals(201L,record["quantity"]); assertEquals("1.8",record["thicknessMm"])
        assertEquals("MANUAL_CODE",record["quantitySource"])
        assertTrue(engine.receive(rule,rule.topic,"{\"sd\":1}").isEmpty())
        engine.receive(rule,rule.topic,"{\"sd\":0}")
        val second=engine.receive(rule,rule.topic,"{\"sd\":1}")
        assertNotEquals(first[0].eventKey,second[0].eventKey)
        val restored=CaptureEngine(store) { now }; restored.reconnect(rule)
        assertTrue(restored.receive(rule,rule.topic,"{\"sd\":1}").isEmpty())
        assertEquals(6,store.events.size)
    }
    @Test fun invalidQuantityIsDurableReviewEvidence() {
        val store=MemoryEvidence(); val engine=CaptureEngine(store) { now }
        engine.receive(rule,rule.topic,baseline)
        val event=engine.receive(rule,rule.topic,"{\"sd\":1,\"sqty\":0}").single()
        assertEquals("REVIEW_REQUIRED",event.status); assertEquals(2,store.pendingEvents().size)
    }
    @Test fun machineSequenceRewindNeedsBaselineAndConflictingReplayFails() {
        val store=MemoryEvidence(); val engine=CaptureEngine(store) { now }
        val sequenced=rule.copy(epochField="epoch",sequenceField="seq")
        engine.receive(sequenced,rule.topic,baseline.dropLast(1)+",\"epoch\":\"b1\",\"seq\":10}")
        val event=engine.receive(sequenced,rule.topic,"{\"seq\":11,\"sd\":1}").single()
        assertEquals(11L,event.sequence)
        assertTrue(engine.receive(sequenced,rule.topic,"{\"seq\":11,\"qty\":1}").isEmpty())
        assertEquals("REVIEW_REQUIRED",store.state(rule.ruleId)?.status)
        assertTrue(engine.receive(sequenced,rule.topic,"{\"seq\":8,\"sd\":0}").isEmpty())
        assertEquals("REVIEW_REQUIRED",store.state(rule.ruleId)?.status)
    }
    @Test fun fifoQuantitySourcesAndAliasesAreNotGuessed() {
        val values=DryingDecoder.extract(baseline)
        assertEquals("AUTO_STACK",DryingDecoder.record(values,"offon","10")["quantitySource"])
        assertEquals(500L,DryingDecoder.record(values,"offon","10")["quantity"])
        try { DryingDecoder.extract("{\"sd\":0,\"d\":{\"sd\":1}}"); fail() } catch(_: IllegalArgumentException) { }
    }
    private fun job(bytes: ByteArray) = PrintJob("job1","claim1",1,"label1",sha256(bytes),"https://files.test/file",
        "ipp://192.168.1.10/ipp/print","IPP","A4",1,"fingerprint","fingerprint")
    @Test fun possibleSendNeverRetriesAndRecoveryRetainsUnknown() {
        val store=MemoryEvidence(); val backend=StubBackend(); val bytes="label".toByteArray(); var sends=0
        val transport=object:PrinterTransport {
            override fun submit(job: PrintJob,document: ByteArray,onSending:()->Unit):RemoteReceipt { sends++; onSending(); error("socket closed after write") }
            override fun status(job: PrintJob,receipt: RemoteReceipt)=receipt
        }
        val executor=PrintExecutor(identity,store,backend,transport,object:DocumentFetcher { override fun fetch(url:String,expectedSha256:String)=bytes }) { now }
        assertEquals("UNKNOWN",executor.execute(job(bytes),lease).status)
        executor.recover(); assertEquals(1,sends)
        try { executor.execute(job(bytes),lease.copy(fencingToken=lease.fencingToken+1)); fail() } catch(_: IllegalArgumentException) { }
        assertEquals("MAY_HAVE_SENT",store.attempts().single().phase)
    }
    @Test fun badHashFailsBeforeTransportAndExpiredLeaseCannotSend() {
        val store=MemoryEvidence(); val backend=StubBackend(); val bytes="label".toByteArray(); var sends=0
        val transport=object:PrinterTransport {
            override fun submit(job: PrintJob,document: ByteArray,onSending:()->Unit):RemoteReceipt { sends++; error("must not call") }
            override fun status(job: PrintJob,receipt: RemoteReceipt)=receipt
        }
        val executor=PrintExecutor(identity,store,backend,transport,object:DocumentFetcher { override fun fetch(url:String,expectedSha256:String)="tampered".toByteArray() }) { now }
        assertEquals("FAILED",executor.execute(job(bytes),lease).status); assertEquals(0,sends)
        try { executor.execute(job(bytes),lease.copy(bootId="old-boot")); fail() } catch(_: IllegalArgumentException) { }
    }
    @Test fun acceptedIsSubmittedUntilPrinterCompletionEvidence() {
        val store=MemoryEvidence(); val backend=StubBackend(); val bytes="label".toByteArray()
        val transport=object:PrinterTransport {
            override fun submit(job: PrintJob,document: ByteArray,onSending:()->Unit):RemoteReceipt { onSending(); return RemoteReceipt("1",null,3,"accepted") }
            override fun status(job: PrintJob,receipt: RemoteReceipt)=receipt.copy(state=9)
        }
        val executor=PrintExecutor(identity,store,backend,transport,object:DocumentFetcher { override fun fetch(url:String,expectedSha256:String)=bytes }) { now }
        assertEquals("SUBMITTED",executor.execute(job(bytes),lease).status)
        executor.recover(); assertEquals("COMPLETED",store.attempts().single().status)
        assertEquals("SENDING",backend.reports.first().status)
    }
}
