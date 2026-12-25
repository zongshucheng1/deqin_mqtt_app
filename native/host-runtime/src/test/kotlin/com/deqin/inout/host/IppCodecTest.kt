package com.deqin.inout.host.printing

import java.io.IOException
import org.junit.Test

/** Offline JVM vectors; no Android device, printer or HTTP call. */
class IppCodecTest {
    @Test fun knownGetAttributesWireVector() {
        val request = IppCodec.request(0x000b, 1, listOf(IppCodec.Group(IppCodec.OPERATION, listOf(
            IppCodec.text("attributes-charset", IppCodec.CHARSET, "utf-8"),
            IppCodec.text("attributes-natural-language", IppCodec.LANGUAGE, "en"),
            IppCodec.text("printer-uri", IppCodec.URI, "ipp://192.168.1.2:631/")
        ))))
        // Independent literal RFC 8010 layout: 8-byte header, group, tagged lengths and UTF-8.
        val expected = hex("""
            0101000b0000000101
            470012617474726962757465732d6368617273657400057574662d38
            48001b617474726962757465732d6e61747572616c2d6c616e67756167650002656e
            45000b7072696e7465722d75726900166970703a2f2f3139322e3136382e312e323a3633312f03
        """)
        check(request.contentEquals(expected)) { "Get-Printer-Attributes wire vector differs" }
    }

    @Test fun repeatedValuesAndState() {
        val bytes = IppCodec.request(0, 73, listOf(
            IppCodec.Group(IppCodec.OPERATION, listOf(IppCodec.text("attributes-charset", IppCodec.CHARSET, "utf-8"))),
            IppCodec.Group(IppCodec.PRINTER, listOf(
                IppCodec.text("document-format-supported", IppCodec.MIME, "application/pdf", "image/pwg-raster"),
                IppCodec.bool("printer-is-accepting-jobs", true),
                IppCodec.resolution("printer-resolution-supported", 300)
            )),
            IppCodec.Group(IppCodec.JOB, listOf(IppCodec.integer("job-state", 9, IppCodec.ENUM)))
        ))
        val reply = IppCodec.response(bytes, 73)
        check(reply.isSuccessful())
        check(reply.strings("document-format-supported", IppCodec.PRINTER) == listOf("application/pdf", "image/pwg-raster"))
        check(reply.values("printer-is-accepting-jobs").single().bool() == true)
        check(reply.values("printer-resolution-supported").single().squareDpi() == 300)
        check(reply.firstInt("job-state", IppCodec.JOB) == 9)
    }

    @Test fun nestedMediaCollection() {
        val bytes = IppCodec.request(0, 11, listOf(
            IppCodec.Group(IppCodec.OPERATION, listOf(IppCodec.text("attributes-charset", IppCodec.CHARSET, "utf-8"))),
            IppCodec.Group(IppCodec.PRINTER, listOf(IppCodec.collection("media-col-database", listOf(
                IppCodec.text("media-size-name", IppCodec.KEYWORD, "iso_a4_210x297mm"),
                IppCodec.collection("media-size", listOf(
                    IppCodec.integer("x-dimension", 21000), IppCodec.integer("y-dimension", 29700)
                ))
            ))))
        ))
        val media = IppCodec.response(bytes, 11).values("media-col-database").single()
        check(media.members.getValue("media-size-name").single().text() == "iso_a4_210x297mm")
        val size = media.members.getValue("media-size").single()
        check(size.members.getValue("x-dimension").single().integer() == 21000)
        check(size.members.getValue("y-dimension").single().integer() == 29700)
    }

    @Test fun additionalCollectionValueKeepsItsNameAndGroup() {
        val repeated = IppCodec.collection("media-col-database", listOf(
            IppCodec.collection("media-size", listOf(
                IppCodec.integer("x-dimension", 21000), IppCodec.integer("y-dimension", 29700)
            ))
        )).copy(values = listOf(byteArrayOf(), byteArrayOf()))
        val bytes = IppCodec.request(0, 17, listOf(
            IppCodec.Group(IppCodec.OPERATION, listOf(IppCodec.text("attributes-charset", IppCodec.CHARSET, "utf-8"))),
            IppCodec.Group(IppCodec.PRINTER, listOf(repeated, IppCodec.bool("printer-is-accepting-jobs", true)))
        ))
        val response = IppCodec.response(bytes, 17)
        check(response.values("media-col-database", IppCodec.PRINTER).size == 2)
        check(response.values("media-col-database").all {
            it.members.getValue("media-size").single().members.getValue("x-dimension").single().integer() == 21000
        })
        check(response.values("printer-is-accepting-jobs", IppCodec.PRINTER).single().bool() == true)
    }

    @Test fun malformedRepliesFailClosed() {
        val completed = hex("0101000000000007022300096a6f622d737461746500040000000903")
        check(IppCodec.response(completed, 7).firstInt("job-state") == 9)
        expectIOException { IppCodec.response(completed, 8) }
        for (length in 0 until completed.size) expectIOException { IppCodec.response(completed.copyOf(length), 7) }
        // Additional-value tag before any named attribute and an impossible payload length.
        expectIOException { IppCodec.response(hex("01010000000000070444000000014103"), 7) }
        expectIOException { IppCodec.response(hex("01010000000000070444000161ffff03"), 7) }
        // Missing collection member name / unclosed nested collection.
        expectIOException { IppCodec.response(hex("01010000000000070434000161000021000000040000520803"), 7) }
    }

    @Test fun customMediaIntegerRanges() {
        val range = IppCodec.Value(IppCodec.RANGE, hex("0000271000007530")) // 10000..30000
        check(range.containsInteger(21000))
        check(range.containsInteger(29700))
        check(!range.containsInteger(31000))
        check(!IppCodec.Value(IppCodec.RANGE, byteArrayOf(0)).containsInteger(21000))
    }

    private fun expectIOException(block: () -> Unit) {
        try { block(); error("Malformed IPP response was accepted") } catch (_: IOException) { }
    }

    private fun hex(value: String): ByteArray = value.filterNot(Char::isWhitespace).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

