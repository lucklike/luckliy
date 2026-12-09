package com.luckyframework.idea.debug.ui

import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.SwingUtilities

/**
 * 参数标签胶囊：Label 模式下每个方法参数一枚。
 *
 * 选中态与 Args 胶囊一致（主题选中底色 + 1px 描边）；未选中也使用正常
 * 前景色，不做灰化处理（深色主题下即白色文字）。点击胶囊切换参数页，
 * 点击左侧的模式图标弹出 Simple/Json/Java 模式菜单。
 *
 * 调试页用它切换可编辑的参数页；历史详情页复用同一视觉，但只做只读展示
 * （不传 [onModeIconClick]，模式图标仅表示该参数当时的传参方式）。
 */
internal class ParameterTab(
    private val label: String,
    font: Font,
    private val onSelect: () -> Unit,
    private val onModeIconClick: ((ParameterTab) -> Unit)? = null
) : JComponent() {

    var isSelected: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            repaint()
        }

    /** 当前传参方式的图标；显示在标签文字左侧。 */
    var modeIcon: Icon? = null
        set(value) {
            if (field === value) return
            field = value
            revalidate()
            repaint()
        }

    /** 供测试读取的标签文字。 */
    val text: String get() = label

    private val iconTextGap = JBUI.scale(4)

    init {
        this.font = font
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseReleased(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && contains(e.point)) {
                    val icon = iconBounds()
                    if (onModeIconClick != null && icon != null && icon.contains(e.point)) {
                        onModeIconClick.invoke(this@ParameterTab)
                    } else {
                        // 没有模式菜单的只读场景（历史详情）点击图标同样选中参数
                        onSelect()
                    }
                }
            }
        })
    }

    override fun getPreferredSize(): Dimension {
        val metrics = getFontMetrics(font)
        val insets = JBUI.insets(5, 10, 5, 8)
        val iconWidth = modeIcon?.let { it.iconWidth + iconTextGap } ?: 0
        return Dimension(
            insets.left + iconWidth + metrics.stringWidth(label) + insets.right,
            maxOf(metrics.height, modeIcon?.iconHeight ?: 0) + insets.top + insets.bottom
        )
    }

    /** 模式图标的点击区域；未设置图标时为 null。 */
    private fun iconBounds(): Rectangle? {
        val icon = modeIcon ?: return null
        val x = JBUI.insets(5, 10, 5, 8).left
        return Rectangle(x, (height - icon.iconHeight) / 2, icon.iconWidth, icon.iconHeight)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            val arc = JBUI.scale(SelectedTabStyle.arc).toFloat()
            // 半像素偏移让 1px 描边落在整像素上，圆角边缘不发虚
            val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
            if (isSelected) {
                g2.color = SelectedTabStyle.background
                g2.fill(shape)
                g2.color = SelectedTabStyle.border
                g2.stroke = BasicStroke(1f)
                g2.draw(shape)
            }
            g2.font = font
            g2.color = UIUtil.getLabelForeground()
            val metrics = g2.fontMetrics
            val insets = JBUI.insets(5, 10, 5, 8)
            var x = insets.left
            // 模式图标放在参数名左侧，点击它切换 Simple/Json/Java
            modeIcon?.let { icon ->
                icon.paintIcon(this, g2, x, (height - icon.iconHeight) / 2)
                x += icon.iconWidth + iconTextGap
            }
            g2.drawString(label, x, (height - metrics.height) / 2 + metrics.ascent)
        } finally {
            g2.dispose()
        }
    }
}
