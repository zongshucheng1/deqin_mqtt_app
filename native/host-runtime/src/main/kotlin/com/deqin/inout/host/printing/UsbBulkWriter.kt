package com.deqin.inout.host.printing

import java.io.IOException

/** Advance only by confirmed byte counts. A failed transfer is never replayed. */
object UsbBulkWriter {
    fun write(size:Int,onSending:()->Unit,clockMs:()->Long={System.nanoTime()/1_000_000},
        transfer:(offset:Int,count:Int,timeoutMs:Int)->Int):Int {
        require(size in 1..TsplLabelEncoder.MAX_PAYLOAD_BYTES)
        onSending()
        val deadline=clockMs()+30000
        var offset=0
        while(offset<size) {
            val remaining=deadline-clockMs()
            if(remaining<=0)throw IOException("USB发送超时，请核对出纸，不会自动重发")
            val count=minOf(16384,size-offset)
            val written=transfer(offset,count,minOf(5000,remaining.toInt()))
            if(written<=0||written>count)throw IOException("USB发送中断，可能已经出纸，请核对后处理，不会自动重发")
            offset+=written
        }
        return offset
    }
}
