package com.deqin.inout.host.printing

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

class PrinterDiscoveryException(val reason: String, message: String) : IllegalStateException(message)

/** A target learned from DNS-SD, never from a subnet scan or guessed queue path. */
data class DiscoveredPrinterEndpoint(val protocol: String, val address: InetAddress, val port: Int,
    val rawPath: String, val printerName: String, val model: String, val printerUuid: String,
    val advertisedFormats: List<String>) {
    val endpointUri: String get() = numericUri(protocol.lowercase(Locale.US), address, port, rawPath)

    companion object {
        fun from(serviceName: String, serviceType: String, address: InetAddress, port: Int,
            attributes: Map<String, ByteArray?>): DiscoveredPrinterEndpoint {
            val protocol = when (serviceType.lowercase(Locale.US).trimEnd('.')) {
                "_ipp._tcp" -> "IPP"
                "_ipps._tcp" -> "IPPS"
                else -> throw PrinterDiscoveryException("PRINTER_SERVICE_UNSUPPORTED", "设备未公布支持的网络打印服务")
            }
            if (!isLanAddress(address)) throw PrinterDiscoveryException("PRINTER_ADDRESS_UNSUPPORTED", "设备地址不属于支持的局域网地址")
            if (address is Inet6Address && address.isLinkLocalAddress && address.scopeId == 0 && address.scopedInterface == null)
                throw PrinterDiscoveryException("PRINTER_IPV6_SCOPE_REQUIRED", "设备IPv6地址缺少网络接口信息，请重新搜索")
            if (port !in 1..65535) throw PrinterDiscoveryException("PRINTER_ENDPOINT_INCOMPLETE", "设备未公布有效打印端口")
            // Android NSD represents a legal key-only DNS-SD TXT record as null,
            // not an empty byte array. Printers may advertise such flags.
            if (attributes.size > 64 || attributes.values.sumOf { it?.size ?: 0 } > 16384)
                throw PrinterDiscoveryException("PRINTER_ENDPOINT_INCOMPLETE", "设备公布的信息过大")
            val txt = attributes.entries.mapNotNull { entry ->
                entry.value?.let { entry.key.lowercase(Locale.US) to decode(it) }
            }.toMap()
            val rp = txt["rp"] ?: throw PrinterDiscoveryException("PRINTER_ENDPOINT_INCOMPLETE", "设备未公布打印路径，无法直接连接")
            val path = resourcePath(rp)
            val model = safeLabel(txt["ty"].orEmpty().ifEmpty { txt["product"].orEmpty() })
            val name = safeLabel(serviceName).ifEmpty { model.ifEmpty { "网络打印机" } }
            val uuid = safeLabel(txt["uuid"].orEmpty()).take(128)
            val formats = txt["pdl"].orEmpty().split(',').map { it.trim().lowercase(Locale.US) }
                .filter { it.isNotEmpty() }.distinct().take(32)
            val endpoint=DiscoveredPrinterEndpoint(protocol,address,port,path,name,model,uuid,formats)
            if(endpoint.endpointUri.length>512)throw PrinterDiscoveryException("PRINTER_PATH_INVALID","设备公布的打印地址过长，当前系统无法保存")
            return endpoint
        }

        private fun decode(value: ByteArray): String {
            if (value.size > 2048) throw PrinterDiscoveryException("PRINTER_ENDPOINT_INCOMPLETE", "设备公布的字段过长")
            return try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString() }
            catch (_: Exception) { throw PrinterDiscoveryException("PRINTER_ENDPOINT_INCOMPLETE", "设备公布的字段编码无效") }
        }
        private fun safeLabel(value: String) = value.filterNot { it.isISOControl() }.take(160)

        /** Preserve escapes, case and interior slashes. Never decode and re-encode a queue name. */
        fun resourcePath(rp: String): String {
            if (rp.isEmpty() || rp.length > 1024 || rp.any { it.isISOControl() || it == '?' || it == '#' || it == '\\' } || rp.contains("://") || rp.startsWith("//"))
                throw PrinterDiscoveryException("PRINTER_PATH_INVALID", "设备公布的打印路径无效")
            val input = if (rp.startsWith('/')) rp else "/$rp"
            val path = StringBuilder()
            var i = 0
            while (i < input.length) {
                val c = input[i]
                if (c == '%') {
                    if (i + 2 >= input.length || input.substring(i+1,i+3).any { it.digitToIntOrNull(16) == null })
                        throw PrinterDiscoveryException("PRINTER_PATH_INVALID", "设备公布的打印路径转义无效")
                    val code = input.substring(i+1,i+3).toInt(16)
                    if (code < 32 || code == 127) throw PrinterDiscoveryException("PRINTER_PATH_INVALID", "设备公布的打印路径包含控制字符")
                    path.append(input.substring(i,i+3)); i += 3
                } else {
                    val point = input.codePointAt(i)
                    val text = String(Character.toChars(point))
                    if (point < 128 && (c.isLetterOrDigit() || c in "/-._~!$&'()*+,;=:@")) path.append(c)
                    else for (byte in text.toByteArray(Charsets.UTF_8)) path.append("%%%02X".format(byte.toInt() and 255))
                    i += Character.charCount(point)
                }
            }
            if (path.length > 2048) throw PrinterDiscoveryException("PRINTER_PATH_INVALID", "设备公布的打印路径过长")
            val rawPath=path.toString()
            if(ExactPrinterPath.hasHttpDotSegment(rawPath))
                throw PrinterDiscoveryException("PRINTER_PATH_INVALID", "打印路径包含会被网络层折叠的完整点段，无法保持原打印队列")
            return rawPath
        }

        fun numericUri(scheme: String, address: InetAddress, port: Int, rawPath: String, escapeScope: Boolean = true): String {
            val host = address.hostAddress ?: error("ADDRESS_REQUIRED")
            val authority = if (address is Inet6Address) "[${if(escapeScope)host.replace("%","%25") else host}]" else host
            return URI("$scheme://$authority:$port$rawPath").toASCIIString()
        }
        fun isLanAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isMulticastAddress) return false
            if (address is Inet4Address) {
                val b = address.address.map { it.toInt() and 255 }
                return b[0] == 10 || b[0] == 172 && b[1] in 16..31 || b[0] == 192 && b[1] == 168 || b[0] == 169 && b[1] == 254
            }
            return address is Inet6Address && (address.isLinkLocalAddress || (address.address[0].toInt() and 0xfe) == 0xfc)
        }
    }
}

/** Reject only complete dot segments that Android's HTTP URL parser would collapse. */
internal object ExactPrinterPath {
    fun hasHttpDotSegment(rawPath:String):Boolean = rawPath.split('/').any { segment ->
        val dots=segment.replace("%2e",".",ignoreCase=true)
        dots=="." || dots==".."
    }
}
