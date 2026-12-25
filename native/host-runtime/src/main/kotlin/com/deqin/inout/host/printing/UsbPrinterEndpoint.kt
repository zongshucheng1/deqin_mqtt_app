package com.deqin.inout.host.printing

import com.deqin.inout.host.core.sha256

/** A USB target belongs to one APP installation and one permission-protected printer serial. */
data class UsbPrinterEndpoint(val ownerDeviceId:String,val serialSha256:String) {
    init {
        require(OWNER.matches(ownerDeviceId)) { "USB_PRINTER_OWNER_INVALID" }
        require(HASH.matches(serialSha256)) { "USB_PRINTER_IDENTITY_INVALID" }
    }
    val uri:String get()="usb://2867-152d/$ownerDeviceId/$serialSha256"
    fun requireOwner(localDeviceId:String) { require(ownerDeviceId==localDeviceId) { "USB_PRINTER_BELONGS_TO_ANOTHER_DEVICE" } }
    companion object {
        const val VENDOR_ID=0x2867
        const val PRODUCT_ID=0x152d
        const val PROTOCOL="USB_TSPL"
        private val OWNER=Regex("app_[A-Za-z0-9_-]{16,60}")
        private val HASH=Regex("[a-f0-9]{64}")
        private val URI=Regex("usb://2867-152d/(app_[A-Za-z0-9_-]{16,60})/([a-f0-9]{64})")
        fun parse(value:String):UsbPrinterEndpoint {
            val match=URI.matchEntire(value) ?: throw IllegalArgumentException("USB_PRINTER_ENDPOINT_INVALID")
            return UsbPrinterEndpoint(match.groupValues[1],match.groupValues[2])
        }
        fun fromSerial(owner:String,serial:String):UsbPrinterEndpoint {
            require(serial.isNotBlank()&&serial.length<=256) { "USB_PRINTER_SERIAL_UNAVAILABLE" }
            return UsbPrinterEndpoint(owner,sha256(serial.toByteArray(Charsets.UTF_8)))
        }
        fun requirePaper(widthMm:Double,heightMm:Double) {
            require(widthMm.isFinite()&&heightMm.isFinite()&&widthMm==80.0&&heightMm==80.0) { "USB_PAPER_UNSUPPORTED" }
        }
    }
}
