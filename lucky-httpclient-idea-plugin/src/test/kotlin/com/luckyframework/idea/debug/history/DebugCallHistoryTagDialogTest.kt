package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 标记编辑对话框的颜色槽交互：
 *
 * - 默认色板作用于 From；
 * - 勾选渐变后点击 To 槽，色板颜色写入结束色；
 * - 切回 From 不影响 To；取消渐变后结果退回纯色；
 * - 已有渐变标记能完整回显。
 */
class DebugCallHistoryTagDialogTest : BasePlatformTestCase() {

    fun testPaletteEditsSelectedColorSlot() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = DebugCallHistoryTagDialog(project, null)
            try {
                dialog.selectColorForTest("#D1453B")
                assertEquals("#D1453B", dialog.resultTag.color)
                assertNull(dialog.resultTag.colorEnd)

                // 渐变未开启时 To 槽不可编辑，色板仍写 From
                dialog.selectSlotForTest(true)
                dialog.selectColorForTest("#2C8A46")
                assertEquals("#2C8A46", dialog.resultTag.color)

                // 开启渐变后切到 To，色板颜色写入结束色
                dialog.setGradientForTest(true)
                dialog.selectSlotForTest(true)
                dialog.selectColorForTest("#2F6FBE")
                assertEquals("#2C8A46", dialog.resultTag.color)
                assertEquals("#2F6FBE", dialog.resultTag.colorEnd)

                // 切回 From 修改起点，不影响结束色
                dialog.selectSlotForTest(false)
                dialog.selectColorForTest("#A3302B")
                assertEquals("#A3302B", dialog.resultTag.color)
                assertEquals("#2F6FBE", dialog.resultTag.colorEnd)

                // 取消渐变后退回纯色
                dialog.setGradientForTest(false)
                assertNull(dialog.resultTag.colorEnd)
                assertEquals("#A3302B", dialog.resultTag.color)
            } finally {
                dialog.close(0)
            }
        }
    }

    fun testExistingGradientTagIsPrefilled() {
        ApplicationManager.getApplication().invokeAndWait {
            val dialog = DebugCallHistoryTagDialog(
                project,
                DebugCallTag("gradient", "#B3478A", "#6E7681")
            )
            try {
                assertEquals("#B3478A", dialog.resultTag.color)
                assertEquals("#6E7681", dialog.resultTag.colorEnd)
            } finally {
                dialog.close(0)
            }
        }
    }
}
