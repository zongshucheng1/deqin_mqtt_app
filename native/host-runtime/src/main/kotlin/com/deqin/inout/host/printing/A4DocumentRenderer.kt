package com.deqin.inout.host.printing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

internal data class RenderedA4Document(val bytes: ByteArray, val mimeType: String, val dpi: Int)

/** One complete label on one white A4 portrait page, preserving the label's own blank area. */
internal object A4DocumentRenderer {
    const val MEDIA = "iso_a4_210x297mm"
    const val PDF = "application/pdf"
    const val JPEG = "image/jpeg"
    const val PWG = "image/pwg-raster"
    const val MAX_DOCUMENT_BYTES = 64 * 1024 * 1024
    private const val MAX_INPUT_BYTES = 16 * 1024 * 1024
    private const val MAX_INPUT_PIXELS = 24_000_000L
    private const val MARGIN_MM = 10f

    fun render(png: ByteArray, format: String, dpi: Int = 300, pwgDocumentType: String = "srgb_8", paper: PaperSpec = PaperSpec()): RenderedA4Document {
        val label = try { decodeLabel(png) } catch (error: OutOfMemoryError) {
            throw IOException("手机内存不足，无法读取二维码图片", error)
        }
        try {
            val bytes = when (format) {
                PDF -> pdf(label, paper)
                JPEG, PWG -> {
                    val bitmap = a4Bitmap(label, dpi, paper)
                    try {
                        if (format == JPEG) {
                            ByteArrayOutputStream().use { output ->
                                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, output)) {
                                    throw IOException("A4 JPEG 转换失败")
                                }
                                output.toByteArray()
                            }
                        } else {
                            when (pwgDocumentType) {
                                "srgb_8" -> PwgRasterWriter.encode(bitmap, dpi)
                                "sgray_8" -> PwgRasterWriter.encodeGrayscale(bitmap, dpi)
                                else -> throw IOException("暂不支持打印机要求的 PWG 像素格式：$pwgDocumentType")
                            }
                        }
                    } finally { bitmap.recycle() }
                }
                else -> throw IOException("暂不支持打印格式 $format，请使用系统打印")
            }
            if (bytes.isEmpty() || bytes.size > MAX_DOCUMENT_BYTES) throw IOException("A4 打印文件过大")
            return RenderedA4Document(bytes, format, dpi)
        } catch (error: OutOfMemoryError) {
            throw IOException("手机内存不足，无法生成此分辨率的 A4 页面，请使用系统打印", error)
        } finally { label.recycle() }
    }

    fun renderPdf(png: ByteArray): ByteArray = render(png, PDF).bytes

    private fun decodeLabel(bytes: ByteArray): Bitmap {
        if (bytes.isEmpty() || bytes.size > MAX_INPUT_BYTES) throw IOException("二维码图片为空或超过 16 MB")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth.toLong() * bounds.outHeight > MAX_INPUT_PIXELS) {
            throw IOException("二维码图片尺寸无效或过大")
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: throw IOException("无法解码二维码图片")
    }

    private fun pdf(label: Bitmap, paper: PaperSpec): ByteArray {
        val document = PdfDocument()
        try {
            // PDF uses integer PostScript points (72 points/inch).
            val width = (paper.widthMm * 72 / 25.4).roundToInt()
            val height = (paper.heightMm * 72 / 25.4).roundToInt()
            val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, 1).create())
            drawLabel(page.canvas, label, width, height, (if(paper.isA4) MARGIN_MM else 0f) * 72f / 25.4f, paper, 72)
            document.finishPage(page)
            return ByteArrayOutputStream().use { output -> document.writeTo(output); output.toByteArray() }
        } finally { document.close() }
    }

    private fun a4Bitmap(label: Bitmap, dpi: Int, paper: PaperSpec): Bitmap {
        if (dpi !in 72..600) throw IOException("不支持生成 $dpi DPI 的 A4 页面")
        val width = (paper.widthMm * dpi / 25.4).roundToInt()
        val height = (paper.heightMm * dpi / 25.4).roundToInt()
        val required = width.toLong() * height * 4
        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        if (required > 150L * 1024 * 1024 || required > available * 2 / 3) {
            throw IOException("打印机要求 $dpi DPI，手机内存不足以安全生成 A4 光栅，请使用系统打印")
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            drawLabel(Canvas(bitmap), label, width, height, (if(paper.isA4) MARGIN_MM else 0f) * dpi / 25.4f, paper, dpi)
            return bitmap
        } catch (error: Throwable) {
            bitmap.recycle()
            throw error
        }
    }

    private fun drawLabel(canvas: Canvas, label: Bitmap, width: Int, height: Int, margin: Float, paper: PaperSpec, dpi: Int) {
        canvas.drawColor(Color.WHITE)
        val availableWidth = width - margin * 2
        val availableHeight = height - margin * 2
        val scale = min(availableWidth / label.width, availableHeight / label.height)
        val drawWidth = label.width * scale
        val drawHeight = label.height * scale
        val dx = (paper.horizontalOffsetMm * dpi / 25.4).toFloat()
        val dy = (paper.verticalOffsetMm * dpi / 25.4).toFloat()
        val destination = RectF((width - drawWidth) / 2 + dx, (height - drawHeight) / 2 + dy,
            (width + drawWidth) / 2 + dx, (height + drawHeight) / 2 + dy)
        if(destination.left < 0 || destination.top < 0 || destination.right > width || destination.bottom > height)
            throw IOException("配置偏移会裁切标签，拒绝发送")
        canvas.drawBitmap(label, null, destination,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
    }
}

