package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.Color
import java.awt.Component
import java.awt.Container
import javax.swing.JLabel

/**
 * 历史列表 Method 列的标记渲染：
 *
 * - 胶囊显示在方法名之前；
 * - 未标记的记录只有方法名；
 * - 过长的标记在胶囊内省略，完整文案保留在 tooltip；
 * - 胶囊文字色按底色亮度自动取黑/白。
 */
class DebugCallHistoryPanelTagTest : BasePlatformTestCase() {

    private lateinit var panel: DebugCallHistoryPanel

    fun testTagChipIsRenderedBeforeMethodName() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1))
        service.updateTag(1, DebugCallTag("regression", "#D1453B"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                val labels = visibleLabelTexts(panel.methodCellForTest(1))

                assertEquals(listOf("regression", "Api#call1"), labels)
            }
        } finally {
            disposePanel()
        }
    }

    fun testUntaggedRecordShowsOnlyMethodName() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}

                assertEquals(
                    listOf("Api#call1"),
                    visibleLabelTexts(panel.methodCellForTest(1))
                )
            }
        } finally {
            disposePanel()
        }
    }

    fun testLongTagIsEllipsizedAndTipKeepsFullText() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1))
        val longText = "标".repeat(DebugCallHistoryTagDialog.MAX_TAG_TEXT_LENGTH)
        service.updateTag(1, DebugCallTag(longText, "#2C8A46"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                val cell = panel.methodCellForTest(1)!!
                val labels = visibleLabelTexts(cell)

                assertTrue(labels.first().endsWith("…"))
                // 完整标记文案通过胶囊 tooltip 保留
                val chip = visibleLabels(cell).first()
                assertEquals(longText, chip.toolTipText)
            }
        } finally {
            disposePanel()
        }
    }

    fun testChipForegroundUsesContrastColor() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1))
        service.updateTag(1, DebugCallTag("dark", "#2F6FBE"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                val chip = visibleLabels(panel.methodCellForTest(1)!!).first()

                // 深蓝底自动使用白字
                assertEquals(Color.WHITE, chip.foreground)
            }
        } finally {
            disposePanel()
        }
    }

    fun testGradientChipForegroundUsesBlendedColor() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1))
        service.updateTag(1, DebugCallTag("gradient", "#2F6FBE", "#7150A8"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                val chip = visibleLabels(panel.methodCellForTest(1)!!).first()

                // 深蓝 → 紫的混合色仍是深色底，文字保持白色
                assertEquals(Color.WHITE, chip.foreground)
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

    /** 单元格中可见的 JLabel，按组件树顺序（胶囊在前、方法名在后）。 */
    private fun visibleLabels(component: Component): List<JLabel> {
        val labels = ArrayList<JLabel>()
        fun visit(current: Component) {
            if (!current.isVisible) {
                return
            }
            if (current is JLabel) {
                labels += current
            }
            if (current is Container) {
                current.components.forEach(::visit)
            }
        }
        visit(component)
        return labels
    }

    private fun visibleLabelTexts(component: Component?): List<String> =
        component?.let { visibleLabels(it) }
            .orEmpty()
            .mapNotNull { label -> label.text?.takeIf { it.isNotEmpty() } }

    private fun record(id: Long): DebugCallRecordFactory.Result {
        val payload = DebugCallPayload()
        val record = DebugCallRecord(
            id = id,
            timestampMillis = id,
            moduleName = "demo",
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
