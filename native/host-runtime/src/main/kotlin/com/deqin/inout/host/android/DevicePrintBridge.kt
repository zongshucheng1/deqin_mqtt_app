package com.deqin.inout.host.android

import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.deqin.inout.host.core.*
import com.deqin.inout.host.printing.*
import android.util.AtomicFile
import java.io.File
import java.util.UUID

/** No fixed-host configuration, test print, lease or credentials are required for APP printing. */
object DevicePrintBridge {
    /** Excluded from Android backup: restoring APP data to another phone must create a new identity. */
    @JvmStatic @Synchronized fun deviceId(context:Context):String {
        val file=File(context.noBackupFilesDir,"inout-print-device-id-v1")
        val atomic=AtomicFile(file)
        if(file.exists())return atomic.openRead().use{it.readBytes().toString(Charsets.UTF_8)}.also{require(it.matches(Regex("app_[A-Za-z0-9_-]{16,60}")))}
        val value="app_"+UUID.randomUUID().toString();val output=atomic.startWrite()
        try{output.write(value.toByteArray(Charsets.UTF_8));atomic.finishWrite(output)}catch(error:Exception){atomic.failWrite(output);throw error}
        return value
    }
    @JvmStatic fun print(context:Context,apiUrl:String,clientId:String,requestJson:String):String {
        val request=JsonParser.parseString(requestJson).asJsonObject
        val body:Map<String,Any?> = request.entrySet().associate{(key,value)->key to when {
            value.isJsonNull->null
            value.isJsonPrimitive&&value.asJsonPrimitive.isString->value.asString
            value.isJsonPrimitive&&value.asJsonPrimitive.isBoolean->value.asBoolean
            value.isJsonPrimitive&&value.asJsonPrimitive.isNumber->value.asBigDecimal.stripTrailingZeros()
            else->value
        }}
        val factory=body["factoryId"].toString();val device=body["deviceId"].toString()
        require(factory.matches(Regex("[0-9]+"))&&device.matches(Regex("[A-Za-z0-9_-]{16,64}")))
        require(device==deviceId(context)){ "打印任务不属于当前设备" }
        val token=SessionBridge.getSessionToken(context);require(token.isNotBlank()){ "请先登录" }
        val backend=HttpBackendClient(apiUrl,clientId){token}
        val prepared=backend.devicePrepare(body)
        require(prepared["tenantId"].asString==body["expectedTenantId"] && prepared["factoryId"].asString==factory){ "客户或工厂已变化" }
        val jobId=prepared["jobId"].asString
        val scope=sha256("$apiUrl|$clientId|${prepared["tenantId"].asString}|$factory|$device|$jobId".toByteArray())
        return PrinterLocks.withLock("device-job:$scope") {
            // Refresh the server state after acquiring the same-process job lock.
            val current=backend.devicePrepare((body+("jobId" to jobId))-setOf("retry","expectedVersion"))
            val receipt=current["receipt"]?.takeIf{it.isJsonObject}?.asJsonObject?.let{r->
                fun value(k:String)=r[k]?.takeUnless{it.isJsonNull}?.asString
                if(value("remoteJobId")==null&&value("remoteJobUri")==null&&value("deliveryKind")!="USB_BYTES")null
                else RemoteReceipt(value("remoteJobId"),value("remoteJobUri"),value("state")?.toIntOrNull(),value("message").orEmpty(),
                    value("deliveryKind")?:"PRINTER_JOB",value("bytesSent")?.toIntOrNull(),value("payloadSha256"),value("targetEndpoint"))
            }
            fun string(key:String)=current[key]?.takeUnless{it.isJsonNull}?.asString ?: ""
            val protocol=string("protocol").ifEmpty{if(string("endpointUri").startsWith("ipps://"))"IPPS" else "IPP"}
            require(protocol in setOf("IPP","IPPS",UsbPrinterEndpoint.PROTOCOL)){ "PRINTER_PROTOCOL_ADAPTER_NOT_INSTALLED" }
            if(protocol==UsbPrinterEndpoint.PROTOCOL)UsbPrinterEndpoint.parse(string("endpointUri")).requireOwner(device)
            val job=DevicePrintJob(jobId,string("status"),current["version"].asInt,current["attempt"].asInt,string("submissionKey"),string("endpointUri"),current["copies"].asInt,receipt,protocol)
            val preferences=context.applicationContext.getSharedPreferences("inout_device_print_v1",Context.MODE_PRIVATE)
            val key="$scope:${job.submissionKey}"
            val ledger=object:DevicePrintLedger {
                override fun read(key:String):DevicePrintEvidence?=preferences.getString(key,null)?.let{json.fromJson(it,DevicePrintEvidence::class.java)}
                override fun write(key:String,value:DevicePrintEvidence){check(preferences.edit().putString(key,json.toJson(value)).commit()){ "无法保存打印执行状态，未继续发送" }}
            }
            val remote=object:DevicePrintBackend {
                override fun report(job:DevicePrintJob,evidence:DevicePrintEvidence):Int=backend.deviceReport(jobId,mapOf(
                    "factoryId" to factory,"deviceId" to device,"claimToken" to string("claimToken"),
                    "attempt" to job.attempt,"submissionKey" to job.submissionKey,"expectedVersion" to evidence.version,
                    "status" to evidence.status,"phase" to evidence.phase,"receipt" to evidence.receipt,"error" to evidence.error))
            }
            val paper=PaperSpec(string("paperWidthMm").toDouble(),string("paperHeightMm").toDouble())
            val client=LanPrinterConnections.client(context,paper)
            val channel=object:DevicePrintChannel {
                override fun document():ByteArray {
                    val uri=warehouseLabelUri(apiUrl,string("downloadUrl"))
                    require(uri.host!=null&&uri.rawUserInfo==null&&uri.scheme in setOf("http","https"))
                    val origin="${uri.scheme}://${uri.rawAuthority}"
                    // Origin and digest come only from the authenticated backend response, never the UI.
                    return VerifiedDocumentFetcher(setOf(origin),allowConfiguredHttp=uri.scheme=="http").fetch(uri.toString(),string("contentSha256"))
                }
                override fun submit(bytes:ByteArray,onSending:()->Unit):RemoteReceipt=PrinterLocks.withLock(job.endpointUri){
                    if(job.protocol==UsbPrinterEndpoint.PROTOCOL) {
                        val metadata=current["thermalLabel"]?.takeIf{it.isJsonObject}?.asJsonObject ?: error("USB_LABEL_TEMPLATE_REQUIRED")
                        UsbTsplPrinter.submit(context,job.endpointUri,bytes,metadata,job.copies,paper.widthMm,paper.heightMm,onSending)
                    }else {
                        val result=client.submit(job.endpointUri,bytes,"deqin-${job.jobId}-${job.attempt}",job.copies,onSending)
                        RemoteReceipt(result.jobId?.toString(),result.jobUri,result.state,result.message)
                    }
                }
                override fun status(receipt:RemoteReceipt):RemoteReceipt {
                    if(job.protocol==UsbPrinterEndpoint.PROTOCOL)return receipt.copy(state=null,message="标签数据已发送，请核对出纸")
                    val state=client.status(IppSubmittedJob(job.endpointUri,receipt.remoteJobId?.toIntOrNull(),receipt.remoteJobUri,receipt.state))
                    return receipt.copy(state=state.state,message=state.message)
                }
            }
            val executor=DevicePrintExecutor(ledger,remote,channel){SessionBridge.getSessionToken(context)==token}
            var result=executor.execute(key,job)
            // A short read-only status probe can confirm quick printers without another submission.
            if(result.status=="SUBMITTED")result=executor.execute(key,job.copy(status="SUBMITTED",version=result.version,receipt=result.receipt))
            json.toJson(mapOf("jobId" to jobId,"recordId" to string("recordId"),"status" to result.status,"phase" to result.phase,"version" to result.version,"error" to result.error,"deliveryKind" to result.receipt?.deliveryKind,"message" to result.receipt?.message))
        }
    }
    @JvmStatic fun start(context:Context,apiUrl:String,clientId:String,configurationJson:String):String {
        val value=JsonParser.parseString(configurationJson).asJsonObject
        require(value["factoryId"].asString.matches(Regex("[0-9]+")))
        val settings=JsonObject().apply{addProperty("apiUrl",apiUrl);addProperty("clientId",clientId);add("context",value)}
        check(context.getSharedPreferences("inout_device_print_service_v1",Context.MODE_PRIVATE).edit().putString("configuration",settings.toString()).commit())
        val intent=Intent(context,DevicePrintingService::class.java)
        if(Build.VERSION.SDK_INT>=26)context.startForegroundService(intent) else context.startService(intent)
        return "{\"running\":true}"
    }
    @JvmStatic fun stop(context:Context):String {
        context.stopService(Intent(context,DevicePrintingService::class.java))
        context.getSharedPreferences("inout_device_print_service_v1",Context.MODE_PRIVATE).edit().remove("configuration").commit()
        return "{\"running\":false}"
    }
}
