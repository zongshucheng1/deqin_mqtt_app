package com.deqin.inout.host.android

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.deqin.inout.host.core.*
import java.io.FileInputStream

/** FULL synchronous WAL, app-private storage. Evidence never contains SQL or MinIO credentials. */
class SqliteEvidenceStore private constructor(private val context: Context, val scope: EvidenceScope) :
    SQLiteOpenHelper(context, scope.databaseName, null, 2), EvidenceStore, LegacyEvidenceState {
    constructor(context: Context, configuration: HostConfiguration) : this(context.applicationContext,
        EvidenceScope.of(configuration.apiUrl, configuration.factoryId, configuration.hostId))
    override fun legacyEvidenceIsolated() = LegacyEvidenceIsolation.present(context)
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.execSQL("PRAGMA synchronous=FULL")
        db.rawQuery("PRAGMA secure_delete=ON", null).use { check(it.moveToFirst() && it.getInt(0)==1) }
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE evidence (kind TEXT NOT NULL, evidence_key TEXT NOT NULL, body TEXT NOT NULL, received_at_ms INTEGER, PRIMARY KEY(kind,evidence_key))")
        db.execSQL("CREATE INDEX idx_capture_day ON evidence(kind,received_at_ms)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2) { "UNSUPPORTED_EVIDENCE_VERSION" }
        db.execSQL("ALTER TABLE evidence ADD COLUMN received_at_ms INTEGER")
        // The development version has no delivery identity for old snapshots. Start a fresh baseline.
        db.delete("evidence", "kind IN ('event','state')", null)
        db.execSQL("CREATE INDEX idx_capture_day ON evidence(kind,received_at_ms)")
    }
    init { setWriteAheadLoggingEnabled(true) }
    private fun save(kind: String, key: String, value: Any) {
        val row = ContentValues().apply {
            put("kind", kind); put("evidence_key", key); put("body", json.toJson(value))
            if (value is CaptureEvent) put("received_at_ms", value.receivedAtMs)
        }
        writableDatabase.insertWithOnConflict("evidence", null, row, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
    }
    private fun <T> read(kind: String, type: Class<T>, key: String? = null): List<T> = readableDatabase.query("evidence", arrayOf("body"),
        if (key == null) "kind=?" else "kind=? AND evidence_key=?", if (key == null) arrayOf(kind) else arrayOf(kind,key), null,null,"rowid")
        .use { cursor -> buildList { while(cursor.moveToNext()) add(json.fromJson(cursor.getString(0), type)) } }
    @Synchronized override fun state(ruleId: String) = read("state", SignalState::class.java, ruleId).firstOrNull()
    @Synchronized override fun saveState(state: SignalState) = save("state", state.ruleId, state)
    @Synchronized override fun recordTransition(state: SignalState, events: List<CaptureEvent>) {
        writableDatabase.beginTransaction()
        try {
            readableDatabase.rawQuery("SELECT COUNT(*),COALESCE(SUM(length(CAST(body AS BLOB))),0) FROM evidence WHERE kind='event'", null).use {
                check(it.moveToFirst())
                require(it.getLong(0) + events.size <= 4096 &&
                    it.getLong(1) + events.sumOf { event -> json.toJson(event).toByteArray(Charsets.UTF_8).size.toLong() } <= 16*1024*1024) { "CAPTURE_QUEUE_FULL" }
            }
            events.forEach { event ->
            val old = read("event", CaptureEvent::class.java, event.eventKey).firstOrNull()
            require(old == null || old == event) { "LOCAL_EVENT_KEY_CONFLICT" }; saveEvent(event)
        }; saveState(state); writableDatabase.setTransactionSuccessful() } finally { writableDatabase.endTransaction() }
    }
    @Synchronized override fun pendingEvents() = read("event", CaptureEvent::class.java).filter { it.status == "PENDING" }
    @Synchronized override fun saveEvent(event: CaptureEvent) = save("event", event.eventKey, event)
    @Synchronized override fun deleteEvent(key: String) { writableDatabase.delete("evidence", "kind='event' AND evidence_key=?", arrayOf(key)) }
    @Synchronized override fun purgeCaptureBefore(cutoffMs: Long): Int {
        var deleted = purgeDatabase(writableDatabase, cutoffMs)
        // Scope changes must not leave earlier tenant/host raw payloads in abandoned databases.
        for (name in context.databaseList()) {
            if (name == scope.databaseName || !name.matches(Regex("inout_execution_evidence_v2_[a-f0-9]{64}\\.db"))) continue
            checkKnownSchema(context.getDatabasePath(name).path)
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { other ->
                other.rawQuery("PRAGMA secure_delete=ON", null).use { check(it.moveToFirst() && it.getInt(0)==1) }
                if (other.version == 1) {
                    other.beginTransaction()
                    try { onUpgrade(other,1,2); other.version=2; other.setTransactionSuccessful() }
                    finally { other.endTransaction() }
                }
                check(other.version == 2) { "UNSUPPORTED_EVIDENCE_VERSION" }
                deleted += purgeDatabase(other, cutoffMs)
            }
        }
        deleted += purgeLegacy(cutoffMs)
        return deleted
    }
    private fun checkKnownSchema(path: String) {
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            check(db.version in 1..2) { "UNSUPPORTED_EVIDENCE_VERSION" }
            val columns = mutableMapOf<String, Triple<String,Int,Int>>()
            db.rawQuery("PRAGMA table_info(evidence)",null).use { cursor ->
                while(cursor.moveToNext()) columns[cursor.getString(1)] = Triple(cursor.getString(2).uppercase(),cursor.getInt(3),cursor.getInt(5))
            }
            check(columns["kind"]==Triple("TEXT",1,1) && columns["evidence_key"]==Triple("TEXT",1,2) &&
                columns["body"]==Triple("TEXT",1,0) && columns.keys ==
                (if(db.version==1) setOf("kind","evidence_key","body") else setOf("kind","evidence_key","body","received_at_ms"))) { "UNRECOGNIZED_EVIDENCE_SCHEMA" }
        }
    }
    private fun purgeLegacy(cutoffMs: Long): Int {
        val file = context.getDatabasePath(LegacyEvidenceIsolation.DATABASE)
        if (!file.exists()) return 0
        // Corrupt/orphaned files remain isolated. Only our recognized SQLite schema is mutable.
        val header=ByteArray(16)
        if(FileInputStream(file).use { it.read(header) } != 16 || header.toString(Charsets.US_ASCII)!="SQLite format 3\u0000") return 0
        checkKnownSchema(file.path)
        return SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.rawQuery("PRAGMA secure_delete=ON",null).use { check(it.moveToFirst() && it.getInt(0)==1) }
            var deleted=0
            db.beginTransaction()
            try {
                val expired=mutableListOf<String>()
                db.query("evidence",arrayOf("evidence_key","body"),"kind='event'",null,null,null,null).use { cursor ->
                    while(cursor.moveToNext()) {
                        val received=try { json.fromJson(cursor.getString(1),CaptureEvent::class.java).receivedAtMs } catch(_:Exception) { 0L }
                        if(received < cutoffMs) expired.add(cursor.getString(0))
                    }
                }
                for(key in expired) deleted+=db.delete("evidence","kind='event' AND evidence_key=?",arrayOf(key))
                // Legacy snapshots predate validated field storage and are never imported or executed.
                db.delete("evidence","kind='state'",null)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            checkpoint(db)
            deleted
        }
    }
    private fun purgeDatabase(db: SQLiteDatabase, cutoffMs: Long): Int {
        val deleted: Int
        db.beginTransaction()
        try {
            val expiredRules = mutableSetOf<String>()
            db.query("evidence", arrayOf("body"), "kind='event' AND (received_at_ms IS NULL OR received_at_ms<?)",
                arrayOf(cutoffMs.toString()), null, null, null).use { cursor ->
                while (cursor.moveToNext()) expiredRules.add(json.fromJson(cursor.getString(0), CaptureEvent::class.java).ruleId)
            }
            for (rule in expiredRules) {
                db.query("evidence", arrayOf("body"), "kind='state' AND evidence_key=?", arrayOf(rule), null,null,null).use { cursor ->
                    if (cursor.moveToFirst()) {
                        val state = json.fromJson(cursor.getString(0), SignalState::class.java)
                        // A delayed sweep must not overwrite a valid baseline already received today.
                        if ((state.lastMessageAtMs ?: 0) < cutoffMs) {
                            db.update("evidence", ContentValues().apply { put("body",json.toJson(state.copy(requiresBaseline=true,status="GAP"))) },
                                "kind='state' AND evidence_key=?", arrayOf(rule))
                        }
                    }
                }
            }
            deleted = db.delete("evidence", "kind='event' AND (received_at_ms IS NULL OR received_at_ms<?)", arrayOf(cutoffMs.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        checkpoint(db)
        return deleted
    }
    private fun checkpoint(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { check(it.moveToFirst() && it.getInt(0)==0) { "CAPTURE_PURGE_BUSY" } }
    }
    @Synchronized override fun saveAttempt(attempt: Attempt) = save("attempt", attempt.submissionKey, attempt)
    @Synchronized override fun attempts() = read("attempt", Attempt::class.java)
    @Synchronized override fun saveCommand(command: DeviceCommand) = save("command",command.commandId,command)
    @Synchronized override fun commands() = read("command",DeviceCommand::class.java)
    @Synchronized fun saveTest(evidence: PrinterTestEvidence) = save("printer_test",evidence.requestKey,evidence)
    @Synchronized fun printerTest(requestKey: String) = read("printer_test",PrinterTestEvidence::class.java,requestKey).firstOrNull()
    @Synchronized override fun unsettledTestPrintCount(hostId:String)=read("printer_test",PrinterTestEvidence::class.java)
        .count { it.hostId==hostId&&it.status in setOf("PREPARING","SENDING","SUBMITTED","UNKNOWN") }
}

