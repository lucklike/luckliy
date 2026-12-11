package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugCallOutcome
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.protocol.DebugErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DebugCallRecordFactory] 的快照规则：
 *
 * - 成功调用记录 SUCCESS、耗时与返回类型，失败调用记录错误码；
 * - 三种传参模式分别生成可读的参数文本；
 * - 大文本原样保留，不做长度截断；
 * - 搜索文本覆盖方法、路径、参数与状态且不区分大小写。
 */
class DebugCallRecordFactoryTest {

    @Test
    fun `successful json call records request and result`() {
        val record = DebugCallRecordFactory.create(
            target = target(),
            jsonArguments = """{"id":"42"}""",
            outcome = DebugCallOutcome.Success(
                returnType = "demo.User",
                kind = "json",
                body = """{"name":"lucky"}""",
                elapsedMs = 123
            ),
            id = 7,
            timestampMillis = 1_000
        )

        assertEquals(7L, record.id)
        assertEquals(1_000L, record.timestampMillis)
        assertEquals("SUCCESS", record.status)
        assertTrue(record.success)
        assertEquals(123L, record.elapsedMs)
        assertEquals("demo.UserApi#getUser", record.displayName)
        assertEquals("GET /users/1", record.requestLabel)
        // baseUrl 一并保存，历史详情与 tooltip 可以还原完整地址
        assertEquals("http://localhost:8080", record.baseUrl)
        assertEquals("http://localhost:8080/users/1", record.fullRequestUrl)
        assertEquals("""{"id":"42"}""", record.argumentsText)
        assertEquals("""{"name":"lucky"}""", record.resultText)
        assertEquals("demo.User", record.returnType)
        assertFalse(record.truncated)
        assertNull(record.scriptSource)
        // 原始输入用于历史回填，与展示文本一并保存
        assertEquals(DebugCallArgumentMode.JSON, record.argumentMode)
        assertEquals("""{"id":"42"}""", record.jsonArguments)
        assertTrue(record.formValues.isEmpty())
        assertTrue(record.labelArguments.isEmpty())
    }

    @Test
    fun `label arguments list each parameter with mode`() {
        val record = DebugCallRecordFactory.create(
            target = target(),
            labelArguments = listOf(
                DebugLabelInput(0, DebugLabelMode.SIMPLE, "42"),
                DebugLabelInput(1, DebugLabelMode.JSON, """{"enabled":true}""")
            ),
            outcome = DebugCallOutcome.Success(
                returnType = "void",
                kind = "void",
                body = "void（方法没有返回值）",
                elapsedMs = 5
            ),
            id = 1
        )

        assertEquals(
            "id (java.lang.String) [SIMPLE]\n42\n\n" +
                "request (demo.Request) [JSON]\n{\"enabled\":true}",
            record.argumentsText
        )
        assertTrue(record.resultText.contains("void"))
        assertEquals(DebugCallArgumentMode.LABEL, record.argumentMode)
        // 参数名随快照保存，历史详情按参数分页展示时直接使用
        assertEquals(listOf("id", "request"), record.parameterNames)
        assertEquals(
            listOf(DebugLabelMode.SIMPLE, DebugLabelMode.JSON),
            record.labelArguments.map { it.mode }
        )
        assertEquals("42", record.labelArguments[0].text)
        assertNull(record.jsonArguments)
    }

    @Test
    fun `form arguments render key value pairs`() {
        val text = DebugCallRecordFactory.describeArguments(
            target(),
            mapOf("id" to "42", "empty" to ""),
            null,
            null
        )
        assertEquals("id = 42\nempty = <empty>", text)
    }

    @Test
    fun `empty arguments are described explicitly`() {
        assertEquals(
            "<no arguments>",
            DebugCallRecordFactory.describeArguments(target(), emptyMap(), null, null)
        )
    }

    @Test
    fun `form call keeps raw values for refill`() {
        val record = DebugCallRecordFactory.create(
            target = target(),
            formValues = mapOf("id" to "42"),
            outcome = DebugCallOutcome.Success(
                returnType = "void",
                kind = "void",
                body = "void（方法没有返回值）",
                elapsedMs = 1
            ),
            id = 5
        )

        assertEquals(DebugCallArgumentMode.FORM, record.argumentMode)
        assertEquals(mapOf("id" to "42"), record.formValues)
        assertNull(record.jsonArguments)
        assertTrue(record.labelArguments.isEmpty())
    }

    @Test
    fun `failure records error code message and detail`() {
        val record = DebugCallRecordFactory.create(
            target = target(),
            jsonArguments = "{}",
            outcome = DebugCallOutcome.Failure(
                code = DebugErrorCode.TIMEOUT,
                message = "执行超时",
                detail = "堆栈第一行",
                elapsedMs = 30_000
            ),
            id = 2
        )

        assertFalse(record.success)
        assertEquals("TIMEOUT", record.status)
        assertEquals(30_000L, record.elapsedMs)
        assertEquals("执行超时\n\n堆栈第一行", record.resultText)
        assertNull(record.returnType)
    }

    @Test
    fun `binary and file results keep metadata only`() {
        val binary = DebugCallRecordFactory.describeResult(
            DebugCallOutcome.Success(
                returnType = "byte[]",
                kind = "binary",
                body = "",
                elapsedMs = 1,
                binary = com.luckyframework.idea.debug.invoke.DebugBinaryResult(ByteArray(4), 4)
            )
        )
        assertEquals("Binary result: 4 bytes", binary)

        val file = DebugCallRecordFactory.describeResult(
            DebugCallOutcome.Success(
                returnType = "java.io.File",
                kind = "file",
                body = "",
                elapsedMs = 1,
                file = com.luckyframework.idea.debug.invoke.DebugFileResult("/tmp/a.txt", 12)
            )
        )
        assertEquals("File result: /tmp/a.txt (12 bytes)", file)
    }

    @Test
    fun `large texts are kept as is`() {
        val large = "x".repeat(30_000)
        val record = DebugCallRecordFactory.create(
            target = target(),
            jsonArguments = large,
            outcome = DebugCallOutcome.Success(
                returnType = "java.lang.String",
                kind = "text",
                body = large,
                elapsedMs = 1
            ),
            id = 3
        )

        // 参数与结果原样保留：不截断、不追加截断标记、不置 truncated
        assertFalse(record.truncated)
        assertEquals(large, record.jsonArguments)
        assertEquals(large, record.argumentsText)
        assertEquals(large, record.resultText)
    }

    @Test
    fun `search text matches method path status and arguments case insensitively`() {
        val record = DebugCallRecordFactory.create(
            target = target(),
            jsonArguments = """{"Name":"Lucky"}""",
            outcome = DebugCallOutcome.Success(
                returnType = "java.lang.String",
                kind = "text",
                body = "Done",
                elapsedMs = 1
            ),
            id = 4
        )

        assertTrue(record.searchText.contains("demo.userapi#getuser"))
        assertTrue(record.searchText.contains("get /users/1"))
        assertTrue(record.searchText.contains("success"))
        assertTrue(record.searchText.contains("lucky"))
    }

    @Test
    fun `return type prefers component view and keeps scripted type`() {
        val target = target(
            returnType = DebugParameter(0, "result", "java.util.List<demo.User>", DebugParameterKind.LIST)
        )
        val record = DebugCallRecordFactory.create(
            target = target,
            outcome = DebugCallOutcome.Success(
                returnType = "java.util.List<E>",
                kind = "json",
                body = "[]",
                elapsedMs = 1
            ),
            id = 8
        )
        // 非脚本调用存组件视角：声明视角的 E 不能出现在历史详情里
        assertEquals("java.util.List<demo.User>", record.returnType)

        val scripted = DebugCallRecordFactory.create(
            target = target,
            outcome = DebugCallOutcome.Success(
                returnType = "java.util.List<E>",
                kind = "text",
                body = "ok",
                elapsedMs = 1,
                scripted = true
            ),
            id = 9
        )
        // 脚本结果与 API 声明无关，保留 launcher 回传的类型
        assertEquals("java.util.List<E>", scripted.returnType)
    }

    private fun target(returnType: DebugParameter? = null): DebugTarget = DebugTarget(
        moduleName = "demo",
        className = "demo.UserApi",
        methodName = "getUser",
        parameters = listOf(
            DebugParameter(0, "id", "java.lang.String", DebugParameterKind.STRING),
            DebugParameter(1, "request", "demo.Request", DebugParameterKind.OBJECT)
        ),
        signature = "getUser(java.lang.String, demo.Request)",
        httpMethod = "GET",
        baseUrl = "http://localhost:8080",
        requestPath = "/users/1",
        returnType = returnType
    )
}
