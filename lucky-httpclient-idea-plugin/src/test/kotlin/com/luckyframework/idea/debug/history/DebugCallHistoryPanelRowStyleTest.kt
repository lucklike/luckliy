package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import javax.swing.ListSelectionModel

/**
 * 历史列表的行样式：
 *
 * - 关闭平台隔行条纹，记录行统一使用表格底色；
 * - 鼠标悬停只高亮记录行，分组标题保持原底色；
 * - 选中行使用选择背景色，允许 Ctrl/⌘ 多选（用于对比）。
 */
class DebugCallHistoryPanelRowStyleTest : BasePlatformTestCase() {

    private lateinit var panel: DebugCallHistoryPanel

    fun testRowsAreNotStripedAndSelectionIsMultiple() {
        prepareRecords()

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                val table = panel.tableForTest()

                assertFalse(table.isStriped)
                assertEquals(
                    ListSelectionModel.MULTIPLE_INTERVAL_SELECTION,
                    table.selectionModel.selectionMode
                )

                // 无修饰键点选另一行时仍只有一行选中
                table.setRowSelectionInterval(2, 2)
                table.setRowSelectionInterval(3, 3)
                assertEquals(1, table.selectedRowCount)

                // Ctrl 追加选区：两行同时选中（多选用于对比）
                table.addRowSelectionInterval(2, 2)
                assertEquals(2, table.selectedRowCount)
            }
        } finally {
            disposePanel()
        }
    }

    fun testRecordRowsUsePlainBackground() {
        prepareRecords()

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                val table = panel.tableForTest()
                val plain = table.background

                // 未悬停、未选中：所有记录行都是表格默认底色
                assertEquals(plain, panel.methodCellForTest(1)!!.background)
                assertEquals(plain, panel.methodCellForTest(2)!!.background)
            }
        } finally {
            disposePanel()
        }
    }

    fun testHoverHighlightsRecordRowOnly() {
        prepareRecords()

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                val table = panel.tableForTest()
                val plain = table.background
                val hover = JBUI.CurrentTheme.Table.Hover.background(true)

                // 行结构：module / day / call:2 / call:1
                panel.hoverRowForTest(3)
                assertEquals(hover, panel.methodCellForTest(1)!!.background)
                assertEquals(plain, panel.methodCellForTest(2)!!.background)

                // 分组标题不参与悬停高亮
                panel.hoverRowForTest(0)
                assertEquals(plain, panel.methodCellForTest(1)!!.background)
            }
        } finally {
            disposePanel()
        }
    }

    fun testSelectedRowUsesSelectionBackground() {
        prepareRecords()

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                val table = panel.tableForTest()

                assertEquals(
                    table.selectionBackground,
                    panel.methodCellForTest(2, isSelected = true)!!.background
                )
            }
        } finally {
            disposePanel()
        }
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

    /** 一次传入工厂产出的 record + payload 两元组。 */
    private fun DebugCallHistoryService.recordPair(result: DebugCallRecordFactory.Result) {
        record(result.record, result.payload)
    }
}
