package com.deqin.inout.host.android

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.deqin.inout.host.core.*
import com.deqin.inout.host.printing.IppTransport
import java.util.UUID

class HostService : Service() {
    private var runtime: HostRuntime? = null
    private var store: SqliteEvidenceStore? = null
    private val channel = "deqin_host_execution"
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(channel,"出入库采集与打印",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        if(runtime != null) return START_NOT_STICKY
        val config = try { HostSecrets(this).load() } catch(_: Exception) { null }
        if(config == null || !config.externalNetworkDeviceConfirmed) { HostBridge.state = "CONFIGURATION_REQUIRED"; stopSelf(); return START_NOT_STICKY }
        val stopIntent = Intent(this,HostService::class.java).setAction("STOP")
        val stop = PendingIntent.getService(this,1,stopIntent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this,channel).setContentTitle("出入库固定主机运行中")
            .setContentText("采集设备与网络打印；点击停止可暂停新任务")
            .setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true)
            .addAction(Notification.Action.Builder(null,"停止",stop).build()).build()
        if(Build.VERSION.SDK_INT >= 29) startForeground(1031,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1031,notification)
        HostBridge.serviceActive=true
        val identity = HostIdentity(config.hostId,UUID.randomUUID().toString(),config.factoryId)
        HostBridge.bootId = identity.bootId
        getSharedPreferences("inout_host_runtime",Context.MODE_PRIVATE).edit().putBoolean("needsResume",false).apply()
        try {
            store = SqliteEvidenceStore(this,config)
            runtime = HostRuntime(config,identity,store!!,HttpBackendClient(config.apiUrl,config.clientId) { config.accessToken },
                IppTransport { paper->LanPrinterConnections.client(this,paper) }) {
                HostBridge.diagnostic(it)
            }.also { HostBridge.activeRuntime=it;HostBridge.lastHealth=it.health;it.start() }
        } catch(_:Exception) { HostBridge.lastDiagnostic="主机配置无法启用，请停止后重新获取服务器配置。";stopSelf() }
        // Explicit recovery only: do not promise restart after force-stop or OS restrictions.
        return START_NOT_STICKY
    }
    // This overload is a framework override on Android 15 and later.
    @Suppress("unused","UNUSED_PARAMETER") fun onTimeout(startId: Int, fgsType: Int) { HostBridge.state = "SYSTEM_TIMEOUT";HostBridge.lastHealth?.fault("HOST","SYSTEM_TIMEOUT");stopSelf() }
    override fun onTimeout(startId: Int) { HostBridge.state = "SYSTEM_TIMEOUT";HostBridge.lastHealth?.fault("HOST","SYSTEM_TIMEOUT");stopSelf() }
    override fun onDestroy() { HostBridge.activeRuntime=null;runtime?.close(); runtime = null; store?.close(); store = null; HostBridge.state = "STOPPED";HostBridge.serviceActive=false; super.onDestroy() }
}

/** On boot/package update, only notify. A foreground authorized user resumes the host. */
class HostBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context,intent: Intent) {
        if(intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED)) return
        context.getSharedPreferences("inout_host_runtime",Context.MODE_PRIVATE).edit().putBoolean("needsResume",true).apply()
    }
}
