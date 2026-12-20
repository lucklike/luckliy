package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import java.awt.event.MouseEvent
import javax.swing.JPanel

/**
 * 上下分割条抓手：
 *
 * - 抓手始终贴住分割条中央，水平居中；
 * - 悬停在抓手上时分割线切换为聚焦色，移出后恢复平台 1px 线颜色；
 * - 按住抓手拖动直接调整上下两块区域的比例。
 */
class DividerGripSplitterTest : BasePlatformTestCase() {

    fun testGripSitsAtDividerCenter() {
        ApplicationManager.getApplication().invokeAndWait {
            val splitter = splitter()

            val grip = splitter.gripForTest()

            assertEquals(JBUI.scale(24), grip.width)
            assertEquals(JBUI.scale(16), grip.height)
            // 抓手水平居中，垂直方向与 1px 分割线中心重合
            assertEquals((splitter.width - grip.width) / 2, grip.x)
            assertGripCenteredOnDivider(splitter)
        }
    }

    fun testHoverHighlightsDividerAndRestores() {
        ApplicationManager.getApplication().invokeAndWait {
            val splitter = splitter()
            val grip = splitter.gripForTest()
            val bar = splitter.divider
            val normal = bar.background

            grip.dispatchEvent(mouseEvent(grip, MouseEvent.MOUSE_ENTERED, 0))
            assertNotSame(normal, bar.background)

            grip.dispatchEvent(mouseEvent(grip, MouseEvent.MOUSE_EXITED, 0))
            assertEquals(normal, bar.background)
        }
    }

    fun testDraggingGripUpdatesProportion() {
        ApplicationManager.getApplication().invokeAndWait {
            val splitter = splitter()
            val grip = splitter.gripForTest()
            val before = splitter.proportion
            val pressedY = grip.height / 2

            grip.dispatchEvent(pressedMouseEvent(grip, pressedY))
            grip.dispatchEvent(
                mouseEvent(grip, MouseEvent.MOUSE_DRAGGED, pressedY + SPLITTER_HEIGHT / 10)
            )

            // 向下拖动增大上方区域占比，限制在平台允许的比例范围内
            assertTrue(splitter.proportion > before)
            assertTrue(splitter.proportion <= splitter.maximumProportion)
        }
    }

    fun testSecondComponentCanCollapseCompletely() {
        ApplicationManager.getApplication().invokeAndWait {
            val splitter = splitter()
            val grip = splitter.gripForTest()
            assertTrue(splitter.secondComponent!!.height > 0)

            // 抓着手柄拖到面板底部之外：下方区域应该能完全收起，而不是停在最小高度
            val pressedY = grip.height / 2
            grip.dispatchEvent(pressedMouseEvent(grip, pressedY))
            grip.dispatchEvent(
                mouseEvent(grip, MouseEvent.MOUSE_DRAGGED, pressedY + SPLITTER_HEIGHT)
            )
            splitter.doLayout()

            assertEquals(1f, splitter.proportion, 0.001f)
            assertEquals(0, splitter.secondComponent!!.height)
            // 分隔条贴到面板底部，抓手中线仍必须贴合分界线（超出面板的部分被裁剪）
            assertGripCenteredOnDivider(splitter)
        }
    }

    fun testFirstComponentCanCollapseCompletely() {
        ApplicationManager.getApplication().invokeAndWait {
            val splitter = splitter()
            val grip = splitter.gripForTest()
            assertTrue(splitter.firstComponent!!.height > 0)

            val pressedY = grip.height / 2
            grip.dispatchEvent(pressedMouseEvent(grip, pressedY))
            grip.dispatchEvent(
                mouseEvent(grip, MouseEvent.MOUSE_DRAGGED, pressedY - SPLITTER_HEIGHT)
            )
            splitter.doLayout()

            assertEquals(0f, splitter.proportion, 0.001f)
            assertEquals(0, splitter.firstComponent!!.height)
            assertGripCenteredOnDivider(splitter)
        }
    }

    fun testGripHiddenWhenSecondComponentHidden() {
        ApplicationManager.getApplication().invokeAndWait {
            val splitter = splitter()
            val second = splitter.secondComponent!!
            val grip = splitter.gripForTest()
            assertTrue(grip.isVisible)

            // 下方结果区收起时平台隐藏分割器，抓手也必须隐藏
            second.isVisible = false
            splitter.doLayout()
            assertFalse(splitter.divider.isVisible)
            assertFalse(grip.isVisible)

            // 重新展开后抓手恢复并继续贴合分割线
            second.isVisible = true
            splitter.doLayout()
            assertTrue(splitter.divider.isVisible)
            assertTrue(grip.isVisible)
            assertGripCenteredOnDivider(splitter)
        }
    }

    fun testHorizontalSplitterGripIsRotatedAndCenteredOnDivider() {
        ApplicationManager.getApplication().invokeAndWait {
            val splitter = horizontalSplitter()
            val grip = splitter.gripForTest()
            val bar = splitter.divider

            assertEquals(JBUI.scale(16), grip.width)
            assertEquals(JBUI.scale(24), grip.height)
            // 左右分割时抓手中线贴合竖直分割线，垂直方向居中
            val gripCenter = grip.x * 2 + grip.width
            val barCenter = bar.x * 2 + bar.width
            assertTrue(Math.abs(gripCenter - barCenter) <= 1)
            assertEquals((splitter.height - grip.height) / 2, grip.y)

            // 向右拖动抓手增大左侧区域占比
            val before = splitter.proportion
            val pressedX = grip.width / 2
            val pressedY = grip.height / 2
            grip.dispatchEvent(pressedMouseEventAt(grip, pressedX, pressedY))
            grip.dispatchEvent(
                mouseEventAt(grip, MouseEvent.MOUSE_DRAGGED, pressedX + SPLITTER_WIDTH / 10, pressedY)
            )
            assertTrue(splitter.proportion > before)
            assertTrue(splitter.proportion <= splitter.maximumProportion)
        }
    }

    /** 抓手中线与分界线中心重合，允许半像素的整数取整误差。 */
    private fun assertGripCenteredOnDivider(splitter: DividerGripSplitter) {
        val grip = splitter.gripForTest()
        val bar = splitter.divider
        val gripCenter = grip.y * 2 + grip.height
        val barCenter = bar.y * 2 + bar.height
        assertTrue(
            "抓手中线 $gripCenter 应贴合分界线 $barCenter",
            Math.abs(gripCenter - barCenter) <= 1
        )
    }

    /** 固定尺寸的分割器；上下两块占位面板交出真实布局。 */
    private fun splitter(): DividerGripSplitter = DividerGripSplitter(true, 0.5f).apply {
        firstComponent = JPanel()
        secondComponent = JPanel()
        setSize(SPLITTER_WIDTH, SPLITTER_HEIGHT)
        doLayout()
    }

    /** 固定尺寸的左右分割器。 */
    private fun horizontalSplitter(): DividerGripSplitter = DividerGripSplitter(false, 0.5f).apply {
        firstComponent = JPanel()
        secondComponent = JPanel()
        setSize(SPLITTER_WIDTH, SPLITTER_HEIGHT)
        doLayout()
    }

    private fun mouseEvent(component: java.awt.Component, id: Int, y: Int): MouseEvent =
        MouseEvent(component, id, 0L, 0, component.width / 2, y, 0, false)

    private fun mouseEventAt(component: java.awt.Component, id: Int, x: Int, y: Int): MouseEvent =
        MouseEvent(component, id, 0L, 0, x, y, 0, false)

    private fun pressedMouseEvent(component: java.awt.Component, y: Int): MouseEvent =
        pressedMouseEventAt(component, component.width / 2, y)

    private fun pressedMouseEventAt(component: java.awt.Component, x: Int, y: Int): MouseEvent =
        MouseEvent(
            component,
            MouseEvent.MOUSE_PRESSED,
            0L,
            0,
            x,
            y,
            1,
            false,
            MouseEvent.BUTTON1
        )

    private companion object {
        private const val SPLITTER_WIDTH = 400
        private const val SPLITTER_HEIGHT = 300
    }
}
