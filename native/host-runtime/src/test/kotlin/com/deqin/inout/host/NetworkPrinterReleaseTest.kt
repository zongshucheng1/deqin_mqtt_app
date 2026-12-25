package com.deqin.inout.host

import android.content.ContextWrapper
import com.deqin.inout.host.android.PrinterDiscoveryBridge
import com.deqin.inout.host.android.UsbPrinterDiscovery
import com.deqin.inout.host.android.UsbTsplPrinter
import com.deqin.inout.host.printing.PrinterTransportPolicy
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class NetworkPrinterReleaseTest {
    // No Android services exist in these JVM tests: touching USB/permissions would fail.
    private val context=ContextWrapper(null)

    @Test fun usbDiscoveryAndProbeAreDisabledBeforeAccessingAndroidServices(){
        val first=UsbPrinterDiscovery.start(context)
        assertFalse(first.supported);assertEquals("UNSUPPORTED",first.state);assertTrue(first.candidates.isEmpty())
        assertEquals(PrinterTransportPolicy.USB_DISABLED_REASON,first.reason)
        val snapshot=UsbPrinterDiscovery.snapshot(context,"usb:old")
        assertEquals("usb:old",snapshot.scanId);assertEquals("UNSUPPORTED",snapshot.state)
        assertEquals("UNSUPPORTED",UsbPrinterDiscovery.cancel(context,"usb:old").state)
        val probe=UsbPrinterDiscovery.probe(context,"usb:old","old-candidate",80.0,80.0)
        assertEquals(false,probe["supported"]);assertEquals(false,probe["success"])
        assertEquals(PrinterTransportPolicy.USB_DISABLED_REASON,probe["reason"])
    }
    @Test fun exportedUsbDiscoveryBridgeAlsoReturnsUnsupported(){
        val first=JsonParser.parseString(PrinterDiscoveryBridge.startUsbPrinterDiscovery(context)).asJsonObject
        assertFalse(first["supported"].asBoolean);assertEquals("UNSUPPORTED",first["state"].asString)
        val probe=JsonParser.parseString(PrinterDiscoveryBridge.probeDiscoveredPrinter(context,"usb:old","candidate",80.0,80.0)).asJsonObject
        assertFalse(probe["success"].asBoolean)
        assertEquals(PrinterTransportPolicy.USB_DISABLED_REASON,probe["reason"].asString)
    }
    @Test fun directUsbSubmitFailsBeforeIdentityRenderingOrTransport(){
        var called=false
        try {
            UsbTsplPrinter.submit(context,"malformed",byteArrayOf(),JsonObject(),1,80.0,80.0){called=true}
            fail("USB transport must be disabled")
        }catch(error:IllegalArgumentException){assertEquals(PrinterTransportPolicy.NETWORK_REQUIRED,error.message)}
        assertFalse(called)
    }
}
