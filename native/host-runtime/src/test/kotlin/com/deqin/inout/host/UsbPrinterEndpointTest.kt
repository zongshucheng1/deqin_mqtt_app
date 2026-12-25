package com.deqin.inout.host

import com.deqin.inout.host.printing.UsbPrinterEndpoint
import org.junit.Assert.*
import org.junit.Test

class UsbPrinterEndpointTest {
    private val owner="app_0123456789abcdef"
    private fun rejected(block:()->Unit){try{block();fail("Must reject")}catch(_:IllegalArgumentException){}}
    @Test fun serialProducesOpaqueStableTargetBoundToInstallation(){
        val target=UsbPrinterEndpoint.fromSerial(owner,"unit-serial-123")
        assertEquals(target,UsbPrinterEndpoint.parse(target.uri))
        assertFalse(target.uri.contains("unit-serial"))
        assertEquals(target,UsbPrinterEndpoint.fromSerial(owner,"unit-serial-123"))
        target.requireOwner(owner)
        rejected{target.requireOwner("app_anotherinstallation")}
    }
    @Test fun rejectsOtherHardwareOwnerEscapesAndNonCanonicalHashes(){
        val hash="a".repeat(64)
        listOf("usb://2867-152e/$owner/$hash","usb://2867-152d/../$hash","usb://2867-152d/$owner/${hash.uppercase()}",
            "usb://2867-152d/$owner/$hash?x=1","usb://2867-152d/$owner/$hash/","usb://user@2867-152d/$owner/$hash").forEach{value->rejected{UsbPrinterEndpoint.parse(value)}}
        rejected{UsbPrinterEndpoint.fromSerial(owner,"")}
        rejected{UsbPrinterEndpoint.fromSerial("someone", "serial")}
    }
    @Test fun initiallyOnlyAcceptsConfirmedSquarePaper(){
        UsbPrinterEndpoint.requirePaper(80.0,80.0)
        rejected{UsbPrinterEndpoint.requirePaper(80.0,80.4)}
        rejected{UsbPrinterEndpoint.requirePaper(Double.NaN,80.0)}
        rejected{UsbPrinterEndpoint.requirePaper(210.0,297.0)}
    }
}
