package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import junit.framework.TestCase

/**
 * [DebugCallHistoryArguments]：Label 模式参数区块的还原规则，包括旧记录
 * 从展示快照说明行补全参数名/类型的行为。
 *
 * 大字段全部外置后 `labelArgumentsOf` 需要 (record, payload) 两元组；用例
 * 手工构造两者，聚焦还原规则本身，不依赖 service。
 */
class DebugCallHistoryArgumentsTest : TestCase() {

    fun testLabelModeResolvesPersistedNamesAndTypes() {
        val (record, payload) = labelRecord(
            parameterNames = listOf("request", "handler"),
            parameterTypes = listOf("demo.Request", "demo.Handler")
        )
        val arguments = DebugCallHistoryArguments.labelArgumentsOf(record, payload)

        assertEquals(listOf("request", "handler"), arguments.map { it.name })
        assertEquals(listOf("demo.Request", "demo.Handler"), arguments.map { it.typeName })
        assertEquals(listOf(DebugLabelMode.JSON, DebugLabelMode.JAVA), arguments.map { it.mode })
        assertEquals("""{"id":"1"}""", arguments[0].text)
        assertEquals("public class LuckyDebugArg1 { }", arguments[1].text)
    }

    fun testDisplayTypesArePreferredOverDeclaredTypes() {
        // 继承方法的声明视角是 Object，详情应展示组件类展开后的实际类型
        val (record, payload) = labelRecord(
            parameterTypes = listOf("java.lang.Object", "java.lang.Object")
        )
        val arguments = DebugCallHistoryArguments.labelArgumentsOf(
            record.copy(parameterDisplayTypes = listOf("demo.Request", "demo.Handler")),
            payload
        )

        assertEquals(listOf("demo.Request", "demo.Handler"), arguments.map { it.typeName })
    }

    fun testLegacyRecordRecoversNamesAndTypesFromSnapshotHeaders() {
        val (record, payload) = labelRecord(
            parameterNames = emptyList(),
            parameterTypes = emptyList()
        )
        val arguments = DebugCallHistoryArguments.labelArgumentsOf(record, payload)

        // 旧记录没有持久化参数元数据，从 `name (type) [MODE]` 说明行还原
        assertEquals(listOf("request", "handler"), arguments.map { it.name })
        assertEquals(listOf("demo.Request", "demo.Handler"), arguments.map { it.typeName })
    }

    fun testBlankParameterTextUsesPlaceholder() {
        val (record, payload) = labelRecord(
            labelArguments = listOf(DebugLabelInput(0, DebugLabelMode.SIMPLE, "  "))
        )
        val arguments = DebugCallHistoryArguments.labelArgumentsOf(record, payload)

        assertEquals("<empty>", arguments.single().text)
    }

    fun testNonLabelModeHasNoParameterBlocks() {
        val (record, payload) = labelRecord()
        val json = record.copy(argumentMode = DebugCallArgumentMode.JSON)
        val jsonPayload = payload.copy(jsonArguments = """{"id":"1"}""")

        assertTrue(DebugCallHistoryArguments.labelArgumentsOf(json, jsonPayload).isEmpty())
    }

    /** 返回 record + payload 两元组；record 里的 payloadFile 留空不影响 labelArgumentsOf。 */
    private fun labelRecord(
        parameterNames: List<String> = listOf("request", "handler"),
        parameterTypes: List<String> = listOf("demo.Request", "demo.Handler"),
        labelArguments: List<DebugLabelInput> = listOf(
            DebugLabelInput(0, DebugLabelMode.JSON, """{"id":"1"}"""),
            DebugLabelInput(1, DebugLabelMode.JAVA, "public class LuckyDebugArg1 { }")
        )
    ): Pair<DebugCallRecord, DebugCallPayload> {
        val argumentsText = """
            request (demo.Request) [JSON]
            {"id":"1"}

            handler (demo.Handler) [JAVA]
            public class LuckyDebugArg1 { }
        """.trimIndent()
        val payload = DebugCallPayload(
            argumentsText = argumentsText,
            labelArguments = labelArguments,
            resultText = "void"
        )
        val record = DebugCallRecord(
            id = 1,
            timestampMillis = 1,
            moduleName = "demo",
            className = "demo.Api",
            methodName = "call",
            parameterTypes = parameterTypes,
            parameterNames = parameterNames,
            httpMethod = "POST",
            requestPath = "/api",
            argumentMode = DebugCallArgumentMode.LABEL,
            success = true,
            status = "SUCCESS",
            elapsedMs = 1,
            returnType = "void",
            resultKind = "void",
            truncated = false,
            payloadFile = "",
            argumentFingerprint = payload.argumentFingerprint(),
            scriptFingerprint = payload.scriptFingerprint(),
            resultSizeChars = payload.resultText.length
        )
        return record to payload
    }
}
