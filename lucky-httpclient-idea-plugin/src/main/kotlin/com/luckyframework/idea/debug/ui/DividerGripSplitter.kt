package com.luckyframework.idea.debug.ui

import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.SwingUtilities

/**
 * 分割条中央带抓手的分割器，支持上下与左右两种方向。
 *
 * 分割线仍保持平台 [OnePixelSplitter] 的 1px 细线，抓手是叠加在分割条中央的
 * 透明小组件：上下分割时是圆角衬底上的三条短横线，左右分割时旋转为三条短竖线
 * （像一颗悬浮的小按钮）；鼠标悬停时衬底与分割线一起变为聚焦色，窗口尺寸变化后
 * 也能一眼看到两块区域的交界位置；按住抓手可直接沿分割方向拖动。
 */
internal open class DividerGripSplitter(
    private val vertical: Boolean,
    proportion: Float,
    private val showGrip: Boolean = true
) : OnePixelSplitter(vertical, proportion) {

    /** 交界处中央的抓手；加入后始终位于最上层。 */
    private val grip = GripComponent()

    init {
        // 平台默认尊重两块组件的 minimumSize，会把拖动的比例卡在固定高度；
        // 关闭后任意一侧都可以完全收起，抓手留在边界处供拖回
        setHonorComponentsMinimumSize(false)
        // 走 addImpl 绕过 Splitter.add 对子组件的接管逻辑
        if (showGrip) {
            addImpl(grip, null, -1)
        }
    }

    /**
     * 平台完成布局、分割条位置确定后，把抓手贴到分割条中心。
     * 窗口缩放与拖动分割条都会重新布局，抓手位置随之同步。
     */
    override fun doLayout() {
        super.doLayout()
        if (!showGrip) {
            grip.isVisible = false
            return
        }
        val bar = divider
        if (!bar.isVisible) {
            // 下方组件被隐藏时平台隐藏分割条，抓手也必须一并隐藏
            grip.isVisible = false
            return
        }
        grip.isVisible = true
        val size = grip.preferredSize
        // 抓手中线始终对准分界线；某块完全收起时分隔条贴到面板边沿，抓手随之部分超出面板
        if (vertical) {
            grip.setBounds(
                (width - size.width) / 2,
                bar.y + (bar.height - size.height) / 2,
                size.width,
                size.height
            )
        } else {
            grip.setBounds(
                bar.x + (bar.width - size.width) / 2,
                (height - size.height) / 2,
                size.width,
                size.height
            )
        }
    }

    /** 分割线跟随抓手悬停切换颜色；平台 1px 线直接用背景色绘制。 */
    private fun highlightDivider(highlighted: Boolean) {
        val bar = divider
        bar.background = if (highlighted) ACTIVE_COLOR else JBColor.border()
        bar.repaint()
    }

    /** 测试：抓手组件，用于验证位置与交互。 */
    internal fun gripForTest(): JComponent = grip

    /** 抓手：三条短横线，悬停高亮并接管上下拖动。 */
    private inner class GripComponent : JComponent() {

        private var hovered = false

        /** 正在按住抓手拖动；期间鼠标移出抓手也保持高亮。 */
        private var dragging = false

        /** 拖动起点：相对分割器的坐标（上下取 y、左右取 x）与当时的比例，避免抓手跟随移动造成反馈抖动。 */
        private var dragStartCoordinate = 0
        private var dragStartProportion = 0f

        init {
            isOpaque = false
            cursor = Cursor.getPredefinedCursor(
                if (vertical) Cursor.N_RESIZE_CURSOR else Cursor.E_RESIZE_CURSOR
            )
            toolTipText = "Drag to resize"
            val listener = object : MouseAdapter() {
                override fun mouseEntered(event: MouseEvent) = setHovered(true)

                override fun mouseExited(event: MouseEvent) {
                    if (!dragging) {
                        setHovered(false)
                    }
                }

                override fun mousePressed(event: MouseEvent) {
                    dragging = true
                    dragStartCoordinate = relativeCoordinate(event)
                    dragStartProportion = proportion
                }

                override fun mouseDragged(event: MouseEvent) = resizeTo(relativeCoordinate(event))

                override fun mouseReleased(event: MouseEvent) {
                    dragging = false
                    // 拖动可能把抓手带离鼠标位置，释放后按实际位置恢复悬停态
                    setHovered(contains(event.point))
                }
            }
            addMouseListener(listener)
            addMouseMotionListener(listener)
        }

        override fun getPreferredSize(): Dimension =
            if (vertical) {
                Dimension(JBUI.scale(GRIP_WIDTH), JBUI.scale(GRIP_HEIGHT))
            } else {
                Dimension(JBUI.scale(GRIP_HEIGHT), JBUI.scale(GRIP_WIDTH))
            }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                // 圆角衬底：常态比内容背景亮一档，悬停时切换聚焦色，交界位置一眼可见
                val arc = JBUI.scale(GRIP_ARC)
                g2.color = if (hovered) ACTIVE_COLOR else GRIP_BACKGROUND
                g2.fillRoundRect(0, 0, width, height, arc, arc)
                if (!hovered) {
                    // 浅色主题下衬底与内容背景同色系，用边框色描一圈让块的轮廓也清楚
                    g2.color = JBColor.border()
                    g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
                }
                // 三条短线：上下分割为横线，左右分割旋转为竖线；常态用主题主文本色，悬停为纯白
                g2.color = if (hovered) JBColor.WHITE else UIUtil.getLabelForeground()
                val lineWidth = JBUI.scale(GRIP_LINE_WIDTH)
                val lineThickness = JBUI.scale(GRIP_LINE_HEIGHT)
                val gap = JBUI.scale(GRIP_LINE_GAP)
                val lineCount = LINE_COUNT
                if (vertical) {
                    var y = (height - (lineThickness * lineCount + gap * (lineCount - 1))) / 2
                    val x = (width - lineWidth) / 2
                    repeat(lineCount) {
                        g2.fillRect(x, y, lineWidth, lineThickness)
                        y += lineThickness + gap
                    }
                } else {
                    var x = (width - (lineThickness * lineCount + gap * (lineCount - 1))) / 2
                    val y = (height - lineWidth) / 2
                    repeat(lineCount) {
                        g2.fillRect(x, y, lineThickness, lineWidth)
                        x += lineThickness + gap
                    }
                }
            } finally {
                g2.dispose()
            }
        }

        /** 悬停状态变化时重绘抓手，并让分割线同步高亮。 */
        private fun setHovered(value: Boolean) {
            if (hovered == value) {
                return
            }
            hovered = value
            repaint()
            highlightDivider(value)
        }

        /** 鼠标位置换算到分割器坐标系，沿分割方向取坐标；抓手随分割条移动时不再影响增量计算。 */
        private fun relativeCoordinate(event: MouseEvent): Int {
            val point = SwingUtilities.convertPoint(this, event.point, this@DividerGripSplitter)
            return if (vertical) point.y else point.x
        }

        /** 按拖动增量更新比例；限制在平台允许的范围内。 */
        private fun resizeTo(currentCoordinate: Int) {
            val span = if (vertical) {
                (this@DividerGripSplitter.height - dividerWidth).coerceAtLeast(1)
            } else {
                (this@DividerGripSplitter.width - dividerWidth).coerceAtLeast(1)
            }
            val wanted = dragStartProportion + (currentCoordinate - dragStartCoordinate).toFloat() / span
            proportion = wanted.coerceIn(minimumProportion, maximumProportion)
        }
    }

    private companion object {

        /** 抓手的逻辑像素尺寸：容纳 16px 宽三横线的圆角衬底块。 */
        private const val GRIP_WIDTH = 24
        private const val GRIP_HEIGHT = 16
        private const val GRIP_ARC = 6
        private const val GRIP_LINE_WIDTH = 16

        /** 线条粗细与间隔：2px 实线保证低缩放下不发虚。 */
        private const val GRIP_LINE_HEIGHT = 2
        private const val GRIP_LINE_GAP = 2
        private const val LINE_COUNT = 3

        /** 悬停时抓手与分割线使用的聚焦色。 */
        private val ACTIVE_COLOR = JBColor.namedColor("Component.focusColor", JBColor(0x4A88C7, 0x589DF6))

        /** 常态衬底：浅色主题略深于白色内容背景（≈ #DFE1E5），深色主题略亮于深色背景（≈ #43454A）。 */
        private val GRIP_BACKGROUND = JBColor.namedColor("Component.borderColor", JBColor(0xDFE1E5, 0x43454A))
    }
}
