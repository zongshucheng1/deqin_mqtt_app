package com.deqin.inout.host.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.deqin.inout.host.printing.*
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.URL

/** No process-wide bind and no persisted Network handle; reevaluate current LAN for each socket. */
object LanPrinterConnections {
    fun client(context:Context,paper:PaperSpec=PaperSpec()):IppClient = IppClient(paper).withConnectionFactory{url->open(context.applicationContext,url)}
    fun open(context:Context,url:URL):HttpURLConnection {
        val host=url.host.removePrefix("[").removeSuffix("]").replace("%25","%")
        if(!host.contains(':')&&!host.matches(Regex("[0-9.]+")))throw PrinterDiscoveryException("PRINTER_ADDRESS_UNSUPPORTED","打印连接必须使用已解析的局域网地址")
        val address=InetAddress.getByName(host)
        return select(context,address).openConnection(url,Proxy.NO_PROXY) as HttpURLConnection
    }
    fun select(context:Context,address:InetAddress,required:Network?=null):Network {
        val connectivity=context.getSystemService(ConnectivityManager::class.java)
        val choices=linkedMapOf<String,Network>()
        val interfaces=connectivity.allNetworks.mapNotNull{network->
            if(required!=null&&required!=network)return@mapNotNull null
            val caps=connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
            if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return@mapNotNull null
            if(!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))return@mapNotNull null
            val links=connectivity.getLinkProperties(network) ?: return@mapNotNull null
            val iface=try{NetworkInterface.getByName(links.interfaceName)}catch(_:Exception){null}
            val prefixes=links.routes.filter{!it.isDefaultRoute && (it.gateway?.isAnyLocalAddress != false)}
                .map{LanPrefix(it.destination.address,it.destination.prefixLength)}
            val key=network.networkHandle.toString();choices[key]=network
            LanInterface(key,links.interfaceName,iface?.index,prefixes)
        }
        val key=LanNetworkPolicy.select(address,interfaces)
        return choices.getValue(key)
    }
}
