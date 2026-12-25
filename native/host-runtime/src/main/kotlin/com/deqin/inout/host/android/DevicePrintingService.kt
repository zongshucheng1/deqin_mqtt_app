package com.deqin.inout.host.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.google.gson.JsonParser
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Only a designated machine-entry printing device runs this service. No machine capture is started. */
class DevicePrintingService:Service() {
    private val worker=Executors.newSingleThreadScheduledExecutor()
    @Volatile private var stopped=false
    override fun onCreate(){
        super.onCreate()
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("inout-device-print","机器入库自动打印",NotificationManager.IMPORTANCE_LOW))
        startForeground(12012,Notification.Builder(this,"inout-device-print").setContentTitle("入库自动打印已开启").setContentText("本设备正在处理指定仓库的新入库标签").setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build())
        worker.scheduleWithFixedDelay({if(!stopped)tick()},0,3,TimeUnit.SECONDS)
    }
    private fun tick(){try {
        val raw=getSharedPreferences("inout_device_print_service_v1",MODE_PRIVATE).getString("configuration",null) ?: return stopSelf()
        val config=JsonParser.parseString(raw).asJsonObject
        val scope=config["context"].asJsonObject
        val token=SessionBridge.getSessionToken(this);if(token.isBlank())return stopSelf()
        val api=config["apiUrl"].asString;val client=config["clientId"].asString
        val pending=HttpBackendClient(api,client){token}.devicePending(scope["factoryId"].asString,scope["deviceId"].asString)
        if(!pending["machinePrintingEnabled"].asBoolean)return stopSelf()
        for(row in pending["jobs"].asJsonArray){
            if(stopped||SessionBridge.getSessionToken(this)!=token)break
            val request=scope.deepCopy().apply{addProperty("jobId",row.asJsonObject["id"].asString)}
            try{DevicePrintBridge.print(this,api,client,request.toString())}catch(_:Exception){ /* Poll only this existing job; never create another job or reprint. */ }
        }
    }catch(_:Exception){ /* Connection outages preserve the server and local send evidence. */ }}
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int)=START_NOT_STICKY
    override fun onDestroy(){stopped=true;worker.shutdownNow();super.onDestroy()}
    override fun onBind(intent:Intent?):IBinder?=null
}
