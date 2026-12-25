package com.deqin.inout.host

import com.deqin.inout.host.printing.UsbBulkWriter
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class UsbBulkWriterTest {
    @Test fun durableIntentPrecedesFirstByteAndPartialWritesOnlyAdvance(){
        var intended=false;val offsets=mutableListOf<Int>()
        val sent=UsbBulkWriter.write(20000,{intended=true},{0}){offset,count,timeout->
            assertTrue(intended);assertTrue(count<=16384);assertEquals(5000,timeout);offsets+=offset
            if(offset==0)100 else count
        }
        assertEquals(20000,sent);assertEquals(listOf(0,100,16484),offsets)
    }
    @Test fun timeoutOrRejectedTransferNeverRetriesAlreadyWrittenBytes(){
        val offsets=mutableListOf<Int>()
        try{UsbBulkWriter.write(20000,{},{0}){offset,count,_->offsets+=offset;if(offset==0)count else -1};fail("Must fail")}
        catch(_:IOException){}
        assertEquals(listOf(0,16384),offsets)
    }
    @Test fun authorizationFailurePreventsAnyUsbWrite(){
        var calls=0
        try{UsbBulkWriter.write(10,{error("FENCED")}){_,_,_->calls++;10};fail("Must fail")}
        catch(_:IllegalStateException){}
        assertEquals(0,calls)
    }
    @Test fun totalTransferDeadlineIsBoundedAndNeverRestartsThePayload(){
        var now=0L;var calls=0
        try{UsbBulkWriter.write(20000,{},{now}){_,_,_->calls++;now=30001;1};fail("Must fail")}
        catch(_:IOException){}
        assertEquals(1,calls)
    }
}
