package com.deqin.inout.host.printing

import com.deqin.inout.host.core.*

/** Reused tested A4 IPP codec/renderer from the original APP. Other paper/protocol adapters fail closed. */
class IppTransport(private val clients:(PaperSpec)->IppClient = {IppClient(it)}) : PrinterTransport {
    override fun submit(job: PrintJob, document: ByteArray, onSending: () -> Unit): RemoteReceipt {
        require(job.protocol in setOf("IPP","IPPS")) { "PRINTER_PROTOCOL_ADAPTER_NOT_INSTALLED" }
        require(job.endpointUri.startsWith(if (job.protocol == "IPPS") "ipps://" else "ipp://"))
        val client = clients(PaperSpec(job.paperWidthMm,job.paperHeightMm,job.horizontalOffsetMm,job.verticalOffsetMm))
        val receipt = PrinterLocks.withLock(job.endpointUri) { client.submit(job.endpointUri,document,"deqin-${job.jobId}",job.copies,onSending) }
        return RemoteReceipt(receipt.jobId?.toString(),receipt.jobUri,receipt.state,receipt.message)
    }
    override fun status(job: PrintJob, receipt: RemoteReceipt): RemoteReceipt {
        val status = clients(PaperSpec()).status(IppSubmittedJob(job.endpointUri,receipt.remoteJobId?.toIntOrNull(),receipt.remoteJobUri,receipt.state))
        return receipt.copy(state = status.state, message = status.message)
    }
}
