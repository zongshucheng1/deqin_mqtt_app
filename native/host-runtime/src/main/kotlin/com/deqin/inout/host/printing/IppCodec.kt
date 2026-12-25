package com.deqin.inout.host.printing

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** IPP/1.1 wire encoding (RFC 8010). This file has no Android or network dependency. */
internal object IppCodec {
    const val OPERATION = 0x01
    const val JOB = 0x02
    const val PRINTER = 0x04
    const val UNSUPPORTED = 0x05
    const val INTEGER = 0x21
    const val BOOLEAN = 0x22
    const val ENUM = 0x23
    const val RESOLUTION = 0x32
    const val RANGE = 0x33
    const val COLLECTION = 0x34
    const val TEXT = 0x41
    const val NAME = 0x42
    const val KEYWORD = 0x44
    const val URI = 0x45
    const val CHARSET = 0x47
    const val LANGUAGE = 0x48
    const val MIME = 0x49

    data class Attribute(val name: String, val tag: Int, val values: List<ByteArray>, val members: List<Attribute>? = null)
    data class Group(val tag: Int, val attributes: List<Attribute>)
    data class Value(val tag: Int, val bytes: ByteArray, val members: Map<String, List<Value>> = emptyMap()) {
        fun text(): String = bytes.toString(Charsets.UTF_8)
        fun integer(): Int? = if (bytes.size == 4 && tag in setOf(INTEGER, ENUM)) {
            ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).int
        } else null
        fun bool(): Boolean? = if (tag == BOOLEAN && bytes.size == 1) bytes[0].toInt() != 0 else null
        fun containsInteger(expected: Int): Boolean {
            if (tag == INTEGER) return integer() == expected
            if (tag != RANGE || bytes.size != 8) return false
            val range = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val lower = range.int
            val upper = range.int
            return lower <= expected && expected <= upper
        }
        fun squareDpi(): Int? {
            if (tag != RESOLUTION || bytes.size != 9) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val x = buffer.int
            val y = buffer.int
            val units = buffer.get().toInt() and 0xff
            if (x <= 0 || x != y) return null
            return when (units) { 3 -> x; 4 -> (x * 2.54).toInt(); else -> null }
        }
    }
    data class ResponseAttribute(val group: Int, val name: String, val value: Value)
    data class Response(val status: Int, val requestId: Int, val attributes: List<ResponseAttribute>) {
        fun values(name: String, group: Int? = null): List<Value> = attributes
            .filter { it.name == name && (group == null || it.group == group) }.map { it.value }
        fun strings(name: String, group: Int? = null): List<String> = values(name, group)
            .filter { it.tag in 0x41..0x49 }.map { it.text() }
        fun firstInt(name: String, group: Int? = null): Int? = values(name, group).firstNotNullOfOrNull { it.integer() }
        fun isSuccessful(): Boolean = status in 0x0000..0x00ff
    }

    fun text(name: String, tag: Int, vararg values: String) =
        Attribute(name, tag, values.map { it.toByteArray(Charsets.UTF_8) })
    fun integer(name: String, value: Int, tag: Int = INTEGER) =
        Attribute(name, tag, listOf(ByteBuffer.allocate(4).putInt(value).array()))
    fun bool(name: String, value: Boolean) = Attribute(name, BOOLEAN, listOf(byteArrayOf(if (value) 1 else 0)))
    fun resolution(name: String, dpi: Int) = Attribute(name, RESOLUTION,
        listOf(ByteBuffer.allocate(9).putInt(dpi).putInt(dpi).put(3.toByte()).array()))
    fun collection(name: String, members: List<Attribute>) = Attribute(name, COLLECTION, listOf(byteArrayOf()), members)

    private fun writeCollection(data: DataOutputStream, members: List<Attribute>, depth: Int = 0) {
        require(depth <= 8)
        for (member in members) {
            val memberName = member.name.toByteArray(Charsets.UTF_8)
            require(memberName.isNotEmpty() && memberName.size <= 255)
            data.writeByte(0x4a)
            data.writeShort(0)
            data.writeShort(memberName.size)
            data.write(memberName)
            for (value in member.values) {
                data.writeByte(member.tag)
                data.writeShort(0)
                data.writeShort(value.size)
                data.write(value)
                if (member.tag == COLLECTION) writeCollection(data, member.members.orEmpty(), depth + 1)
            }
        }
        data.writeByte(0x37)
        data.writeShort(0)
        data.writeShort(0)
    }

    fun request(operation: Int, requestId: Int, groups: List<Group>): ByteArray {
        require(operation in 0..65535 && requestId > 0)
        require(groups.firstOrNull()?.tag == OPERATION) { "IPP operation attributes must come first" }
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeByte(1)
            data.writeByte(1)
            data.writeShort(operation)
            data.writeInt(requestId)
            for (group in groups) {
                require(group.tag in 1..15 && group.tag != 3)
                data.writeByte(group.tag)
                for (attribute in group.attributes) {
                    val name = attribute.name.toByteArray(Charsets.UTF_8)
                    require(name.isNotEmpty() && name.size <= 255 && attribute.values.isNotEmpty())
                    require(attribute.tag in 0x10..0xff)
                    attribute.values.forEachIndexed { index, value ->
                        require(value.size <= 65535)
                        data.writeByte(attribute.tag)
                        data.writeShort(if (index == 0) name.size else 0)
                        if (index == 0) data.write(name)
                        data.writeShort(value.size)
                        data.write(value)
                        if (attribute.tag == COLLECTION) writeCollection(data, attribute.members.orEmpty())
                    }
                }
            }
            data.writeByte(3)
        }
        return output.toByteArray()
    }

    /** Bounded parser, including repeated values and RFC 3382 nested media collections. */
    fun response(bytes: ByteArray, expectedRequestId: Int): Response {
        if (bytes.size !in 9..MAX_RESPONSE_BYTES) throw IOException("打印机返回的 IPP 数据大小无效")
        val reader = Reader(bytes)
        val major = reader.byte()
        val minor = reader.byte()
        if (major !in 1..2 || minor !in 0..2) throw IOException("打印机返回不支持的 IPP 版本 $major.$minor")
        val status = reader.short()
        val id = reader.int()
        if (id != expectedRequestId) throw IOException("打印机 IPP 请求编号不匹配")
        val attributes = ArrayList<ResponseAttribute>()
        var group = 0
        var previousName = ""
        while (reader.remaining() > 0) {
            val tag = reader.byte()
            if (tag == 3) return Response(status, id, attributes)
            if (tag in 1..15) {
                group = tag
                previousName = ""
                continue
            }
            if (tag < 0x10 || group == 0) throw IOException("IPP 属性分组无效")
            val name = reader.string(reader.short())
            val payload = reader.bytes(reader.short())
            val actualName = name.ifEmpty { previousName }
            if (actualName.isEmpty()) throw IOException("IPP 重复属性缺少名称")
            previousName = actualName
            val value = if (tag == COLLECTION) {
                if (payload.isNotEmpty()) throw IOException("IPP collection 长度无效")
                Value(tag, payload, reader.collection(0))
            } else Value(tag, payload)
            attributes.add(ResponseAttribute(group, actualName, value))
            if (attributes.size > MAX_ATTRIBUTES) throw IOException("打印机返回过多 IPP 属性")
        }
        throw IOException("打印机返回的 IPP 数据不完整")
    }

    const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_ATTRIBUTES = 8192

    private class Reader(private val bytes: ByteArray) {
        private var position = 0
        private var records = 0
        fun remaining() = bytes.size - position
        fun byte(): Int {
            if (remaining() < 1) throw IOException("IPP 数据被截断")
            return bytes[position++].toInt() and 0xff
        }
        fun short(): Int = (byte() shl 8) or byte()
        fun int(): Int = (byte() shl 24) or (byte() shl 16) or (byte() shl 8) or byte()
        fun bytes(count: Int): ByteArray {
            if (count < 0 || count > remaining()) throw IOException("IPP 属性长度超出回复边界")
            return bytes.copyOfRange(position, position + count).also { position += count }
        }
        fun string(count: Int): String {
            if (count > 1024) throw IOException("IPP 属性名称过长")
            return bytes(count).toString(Charsets.UTF_8)
        }
        fun collection(depth: Int): Map<String, List<Value>> {
            if (depth > 8) throw IOException("IPP collection 嵌套过深")
            val result = linkedMapOf<String, MutableList<Value>>()
            var member = ""
            while (remaining() > 0) {
                if (++records > MAX_ATTRIBUTES) throw IOException("IPP collection 属性过多")
                val tag = byte()
                val nameLength = short()
                if (nameLength != 0) throw IOException("IPP collection 成员编码无效")
                val payload = bytes(short())
                if (tag == 0x37) {
                    if (payload.isNotEmpty()) throw IOException("IPP collection 结束标记无效")
                    return result
                }
                if (tag == 0x4a) {
                    if (payload.isEmpty() || payload.size > 1024) throw IOException("IPP collection 成员名称无效")
                    member = payload.toString(Charsets.UTF_8)
                } else {
                    if (tag < 0x10 || member.isEmpty()) throw IOException("IPP collection 成员缺少名称")
                    val value = if (tag == COLLECTION) {
                        if (payload.isNotEmpty()) throw IOException("IPP collection 长度无效")
                        Value(tag, payload, collection(depth + 1))
                    } else Value(tag, payload)
                    result.getOrPut(member) { arrayListOf() }.add(value)
                }
            }
            throw IOException("IPP collection 数据被截断")
        }
    }
}

