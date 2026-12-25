package com.deqin.inout.host.android

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.deqin.inout.host.core.RemoteReceipt
import com.deqin.inout.host.core.sha256
import com.deqin.inout.host.printing.*
import com.google.gson.JsonObject
import java.io.IOException

class UsbPrinterException(val code:String,message:String):IOException(message)

/** No permission prompts, driver installation, status commands or automatic resubmission. */
object UsbTsplPrinter {
    data class ConnectionShape(val usbInterface:UsbInterface,val out:UsbEndpoint)
    fun manager(context:Context):UsbManager=context.applicationContext.getSystemService(UsbManager::class.java)
        ?: throw UsbPrinterException("USB_HOST_UNSUPPORTED","此手机不支持USB主机模式")
    fun isGe540(device:UsbDevice)=device.vendorId==UsbPrinterEndpoint.VENDOR_ID&&device.productId==UsbPrinterEndpoint.PRODUCT_ID
    fun shape(device:UsbDevice):ConnectionShape {
        if(!isGe540(device))throw UsbPrinterException("USB_DEVICE_UNSUPPORTED","仅支持得力GE540")
        val matches=(0 until device.interfaceCount).map{device.getInterface(it)}.filter{
            it.interfaceClass==UsbConstants.USB_CLASS_PRINTER && it.interfaceSubclass==1
        }.flatMap { iface -> (0 until iface.endpointCount).map{iface.getEndpoint(it)}.filter{
            it.type==UsbConstants.USB_ENDPOINT_XFER_BULK&&it.direction==UsbConstants.USB_DIR_OUT
        }.map{ConnectionShape(iface,it)} }
        if(matches.size!=1)throw UsbPrinterException("USB_INTERFACE_UNSUPPORTED","无法确认GE540的USB打印接口")
        return matches.single()
    }
    fun endpoint(device:UsbDevice,manager:UsbManager,owner:String):UsbPrinterEndpoint {
        if(!manager.hasPermission(device))throw UsbPrinterException("USB_PERMISSION_REQUIRED","请先在打印机设置中允许USB访问")
        val serial=try{device.serialNumber}catch(_:SecurityException){null}
        if(serial.isNullOrBlank())throw UsbPrinterException("USB_SERIAL_UNAVAILABLE","无法读取打印机唯一标识，请重新连接并授权")
        return UsbPrinterEndpoint.fromSerial(owner,serial)
    }
    fun submit(context:Context,target:String,png:ByteArray,thermalLabel:JsonObject,copies:Int,
        widthMm:Double,heightMm:Double,onSending:()->Unit):RemoteReceipt {
        PrinterTransportPolicy.requireSubmission(UsbPrinterEndpoint.PROTOCOL)
        val owner=DevicePrintBridge.deviceId(context)
        val selected=UsbPrinterEndpoint.parse(target).also{it.requireOwner(owner)}
        UsbPrinterEndpoint.requirePaper(widthMm,heightMm)
        val usb=manager(context)
        val candidates=usb.deviceList.values.filter{isGe540(it)&&usb.hasPermission(it)}.filter{
            try{endpoint(it,usb,owner)==selected}catch(_:Exception){false}
        }
        if(candidates.size!=1)throw UsbPrinterException("USB_DEVICE_DISCONNECTED","请连接并授权本机已选择的GE540打印机")
        val device=candidates.single();val connectionShape=shape(device)
        // Both renderer validation and the entire finite payload complete before send intent.
        val payload=TsplLabelEncoder.encodeArgb640(Thermal80LabelRenderer.render(png,thermalLabel),copies)
        val digest=sha256(payload)
        val connection=usb.openDevice(device) ?: throw UsbPrinterException("USB_DEVICE_OPEN_FAILED","无法打开GE540，请检查OTG连接及USB授权")
        var claimed=false
        try {
            claimed=connection.claimInterface(connectionShape.usbInterface,false)
            if(!claimed)throw UsbPrinterException("USB_DEVICE_BUSY","打印机正被其他应用使用，请关闭其他打印应用后重试")
            val current=usb.deviceList[device.deviceName]
            if(current==null||!usb.hasPermission(current)||endpoint(current,usb,owner)!=selected)
                throw UsbPrinterException("USB_DEVICE_DISCONNECTED","打印机连接已变化，未继续发送")
            UsbBulkWriter.write(payload.size,onSending){offset,count,timeout->connection.bulkTransfer(connectionShape.out,payload,offset,count,timeout)}
            return RemoteReceipt(null,null,null,"标签数据已发送，请核对出纸",deliveryKind="USB_BYTES",
                bytesSent=payload.size,payloadSha256=digest,targetEndpoint=selected.uri)
        }finally {
            if(claimed)try{connection.releaseInterface(connectionShape.usbInterface)}catch(_:Exception){}
            connection.close()
        }
    }
}
