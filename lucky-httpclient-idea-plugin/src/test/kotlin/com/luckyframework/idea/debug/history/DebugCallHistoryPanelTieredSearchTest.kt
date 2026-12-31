package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 历史页搜索框的多级搜索：
 *
 * - 回车把搜索词固化为输入框内的条件胶囊并清空输入区；
 * - 后续搜索在当前结果上继续收窄（AND 叠加）；
 * - 条件胶囊过多时折叠较早条件，移除后重新过滤。
 */
class DebugCallHistoryPanelTieredSearchTest : BasePlatformTestCase() {

    private lateinit var panel: DebugCallHistoryPanel

    fun testCommittedConditionsNarrowResults() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1, className = "demo.Api", methodName = "list", argumentsText = "id=1"))
        service.recordPair(record(2, className = "demo.Api", methodName = "get", argumentsText = "id=2"))
        service.recordPair(record(3, className = "demo.Other", methodName = "list", argumentsText = "id=3"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}

                // 第一级：按类名过滤，Other 被排除
                panel.setFilterTextForTest("api")
                assertEquals(2, callRows())
                panel.commitFilterForTest()
                assertEquals("", panel.filterTextForTest())
                assertEquals(listOf("api"), panel.filterConditionsForTest())
                assertEquals(2, callRows())

                // 第二级：在上一级结果中继续按方法名过滤
                panel.setFilterTextForTest("get")
                assertEquals(1, callRows())
                panel.commitFilterForTest()
                assertEquals(listOf("api", "get"), panel.filterConditionsForTest())
                assertEquals(1, callRows())

                // 第三级：与已有条件不相交时结果为空
                panel.setFilterTextForTest("list")
                assertTrue(panel.rowKindsForTest().isEmpty())

                // 移除中间条件后，剩余条件（含输入框中的搜索词）重新组合过滤
                panel.removeFilterConditionForTest(1)
                assertEquals(listOf("api"), panel.filterConditionsForTest())
                assertEquals(1, callRows())
                assertEquals(
                    listOf("call:1"),
                    panel.rowKindsForTest().filter { it.startsWith("call:") }
                )
            }
        } finally {
            disposePanel()
        }
    }

    fun testSingleCommittedConditionHidesHiddenArgumentMatches() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(
            record(
                1,
                className = "demo.TdiProfileKeypointDBAPI",
                methodName = "selectList",
                argumentsText = "query (demo.TdiProfileKeypointQuery) [SIMPLE]\n{}"
            )
        )
        service.recordPair(
            record(
                2,
                className = "demo.TdiProfileKeypointDBAPI",
                methodName = "lambdaQuery",
                argumentsText = "{}"
            )
        )

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                panel.setFilterTextForTest("Query")
                assertEquals(listOf("call:2"), panel.rowKindsForTest().filter { it.startsWith("call:") })

                // 固化为条件胶囊后使用同样的匹配规则，不再因参数文本命中
                panel.commitFilterForTest()
                assertEquals(listOf("Query"), panel.filterConditionsForTest())
                assertEquals(listOf("call:2"), panel.rowKindsForTest().filter { it.startsWith("call:") })
            }
        } finally {
            disposePanel()
        }
    }

    fun testManyCommittedConditionsFoldEarlierOnes() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                listOf("one", "two", "three", "four", "five").forEach { value ->
                    panel.setFilterTextForTest(value)
                    panel.commitFilterForTest()
                }
                assertEquals(
                    listOf("one", "two", "three", "four", "five"),
                    panel.filterConditionsForTest()
                )
                // 面板尚未布局、宽度未知：保留尾部三条，较早的两条折叠进 +N
                assertEquals(listOf("one", "two"), panel.hiddenFilterConditionsForTest())
                assertEquals(
                    listOf("three", "four", "five"),
                    panel.visibleFilterConditionsForTest()
                )

                panel.removeFilterConditionForTest(0)
                assertEquals(listOf("two"), panel.hiddenFilterConditionsForTest())
                assertEquals(
                    listOf("three", "four", "five"),
                    panel.visibleFilterConditionsForTest()
                )
            }
        } finally {
            disposePanel()
        }
    }

    private fun callRows(): Int =
        panel.rowKindsForTest().count { it.startsWith("call:") }

    private fun disposePanel() {
        ApplicationManager.getApplication().invokeAndWait {
            if (this::panel.isInitialized) {
                Disposer.dispose(panel)
            }
        }
    }

    private fun record(
        id: Long,
        className: String = "demo.Api",
        methodName: String = "call$id",
        argumentsText: String = ""
    ): DebugCallRecordFactory.Result {
        val payload = DebugCallPayload(argumentsText = argumentsText)
        val record = DebugCallRecord(
            id = id,
            timestampMillis = id,
            moduleName = "module-a",
            className = className,
            methodName = methodName,
            parameterTypes = emptyList(),
            httpMethod = null,
            requestPath = null,
            success = true,
            status = "SUCCESS",
            elapsedMs = 1,
            returnType = null,
            resultKind = null,
            truncated = false,
            payloadFile = "",
            argumentFingerprint = payload.argumentFingerprint(),
            scriptFingerprint = payload.scriptFingerprint(),
            resultSizeChars = payload.resultText.length
        )
        return DebugCallRecordFactory.Result(record, payload)
    }

    private fun DebugCallHistoryService.recordPair(result: DebugCallRecordFactory.Result) {
        record(result.record, result.payload)
    }
}
