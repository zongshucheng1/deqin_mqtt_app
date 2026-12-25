package com.deqin.inout.host.printing

import java.util.UUID

data class PrinterDiscoveryCandidate(val candidateId: String, val serviceName: String, val printerName: String,
    val model: String = "", val protocol: String, val endpointUri: String? = null, val address: String? = null,
    val port: Int? = null, val state: String = "RESOLVING", val reason: String? = null,
    val message: String? = null, val printerUuid: String = "", val advertisedFormats: List<String> = emptyList())
data class PrinterDiscoverySnapshot(val supported: Boolean = true,val scanId: String,val state: String,
    val reason: String? = null,val message: String? = null,val startedAtMs: Long,val deadlineAtMs: Long,
    val expiresAtMs: Long,val candidates: List<PrinterDiscoveryCandidate>,val warnings: List<String>)
data class DiscoveryTicket(val candidateId:String,val revision:Int)

/** Pure bounded state; callbacks from a canceled generation cannot resurrect selectable targets. */
class PrinterDiscoverySession(val scanId: String, val startedAtMs:Long, durationMs:Long,
    private val clock:()->Long = System::currentTimeMillis, private val ids:()->String = { UUID.randomUUID().toString() }) {
    val deadlineAtMs = startedAtMs + durationMs.coerceIn(5000,20000)
    val expiresAtMs = startedAtMs + 120000
    private var state = "SEARCHING"
    private var reason:String? = null
    private var message:String? = null
    private val rows=linkedMapOf<String,PrinterDiscoveryCandidate>()
    private val keys=hashMapOf<String,String>()
    private val revisions=hashMapOf<String,Int>()
    private val warnings=linkedSetOf<String>()
    @Synchronized fun found(key:String,name:String,type:String):DiscoveryTicket? {
        if(!searching())return null
        keys[key]?.let { id->
            val row=rows.getValue(id)
            if(row.state!="LOST")return null
            val revision=revisions.getValue(id)+1;revisions[id]=revision
            rows[id]=row.copy(state="RESOLVING",endpointUri=null,address=null,port=null,reason=null,message=null)
            return DiscoveryTicket(id,revision)
        }
        if(rows.size>=32){warnings.add("DISCOVERY_RESULT_LIMIT");return null}
        val protocol=if(type.trimEnd('.').equals("_ipps._tcp",true))"IPPS" else "IPP"
        val id=ids();keys[key]=id;revisions[id]=1
        rows[id]=PrinterDiscoveryCandidate(id,name.filterNot{it.isISOControl()}.take(160),name.filterNot{it.isISOControl()}.take(160),protocol=protocol)
        return DiscoveryTicket(id,1)
    }
    @Synchronized fun resolved(ticket:DiscoveryTicket,endpoint:DiscoveredPrinterEndpoint):Boolean {
        if(!validTicket(ticket))return false
        val old=rows.getValue(ticket.candidateId)
        rows[ticket.candidateId]=old.copy(printerName=endpoint.printerName,model=endpoint.model,protocol=endpoint.protocol,
            endpointUri=endpoint.endpointUri,address=endpoint.address.hostAddress,port=endpoint.port,state="READY",
            printerUuid=endpoint.printerUuid,advertisedFormats=endpoint.advertisedFormats)
        return true
    }
    @Synchronized fun failed(ticket:DiscoveryTicket,code:String,detail:String):Boolean {
        if(!validTicket(ticket))return false
        // A failed resolve/parse says nothing about paper or IPP capability.
        val failedState=if(code=="PRINTER_SERVICE_UNSUPPORTED")"UNSUPPORTED" else "ERROR"
        rows[ticket.candidateId]=rows.getValue(ticket.candidateId).copy(state=failedState,reason=code,message=detail.take(250))
        return true
    }
    @Synchronized fun lost(key:String) {
        if(!searching())return
        keys[key]?.let { id->revisions[id]=revisions.getValue(id)+1;rows[id]=rows.getValue(id).copy(state="LOST",reason="PRINTER_LOST",message="设备已离线，请重新搜索") }
    }
    @Synchronized fun warning(value:String) { if(warnings.size<8)warnings.add(value.take(80)) }
    @Synchronized fun finish() { if(state=="SEARCHING")state="COMPLETE" }
    @Synchronized fun cancel() { state="CANCELED";reason="DISCOVERY_CANCELED";message="已取消搜索" }
    @Synchronized fun error(code:String,detail:String) { if(state=="SEARCHING"){state="ERROR";reason=code;message=detail.take(250)} }
    @Synchronized fun snapshot():PrinterDiscoverySnapshot {
        if(state=="SEARCHING"&&clock()>=deadlineAtMs)finish()
        val expired=clock()>=expiresAtMs
        return PrinterDiscoverySnapshot(scanId=scanId,state=if(expired)"ERROR" else state,
            reason=if(expired)"DISCOVERY_EXPIRED" else reason,message=if(expired)"搜索结果已过期，请重新搜索" else message,
            startedAtMs=startedAtMs,deadlineAtMs=deadlineAtMs,expiresAtMs=expiresAtMs,
            candidates=if(expired)emptyList() else rows.values.toList(),warnings=warnings.toList())
    }
    @Synchronized fun selectable(id:String):PrinterDiscoveryCandidate? {
        val s=snapshot();if(s.state !in setOf("SEARCHING","COMPLETE"))return null
        return rows[id]?.takeIf{it.state=="READY"}
    }
    @Synchronized fun searching()=state=="SEARCHING" && clock()<deadlineAtMs && clock()<expiresAtMs
    private fun validTicket(ticket:DiscoveryTicket)=searching() && revisions[ticket.candidateId]==ticket.revision && rows[ticket.candidateId]?.state=="RESOLVING"
}
