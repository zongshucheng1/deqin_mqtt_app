package com.deqin.inout.host

import com.deqin.inout.host.android.VerifiedDocumentFetcher
import com.deqin.inout.host.android.warehouseLabelUri
import com.deqin.inout.host.core.sha256
import java.net.ServerSocket
import java.net.InetAddress
import java.util.concurrent.FutureTask
import org.junit.Assert.*
import org.junit.Test

class WarehouseLabelDownloadTest {
    private val path = "inout/labels/download/" + "a".repeat(43)

    @Test fun resolvesTicketsUnderApiPrefixAndPreservesAbsoluteLinks() {
        assertEquals("https://factory.example/prod-api/$path", warehouseLabelUri("https://factory.example/prod-api",path).toString())
        val lan = "http://192.168.1.22:8080"
        assertEquals("$lan/$path", warehouseLabelUri(lan, path).toString())
        for (base in listOf("http://8.8.8.8", "http://192.168.1.22:65536", "http://user@10.0.0.2")) {
            assertTrue(runCatching { warehouseLabelUri(base, path) }.isFailure)
        }
        val legacy = "https://oss.example/label.png?signature=test"
        assertEquals(legacy,warehouseLabelUri("https://factory.example/prod-api",legacy).toString())
        for(invalid in listOf("//other.example/$path","/$path","../$path","$path?x=y")) {
            assertTrue(runCatching { warehouseLabelUri("https://factory.example/prod-api",invalid) }.isFailure)
        }
    }

    @Test fun downloadsVerifiedBytesAndRejectsAnAlreadyRevokedTicket() {
        val png = byteArrayOf(1,2,3)
        ServerSocket(0,2,InetAddress.getByName("127.0.0.1")).use { server ->
            val serve = FutureTask<Unit> {
                for(status in listOf("200 OK","404 Not Found")) server.accept().use { socket ->
                    socket.soTimeout=3000
                    val request=socket.getInputStream().bufferedReader()
                    assertEquals("GET /prod-api/$path HTTP/1.1",request.readLine())
                    while(!request.readLine().isNullOrEmpty()) { /* consume request headers */ }
                    val bytes=if(status.startsWith("200")) png else byteArrayOf()
                    val out=socket.getOutputStream()
                    out.write("HTTP/1.1 $status\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(bytes)
                    out.flush()
                }
            }
            Thread(serve).apply { isDaemon=true;start() }
            val fetcher = VerifiedDocumentFetcher(emptySet(),apiBase="http://127.0.0.1:${server.localPort}/prod-api")
            assertArrayEquals(png,fetcher.fetch(path,sha256(png)))
            assertEquals("LABEL_DOWNLOAD_HTTP_404",runCatching { fetcher.fetch(path,sha256(png)) }.exceptionOrNull()?.message)
            serve.get(5,java.util.concurrent.TimeUnit.SECONDS)
        }
    }
}
