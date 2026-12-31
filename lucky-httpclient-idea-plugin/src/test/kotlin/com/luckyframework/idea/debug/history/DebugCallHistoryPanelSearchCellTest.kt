package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.Component
import java.awt.Container
import javax.swing.JLabel

/**
 * 搜索命中态的单元格渲染：
 *
 * 高亮改为 HistoryCellLabel 自绘区间后，单元格文本必须是纯文本 ——
 * JLabel 一旦拿到 `<html>` 文本就会走富文本视图布局，列宽不足时折行
 * 溢出到相邻行；纯文本则只做尾部省略、任何情况下都不换行。
 * 同时验证计数胶囊挂在搜索框内部而不是工具栏独立位置。
 */
class DebugCallHistoryPanelSearchCellTest : BasePlatformTestCase() {

    private lateinit var panel: DebugCallHistoryPanel

    fun testMatchedCellsStayPlainTextWithHighlightRanges() {
        prepareRecords()

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                panel.setFilterTextForTest("call")
                val table = panel.tableForTest()

                // 行结构：module / day / call:2 / call:1，全部行列都不允许 HTML
                for (row in 0 until table.rowCount) {
                    for (column in 0 until table.columnCount) {
                        val cell = panel.cellForTest(row, column) ?: continue
                        collectLabels(cell).forEach { label ->
                            assertFalse(
                                "row=$row column=$column 单元格文本含 HTML: ${label.text}",
                                label.text?.contains("<html") == true
                            )
                        }
                    }
                }

                // 命中记录的方法列：HistoryCellLabel 纯文本，高亮走自绘区间
                val methodCell = panel.cellForTest(2, DebugCallHistorySearch.COLUMN_METHOD)
                val nameLabel = collectLabels(methodCell).first { it is HistoryCellLabel }
                assertEquals("Api#call2", nameLabel.text)
            }
        } finally {
            disposePanel()
        }
    }

    fun testCountPillLivesInsideSearchField() {
        prepareRecords()

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                assertTrue(panel.countLabelInsideSearchFieldForTest())
                assertEquals("2", panel.countLabelForTest())

                // 文本过滤命中部分记录时，计数切换为「x/y」
                panel.setFilterTextForTest("call2")
                assertEquals("1/2", panel.countLabelForTest())
                assertTrue(panel.countLabelInsideSearchFieldForTest())
            }
        } finally {
            disposePanel()
        }
    }

    /** 单元格可能是容器（方法列），递归收集其中的 JLabel 文本。 */
    private fun collectLabels(component: Component?): List<JLabel> {
        val labels = ArrayList<JLabel>()
        fun visit(current: Component?) {
            when (current) {
                is JLabel -> labels += current
                is Container -> current.components.forEach(::visit)
                else -> Unit
            }
        }
        visit(component)
        return labels
    }

    private fun prepareRecords() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1))
        service.recordPair(record(2))
    }

    private fun disposePanel() {
        ApplicationManager.getApplication().invokeAndWait {
            if (this::panel.isInitialized) {
                Disposer.dispose(panel)
            }
        }
    }

    private fun record(id: Long): DebugCallRecordFactory.Result {
        val payload = DebugCallPayload()
        val record = DebugCallRecord(
            id = id,
            timestampMillis = id,
            moduleName = "module-a",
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
