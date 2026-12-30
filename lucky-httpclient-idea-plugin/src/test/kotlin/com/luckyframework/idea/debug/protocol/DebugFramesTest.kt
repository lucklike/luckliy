package com.luckyframework.idea.debug.protocol

import com.google.gson.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugFramesTest {

    @Test
    fun `request flattens payload and carries protocol version`() {
        val payload = JsonObject().apply {
            addProperty("className", "com.example.UserApi")
            addProperty("methodName", "getUser")
        }
        val json = DebugRequest("req-1", DebugProtocol.OP_INVOKE, payload).toJson()

        assertEquals("req-1", json["id"].asString)
        assertEquals(DebugProtocol.OP_INVOKE, json["op"].asString)
        assertEquals(DebugProtocol.VERSION, json["protocolVersion"].asInt)
        assertEquals("com.example.UserApi", json["className"].asString)
        assertEquals("getUser", json["methodName"].asString)
    }

    @Test
    fun `response parses success frame`() {
        val line = """
            {"id":"r1","op":"invoke","ok":true,"elapsedMs":12,
             "payload":{"resultKind":"text","result":"ok"}}
        """.trimIndent()

        val response = DebugResponse.parse(line)
        assertTrue(response.ok)
        assertNull(response.errorCode)
        assertEquals(12L, response.elapsedMs)
        assertEquals("text", response.payloadString("resultKind"))
        assertEquals("ok", response.payloadString("result"))
    }

    @Test
    fun `response parses stage timings`() {
        // 总耗时 = 准备（容器/代理初始化）+ 执行 + 编码；三者分开回传
        val response = DebugResponse.parse(
            """{"id":"r6","op":"invoke","ok":true,"elapsedMs":1738,
                "prepareMs":1426,"executeMs":312,"encodeMs":4,"payload":{}}"""
        )

        assertEquals(1738L, response.elapsedMs)
        assertEquals(1426L, response.prepareMs)
        assertEquals(312L, response.executeMs)
        assertEquals(4L, response.encodeMs)
    }

    @Test
    fun `stage timings default to minus one when absent`() {
        // 旧 launcher 不回传阶段耗时，也不能把它们当成 0 ms
        val response = DebugResponse.parse(
            """{"id":"r7","op":"invoke","ok":true,"elapsedMs":12,"payload":{}}"""
        )

        assertEquals(-1L, response.prepareMs)
        assertEquals(-1L, response.executeMs)
        assertEquals(-1L, response.encodeMs)
    }

    @Test
    fun `response parses error frame and maps error code`() {
        val line = """
            {"id":"r2","op":"invoke","ok":false,"errorCode":"BEAN_MISSING",
             "errorMessage":"容器中不存在工厂 Bean","elapsedMs":3,"payload":{}}
        """.trimIndent()

        val response = DebugResponse.parse(line)
        assertFalse(response.ok)
        assertEquals(DebugErrorCode.BEAN_MISSING, response.error)
        assertEquals("容器中不存在工厂 Bean", response.errorMessage)
    }

    @Test
    fun `unknown error code falls back to UNKNOWN`() {
        val response = DebugResponse.parse(
            """{"id":"r3","op":"invoke","ok":false,"errorCode":"NEW_CODE_FROM_FUTURE","payload":{}}"""
        )
        assertEquals(DebugErrorCode.UNKNOWN, response.error)
        assertNull(response.errorMessage)
        assertEquals(0L, response.elapsedMs)
    }

    @Test
    fun `response keeps raw frame body`() {
        val body = byteArrayOf(1, 2, 3)
        val response = DebugResponse.parse(
            """{"id":"r4","op":"invoke","ok":true,"payload":{"resultKind":"binary","size":3}}""",
            body
        )
        assertArrayEquals(body, response.body)
        assertNull("没有帧体时保持 null", DebugResponse.parse("""{"id":"r5","payload":{}}""").body)
    }

    @Test
    fun `module constants stay aligned with launcher`() {
        // 这些值被 launcher 的 DebugProtocol 逐字复制，改动必须两端同步
        assertEquals(6, DebugProtocol.VERSION)
        assertEquals("LUCKY_DEBUG_PORT=", DebugProtocol.PORT_PREFIX)
        assertEquals("__luckyHttpClientProxyFactory__", DebugProtocol.FACTORY_BEAN_NAME)
        assertEquals("hello", DebugProtocol.OP_HELLO)
        assertEquals("bundleItem", DebugProtocol.OP_BUNDLE_ITEM)
        assertEquals("beans", DebugProtocol.OP_BEANS)
        assertEquals("proxy", DebugProtocol.MODE_PROXY)
        assertEquals("bean", DebugProtocol.MODE_BEAN)
        assertEquals("READY", DebugProtocol.STATE_READY)
        assertEquals("BEAN_MISSING", DebugErrorCode.BEAN_MISSING.code)
        assertEquals("RESULT_EXPIRED", DebugErrorCode.RESULT_EXPIRED.code)
        assertEquals("ITEM_NOT_LOADABLE", DebugErrorCode.ITEM_NOT_LOADABLE.code)
        assertEquals("ITEM_TOO_LARGE", DebugErrorCode.ITEM_TOO_LARGE.code)
        assertEquals("ITEM_READ_FAILED", DebugErrorCode.ITEM_READ_FAILED.code)
    }
}
