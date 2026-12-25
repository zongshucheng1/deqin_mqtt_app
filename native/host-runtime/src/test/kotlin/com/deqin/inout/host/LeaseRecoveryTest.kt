package com.deqin.inout.host

import com.deqin.inout.host.core.*
import org.junit.Assert.*
import org.junit.Test

class LeaseRecoveryTest {
    @Test fun expiredLeaseReclaimsNewFenceInsteadOfPermanentlyRenewingOldToken() {
        var now=100_000L;var claims=0;var renews=0
        val identity=HostIdentity("h","b","f")
        val backend=object:BackendClient by StubBackend() {
            override fun claim(identity:HostIdentity,type:String,resourceKey:String):Lease { claims++;return Lease("lease",type,resourceKey,claims.toLong(),now+60_000,"h","b") }
            override fun renew(identity:HostIdentity,lease:Lease):Lease { renews++;throw BackendProtocolException(409,"LEASE_FENCED") }
        }
        val coordinator=LeaseCoordinator(identity,backend) { now }
        assertEquals(1L,coordinator.acquire("PRINT","90").fencingToken)
        now+=61_000
        assertEquals(2L,coordinator.acquire("PRINT","90").fencingToken);assertEquals(0,renews)
        now+=40_000
        try { coordinator.acquire("PRINT","90");fail() } catch(_:BackendProtocolException) { }
        assertEquals(3L,coordinator.acquire("PRINT","90").fencingToken);assertEquals(3,claims);assertEquals(1,renews)
    }
}
