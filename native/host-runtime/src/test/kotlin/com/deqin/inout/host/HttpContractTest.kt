package com.deqin.inout.host

import com.deqin.inout.host.android.HttpBackendClient
import com.deqin.inout.host.core.*
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CopyOnWriteArrayList

/** Actual loopback HTTP verifies deployed-controller DTOs, platform headers and string IDs. */
class HttpContractTest {
    data class Request(val method:String,val path:String,val clientId:String?,val authorization:String?,val body:String)
    private fun server(handler:(Request)->Pair<Int,String>,test:(String,MutableList<Request>)->Unit) {
        val requests=CopyOnWriteArrayList<Request>()
        val server=ServerSocket(0);val stopped=AtomicBoolean(false);val failure=AtomicReference<Throwable?>()
        fun line(input:BufferedInputStream):String { val out=ByteArrayOutputStream();var before=-1
            while(true) { val next=input.read();check(next>=0);if(before==13&&next==10)break;out.write(next);before=next }
            return out.toString("UTF-8").removeSuffix("\r") }
        val worker=Thread {
            while(!stopped.get())try { server.accept().use { socket ->
                val input=BufferedInputStream(socket.getInputStream());val start=line(input).split(' ')
                val headers=linkedMapOf<String,String>();while(true) { val header=line(input);if(header.isEmpty())break
                    headers[header.substringBefore(':').lowercase()]=header.substringAfter(':').trim() }
                val length=headers["content-length"]?.toInt() ?: 0;val bytes=ByteArray(length);var offset=0
                while(offset<length) { val count=input.read(bytes,offset,length-offset);check(count>0);offset+=count }
                val request=Request(start[0],start[1],headers["clientid"],headers["authorization"],bytes.toString(Charsets.UTF_8));requests.add(request)
                val(status,body)=handler(request);val result=body.toByteArray(Charsets.UTF_8)
                socket.getOutputStream().use { output -> output.write("HTTP/1.1 $status Result\r\nContent-Type: application/json\r\nContent-Length: ${result.size}\r\nConnection: close\r\n\r\n".toByteArray());output.write(result);output.flush() }
            } } catch(error:Throwable) { if(!stopped.get()) { failure.set(error);stopped.set(true) } }
        }.apply { isDaemon=true;start() }
        try { test("http://127.0.0.1:${server.localPort}",requests);failure.get()?.let { throw AssertionError("Loopback HTTP failed",it) } }
        finally { stopped.set(true);server.close();worker.join(2000) }
    }
    private fun response(data:String)="{\"code\":200,\"data\":$data}"
    @Test fun bootstrapRebindsNewBootAndHeartbeatsWithPlatformClientHeader() {
        server({ req -> when {
            req.path.startsWith("/inout/hosts?") -> 200 to response("[{\"hostId\":\"80\",\"hostCode\":\"host1\",\"hostName\":\"固定主机\",\"version\":4}]")
            req.path=="/inout/hosts" -> 200 to response("{\"hostId\":\"80\",\"bootId\":\"new-boot\",\"version\":5}")
            else -> 200 to response("{\"hostId\":\"80\",\"bootId\":\"new-boot\",\"version\":6}")
        } }) { url,requests ->
            val backend=HttpBackendClient(url,"app-client") { "short-session" };val identity=HostIdentity("80","new-boot","1")
            backend.bindHost(identity);backend.heartbeat(identity)
            assertEquals(3,requests.size)
            assertTrue(requests.all { it.clientId=="app-client" && it.authorization=="Bearer short-session" })
            val registration=JsonParser.parseString(requests[1].body).asJsonObject
            assertEquals(4,registration["expectedVersion"].asInt);assertEquals("new-boot",registration["bootId"].asString)
            assertEquals(5,JsonParser.parseString(requests[2].body).asJsonObject["version"].asInt)
        }
    }
    @Test fun renewAndValidateIncludeExactResourceScopeAndIngestForwardsRawDeltas() {
        val leaseJson="{\"leaseId\":\"92\",\"resourceType\":\"CAPTURE\",\"resourceKey\":\"70:drying\",\"fencingToken\":\"3\",\"expiresAtMs\":\"9999999999999\",\"hostId\":\"80\",\"bootId\":\"b\"}"
        server({ req -> when {
            req.path.endsWith("validate") -> 200 to response("{\"valid\":true}")
            req.path=="/inout/ingest-events" -> 200 to response("{\"status\":\"SNAPSHOT_ONLY\",\"eventId\":null,\"recordId\":null}")
            req.path.contains("by-key") -> 404 to "{\"code\":404,\"errorCode\":\"EVENT_NOT_COMMITTED\"}"
            else -> 200 to response(leaseJson)
        } }) { url,requests ->
            val backend=HttpBackendClient(url,"client") { "token" };val identity=HostIdentity("80","b","1")
            val lease=backend.claim(identity,"CAPTURE","70:drying");backend.renew(identity,lease);assertTrue(backend.validateLease(identity,lease))
            for(request in requests.take(3)) { val body=JsonParser.parseString(request.body).asJsonObject
                assertEquals("CAPTURE",body["resourceType"].asString);assertEquals("70:drying",body["resourceKey"].asString) }
            val event=CaptureEvent("message-key","99",2,"70","drying","SNAPSHOT",null,null,0,"{\"d\":{\"sd\":[0]}}",emptyMap(),null,1000,topic="/drying",baseline=true,deliverySequence=1008,deliveryBootId="b",deliveryLeaseId=lease.leaseId,deliveryFence=lease.fencingToken)
            assertNull(backend.eventResult(identity,event.eventKey,event.ruleId));assertEquals("SNAPSHOT_ONLY",backend.submitEvent(identity,lease,event))
            assertTrue(requests[3].path.endsWith("&ruleId=99"))
            val body=JsonParser.parseString(requests.last().body).asJsonObject
            assertEquals("message-key",body["requestKey"].asString);assertTrue(body["baseline"].asBoolean)
            assertEquals("\"1008\"",body["deliverySequence"].toString())
            assertTrue(body["payload"].isJsonObject);assertFalse(body.has("mergedValues"));assertFalse(body.has("event"))
        }
    }
    @Test fun runtimeMappingIsReadWithoutRequiringRedundantTopLevelAliases() {
        val data="""{"rules":[{"ruleId":"99","version":2,"deviceId":"70","streamId":"drying","topic":"/drying","warehouse":"DRYING","verified":true,"mapping":{"epochField":"epoch","sequenceField":"seq"}}],"broker":null,"printerResourceKeys":["90"],"fileOrigins":["https://minio.test"],"externalNetworkDeviceConfirmed":true}"""
        server({ 200 to response(data) }) { url,requests ->
            val config=HttpBackendClient(url,"app-client") { "token" }.runtimeConfiguration("80","1")
            assertEquals("app-client",config.clientId);assertEquals("80",config.hostId)
            val rule=config.rules.single();assertEquals("70:drying",rule.resourceKey)
            assertEquals("epoch",rule.epochField);assertEquals("seq",rule.sequenceField);assertEquals("10",rule.dimensionDivisor)
            assertTrue(requests.single().path.contains("captureWarehouse=DRYING"))
        }
    }
    @Test fun lostHeartbeatResponseRecoversVersionOnlyForSameEnabledBoot() {
        var serverVersion=4;var lost=false
        server({ req -> when {
            req.path.startsWith("/inout/hosts?") -> 200 to response("[{\"hostId\":\"80\",\"hostCode\":\"host1\",\"hostName\":\"主机\",\"version\":$serverVersion,\"bootId\":\"b\",\"enabled\":1}]")
            req.path=="/inout/hosts" -> { serverVersion=5;200 to response("{\"hostId\":\"80\",\"bootId\":\"b\",\"version\":5}") }
            else -> { val version=JsonParser.parseString(req.body).asJsonObject["version"].asInt
                if(version!=serverVersion)409 to "{\"code\":409,\"errorCode\":\"VERSION_CONFLICT\"}"
                else { serverVersion++;if(!lost) { lost=true;200 to "not-a-response" } else 200 to response("{\"bootId\":\"b\",\"version\":$serverVersion}") }
            }
        } }) { url,requests ->
            val backend=HttpBackendClient(url,"client") { "token" };val identity=HostIdentity("80","b","1");backend.bindHost(identity)
            try { backend.heartbeat(identity);fail("lost response should remain unconfirmed") } catch(_:Exception) { }
            backend.heartbeat(identity);assertEquals(7,serverVersion)
            val versions=requests.filter { it.path=="/inout/hosts/heartbeat" }.map { JsonParser.parseString(it.body).asJsonObject["version"].asInt }
            assertEquals(listOf(5,5,6),versions)
        }
    }
    @Test fun heartbeatConflictDoesNotRebindAnotherBoot() {
        var registered=false
        server({ req -> when {
            req.path.startsWith("/inout/hosts?") -> 200 to response("[{\"hostId\":\"80\",\"hostCode\":\"host1\",\"hostName\":\"主机\",\"version\":99,\"bootId\":\"${if(registered) "another-boot" else "b"}\",\"enabled\":1}]")
            req.path=="/inout/hosts" -> { registered=true;200 to response("{\"hostId\":\"80\",\"bootId\":\"b\",\"version\":5}") }
            else -> 409 to "{\"code\":409,\"errorCode\":\"VERSION_CONFLICT\"}"
        } }) { url,requests ->
            val backend=HttpBackendClient(url,"client") { "token" };val identity=HostIdentity("80","b","1");backend.bindHost(identity)
            try { backend.heartbeat(identity);fail() } catch(error:BackendProtocolException) { assertEquals("HOST_BOOT_CHANGED_OR_DISABLED",error.reasonCode) }
            assertEquals(1,requests.count { it.path=="/inout/hosts" && it.method=="POST" })
        }
    }
    @Test fun malformedSuccessCannotBecomeAnEmptyQueueOrSuccessfulBackendContact() {
        val bodies=listOf("", "null", "[]", "{}", "<html>gateway</html>", "{\"code\":200}",
            "{\"data\":null}", "{\"code\":0,\"data\":null}", "{\"code\":\"200\",\"data\":null}")
        for (body in bodies) server({ 200 to body }) { url,_ ->
            var contact:Boolean?=null
            val backend=HttpBackendClient(url,"client") { "synthetic-session" }
            backend.contactObserver={ success,_->contact=success }
            try {
                backend.claimPrint(HostIdentity("80","b","1"), Lease("1","PRINT","90",1,9999999999999,"80","b"))
                fail("Malformed response must retain execution uncertainty")
            } catch(error:BackendProtocolException) { assertEquals(502,error.statusCode) }
            assertEquals(false,contact)
        }
        server({ 200 to response("null") }) { url,_ ->
            var contact:Boolean?=null
            val backend=HttpBackendClient(url,"client") { "synthetic-session" }
            backend.contactObserver={success,_->contact=success}
            assertNull(backend.claimPrint(HostIdentity("80","b","1"), Lease("1","PRINT","90",1,9999999999999,"80","b")))
            assertEquals(true,contact)
        }
    }
    @Test fun genericNotFoundNeverAuthorizesEventSubmissionOrPretendsNoPrintWork() {
        for (body in listOf("<html>not found</html>", "{\"code\":404}", "{\"code\":404,\"errorCode\":\"OTHER_RESOURCE_MISSING\"}")) {
            server({ 404 to body }) { url,requests ->
                val backend=HttpBackendClient(url,"client") { "synthetic-session" }
                val store=MemoryEvidence()
                store.saveEvent(CaptureEvent("pending-key","99",1,"70","drying","SNAPSHOT",null,null,0,"{}",emptyMap(),null,System.currentTimeMillis(),topic="/drying",deliverySequence=1,deliveryBootId="b"))
                try { CaptureEngine(store).drain(HostIdentity("80","b","1"),Lease("1","CAPTURE","70:drying",1,9999999999999,"80","b"),backend,CaptureRule("99",1,"70","drying","/drying",true));fail() }
                catch(error:BackendProtocolException){ assertEquals(404,error.statusCode) }
                assertEquals(1,requests.size);assertEquals("GET",requests.single().method)
                assertEquals(1,store.pendingEvents().size)
            }
        }
        server({ 404 to "{\"code\":404,\"errorCode\":\"EVENT_NOT_COMMITTED\"}" }) { url,_ ->
            try { HttpBackendClient(url,"client") { "synthetic-session" }.claimPrint(HostIdentity("80","b","1"),Lease("1","PRINT","90",1,9999999999999,"80","b"));fail() }
            catch(error:BackendProtocolException){assertEquals(404,error.statusCode)}
        }
    }
}
