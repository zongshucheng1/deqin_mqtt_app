package com.deqin.inout.host.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.deqin.inout.host.printing.*
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore

/** Foreground settings-only NSD. No credentials, durable queue, printing or host service. */
class NsdPrinterDiscovery(context: Context) {
    private val context=context.applicationContext
    private val nsd=this.context.getSystemService(NsdManager::class.java)
    private val connectivity=this.context.getSystemService(ConnectivityManager::class.java)
    private val main=Handler(Looper.getMainLooper())
    private val mainExecutor=Executor { command->main.post(command) }
    private val lock=Any()
    private val probeSlots=Semaphore(2)
    private var active:Scan?=null
    private val queue=ArrayDeque<Work>()
    // API26-33 has no public resolve cancellation. Retain at most this one OS request
    // until its terminal callback, ignoring its results after a generation changes.
    private var inFlight:Work?=null
    private var resolver:NsdManager.ResolveListener?=null
    private val liveListeners=linkedSetOf<Listener>()
    private data class Lan(val network:Network,val links:LinkProperties,val wifi:Boolean)
    private class Scan(val session:PrinterDiscoverySession) {
        val listeners=ArrayList<Listener>()
        val resolved=HashMap<String,Resolved>()
        var multicast:WifiManager.MulticastLock?=null
        var deadline:Runnable?=null
    }
    private class Listener(val callback:NsdManager.DiscoveryListener) {
        @Volatile var submitted=false
        @Volatile var stopRequested=false
        @Volatile var stopped=false
        @Volatile var startFailed=false
        @Volatile var stopFailed=false
        var stopAttempts=0
    }
    private data class Work(val scan:Scan,val ticket:DiscoveryTicket,val service:NsdServiceInfo,val network:Network?,var stopRequested:Boolean=false)
    private data class Resolved(val endpoint:DiscoveredPrinterEndpoint,val network:Network)

    fun start(timeoutMs:Int):PrinterDiscoverySnapshot {
        val scan=Scan(PrinterDiscoverySession(UUID.randomUUID().toString(),System.currentTimeMillis(),timeoutMs.toLong()))
        synchronized(lock){active?.let{it.session.cancel();main.post{cleanup(it)}};active=scan}
        main.post{begin(scan)}
        return scan.session.snapshot()
    }
    fun snapshot(scanId:String):PrinterDiscoverySnapshot=synchronized(lock) {
        val scan=active?.takeIf{it.session.scanId==scanId} ?: return@synchronized missing(scanId)
        if(!scan.session.searching())main.post{cleanup(scan)}
        scan.session.snapshot()
    }
    fun cancel(scanId:String):PrinterDiscoverySnapshot=synchronized(lock) {
        val scan=active?.takeIf{it.session.scanId==scanId} ?: return@synchronized missing(scanId)
        scan.session.cancel();scan.resolved.clear();main.post{cleanup(scan)};scan.session.snapshot()
    }
    fun probe(scanId:String,candidateId:String,width:Double,height:Double,timeoutMs:Int=8000):Map<String,Any?> {
        if(!probeSlots.tryAcquire())return failure(scanId,candidateId,"PRINTER_PROBE_BUSY","正在检测其他设备，请稍后再试")
        try {
            val pair=synchronized(lock){
                val scan=active?.takeIf{it.session.scanId==scanId}
                    ?: throw PrinterDiscoveryException("DISCOVERY_NOT_FOUND","搜索结果已失效，请重新搜索")
                if(scan.session.selectable(candidateId)==null)throw PrinterDiscoveryException("DISCOVERY_STALE","设备已离线、搜索已取消或结果已过期，请重新搜索")
                scan to (scan.resolved[candidateId] ?: throw PrinterDiscoveryException("DISCOVERY_STALE","设备尚未解析完成，请重新搜索"))
            }
            val (scan,target)=pair
            val capabilities=IppClient(PaperSpec(width,height)).probeDiscovered(target.endpoint,timeoutMs.coerceIn(1,8000)) { url->
                // The candidate may be up to120s old: require its original network
                // to still own this exact on-link address immediately before IO.
                LanPrinterConnections.select(context,target.endpoint.address,target.network).openConnection(url,Proxy.NO_PROXY) as HttpURLConnection
            }
            fun uuid(value:String)=value.lowercase(java.util.Locale.US).removePrefix("urn:uuid:")
            if(target.endpoint.printerUuid.isNotEmpty()&&capabilities.printerUuid.isNotEmpty()&&uuid(target.endpoint.printerUuid)!=uuid(capabilities.printerUuid))
                throw PrinterDiscoveryException("PRINTER_IDENTITY_CHANGED","设备公布的标识与实际回复不一致，请重新搜索核对")
            synchronized(lock){
                if(active!==scan || scan.session.selectable(candidateId)?.endpointUri!=target.endpoint.endpointUri)
                    throw PrinterDiscoveryException("DISCOVERY_STALE","搜索或工厂已切换，请重新选择设备")
            }
            return mapOf("supported" to true,"success" to true,"scanId" to scanId,"candidateId" to candidateId,
                "endpointUri" to target.endpoint.endpointUri,"protocol" to target.endpoint.protocol,"printerName" to capabilities.name,
                "observedAtMs" to System.currentTimeMillis(),"paperWidthMm" to width,"paperHeightMm" to height,
                "capabilities" to capabilities,"verificationScope" to "DISCOVERY_ONLY")
        }catch(e:Exception){return failure(scanId,candidateId,if(e is SecurityException)"DISCOVERY_PERMISSION_DENIED" else (e as? PrinterDiscoveryException)?.reason ?: "PRINTER_PROBE_FAILED",
            if(e is SecurityException)"系统阻止访问局域网设备，请检查网络访问权限" else e.message?.take(350) ?: "无法确认设备的打印能力")}
        finally{probeSlots.release()}
    }
    private fun failure(scan:String,id:String,code:String,detail:String)=mapOf("supported" to true,"success" to false,"scanId" to scan,
        "candidateId" to id,"verificationScope" to "DISCOVERY_ONLY","reason" to code,"message" to detail)
    private fun missing(id:String)=PrinterDiscoverySnapshot(scanId=id.take(80),state="ERROR",reason="DISCOVERY_NOT_FOUND",
        message="搜索结果已失效，请重新搜索",startedAtMs=0,deadlineAtMs=0,expiresAtMs=0,candidates=emptyList(),warnings=emptyList())
    private fun lans():List<Lan> = connectivity.allNetworks.mapNotNull{network->
        val caps=connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
        if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return@mapNotNull null
        if(!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))return@mapNotNull null
        val links=connectivity.getLinkProperties(network) ?: return@mapNotNull null
        Lan(network,links,caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
    }.take(4)

    private fun begin(scan:Scan) {
        synchronized(lock){if(active!==scan||!scan.session.searching())return}
        try {
            val networks=lans()
            if(networks.isEmpty()){scan.session.error("LAN_NETWORK_UNAVAILABLE","请连接打印机所在的Wi-Fi或有线局域网后重试");cleanup(scan);return}
            val listenerCount=if(Build.VERSION.SDK_INT>=33)networks.size*2 else 2
            if(synchronized(lock){liveListeners.size}+listenerCount>16){scan.session.error("DISCOVERY_START_FAILED","上次搜索尚未完成清理，请稍后重试");cleanup(scan);return}
            if(networks.any{it.wifi}) {
                scan.multicast=(context.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("deqin-printer-discovery").apply{setReferenceCounted(false);acquire()}
            }
            val deadline=Runnable { synchronized(lock){if(active===scan)scan.session.finish()};cleanup(scan) }
            scan.deadline=deadline;main.postDelayed(deadline,(scan.session.deadlineAtMs-System.currentTimeMillis()).coerceAtLeast(1))
            for(type in listOf("_ipp._tcp.","_ipps._tcp.")) {
                if(Build.VERSION.SDK_INT>=33) for(lan in networks)discover(scan,type,lan.network)
                else discover(scan,type,null)
            }
        }catch(e:Exception){scan.session.error(if(e is SecurityException)"DISCOVERY_PERMISSION_DENIED" else "DISCOVERY_START_FAILED",
            if(e is SecurityException)"系统未允许局域网设备搜索，请检查网络访问权限" else "无法启动打印机搜索，请稍后重试");cleanup(scan)}
    }
    private fun discover(scan:Scan,type:String,network:Network?) {
        lateinit var token:Listener
        val callback=object:NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType:String){main.post{if(!scan.session.searching())stop(token,scan)}}
            override fun onServiceFound(info:NsdServiceInfo){main.post{
                synchronized(lock){
                    if(active!==scan||!scan.session.searching()||info.serviceName.isNullOrEmpty()||info.serviceType.orEmpty().trimEnd('.').lowercase(java.util.Locale.US) !in setOf("_ipp._tcp","_ipps._tcp"))return@synchronized
                    val key=key(info,network)
                    val ticket=scan.session.found(key,info.serviceName,info.serviceType) ?: return@synchronized
                    queue.addLast(Work(scan,ticket,info,network));resolveNext()
                }
            }}
            override fun onServiceLost(info:NsdServiceInfo){main.post{synchronized(lock){if(active===scan)scan.session.lost(key(info,network))}}}
            override fun onDiscoveryStopped(serviceType:String){main.post{synchronized(lock){token.stopped=true;liveListeners.remove(token)}}}
            override fun onStartDiscoveryFailed(serviceType:String,errorCode:Int){main.post{
                token.startFailed=true;scan.session.warning("NSD_START_$errorCode");stop(token,scan)
                if(scan.listeners.all{it.startFailed}){scan.session.error("DISCOVERY_START_FAILED","打印机搜索未能启动，请重新搜索");cleanup(scan)}
            }}
            override fun onStopDiscoveryFailed(serviceType:String,errorCode:Int){main.post{
                token.stopFailed=true;scan.session.warning("NSD_STOP_$errorCode")
                if(token.stopAttempts<2){token.stopRequested=false;main.postDelayed({stop(token,scan)},200)}
                else scan.session.warning("DISCOVERY_CLEANUP_UNCONFIRMED")
            }}
        }
        token=Listener(callback);scan.listeners.add(token)
        token.submitted=true;synchronized(lock){liveListeners.add(token)}
        if(Build.VERSION.SDK_INT>=33) nsd.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,network,mainExecutor,callback)
        else nsd.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,callback)
    }
    private fun key(info:NsdServiceInfo,network:Network?)="${network?.networkHandle ?: 0}\u0000${info.serviceType.orEmpty().trimEnd('.').lowercase(java.util.Locale.US)}\u0000${info.serviceName.orEmpty()}"
    private fun resolveNext() {
        synchronized(lock){
            if(inFlight!=null)return
            while(queue.isNotEmpty()) {
                val work=queue.removeFirst()
                if(active!==work.scan||!work.scan.session.searching())continue
                inFlight=work
                val callback=object:NsdManager.ResolveListener {
                    override fun onResolveFailed(info:NsdServiceInfo,errorCode:Int){main.post{terminal(work){
                        work.scan.session.failed(work.ticket,"PRINTER_RESOLVE_FAILED","设备地址解析失败，请重新搜索")
                    }}}
                    override fun onServiceResolved(info:NsdServiceInfo){main.post{terminal(work){accept(work,info)}}}
                    override fun onResolutionStopped(info:NsdServiceInfo){main.post{terminal(work){}}}
                    override fun onStopResolutionFailed(info:NsdServiceInfo,errorCode:Int){main.post{work.scan.session.warning("NSD_RESOLVE_STOP_$errorCode")}}
                }
                resolver=callback
                try{nsd.resolveService(work.service,callback)}catch(e:Exception){terminal(work){work.scan.session.failed(work.ticket,
                    if(e is SecurityException)"DISCOVERY_PERMISSION_DENIED" else "PRINTER_RESOLVE_FAILED","设备地址解析失败，请重新搜索")}}
                break
            }
        }
    }
    private fun terminal(work:Work,operation:()->Unit) {
        synchronized(lock){
            if(inFlight!==work)return
            try{if(active===work.scan&&work.scan.session.searching())operation()}
            finally{inFlight=null;resolver=null;resolveNext()}
        }
    }
    private fun accept(work:Work,info:NsdServiceInfo) {
        try {
            val addresses=if(Build.VERSION.SDK_INT>=34)try {
                @Suppress("UNCHECKED_CAST")
                (NsdServiceInfo::class.java.getMethod("getHostAddresses").invoke(info) as? List<InetAddress>).orEmpty()
            }catch(_:Exception){listOfNotNull(info.host)} else listOfNotNull(info.host)
            var last:Exception?=null
            for(address in addresses.distinct().sortedBy{if(it is java.net.Inet4Address)0 else 1})try {
                val endpoint=DiscoveredPrinterEndpoint.from(work.service.serviceName,work.service.serviceType,address,info.port,info.attributes)
                val network=selectNetwork(work.network,address) ?: throw PrinterDiscoveryException("DISCOVERY_NETWORK_AMBIGUOUS","无法确认设备所在的局域网接口，请重新连接网络后搜索")
                if(work.scan.session.resolved(work.ticket,endpoint))work.scan.resolved[work.ticket.candidateId]=Resolved(endpoint,network)
                return
            }catch(e:Exception){last=e}
            throw last ?: PrinterDiscoveryException("PRINTER_ENDPOINT_INCOMPLETE","设备未公布有效的局域网地址")
        }catch(e:Exception){
            val known=e as? PrinterDiscoveryException
            work.scan.session.failed(work.ticket,known?.reason ?: "PRINTER_DISCOVERY_PARSE_FAILED",
                known?.message ?: "读取打印机信息失败，请重新搜索")
        }
    }
    private fun selectNetwork(advertised:Network?,address:InetAddress):Network? {
        return LanPrinterConnections.select(context,address,advertised)
    }
    private fun stop(token:Listener,scan:Scan) {
        if(!token.submitted||token.stopRequested||token.stopped||token.stopAttempts>=2)return
        token.stopRequested=true;token.stopAttempts++
        try{nsd.stopServiceDiscovery(token.callback)}catch(_:IllegalArgumentException){
            // A known listener that is no longer registered needs no further stop.
            synchronized(lock){token.stopped=true;liveListeners.remove(token)}
        }catch(_:Exception){token.stopFailed=true;scan.session.warning("DISCOVERY_CLEANUP_UNCONFIRMED")}
    }
    private fun cleanup(scan:Scan) {
        synchronized(lock){
            scan.deadline?.let(main::removeCallbacks);scan.deadline=null
            scan.listeners.forEach{stop(it,scan)}
            queue.removeAll{it.scan===scan}
            if(inFlight?.scan===scan && inFlight?.stopRequested==false && Build.VERSION.SDK_INT>=34)resolver?.let{listener->
                inFlight?.stopRequested=true
                try{NsdManager::class.java.getMethod("stopServiceResolution",NsdManager.ResolveListener::class.java).invoke(nsd,listener)}catch(_:Exception){scan.session.warning("NSD_RESOLVE_STOP_UNAVAILABLE")}
            }
            try{scan.multicast?.let{if(it.isHeld)it.release()}}finally{scan.multicast=null}
        }
    }
    /** Isolated instrumentation checks resource lifecycle without querying user/session storage. */
    internal fun resources():Map<String,Any> = synchronized(lock){mapOf(
        "listenersAwaitingStop" to liveListeners.count{it.submitted&&!it.stopped},
        "stopFailuresUnconfirmed" to liveListeners.count{it.stopFailed&&!it.stopped},
        "queuedResolutions" to queue.size,"legacyResolutionInFlight" to (inFlight!=null),
        "multicastHeld" to (active?.multicast?.isHeld ?: false))}
}
