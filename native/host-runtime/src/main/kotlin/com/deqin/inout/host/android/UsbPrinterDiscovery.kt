package com.deqin.inout.host.android

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.os.Build
import android.os.Looper
import com.deqin.inout.host.printing.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Bounded foreground settings sessions; no USB writes and no retained Activity. */
object UsbPrinterDiscovery {
    private class Target(val deviceName:String,@Volatile var knownEndpoint:String?)
    private class Session(val id:String,val started:Long,val targets:Map<String,Target>) {
        @Volatile var canceled=false
        val expires=started+120000
    }
    private val sessions=linkedMapOf<String,Session>()
    private fun disabled(scanId:String):PrinterDiscoverySnapshot {
        val now=System.currentTimeMillis()
        return PrinterDiscoverySnapshot(false,scanId.take(80),"UNSUPPORTED",PrinterTransportPolicy.USB_DISABLED_REASON,
            PrinterTransportPolicy.NETWORK_REQUIRED,now,now,now,emptyList(),emptyList())
    }
    private fun supported(context:Context)=context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
    @Synchronized private fun session(scanId:String):Session?=sessions[scanId]?.takeIf{System.currentTimeMillis()<it.expires}
    @JvmStatic fun start(context:Context):PrinterDiscoverySnapshot {
        if(!PrinterTransportPolicy.allowsSubmission(UsbPrinterEndpoint.PROTOCOL))return disabled("usb:disabled")
        val now=System.currentTimeMillis();val id="usb:"+UUID.randomUUID().toString()
        if(!supported(context))return PrinterDiscoverySnapshot(false,id,"UNSUPPORTED","USB_HOST_UNSUPPORTED","此手机不支持USB主机模式",now,now,now+120000,emptyList(),emptyList())
        val manager=UsbTsplPrinter.manager(context);val owner=DevicePrintBridge.deviceId(context)
        val devices=manager.deviceList.values.filter{UsbTsplPrinter.isGe540(it)}.take(32)
        val targets=devices.associate{device->
            val endpoint=try{UsbTsplPrinter.shape(device);UsbTsplPrinter.endpoint(device,manager,owner).uri}catch(_:Exception){null}
            UUID.randomUUID().toString() to Target(device.deviceName,endpoint)
        }
        val added=Session(id,now,targets)
        synchronized(this){sessions.values.forEach{it.canceled=true};sessions.clear();sessions[id]=added}
        return snapshot(context,id)
    }
    @JvmStatic fun cancel(context:Context,scanId:String):PrinterDiscoverySnapshot {
        session(scanId)?.canceled=true
        return snapshot(context,scanId)
    }
    @JvmStatic fun snapshot(context:Context,scanId:String):PrinterDiscoverySnapshot {
        if(!PrinterTransportPolicy.allowsSubmission(UsbPrinterEndpoint.PROTOCOL))return disabled(scanId)
        val current=session(scanId)
        val now=System.currentTimeMillis()
        if(current==null)return PrinterDiscoverySnapshot(true,scanId,"ERROR","DISCOVERY_EXPIRED","搜索结果已过期，请重新搜索",now,now,now,emptyList(),emptyList())
        if(current.canceled)return PrinterDiscoverySnapshot(true,scanId,"CANCELED","DISCOVERY_CANCELED","已取消搜索",current.started,current.started,current.expires,emptyList(),emptyList())
        val manager=UsbTsplPrinter.manager(context);val owner=DevicePrintBridge.deviceId(context)
        val rows=current.targets.map { (id,target) ->
            val device=manager.deviceList[target.deviceName]
            if(device==null||!UsbTsplPrinter.isGe540(device))candidate(id,"LOST","USB_DEVICE_DISCONNECTED","打印机已断开，请重新搜索")
            else try {
                UsbTsplPrinter.shape(device)
                val endpoint=if(manager.hasPermission(device))UsbTsplPrinter.endpoint(device,manager,owner).uri else null
                if(target.knownEndpoint!=null&&endpoint!=null&&target.knownEndpoint!=endpoint)candidate(id,"LOST","USB_DEVICE_DISCONNECTED","打印机连接已变化，请重新搜索")
                else candidate(id,"READY",if(endpoint==null)"USB_PERMISSION_REQUIRED" else null,if(endpoint==null)"选择后请允许USB访问" else null,endpoint)
            }catch(error:Exception){candidate(id,"ERROR",(error as? UsbPrinterException)?.code?:"USB_INTERFACE_UNSUPPORTED","无法读取GE540，请重新连接并授权")}
        }
        return PrinterDiscoverySnapshot(true,scanId,"COMPLETE",startedAtMs=current.started,deadlineAtMs=current.started,
            expiresAtMs=current.expires,candidates=rows,warnings=if(rows.isEmpty())listOf("USB_PRINTER_NOT_CONNECTED") else emptyList())
    }
    private fun candidate(id:String,state:String,reason:String?=null,message:String?=null,endpoint:String?=null)=
        PrinterDiscoveryCandidate(id,"Deli GE540 USB","Deli GE540",model="GE540",protocol=UsbPrinterEndpoint.PROTOCOL,
            endpointUri=endpoint,state=state,reason=reason,message=message,advertisedFormats=listOf("application/vnd.tspl"))
    @JvmStatic fun probe(context:Context,scanId:String,candidateId:String,widthMm:Double,heightMm:Double):Map<String,Any?> {
        if(!PrinterTransportPolicy.allowsSubmission(UsbPrinterEndpoint.PROTOCOL))return mapOf(
            "supported" to false,"success" to false,"scanId" to scanId,"candidateId" to candidateId,
            "reason" to PrinterTransportPolicy.USB_DISABLED_REASON,"message" to PrinterTransportPolicy.NETWORK_REQUIRED)
        fun failed(code:String,message:String)=mapOf("supported" to true,"success" to false,"scanId" to scanId,"candidateId" to candidateId,"reason" to code,"message" to message)
        try {
            try{UsbPrinterEndpoint.requirePaper(widthMm,heightMm)}catch(_:IllegalArgumentException){return failed("USB_PAPER_UNSUPPORTED","GE540当前支持80×80毫米热敏标签")}
            val current=session(scanId) ?: return failed("DISCOVERY_EXPIRED","搜索结果已过期，请重新搜索")
            if(current.canceled)return failed("DISCOVERY_CANCELED","已取消搜索")
            val target=current.targets[candidateId] ?: return failed("CANDIDATE_LOST","未找到本次搜索的打印机")
            val manager=UsbTsplPrinter.manager(context)
            var device=manager.deviceList[target.deviceName] ?: return failed("USB_DEVICE_DISCONNECTED","打印机已断开，请重新连接")
            UsbTsplPrinter.shape(device)
            if(!manager.hasPermission(device)) {
                if(Looper.myLooper()==Looper.getMainLooper())return failed("USB_PERMISSION_REQUIRED","请从前台打印机设置中允许USB访问")
                val latch=CountDownLatch(1);val action=context.packageName+".USB_PRINTER_PERMISSION."+UUID.randomUUID().toString()
                val receiver=object:BroadcastReceiver(){override fun onReceive(c:Context,intent:Intent){if(intent.action==action)latch.countDown()}}
                if(Build.VERSION.SDK_INT>=33)context.registerReceiver(receiver,IntentFilter(action),Context.RECEIVER_NOT_EXPORTED)
                else @Suppress("DEPRECATION") context.registerReceiver(receiver,IntentFilter(action))
                val pending=PendingIntent.getBroadcast(context,0,Intent(action).setPackage(context.packageName),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                var answered=false
                try {
                    manager.requestPermission(device,pending)
                    val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45)
                    while(!current.canceled&&System.currentTimeMillis()<current.expires&&System.nanoTime()<deadline) {
                        if(latch.await(250,TimeUnit.MILLISECONDS)){answered=true;break}
                    }
                }finally {context.unregisterReceiver(receiver);pending.cancel()}
                if(current.canceled)return failed("DISCOVERY_CANCELED","已取消搜索")
                if(System.currentTimeMillis()>=current.expires)return failed("DISCOVERY_EXPIRED","搜索结果已过期，请重新搜索")
                device=manager.deviceList[target.deviceName] ?: return failed("USB_DEVICE_DISCONNECTED","打印机已断开，请重新连接")
                if(!manager.hasPermission(device))return failed(if(answered)"USB_PERMISSION_DENIED" else "USB_PERMISSION_TIMEOUT",if(answered)"USB访问未获允许，请重新选择并允许" else "USB授权等待超时，请重新选择打印机")
            }
            UsbTsplPrinter.shape(device)
            val endpoint=UsbTsplPrinter.endpoint(device,manager,DevicePrintBridge.deviceId(context))
            synchronized(current) {
                if(target.knownEndpoint!=null&&target.knownEndpoint!=endpoint.uri)return failed("USB_DEVICE_DISCONNECTED","打印机连接已变化，请重新搜索")
                if(current.canceled||System.currentTimeMillis()>=current.expires)return failed("DISCOVERY_EXPIRED","搜索已失效，请重新搜索")
                target.knownEndpoint=endpoint.uri
            }
            return mapOf("supported" to true,"success" to true,"scanId" to scanId,"candidateId" to candidateId,
                "endpointUri" to endpoint.uri,"protocol" to UsbPrinterEndpoint.PROTOCOL,"printerName" to "Deli GE540",
                "verificationScope" to "DISCOVERY_ONLY","capabilities" to mapOf("documentFormats" to listOf("image/png"),"paperWidthMm" to 80,"paperHeightMm" to 80))
        }catch(error:Exception){return failed((error as? UsbPrinterException)?.code?:"USB_PROBE_FAILED",(error as? UsbPrinterException)?.message?:"无法检查GE540，请重新连接并授权")}
    }
}
