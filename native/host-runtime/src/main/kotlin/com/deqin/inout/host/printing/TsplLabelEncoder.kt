package com.deqin.inout.host.printing

import java.io.ByteArrayOutputStream

/** GE540, direct thermal, 80 mm square at 8 dots/mm. No paper calibration or guessed gap. */
object TsplLabelEncoder {
    const val DOTS=640
    const val MAX_PAYLOAD_BYTES=16*1024*1024
    // TSC TSPL/TSPL2 Programming Manual3.0, BITMAP example (printed pp68-69):
    // bits are MSB first; zero is a printed black dot, one is white. Not ESC/POS polarity.
    const val SPEC_URL="https://fs.tscprinters.com/system/files/31-0000001-00_tspl_tspl2_programming_3_0.pdf"
    fun packArgb(pixels:IntArray,width:Int,height:Int):ByteArray {
        require(width in 1..DOTS&&height in 1..DOTS&&pixels.size==width*height)
        val stride=(width+7)/8
        val data=ByteArray(stride*height){0xff.toByte()}
        pixels.forEachIndexed { index,pixel ->
            val alpha=(pixel ushr 24) and 255
            // Composite transparency on white before thresholding; never print transparent black.
            val red=(((pixel ushr 16) and 255)*alpha+255*(255-alpha))/255
            val green=(((pixel ushr 8) and 255)*alpha+255*(255-alpha))/255
            val blue=((pixel and 255)*alpha+255*(255-alpha))/255
            if(299*red+587*green+114*blue<128000) {
                val x=index%width;val y=index/width;val offset=y*stride+x/8
                data[offset]=(data[offset].toInt() and (1 shl (7-x%8)).inv()).toByte()
            }
        }
        return data
    }
    fun encodeArgb640(pixels:IntArray,copies:Int=1):ByteArray {
        require(copies in 1..10) { "USB_COPIES_INVALID" }
        require(pixels.size==DOTS*DOTS) { "USB_LABEL_BITMAP_INVALID" }
        val raster=packArgb(pixels,DOTS,DOTS)
        val out=ByteArrayOutputStream(raster.size+160)
        out.write("SIZE 80 mm,80 mm\r\nDIRECTION 1\r\nREFERENCE 0,0\r\nSET RIBBON OFF\r\nCLS\r\nBITMAP 0,0,80,640,0,".toByteArray(Charsets.US_ASCII))
        out.write(raster)
        out.write("\r\nPRINT 1,$copies\r\n".toByteArray(Charsets.US_ASCII))
        return out.toByteArray().also { require(it.size in 1..MAX_PAYLOAD_BYTES) }
    }
}
