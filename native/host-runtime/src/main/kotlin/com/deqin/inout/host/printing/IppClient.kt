package com.deqin.inout.host.printing

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

data class PrinterCapabilities(
    val printerUri: String,
    val name: String,
    val documentFormats: List<String>,
    val media: List<String>,
    val acceptsJobs: Boolean,
    val stateReasons: List<String>,
    val printerUuid: String = "",
    val resolutionsDpi: List<Int> = listOf(300)
)

data class IppSubmittedJob(
    val printerUri: String,
    val jobId: Int?,
    val jobUri: String?,
    val state: Int?,
    val message: String = ""
)

data class IppJobStatus(val state: Int?, val reasons: List<String>, val message: String = "")

/**
 * Synchronous, local-network-only IPP client. Call on an IO dispatcher.
 * A successful Print-Job means accepted by the printer, never proof of physical output.
 * The caller owns the explicit test-success/automatic-print permission and durable job queue.
 */
class IppClient(private val paper: PaperSpec = PaperSpec()) {
    private var defaultConnectionFactory:((URL)->HttpURLConnection)?=null
    fun withConnectionFactory(factory:(URL)->HttpURLConnection):IppClient {defaultConnectionFactory=factory;return this}
    fun probe(inputUri: String): PrinterCapabilities = probeDetails(inputUri).capabilities

    /** Read-only, exact advertised target. Does not require or produce host verification evidence. */
    fun probeDiscovered(endpoint: DiscoveredPrinterEndpoint, timeoutMs: Int = 8000,
        connectionFactory: (URL) -> HttpURLConnection): PrinterCapabilities {
        require(DiscoveredPrinterEndpoint.isLanAddress(endpoint.address)) { "PRINTER_ADDRESS_UNSUPPORTED" }
        val target=LanTarget(endpoint.protocol.lowercase(Locale.US),endpoint.address,endpoint.port,endpoint.rawPath)
        return probeTarget(target,timeoutMs.coerceIn(1,8000),false,connectionFactory).capabilities
    }

    fun submit(
        printerUri: String,
        png: ByteArray,
        jobName: String,
        copies: Int = 1,
        onSending: () -> Unit = {}
    ): IppSubmittedJob {
        if (copies !in 1..20) throw IOException("打印份数必须在 1 到 20 之间")
        // Re-read capabilities for every job; a saved IP or yesterday's format list is not proof.
        val printer = probeDetails(printerUri)
        val capability = printer.capabilities
        if (!capability.acceptsJobs) {
            throw IOException("打印机当前不接收作业：${capability.stateReasons.joinToString().ifEmpty { "请检查打印机" }}")
        }
        val format = chooseFormat(printer.response)
        val document = A4DocumentRenderer.render(png, format.mime, format.dpi, format.pwgType, paper)
        val operationAttributes = baseAttributes(printer.target) + listOf(
            IppCodec.text("requesting-user-name", IppCodec.NAME, "android-inout"),
            IppCodec.text("job-name", IppCodec.NAME, jobName.filter { !it.isISOControl() }.take(60).ifEmpty { "A4 label" }),
            IppCodec.bool("ipp-attribute-fidelity", true),
            IppCodec.text("document-format", IppCodec.MIME, document.mimeType)
        )
        var jobAttributes = IppJobOptions.build(printer.response, printer.mediaKeyword,
            document.mimeType, document.dpi, copies, paper)
        fun requestGroups() = listOf(IppCodec.Group(IppCodec.OPERATION, operationAttributes),
            IppCodec.Group(IppCodec.JOB, jobAttributes))
        val operations = printer.response.values("operations-supported", IppCodec.PRINTER).mapNotNull { it.integer() }
        if (operations.isEmpty() || VALIDATE_JOB in operations) {
            var validation = exchange(printer.target, VALIDATE_JOB, requestGroups())
            // Validate-Job is optional. Only its explicit operation-not-supported response is skipped.
            if (validation.status != 0x0501) {
                val reduced = IppJobOptions.withoutRejectedOptional(jobAttributes, validation)
                if (reduced != null) {
                    val removedOneUp = jobAttributes.any { it.name == "number-up" } && reduced.none { it.name == "number-up" }
                    if (removedOneUp && printer.response.firstInt("number-up-default", IppCodec.PRINTER)?.let { it != 1 } == true) {
                        throw IOException("打印机拒绝每页一张且默认合并多页，不能安全继续打印")
                    }
                    jobAttributes = reduced
                    // Exactly one optional-attribute retry, before Print-Job/onSending; never retry a print submission.
                    validation = exchange(printer.target, VALIDATE_JOB, requestGroups())
                }
                requireSuccess(validation, "打印参数验证")
                if (validation.status != 0) throw IOException("打印机未完整接受 A4 纵向单面参数：${statusMessage(validation)}")
            }
        }
        val response = exchange(printer.target, PRINT_JOB, requestGroups(), document.bytes, onSending)
        requireSuccess(response, "提交打印")
        val jobId = response.firstInt("job-id", IppCodec.JOB)?.takeIf { it > 0 }
        val jobUri = response.strings("job-uri", IppCodec.JOB).firstOrNull()?.takeIf {
            // Never follow a job-uri to a different printer or to a public host.
            try { sameEndpoint(printer.target, LanTarget.parse(it)) } catch (_: Exception) { false }
        }
        val state = response.firstInt("job-state", IppCodec.JOB)
        val message = if (response.status == 0) {
            "打印机已接收作业，等待状态确认"
        } else {
            "打印机已接收，但报告参数替换或忽略：${statusMessage(response)}；请核对实际纸张与排版"
        }
        return IppSubmittedJob(printer.target.uri, jobId, jobUri, state, message)
    }

    fun status(job: IppSubmittedJob): IppJobStatus {
        val target = LanTarget.parse(job.printerUri)
        val attributes = jobTargetAttributes(target, job) ?: return IppJobStatus(null, emptyList(), "打印机未返回可查询的作业编号；请人工确认，勿自动重发")
        val response = exchange(target, GET_JOB_ATTRIBUTES, listOf(IppCodec.Group(IppCodec.OPERATION,
            attributes + IppCodec.text("requested-attributes", IppCodec.KEYWORD,
                "job-id", "job-uri", "job-state", "job-state-reasons", "job-state-message"))))
        requireSuccess(response, "查询打印作业")
        val state = response.firstInt("job-state", IppCodec.JOB)
        val reasons = response.strings("job-state-reasons", IppCodec.JOB)
        val message = response.strings("job-state-message", IppCodec.JOB).firstOrNull().orEmpty()
        return IppJobStatus(state, reasons, message.ifEmpty { jobStateText(state) })
    }

    /** Optional; cancellation may race with paper output and is not evidence that nothing printed. */
    fun cancel(job: IppSubmittedJob) {
        val target = LanTarget.parse(job.printerUri)
        val attributes = jobTargetAttributes(target, job) ?: throw IOException("打印机未提供可取消的作业编号")
        requireSuccess(exchange(target, CANCEL_JOB, listOf(IppCodec.Group(IppCodec.OPERATION, attributes))), "取消打印作业")
    }

    private data class ProbedPrinter(
        val target: LanTarget,
        val response: IppCodec.Response,
        val capabilities: PrinterCapabilities,
        val mediaKeyword: String?
    )
    private data class Format(val mime: String, val dpi: Int = 300, val pwgType: String = "srgb_8")

    private fun probeDetails(input: String): ProbedPrinter = probeTarget(LanTarget.parse(input),45000,true,null)

    private fun probeTarget(initial:LanTarget, timeoutMs:Int, followAdvertisedCanonical:Boolean,
        connectionFactory:((URL)->HttpURLConnection)?):ProbedPrinter {
        // Stored/root paths and DNS-SD rp are exact. Never guess another queue path.
        val paths = listOf(initial.path)
        val failures = arrayListOf<String>()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        for (path in paths.distinct()) {
            if (System.nanoTime() >= deadline) break
            try {
                var target = initial.withPath(path)
                var response = getPrinterAttributes(target, deadline,connectionFactory)
                requireSuccess(response, "读取打印机能力")
                // A saved/DNS-SD queue is frozen, including raw escaping and path case.
                // A shared IPP host/port can serve unrelated queues; its advertised URI
                // must never redirect a probe or Print-Job to a different resource.
                val canonical = if(followAdvertisedCanonical)response.strings("printer-uri-supported", IppCodec.PRINTER)
                    .asSequence().take(4)
                    .mapNotNull { value ->
                        if (System.nanoTime() >= deadline) null
                        else try { LanTarget.parse(value) } catch (_: Exception) { null }
                    }
                    .firstOrNull { sameEndpoint(initial, it) && it.path == initial.path } else null
                if (canonical != null && canonical.uri != target.uri) {
                    val canonicalResponse = getPrinterAttributes(canonical, deadline,connectionFactory)
                    requireSuccess(canonicalResponse, "验证打印机 URI")
                    target = canonical
                    response = canonicalResponse
                }
                val formats = response.strings("document-format-supported", IppCodec.PRINTER)
                    .map { it.lowercase(Locale.US).substringBefore(';').trim() }.distinct()
                if (formats.isEmpty()) throw IOException("打印机未报告 document-format-supported，不能安全发送图片")
                val operations = response.values("operations-supported", IppCodec.PRINTER).mapNotNull { it.integer() }
                if(!followAdvertisedCanonical && PRINT_JOB !in operations)throw IOException("打印机未明确报告支持 Print-Job，无法确认直接打印能力")
                if (operations.isNotEmpty() && PRINT_JOB !in operations) throw IOException("打印机不支持 Print-Job 操作")
                chooseFormat(response)
                val media = response.strings("media-supported", IppCodec.PRINTER).distinct()
                val mediaKeyword = media.firstOrNull { paper.matchesKeyword(it) }
                val collectionA4 = listOf("media-col-database", "media-col-ready", "media-col-default", "media-size-supported")
                    .flatMap { response.values(it, IppCodec.PRINTER) }.any { containsA4(it) }
                if (mediaKeyword == null && !collectionA4) throw IOException("打印机未报告支持 ${paper.display}，不能自动选择纸张")
                val resolutions = (response.values("pwg-raster-document-resolution-supported", IppCodec.PRINTER) +
                    response.values("printer-resolution-supported", IppCodec.PRINTER)).mapNotNull { it.squareDpi() }.distinct().sorted()
                val acceptsJobs = response.values("printer-is-accepting-jobs", IppCodec.PRINTER).firstNotNullOfOrNull { it.bool() } ?: false
                val capabilities = PrinterCapabilities(
                    printerUri = target.uri,
                    name = response.strings("printer-make-and-model", IppCodec.PRINTER).firstOrNull()
                        ?: response.strings("printer-name", IppCodec.PRINTER).firstOrNull() ?: initial.address.hostAddress.orEmpty(),
                    documentFormats = formats,
                    media = media,
                    acceptsJobs = acceptsJobs,
                    stateReasons = response.strings("printer-state-reasons", IppCodec.PRINTER),
                    printerUuid = response.strings("printer-uuid", IppCodec.PRINTER).firstOrNull().orEmpty(),
                    resolutionsDpi = resolutions
                )
                return ProbedPrinter(target, response, capabilities, mediaKeyword)
            } catch (error: Exception) {
                if(error is SecurityException)throw error
                failures.add("$path：${error.message?.take(220) ?: error.javaClass.simpleName}")
                if (error is SSLException) break // IPPS never downgrades to cleartext IPP.
            }
        }
        throw IOException("无法确认这台局域网打印机的 ${paper.display} 打印能力。${failures.joinToString("；")}")
    }

    private fun getPrinterAttributes(target: LanTarget, deadline: Long,connectionFactory:((URL)->HttpURLConnection)?=null): IppCodec.Response = exchange(target,
        GET_PRINTER_ATTRIBUTES, listOf(IppCodec.Group(IppCodec.OPERATION,
            baseAttributes(target) + IppCodec.text("requested-attributes", IppCodec.KEYWORD,
                "printer-name", "printer-make-and-model", "printer-uuid", "printer-uri-supported",
                "printer-is-accepting-jobs", "printer-state", "printer-state-reasons", "document-format-supported",
                "media-supported", "media-col-database", "media-col-ready", "media-col-default", "media-size-supported",
                "operations-supported", "job-creation-attributes-supported", "printer-resolution-supported", "pwg-raster-document-resolution-supported",
                "pwg-raster-document-type-supported", "sides-supported", "orientation-requested-supported", "number-up-supported", "number-up-default"
            ))), totalTimeoutMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceIn(1, 15000).toInt(),connectionFactory=connectionFactory)

    private fun chooseFormat(response: IppCodec.Response): Format {
        val formats = response.strings("document-format-supported", IppCodec.PRINTER)
            .map { it.lowercase(Locale.US).substringBefore(';').trim() }
        if (A4DocumentRenderer.PDF in formats) return Format(A4DocumentRenderer.PDF)
        if (A4DocumentRenderer.PWG in formats) {
            val types = response.strings("pwg-raster-document-type-supported", IppCodec.PRINTER)
            val type = listOf("srgb_8", "sgray_8").firstOrNull { it in types }
            val resolutions = response.values("pwg-raster-document-resolution-supported", IppCodec.PRINTER)
                .mapNotNull { it.squareDpi() }.distinct().filter { it in 72..600 }
            val dpi = when { 300 in resolutions -> 300; 150 in resolutions -> 150; else -> resolutions.minOrNull() }
            if (type != null && dpi != null) return Format(A4DocumentRenderer.PWG, dpi, type)
            if (A4DocumentRenderer.JPEG !in formats) {
                throw IOException("打印机支持 PWG，但未报告可用的 srgb_8/sgray_8 像素格式和 72–600 DPI 方形分辨率；请选用兼容的打印机")
            }
        }
        if (A4DocumentRenderer.JPEG in formats) return Format(A4DocumentRenderer.JPEG)
        throw IOException("打印机仅报告 ${formats.joinToString().ifEmpty { "未知格式" }}；当前不能自动打印，请选用兼容的打印机")
    }

    private fun containsA4(value: IppCodec.Value): Boolean {
        if (value.tag != IppCodec.COLLECTION) return false
        val x = value.members["x-dimension"].orEmpty().any { it.containsInteger(paper.xDimension) }
        val y = value.members["y-dimension"].orEmpty().any { it.containsInteger(paper.yDimension) }
        if (x && y) return true
        return value.members.any { (name, values) ->
            (name in setOf("media-size-name", "media-key") && values.any { isA4(it.text()) }) || values.any { containsA4(it) }
        }
    }

    private fun isA4(value: String): Boolean = paper.matchesKeyword(value)

    private fun baseAttributes(target: LanTarget) = listOf(
        IppCodec.text("attributes-charset", IppCodec.CHARSET, "utf-8"),
        IppCodec.text("attributes-natural-language", IppCodec.LANGUAGE, "en"),
        IppCodec.text("printer-uri", IppCodec.URI, target.uri)
    )

    private fun jobTargetAttributes(target: LanTarget, job: IppSubmittedJob): List<IppCodec.Attribute>? {
        val base = baseAttributes(target).take(2)
        val jobUri = job.jobUri?.let { value ->
            val parsed = LanTarget.parse(value)
            if (!sameEndpoint(target, parsed)) throw IOException("作业 URI 与已选择的局域网打印机不一致")
            parsed.uri
        }
        val targetAttributes = when {
            jobUri != null -> listOf(IppCodec.text("job-uri", IppCodec.URI, jobUri))
            job.jobId != null && job.jobId > 0 -> listOf(IppCodec.text("printer-uri", IppCodec.URI, target.uri), IppCodec.integer("job-id", job.jobId))
            else -> return null
        }
        return base + targetAttributes + IppCodec.text("requesting-user-name", IppCodec.NAME, "android-inout")
    }

    private fun exchange(
        target: LanTarget,
        operation: Int,
        groups: List<IppCodec.Group>,
        document: ByteArray = byteArrayOf(),
        onSending: () -> Unit = {},
        totalTimeoutMs: Int = if (operation == PRINT_JOB) 45000 else 15000,
        connectionFactory:((URL)->HttpURLConnection)?=null
    ): IppCodec.Response {
        if (document.size > A4DocumentRenderer.MAX_DOCUMENT_BYTES) throw IOException("打印文件超过 64 MB")
        val requestId = nextRequestId()
        val header = IppCodec.request(operation, requestId, groups)
        // Numeric, previously checked private address: no second DNS resolution / public redirect.
        val connection = (connectionFactory ?: defaultConnectionFactory)?.invoke(target.url) ?: (target.url.openConnection(Proxy.NO_PROXY) as HttpURLConnection)
        connection.requestMethod = "POST"
        connection.instanceFollowRedirects = false
        connection.connectTimeout = minOf(6000, totalTimeoutMs)
        connection.readTimeout = minOf(10000, totalTimeoutMs)
        connection.doOutput = true
        connection.useCaches = false
        connection.setRequestProperty("Content-Type", "application/ipp")
        connection.setRequestProperty("Accept", "application/ipp")
        connection.setRequestProperty("Connection", "close")
        connection.setFixedLengthStreamingMode(header.size.toLong() + document.size)
        // Default HTTPS trust manager + hostname validation stay intact. No trust-all escape hatch.
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalTimeoutMs.toLong())
        val timeout = object : TimerTask() { override fun run() { connection.disconnect() } }
        TIMEOUTS.schedule(timeout, totalTimeoutMs.toLong())
        try {
            connection.outputStream.use { output ->
                if (System.nanoTime() >= deadline) throw IOException("IPP 请求超时")
                if (operation == PRINT_JOB) onSending()
                output.write(header)
                var offset = 0
                while (offset < document.size) {
                    if (System.nanoTime() >= deadline) throw IOException("打印发送超时，作业状态可能未知")
                    val count = minOf(16384, document.size - offset)
                    output.write(document, offset, count)
                    offset += count
                }
                output.flush()
            }
            val httpStatus = connection.responseCode
            if (httpStatus != 200) throw IOException(when (httpStatus) {
                401, 403 -> "打印机要求身份认证，当前直连不支持此认证方式"
                in 300..399 -> "打印机返回重定向，请重新搜索其网络打印服务（不会自动跟随）"
                else -> "打印机 HTTP 返回 $httpStatus"
            })
            if (!connection.contentType.orEmpty().substringBefore(';').trim().equals("application/ipp", true)) {
                throw IOException("该地址没有返回 application/ipp；请检查打印端口和路径")
            }
            val bytes = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    if (System.nanoTime() >= deadline) throw IOException("读取打印机回复超时")
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > IppCodec.MAX_RESPONSE_BYTES) throw IOException("打印机回复超过 2 MB")
                    bytes.write(buffer, 0, count)
                }
            }
            return IppCodec.response(bytes.toByteArray(), requestId)
        } finally {
            timeout.cancel()
            TIMEOUTS.purge()
            connection.disconnect()
        }
    }

    private fun requireSuccess(response: IppCodec.Response, action: String) {
        if (!response.isSuccessful()) throw IOException("$action 失败（IPP 0x${response.status.toString(16).padStart(4, '0')}）：${statusMessage(response)}")
    }

    private fun statusMessage(response: IppCodec.Response): String {
        val unsupported = response.attributes.filter { it.group == IppCodec.UNSUPPORTED }.map { it.name }.distinct()
        return (response.strings("status-message").firstOrNull().orEmpty() +
            if (unsupported.isEmpty()) "" else " 不支持参数：${unsupported.joinToString()}").trim().take(400).ifEmpty { "打印机未提供详情" }
    }

    private data class LanTarget(val scheme: String, val address: InetAddress, val port: Int, val path: String) {
        val uri: String get() = DiscoveredPrinterEndpoint.numericUri(scheme,address,port,path)
        val url: URL get() = URI(DiscoveredPrinterEndpoint.numericUri(if(scheme=="ipps")"https" else "http",address,port,path,false)).toURL()
        fun withPath(value: String) = copy(path = value)
        companion object {
            fun parse(input: String): LanTarget {
                val value = input.trim()
                if (value.isEmpty() || value.length > 2048 || value.any { it.isISOControl() }) throw IOException("请填写局域网打印机的 IPP URI")
                val parsed = try { URI(if (value.contains("://")) value else "ipp://$value") }
                    catch (error: Exception) { throw IOException("打印机 URI 格式不正确", error) }
                val originalScheme = parsed.scheme?.lowercase(Locale.US)
                val scheme = when (originalScheme) { "ipp", "http" -> "ipp"; "ipps", "https" -> "ipps"; else -> throw IOException("仅支持 ipp:// 或 ipps:// 局域网打印目标") }
                if (parsed.rawUserInfo != null || parsed.rawQuery != null || parsed.fragment != null) throw IOException("打印机 URI 不能含账号、查询参数或片段")
                val host = parsed.host?.removePrefix("[")?.removeSuffix("]")?.replace("%25", "%")
                    ?: throw IOException("打印机 URI 缺少有效主机地址")
                val port = if (parsed.port != -1) parsed.port else when (originalScheme) { "http" -> 80; "https" -> 443; else -> 631 }
                if (port !in 1..65535) throw IOException("打印机端口不正确")
                val resolution = RESOLVER.submit<List<InetAddress>> { InetAddress.getAllByName(host).toList() }
                val addresses = try { resolution.get(3, TimeUnit.SECONDS) }
                    catch (error: Exception) { throw IOException("无法解析局域网打印机地址", error) }
                    finally { resolution.cancel(true) }
                if (addresses.isEmpty() || addresses.any { !isLanAddress(it) }) throw IOException("仅允许明确选择的局域网私有地址；不接受公网、回环或组播目标")
                val address = addresses.firstOrNull { it is Inet4Address } ?: addresses.first()
                val path = parsed.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
                if (!path.startsWith('/') || path.length > 1024 || path.any { it.isISOControl() }) throw IOException("打印机 URI 路径不正确")
                if (ExactPrinterPath.hasHttpDotSegment(path)) throw IOException("打印路径包含会被网络层折叠的完整点段，无法保持原打印队列")
                return LanTarget(scheme, address, port, path)
            }
        }
    }

    companion object {
        private const val PRINT_JOB = 0x0002
        private const val VALIDATE_JOB = 0x0004
        private const val CANCEL_JOB = 0x0008
        private const val GET_JOB_ATTRIBUTES = 0x0009
        private const val GET_PRINTER_ATTRIBUTES = 0x000b
        private val REQUEST_IDS = AtomicInteger(1)
        private val TIMEOUTS = Timer("ipp-request-timeouts", true)
        private val RESOLVER = Executors.newFixedThreadPool(2) { runnable -> Thread(runnable, "ipp-lan-resolver").apply { isDaemon = true } }
        // Avoid AtomicInteger.updateAndGet (Android API 24); this application still supports API 21.
        private fun nextRequestId(): Int = synchronized(REQUEST_IDS) {
            val next = if (REQUEST_IDS.get() >= Int.MAX_VALUE) 1 else REQUEST_IDS.get() + 1
            REQUEST_IDS.set(next)
            next
        }
        private fun sameEndpoint(first: LanTarget, second: LanTarget): Boolean =
            first.scheme == second.scheme && first.port == second.port && PrinterAddressIdentity.same(first.address, second.address)
        private fun isLanAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isMulticastAddress) return false
            if (address is Inet4Address) {
                val bytes = address.address.map { it.toInt() and 0xff }
                return bytes[0] == 10 || (bytes[0] == 172 && bytes[1] in 16..31) ||
                    (bytes[0] == 192 && bytes[1] == 168) || (bytes[0] == 169 && bytes[1] == 254)
            }
            return address is Inet6Address && (address.isLinkLocalAddress || (address.address[0].toInt() and 0xfe) == 0xfc)
        }
        private fun jobStateText(state: Int?): String = when (state) {
            3 -> "打印机队列等待中"; 4 -> "打印作业已挂起"; 5 -> "打印机正在处理"; 6 -> "打印作业已暂停"
            7 -> "打印机报告作业已取消"; 8 -> "打印机报告作业已中止"; 9 -> "打印机报告作业已完成"
            else -> "打印机未提供明确作业状态；请人工确认"
        }
    }
}

/** Inet6Address.equals compares address bytes but deliberately ignores its interface scope. */
internal object PrinterAddressIdentity {
    fun same(first: InetAddress, second: InetAddress): Boolean {
        if (first != second) return false
        if (first !is Inet6Address || second !is Inet6Address) return true
        fun scope(address: Inet6Address): String {
            // An interface-object address and a numeric-scope address for the same
            // actual interface share its positive index; host labels are irrelevant.
            if (address.scopeId > 0) return "index:${address.scopeId}"
            val networkInterface = address.scopedInterface ?: return "unscoped"
            return if (networkInterface.index > 0) "index:${networkInterface.index}" else "name:${networkInterface.name}"
        }
        return scope(first) == scope(second)
    }
}

