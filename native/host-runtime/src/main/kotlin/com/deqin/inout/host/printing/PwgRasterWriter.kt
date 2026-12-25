package com.deqin.inout.host.printing

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Single-sided, single-page A4 PWG Raster (PWG 5102.4-2012).
 *
 * The caller supplies the complete A4 canvas; this encoder never lays out or resizes a label.
 * [encode] emits srgb_8; [encodeGrayscale] emits sgray_8. The printer must advertise the
 * selected type and resolution before either stream is submitted as image/pwg-raster.
 *
 * Header offsets: section 4.3, table 1; row/pixel compression: section 4.4.
 * https://ftp.pwg.org/pub/pwg/candidates/cs-ippraster10-20120420-5102.4.pdf
 */
object PwgRasterWriter {
    const val MIME_TYPE = "image/pwg-raster"
    private const val HEADER_SIZE = 1796

    fun encode(bitmap: Bitmap, dpi: Int): ByteArray = encodeBitmap(bitmap, dpi, 3)

    fun encodeGrayscale(bitmap: Bitmap, dpi: Int): ByteArray = encodeBitmap(bitmap, dpi, 1)

    private fun encodeBitmap(bitmap: Bitmap, dpi: Int, components: Int): ByteArray {
        require(!bitmap.isRecycled) { "打印图片已经释放，请重新生成标签" }
        require(dpi in 1..1200) { "不支持此打印分辨率" }
        val expectedWidth = (210.0 * dpi / 25.4).roundToInt()
        val expectedHeight = (297.0 * dpi / 25.4).roundToInt()
        require(abs(bitmap.width - expectedWidth) <= 1 &&
            abs(bitmap.height - expectedHeight) <= 1) { "PWG打印需要完整的A4页面" }
        val output = ByteArrayOutputStream()
        output.write(byteArrayOf(0x52, 0x61, 0x53, 0x32)) // RaS2, network byte order.
        output.write(pageHeader(bitmap.width, bitmap.height, dpi, components))
        val pixels = IntArray(bitmap.width)
        writeRows(output, bitmap.width, bitmap.height, components) { y, row ->
            bitmap.getPixels(pixels, 0, bitmap.width, 0, y, bitmap.width, 1)
            var offset = 0
            for (pixel in pixels) {
                // Flatten transparency against white, even if a caller supplies an ARGB canvas.
                val alpha = pixel ushr 24
                val red = composite((pixel ushr 16) and 255, alpha)
                val green = composite((pixel ushr 8) and 255, alpha)
                val blue = composite(pixel and 255, alpha)
                if (components == 1) {
                    row[offset++] = gray(red, green, blue).toByte()
                } else {
                    row[offset++] = red.toByte()
                    row[offset++] = green.toByte()
                    row[offset++] = blue.toByte()
                }
            }
        }
        return output.toByteArray()
    }

    private fun composite(value: Int, alpha: Int): Int =
        (value * alpha + 255 * (255 - alpha) + 127) / 255

    // sGray uses sRGB transfer, so convert luminance in linear light, then encode again.
    private val linear = DoubleArray(256) { value ->
        val component = value / 255.0
        if (component <= 0.04045) component / 12.92 else ((component + 0.055) / 1.055).pow(2.4)
    }
    private val grayEncoding = IntArray(4096) { value ->
        val luminance = value / 4095.0
        val encoded = if (luminance <= 0.0031308) 12.92 * luminance
        else 1.055 * luminance.pow(1.0 / 2.4) - 0.055
        (encoded * 255).roundToInt().coerceIn(0, 255)
    }

    private fun gray(red: Int, green: Int, blue: Int): Int {
        if (red == green && green == blue) return red
        val luminance = 0.2126 * linear[red] + 0.7152 * linear[green] + 0.0722 * linear[blue]
        return grayEncoding[(luminance * 4095).roundToInt().coerceIn(0, 4095)]
    }

    /** All reserved header octets stay zero; do not write CUPS-only float fields. */
    internal fun pageHeader(width: Int, height: Int, dpi: Int, components: Int): ByteArray {
        require(width > 0 && height > 0 && dpi > 0 && components in listOf(1, 3))
        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        fun integer(offset: Int, value: Int) { header.putInt(offset, value) }
        fun text(offset: Int, value: String) {
            val bytes = value.toByteArray(Charsets.US_ASCII)
            require(bytes.size < 64)
            bytes.copyInto(header.array(), offset)
        }
        text(0, "PwgRaster")
        integer(276, dpi)
        integer(280, dpi)
        integer(340, 1) // NumCopies; Duplex/Tumble/Orientation remain one-sided portrait.
        integer(352, 595) // A4, integer points as in the CUPS PWG header initializer.
        integer(356, 841)
        integer(372, width)
        integer(376, height)
        integer(384, 8)
        integer(388, components * 8)
        integer(392, rowSize(width, components))
        integer(396, 0) // Chunky pixels, never planar or banded.
        integer(400, if (components == 3) 19 else 18) // sRGB / sGray.
        integer(420, components)
        integer(452, 1) // TotalPageCount.
        integer(456, 1) // CrossFeedTransform.
        integer(460, 1) // FeedTransform.
        // The content image box is unknown to this codec; all four values remain zero.
        text(1732, "iso_a4_210x297mm")
        return header.array()
    }

    /** A row starts with repeat-count minus one, followed by whole-pixel PackBits runs. */
    private fun writeRows(
        output: ByteArrayOutputStream,
        width: Int,
        height: Int,
        components: Int,
        readRow: (Int, ByteArray) -> Unit
    ) {
        var previous = ByteArray(rowSize(width, components))
        var current = ByteArray(previous.size)
        var repetitions = 0
        for (y in 0 until height) {
            readRow(y, current)
            if (repetitions > 0 && repetitions < 256 && current.contentEquals(previous)) {
                repetitions++
            } else {
                if (repetitions > 0) writeRow(output, previous, components, repetitions)
                val spare = previous
                previous = current
                current = spare
                repetitions = 1
            }
        }
        if (repetitions > 0) writeRow(output, previous, components, repetitions)
    }

    private fun rowSize(width: Int, components: Int): Int {
        val size = width.toLong() * components
        require(size in 1..Int.MAX_VALUE.toLong()) { "打印页面过大" }
        return size.toInt()
    }

    private fun writeRow(output: ByteArrayOutputStream, row: ByteArray, components: Int, repeat: Int) {
        output.write(repeat - 1)
        val width = row.size / components
        fun equal(left: Int, right: Int): Boolean = (0 until components).all {
            row[left * components + it] == row[right * components + it]
        }
        var pixel = 0
        while (pixel < width) {
            var run = 1
            while (run < 128 && pixel + run < width && equal(pixel, pixel + run)) run++
            if (run > 1) {
                output.write(run - 1)
                output.write(row, pixel * components, components)
                pixel += run
            } else {
                val start = pixel++
                while (pixel - start < 128 && pixel < width) {
                    if (pixel + 1 < width && equal(pixel, pixel + 1)) break
                    pixel++
                }
                val count = pixel - start
                output.write(if (count == 1) 0 else 257 - count)
                output.write(row, start * components, count * components)
            }
        }
    }

    /** Small, pure-JVM codec seam for golden vectors; does not need an Android Bitmap. */
    internal fun compressRows(rows: List<ByteArray>, components: Int): ByteArray {
        require(rows.isNotEmpty() && components in listOf(1, 3))
        val rowSize = rows.first().size
        require(rowSize > 0 && rowSize % components == 0 && rows.all { it.size == rowSize })
        return ByteArrayOutputStream().also { output ->
            writeRows(output, rowSize / components, rows.size, components) { y, target ->
                rows[y].copyInto(target)
            }
        }.toByteArray()
    }

    /**
     * Golden codec checks: official section 4.4.2 RGB example (87 bytes), 128-pixel
     * run/literal boundaries, and the 256-row repeat boundary. Callable from a JVM harness.
     */
    internal fun verifyTestVectors() {
        val white = byteArrayOf(-1, -1, -1)
        val yellow = byteArrayOf(-1, -1, 0)
        val blue = byteArrayOf(0, 0, -1)
        val green = byteArrayOf(0, -1, 0)
        val red = byteArrayOf(-1, 0, 0)
        fun row(vararg colors: ByteArray) = colors.fold(byteArrayOf()) { a, color -> a + color }
        val first = row(white, yellow, yellow, yellow, white, white, white, white)
        val rows = listOf(
            first,
            row(yellow, blue, yellow, white, white, white, green, white),
            row(yellow, yellow, white, white, white, green, green, green),
            row(yellow, yellow, yellow, white, white, white, green, white),
            first,
            row(*Array(8) { white }),
            row(*Array(8) { red }),
            row(*Array(8) { red })
        )
        val official = """
            00 00 FF FF FF 02 FF FF 00 03 FF FF FF
            00 FE FF FF 00 00 00 FF FF FF 00 02 FF FF FF FF 00 FF 00 FF FF FF
            00 01 FF FF 00 02 FF FF FF 02 00 FF 00
            00 02 FF FF 00 02 FF FF FF FF 00 FF 00 FF FF FF
            00 00 FF FF FF 02 FF FF 00 03 FF FF FF
            00 07 FF FF FF
            01 07 FF 00 00
        """.trimIndent().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
        check(official.size == 87 && compressRows(rows, 3).contentEquals(official))
        check(compressRows(listOf(ByteArray(128) { 42 }), 1)
            .contentEquals(byteArrayOf(0, 127, 42)))
        check(compressRows(listOf(ByteArray(129) { 42 }), 1)
            .contentEquals(byteArrayOf(0, 127, 42, 0, 42)))
        check(compressRows(listOf(ByteArray(128) { it.toByte() }), 1)
            .contentEquals(byteArrayOf(0, 129.toByte()) + ByteArray(128) { it.toByte() }))
        check(compressRows(List(257) { byteArrayOf(10) }, 1)
            .contentEquals(byteArrayOf(255.toByte(), 0, 10, 0, 0, 10)))
        val header = pageHeader(2480, 3508, 300, 3)
        val reader = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        check(header.size == HEADER_SIZE && reader.getInt(276) == 300 &&
            reader.getInt(372) == 2480 && reader.getInt(376) == 3508 &&
            reader.getInt(392) == 7440 && reader.getInt(400) == 19 && reader.getInt(452) == 1)
        check((424 until 452).all { header[it] == 0.toByte() })
    }
}

