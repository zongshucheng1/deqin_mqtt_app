package com.deqin.inout.host.core

import java.util.UUID

class PrintExecutor(private val identity: HostIdentity, private val store: EvidenceStore, private val backend: BackendClient,
    private val printer: PrinterTransport, private val documents: DocumentFetcher, private val clock: () -> Long = System::currentTimeMillis) {
    fun execute(job: PrintJob, lease: Lease): Attempt {
        require(store.attempts().none { it.job.jobId == job.jobId && it.phase != "BEFORE_SEND" }) { "POSSIBLE_PREVIOUS_SEND_REQUIRES_RECONCILIATION" }
        require(job.configFingerprint.isNotBlank() && job.configFingerprint == job.verifiedFingerprint) { "UNVERIFIED_PRINT_CONFIG" }
        require(job.copies in 1..10)
        lease.requireCurrent(identity, clock())
        var attempt = Attempt(job, lease, job.submissionKey ?: UUID.randomUUID().toString())
        store.saveAttempt(attempt)
        try {
            val bytes = documents.fetch(job.downloadUrl, job.contentSha256)
            require(sha256(bytes).equals(job.contentSha256, true)) { "LABEL_SHA256_MISMATCH" }
            val receipt = printer.submit(job, bytes) {
                lease.requireCurrent(identity, clock())
                check(backend.validateLease(identity, lease)) { "LEASE_FENCED" }
                attempt = attempt.copy(phase = "MAY_HAVE_SENT", status = "SENDING")
                // Persist locally and on server BEFORE the first Print-Job byte; failures here prevent send.
                store.saveAttempt(attempt)
                val version = backend.reportPrint(identity, attempt)
                attempt = attempt.copy(job = attempt.job.copy(version = version), reportPending = false)
                store.saveAttempt(attempt)
            }
            attempt = attempt.copy(status = "SUBMITTED", phase = "ACCEPTED", receipt = receipt, reportPending = true)
            store.saveAttempt(attempt)
        } catch (e: Exception) {
            attempt = attempt.copy(status = if (attempt.phase == "BEFORE_SEND") "FAILED" else "UNKNOWN",
                error = (e.message ?: e.javaClass.simpleName).take(1000), reportPending = true)
            store.saveAttempt(attempt)
        }
        try { report(attempt) } catch (_: Exception) { /* Durable evidence retried; never resend document. */ }
        return attempt
    }
    fun recover() {
        for (saved in store.attempts()) {
            var attempt = saved
            if (attempt.status in setOf("PREPARING", "SENDING")) {
                attempt = attempt.copy(status = if (attempt.phase == "BEFORE_SEND") "FAILED" else "UNKNOWN",
                    error = "PROCESS_INTERRUPTED", reportPending = true)
                store.saveAttempt(attempt)
            }
            if (attempt.status == "SUBMITTED" && attempt.receipt != null) {
                try {
                    val receipt = printer.status(attempt.job, attempt.receipt!!)
                    attempt = attempt.copy(receipt = receipt, status = when(receipt.state) { 9 -> "COMPLETED"; 7, 8 -> "UNKNOWN"; else -> "SUBMITTED" }, reportPending = true)
                    store.saveAttempt(attempt)
                } catch (_: Exception) { /* Missing status is not proof of a failed print. */ }
            }
            if (attempt.reportPending) try { report(attempt) } catch (_: Exception) { }
        }
    }
    private fun report(attempt: Attempt) {
        val version = backend.reportPrint(identity, attempt)
        store.saveAttempt(attempt.copy(job = attempt.job.copy(version = version), reportPending = false))
    }
}
