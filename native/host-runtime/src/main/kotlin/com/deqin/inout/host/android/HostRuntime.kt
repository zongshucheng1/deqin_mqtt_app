package com.deqin.inout.host.android

import com.deqin.inout.host.core.*
import com.deqin.inout.host.printing.IppTransport
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One serialized native runtime; JS lifetimes never own execution. */
class HostRuntime(private val config: HostConfiguration, private val identity: HostIdentity,
    private val store: EvidenceStore, private val backend: BackendClient,
    private val printerTransport:PrinterTransport=IppTransport(), private val diagnostic: (String) -> Unit) : AutoCloseable {
    private val localRules = HostCaptureScope.localRules(config.rules)
    private val localBroker = HostCaptureScope.broker(config.rules, config.broker)
    val health=HostHealth(localBroker!=null)
    private val serial = Executors.newSingleThreadScheduledExecutor()
    private val mqttWorker = Executors.newSingleThreadExecutor()
    private val capture = CaptureEngine(store, identity.bootId)
    private val commands = CommandExecutor(identity,store,backend)
    private val print = PrintExecutor(identity,store,backend,printerTransport,VerifiedDocumentFetcher(config.fileOrigins,apiBase=config.apiUrl))
    private val leases = LeaseCoordinator(identity,backend)
    private var mqtt: Mqtt311? = null
    @Volatile private var stopped = false
    private var bound=false
    private var lastHeartbeat=0L
    private fun emit(value:String){health.diagnostic(value);diagnostic(value)}
    fun status()=HostDiagnostics.snapshot(config.hostId,config.factoryId,config.rules,config.printerResourceKeys,store,health,leases.diagnostics())
    fun start() {
        capture.purgeExpired()
        if(backend is HttpBackendClient)backend.contactObserver=health::backendContact
        serial.scheduleWithFixedDelay({ tick() },0,10,TimeUnit.SECONDS)
        emit("STARTING")
    }
    private fun startMqtt() {
        localBroker?.let { broker ->
            val enabled = localRules
            require(broker.topics.toSet() == enabled.map { it.topic }.toSet()) { "BROKER_TOPIC_RULE_MISMATCH" }
            mqtt = Mqtt311(broker, {
                serial.submit { enabled.forEach(capture::reconnect); emit("MQTT_CONNECTED_BASELINE_REQUIRED") }.get()
            }, { topic,payload,retained,duplicate ->
                serial.submit {
                    for (rule in enabled.filter { it.topic == topic }) {
                        val lease = lease("CAPTURE",rule.resourceKey)
                        lease.requireCurrent(identity,System.currentTimeMillis())
                        capture.receive(rule,topic,payload,retained,lease,duplicate)
                        // Broker ACK follows durable evidence, HTTP result is retried by tick on loss.
                    }
                }.get()
            },::emit)
            mqttWorker.execute { mqtt?.run() }
        }
    }
    private fun lease(type: String, resource: String): Lease {
        return leases.acquire(type,resource)
    }
    private fun tick() {
        if(stopped) return
        try {
            capture.purgeExpired()
            if(!bound) { backend.bindHost(identity);bound=true;startMqtt();emit("RUNNING") }
            if(System.currentTimeMillis()-lastHeartbeat>30_000) { backend.heartbeat(identity);lastHeartbeat=System.currentTimeMillis();health.heartbeatSucceeded();health.clear("HOST") }
        } catch(e:Exception) { emit("HOST_AUTHORIZATION_PAUSED:${e.javaClass.simpleName}");health.fault("HOST",if(e is BackendProtocolException) "HTTP_${e.statusCode}" else e.javaClass.simpleName);return }
        for(rule in localRules) try {
            val lease=lease("CAPTURE",rule.resourceKey)
            capture.drain(identity,lease,backend,rule)
            commands.observe(rule.ruleId,lease)
            backend.claimCommand(identity,lease)?.let { command -> commands.execute(command,lease) { topic,payload -> mqtt?.publish(topic,payload) ?: error("MQTT_NOT_CONNECTED") } }
            health.clear("CAPTURE",rule.resourceKey)
        } catch(e: Exception) { if(e is BackendProtocolException && e.statusCode in setOf(403,409))leases.invalidate("CAPTURE",rule.resourceKey);health.fault("CAPTURE",if(e is BackendProtocolException) "HTTP_${e.statusCode}" else e.javaClass.simpleName,rule.resourceKey);emit("CAPTURE_PAUSED:${e.javaClass.simpleName}") }
        print.recover()
        for(resource in config.printerResourceKeys) try {
            val lease = lease("PRINT",resource)
            backend.claimPrint(identity,lease)?.let { val attempt=print.execute(it,lease);if(attempt.status in setOf("FAILED","UNKNOWN")){leases.invalidate("PRINT",resource);health.fault("PRINT","PRINT_${attempt.status}",resource)}else health.clear("PRINT",resource) }
        } catch(e: Exception) { if(e is BackendProtocolException && e.statusCode in setOf(403,409))leases.invalidate("PRINT",resource);health.fault("PRINT",if(e is BackendProtocolException) "HTTP_${e.statusCode}" else e.javaClass.simpleName,resource);emit("PRINT_PAUSED:${e.javaClass.simpleName}") }
    }
    override fun close() { stopped = true; mqtt?.close(); mqttWorker.shutdownNow(); serial.shutdownNow();health.stopped();emit("STOPPED") }
}
