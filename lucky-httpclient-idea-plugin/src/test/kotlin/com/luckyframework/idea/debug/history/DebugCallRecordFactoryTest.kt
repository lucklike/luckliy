package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugBundleItem
import com.luckyframework.idea.debug.invoke.DebugCallOutcome
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import com.luckyframework.idea.debug.invoke.DebugResultBundle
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
 * - 列表搜索可命中方法、路径与状态且不区分大小写，隐藏的参数/结果不参与。
 */
class DebugCallRecordFactoryTest {

    @Test
    fun `successful json call records request and result`() {
        val (record, payload) = DebugCallRecordFactory.create(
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
        assertEquals("""{"id":"42"}""", payload.argumentsText)
        assertEquals("""{"name":"lucky"}""", payload.resultText)
        assertEquals("demo.User", record.returnType)
        assertFalse(record.truncated)
        assertNull(payload.scriptSource)
        // 原始输入用于历史回填，与展示文本一并外置
        assertEquals(DebugCallArgumentMode.JSON, record.argumentMode)
        assertEquals("""{"id":"42"}""", payload.jsonArguments)
        assertTrue(payload.formValues.isEmpty())
        assertTrue(payload.labelArguments.isEmpty())
    }

    @Test
    fun `label arguments list each parameter with mode`() {
        val (record, payload) = DebugCallRecordFactory.create(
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
            payload.argumentsText
        )
        assertTrue(payload.resultText.contains("void"))
        assertEquals(DebugCallArgumentMode.LABEL, record.argumentMode)
        // 参数名随快照保存，历史详情按参数分页展示时直接使用
        assertEquals(listOf("id", "request"), record.parameterNames)
        assertEquals(
            listOf(DebugLabelMode.SIMPLE, DebugLabelMode.JSON),
            payload.labelArguments.map { it.mode }
        )
        assertEquals("42", payload.labelArguments[0].text)
        assertNull(payload.jsonArguments)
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
        val (record, payload) = DebugCallRecordFactory.create(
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
        assertEquals(mapOf("id" to "42"), payload.formValues)
        assertNull(payload.jsonArguments)
        assertTrue(payload.labelArguments.isEmpty())
    }

    @Test
    fun `failure records error code message and detail`() {
        val (record, payload) = DebugCallRecordFactory.create(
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
        assertEquals("执行超时\n\n堆栈第一行", payload.resultText)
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
    fun `bundle results describe each item without binary content`() {
        val (record, payload) = DebugCallRecordFactory.create(
            target = target(),
            outcome = DebugCallOutcome.Success(
                returnType = "java.util.List<byte[]>",
                kind = "bundle",
                body = "",
                elapsedMs = 3,
                bundle = DebugResultBundle(
                    items = listOf(
                        DebugBundleItem.Binary(0, "[0]", 3, byteArrayOf(1, 2, 3), 0, 3),
                        DebugBundleItem.Binary(1, "data.bin", 2, null, 0, 0),
                        DebugBundleItem.File(2, "a.txt", "/tmp/a.txt", 12, exists = false),
                        DebugBundleItem.Skipped(3, "[3]", -1, "item limit")
                    ),
                    totalBytes = 5,
                    omittedCount = 1
                )
            ),
            id = 14
        )

        assertEquals("bundle", record.resultKind)
        assertEquals(
            "Bundle result: 4 items (1 skipped)\n" +
                "#0 binary [0] (3 bytes)\n" +
                "#1 binary data.bin (2 bytes)\n" +
                "#2 file /tmp/a.txt (12 bytes, missing)\n" +
                "#3 skipped [3]: item limit",
            payload.resultText
        )

        val empty = DebugCallRecordFactory.describeResult(
            DebugCallOutcome.Success(
                returnType = "java.util.List<byte[]>",
                kind = "bundle",
                body = "",
                elapsedMs = 1,
                bundle = DebugResultBundle(emptyList(), 0)
            )
        )
        assertEquals("Bundle result: <empty>", empty)
    }

    @Test
    fun `large texts are kept as is`() {
        val large = "x".repeat(30_000)
        val (record, payload) = DebugCallRecordFactory.create(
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

        // 未超硬上限：参数与结果原样保留，不置 truncated
        assertFalse(record.truncated)
        assertEquals(large, payload.jsonArguments)
        assertEquals(large, payload.argumentsText)
        assertEquals(large, payload.resultText)
    }

    @Test
    fun `list search matches method path and status but not hidden arguments`() {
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
        ).record

        assertTrue(DebugCallHistorySearch.matches(record, "demo.userapi#getuser"))
        assertTrue(DebugCallHistorySearch.matches(record, "get /users/1"))
        assertTrue(DebugCallHistorySearch.matches(record, "success"))
        // 参数与结果不参与列表过滤
        assertFalse(DebugCallHistorySearch.matches(record, "lucky"))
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
        ).record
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
        ).record
        // 脚本结果与 API 声明无关，保留 launcher 回传的类型
        assertEquals("java.util.List<E>", scripted.returnType)
    }

    @Test
    fun `stage timings pass from outcome to record`() {
        val success = DebugCallRecordFactory.create(
            target = target(),
            jsonArguments = "{}",
            outcome = DebugCallOutcome.Success(
                returnType = "void",
                kind = "void",
                body = "void（方法没有返回值）",
                elapsedMs = 1738,
                prepareMs = 1426,
                executeMs = 312,
                encodeMs = 4
            ),
            id = 10
        ).record
        // 总耗时包含首次容器初始化，阶段拆分必须随记录一起保存
        assertEquals(1738L, success.elapsedMs)
        assertEquals(1426L, success.prepareMs)
        assertEquals(312L, success.executeMs)
        assertEquals(4L, success.encodeMs)

        val failure = DebugCallRecordFactory.create(
            target = target(),
            jsonArguments = "{}",
            outcome = DebugCallOutcome.Failure(
                code = DebugErrorCode.TIMEOUT,
                message = "执行超时",
                elapsedMs = 30_000,
                prepareMs = 20_000,
                executeMs = 10_000
            ),
            id = 11
        ).record
        assertEquals(20_000L, failure.prepareMs)
        assertEquals(10_000L, failure.executeMs)
        assertEquals(-1L, failure.encodeMs)
    }

    @Test
    fun `stage timings default to minus one for old outcomes`() {
        val record = DebugCallRecordFactory.create(
            target = target(),
            jsonArguments = "{}",
            outcome = DebugCallOutcome.Success(
                returnType = "void",
                kind = "void",
                body = "void（方法没有返回值）",
                elapsedMs = 5
            ),
            id = 12
        ).record
        // 未回传阶段耗时时保持 -1，UI 据此回退为只显示总耗时
        assertEquals(-1L, record.prepareMs)
        assertEquals(-1L, record.executeMs)
        assertEquals(-1L, record.encodeMs)
        // 容器已就绪时没有启动耗时
        assertEquals(-1L, record.startupMs)
    }

    @Test
    fun `container startup passes to record`() {
        val record = DebugCallRecordFactory.create(
            target = target(),
            jsonArguments = "{}",
            outcome = DebugCallOutcome.Success(
                returnType = "void",
                kind = "void",
                body = "void（方法没有返回值）",
                elapsedMs = 1730,
                prepareMs = 0,
                executeMs = 1717
            ),
            id = 13,
            startupMs = 12_400
        ).record
        // 启动后自动执行的首次调用：启动耗时独立于方法耗时保存
        assertEquals(12_400L, record.startupMs)
        assertEquals(1730L, record.elapsedMs)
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
