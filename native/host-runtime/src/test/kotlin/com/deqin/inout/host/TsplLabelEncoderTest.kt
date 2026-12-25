package com.deqin.inout.host

import com.deqin.inout.host.printing.TsplLabelEncoder
import org.junit.Assert.*
import org.junit.Test

class TsplLabelEncoderTest {
    @Test fun matchesOfficialTscBitmapExampleWithZeroBlackMsbFirst(){
        // Independent visual fixture from TSC Programming3.0 printed page68, not ESC/POS bits.
        val rows=listOf("0000000000000000","0000000000000000","0000000000000000","0000011111111111",
            "0000001111111111","0001000111111111","0001100011111111","0001110001111111",
            "0001111000111111","0001111100011111","0001111110001111","0001111111000111",
            "0001111111100011","0001111111110111","0001111111111111","0001111111111111")
        val pixels=rows.joinToString("").map{if(it=='0')0xff000000.toInt() else 0xffffffff.toInt()}.toIntArray()
        val expected=intArrayOf(0,0,0,0,0,0,7,255,3,255,17,255,24,255,28,127,30,63,31,31,31,143,31,199,31,227,31,247,31,255,31,255).map{it.toByte()}.toByteArray()
        assertArrayEquals(expected,TsplLabelEncoder.packArgb(pixels,16,16))
    }
    @Test fun transparencyBlendsToWhiteAndPaddingDoesNotPrint(){
        assertArrayEquals(byteArrayOf(0x7f),TsplLabelEncoder.packArgb(intArrayOf(0xff000000.toInt()),1,1))
        assertArrayEquals(byteArrayOf(0xff.toByte()),TsplLabelEncoder.packArgb(intArrayOf(0x00000000),1,1))
        assertArrayEquals(byteArrayOf(0xff.toByte(),0x7f),TsplLabelEncoder.packArgb(IntArray(9){if(it==8)0xff000000.toInt() else 0xffffffff.toInt()},9,1))
    }
    @Test fun finite80SquareJobUsesOnePrintCommandAndConfirmedCopies(){
        val payload=TsplLabelEncoder.encodeArgb640(IntArray(640*640){-1},3)
        val header="SIZE 80 mm,80 mm\r\nDIRECTION 1\r\nREFERENCE 0,0\r\nSET RIBBON OFF\r\nCLS\r\nBITMAP 0,0,80,640,0,".toByteArray(Charsets.US_ASCII)
        val tail="\r\nPRINT 1,3\r\n".toByteArray(Charsets.US_ASCII)
        assertEquals(header.size+51200+tail.size,payload.size)
        assertArrayEquals(header,payload.copyOfRange(0,header.size))
        assertTrue(payload.copyOfRange(header.size,header.size+51200).all{it==0xff.toByte()})
        assertArrayEquals(tail,payload.takeLast(tail.size).toByteArray())
    }
    @Test fun malformedRasterAndCopiesNeverProducePrinterCommands(){
        listOf(0,11).forEach{copies->try{TsplLabelEncoder.encodeArgb640(IntArray(640*640),copies);fail("Reject")}catch(_:IllegalArgumentException){}}
        try{TsplLabelEncoder.encodeArgb640(IntArray(639*640));fail("Reject")}catch(_:IllegalArgumentException){}
    }
}
