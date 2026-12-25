package com.deqin.inout.host.printing

import java.net.InetAddress
import java.net.Inet6Address
import org.junit.Assert.*
import org.junit.Test

class PrinterDiscoveryEndpointTest {
    private val address=InetAddress.getByName("192.168.1.23")
    private fun attrs(rp:String="ipp/print")=mapOf("rp" to rp.toByteArray(),"ty" to "Brother DCP-T426W".toByteArray(),"UUID" to "test-only-uuid".toByteArray(),"pdl" to "image/pwg-raster,image/jpeg".toByteArray())
    private fun endpoint(rp:String="ipp/print",type:String="_ipp._tcp.",port:Int=8631)=DiscoveredPrinterEndpoint.from("Test printer",type,address,port,attrs(rp))
    private fun rejected(code:String,body:()->Unit){try{body();fail("Expected $code")}catch(e:PrinterDiscoveryException){assertEquals(code,e.reason)}}
    @Test fun srvPortAndTxtResourcePathAreUsedExactly(){assertEquals("ipp://192.168.1.23:8631/ipp/print",endpoint().endpointUri)}
    @Test fun ippsDoesNotInventAnotherProtocolOrPort(){assertEquals("ipps://192.168.1.23:443/queues/Office",endpoint("queues/Office","_ipps._tcp",443).endpointUri)}
    @Test fun escapedSlashCaseAndInteriorSlashesRemainDistinct(){assertEquals("/Q/a%2Fb//c",endpoint("Q/a%2Fb//c").rawPath);assertNotEquals(endpoint("Q/a%2Fb").endpointUri,endpoint("Q/a/b").endpointUri)}
    @Test fun advertisedRootRemainsRoot(){assertEquals("ipp://192.168.1.23:8631/",endpoint("/").endpointUri)}
    @Test fun utf8AndSpacesAreEncodedOnceWithoutDoubleEncoding(){assertEquals("/queues/%E6%B5%8B%E8%AF%95%20A%2FB",endpoint("queues/测试 A%2FB").rawPath)}
    @Test fun missingResourcePathCannotGuessAQueue(){rejected("PRINTER_ENDPOINT_INCOMPLETE"){DiscoveredPrinterEndpoint.from("p","_ipp._tcp",address,631,emptyMap())}}
    @Test fun invalidPathsNeverBecomeNetworkTargets(){listOf("","//remote/q","http://remote/q","a?x=1","a#x","a\\b","a\u0000b","a%0ab","a%xy").forEach { rp->rejected("PRINTER_PATH_INVALID"){endpoint(rp)}}}
    @Test fun malformedUtf8IsRejected(){rejected("PRINTER_ENDPOINT_INCOMPLETE"){DiscoveredPrinterEndpoint.from("p","_ipp._tcp",address,631,mapOf("rp" to byteArrayOf(0xc3.toByte(),0x28)))}}
    @Test fun invalidPortsAndOtherServiceTypesAreRejected(){for(port in listOf(0,-1,65536))rejected("PRINTER_ENDPOINT_INCOMPLETE"){endpoint(port=port)};rejected("PRINTER_SERVICE_UNSUPPORTED"){endpoint(type="_printer._tcp")}}
    @Test fun publicLoopbackMulticastAndUnspecifiedAreRejected(){listOf("127.0.0.1","0.0.0.0","224.0.0.251","8.8.8.8","::1","::","ff02::fb","2001:db8::1").forEach { ip->rejected("PRINTER_ADDRESS_UNSUPPORTED"){DiscoveredPrinterEndpoint.from("p","_ipp._tcp",InetAddress.getByName(ip),631,attrs())}}}
    @Test fun ipv6ScopeIsRetainedInBracketedUri(){val raw=InetAddress.getByName("fe80::1234").address;val scoped=Inet6Address.getByAddress(null,raw,7);val target=DiscoveredPrinterEndpoint.from("p","_ipp._tcp",scoped,631,attrs("q%2F1"));assertTrue(target.endpointUri.startsWith("ipp://["));assertTrue(target.endpointUri.contains("%257]:631/q%2F1"));assertTrue(DiscoveredPrinterEndpoint.numericUri("http",scoped,631,target.rawPath,false).contains("%7]"))}
    @Test fun unscopedLinkLocalIsNotSilentlyAssignedAnInterface(){rejected("PRINTER_IPV6_SCOPE_REQUIRED"){DiscoveredPrinterEndpoint.from("p","_ipp._tcp",InetAddress.getByName("fe80::1"),631,attrs())}}
    @Test fun ipv6UlaWorksWithoutScope(){assertTrue(DiscoveredPrinterEndpoint.from("p","_ipp._tcp",InetAddress.getByName("fd12::1"),631,attrs()).endpointUri.startsWith("ipp://[fd12:"))}
    @Test fun endpointCannotExceedBackendStorageLimit(){rejected("PRINTER_PATH_INVALID"){endpoint("a".repeat(500))}}
    @Test fun legalKeyOnlyTxtFlagsDoNotBreakAValidPrinterEndpoint(){
        val txt=attrs("ipp/print").toMutableMap<String,ByteArray?>()
        txt["Color"]=null;txt["Duplex"]=null;txt["vendor-flag"]=null
        val printer=DiscoveredPrinterEndpoint.from("Brother DCP-T426W","_ipp._tcp",address,631,txt)
        assertEquals("ipp://192.168.1.23:631/ipp/print",printer.endpointUri)
        assertEquals("Brother DCP-T426W",printer.model)
        assertEquals(listOf("image/pwg-raster","image/jpeg"),printer.advertisedFormats)
    }
    @Test fun keyOnlyRequiredResourcePathIsIncompleteRatherThanAnArrayException(){
        rejected("PRINTER_ENDPOINT_INCOMPLETE"){
            DiscoveredPrinterEndpoint.from("p","_ipp._tcp",address,631,mapOf("rp" to null,"flag" to null))
        }
    }
    @Test fun nullFlagsDoNotBypassTxtSizeLimits(){
        val txt=mutableMapOf<String,ByteArray?>("rp" to "ipp/print".toByteArray(),"flag" to null,"oversize" to ByteArray(16385))
        rejected("PRINTER_ENDPOINT_INCOMPLETE"){DiscoveredPrinterEndpoint.from("p","_ipp._tcp",address,631,txt)}
    }
    @Test fun httpDotSegmentsAreRejectedWithoutNormalizingOrdinaryDotsEscapesOrSlashes(){
        for(segment in listOf(".","..","%2e","%2E",".%2e","%2e.","%2e%2e","%2E%2e"))
            for(rp in listOf("queue/$segment/print","queue/$segment",segment))
                rejected("PRINTER_PATH_INVALID"){endpoint(rp)}
        for(rp in listOf("/","Q/a%2Fb//C","queue/v1.2/%252e/%2Efile","queue/.../x"))
            assertEquals(if(rp.startsWith('/'))rp else "/$rp",endpoint(rp).rawPath)
    }
}
