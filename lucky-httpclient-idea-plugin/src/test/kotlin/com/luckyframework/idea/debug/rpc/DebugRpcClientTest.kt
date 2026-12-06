package com.luckyframework.idea.debug.rpc

import com.luckyframework.idea.debug.protocol.DebugProtocol
import com.luckyframework.idea.debug.protocol.DebugRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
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
}
