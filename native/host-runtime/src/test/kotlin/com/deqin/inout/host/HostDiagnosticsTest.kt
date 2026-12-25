package com.deqin.inout.host

import com.deqin.inout.host.core.*
import org.junit.Assert.*
import org.junit.Test

class HostDiagnosticsTest {
    private val rule=CaptureRule("r1",1,"device1","stream1","/drying",true)
    private fun event(ruleId:String)=CaptureEvent("event-$ruleId",ruleId,1,"device1","stream1","SNAPSHOT",null,null,0,"{}",emptyMap(),null,100)
    private fun attempt(key:String,status:String,reportPending:Boolean=true,host:String="host1"):Attempt {
        val job=PrintJob(key,"secret-claim",1,"label", "sha","https://files.invalid/private?signature=secret","ipp://192.168.1.4/ipp/print","IPP","A4",1,"fp","fp")
        return Attempt(job,Lease("secret-lease","PRINT","90",123,100000,host,"boot"),key,status=status,reportPending=reportPending)
    }
    @Test fun snapshotUsesCurrentBindingEvidenceAndNeverSerializesExecutionSecrets(){
        val store=MemoryEvidence();store.saveState(SignalState("r1",1,status="ACTIVE",requiresBaseline=false,lastMessageAtMs=9123))
        store.saveEvent(event("r1"));store.saveEvent(event("other-factory-rule"))
        store.saveAttempt(attempt("unknown","UNKNOWN",false));store.saveAttempt(attempt("unsynced-final","COMPLETED"))
        store.saveAttempt(attempt("finished","COMPLETED",false));store.saveAttempt(attempt("foreign","UNKNOWN",false,"other-host"))
        val health=HostHealth(true){10000};val result=HostDiagnostics.snapshot("host1","factory1",listOf(rule),listOf("90"),store,health)
        assertEquals("factory1",result.binding.factoryId);assertEquals("device1",result.binding.deviceStreams.single().deviceId)
        assertEquals("9123",result.connection.lastMessageAtMs);assertEquals("UNKNOWN",result.connection.backend)
        assertEquals(1,result.evidence.pendingEventCount);assertEquals(2,result.evidence.unsettledPrintCount);assertTrue(result.evidence.countsAvailable)
        assertEquals("NOT_ACQUIRED",result.leases.first().status)
        val encoded=json.toJson(result);assertFalse(encoded.contains("secret"));assertFalse(encoded.contains("downloadUrl"));assertFalse(encoded.contains("fencingToken"))
        val withTest=object:EvidenceStore by store { override fun unsettledTestPrintCount(hostId:String)=1 }
        assertEquals(3,HostDiagnostics.snapshot("host1","factory1",listOf(rule),listOf("90"),withTest,health).evidence.unsettledPrintCount)
    }
    @Test fun connectionRequiresRealSuccessAndFaultTimestampDoesNotMoveOnEveryPoll(){
        var now=100L;val health=HostHealth(true){now}
        assertNull(health.connection(null).lastHeartbeatAtMs);assertEquals("CONNECTING",health.connection(null).mqtt)
        health.diagnostic("MQTT_CONNECTED_BASELINE_REQUIRED");assertEquals("CONNECTING",health.connection(null).mqtt)
        health.diagnostic("MQTT_CONNECTED");health.backendContact(true);health.heartbeatSucceeded()
        now=200;health.backendContact(false,"HTTP_401");health.diagnostic("MQTT_DISCONNECTED:SocketException")
        assertEquals("ERROR",health.connection(null).backend);assertEquals("RECONNECTING",health.connection(null).mqtt)
        assertEquals("100",health.connection(null).lastServerContactAtMs);assertEquals("100",health.connection(null).lastHeartbeatAtMs)
        now=300;health.backendContact(false,"HTTP_401");assertEquals("200",health.faults().first { it.scope=="BACKEND" }.occurredAtMs)
        health.backendContact(true);assertFalse(health.faults().any { it.scope=="BACKEND" });health.stopped()
        assertEquals("STOPPED",health.connection(null).backend);assertEquals("STOPPED",health.connection(null).mqtt)
    }
    @Test fun durableMessageTimeSurvivesEngineReopenAndOldEvidenceRemainsUnknown(){
        var now=1000L;val store=MemoryEvidence();val engine=CaptureEngine(store){now}
        assertNull(HostDiagnostics.snapshot("host1","factory1",listOf(rule),emptyList(),store,HostHealth(false)).connection.lastMessageAtMs)
        engine.receive(rule,rule.topic,"{\"sd\":0}");assertEquals(1000L,store.state("r1")?.lastMessageAtMs)
        now=2000;val reopened=CaptureEngine(store){now};reopened.reconnect(rule)
        assertEquals(1000L,store.state("r1")?.lastMessageAtMs)
        reopened.receive(rule,rule.topic,"invalid-json");assertEquals(2000L,store.state("r1")?.lastMessageAtMs)
        assertEquals("REVIEW_REQUIRED",store.state("r1")?.status)
        val old=json.fromJson("{\"ruleId\":\"legacy\",\"ruleVersion\":1}",SignalState::class.java);assertNull(old.lastMessageAtMs)
    }
    @Test fun leaseDiagnosticsReflectExpiryAndRejectionWithoutMintingRightsOrFreshTimes(){
        var now=10000L;var reject=false;val identity=HostIdentity("host1","boot","factory1")
        val backend=object:BackendClient by StubBackend(){override fun claim(identity:HostIdentity,type:String,resourceKey:String):Lease {
            if(reject)throw BackendProtocolException(403,"not disclosed");return Lease("private-lease",type,resourceKey,123,now+60000,"host1","boot")}}
        val leases=LeaseCoordinator(identity,backend){now};leases.acquire("PRINT","90")
        fun view()=HostDiagnostics.snapshot("host1","factory1",emptyList(),listOf("90"),MemoryEvidence(),HostHealth(false),leases.diagnostics()){now}.leases.single()
        assertEquals("LOCAL_VALID",view().status);assertEquals("10000",view().observedAtMs)
        now+=61000;assertEquals("EXPIRED",view().status);assertEquals("10000",view().observedAtMs)
        reject=true;try{leases.acquire("PRINT","90");fail()}catch(_:BackendProtocolException){}
        assertEquals("UNAVAILABLE",view().status);assertEquals("HTTP_403",view().errorCode)
        val unavailable=HostDiagnostics.snapshot("host1","factory1",emptyList(),emptyList(),null,HostHealth(false))
        assertFalse(unavailable.evidence.countsAvailable);assertNull(unavailable.evidence.pendingEventCount);assertNull(unavailable.evidence.unsettledPrintCount)
        val broken=object:EvidenceStore by MemoryEvidence(){override fun pendingEvents():List<CaptureEvent> = error("private URL must never escape")}
        val failed=HostDiagnostics.snapshot("host1","factory1",emptyList(),emptyList(),broken,HostHealth(false){now})
        assertFalse(failed.evidence.countsAvailable);assertNull(failed.evidence.pendingEventCount);assertEquals("EVIDENCE_STORE_READ_FAILED",failed.faults.single().code)
    }
}
