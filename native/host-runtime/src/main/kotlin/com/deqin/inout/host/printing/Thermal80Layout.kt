package com.deqin.inout.host.printing

import com.google.gson.JsonObject

/** Layout is measured before USB I/O. No field is ellipsized or silently discarded. */
object Thermal80Layout {
    const val DOTS = 640
    data class Text(val value: String, val x: Int, val baseline: Int, val size: Int, val bold: Boolean)
    data class Box(val x: Int, val y: Int, val width: Int, val height: Int)
    data class Plan(val text: List<Text>, val boxes: List<Box>, val qr: Box, val sourceQr: Box,
        val sourceWidth: Int, val sourceHeight: Int)
    private val warehouses = mapOf("RAW_WOOD" to "原木库", "PEELING" to "旋切库", "DRYING" to "烘干库",
        "WOOD_CORE" to "木芯库", "WHITE_BARK" to "白皮库")
    private val names = linkedMapOf("woodSpecification" to "原木规格", "woodGrade" to "等级", "supplierName" to "供应商",
        "vehiclePlateNo" to "车牌", "storageArea" to "存放区域", "woodPercentage" to "成数",
        "largeDiameterRatioPct" to "大码比例(%)", "diameter14RatioPct" to "14公分比例(%)", "unitPrice" to "单价", "totalPrice" to "总价",
        "customerCode" to "客户编码", "customerName" to "客户名称", "batchNo" to "生产批号", "team" to "班组",
        "machineNumber" to "机器编号", "boardAttribute" to "板材属性", "issuerName" to "开单员", "inspectorName" to "质检员",
        "qualityRatioPct" to "质量比(%)", "grade" to "等级", "boardInStatus" to "进板状态", "diameterMm" to "直径(mm)", "remark" to "备注")
    private val diameters = listOf(6,8,10,12,14,16,18,20,22,24,26,28,30,32)

    fun plan(metadata: JsonObject, measure: (String, Int, Boolean) -> Float): Plan {
        fun value(objectValue: JsonObject, key: String): String {
            val item = objectValue[key] ?: throw IllegalArgumentException("80×80标签缺少必要内容")
            require(item.isJsonPrimitive) { "80×80标签内容格式无效" }
            return item.asString.also { require(it.length <= 4096 && it.none { c -> c.isISOControl() && c != '\n' && c != '\r' }) { "标签内容过长或含无效控制字符" } }
        }
        require(value(metadata,"template") == "GE540_80_V1") { "不支持此80×80标签模板" }
        val record = metadata["record"]?.takeIf { it.isJsonObject }?.asJsonObject ?: error("80×80标签缺少冻结业务内容")
        val kind = value(record,"warehouseType")
        val warehouse = warehouses[kind] ?: error("标签仓库类型无效")
        val id = value(record,"id").also { require(it.matches(Regex("[0-9]{1,30}"))) }
        val raw = kind == "RAW_WOOD"
        val sourceWidth = if(raw) 1240 else 900
        val sourceHeight = if(raw) 1754 else 1350
        val sourceQr = if(raw) Box(828,1294,340,340) else Box(592,994,260,260)
        for ((key, expected) in mapOf("sourceImageWidth" to sourceWidth,"sourceImageHeight" to sourceHeight,
            "qrX" to sourceQr.x,"qrY" to sourceQr.y,"qrSize" to sourceQr.width)) {
            require(value(metadata,key) == expected.toString()) { "冻结标签图片布局不匹配，未发送打印" }
        }
        val texts = mutableListOf<Text>()
        val boxes = mutableListOf<Box>()
        val margin = 16
        val inner = DOTS - 2 * margin
        val qr = Box(DOTS-margin-176,DOTS-margin-176,176,176)
        val bodyBottom = qr.y - 16
        fun wrap(input: String, width: Int, size: Int, bold: Boolean): List<String> {
            val lines = mutableListOf<String>()
            var line = ""
            var index = 0
            val normalized = input.replace("\r\n","\n").replace('\r','\n')
            while(index < normalized.length) {
                val cp = Character.codePointAt(normalized,index)
                index += Character.charCount(cp)
                if(cp == 10) { lines += line; line = ""; continue }
                val next = String(Character.toChars(cp))
                require(measure(next,size,bold) <= width) { "80×80标签纸型过窄" }
                if(line.isNotEmpty() && measure(line+next,size,bold) > width) { lines += line; line = "" }
                line += next
            }
            if(line.isNotEmpty() || lines.isEmpty()) lines += line
            return lines
        }
        fun paragraph(input: String, x: Int, y: Int, width: Int, size: Int, bold: Boolean, bottom: Int): Int {
            var top = y
            for(line in wrap(input,width,size,bold)) {
                require(top + size + 5 <= bottom) { "80×80标签内容过多，未发送；请调整标签模板后重试" }
                texts += Text(line,x,top+size,size,bold)
                top += size + 6
            }
            return top
        }
        var y = margin
        y = paragraph("$warehouse · 入库标签",margin,y,inner,22,true,bodyBottom)
        y = paragraph("批次：${value(record,"recordNo")}",margin,y,inner,16,false,bodyBottom)
        y = paragraph("数量：${value(record,"quantity")} ${value(record,"unit")}",margin,y,inner,22,true,bodyBottom)
        y = paragraph("业务日期：${value(record,"recordDate")}",margin,y,inner,16,false,bodyBottom)
        y = paragraph("来源：${value(record,"sourceLabel")}  ${if(value(record,"stockStatus")=="OUTBOUND") "已出库" else "在库"}",margin,y,inner,16,false,bodyBottom)
        y += 4
        val detail = record["detail"]?.takeIf { it.isJsonObject }?.asJsonObject ?: error("标签明细格式无效")
        require(detail.size() <= 80) { "80×80标签明细过多" }
        val remaining = linkedMapOf<String,String>()
        for((key,item) in detail.entrySet()) {
            require(key.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,79}"))) { "标签明细字段格式无效" }
            remaining[key] = if(item.isJsonNull) "—" else value(detail,key)
        }
        val fields = mutableListOf<Pair<String,Boolean>>()
        if(listOf("lengthMm","widthMm","thicknessMm").any { remaining.containsKey(it) }) {
            fields += ("规格：" + listOf("lengthMm","widthMm","thicknessMm").joinToString(" × ") { remaining.remove(it) ?: "—" } + " mm") to true
        }
        for((key,label) in names) remaining.remove(key)?.let { fields += "$label：$it" to false }
        val tally = if(raw) diameters.associateWith { remaining.remove("tally${it}cmCount") ?: "0" } else emptyMap()
        for((key,contents) in remaining) fields += "${if(key.matches(Regex("tally[0-9]+cmCount"))) key.substring(5,key.indexOf("cm"))+"公分(根)" else key}：$contents" to false
        var fieldIndex = 0
        while(fieldIndex < fields.size) {
            val (first, full) = fields[fieldIndex++]
            if(full) { y = paragraph(first,margin,y,inner,16,false,bodyBottom) + 3; continue }
            val half = (inner-12)/2
            val leftEnd = paragraph(first,margin,y,half,16,false,bodyBottom)
            var rightEnd = y
            if(fieldIndex < fields.size && !fields[fieldIndex].second) {
                rightEnd = paragraph(fields[fieldIndex++].first,margin+half+12,y,half,16,false,bodyBottom)
            }
            y = maxOf(leftEnd,rightEnd)+3
        }
        if(raw) {
            y = paragraph("原木码单（根）",margin,y,inner,16,true,bodyBottom)
            val cellWidth = inner/7
            val rows = diameters.chunked(7)
            for(row in rows) {
                val rowHeight = row.maxOf { 22 + wrap(tally.getValue(it),cellWidth-8,16,true).size*22 }
                require(y+rowHeight <= bodyBottom) { "80×80标签码单内容过多，未发送；请调整模板" }
                for((column,diameter) in row.withIndex()) {
                    val x = margin+column*cellWidth
                    boxes += Box(x,y,cellWidth,rowHeight)
                    paragraph("${diameter}公分",x+4,y,cellWidth-8,14,false,y+rowHeight)
                    paragraph(tally.getValue(diameter),x+4,y+22,cellWidth-8,16,true,y+rowHeight)
                }
                y += rowHeight
            }
        }
        val footerWidth = qr.x-margin-16
        paragraph("扫码核对批次",margin,qr.y,footerWidth,18,true,DOTS-margin)
        paragraph("批次ID：$id",margin,qr.y+32,footerWidth,14,false,DOTS-margin)
        paragraph("数量以系统已确认记录为准。",margin,qr.y+80,footerWidth,14,false,DOTS-margin)
        paragraph("德勤智造 / 企业生产运营管理系统",margin,DOTS-margin-24,footerWidth,14,false,DOTS-margin)
        return Plan(texts.toList(),boxes.toList(),qr,sourceQr,sourceWidth,sourceHeight)
    }
}
