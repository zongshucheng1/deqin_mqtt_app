package com.deqin.inout.host.core

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.math.BigDecimal

object DryingDecoder {
    val aliases = setOf("cust", "l", "w", "h", "mr", "gr", "bis", "tm", "qty", "sqty", "sd", "offon", "zf")
    fun extract(payload: String, extra: Set<String> = emptySet()): Map<String, String> {
        require(payload.toByteArray().size <= 262144) { "PAYLOAD_TOO_LARGE" }
        val result = linkedMapOf<String, String>()
        fun unbox(node: JsonElement, depth: Int = 0): JsonElement {
            require(depth <= 32) { "PAYLOAD_TOO_DEEP" }
            if (node.isJsonObject) for (key in listOf("value", "val", "v", "data")) node.asJsonObject.get(key)?.let { return unbox(it, depth+1) }
            if (node.isJsonArray && node.asJsonArray.size() == 1) return unbox(node.asJsonArray[0], depth+1)
            return node
        }
        fun put(name: String, value: JsonElement) {
            val scalar = unbox(value)
            val text = when {
                name == "cust" -> JsonPrimitive(customer(scalar.toString())).toString()
                name in extra -> {
                    require(scalar.isJsonPrimitive && scalar.asString.length in 1..96 &&
                        scalar.asString.none { it.isISOControl() }) { "INVALID_SOURCE_IDENTITY" }
                    JsonPrimitive(scalar.asString).toString()
                }
                else -> {
                    require(scalar.isJsonPrimitive) { "INVALID_NUMERIC_ALIAS" }
                    val numeric = if(scalar.asJsonPrimitive.isBoolean) {
                        require(name in setOf("sd","offon","zf")) { "INVALID_NUMERIC_ALIAS" }
                        if(scalar.asBoolean) BigDecimal.ONE else BigDecimal.ZERO
                    } else BigDecimal(scalar.asString)
                    require(numeric.precision() <= 24 && numeric.scale() in -6..6) { "NUMERIC_ALIAS_OUT_OF_RANGE" }
                    numeric.stripTrailingZeros().toPlainString()
                }
            }
            require(result[name] == null || result[name] == text) { "CONFLICTING_ALIAS:$name" }
            result[name] = text
        }
        fun visit(node: JsonElement, depth: Int) {
            require(depth <= 32) { "PAYLOAD_TOO_DEEP" }
            if (node.isJsonObject) {
                for ((key, value) in node.asJsonObject.entrySet()) if (key in aliases || key in extra) put(key, value)
                val name = listOf("name", "key", "tag", "id").mapNotNull { node.asJsonObject.get(it) }
                    .firstOrNull { it.isJsonPrimitive && it.asString in aliases + extra }?.asString
                if (name != null) put(name, node)
                for ((_, value) in node.asJsonObject.entrySet()) if (value.isJsonObject || value.isJsonArray) visit(value, depth + 1)
            } else if (node.isJsonArray) for (value in node.asJsonArray) visit(value, depth + 1)
        }
        visit(JsonParser.parseString(payload), 0)
        return result
    }
    fun scalar(value: String): String = JsonParser.parseString(value).let { if (it.isJsonPrimitive) it.asString else it.toString() }
    fun integer(value: String): Long {
        if (value == "true") return 1
        if (value == "false") return 0
        return BigDecimal(scalar(value)).longValueExact()
    }
    fun customer(value: String): String {
        val node = JsonParser.parseString(value)
        if (!node.isJsonArray) {
            require(node.isJsonPrimitive) { "INVALID_CUSTOMER" }
            return scalar(value).replace("\u0000", "").trim().also { require(it.length in 1..100) }
        }
        val numbers = node.asJsonArray.map { integer(it.toString()).toInt().also { n -> require(n in 0..65535) } }
        val bytes = if (numbers.all { it <= 255 }) numbers.map { it.toByte() }.toByteArray()
            else numbers.flatMap { listOf((it shr 8).toByte(), it.toByte()) }.toByteArray()
        return bytes.filter { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8).trim().also { require(it.length in 1..100) }
    }
    fun record(values: Map<String, String>, signal: String, divisor: String): Map<String, Any> {
        require(signal in setOf("sd", "offon"))
        fun required(name: String) = values[name] ?: error("MISSING_ALIAS:$name")
        fun number(name: String) = integer(required(name))
        val quantity = number(if (signal == "sd") "sqty" else "qty").also { require(it > 0) }
        val scale = BigDecimal(divisor).also { require(it > BigDecimal.ZERO) }
        fun dimension(name: String) = BigDecimal(scalar(required(name))).divide(scale).also { require(it > BigDecimal.ZERO) }.toPlainString()
        return mapOf("customerName" to customer(required("cust")), "lengthMm" to dimension("l"),
            "widthMm" to dimension("w"), "thicknessMm" to dimension("h"), "qualityRatioPct" to number("mr").also { require(it in 0..100) },
            "grade" to (mapOf(0L to "A", 1L to "B", 2L to "C", 3L to "D")[number("gr")] ?: error("INVALID_GRADE")),
            "boardInStatus" to (mapOf(0L to "S", 1L to "H")[number("bis")] ?: error("INVALID_BOARD_STATUS")),
            "team" to (mapOf(0L to "早", 1L to "中", 2L to "晚")[number("tm")] ?: error("INVALID_TEAM")),
            "quantity" to quantity, "quantitySource" to if (signal == "sd") "MANUAL_CODE" else "AUTO_STACK")
    }
}
