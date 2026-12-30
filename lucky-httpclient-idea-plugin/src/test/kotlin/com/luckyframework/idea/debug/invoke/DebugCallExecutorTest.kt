package com.luckyframework.idea.debug.invoke

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.luckyframework.idea.debug.DebugRenderLimits
import com.luckyframework.idea.debug.protocol.DebugErrorCode
import com.luckyframework.idea.debug.protocol.DebugRequest
import com.luckyframework.idea.debug.protocol.DebugResponse
import com.luckyframework.idea.debug.rpc.DebugTimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugCallExecutorTest {

    @Test
    fun `form values become an invoke request with parameter types`() {
        lateinit var captured: DebugRequest
        val executor = DebugCallExecutor { request, _ ->
            captured = request
            okResponse(jsonPayload())
        }

        val outcome = executor.invoke(
            target(parameter("token", "java.lang.String", DebugParameterKind.STRING)),
            mapOf("token" to "u1")
        )

        assertTrue(outcome is DebugCallOutcome.Success)
        assertEquals("demo.Api", captured.payload.get("className").asString)
        assertEquals("get", captured.payload.get("methodName").asString)
        assertEquals(
            listOf("java.lang.String"),
            captured.payload.getAsJsonArray("parameterTypes").map { it.asString }
        )
        val argument = captured.payload.getAsJsonArray("arguments")[0].asJsonObject
        assertEquals("string", argument.get("type").asString)
        assertEquals("u1", argument.get("value").asString)
    }

    @Test
    fun `json arguments are encoded by name`() {
        lateinit var captured: DebugRequest
        val executor = DebugCallExecutor { request, _ ->
            captured = request
            okResponse(jsonPayload())
        }

        val outcome = executor.invoke(
            target(
                parameter("token", "java.lang.String", DebugParameterKind.STRING),
                parameter("count", "int", DebugParameterKind.INT)
            ),
            jsonArguments = """{"token":"u1","count":3}"""
        )

        assertTrue(outcome is DebugCallOutcome.Success)
        val arguments = captured.payload.getAsJsonArray("arguments")
        assertEquals("u1", arguments[0].asJsonObject.get("value").asString)
        assertEquals(3L, arguments[1].asJsonObject.get("value").asLong)
    }

    @Test
    fun `default target sends proxy invoke mode without bean name`() {
        lateinit var captured: DebugRequest
        val executor = DebugCallExecutor { request, _ ->
            captured = request
            okResponse(jsonPayload())
        }

        executor.invoke(target())

        assertEquals("proxy", captured.payload.get("invokeMode").asString)
        assertFalse(captured.payload.has("beanName"))
    }

    @Test
    fun `bean mode target carries invoke mode and bean name`() {
        lateinit var captured: DebugRequest
        val executor = DebugCallExecutor { request, _ ->
            captured = request
            okResponse(jsonPayload())
        }

        executor.invoke(
            target(
                parameter("token", "java.lang.String", DebugParameterKind.STRING)
            ).copy(invokeMode = "bean", beanName = "userService")
        )

        assertEquals("bean", captured.payload.get("invokeMode").asString)
        assertEquals("userService", captured.payload.get("beanName").asString)
    }

    @Test
    fun `codec failure is reported as argument error`() {
        val executor = DebugCallExecutor { _, _ -> error("must not be called") }

        val outcome = executor.invoke(
            target(parameter("count", "int", DebugParameterKind.INT)),
            mapOf("count" to "abc")
        )

        assertTrue(outcome is DebugCallOutcome.Failure)
        outcome as DebugCallOutcome.Failure
        assertEquals(DebugErrorCode.UNKNOWN, outcome.code)
        assertTrue(outcome.message.contains("参数格式错误"))
        assertTrue(outcome.detail.orEmpty().contains("不是合法整数"))
    }

    @Test
    fun `error response keeps code message and stack`() {
        val executor = DebugCallExecutor { _, _ ->
            errorResponse(
                DebugErrorCode.INVOCATION_TARGET.code,
                "目标方法执行失败",
                "demo.Api.get(Api.java:10)"
            )
        }

        val outcome = executor.invoke(
            target(parameter("token", "java.lang.String", DebugParameterKind.STRING)),
            mapOf("token" to "u1")
        )

        assertTrue(outcome is DebugCallOutcome.Failure)
        outcome as DebugCallOutcome.Failure
        assertEquals(DebugErrorCode.INVOCATION_TARGET, outcome.code)
        assertEquals("目标方法执行失败", outcome.message)
        assertTrue(outcome.detail.orEmpty().contains("Api.java:10"))
    }

    @Test
    fun `timeout is reported with the wait window`() {
        val executor = DebugCallExecutor { _, timeout ->
            throw DebugTimeoutException("req-1", timeout)
        }

        val outcome = executor.invoke(
            target(parameter("token", "java.lang.String", DebugParameterKind.STRING)),
            mapOf("token" to "u1"),
            timeoutMillis = 1_500L
        )

        assertTrue(outcome is DebugCallOutcome.Failure)
        outcome as DebugCallOutcome.Failure
        assertEquals(DebugErrorCode.TIMEOUT, outcome.code)
        assertTrue(outcome.message.contains("1500ms"))
    }

    @Test
    fun `json result is pretty printed`() {
        val executor = DebugCallExecutor { _, _ ->
            okResponse(
                JsonObject().apply {
                    addProperty("returnType", "java.util.Map")
                    addProperty("resultKind", "json")
                    addProperty("result", """{"a":1,"b":{"c":2}}""")
                }
            )
        }

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        assertEquals("java.util.Map", outcome.returnType)
        assertEquals("json", outcome.kind)
        assertTrue(outcome.body.contains("\n"))
        assertTrue(outcome.body.contains("\"a\": 1"))
    }

    @Test
    fun `stage timings pass from response to success outcome`() {
        val executor = DebugCallExecutor { _, _ ->
            DebugResponse.parse(
                """{"id":"req-1","op":"invoke","ok":true,"elapsedMs":1500,"prepareMs":1,"executeMs":41,"encodeMs":1432,"payload":{"returnType":"java.util.List","resultKind":"bundle"}}"""
            )
        }

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        assertEquals(1500L, outcome.elapsedMs)
        assertEquals(1L, outcome.prepareMs)
        assertEquals(41L, outcome.executeMs)
        assertEquals(1432L, outcome.encodeMs)
    }

    @Test
    fun `void and null results have explicit labels`() {
        val void = executorWith(JsonObject().apply {
            addProperty("returnType", "void")
            addProperty("resultKind", "void")
        }).invoke(target()) as DebugCallOutcome.Success
        assertEquals("void（方法没有返回值）", void.body)

        val nullResult = executorWith(JsonObject().apply {
            addProperty("returnType", "java.lang.String")
            addProperty("resultKind", "null")
        }).invoke(target()) as DebugCallOutcome.Success
        assertEquals("null", nullResult.body)
    }

    @Test
    fun `binary result carries raw frame body and size`() {
        val content = byteArrayOf(1, 2, 3)
        val executor = executorWith(JsonObject().apply {
            addProperty("returnType", "byte[]")
            addProperty("resultKind", "binary")
            addProperty("size", content.size)
        }, body = content)

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        assertEquals("binary", outcome.kind)
        assertArrayEquals(content, outcome.binary?.content)
        assertEquals(3L, outcome.binary?.size)
        assertEquals("", outcome.body)
    }

    @Test
    fun `large json skips pretty printing`() {
        val value = "x".repeat(DebugRenderLimits.MAX_RENDERED_CHARS + 1)
        val executor = executorWith(JsonObject().apply {
            addProperty("returnType", "java.lang.String")
            addProperty("resultKind", "json")
            addProperty("result", """{"v":"$value"}""")
        })

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        assertEquals("json", outcome.kind)
        assertFalse("超过展示阈值时不应重新缩进", outcome.body.contains("\n"))
    }

    @Test
    fun `file result exposes path and size`() {
        val executor = executorWith(JsonObject().apply {
            addProperty("returnType", "java.io.File")
            addProperty("resultKind", "file")
            addProperty("filePath", "/tmp/lucky-debug/result.bin")
            addProperty("size", 128)
            addProperty("exists", true)
        })

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        assertEquals("file", outcome.kind)
        assertEquals("/tmp/lucky-debug/result.bin", outcome.file?.path)
        assertEquals(128L, outcome.file?.size)
        assertTrue(outcome.file?.exists == true)
        assertEquals("", outcome.body)
    }

    @Test
    fun `bundle result slices frame body into typed items`() {
        val content = byteArrayOf(1, 2, 3, 4, 5)
        val payload = JsonObject().apply {
            addProperty("returnType", "java.util.List<byte[]>")
            addProperty("resultKind", "bundle")
            addProperty("count", 4)
            addProperty("omittedCount", 1)
            addProperty("bodyBytes", content.size)
            add("items", JsonArray().apply {
                add(bundleItem(0, "binary", "[0]", size = 3, offset = 0, length = 3))
                add(bundleItem(1, "binary", "data.bin", size = 2, offset = 3, length = 2))
                add(JsonObject().apply {
                    addProperty("index", 2)
                    addProperty("kind", "file")
                    addProperty("name", "a.txt")
                    addProperty("path", "/tmp/a.txt")
                    addProperty("size", 12)
                    addProperty("exists", true)
                })
                add(JsonObject().apply {
                    addProperty("index", 3)
                    addProperty("kind", "skipped")
                    addProperty("name", "[3]")
                    addProperty("reason", "item limit")
                    addProperty("size", -1)
                })
            })
        }
        val executor = executorWith(payload, body = content)

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        assertEquals("bundle", outcome.kind)
        assertEquals("", outcome.body)
        assertNull(outcome.binary)
        assertNull(outcome.file)
        val bundle = requireNotNull(outcome.bundle)
        assertEquals(5L, bundle.totalBytes)
        assertEquals(1, bundle.omittedCount)
        assertEquals(4, bundle.items.size)

        val first = bundle.items[0] as DebugBundleItem.Binary
        assertEquals(0, first.index)
        assertEquals("[0]", first.name)
        assertEquals(3L, first.size)
        assertArrayEquals(byteArrayOf(1, 2, 3), first.bytes())

        val second = bundle.items[1] as DebugBundleItem.Binary
        assertEquals("data.bin", second.name)
        assertArrayEquals(byteArrayOf(4, 5), second.bytes())

        val file = bundle.items[2] as DebugBundleItem.File
        assertEquals("/tmp/a.txt", file.path)
        assertEquals(12L, file.size)
        assertTrue(file.exists)

        val skipped = bundle.items[3] as DebugBundleItem.Skipped
        assertEquals("item limit", skipped.reason)
        assertFalse("missing loadable flag defaults to false", skipped.loadable)
        assertNull(outcome.resultId)
    }

    @Test
    fun `bundle result parses resultId and lazy loadable flags`() {
        val payload = JsonObject().apply {
            addProperty("returnType", "java.util.List<byte[]>")
            addProperty("resultKind", "bundle")
            addProperty("resultId", "result-1")
            addProperty("count", 2)
            addProperty("omittedCount", 2)
            add("items", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("index", 0)
                    addProperty("kind", "skipped")
                    addProperty("name", "[0]")
                    addProperty("reason", "budget exhausted")
                    addProperty("size", 10)
                    addProperty("loadable", true)
                })
                add(JsonObject().apply {
                    addProperty("index", 1)
                    addProperty("kind", "skipped")
                    addProperty("name", "[1]")
                    addProperty("reason", "read exceeded budget")
                    addProperty("size", 10)
                })
            })
        }
        val executor = executorWith(payload)

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        assertEquals("result-1", outcome.resultId)
        val items = requireNotNull(outcome.bundle).items
        assertTrue((items[0] as DebugBundleItem.Skipped).loadable)
        assertFalse((items[1] as DebugBundleItem.Skipped).loadable)
    }

    @Test
    fun `bundle binary items degrade when frame body or slice is missing`() {
        val payload = JsonObject().apply {
            addProperty("returnType", "java.util.List<byte[]>")
            addProperty("resultKind", "bundle")
            addProperty("bodyBytes", 2)
            add("items", JsonArray().apply {
                add(bundleItem(0, "binary", "[0]", size = 2, offset = 0, length = 2))
                add(bundleItem(1, "binary", "[1]", size = 5, offset = 1, length = 5))
            })
        }

        val valid = executorWith(payload, body = byteArrayOf(7, 8))
            .invoke(target()) as DebugCallOutcome.Success
        val bundle = requireNotNull(valid.bundle)
        assertArrayEquals(byteArrayOf(7, 8), (bundle.items[0] as DebugBundleItem.Binary).bytes())
        val outOfRange = bundle.items[1] as DebugBundleItem.Skipped
        assertEquals("body unavailable", outOfRange.reason)

        val withoutBody = executorWith(payload, body = null)
            .invoke(target()) as DebugCallOutcome.Success
        assertTrue(withoutBody.bundle!!.items[0] is DebugBundleItem.Skipped)
    }

    @Test
    fun `bundle empty binary items do not require frame body`() {
        val executor = executorWith(JsonObject().apply {
            addProperty("returnType", "java.util.List<byte[]>")
            addProperty("resultKind", "bundle")
            addProperty("bodyBytes", 0)
            add("items", JsonArray().apply {
                add(bundleItem(0, "binary", "[0]", size = 0, offset = 0, length = 0))
            })
        }, body = null)

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        val item = requireNotNull(outcome.bundle).items[0] as DebugBundleItem.Binary
        assertEquals(0L, item.size)
        assertEquals(0, item.bytes().size)
    }

    @Test
    fun `bundle without items is empty`() {
        val executor = executorWith(JsonObject().apply {
            addProperty("returnType", "java.util.List<byte[]>")
            addProperty("resultKind", "bundle")
            add("items", JsonArray())
        })

        val outcome = executor.invoke(target()) as DebugCallOutcome.Success

        assertEquals("bundle", outcome.kind)
        assertEquals("", outcome.body)
        val bundle = requireNotNull(outcome.bundle)
        assertTrue(bundle.items.isEmpty())
        assertEquals(0L, bundle.totalBytes)
        assertEquals(0, bundle.omittedCount)
    }

    private fun executorWith(payload: JsonObject, body: ByteArray? = null): DebugCallExecutor =
        DebugCallExecutor { _, _ -> okResponse(payload, body = body) }

    private fun okResponse(
        payload: JsonObject,
        elapsedMs: Long = 12L,
        body: ByteArray? = null
    ): DebugResponse {
        val root = JsonObject().apply {
            addProperty("id", "req-1")
            addProperty("op", "invoke")
            addProperty("protocolVersion", 1)
            addProperty("ok", true)
            add("payload", payload)
            addProperty("elapsedMs", elapsedMs)
        }
        return DebugResponse.parse(root.toString(), body)
    }

    private fun errorResponse(code: String, message: String, stack: String?): DebugResponse {
        val root = JsonObject().apply {
            addProperty("id", "req-1")
            addProperty("op", "invoke")
            addProperty("protocolVersion", 1)
            addProperty("ok", false)
            addProperty("errorCode", code)
            addProperty("errorMessage", message)
            if (stack != null) {
                addProperty("stackTrace", stack)
            }
            add("payload", JsonObject())
            addProperty("elapsedMs", 5L)
        }
        return DebugResponse.parse(root.toString())
    }

    private fun jsonPayload() = JsonObject().apply {
        addProperty("returnType", "java.lang.String")
        addProperty("resultKind", "text")
        addProperty("result", "ok")
    }

    private fun bundleItem(
        index: Int,
        kind: String,
        name: String,
        size: Long,
        offset: Long,
        length: Long
    ): JsonObject = JsonObject().apply {
        addProperty("index", index)
        addProperty("kind", kind)
        addProperty("name", name)
        addProperty("size", size)
        addProperty("offset", offset)
        addProperty("length", length)
    }

    private fun target(vararg parameters: DebugParameter): DebugTarget = DebugTarget(
        moduleName = "demo",
        className = "demo.Api",
        methodName = "get",
        parameters = parameters.toList(),
        signature = "get(${parameters.joinToString { it.typeName }})"
    )

    private fun parameter(
        name: String,
        typeName: String,
        kind: DebugParameterKind
    ): DebugParameter = DebugParameter(
        index = 0,
        name = name,
        typeName = typeName,
        kind = kind
    )
}
