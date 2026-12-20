package com.luckyframework.idea.navigator

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.tabs.TabInfo
import javax.swing.JPanel

/**
 * 调试页方法标签的拖动排序。
 *
 * 标签栏使用平台 JBTabs，拖动能力由平台开关控制；用户拖动后的顺序
 * 需要同步到调试页列表与会话存储，重启后仍保持调整后的顺序。
 */
class DebugPageTabsTest : BasePlatformTestCase() {

    fun testDebugPageTabsEnableDragReordering() {
        val tabs = ResultStyleTabs(project, testRootDisposable)
        assertTrue("调试页标签应允许拖动改变顺序", tabs.isTabDraggingEnabled)
    }

    fun testOrderFollowsTabBarAndSkipsNonDebugTabs() {
        val first = TabInfo(JPanel())
        val second = TabInfo(JPanel())
        val third = TabInfo(JPanel())
        val logInfo = TabInfo(JPanel())
        val debugTabs = listOf("first", "second", "third")

        val ordered = orderDebugTabsByInfos(debugTabs, listOf(third, logInfo, first, second)) { title ->
            when (title) {
                "first" -> first
                "second" -> second
                "third" -> third
                else -> null
            }
        }

        assertEquals(listOf("third", "first", "second"), ordered)
    }

    fun testMismatchedTabCountKeepsOriginalOrder() {
        val info = TabInfo(JPanel())
        val ordered = orderDebugTabsByInfos(listOf("a", "b"), listOf(info)) { title ->
            if (title == "a") info else null
        }
        assertNull("标签数量不一致时应放弃重排，避免丢页", ordered)
    }
}
