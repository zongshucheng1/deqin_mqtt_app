package com.deqin.inout.host.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.deqin.inout.host.core.json
import com.deqin.inout.host.core.HostDiagnostics
import com.deqin.inout.host.core.HostHealth
import com.deqin.inout.host.core.HostCaptureScope
import com.deqin.inout.host.core.EvidenceScope

/** Simple static surface callable from UTS. Token/config payloads must not enter analytics/logs. */
object HostBridge {
    @Volatile internal var state = "STOPPED"
    @Volatile internal var bootId: String? = null
    @Volatile internal var serviceActive=false
    @Volatile internal var lastDiagnostic=""
    @Volatile internal var activeRuntime:HostRuntime?=null
    @Volatile internal var lastHealth:HostHealth?=null
    internal fun diagnostic(value:String) {
        if(value in setOf("STARTING","RUNNING","STOPPED"))state=value
        lastDiagnostic=when {
            value.startsWith("HOST_AUTHORIZATION_PAUSED") -> "主机授权或会话已失效，请停止执行后重新登录并配置。"
            value.startsWith("MQTT_DISCONNECTED") -> "设备连接中断，正在重连；恢复后重新核验采集基线。"
            value.startsWith("CAPTURE_PAUSED") -> "采集暂时暂停，请检查服务器授权、采集规则和网络。"
            value.startsWith("PRINT_PAUSED") -> "打印执行暂时暂停，请检查任务状态、设备和主机授权。"
            else -> ""
        }
    }
    /** Call from UTS worker thread: this method fetches secrets directly into native storage. */
    @JvmStatic fun configureFromServer(context: Context, apiUrl: String, sessionToken: String, hostId: String, factoryId: String, clientId: String): String {
        require(clientId.isNotBlank()) { "PLATFORM_CLIENT_ID_REQUIRED" }
        val configuration=HttpBackendClient(apiUrl,clientId) { sessionToken }.runtimeConfiguration(hostId,factoryId)
        return configure(context,json.toJson(configuration))
    }
    @JvmStatic fun configure(context: Context, configurationJson: String): String {
        check(state == "STOPPED" || state == "CONFIGURATION_REQUIRED") { "STOP_HOST_BEFORE_CONFIGURE" }
        val config = json.fromJson(configurationJson,HostConfiguration::class.java)
        require(config.hostId.isNotBlank() && config.factoryId.isNotBlank() && config.accessToken.isNotBlank())
        require(config.externalNetworkDeviceConfirmed) { "CONNECTED_DEVICE_ROLE_NOT_CONFIRMED" }
        EvidenceScope.of(config.apiUrl,config.factoryId,config.hostId)
        val scoped = config.copy(broker = HostCaptureScope.broker(config.rules, config.broker))
        HostSecrets(context.applicationContext).save(scoped)
        lastHealth=null;bootId=null;lastDiagnostic=""
        return "{\"supported\":true}"
    }
    @JvmStatic fun start(activity: Activity): String {
        if(Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            return "{\"supported\":true,\"started\":false,\"reason\":\"NOTIFICATION_PERMISSION_REQUIRED\"}"
        require(HostSecrets(activity).load() != null) { "HOST_NOT_CONFIGURED" }
        activity.startForegroundService(Intent(activity,HostService::class.java))
        return "{\"supported\":true,\"started\":true}"
    }
    @JvmStatic fun stop(context: Context): String { context.stopService(Intent(context,HostService::class.java)); return "{\"supported\":true}" }
    @JvmStatic fun status(context: Context): String {
        val details=activeRuntime?.status() ?: run {
            val config=try { HostSecrets(context).load() }catch(_:Exception){null}
            val health=lastHealth ?: HostHealth(config?.broker!=null && config.rules.any(HostCaptureScope::owns)).also { it.stopped() }
            LegacyEvidenceIsolation.observe(context,health)
            try { if(config==null) HostDiagnostics.snapshot(null,null,emptyList(),emptyList(),null,health)
                else SqliteEvidenceStore(context,config).use { store->HostDiagnostics.snapshot(config.hostId,config.factoryId,config.rules,config.printerResourceKeys,store,health) } }
            catch(_:Exception){health.fault("EVIDENCE","EVIDENCE_STORE_READ_FAILED");HostDiagnostics.snapshot(config?.hostId,config?.factoryId,config?.rules.orEmpty(),config?.printerResourceKeys.orEmpty(),null,health)}
        }
        return json.toJson(mapOf("supported" to true,"state" to state,"running" to serviceActive,"bootId" to bootId,"lastError" to lastDiagnostic,
            "needsResume" to context.getSharedPreferences("inout_host_runtime",Context.MODE_PRIVATE).getBoolean("needsResume",false),
            "capabilities" to mapOf("dryingCapture" to true,"peelingCapture" to false,"ippA4" to true,"ippVerifiedMedia" to true,"rawTcp" to false),
            "binding" to details.binding,"connection" to details.connection,"evidence" to details.evidence,"leases" to details.leases,"faults" to details.faults))
    }
    @JvmStatic fun clearCredentials(context: Context) { context.stopService(Intent(context,HostService::class.java)); HostSecrets(context).clear();lastHealth=null;bootId=null }
}
