package com.deqin.inout.host.android

import android.content.Context
import com.deqin.inout.host.core.*
import com.deqin.inout.host.printing.*

data class PrinterTestRequest(val requestKey: String, val printerResourceKey: String, val configFingerprint: String,
    val endpointUri: String, val protocol: String, val paperWidthMm: Double, val paperHeightMm: Double,
    val downloadUrl: String, val contentSha256: String, val horizontalOffsetMm: Double = 0.0, val verticalOffsetMm: Double = 0.0)
data class PrinterTestEvidence(val requestKey: String,val configFingerprint: String,val hostId: String,val bootId: String,
    val printerResourceKey: String,val endpointUri: String,val leaseId: String,val fencingToken: Long,
    val phase: String = "BEFORE_SEND",val status: String = "PREPARING",val receipt: RemoteReceipt? = null,
    val observedAtMs: Long = System.currentTimeMillis(),val error: String? = null,val success: Boolean=false,
    val paperWidthMm:Double=0.0,val paperHeightMm:Double=0.0,val contentSha256:String="")

object PrinterCheckBridge {
    @JvmStatic fun probePrinter(context:Context,endpointUri: String,widthMm: Double,heightMm: Double):String {
        val config=HostSecrets(context).load() ?: error("HOST_NOT_CONFIGURED")
        val boot=HostBridge.bootId ?: error("START_AUTHORIZED_HOST_FIRST")
        return json.toJson(mapOf("supported" to true,"success" to true,"hostId" to config.hostId,"bootId" to boot,
            "endpointUri" to endpointUri,"paperWidthMm" to widthMm,"paperHeightMm" to heightMm,
            "observedAtMs" to System.currentTimeMillis(),"capabilities" to LanPrinterConnections.client(context,PaperSpec(widthMm,heightMm)).probe(endpointUri)))
    }
    @JvmStatic fun testPrinter(context:Context,requestJson:String):String {
        val request=json.fromJson(requestJson,PrinterTestRequest::class.java)
        require(request.requestKey.matches(Regex("[A-Za-z0-9_-]{8,64}")))
        val config=HostSecrets(context).load() ?: error("HOST_NOT_CONFIGURED")
        val bootId=HostBridge.bootId ?: error("START_AUTHORIZED_HOST_FIRST")
        val identity=HostIdentity(config.hostId,bootId,config.factoryId)
        require(request.printerResourceKey in config.printerResourceKeys) { "PRINTER_NOT_AUTHORIZED" }
        require(request.protocol in setOf("IPP","IPPS")) { "PROTOCOL_NOT_SUPPORTED" }
        require(request.endpointUri.startsWith(if(request.protocol=="IPPS") "ipps://" else "ipp://"))
        val backend=HttpBackendClient(config.apiUrl,config.clientId) { config.accessToken }
        SqliteEvidenceStore(context,config).use { store ->
            store.printerTest(request.requestKey)?.let {
                require(it.configFingerprint==request.configFingerprint && it.endpointUri==request.endpointUri) { "TEST_REQUEST_KEY_CONFLICT" }
                // Even BEFORE_SEND errors require a deliberate new test key. This call is idempotent.
                return json.toJson(it)
            }
            val lease=backend.claim(identity,"PRINT",request.printerResourceKey)
            var evidence=PrinterTestEvidence(request.requestKey,request.configFingerprint,identity.hostId,bootId,
                request.printerResourceKey,request.endpointUri,lease.leaseId,lease.fencingToken,paperWidthMm=request.paperWidthMm,
                paperHeightMm=request.paperHeightMm,contentSha256=request.contentSha256)
            store.saveTest(evidence)
            try {
                val image=VerifiedDocumentFetcher(config.fileOrigins).fetch(request.downloadUrl,request.contentSha256)
                val client=LanPrinterConnections.client(context,PaperSpec(request.paperWidthMm,request.paperHeightMm,request.horizontalOffsetMm,request.verticalOffsetMm))
                val receipt=PrinterLocks.withLock(request.endpointUri) {
                    client.submit(request.endpointUri,image,"deqin-test-${request.requestKey}",1) {
                        lease.requireCurrent(identity,System.currentTimeMillis()); check(backend.validateLease(identity,lease)) { "LEASE_FENCED" }
                        evidence=evidence.copy(status="SENDING",phase="MAY_HAVE_SENT",observedAtMs=System.currentTimeMillis())
                        store.saveTest(evidence)
                    }
                }
                evidence=evidence.copy(status="SUBMITTED",phase="ACCEPTED",receipt=RemoteReceipt(receipt.jobId?.toString(),receipt.jobUri,receipt.state,receipt.message),observedAtMs=System.currentTimeMillis(),success=true)
            } catch(e:Exception) { evidence=evidence.copy(status=if(evidence.phase=="BEFORE_SEND") "FAILED" else "UNKNOWN",error=(e.message ?: "TEST_FAILED").take(500)) }
            store.saveTest(evidence)
            return json.toJson(evidence)
        }
    }
    @JvmStatic fun getPrinterTest(context:Context,requestKey:String):String {
        val config=HostSecrets(context).load() ?: error("HOST_NOT_CONFIGURED")
        SqliteEvidenceStore(context,config).use { store ->
            val saved=store.printerTest(requestKey) ?: return "null"
            var evidence=saved
            if(saved.status in setOf("PREPARING","SENDING")) evidence=saved.copy(status=if(saved.phase=="BEFORE_SEND") "FAILED" else "UNKNOWN",error="PROCESS_INTERRUPTED")
            if(evidence.status=="SUBMITTED" && evidence.receipt!=null) try {
                val receipt=evidence.receipt!!
                val status=LanPrinterConnections.client(context).status(IppSubmittedJob(evidence.endpointUri,receipt.remoteJobId?.toIntOrNull(),receipt.remoteJobUri,receipt.state))
                evidence=evidence.copy(status=when(status.state) { 9->"COMPLETED";7,8->"UNKNOWN";else->"SUBMITTED" },receipt=receipt.copy(state=status.state,message=status.message),observedAtMs=System.currentTimeMillis(),success=status.state !in setOf(7,8))
            } catch(_:Exception) { }
            store.saveTest(evidence); return json.toJson(evidence)
        }
    }
}
