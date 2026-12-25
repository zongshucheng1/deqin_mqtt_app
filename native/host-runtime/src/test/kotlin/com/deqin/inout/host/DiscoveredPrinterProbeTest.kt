package com.deqin.inout.host.printing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Inet6Address
import java.net.URL
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

/** Injected wire transport: no LAN traffic and never any Print-Job or renderer call. */
class DiscoveredPrinterProbeTest {
    private fun endpoint(rp:String="queues/a%2Fb//C",type:String="_ipp._tcp")=DiscoveredPrinterEndpoint.from("synthetic",type,
        InetAddress.getByName("192.168.1.2"),8631,mapOf("rp" to rp.toByteArray()))
    private class Wire(url:URL,private val reply:ByteArray,private val http:Int=200):HttpURLConnection(url) {
        val written=ByteArrayOutputStream();var disconnected=false
        override fun connect(){};override fun usingProxy()=false
        override fun disconnect(){disconnected=true}
        override fun getOutputStream()=written
        override fun getResponseCode()=http
        override fun getContentType()="application/ipp"
        override fun getInputStream():ByteArrayInputStream {val bytes=reply.copyOf();val request=written.toByteArray();System.arraycopy(request,4,bytes,4,4);return ByteArrayInputStream(bytes)}
    }
    private fun fixture()=javaClass.getResourceAsStream("/ipp/brother-dcp-t426w-capabilities.ipp")!!.use{it.readBytes()}
    private fun canonicalReply(canonical:String,reportOperations:Boolean=true)=IppCodec.request(0,1,listOf(
        IppCodec.Group(IppCodec.OPERATION,listOf(IppCodec.text("attributes-charset",IppCodec.CHARSET,"utf-8"),
            IppCodec.text("attributes-natural-language",IppCodec.LANGUAGE,"en"))),
        IppCodec.Group(IppCodec.PRINTER,listOf(IppCodec.text("printer-uri-supported",IppCodec.URI,canonical),
            IppCodec.text("document-format-supported",IppCodec.MIME,"application/pdf"),
            IppCodec.text("media-supported",IppCodec.KEYWORD,"iso_a4_210x297mm"),
            IppCodec.bool("printer-is-accepting-jobs",true))+
            if(reportOperations)listOf(IppCodec.integer("operations-supported",2))else emptyList())))
    @Test fun exactRpUsesOnlyGetAttributesAndDoesNotFollowDifferentCanonicalPath(){val calls=ArrayList<Wire>();val result=IppClient().probeDiscovered(endpoint()){url->Wire(url,fixture()).also{calls.add(it)}};assertEquals(1,calls.size);val wire=calls.single();assertEquals("/queues/a%2Fb//C",wire.url.toURI().rawPath);val request=wire.written.toByteArray();assertEquals(0,request[2].toInt());assertEquals(0x0b,request[3].toInt());assertTrue(result.documentFormats.contains("image/pwg-raster"));assertTrue(result.printerUri.endsWith("/queues/a%2Fb//C"));assertTrue(wire.disconnected)}
    @Test fun rootAdvertisementDoesNotTryCommonQueuePaths(){var count=0;IppClient().probeDiscovered(endpoint("/")){url->count++;assertEquals("/",url.path);Wire(url,fixture())};assertEquals(1,count)}
    @Test fun unavailablePaperFailsReadOnlyWithoutRetry(){var count=0;try{IppClient(PaperSpec(37.0,51.0)).probeDiscovered(endpoint()){url->count++;Wire(url,fixture())};fail("unsupported media")}catch(_:IOException){};assertEquals(1,count)}
    @Test fun redirectIsRejectedWithoutFollowingOrChangingProtocol(){var count=0;try{IppClient().probeDiscovered(endpoint()){url->count++;Wire(url,fixture(),302)};fail("redirect")}catch(_:IOException){};assertEquals(1,count)}
    @Test fun tlsFailureDoesNotRetryInCleartext(){val schemes=ArrayList<String>();try{IppClient().probeDiscovered(endpoint(type="_ipps._tcp")){url->schemes.add(url.protocol);throw SSLHandshakeException("synthetic TLS failure")};fail("TLS") }catch(_:IOException){};assertEquals(listOf("https"),schemes)}
    @Test fun existingProbeAlsoUsesInjectedNetworkFactoryAndPreservesFrozenRawPath(){val calls=ArrayList<Wire>();val client=IppClient().withConnectionFactory{url->Wire(url,fixture()).also{calls.add(it)}};client.probe("ipp://192.168.1.2:8631/Q/a%2Fb//C");assertEquals(1,calls.size);assertEquals("/Q/a%2Fb//C",calls.single().url.toURI().rawPath)}
    @Test fun existingProbeIgnoresAnotherQueueOnTheSameHostAndPort(){
        val calls=ArrayList<Wire>()
        val client=IppClient().withConnectionFactory{url->Wire(url,canonicalReply("ipp://192.168.1.2:8631/queueB")).also{calls.add(it)}}
        val capability=client.probe("ipp://192.168.1.2:8631/queueA")
        assertEquals("ipp://192.168.1.2:8631/queueA",capability.printerUri)
        assertEquals(listOf("/queueA"),calls.map{it.url.toURI().rawPath})
    }
    @Test fun canonicalRawPathIsNotDecodedNormalizedOrCaseFolded(){
        val frozen="/Q/a%2Fb//C"
        for(alternative in listOf("/Q/a/b//C","/Q/a%2fb//C","/q/a%2Fb//C","/Q/a%2Fb/C")){
            val calls=ArrayList<Wire>()
            val client=IppClient().withConnectionFactory{url->Wire(url,canonicalReply("ipp://192.168.1.2:8631$alternative")).also{calls.add(it)}}
            assertEquals("ipp://192.168.1.2:8631$frozen",client.probe("ipp://192.168.1.2:8631$frozen").printerUri)
            assertEquals(listOf(frozen),calls.map{it.url.toURI().rawPath})
        }
    }
    @Test fun storedProbeRetainsCompatibilityWhenOperationsAreMissingWithoutFollowingAnotherQueue(){
        val calls=ArrayList<Wire>()
        val client=IppClient().withConnectionFactory{url->Wire(url,canonicalReply("ipp://192.168.1.2:8631/queueB",false)).also{calls.add(it)}}
        assertEquals("ipp://192.168.1.2:8631/queueA",client.probe("ipp://192.168.1.2:8631/queueA").printerUri)
        assertEquals(listOf("/queueA"),calls.map{it.url.toURI().rawPath})
    }
    @Test fun sameIpv6BytesOnDifferentInterfacesCannotRetargetTheFrozenQueue(){
        val bytes=InetAddress.getByName("fe80::1234").address
        val first=Inet6Address.getByAddress(null,bytes,7);val other=Inet6Address.getByAddress(null,bytes,8)
        assertEquals("JDK equality alone does not protect scope",first,other)
        assertFalse(PrinterAddressIdentity.same(first,other))
        assertFalse(PrinterAddressIdentity.same(other,first))
        val calls=ArrayList<Wire>()
        val client=IppClient().withConnectionFactory{url->Wire(url,canonicalReply("ipp://[fe80::1234%258]:8631/queueA")).also{calls.add(it)}}
        val capability=client.probe("ipp://[fe80::1234%257]:8631/queueA")
        assertTrue(capability.printerUri.contains("%257]"))
        assertEquals(1,calls.size);assertTrue(calls.single().url.host.contains("%7"))
        calls.clear()
        try{
            client.status(IppSubmittedJob("ipp://[fe80::1234%257]:8631/queueA",301,"ipp://[fe80::1234%258]:8631/jobs/301",5))
            fail("Job URI on another interface must not be queried")
        }catch(_:IOException){}
        assertEquals(0,calls.size)
    }
    @Test fun equalEffectiveIpv6ScopesRemainTheSameTargetAcrossHostLabelsAndAddressSpelling(){
        val bytes=InetAddress.getByName("fe80::1234").address
        assertTrue(PrinterAddressIdentity.same(Inet6Address.getByAddress("one",bytes,7),Inet6Address.getByAddress("two",bytes,7)))
        assertFalse(PrinterAddressIdentity.same(Inet6Address.getByAddress(null,bytes,0),Inet6Address.getByAddress(null,bytes,7)))
        val calls=ArrayList<Wire>()
        val client=IppClient().withConnectionFactory{url->Wire(url,canonicalReply("ipp://[fe80:0:0:0:0:0:0:1234%257]:8631/queueA")).also{calls.add(it)}}
        assertTrue(client.probe("ipp://[fe80::1234%257]:8631/queueA").printerUri.contains("%257]"))
        assertEquals(1,calls.size)
    }
    @Test fun storedAndJobUriDotSegmentsAreRejectedBeforeAnyHttpConnection(){
        var connections=0
        val client=IppClient().withConnectionFactory{url->connections++;Wire(url,fixture())}
        for(segment in listOf(".","..","%2e","%2E",".%2e","%2e.","%2e%2e","%2E%2e")){
            try{client.probe("ipp://192.168.1.2:8631/queueA/$segment/queueB");fail("dot segment $segment")}catch(_:IOException){}
            try{client.status(IppSubmittedJob("ipp://192.168.1.2:8631/queueA",301,"ipp://192.168.1.2:8631/jobs/$segment/301",5));fail("job dot segment $segment")}catch(_:IOException){}
        }
        assertEquals(0,connections)
    }
    @Test fun permissionFailureIsNotHiddenInsideGenericCapabilityError(){try{IppClient().probeDiscovered(endpoint()){throw SecurityException("synthetic network permission")};fail("permission") }catch(e:SecurityException){assertEquals("synthetic network permission",e.message)}}
}
