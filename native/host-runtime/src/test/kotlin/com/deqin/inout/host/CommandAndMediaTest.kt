package com.deqin.inout.host

import com.deqin.inout.host.core.*
import com.deqin.inout.host.printing.PaperSpec
import org.junit.Assert.*
import org.junit.Test

class CommandAndMediaTest {
    private val identity=HostIdentity("h","b","f")
    private val lease=Lease("l","CAPTURE","r",7,200_000,"h","b")
    @Test fun publishesOnceAndOnlyServerConfirmedDeviceLowAcknowledges() {
        val store=MemoryEvidence();var serverStatus="PUBLISHED";var publishes=0
        val backend=object:BackendClient by StubBackend(){override fun commandStatus(identity:HostIdentity,commandId:String)=serverStatus}
        store.saveState(SignalState("r",1,mapOf("sd" to "1"),"epoch1",edgeGeneration=3,requiresBaseline=false))
        val command=DeviceCommand("c","r","e",1,"/reset","{\"d\":{\"sd\":[0]}}","sd","epoch1",3,150_000)
        val executor=CommandExecutor(identity,store,backend) { 100_000 }
        executor.execute(command,lease) { _,_ -> publishes++ }
        assertEquals("PUBLISHED",store.commands().single().status)
        try { executor.execute(command,lease) { _,_ -> publishes++ }; fail() } catch(_:IllegalArgumentException) { }
        store.saveState(store.state("r")!!.copy(snapshot=mapOf("sd" to "0")))
        serverStatus="ACKNOWLEDGED"
        executor.observe("r",lease)
        assertEquals("ACKNOWLEDGED",store.commands().single().status); assertEquals(1,publishes)
    }
    @Test fun reconnectBaselineAndOldCachedLowNeverAcknowledgeLocally(){
        val store=MemoryEvidence();val backend=object:BackendClient by StubBackend(){override fun commandStatus(identity:HostIdentity,commandId:String)="PUBLISHED"}
        val command=DeviceCommand("c","r","e",1,"/reset","{\"sd\":0}","sd","epoch1",3,150000,status="PUBLISHED")
        store.saveCommand(command);store.saveState(SignalState("r",1,mapOf("sd" to "0"),"epoch1",edgeGeneration=3,requiresBaseline=true))
        val executor=CommandExecutor(identity,store,backend){100000};executor.observe("r",lease)
        assertEquals("PUBLISHED",store.commands().single().status)
        store.saveState(store.state("r")!!.copy(requiresBaseline=false));executor.observe("r",lease)
        assertEquals("PUBLISHED",store.commands().single().status)
    }
    @Test fun onlyAuthoritativeAckCancelOrExpirySettlesUncertainEvidence(){
        for(terminal in listOf("ACKNOWLEDGED","CANCELLED","EXPIRED")){
            val store=MemoryEvidence();val backend=object:BackendClient by StubBackend(){override fun commandStatus(identity:HostIdentity,commandId:String)=terminal}
            val command=DeviceCommand("c","r","e",1,"/reset","{\"sd\":0}","sd","epoch1",3,150000,status="UNKNOWN",error="PROCESS_INTERRUPTED")
            store.saveCommand(command);CommandExecutor(identity,store,backend){100000}.observe("r",lease)
            assertEquals(terminal,store.commands().single().status);assertNull(store.commands().single().error)
        }
        val pending=MemoryEvidence();pending.saveCommand(DeviceCommand("c","r","e",1,"/reset","{\"sd\":0}","sd",null,3,150000,status="PUBLISHING"))
        CommandExecutor(identity,pending,StubBackend()){100000}.observe("r",lease)
        assertEquals("UNKNOWN",pending.commands().single().status)
    }
    @Test fun staleResetAndUnrelatedButtonsFailClosed() {
        val store=MemoryEvidence(); val backend=StubBackend()
        store.saveState(SignalState("r",1,mapOf("sd" to "1"),"epoch1",edgeGeneration=4,requiresBaseline=false))
        val command=DeviceCommand("c","r","e",1,"/reset","{\"d\":{\"sd\":[0],\"zf\":[1]}}","sd","epoch1",3,150_000)
        try { CommandExecutor(identity,store,backend) { 100_000 }.execute(command,lease) { _,_ -> fail() }; fail() } catch(_:IllegalArgumentException) { }
        assertTrue(store.commands().isEmpty())
    }
    @Test fun mediaKeywordsRequireExactConfiguredDimensions() {
        assertTrue(PaperSpec().matchesKeyword("iso_a4_210x297mm"))
        assertTrue(PaperSpec(100.0,150.0).matchesKeyword("custom_label_100x150mm"))
        assertFalse(PaperSpec(100.0,150.0).matchesKeyword("na_index-4x6_4x6in"))
        assertTrue(PaperSpec(101.6,152.4).matchesKeyword("na_index-4x6_4x6in"))
        assertFalse(PaperSpec(100.0,150.0).matchesKeyword("a4"))
    }
}
