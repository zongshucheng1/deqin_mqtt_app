package com.deqin.inout.host.printing

import java.io.IOException
import java.util.Locale

/** Pure capability-to-job policy. Raster input DPI and optional output-quality DPI are distinct. */
internal object IppJobOptions {
    private const val PWG = "image/pwg-raster"
    private val removableOptional = setOf("number-up", "printer-resolution")

    fun build(
        capabilities: IppCodec.Response,
        mediaKeyword: String?,
        documentMime: String,
        documentDpi: Int,
        copies: Int,
        paper: PaperSpec = PaperSpec()
    ): List<IppCodec.Attribute> {
        if (copies !in 1..20) throw IOException("打印份数必须在 1 到 20 之间")
        val creationAttributes = capabilities.strings("job-creation-attributes-supported", IppCodec.PRINTER).toSet()
        fun canCreate(name: String) = creationAttributes.isEmpty() || name in creationAttributes
        val options = arrayListOf(
            IppCodec.integer("copies", copies),
            // A4/simplex are requirements, not optional quality hints. Never silently remove them.
            IppCodec.text("sides", IppCodec.KEYWORD, "one-sided")
        )
        if (mediaKeyword != null) {
            if (!paper.matchesKeyword(mediaKeyword)) {
                throw IOException("打印纸张必须匹配 ${paper.display}")
            }
            options.add(IppCodec.text("media", IppCodec.KEYWORD, mediaKeyword))
        } else {
            options.add(IppCodec.collection("media-col", listOf(
                IppCodec.collection("media-size", listOf(
                    IppCodec.integer("x-dimension", paper.xDimension), IppCodec.integer("y-dimension", paper.yDimension)
                ))
            )))
        }

        val supportsOneUp = canCreate("number-up") && capabilities.values("number-up-supported", IppCodec.PRINTER)
            .any { it.containsInteger(1) }
        if (supportsOneUp) {
            options.add(IppCodec.integer("number-up", 1))
        } else if (capabilities.firstInt("number-up-default", IppCodec.PRINTER)?.let { it != 1 } == true) {
            throw IOException("打印机默认合并多页且不允许设置每页一张，请使用系统打印")
        }

        if (canCreate("orientation-requested") &&
            capabilities.values("orientation-requested-supported", IppCodec.PRINTER).any { it.integer() == 3 }) {
            options.add(IppCodec.integer("orientation-requested", 3, IppCodec.ENUM))
        }

        if (documentMime == PWG) {
            if (!supportsExactDpi(capabilities, "pwg-raster-document-resolution-supported", documentDpi)) {
                throw IOException("打印机未明确支持 $documentDpi DPI 的 PWG 文档，不能提交该光栅")
            }
            // HWResolution in the PWG header remains documentDpi even when this Job option is absent.
            // For example: PWG supports 300/600, while the optional Job setting supports only 600.
            if ("printer-resolution" in creationAttributes &&
                supportsExactDpi(capabilities, "printer-resolution-supported", documentDpi)) {
                options.add(IppCodec.resolution("printer-resolution", documentDpi))
            }
        }
        // PDF/JPEG document rasterization DPI is not a request for printer output-quality DPI.
        return options
    }

    /** Only Validate-Job may use this: it has not submitted document bytes or created a print job. */
    fun withoutRejectedOptional(
        options: List<IppCodec.Attribute>,
        validation: IppCodec.Response
    ): List<IppCodec.Attribute>? {
        if (validation.status != 0x040b) return null
        val rejected = validation.attributes.filter { it.group == IppCodec.UNSUPPORTED }.map { it.name }.toSet()
        val sent = options.map { it.name }.toSet()
        if (rejected.isEmpty() || !removableOptional.containsAll(rejected) || !sent.containsAll(rejected)) return null
        return options.filterNot { it.name in rejected }
    }

    private fun supportsExactDpi(capabilities: IppCodec.Response, name: String, dpi: Int): Boolean =
        capabilities.values(name, IppCodec.PRINTER).any { value ->
            // The writer's HWResolution is integer dots/inch. Do not treat rounded dpcm as exact DPI.
            value.tag == IppCodec.RESOLUTION && value.bytes.size == 9 &&
                value.bytes[8].toInt() == 3 && value.squareDpi() == dpi
        }
}

