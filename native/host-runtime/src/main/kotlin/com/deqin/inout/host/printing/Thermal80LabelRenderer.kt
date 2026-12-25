package com.deqin.inout.host.printing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import com.google.gson.JsonObject

/** Reflow frozen business text, retaining the exact frozen QR and its quiet zone. */
object Thermal80LabelRenderer {
    fun render(png: ByteArray, thermalLabel: JsonObject): IntArray {
        require(png.size in 1..16*1024*1024) { "标签图片大小无效" }
        val paint = Paint().apply { color=Color.BLACK; isAntiAlias=false; isFilterBitmap=false }
        fun font(size: Int,bold: Boolean) {
            paint.textSize=size.toFloat()
            paint.typeface=Typeface.create("sans-serif",if(bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val plan=Thermal80Layout.plan(thermalLabel) { text,size,bold -> font(size,bold); paint.measureText(text) }
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(png,0,png.size,bounds)
        require(bounds.outWidth==plan.sourceWidth && bounds.outHeight==plan.sourceHeight) { "冻结标签图片尺寸不匹配，未发送打印" }
        val source=BitmapFactory.decodeByteArray(png,0,png.size,BitmapFactory.Options().apply { inPreferredConfig=Bitmap.Config.ARGB_8888 })
            ?: error("无法读取冻结标签图片")
        val output=Bitmap.createBitmap(Thermal80Layout.DOTS,Thermal80Layout.DOTS,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(output)
            canvas.drawColor(Color.WHITE)
            for(text in plan.text) {
                font(text.size,text.bold)
                val metrics=paint.fontMetrics
                require(text.baseline+metrics.top>=0 && text.baseline+metrics.bottom<=Thermal80Layout.DOTS &&
                    text.x+paint.measureText(text.value)<=Thermal80Layout.DOTS) { "标签文字超出80×80纸面，未发送打印" }
                canvas.drawText(text.value,text.x.toFloat(),text.baseline.toFloat(),paint)
            }
            paint.style=Paint.Style.STROKE;paint.strokeWidth=1f
            for(box in plan.boxes) canvas.drawRect(box.x.toFloat(),box.y.toFloat(),(box.x+box.width).toFloat(),(box.y+box.height).toFloat(),paint)
            paint.style=Paint.Style.FILL
            val from=plan.sourceQr;val to=plan.qr
            canvas.drawBitmap(source,Rect(from.x,from.y,from.x+from.width,from.y+from.height),
                Rect(to.x,to.y,to.x+to.width,to.y+to.height),paint)
            return IntArray(Thermal80Layout.DOTS*Thermal80Layout.DOTS).also {
                output.getPixels(it,0,Thermal80Layout.DOTS,0,0,Thermal80Layout.DOTS,Thermal80Layout.DOTS)
            }
        } finally { output.recycle();source.recycle() }
    }
}
