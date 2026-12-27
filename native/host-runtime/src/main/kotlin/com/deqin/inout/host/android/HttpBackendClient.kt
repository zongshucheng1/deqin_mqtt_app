package com.deqin.inout.host.android

import com.deqin.inout.host.core.*
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Apply the same backend rules to authenticated API requests and relative label tickets. */
internal fun isAllowedBackendBase(base: URI): Boolean {
    val host = base.host ?: return false
    if (base.rawUserInfo != null || base.rawQuery != null || base.rawFragment != null ||
        (base.port != -1 && base.port !in 1..65535)) return false
    if (base.scheme == "https") return true
    if (base.scheme != "http") return false
    if (host == "127.0.0.1" || host == "10.0.2.2") return true
    // The production LAN proxy has a path prefix. Relative label tickets use its trailing-slash form.
    if (base.rawAuthority == "192.168.51.99" &&
        (base.rawPath == "/prod-api" || base.rawPath == "/prod-api/")) return true
    if (!base.rawPath.isNullOrEmpty() && base.rawPath != "/") return false
    val octets = host.split('.').map { part ->
        val n = part.toIntOrNull() ?: return false
        if (n !in 0..255 || n.toString() != part) return false
        n
    }
    return octets.size == 4 && (octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) ||
        (octets[0] == 192 && octets[1] == 168))
}

class HttpBackendClient(private val baseUrl: String, private val clientId: String, private val token: () -> String) : BackendClient {
    private var hostVersion: Int? = null
    @Volatile var contactObserver:((Boolean,String?)->Unit)?=null
    init { require(isAllowedBackendBase(URI(baseUrl))) { "HTTPS_API_REQUIRED" } }
    private fun readBounded(stream: InputStream?, limit: Int): String {
        if (stream == null) return ""
        return stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limit) throw BackendProtocolException(502, "RESPONSE_TOO_LARGE")
                output.write(buffer, 0, count)
            }
            output.toString("UTF-8")
        }
    }
    private fun reasonCode(parsed: JsonElement?): String? = try {
        parsed?.takeIf { it.isJsonObject }?.asJsonObject?.get("errorCode")?.asString
            ?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,79}")) }
    } catch (_: Exception) { null }
    private fun call(method: String, path: String, body: Any? = null, absentCode: String? = null): JsonElement? {
        val connection = URL(baseUrl.trimEnd('/') + "/inout" + path).openConnection() as HttpURLConnection
        connection.requestMethod = method; connection.connectTimeout = 10_000; connection.readTimeout = 20_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Authorization", "Bearer ${token()}"); connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("clientid",clientId)
        try {
            if (body != null) { connection.doOutput = true; connection.outputStream.use { it.write(json.toJson(body).toByteArray(Charsets.UTF_8)) } }
            val status = connection.responseCode
            if(status !in 200..299) {
                val error = readBounded(connection.errorStream, 8192)
                val parsed = try { JsonParser.parseString(error) } catch (_: Exception) { null }
                val reason = reasonCode(parsed)
                val explicitAbsence = method == "GET" && status == 404 && absentCode != null && reason == absentCode &&
                    parsed?.isJsonObject == true && parsed.asJsonObject["code"]?.toString() == "404"
                if (explicitAbsence) { contactObserver?.invoke(true, null); return null }
                throw BackendProtocolException(status, reason ?: "HTTP_$status")
            }
            val text = readBounded(connection.inputStream, 2_000_000)
            val parsed = try { JsonParser.parseString(text) } catch (_: Exception) {
                throw BackendProtocolException(502, "INVALID_RESPONSE")
            }
            if (!parsed.isJsonObject) throw BackendProtocolException(502, "INVALID_RESPONSE")
            val envelope = parsed.asJsonObject
            if (envelope["code"]?.toString() != "200" || !envelope.has("data"))
                throw BackendProtocolException(502, "INVALID_RESPONSE")
            contactObserver?.invoke(true,null)
            return envelope["data"].takeUnless { it.isJsonNull }
        } catch(error:Exception) {
            contactObserver?.invoke(false,if(error is BackendProtocolException) "HTTP_${error.statusCode}" else error.javaClass.simpleName);throw error
        } finally { connection.disconnect() }
    }
    fun devicePrepare(body:Map<String,Any?>):com.google.gson.JsonObject = call("POST","/device-print/prepare",body)!!.asJsonObject
    fun deviceReport(id:String,body:Map<String,Any?>):Int {
        require(id.matches(Regex("[0-9]+")))
        return call("POST","/device-print/$id/report",body)!!.asJsonObject["version"].asInt
    }
    fun devicePending(factoryId:String,deviceId:String):com.google.gson.JsonObject {
        require(factoryId.matches(Regex("[0-9]+"))&&deviceId.matches(Regex("[A-Za-z0-9_-]{16,64}")))
        return call("GET","/device-print/pending?factoryId=$factoryId&deviceId=$deviceId")!!.asJsonObject
    }
    fun runtimeConfiguration(hostId: String, factoryId: String): HostConfiguration {
        val configuration = call("GET","/hosts/${URLEncoder.encode(hostId,"UTF-8")}/runtime?factoryId=${URLEncoder.encode(factoryId,"UTF-8")}&captureWarehouse=DRYING") ?: error("HOST_NOT_AUTHORIZED")
        val parsed=json.fromJson(configuration,HostConfiguration::class.java)
        val rules=configuration.asJsonObject["rules"].asJsonArray.map { node ->
            val row=node.asJsonObject; val mapping=row["mapping"]?.asJsonObject
            fun field(name:String)=mapping?.get(name)?.takeUnless { it.isJsonNull }?.asString
            CaptureRule(row["ruleId"].asString,row["version"].asInt,row["deviceId"].asString,row["streamId"].asString,
                row["topic"].asString,row["verified"].asBoolean,row["warehouse"].asString,"10",field("epochField"),field("sequenceField"))
        }
        return parsed.copy(apiUrl=baseUrl,accessToken=token(),hostId=hostId,factoryId=factoryId,clientId=clientId,rules=rules)
    }
    override fun bindHost(identity:HostIdentity) {
        val hosts=call("GET","/hosts?factoryId=${URLEncoder.encode(identity.factoryId,"UTF-8")}")?.asJsonArray ?: error("HOST_LIST_MISSING")
        val host=hosts.firstOrNull { it.asJsonObject["hostId"].asString==identity.hostId }?.asJsonObject ?: error("HOST_NOT_REGISTERED")
        val response=call("POST","/hosts",mapOf("factoryId" to identity.factoryId,"hostCode" to host["hostCode"].asString,
            "hostName" to host["hostName"].asString,"bootId" to identity.bootId,"appVersion" to "1.0.0-native",
            "expectedVersion" to host["version"].asInt))?.asJsonObject ?: error("HOST_BIND_FAILED")
        require(response["hostId"].asString==identity.hostId && response["bootId"].asString==identity.bootId)
        hostVersion=response["version"].asInt
    }
    override fun heartbeat(identity:HostIdentity) {
        fun send() {
            val version=hostVersion ?: error("HOST_NOT_BOUND")
            val response=call("POST","/hosts/heartbeat",body(identity).apply { put("version",version);put("appVersion","1.0.0-native") })?.asJsonObject ?: error("HOST_HEARTBEAT_MISSING")
            require(response["bootId"].asString==identity.bootId);hostVersion=response["version"].asInt
        }
        try { send() } catch(error:BackendProtocolException) {
            if(error.statusCode!=409)throw error
            // An accepted heartbeat response can be lost. Read only this host's current generation;
            // never register/take over another boot as a side effect of an ordinary heartbeat.
            val hosts=call("GET","/hosts?factoryId=${URLEncoder.encode(identity.factoryId,"UTF-8")}")?.asJsonArray ?: throw error
            val current=hosts.firstOrNull { it.asJsonObject["hostId"].asString==identity.hostId }?.asJsonObject ?: throw error
            if(current["bootId"]?.asString!=identity.bootId || current["enabled"]?.asInt!=1)throw BackendProtocolException(409,"HOST_BOOT_CHANGED_OR_DISABLED")
            hostVersion=current["version"].asInt;send()
        }
    }
    private fun body(identity: HostIdentity, lease: Lease? = null) = linkedMapOf<String,Any>("hostId" to identity.hostId, "bootId" to identity.bootId,
        "factoryId" to identity.factoryId).apply { if (lease != null) { put("leaseId",lease.leaseId); put("fencingToken",lease.fencingToken); put("resourceType",lease.resourceType); put("resourceKey",lease.resourceKey) } }
    override fun claim(identity: HostIdentity, type: String, resourceKey: String): Lease = json.fromJson(call("POST", "/hosts/leases/claim", body(identity).apply { put("resourceType",type); put("resourceKey",resourceKey) }), Lease::class.java)
    override fun renew(identity: HostIdentity, lease: Lease): Lease = json.fromJson(call("POST", "/hosts/leases/renew", body(identity,lease)), Lease::class.java)
    override fun validateLease(identity: HostIdentity, lease: Lease) = call("POST", "/hosts/leases/validate", body(identity,lease))?.asJsonObject?.get("valid")?.asBoolean == true
    override fun submitEvent(identity: HostIdentity, lease: Lease, event: CaptureEvent): String {
        require(event.deliverySequence > 0 && event.deliveryBootId == identity.bootId &&
            event.deliveryLeaseId == lease.leaseId && event.deliveryFence == lease.fencingToken) { "STALE_LOCAL_DELIVERY" }
        val payload = body(identity,lease).apply {
            put("requestKey",event.eventKey); put("ruleId",event.ruleId); put("ruleVersion",event.ruleVersion)
            put("deliverySequence",event.deliverySequence.toString())
            put("topic",event.topic); put("payload",JsonParser.parseString(event.rawPayload)); put("baseline",event.baseline)
            event.occurredAtMs?.let { put("occurredAtMs",it) }
        }
        return call("POST", "/ingest-events", payload)?.asJsonObject?.get("status")?.asString ?: error("MISSING_EVENT_RESULT")
    }
    override fun eventResult(identity: HostIdentity, key: String): String? = call("GET", "/ingest-events/by-key/${URLEncoder.encode(key,"UTF-8")}?factoryId=${identity.factoryId}", absentCode = "EVENT_NOT_COMMITTED")?.asJsonObject?.get("status")?.asString
    override fun eventResult(identity: HostIdentity, key: String, ruleId: String): String? = call("GET",
        "/ingest-events/by-key/${URLEncoder.encode(key,"UTF-8")}?factoryId=${identity.factoryId}&ruleId=${URLEncoder.encode(ruleId,"UTF-8")}",
        absentCode="EVENT_NOT_COMMITTED")?.asJsonObject?.get("status")?.asString
    override fun claimPrint(identity: HostIdentity, lease: Lease): PrintJob? = call("POST", "/print-jobs/claim", body(identity,lease))?.let { json.fromJson(it,PrintJob::class.java) }
    override fun reportPrint(identity: HostIdentity, attempt: Attempt): Int = call("POST", "/print-jobs/${attempt.job.jobId}/report", body(identity,attempt.lease).apply {
        put("claimToken", attempt.job.claimToken); put("expectedVersion",attempt.job.version); put("submissionKey",attempt.submissionKey)
        put("phase",attempt.phase); put("status",attempt.status); attempt.receipt?.let { put("receipt",it) }; attempt.error?.let { put("error",it) }
    })?.asJsonObject?.get("version")?.asInt ?: error("MISSING_PRINT_VERSION")
    override fun claimCommand(identity: HostIdentity,lease: Lease): DeviceCommand? = call("POST","/device-commands/claim",body(identity,lease))?.let { json.fromJson(it,DeviceCommand::class.java) }
    override fun commandStatus(identity:HostIdentity,commandId:String):String?=call("GET","/device-commands/${URLEncoder.encode(commandId,"UTF-8")}?factoryId=${URLEncoder.encode(identity.factoryId,"UTF-8")}")?.asJsonObject?.get("status")?.asString
    override fun reportCommand(identity: HostIdentity,lease: Lease,command: DeviceCommand): Int = call("POST","/device-commands/${command.commandId}/report",body(identity,lease).apply {
        put("expectedVersion",command.version); put("status",command.status); command.error?.let { put("error",it) }
    })?.asJsonObject?.get("version")?.asInt ?: error("MISSING_COMMAND_VERSION")
}
