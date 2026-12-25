package com.deqin.inout.host.android

import android.content.Context
import android.annotation.SuppressLint
import com.deqin.inout.host.core.json

/** Settings-only discovery is independent of HostSecrets, leases and execution evidence. */
object PrinterDiscoveryBridge {
    // The manager stores applicationContext only; it never retains an Activity.
    @SuppressLint("StaticFieldLeak")
    @Volatile private var discovery:NsdPrinterDiscovery?=null
    private fun manager(context:Context):NsdPrinterDiscovery=synchronized(this){
        discovery ?: NsdPrinterDiscovery(context.applicationContext).also{discovery=it}
    }
    @JvmStatic fun startPrinterDiscovery(context:Context,timeoutMs:Int):String=json.toJson(manager(context).start(timeoutMs))
    @JvmStatic fun startUsbPrinterDiscovery(context:Context):String=json.toJson(UsbPrinterDiscovery.start(context))
    @JvmStatic fun getPrinterDiscovery(context:Context,scanId:String):String=json.toJson(if(scanId.startsWith("usb:"))UsbPrinterDiscovery.snapshot(context,scanId) else manager(context).snapshot(scanId))
    @JvmStatic fun cancelPrinterDiscovery(context:Context,scanId:String):String=json.toJson(if(scanId.startsWith("usb:"))UsbPrinterDiscovery.cancel(context,scanId) else manager(context).cancel(scanId))
    @JvmStatic fun probeDiscoveredPrinter(context:Context,scanId:String,candidateId:String,widthMm:Double,heightMm:Double):String=
        json.toJson(if(scanId.startsWith("usb:"))UsbPrinterDiscovery.probe(context,scanId,candidateId,widthMm,heightMm) else manager(context).probe(scanId,candidateId,widthMm,heightMm))
}
