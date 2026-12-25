package com.deqin.inout.host.android

import android.content.Context
import com.deqin.inout.host.core.HostHealth
import java.io.File

/** Old evidence has no trustworthy deployment identity. Never import or execute it; expire raw capture only. */
object LegacyEvidenceIsolation {
    const val DATABASE = "inout_execution_evidence.db"
    fun present(context: Context): Boolean {
        val database = context.getDatabasePath(DATABASE)
        return listOf(database, File(database.path + "-wal"), File(database.path + "-shm")).any { it.exists() }
    }
    fun observe(context: Context, health: HostHealth) {
        if (present(context)) health.fault("EVIDENCE_LEGACY", "LEGACY_EVIDENCE_ISOLATED")
        else health.clear("EVIDENCE_LEGACY")
    }
}
