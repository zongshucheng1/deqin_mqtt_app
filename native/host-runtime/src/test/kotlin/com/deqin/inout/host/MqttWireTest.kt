package com.deqin.inout.host

import com.deqin.inout.host.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Loopback only. No real broker, printer, credentials or production network. */
class MqttWireTest {
    private fun read(input: DataInputStream):Pair<Int,ByteArray> {
        val header=input.readUnsignedByte(); var length=0; var multiplier=1; var digit:Int
        do { digit=input.readUnsignedByte(); length+=(digit and 127)*multiplier; multiplier*=128 } while(digit and 128!=0)
        return header to ByteArray(length).also { input.readFully(it) }
    }
    @Test fun subscriberAcknowledgesOnlyAfterDurableHandlerReturns() {
        val broker=ServerSocket(0); val handlerEntered=CountDownLatch(1); val persisted=CountDownLatch(1); val acknowledged=CountDownLatch(1)
        val failure=AtomicReference<Throwable?>()
        val server=Thread {
            try { broker.accept().use { socket ->
                socket.soTimeout=3_000
                val input=DataInputStream(socket.getInputStream()); val output=DataOutputStream(socket.getOutputStream())
                assertEquals(0x10,read(input).first); output.write(byteArrayOf(0x20,2,0,0)); output.flush()
                val subscription=read(input); assertEquals(0x82,subscription.first)
                output.write(byteArrayOf(0x90.toByte(),3,subscription.second[0],subscription.second[1],1)); output.flush()
                val topic="/drying".toByteArray(); val payload="{\"sd\":[1]}".toByteArray()
                output.writeByte(0x32); output.writeByte(2+topic.size+2+payload.size); output.writeShort(topic.size); output.write(topic)
                output.writeShort(17); output.write(payload); output.flush()
                assertTrue(handlerEntered.await(3,TimeUnit.SECONDS))
                assertEquals(0,input.available()) // no PUBACK while persistence is unfinished
                persisted.countDown()
                val puback=read(input); assertEquals(0x40,puback.first); assertArrayEquals(byteArrayOf(0,17),puback.second)
                acknowledged.countDown()
            } } catch(e:Throwable) { failure.set(e); persisted.countDown(); acknowledged.countDown() }
        }.apply { isDaemon=true; start() }
        val client=Mqtt311(BrokerConfig("127.0.0.1",broker.localPort,false,"unit-host",topics=listOf("/drying")),{}, { topic,payload,retained,duplicate ->
            assertEquals("/drying",topic); assertEquals("{\"sd\":[1]}",payload); assertFalse(retained)
            assertFalse(duplicate)
            handlerEntered.countDown(); check(persisted.await(3,TimeUnit.SECONDS))
        },{})
        val worker=Thread { client.run() }.apply { isDaemon=true; start() }
        try { assertTrue(acknowledged.await(6,TimeUnit.SECONDS)); failure.get()?.let { throw AssertionError("Loopback broker failed",it) } }
        finally { client.close(); worker.interrupt(); worker.join(2000); broker.close(); server.join(2000) }
    }
    private fun publish(output:DataOutputStream,qos:Int,id:Int=17) {
        val topic="/drying".toByteArray();val data="{\"sd\":[1]}".toByteArray()
        output.writeByte(if(qos==1)0x32 else 0x30);output.writeByte(2+topic.size+data.size+if(qos==1)2 else 0)
        output.writeShort(topic.size);output.write(topic);if(qos==1)output.writeShort(id);output.write(data);output.flush()
    }
    @Test fun queuedPersistentSessionPublishBeforeSubackUsesFreshBaselineAndDurableAck() {
        val broker=ServerSocket(0);val done=CountDownLatch(1);val baseline=java.util.concurrent.atomic.AtomicBoolean(false);val failure=AtomicReference<Throwable?>()
        val server=Thread {
            try { broker.accept().use { socket ->
                socket.soTimeout=4000;val input=DataInputStream(socket.getInputStream());val output=DataOutputStream(socket.getOutputStream())
                read(input);output.write(byteArrayOf(0x20,2,1,0));output.flush();val subscription=read(input)
                publish(output,1,42) // queued PUBLISH precedes this connection's SUBACK
                val ack=read(input);assertEquals(0x40,ack.first);assertArrayEquals(byteArrayOf(0,42),ack.second)
                output.write(byteArrayOf(0x90.toByte(),3,subscription.second[0],subscription.second[1],1));output.flush();done.countDown()
            } } catch(e:Throwable) {failure.set(e);done.countDown()}
        }.apply { isDaemon=true;start() }
        val client=Mqtt311(BrokerConfig("127.0.0.1",broker.localPort,false,"persistent-host",topics=listOf("/drying")),{baseline.set(true)}, { _,_,_,_->assertTrue(baseline.get()) },{})
        val worker=Thread {client.run()}.apply {isDaemon=true;start()}
        try {assertTrue(done.await(6,TimeUnit.SECONDS));failure.get()?.let {throw AssertionError("Persistent-session replay failed",it)}}
        finally {client.close();worker.interrupt();worker.join(2000);broker.close();server.join(2000)}
    }
    @Test fun wrongSubackPacketIdentityIsRejectedBeforeReady() {
        val broker=ServerSocket(0);val rejected=CountDownLatch(1);val release=CountDownLatch(1)
        val server=Thread {broker.accept().use {socket ->val input=DataInputStream(socket.getInputStream());val output=DataOutputStream(socket.getOutputStream())
            read(input);output.write(byteArrayOf(0x20,2,0,0));output.flush();read(input)
            output.write(byteArrayOf(0x90.toByte(),3,0x12,0x34,1));output.flush();release.await(4,TimeUnit.SECONDS)
        }}.apply {isDaemon=true;start()}
        val client=Mqtt311(BrokerConfig("127.0.0.1",broker.localPort,false,"wrong-suback",topics=listOf("/drying")),{}, {_,_,_,_->}, {if(it.contains("IllegalArgumentException"))rejected.countDown()})
        val worker=Thread {client.run()}.apply {isDaemon=true;start()}
        try {assertTrue(rejected.await(3,TimeUnit.SECONDS))}finally{client.close();release.countDown();worker.interrupt();worker.join(2000);broker.close();server.join(2000)}
    }
    @Test fun continuousQosZeroInboundDoesNotSuppressOutboundKeepalive() {
        val broker=ServerSocket(0);val done=CountDownLatch(1);val failure=AtomicReference<Throwable?>()
        val server=Thread {
            try {broker.accept().use {socket ->socket.soTimeout=4000;val input=DataInputStream(socket.getInputStream());val output=DataOutputStream(socket.getOutputStream())
                read(input);output.write(byteArrayOf(0x20,2,0,0));output.flush();val sub=read(input)
                output.write(byteArrayOf(0x90.toByte(),3,sub.second[0],sub.second[1],1));output.flush()
                val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4)
                while(input.available()==0 && System.nanoTime()<deadline){publish(output,0);Thread.sleep(15)}
                val ping=read(input);assertEquals(0xC0,ping.first);assertTrue(ping.second.isEmpty());output.write(byteArrayOf(0xD0.toByte(),0));output.flush();done.countDown()
            }}catch(e:Throwable){failure.set(e);done.countDown()}
        }.apply {isDaemon=true;start()}
        val client=Mqtt311(BrokerConfig("127.0.0.1",broker.localPort,false,"qos-zero",topics=listOf("/drying")),{}, {_,_,_,_->}, {},2)
        val worker=Thread {client.run()}.apply {isDaemon=true;start()}
        try {assertTrue(done.await(6,TimeUnit.SECONDS));failure.get()?.let {throw AssertionError("Outbound keepalive failed",it)}}
        finally {client.close();worker.interrupt();worker.join(2000);broker.close();server.join(2000)}
    }

    @Test fun duplicateFlagIsDeliveredAndStorageFailureClosesWithoutPuback() {
        val broker=ServerSocket(0);val done=CountDownLatch(1);val failure=AtomicReference<Throwable?>()
        val seen=java.util.concurrent.atomic.AtomicBoolean(false)
        val server=Thread {
            try {broker.accept().use {socket ->
                socket.soTimeout=4000;val input=DataInputStream(socket.getInputStream());val output=DataOutputStream(socket.getOutputStream())
                val connect=read(input);assertEquals(0,connect.second[7].toInt() and 2)
                output.write(byteArrayOf(0x20,2,0,0));output.flush();val sub=read(input)
                output.write(byteArrayOf(0x90.toByte(),3,sub.second[0],sub.second[1],1));output.flush()
                val topic="/drying".toByteArray();val data="{\"sd\":0}".toByteArray()
                output.writeByte(0x3A);output.writeByte(2+topic.size+2+data.size)
                output.writeShort(topic.size);output.write(topic);output.writeShort(22);output.write(data);output.flush()
                assertEquals(-1,input.read());done.countDown()
            }}catch(error:Throwable){failure.set(error);done.countDown()}
        }.apply {isDaemon=true;start()}
        val client=Mqtt311(BrokerConfig("127.0.0.1",broker.localPort,false,"durable-failure",topics=listOf("/drying")),{},
            {_,_,_,duplicate -> seen.set(duplicate);throw CaptureEngine.StorageUnavailable(IllegalStateException("disk full"))},{})
        val worker=Thread {client.run()}.apply {isDaemon=true;start()}
        try {assertTrue(done.await(6,TimeUnit.SECONDS));failure.get()?.let {throw AssertionError("MQTT durable failure",it)};assertTrue(seen.get())}
        finally {client.close();worker.interrupt();worker.join(2000);broker.close();server.join(2000)}
    }
}
