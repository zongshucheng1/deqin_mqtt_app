package com.deqin.inout.host.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import java.io.IOException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class BrokerConfig(val host: String, val port: Int = 8883, val tls: Boolean = true,
    val clientId: String, val username: String? = null, val password: String? = null, val topics: List<String>)

/** Bounded MQTT 3.1.1 QoS1 subscriber; durable handler completes before PUBACK. No TLS bypass. */
class Mqtt311(private val config: BrokerConfig, private val onConnected: () -> Unit,
    private val onMessage: (String, String, Boolean, Boolean) -> Unit, private val diagnostic: (String) -> Unit,
    private val keepAliveSeconds:Int=45) : AutoCloseable {
    private val stopped = AtomicBoolean(false)
    @Volatile private var socket: Socket? = null
    private var packetId = 1
    @Volatile private var outgoing: DataOutputStream? = null
    private val publishAcks = ConcurrentHashMap<Int,CompletableFuture<Unit>>()
    private val keepAlive=Executors.newSingleThreadScheduledExecutor { task->Thread(task,"mqtt-keepalive").apply { isDaemon=true } }
    @Volatile private var lastOutboundNanos=System.nanoTime()
    fun run() {
        require(config.clientId.length in 1..64 && config.topics.isNotEmpty())
        require(config.topics.none { it.contains('+') || it.contains('#') }) { "EXPLICIT_TOPICS_REQUIRED" }
        var delay = 1_000L
        while (!stopped.get()) {
            try { diagnostic("MQTT_CONNECTING");session(); delay = 1_000 } catch (e: Exception) { if (!stopped.get()) diagnostic("MQTT_DISCONNECTED:${e.javaClass.simpleName}") }
            finally { outgoing = null; publishAcks.values.forEach { it.completeExceptionally(IOException("MQTT_DISCONNECTED")) }; publishAcks.clear(); try { socket?.close() } catch (_: Exception) { }; socket = null }
            if (!stopped.get()) try { Thread.sleep(delay) } catch (_: InterruptedException) { }
            delay = (delay * 2).coerceAtMost(30_000)
        }
    }
    private fun session() {
        val transport = Socket()
        socket = transport
        transport.connect(InetSocketAddress(config.host, config.port), 10_000)
        transport.soTimeout=10_000
        val active = if (config.tls) ((SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(transport, config.host, config.port, true) as SSLSocket).apply {
            sslParameters = sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            soTimeout=10_000
            startHandshake()
        } else transport
        socket = active
        active.soTimeout = 5_000
        val input = DataInputStream(active.getInputStream())
        val output = DataOutputStream(active.getOutputStream())
        var flags = 0 // cleanSession=false keeps pending QoS1 packets for the stable per-host client ID.
        if (config.username != null) flags = flags or 0x80
        if (config.password != null) { require(config.username != null); flags = flags or 0x40 }
        require(keepAliveSeconds in 2..65535)
        val connect = bytes { utf("MQTT"); writeByte(4); writeByte(flags); writeShort(keepAliveSeconds); utf(config.clientId)
            config.username?.let { utf(it) }; config.password?.let { utf(it) } }
        send(output, 0x10, connect)
        val ack = read(input)
        require(ack.first == 0x20 && ack.second.size == 2 && ack.second[0].toInt() in 0..1 && ack.second[1] == 0.toByte()) { "MQTT_CONNACK_REJECTED" }
        // With a persistent session the broker may immediately replay queued PUBLISH packets,
        // before SUBACK. Establish the reconnect baseline before dispatching any such delivery.
        onConnected()
        val id = nextPacketId()
        send(output, 0x82, bytes { writeShort(id); for (topic in config.topics) { utf(topic); writeByte(1) } })
        val pingAt=AtomicLong(0)
        val subscribed=AtomicBoolean(false);val subscriptionStarted=System.nanoTime()
        // Outbound keepalive is independent of read timeouts and inbound traffic. A busy QoS0
        // stream, or a durable handler taking time, must not suppress client PINGREQ indefinitely.
        val timer=keepAlive.scheduleWithFixedDelay({
            try { val now=System.nanoTime();val sent=pingAt.get()
                if(!subscribed.get() && now-subscriptionStarted>TimeUnit.SECONDS.toNanos(15))active.close()
                else if(sent!=0L && now-sent>TimeUnit.SECONDS.toNanos(keepAliveSeconds.toLong()))active.close()
                else if(sent==0L && now-lastOutboundNanos>=TimeUnit.SECONDS.toNanos(maxOf(1,keepAliveSeconds/2).toLong())){
                    pingAt.set(now);send(output,0xC0,byteArrayOf())
                }
            }catch(_:Exception){try{active.close()}catch(_:Exception){}}
        },1,1,TimeUnit.SECONDS)
        try {
        while (!stopped.get()) {
            try {
                val (header, payload) = read(input)
                when (header shr 4) {
                    3 -> {
                        val body = DataInputStream(payload.inputStream())
                        val topicLength = body.readUnsignedShort()
                        require(topicLength in 1..512 && topicLength <= body.available())
                        val topic = ByteArray(topicLength).also { body.readFully(it) }.toString(Charsets.UTF_8)
                        val qos = (header shr 1) and 3
                        require(qos in 0..1) { "QOS2_NOT_SUPPORTED" }
                        val messageId = if (qos == 1) body.readUnsignedShort() else null
                        require(topic in config.topics) { "UNAUTHORIZED_TOPIC" }
                        val text = body.readBytes().toString(Charsets.UTF_8)
                        onMessage(topic, text, header and 1 == 1, header and 8 == 8)
                        if (messageId != null) send(output, 0x40, bytes { writeShort(messageId) })
                    }
                    4 -> { require(payload.size == 2); val ackId=((payload[0].toInt() and 255) shl 8) or (payload[1].toInt() and 255); publishAcks.remove(ackId)?.complete(Unit) }
                    9 -> {
                        require(header==0x90 && payload.size==config.topics.size+2 &&
                            (((payload[0].toInt() and 255) shl 8) or (payload[1].toInt() and 255))==id &&
                            payload.drop(2).all { (it.toInt() and 255) in 0..1 }) { "MQTT_SUBSCRIPTION_REJECTED_OR_WRONG_PACKET_ID" }
                        subscribed.set(true);outgoing=output;diagnostic("MQTT_CONNECTED")
                    }
                    13 -> { require(header==0xD0 && payload.isEmpty());pingAt.set(0) }
                    else -> error("UNEXPECTED_MQTT_PACKET")
                }
            } catch (_: SocketTimeoutException) { /* Timer independently supervises keepalive. */ }
        }
        send(output, 0xE0, byteArrayOf())
        } finally { timer.cancel(true) }
    }
    private fun read(input: DataInputStream): Pair<Int, ByteArray> {
        val first = input.read(); if (first < 0) throw EOFException()
        try {
        var length = 0; var multiplier = 1; var count = 0; var digit: Int
        do {
            digit = input.readUnsignedByte(); length += (digit and 127) * multiplier; multiplier *= 128; count++
            require(count <= 4 && length <= 262144) { "MQTT_PACKET_TOO_LARGE" }
        } while (digit and 128 != 0)
        return first to ByteArray(length).also { input.readFully(it) }
        } catch(e:SocketTimeoutException) { throw IOException("MQTT_PARTIAL_PACKET_TIMEOUT",e) }
    }
    @Synchronized private fun send(output: DataOutputStream, header: Int, payload: ByteArray) {
        output.writeByte(header)
        var remaining = payload.size
        do { var digit = remaining % 128; remaining /= 128; if (remaining > 0) digit = digit or 128; output.writeByte(digit) } while (remaining > 0)
        output.write(payload); output.flush()
        lastOutboundNanos=System.nanoTime()
    }
    private fun bytes(block: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also { DataOutputStream(it).use(block) }.toByteArray()
    private fun DataOutputStream.utf(value: String) { val valueBytes = value.toByteArray(Charsets.UTF_8); require(valueBytes.size <= 65535); writeShort(valueBytes.size); write(valueBytes) }
    private fun nextPacketId():Int=synchronized(this) { packetId=if(packetId>=65535)1 else packetId+1;packetId }
    fun publish(topic: String, payload: String) {
        require(topic.isNotBlank() && topic.length <= 512 && !topic.contains('#') && !topic.contains('+'))
        val output=outgoing ?: error("MQTT_NOT_CONNECTED")
        val id=nextPacketId()
        val completion=CompletableFuture<Unit>(); publishAcks[id]=completion
        try { send(output,0x32,bytes { utf(topic); writeShort(id); write(payload.toByteArray(Charsets.UTF_8)) }); completion.get(5,TimeUnit.SECONDS) }
        finally { publishAcks.remove(id) }
    }
    override fun close() { stopped.set(true);keepAlive.shutdownNow(); try { socket?.close() } catch (_: Exception) { } }
}
