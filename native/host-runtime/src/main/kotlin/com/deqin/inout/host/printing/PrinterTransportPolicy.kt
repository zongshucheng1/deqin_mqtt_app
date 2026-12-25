package com.deqin.inout.host.printing

/** This release accepts network printers; old USB evidence remains readable. */
object PrinterTransportPolicy {
    const val USB_DISABLED_REASON = "USB_PRINTING_DISABLED"
    const val NETWORK_REQUIRED = "本版本仅支持网络打印机，请重新选择网络打印机"
    fun allowsSubmission(protocol: String): Boolean = protocol == "IPP" || protocol == "IPPS"
    fun requireSubmission(protocol: String) {
        require(allowsSubmission(protocol)) { NETWORK_REQUIRED }
    }
}
