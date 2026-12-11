package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import junit.framework.TestCase

/**
 * [DebugCallHistoryArguments]：Label 模式参数区块的还原规则，包括旧记录
 * 从展示快照说明行补全参数名/类型的行为。
 */
class DebugCallHistoryArgumentsTest : TestCase() {

    fun testLabelModeResolvesPersistedNamesAndTypes() {
        val arguments = DebugCallHistoryArguments.labelArgumentsOf(
            labelRecord(
                parameterNames = listOf("request", "handler"),
                parameterTypes = listOf("demo.Request", "demo.Handler")
            )
        )

        assertEquals(listOf("request", "handler"), arguments.map { it.name })
        assertEquals(listOf("demo.Request", "demo.Handler"), arguments.map { it.typeName })
        assertEquals(listOf(DebugLabelMode.JSON, DebugLabelMode.JAVA), arguments.map { it.mode })
        assertEquals("""{"id":"1"}""", arguments[0].text)
        assertEquals("public class LuckyDebugArg1 { }", arguments[1].text)
    }

    fun testDisplayTypesArePreferredOverDeclaredTypes() {
        // 继承方法的声明视角是 Object，详情应展示组件类展开后的实际类型
        val arguments = DebugCallHistoryArguments.labelArgumentsOf(
            labelRecord(parameterTypes = listOf("java.lang.Object", "java.lang.Object"))
                .copy(parameterDisplayTypes = listOf("demo.Request", "demo.Handler"))
        )

        assertEquals(listOf("demo.Request", "demo.Handler"), arguments.map { it.typeName })
    }

    fun testLegacyRecordRecoversNamesAndTypesFromSnapshotHeaders() {
        val arguments = DebugCallHistoryArguments.labelArgumentsOf(
            labelRecord(parameterNames = emptyList(), parameterTypes = emptyList())
        )

        // 旧记录没有持久化参数元数据，从 `name (type) [MODE]` 说明行还原
        assertEquals(listOf("request", "handler"), arguments.map { it.name })
        assertEquals(listOf("demo.Request", "demo.Handler"), arguments.map { it.typeName })
    }

    fun testBlankParameterTextUsesPlaceholder() {
        val arguments = DebugCallHistoryArguments.labelArgumentsOf(
            labelRecord(
                labelArguments = listOf(DebugLabelInput(0, DebugLabelMode.SIMPLE, "  "))
            )
        )

        assertEquals("<empty>", arguments.single().text)
    }

    fun testNonLabelModeHasNoParameterBlocks() {
        val record = labelRecord().copy(
            argumentMode = DebugCallArgumentMode.JSON,
            jsonArguments = """{"id":"1"}"""
        )

        assertTrue(DebugCallHistoryArguments.labelArgumentsOf(record).isEmpty())
    }

    private fun labelRecord(
        parameterNames: List<String> = listOf("request", "handler"),
        parameterTypes: List<String> = listOf("demo.Request", "demo.Handler"),
        labelArguments: List<DebugLabelInput> = listOf(
            DebugLabelInput(0, DebugLabelMode.JSON, """{"id":"1"}"""),
            DebugLabelInput(1, DebugLabelMode.JAVA, "public class LuckyDebugArg1 { }")
        )
    ): DebugCallRecord = DebugCallRecord(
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
        labelArguments = labelArguments,
        argumentsText = """
            request (demo.Request) [JSON]
            {"id":"1"}

            handler (demo.Handler) [JAVA]
            public class LuckyDebugArg1 { }
        """.trimIndent(),
        scriptSource = null,
        success = true,
        status = "SUCCESS",
        elapsedMs = 1,
        returnType = "void",
        resultKind = "void",
        resultText = "void",
        truncated = false
    )
}
