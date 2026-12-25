package com.deqin.inout.host.printing

import java.util.concurrent.ConcurrentHashMap

/** In-process serialization supplements the server's cross-host physical resource lease. */
object PrinterLocks {
    private val locks=ConcurrentHashMap<String,Any>()
    fun <T> withLock(resource: String, action:()->T):T = synchronized(locks.getOrPut(resource) { Any() }) { action() }
}
