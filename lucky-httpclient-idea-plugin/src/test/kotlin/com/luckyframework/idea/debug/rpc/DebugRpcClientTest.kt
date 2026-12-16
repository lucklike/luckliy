package com.luckyframework.idea.debug.rpc

import com.luckyframework.idea.debug.protocol.DebugProtocol
import com.luckyframework.idea.debug.protocol.DebugRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * 帧协议往返：客户端写入的请求帧与 launcher 侧的读取方式一致，
 * 响应帧里的原始 body 能完整到达 [com.luckyframework.idea.debug.protocol.DebugResponse]。
 */
class DebugRpcClientTest {

    @Test
    fun `exchange request and framed response with binary body`() {
        val frameMagic = 0x4C4B5931
        val body = byteArrayOf(1, 2, 3)
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        var receivedRequest = ""
        val serverThread = thread(name = "debug-rpc-frame-test") {
            server.accept().use { socket ->
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                assertEquals(frameMagic, input.readInt())
                val requestHeader = ByteArray(input.readInt())
                input.readFully(requestHeader)
                val requestBodyLength = input.readLong()
                if (requestBodyLength > 0) {
                    input.readFully(ByteArray(requestBodyLength.toInt()))
                }
                receivedRequest = String(requestHeader, StandardCharsets.UTF_8)

                val responseHeader = """
                    {"id":"req-1","op":"invoke","ok":true,
                     "payload":{"resultKind":"binary","size":3}}
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                output.writeInt(frameMagic)
                output.writeInt(responseHeader.size)
                output.write(responseHeader)
                output.writeLong(body.size.toLong())
                output.write(body)
                output.flush()
            }
        }

        val client = DebugRpcClient("127.0.0.1", server.localPort)
        try {
            val response = client.request(
                DebugRequest("req-1", DebugProtocol.OP_INVOKE),
                timeoutMillis = 5_000
            )
            serverThread.join(5_000)

            assertArrayEquals(body, response.body)
            assertEquals("binary", response.payloadString("resultKind"))
            assertEquals("req-1", response.id)
            assertEquals(DebugProtocol.OP_INVOKE, response.op)
            assertEquals("req-1", com.google.gson.JsonParser.parseString(receivedRequest)
                .asJsonObject["id"].asString)
        } finally {
            client.close()
            server.close()
            serverThread.join(5_000)
        }
    }

    @Test
    fun `non-positive timeout waits until response arrives`() {
        val frameMagic = 0x4C4B5931
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val serverThread = thread(name = "debug-rpc-unlimited-timeout-test") {
            server.accept().use { socket ->
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                assertEquals(frameMagic, input.readInt())
                val requestHeaderLength = input.readInt()
                input.readFully(ByteArray(requestHeaderLength))
                val requestBodyLength = input.readLong()
                if (requestBodyLength > 0) {
                    input.readFully(ByteArray(requestBodyLength.toInt()))
                }
                // 模拟断点挂起：响应延迟后才返回
                Thread.sleep(300)
                val responseHeader = """{"id":"req-2","op":"invoke","ok":true,"payload":{}}"""
                    .toByteArray(StandardCharsets.UTF_8)
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                output.writeInt(frameMagic)
                output.writeInt(responseHeader.size)
                output.write(responseHeader)
                output.writeLong(0L)
                output.flush()
            }
        }

        val client = DebugRpcClient("127.0.0.1", server.localPort)
        try {
            val response = client.request(
                DebugRequest("req-2", DebugProtocol.OP_INVOKE),
                timeoutMillis = 0
            )
            serverThread.join(5_000)

            assertEquals("req-2", response.id)
            assertTrue(response.ok)
        } finally {
            client.close()
            server.close()
            serverThread.join(5_000)
        }
    }

    /**
     * 取消：等待线程立刻以 [DebugCancelledException] 返回，同时向 launcher 写出
     * 一帧带 targetId 的 cancel 请求；launcher 之后迟到的响应被丢弃，不会误配。
     */
    @Test
    fun `cancel aborts the waiting request and notifies the launcher`() {
        val frameMagic = 0x4C4B5931
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val cancelFrames = CopyOnWriteArrayList<String>()
        val serverThread = thread(name = "debug-rpc-cancel-test") {
            server.accept().use { socket ->
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                repeat(2) {
                    assertEquals(frameMagic, input.readInt())
                    val header = ByteArray(input.readInt())
                    input.readFully(header)
                    val bodyLength = input.readLong()
                    if (bodyLength > 0) {
                        input.readFully(ByteArray(bodyLength.toInt()))
                    }
                    val text = String(header, StandardCharsets.UTF_8)
                    cancelFrames.add(text)
                    if (text.contains("\"op\":\"invoke\"")) {
                        // 模拟方法迟迟不返回：先让测试线程有机会发起取消
                        Thread.sleep(1_500)
                        val responseHeader = """{"id":"req-3","op":"invoke","ok":true,"payload":{}}"""
                            .toByteArray(StandardCharsets.UTF_8)
                        output.writeInt(frameMagic)
                        output.writeInt(responseHeader.size)
                        output.write(responseHeader)
                        output.writeLong(0L)
                        output.flush()
                    }
                }
            }
        }

        val client = DebugRpcClient("127.0.0.1", server.localPort)
        try {
            val waitResult = AtomicReference<Result<Any?>>()
            val waiting = thread(name = "debug-rpc-cancel-waiter") {
                waitResult.set(
                    runCatching {
                        client.request(DebugRequest("req-3", DebugProtocol.OP_INVOKE), timeoutMillis = 0)
                    }
                )
            }
            // 等 invoke 帧到达后再取消，避免取消早于请求登记
            waitUntil { cancelFrames.isNotEmpty() }
            client.cancel("req-3")
            waiting.join(5_000)

            val failure = waitResult.get()?.exceptionOrNull()
            assertTrue(
                "expected DebugCancelledException but was $failure",
                failure is DebugCancelledException
            )
            assertEquals("req-3", (failure as DebugCancelledException).requestId)
            waitUntil { cancelFrames.size >= 2 }
            val cancelFrame = cancelFrames.first { it.contains("\"op\":\"cancel\"") }
            assertTrue(cancelFrame.contains("\"targetId\":\"req-3\""))
        } finally {
            client.close()
            server.close()
            serverThread.join(5_000)
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                return
            }
            Thread.sleep(20)
        }
        assertTrue("condition not met before deadline", condition())
    }
}
