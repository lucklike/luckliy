package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * 历史面板的两级分组交互：模块/日期标题行、分别折叠、搜索强制展开与删除。
 */
class DebugCallHistoryPanelGroupingTest : BasePlatformTestCase() {

    private lateinit var panel: DebugCallHistoryPanel

    fun testGroupsModulesAndDaysAndTogglesCollapse() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1, "lucky-client"))
        service.recordPair(record(2, "lucky-client"))
        service.recordPair(record(3, "other"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                assertEquals(
                    listOf(
                        "module:lucky-client:2:true",
                        "day:lucky-client:1970-01-01:2:true",
                        "call:2",
                        "call:1",
                        "module:other:1:true",
                        "day:other:1970-01-01:1:true",
                        "call:3"
                    ),
                    panel.rowKindsForTest()
                )

                // 折叠日期分组只隐藏该天记录
                panel.toggleGroupForTest("day:lucky-client:1970-01-01")
                assertEquals(
                    listOf(
                        "module:lucky-client:2:true",
                        "day:lucky-client:1970-01-01:2:false",
                        "module:other:1:true",
                        "day:other:1970-01-01:1:true",
                        "call:3"
                    ),
                    panel.rowKindsForTest()
                )

                // 折叠模块分组隐藏其下日期分组与记录
                panel.toggleGroupForTest("module:lucky-client")
                assertEquals(
                    listOf(
                        "module:lucky-client:2:false",
                        "module:other:1:true",
                        "day:other:1970-01-01:1:true",
                        "call:3"
                    ),
                    panel.rowKindsForTest()
                )

                // 搜索时强制展开，折叠状态不影响命中记录的展示
                panel.setFilterTextForTest("call")
                assertTrue(panel.rowKindsForTest().none { it.endsWith(":false") })
            }
        } finally {
            disposePanel()
        }
    }

    fun testGroupTitlesIncludeFullDateAndCount() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1, "lucky-client"))
        service.recordPair(record(2, "lucky-client"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                assertEquals("▾ lucky-client 2", panel.groupTitleForTest(0))
                assertEquals("▾ W4 1970-01-01 2", panel.groupTitleForTest(1))
                panel.toggleGroupForTest("day:lucky-client:1970-01-01")
                assertEquals("▸ W4 1970-01-01 2", panel.groupTitleForTest(1))
                // 周一至周日胶囊使用 7 种不同底色
                val colors = (14..20).map { day ->
                    panel.weekdayChipColorForTest("2026-12-$day")
                }
                assertTrue(colors.all { it != null })
                assertEquals(7, colors.filterNotNull().toSet().size)
            }
        } finally {
            disposePanel()
        }
    }

    fun testDeleteSelectedRecord() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1, "module-a"))
        service.recordPair(record(2, "module-a"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 面板打开时跟随最新记录（id=2）
                panel.deleteSelectedRowForTest()
                assertEquals(listOf(1L), service.snapshot().map { it.id })
                assertEquals(
                    listOf(
                        "module:module-a:1:true",
                        "day:module-a:1970-01-01:1:true",
                        "call:1"
                    ),
                    panel.rowKindsForTest()
                )
            }
        } finally {
            disposePanel()
        }
    }

    private fun disposePanel() {
        ApplicationManager.getApplication().invokeAndWait {
            if (this::panel.isInitialized) {
                Disposer.dispose(panel)
            }
        }
    }

    private fun record(id: Long, module: String): DebugCallRecordFactory.Result {
        val payload = DebugCallPayload()
        val record = DebugCallRecord(
            id = id,
            timestampMillis = id,
            moduleName = module,
            className = "demo.Api",
            methodName = "call$id",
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
