package com.deqin.inout.host.core

import java.util.concurrent.ConcurrentHashMap

/** Local cache is a hint, never an execution right after expiry or an explicit rejection. */
class LeaseCoordinator(private val identity:HostIdentity,private val backend:BackendClient,private val clock:()->Long=System::currentTimeMillis) {
    private val cached=ConcurrentHashMap<String,Lease>()
    private val observed=ConcurrentHashMap<String,LeaseDiagnostic>()
    fun diagnostics()=observed.values.toList()
    fun invalidate(type:String,resource:String) { val key="$type:$resource";cached.remove(key);observed[key]=LeaseDiagnostic(type,resource,"UNAVAILABLE",observed[key]?.expiresAtMs,clock().toString(),"LEASE_INVALIDATED") }
    fun acquire(type:String,resource:String):Lease {
        val key="$type:$resource";val now=clock();val old=cached[key]
        try {
            val lease=when {
                old==null || old.expiresAtMs<=now+5_000 -> { cached.remove(key);backend.claim(identity,type,resource) }
                old.expiresAtMs<now+30_000 -> backend.renew(identity,old)
                else -> old
            }
            lease.requireCurrent(identity,now);cached[key]=lease
            if(lease!==old)observed[key]=LeaseDiagnostic(type,resource,"LOCAL_VALID",lease.expiresAtMs.toString(),clock().toString(),null)
            return lease
        } catch(error:Exception) { cached.remove(key);val code=if(error is BackendProtocolException) "HTTP_${error.statusCode}" else error.javaClass.simpleName
            observed[key]=LeaseDiagnostic(type,resource,"UNAVAILABLE",old?.expiresAtMs?.toString(),clock().toString(),code.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,80}")) } ?: "LEASE_REQUEST_FAILED");throw error }
    }
}
