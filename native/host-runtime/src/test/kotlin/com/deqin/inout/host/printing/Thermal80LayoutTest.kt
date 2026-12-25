package com.deqin.inout.host.printing

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

class Thermal80LayoutTest {
    private val measure:(String,Int,Boolean)->Float = { value,size,_ ->
        var width=0f;var offset=0
        while(offset<value.length){val cp=Character.codePointAt(value,offset);width+=if(cp<128) size*0.55f else size.toFloat();offset+=Character.charCount(cp)}
        width
    }
    private fun metadata(kind:String="PEELING"):JsonObject {
        val record=JsonObject().apply {
            addProperty("id","1001");addProperty("warehouseType",kind);addProperty("recordNo","IN202610250001")
            addProperty("quantity","100");addProperty("unit",if(kind=="RAW_WOOD") "根" else "张")
            addProperty("recordDate","2026-10-25");addProperty("sourceLabel","APP人工入库");addProperty("stockStatus","IN_STOCK")
            add("detail",JsonObject().apply {
                if(kind=="RAW_WOOD") {
                    addProperty("woodSpecification","桉木");addProperty("woodGrade","A");addProperty("supplierName","测试供应商")
                    addProperty("vehiclePlateNo","粤A12345");addProperty("woodPercentage","80");addProperty("largeDiameterRatioPct","50")
                    addProperty("diameter14RatioPct","20");addProperty("storageArea","一区");addProperty("unitPrice","100")
                    addProperty("totalPrice","10000")
                    for(diameter in listOf(6,8,10,12,14,16,18,20,22,24,26,28,30,32))addProperty("tally${diameter}cmCount",diameter)
                } else {
                    addProperty("lengthMm","1270");addProperty("widthMm","640");addProperty("thicknessMm","1.5")
                    addProperty("customerName","测试客户");addProperty("team","早班");addProperty("grade","A")
                    addProperty("machineNumber","1");addProperty("qualityRatioPct","95")
                }
            })
        }
        val raw=kind=="RAW_WOOD"
        return JsonObject().apply {
            addProperty("template","GE540_80_V1");add("record",record)
            addProperty("sourceImageWidth",if(raw)1240 else 900);addProperty("sourceImageHeight",if(raw)1754 else 1350)
            addProperty("qrX",if(raw)828 else 592);addProperty("qrY",if(raw)1294 else 994);addProperty("qrSize",if(raw)340 else 260)
        }
    }
    @Test fun everyWarehouseFitsSquareAndRetainsFrozenBatchAndQuantity() {
        for(kind in listOf("RAW_WOOD","PEELING","DRYING","WOOD_CORE","WHITE_BARK")) {
            val plan=Thermal80Layout.plan(metadata(kind),measure)
            assertTrue(plan.text.any { it.value.contains("IN202610250001") })
            assertTrue(plan.text.any { it.value.contains("数量：100") })
            assertEquals(176,plan.qr.width);assertEquals(plan.qr.width,plan.qr.height)
            for(text in plan.text){assertTrue(text.x>=0);assertTrue(text.baseline<640);assertTrue(text.x+measure(text.value,text.size,text.bold)<=624)}
            for(box in plan.boxes)assertTrue(box.y+box.height<=plan.qr.y-16)
        }
    }
    @Test fun rawWoodPreservesAllFourteenDiameterCells() {
        val plan=Thermal80Layout.plan(metadata("RAW_WOOD"),measure)
        assertEquals(14,plan.boxes.size)
        for(diameter in listOf(6,8,10,12,14,16,18,20,22,24,26,28,30,32))assertTrue(plan.text.any {it.value=="${diameter}公分"})
    }
    @Test fun unrecognizedScalarFieldsArePrintedRatherThanDropped() {
        val input=metadata();input.getAsJsonObject("record").getAsJsonObject("detail").addProperty("newField","MUST_REMAIN")
        assertTrue(Thermal80Layout.plan(input,measure).text.any { it.value.contains("MUST_REMAIN") })
    }
    @Test fun overfullLabelFailsBeforeAnyTransportRatherThanTruncating() {
        val input=metadata();input.getAsJsonObject("record").getAsJsonObject("detail").addProperty("customerName","完整内容".repeat(300))
        try{Thermal80Layout.plan(input,measure);fail("Expected explicit overflow failure")}catch(error:IllegalArgumentException){assertTrue(error.message.orEmpty().contains("未发送"))}
    }
    @Test fun mismatchedFrozenQrGeometryIsRejected() {
        val input=metadata();input.addProperty("qrX",591)
        try{Thermal80Layout.plan(input,measure);fail("Expected geometry check")}catch(error:IllegalArgumentException){assertTrue(error.message.orEmpty().contains("布局不匹配"))}
    }
    @Test fun unsupportedTemplateAndNestedDetailFailClosed() {
        val input=metadata();input.addProperty("template","UNKNOWN")
        try{Thermal80Layout.plan(input,measure);fail()}catch(_:IllegalArgumentException){}
        val nested=metadata();nested.getAsJsonObject("record").getAsJsonObject("detail").add("unknown",JsonObject())
        try{Thermal80Layout.plan(nested,measure);fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun completeUnicodeCodePointsSurviveWrapping() {
        val input=metadata();input.getAsJsonObject("record").getAsJsonObject("detail").addProperty("customerName","客户😀😀😀")
        val output=Thermal80Layout.plan(input,measure).text.joinToString(""){it.value}
        assertTrue(output.contains("客户😀😀😀"));assertFalse(output.contains('\uFFFD'))
    }
}
