package com.deqin.inout.host.printing

import java.net.InetAddress
import java.net.Inet6Address
import org.junit.Assert.*
import org.junit.Test

class LanNetworkPolicyTest {
    private fun ip(value:String)=InetAddress.getByName(value)
    private fun lan(key:String,prefix:String,bits:Int=24,index:Int=5)=LanInterface(key,key,index,listOf(LanPrefix(ip(prefix),bits)))
    private fun rejected(code:String,body:()->Unit){try{body();fail(code)}catch(e:PrinterDiscoveryException){assertEquals(code,e.reason)}}
    @Test fun wifiOnLinkIsSelectedWithoutAnyActiveNetworkAssumption(){val choices=listOf(lan("wifi","192.168.1.14"),lan("ethernet","10.2.0.5"));assertEquals("wifi",LanNetworkPolicy.select(ip("192.168.1.42"),choices))}
    @Test fun currentEthernetIsSelectedWhenItOwnsTheFrozenAddress(){assertEquals("ethernet",LanNetworkPolicy.select(ip("10.2.0.42"),listOf(lan("wifi","192.168.1.14"),lan("ethernet","10.2.0.5"))))}
    @Test fun noOnLinkMatchDoesNotFallBackToDefaultCellular(){rejected("DISCOVERY_NETWORK_AMBIGUOUS"){LanNetworkPolicy.select(ip("192.168.2.4"),listOf(lan("wifi","192.168.1.5")))}}
    @Test fun overlappingLanInterfacesAreRejectedInsteadOfChoosingFirst(){rejected("DISCOVERY_NETWORK_AMBIGUOUS"){LanNetworkPolicy.select(ip("192.168.1.23"),listOf(lan("wifi","192.168.1.5"),lan("ethernet","192.168.1.6")))}}
    @Test fun ipv6ScopeSeparatesIdenticalLinkLocalPrefixes(){val target=Inet6Address.getByAddress(null,ip("fe80::123").address,7);assertEquals("ethernet",LanNetworkPolicy.select(target,listOf(lan("wifi","fe80::1",64,5),lan("ethernet","fe80::2",64,7))))}
    @Test fun defaultRouteNeverQualifiesAsOnLink(){rejected("DISCOVERY_NETWORK_AMBIGUOUS"){LanNetworkPolicy.select(ip("192.168.1.23"),listOf(lan("wifi","0.0.0.0",0)))}}
    @Test fun ipv4AndIpv6PrefixesCannotCrossMatch(){assertFalse(LanPrefix(ip("fd00::1"),64).contains(ip("192.168.1.1")));assertTrue(LanPrefix(ip("192.168.1.128"),25).contains(ip("192.168.1.200")));assertFalse(LanPrefix(ip("192.168.1.128"),25).contains(ip("192.168.1.20")))}
    @Test fun retainedNetworkIdentityDoesNotKeepAnAddressAfterItsOnLinkRouteChanges(){
        val target=ip("192.168.1.23")
        assertEquals("same-network",LanNetworkPolicy.select(target,listOf(lan("same-network","192.168.1.5"))))
        for(current in listOf(lan("same-network","192.168.2.5"),LanInterface("same-network","wlan0",5,emptyList())))
            rejected("DISCOVERY_NETWORK_AMBIGUOUS"){LanNetworkPolicy.select(target,listOf(current))}
    }
}
