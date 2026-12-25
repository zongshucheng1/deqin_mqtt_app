package com.deqin.inout.host.printing

import java.net.InetAddress
import java.net.Inet6Address

data class LanPrefix(val address:InetAddress,val length:Int) {
    fun contains(target:InetAddress):Boolean {
        val a=address.address;val b=target.address
        if(a.size!=b.size||length !in 1..a.size*8)return false
        val bytes=length/8;val bits=length%8
        if((0 until bytes).any{a[it]!=b[it]})return false
        val mask=(0xff shl (8-bits)) and 0xff
        return bits==0 || (a[bytes].toInt() and mask) == (b[bytes].toInt() and mask)
    }
}
data class LanInterface(val key:String,val interfaceName:String?,val interfaceIndex:Int?,val prefixes:List<LanPrefix>)

/** Only a unique currently connected LAN/on-link interface can own a printer socket. */
object LanNetworkPolicy {
    fun select(address:InetAddress,networks:List<LanInterface>):String {
        if(!DiscoveredPrinterEndpoint.isLanAddress(address))throw PrinterDiscoveryException("PRINTER_ADDRESS_UNSUPPORTED","打印机地址不属于支持的局域网")
        if(address is Inet6Address && address.isLinkLocalAddress && address.scopeId==0 && address.scopedInterface==null)
            throw PrinterDiscoveryException("PRINTER_IPV6_SCOPE_REQUIRED","打印机IPv6地址缺少网络接口信息，请重新搜索")
        val matches=networks.filter{network->
            val scopeMatches=if(address is Inet6Address&&address.isLinkLocalAddress) {
                if(address.scopeId!=0)address.scopeId==network.interfaceIndex else address.scopedInterface?.name==network.interfaceName
            }else true
            scopeMatches&&network.prefixes.any{it.contains(address)}
        }.map{it.key}.distinct()
        if(matches.size!=1)throw PrinterDiscoveryException("DISCOVERY_NETWORK_AMBIGUOUS",
            if(matches.isEmpty())"打印机不在当前Wi-Fi或有线局域网，请连接对应网络或重新搜索" else "多个局域网接口地址重叠，无法确认打印机所在网络")
        return matches.single()
    }
}
