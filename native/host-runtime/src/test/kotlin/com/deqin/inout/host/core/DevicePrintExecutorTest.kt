package com.deqin.inout.host.core

import org.junit.Assert.*
import org.junit.Test

class DevicePrintExecutorTest {
    private class Fixture:DevicePrintLedger,DevicePrintBackend,DevicePrintChannel {
        val saved=mutableMapOf<String,DevicePrintEvidence>();val reports=mutableListOf<DevicePrintEvidence>()
        var sent=0;var documents=0;var statusReads=0;var authorized=true;var state=5
        var beforeError=false;var afterError=false;var loseAcceptedReport=false;var failPersist=false
        var receipt=RemoteReceipt("42","ipp://192.168.1.10/ipp/job/42",5,"")
        val job=DevicePrintJob("100","PREPARING",0,1,"submission-1","ipp://192.168.1.10/ipp/print")
        val executor=DevicePrintExecutor(this,this,this){authorized}
        override fun read(key:String)=saved[key]
        override fun write(key:String,value:DevicePrintEvidence){if(failPersist)error("DISK_FAILED");saved[key]=value}
        override fun report(job:DevicePrintJob,evidence:DevicePrintEvidence):Int {
            reports+=evidence
            if(loseAcceptedReport&&evidence.status=="SUBMITTED")error("ACK_LOST")
            return evidence.version+1
        }
        override fun document():ByteArray{documents++;return byteArrayOf(1,2,3)}
        override fun submit(bytes:ByteArray,onSending:()->Unit):RemoteReceipt {
            if(beforeError)error("打印机离线")
            onSending();sent++
            if(afterError)error("CONNECTION_LOST")
            return receipt
        }
        override fun status(receipt:RemoteReceipt):RemoteReceipt{statusReads++;return receipt.copy(state=state)}
    }
    @Test fun automaticallySubmitsOnceAndPersistsIntentBeforeSending(){
        val f=Fixture();val result=f.executor.execute("key",f.job)
        assertEquals(1,f.sent);assertEquals("SUBMITTED",result.status)
        assertEquals(listOf("SENDING","SUBMITTED"),f.reports.map{it.status})
        assertEquals("ACCEPTED",f.saved["key"]!!.phase)
    }
    @Test fun offlineBeforeSendingIsSafeToExplicitlyRetryWithNewAttempt(){
        val f=Fixture();f.beforeError=true
        assertEquals("FAILED",f.executor.execute("key",f.job).status);assertEquals(0,f.sent)
        f.beforeError=false
        f.executor.execute("attempt-2",f.job.copy(attempt=2,submissionKey="new-submission"))
        assertEquals(1,f.sent)
    }
    @Test fun lostTransportAfterIntentIsNeverAutomaticallyResent(){
        val f=Fixture();f.afterError=true
        assertEquals("UNKNOWN",f.executor.execute("key",f.job).status)
        f.afterError=false
        f.executor.execute("key",f.job.copy(status="SENDING",version=2))
        assertEquals(1,f.sent)
    }
    @Test fun receiptSurvivesLostServerAcknowledgement(){
        val f=Fixture();f.loseAcceptedReport=true
        val result=f.executor.execute("key",f.job)
        assertEquals("UNKNOWN",result.status);assertEquals("42",result.receipt!!.remoteJobId)
        assertEquals("ACCEPTED",result.phase);assertEquals(1,f.sent)
    }
    @Test fun serverReceiptRecoversMissingLocalReceiptWithoutSending(){
        val f=Fixture();f.saved["key"]=DevicePrintEvidence("SENDING","MAY_HAVE_SENT",1)
        f.state=9
        val result=f.executor.execute("key",f.job.copy(status="SUBMITTED",version=2,receipt=f.receipt))
        assertEquals("COMPLETED",result.status);assertEquals(0,f.sent);assertEquals(1,f.statusReads)
    }
    @Test fun logoutPreventsTransmission(){
        val f=Fixture();f.authorized=false
        assertEquals("FAILED",f.executor.execute("key",f.job).status);assertEquals(0,f.sent)
    }
    @Test fun failedDurablePreparationAbortsBeforeAnySend(){
        val f=Fixture();f.failPersist=true
        try{f.executor.execute("key",f.job);fail("Persistence must be mandatory")}catch(_:IllegalStateException){}
        assertEquals(0,f.sent)
    }
    @Test fun acceptanceIsNotPhysicalCompletionAndPollingDoesNotResend(){
        val f=Fixture();val first=f.executor.execute("key",f.job)
        val queued=f.executor.execute("key",f.job.copy(status="SUBMITTED",version=first.version,receipt=f.receipt))
        assertEquals("SUBMITTED",queued.status);assertEquals(1,f.sent)
        f.state=9
        val done=f.executor.execute("key",f.job.copy(status="SUBMITTED",version=queued.version,receipt=f.receipt))
        assertEquals("COMPLETED",done.status);assertEquals(1,f.sent)
    }
    @Test fun interruptedPreparationDoesNotReplayTheSameAttempt(){
        val f=Fixture();f.saved["key"]=DevicePrintEvidence("PREPARING","BEFORE_SEND",0)
        assertEquals("FAILED",f.executor.execute("key",f.job).status);assertEquals(0,f.sent)
    }
    private val usbTarget="usb://2867-152d/app_0123456789abcdef/"+"a".repeat(64)
    private fun usbReceipt()=RemoteReceipt(null,null,null,"标签数据已发送，请核对出纸","USB_BYTES",51300,"b".repeat(64),usbTarget)
    @Test fun newUsbAttemptFailsBeforeDocumentOrSendAndDoesNotChangeTarget(){
        val f=Fixture();f.receipt=usbReceipt();f.state=9
        val job=f.job.copy(protocol="USB_TSPL",endpointUri=usbTarget)
        val result=f.executor.execute("usb",job)
        assertEquals("FAILED",result.status);assertEquals("BEFORE_SEND",result.phase)
        assertEquals(com.deqin.inout.host.printing.PrinterTransportPolicy.NETWORK_REQUIRED,result.error)
        assertEquals(0,f.documents);assertEquals(0,f.sent);assertEquals(0,f.statusReads)
        assertEquals(listOf("FAILED"),f.reports.map{it.status});assertEquals(usbTarget,job.endpointUri)
    }
    @Test fun invalidRecoveredUsbReceiptBecomesUnknownAndDoesNotReplay(){
        val invalid=listOf(usbReceipt().copy(bytesSent=0),usbReceipt().copy(bytesSent=16*1024*1024+1),
            usbReceipt().copy(targetEndpoint=usbTarget+"other"),usbReceipt().copy(payloadSha256="bad"),
            usbReceipt().copy(state=9),usbReceipt().copy(remoteJobId="fake"))
        invalid.forEach { receipt ->
            val f=Fixture();val job=f.job.copy(protocol="USB_TSPL",endpointUri=usbTarget,status="SUBMITTED",receipt=receipt)
            assertEquals("UNKNOWN",f.executor.execute("usb",job).status)
            f.executor.execute("usb",job.copy(status="UNKNOWN",version=2));assertEquals(0,f.sent)
            assertEquals(0,f.documents);assertEquals(0,f.statusReads)
        }
    }
    @Test fun previouslySendingUsbReceiptIsPreservedWithoutNewTransmission(){
        val f=Fixture();val receipt=usbReceipt()
        f.saved["usb"]=DevicePrintEvidence("SENDING","MAY_HAVE_SENT",1,receipt)
        val result=f.executor.execute("usb",f.job.copy(protocol="USB_TSPL",endpointUri=usbTarget,status="SENDING",version=1))
        assertEquals("SUBMITTED",result.status);assertEquals(receipt,result.receipt)
        assertEquals(0,f.documents);assertEquals(0,f.sent);assertEquals(0,f.statusReads)
    }
    @Test fun previouslySendingUsbWithoutReceiptStaysUncertain(){
        val f=Fixture();f.saved["usb"]=DevicePrintEvidence("SENDING","MAY_HAVE_SENT",1)
        val result=f.executor.execute("usb",f.job.copy(protocol="USB_TSPL",endpointUri=usbTarget,status="SENDING",version=1))
        assertEquals("UNKNOWN",result.status);assertEquals("MAY_HAVE_SENT",result.phase)
        assertEquals(0,f.documents);assertEquals(0,f.sent);assertEquals(0,f.statusReads)
    }
    @Test fun ippsIsStillAllowedToSubmit(){
        val f=Fixture();val result=f.executor.execute("ipps",f.job.copy(protocol="IPPS",endpointUri="ipps://192.168.1.10/ipp/print"))
        assertEquals("SUBMITTED",result.status);assertEquals(1,f.sent)
    }
    @Test fun ippCannotAcceptUsbTransportEvidence(){
        val f=Fixture();f.receipt=usbReceipt()
        assertEquals("UNKNOWN",f.executor.execute("ipp",f.job).status)
    }
    @Test fun recoveredUsbReceiptCannotBePolledIntoCompleted(){
        val f=Fixture();f.state=9
        val job=f.job.copy(protocol="USB_TSPL",endpointUri=usbTarget,status="SUBMITTED",receipt=usbReceipt())
        val result=f.executor.execute("usb",job)
        assertEquals("SUBMITTED",result.status);assertEquals(0,f.sent);assertEquals(0,f.statusReads)
    }
    @Test fun legacyGsonLedgerWithoutDeliveryKindStillPollsIppAndCompletesWithoutSending(){
        // Exact old persisted shape: the new field is absent, so Gson assigns null instead of a Kotlin default.
        val legacy="""{"status":"SUBMITTED","phase":"ACCEPTED","version":1,"receipt":{"remoteJobId":"42","remoteJobUri":"ipp://192.168.1.10/ipp/job/42","state":5,"message":"已接收"}}"""
        val restored=json.fromJson(legacy,DevicePrintEvidence::class.java)
        assertNull(restored.receipt!!.deliveryKind)
        assertEquals(9,restored.receipt!!.copy(state=9).state)
        val f=Fixture();f.saved["legacy"]=restored;f.state=9
        val result=f.executor.execute("legacy",f.job.copy(status="SUBMITTED",version=1))
        assertEquals("COMPLETED",result.status);assertEquals(0,f.sent);assertEquals(1,f.statusReads)
        assertEquals("42",result.receipt!!.remoteJobId)
        assertEquals(9,result.receipt!!.state)
    }
}
