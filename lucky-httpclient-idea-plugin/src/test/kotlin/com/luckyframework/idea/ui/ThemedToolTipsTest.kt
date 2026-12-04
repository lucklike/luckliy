package com.luckyframework.idea.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.JBColor
import javax.swing.UIManager

/**
 * 亮色主题下的悬停提示框：新 UI 默认把 tooltip 画成深色，
 * 安装后应改为跟随主题的动态色，亮色主题下不再出现黑底提示框。
 */
class ThemedToolTipsTest : BasePlatformTestCase() {

    fun `test tooltip colors follow the ide theme`() {
        val keys = listOf("ToolTip.background", "ToolTip.foreground", "ToolTip.borderColor")
        val before = keys.associateWith { UIManager.get(it) }
        try {
            ThemedToolTips.install()

            val background = UIManager.getColor("ToolTip.background")
            assertTrue("提示框背景应为动态主题色", background is JBColor)
            assertEquals(JBColor.PanelBackground, background)
            assertTrue(
                "提示框前景应为动态主题色",
                UIManager.getColor("ToolTip.foreground") is JBColor
            )
            assertTrue(
                "提示框边框应为动态主题色",
                UIManager.getColor("ToolTip.borderColor") is JBColor
            )
        } finally {
            // 只恢复原有值，避免用 null 条项遮蔽 LaF 的默认值
            before.forEach { (key, value) -> if (value != null) UIManager.put(key, value) }
        }
    }
}
