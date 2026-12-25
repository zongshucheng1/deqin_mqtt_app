package com.deqin.inout.host.printing

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class PrinterDiscoverySessionTest {
    private var now=1000L
    private var sequence=0
    private fun session(duration:Long=12000)=PrinterDiscoverySession("scan",now,duration,{now},{"candidate-${sequence++}"})
    private fun endpoint(path:String="q")=DiscoveredPrinterEndpoint.from("test","_ipp._tcp.",InetAddress.getByName("192.168.1.2"),631,mapOf("rp" to path.toByteArray()))
    @Test fun foundMustResolveBeforeItCanBeSelected(){val s=session();val t=s.found("key","printer","_ipp._tcp.")!!;assertNull(s.selectable(t.candidateId));assertTrue(s.resolved(t,endpoint()));assertEquals("READY",s.selectable(t.candidateId)?.state)}
    @Test fun duplicateServicesDoNotCreateExtraRowsOrParallelResolve(){val s=session();s.found("key","p","_ipp._tcp.");assertNull(s.found("key","p","_ipp._tcp."));assertEquals(1,s.snapshot().candidates.size)}
    @Test fun sameDisplayNameOnDifferentServiceOrNetworkIsNotMerged(){val s=session();s.found("network1-ipp","same","_ipp._tcp");s.found("network2-ipp","same","_ipp._tcp");s.found("network1-ipps","same","_ipps._tcp");assertEquals(3,s.snapshot().candidates.size)}
    @Test fun canceledGenerationCannotBeResurrectedByLateResolve(){val s=session();val t=s.found("k","p","_ipp._tcp")!!;s.cancel();assertFalse(s.resolved(t,endpoint()));assertNull(s.selectable(t.candidateId));assertEquals("CANCELED",s.snapshot().state)}
    @Test fun lostAndRediscoveredServiceRejectsPreviousResolveRevision(){val s=session();val old=s.found("k","p","_ipp._tcp")!!;s.lost("k");val fresh=s.found("k","p","_ipp._tcp")!!;assertFalse(s.resolved(old,endpoint("old")));assertTrue(s.resolved(fresh,endpoint("new")));assertTrue(s.selectable(fresh.candidateId)!!.endpointUri!!.endsWith("/new"))}
    @Test fun lossInvalidatesPreviouslyReadyTarget(){val s=session();val t=s.found("k","p","_ipp._tcp")!!;s.resolved(t,endpoint());s.lost("k");assertNull(s.selectable(t.candidateId));assertEquals("LOST",s.snapshot().candidates.single().state)}
    @Test fun discoveryDeadlineFreezesPartialResultsWithoutErasingReadySelection(){val s=session();val t=s.found("one","p","_ipp._tcp")!!;s.resolved(t,endpoint());val pending=s.found("two","p2","_ipp._tcp")!!;now+=12000;assertEquals("COMPLETE",s.snapshot().state);assertFalse(s.resolved(pending,endpoint()));assertNotNull(s.selectable(t.candidateId))}
    @Test fun expiryAndCancelInvalidateEvenCompletedCandidates(){val s=session();val t=s.found("one","p","_ipp._tcp")!!;s.resolved(t,endpoint());s.finish();now+=120000;assertNull(s.selectable(t.candidateId));assertEquals("DISCOVERY_EXPIRED",s.snapshot().reason);assertTrue(s.snapshot().candidates.isEmpty())}
    @Test fun sessionHasBoundedRowsAndReportsLimit(){val s=session();repeat(40){s.found("$it","printer","_ipp._tcp")};assertEquals(32,s.snapshot().candidates.size);assertTrue("DISCOVERY_RESULT_LIMIT" in s.snapshot().warnings)}
    @Test fun failedResolutionIsVisibleButNeverSelectable(){val s=session();val t=s.found("k","p","_ipp._tcp")!!;assertTrue(s.failed(t,"MISSING_RP","missing"));assertEquals("ERROR",s.snapshot().candidates.single().state);assertNull(s.selectable(t.candidateId))}
    @Test fun onlyAnUnsupportedProtocolIsLabeledUnsupported(){val s=session();val t=s.found("k","p","_ipp._tcp")!!;assertTrue(s.failed(t,"PRINTER_SERVICE_UNSUPPORTED","protocol"));assertEquals("UNSUPPORTED",s.snapshot().candidates.single().state);assertNull(s.selectable(t.candidateId))}
    @Test fun requestedTimeoutIsClamped(){assertEquals(6000,session(0).deadlineAtMs);assertEquals(21000,session(60000).deadlineAtMs)}
}
