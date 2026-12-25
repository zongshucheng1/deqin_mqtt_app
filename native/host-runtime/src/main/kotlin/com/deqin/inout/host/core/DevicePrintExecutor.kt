package com.deqin.inout.host.core

import com.deqin.inout.host.printing.PrinterTransportPolicy

/** One record has one initial job. Local evidence is committed before any paper submission. */
data class DevicePrintJob(val jobId:String,val status:String,val version:Int,val attempt:Int,
    val submissionKey:String,val endpointUri:String,val copies:Int=1,val receipt:RemoteReceipt?=null,val protocol:String="IPP")
data class DevicePrintEvidence(val status:String,val phase:String,val version:Int,
    val receipt:RemoteReceipt?=null,val error:String?=null)
interface DevicePrintLedger { fun read(key:String):DevicePrintEvidence?;fun write(key:String,value:DevicePrintEvidence) }
interface DevicePrintBackend { fun report(job:DevicePrintJob,evidence:DevicePrintEvidence):Int }
interface DevicePrintChannel {
    fun document():ByteArray
    fun submit(bytes:ByteArray,onSending:()->Unit):RemoteReceipt
    fun status(receipt:RemoteReceipt):RemoteReceipt
}
class DevicePrintExecutor(private val ledger:DevicePrintLedger,private val backend:DevicePrintBackend,
    private val channel:DevicePrintChannel,private val stillAuthorized:()->Boolean={true}) {
    private fun safe(error:Exception):String = error.message?.takeIf {
        !Regex("(?i)https?://|bearer |token|password|signature=").containsMatchIn(it)
    }?.take(300) ?: error.javaClass.simpleName
    fun execute(key:String,job:DevicePrintJob):DevicePrintEvidence {
        val cached=ledger.read(key)
        var evidence=(cached ?: DevicePrintEvidence(job.status,if(job.status=="SUBMITTED"||job.status=="COMPLETED") "ACCEPTED" else "BEFORE_SEND",job.version,job.receipt)).copy(version=job.version,receipt=cached?.receipt?:job.receipt)
        if(job.status=="SUBMITTED")evidence=evidence.copy(status="SUBMITTED",phase="ACCEPTED")
        fun save(value:DevicePrintEvidence){ledger.write(key,value);evidence=value}
        fun report(value:DevicePrintEvidence){save(value);val version=backend.report(job,value);save(value.copy(version=version))}
        if(job.status in setOf("COMPLETED","UNKNOWN","CANCELLED","FAILED"))return evidence.copy(status=job.status)
        // A crash/lost acknowledgement never turns a possibly-sent attempt into a new Print-Job.
        if(job.status=="SENDING"||(cached!=null&&cached.phase!="BEFORE_SEND")) {
            if(evidence.receipt==null) {
                val unknown=evidence.copy(status="UNKNOWN",phase="MAY_HAVE_SENT",error="打印结果待核对，不会自动重复发送")
                try{report(unknown)}catch(_:Exception){save(unknown)}
                return evidence
            }
            if(job.status=="SENDING")try{report(evidence.copy(status="SUBMITTED",phase="ACCEPTED"))}catch(_:Exception){return evidence}
        }
        if(job.status=="SUBMITTED"||evidence.phase=="ACCEPTED") {
            val receipt=evidence.receipt ?: job.receipt ?: return evidence
            if(job.protocol=="USB_TSPL") {
                if(receipt.validUsbBytesFor(job.endpointUri))save(evidence.copy(status="SUBMITTED",phase="ACCEPTED",receipt=receipt))
                else try{report(evidence.copy(status="UNKNOWN",phase="MAY_HAVE_SENT",receipt=null,error="USB发送依据无效，请核对出纸，不会自动重发"))}catch(_:Exception){}
                // GE540 USB has no reliable remote job polling. Even state9 cannot certify paper.
                return evidence
            }
            try {
                check(stillAuthorized()){ "登录身份已变化" }
                val remote=channel.status(receipt)
                when(remote.state){
                    9->report(evidence.copy(status="COMPLETED",phase="ACCEPTED",receipt=remote))
                    7,8->report(evidence.copy(status="UNKNOWN",phase="ACCEPTED",receipt=remote,error="打印机报告任务停止，请核对出纸"))
                    else->save(evidence.copy(status="SUBMITTED",phase="ACCEPTED",receipt=remote))
                }
            }catch(_:Exception){ /* Read failures never resubmit a Print-Job. */ }
            return evidence
        }
        if(job.status!="PREPARING")return evidence
        if(cached!=null){
            // An earlier before-send failure requires an explicit new server attempt.
            val failed=evidence.copy(status="FAILED",phase="BEFORE_SEND",error="上次打印准备已中断，请确认后重试")
            try{report(failed)}catch(_:Exception){save(failed)}
            return evidence
        }
        save(evidence.copy(status="PREPARING",phase="BEFORE_SEND"))
        try {
            check(stillAuthorized()){ "登录身份已变化" }
            // Retired transports may settle previous evidence above, but never send again.
            PrinterTransportPolicy.requireSubmission(job.protocol)
            val bytes=channel.document()
            val receipt=channel.submit(bytes){
                check(stillAuthorized()){ "登录身份已变化，未提交打印" }
                // Both local and server evidence must acknowledge intent before transport writes.
                report(evidence.copy(status="SENDING",phase="MAY_HAVE_SENT"))
                check(stillAuthorized()){ "登录身份已变化" }
            }
            if(job.protocol=="USB_TSPL")require(receipt.validUsbBytesFor(job.endpointUri)){ "缺少有效USB发送依据" }
            else require(receipt.deliveryKind!="USB_BYTES"&&(receipt.remoteJobId!=null||receipt.remoteJobUri!=null)){ "缺少打印机接收依据" }
            report(evidence.copy(status="SUBMITTED",phase="ACCEPTED",receipt=receipt))
        }catch(error:Exception){
            val failed=evidence.copy(status=if(evidence.phase=="BEFORE_SEND") "FAILED" else "UNKNOWN",error=safe(error))
            try{report(failed)}catch(_:Exception){save(failed)}
        }
        return evidence
    }
}
