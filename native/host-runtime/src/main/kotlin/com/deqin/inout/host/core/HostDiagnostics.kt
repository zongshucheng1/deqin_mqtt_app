package com.deqin.inout.host.core

/** Optional storage diagnostic; the execution-store contract remains unchanged. */
interface LegacyEvidenceState { fun legacyEvidenceIsolated(): Boolean }

data class HostFault(val scope:String,val code:String,val occurredAtMs:String,val resourceKey:String?=null)
data class HostConnection(val backend:String,val mqtt:String,val lastHeartbeatAtMs:String?,val lastServerContactAtMs:String?,val lastMessageAtMs:String?)
data class StreamDiagnostic(val ruleId:String,val deviceId:String,val streamId:String,val warehouse:String,val verified:Boolean,
    val stateStatus:String?,val requiresBaseline:Boolean?,val lastMessageAtMs:String?)
data class BindingDiagnostic(val configured:Boolean,val hostId:String?,val factoryId:String?,val deviceStreams:List<StreamDiagnostic>,val printerIds:List<String>)
data class EvidenceDiagnostic(val pendingEventCount:Int?,val unsettledPrintCount:Int?,val countsAvailable:Boolean,val scope:String="LOCAL_EVIDENCE_CURRENT_BINDING")
data class LeaseDiagnostic(val resourceType:String,val resourceKey:String,val status:String,val expiresAtMs:String?,val observedAtMs:String?,val errorCode:String?)
data class HostDiagnosticSnapshot(val binding:BindingDiagnostic,val connection:HostConnection,val evidence:EvidenceDiagnostic,
    val leases:List<LeaseDiagnostic>,val faults:List<HostFault>)

/** Observed process health. No credentials, payloads, claim tokens or inferred server queue totals. */
class HostHealth(private val hasBroker:Boolean,private val clock:()->Long=System::currentTimeMillis) {
    private var backend="UNKNOWN";private var mqtt=if(hasBroker) "CONNECTING" else "NOT_CONFIGURED"
    private var heartbeat:Long?=null;private var serverContact:Long?=null
    private val faults=linkedMapOf<String,HostFault>()
    @Synchronized fun backendContact(success:Boolean,code:String?=null) {
        backend=if(success) "CONNECTED" else "ERROR"
        if(success){serverContact=clock();clear("BACKEND")}else fault("BACKEND",code ?: "BACKEND_REQUEST_FAILED")
    }
    @Synchronized fun heartbeatSucceeded(){heartbeat=clock()}
    @Synchronized fun diagnostic(value:String) {
        when {
            value=="MQTT_CONNECTING" -> mqtt=if(mqtt=="CONNECTED"||mqtt=="RECONNECTING") "RECONNECTING" else "CONNECTING"
            value=="MQTT_CONNECTED" -> {mqtt="CONNECTED";clear("MQTT")}
            value.startsWith("MQTT_DISCONNECTED") -> {mqtt="RECONNECTING";fault("MQTT","MQTT_DISCONNECTED")}
            value.startsWith("HOST_AUTHORIZATION_PAUSED") -> fault("HOST","HOST_AUTHORIZATION_PAUSED")
        }
    }
    @Synchronized fun fault(scope:String,code:String,resourceKey:String?=null) {
        // Error messages can contain URLs or signed query strings. Only bounded codes cross the bridge.
        val safe=code.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,80}")) } ?: "OPERATION_FAILED"
        val key="$scope:${resourceKey.orEmpty()}";val prior=faults[key]
        if(prior?.code!=safe)faults[key]=HostFault(scope,safe,clock().toString(),resourceKey)
    }
    @Synchronized fun clear(scope:String,resourceKey:String?=null){faults.remove("$scope:${resourceKey.orEmpty()}")}
    @Synchronized fun stopped(){backend="STOPPED";mqtt=if(hasBroker) "STOPPED" else "NOT_CONFIGURED"}
    @Synchronized fun connection(lastMessage:Long?)=HostConnection(backend,mqtt,heartbeat?.toString(),serverContact?.toString(),lastMessage?.toString())
    @Synchronized fun faults()=faults.values.toList()
}

object HostDiagnostics {
    fun snapshot(hostId:String?,factoryId:String?,rules:List<CaptureRule>,printers:List<String>,store:EvidenceStore?,health:HostHealth,
        leaseViews:List<LeaseDiagnostic> = emptyList(),clock:()->Long=System::currentTimeMillis):HostDiagnosticSnapshot {
        var available=store!=null&&hostId!=null&&factoryId!=null;var pending:Int?=null;var unsettled:Int?=null
        val states=mutableMapOf<String,SignalState>()
        if(store!=null&&available)try {
            if(store is LegacyEvidenceState && store.legacyEvidenceIsolated()) {
                available=false
                health.fault("EVIDENCE_LEGACY","LEGACY_EVIDENCE_ISOLATED")
            } else health.clear("EVIDENCE_LEGACY")
            HostCaptureScope.localRules(rules).forEach { rule->store.state(rule.ruleId)?.let { states[rule.ruleId]=it } }
            val ruleIds=HostCaptureScope.localRules(rules).map { it.ruleId }.toSet()
            if(available) {
                pending=store.pendingEvents().count { it.ruleId in ruleIds }
                unsettled=store.attempts().count { it.lease.hostId==hostId &&
                (it.reportPending || it.status in setOf("PREPARING","SENDING","SUBMITTED","UNKNOWN")) }+store.unsettledTestPrintCount(hostId!!)
            }
            health.clear("EVIDENCE")
        }catch(_:Exception){available=false;pending=null;unsettled=null;health.fault("EVIDENCE","EVIDENCE_STORE_READ_FAILED")}
        val binding=BindingDiagnostic(hostId!=null&&factoryId!=null,hostId,factoryId,rules.map { rule->
            val state=states[rule.ruleId]
            StreamDiagnostic(rule.ruleId,rule.deviceId,rule.streamId,rule.warehouse,rule.verified,
                if(rule.warehouse=="PEELING") "EXTERNAL_INGESTION" else if(state!=null&&state.ruleVersion!=rule.version) "RULE_CHANGED" else state?.status,
                state?.let { it.requiresBaseline||it.ruleVersion!=rule.version },state?.lastMessageAtMs?.toString())
        },printers.toList())
        val expected=HostCaptureScope.localRules(rules).map { "CAPTURE" to it.resourceKey }+printers.map { "PRINT" to it }
        val now=clock()
        val views=expected.distinct().map { (type,key)->
            val observed=leaseViews.firstOrNull { it.resourceType==type&&it.resourceKey==key }
            if(observed==null)LeaseDiagnostic(type,key,"NOT_ACQUIRED",null,null,null)
            else if(observed.status=="LOCAL_VALID" && observed.expiresAtMs?.toLongOrNull()?.let { it<=now }==true)observed.copy(status="EXPIRED")
            else if(observed.status=="LOCAL_VALID" && observed.expiresAtMs?.toLongOrNull()?.let { it<=now+5_000 }==true)observed.copy(status="UNAVAILABLE",errorCode="LEASE_EXPIRING")
            else observed
        }
        return HostDiagnosticSnapshot(binding,health.connection(states.values.mapNotNull { it.lastMessageAtMs }.maxOrNull()),
            EvidenceDiagnostic(pending,unsettled,available),views,health.faults())
    }
}
