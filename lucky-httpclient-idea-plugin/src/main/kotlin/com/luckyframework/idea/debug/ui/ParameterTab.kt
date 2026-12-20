package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.SwingUtilities

/**
 * 参数标签胶囊：Label 模式下每个方法参数一枚。
 *
 * 选中态与 Args 胶囊一致（主题选中底色 + 1px 描边），鼠标移入未选中标签时
 * 显示悬停底色；未选中也使用正常前景色，不做灰化处理（深色主题下即白色
 * 文字）。点击胶囊切换参数页，点击左侧的模式图标弹出 Simple/Json/Java 模式菜单。
 *
 * 调试页用它切换可编辑的参数页；历史详情页复用同一视觉，但只做只读展示
 * （不传 [onModeIconClick]，模式图标仅表示该参数当时的传参方式）。
 * 传入 [onClose] 时在标签右侧显示关闭按钮。
 */
internal class ParameterTab(
    private val label: String,
    font: Font,
    private val onSelect: () -> Unit,
    private val onModeIconClick: ((ParameterTab) -> Unit)? = null,
    private val onClose: (() -> Unit)? = null
) : JComponent(), HeaderTabDragTarget {

    /** 拖动排序回调；历史详情页等只读场景不安装，保持原有点击行为。 */
    override var dragHandler: TabDragHandler? = null

    private var draggingVisual = false

    override fun setDraggingVisual(dragging: Boolean) {
        if (draggingVisual == dragging) return
        draggingVisual = dragging
        repaint()
    }

    override fun isDraggingVisualForTest(): Boolean = draggingVisual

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

    private val closeRightInset = JBUI.scale(4)

    private var hovered = false

    private var closeHovered = false

    init {
        this.font = font
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        // 同一个 MouseAdapter 同时注册到 MouseListener 与 MouseMotionListener：
        // 拖动事件（mouseDragged）只派发给 MouseMotionListener
        val interaction = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && closeBounds()?.contains(e.point) != true) {
                    dragHandler?.onTabPressed(this@ParameterTab, e)
                }
            }

            override fun mouseDragged(e: MouseEvent) {
                dragHandler?.onTabDragged(this@ParameterTab, e)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (dragHandler?.onTabReleased(this@ParameterTab, e) == true) {
                    return
                }
                if (SwingUtilities.isLeftMouseButton(e) && contains(e.point)) {
                    val close = closeBounds()
                    if (close != null && close.contains(e.point)) {
                        closeHovered = false
                        onClose?.invoke()
                        return
                    }
                    val icon = iconBounds()
                    if (onModeIconClick != null && icon != null && icon.contains(e.point)) {
                        onModeIconClick.invoke(this@ParameterTab)
                    } else {
                        // 没有模式菜单的只读场景（历史详情）点击图标同样选中参数
                        onSelect()
                    }
                }
            }

            override fun mouseMoved(e: MouseEvent) {
                updateCloseHover(e.point)
            }

            override fun mouseEntered(e: MouseEvent) {
                updateHovered(true)
                updateCloseHover(e.point)
            }

            override fun mouseExited(e: MouseEvent) {
                updateHovered(false)
                updateCloseHover(null)
            }
        }
        addMouseListener(interaction)
        addMouseMotionListener(interaction)
        addComponentListener(object : ComponentAdapter() {
            override fun componentHidden(e: ComponentEvent) {
                clearHoverState()
            }
        })
    }

    /** 清掉悬停态；标签在悬停时被隐藏或重新挂到别的便签栏时避免残留悬停底色。 */
    internal fun clearHoverState() {
        updateHovered(false)
        if (closeHovered) {
            closeHovered = false
            repaint()
        }
    }

    override fun addNotify() {
        super.addNotify()
        clearHoverState()
    }

    override fun removeNotify() {
        clearHoverState()
        super.removeNotify()
    }

    private fun updateHovered(value: Boolean) {
        if (hovered == value) return
        hovered = value
        repaint()
    }

    /** 供测试读取鼠标是否悬停在标签上。 */
    internal fun isHoveredForTest(): Boolean = hovered

    private fun updateCloseHover(point: Point?) {
        val hovered = point != null && closeBounds()?.contains(point) == true
        if (hovered == closeHovered) return
        closeHovered = hovered
        repaint()
    }

    override fun getPreferredSize(): Dimension {
        val metrics = getFontMetrics(font)
        val insets = JBUI.insets(5, 10, 5, 8)
        val iconWidth = modeIcon?.let { it.iconWidth + iconTextGap } ?: 0
        // 有关闭按钮时右侧留窄边距；没有关闭按钮保持原有参数标签尺寸
        val tailWidth = if (onClose != null) {
            iconTextGap + AllIcons.Actions.Close.iconWidth + closeRightInset
        } else {
            insets.right
        }
        val contentHeight = maxOf(
            metrics.height,
            modeIcon?.iconHeight ?: 0,
            if (onClose != null) AllIcons.Actions.Close.iconHeight else 0
        )
        return Dimension(
            insets.left + iconWidth + metrics.stringWidth(label) + tailWidth,
            contentHeight + insets.top + insets.bottom
        )
    }

    /** 模式图标的点击区域；未设置图标时为 null。 */
    private fun iconBounds(): Rectangle? {
        val icon = modeIcon ?: return null
        val x = JBUI.insets(5, 10, 5, 8).left
        return Rectangle(x, (height - icon.iconHeight) / 2, icon.iconWidth, icon.iconHeight)
    }

    /** 右侧关闭按钮的点击区域；未设置 [onClose] 时为 null。 */
    private fun closeBounds(): Rectangle? {
        if (onClose == null) return null
        val icon = AllIcons.Actions.Close
        val x = width - closeRightInset - icon.iconWidth
        return Rectangle(x, (height - icon.iconHeight) / 2, icon.iconWidth, icon.iconHeight)
    }

    /** 供测试定位关闭按钮的点击区域。 */
    internal fun closeButtonBoundsForTest(): Rectangle? = closeBounds()

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            if (draggingVisual) {
                // 便签被“拎起”后，原位置只留半透明占位，悬浮影子在浮层跟随指针
                g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, TAB_DRAG_SOURCE_ALPHA)
            }
            val arc = JBUI.scale(SelectedTabStyle.arc).toFloat()
            // 半像素偏移让 1px 描边落在整像素上，圆角边缘不发虚
            val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
            if (isSelected || hovered || draggingVisual) {
                g2.color = if (isSelected) SelectedTabStyle.background else SelectedTabStyle.hoverBackground
                g2.fill(shape)
            }
            if (isSelected) {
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
            closeBounds()?.let { bounds ->
                val icon = if (closeHovered) AllIcons.Actions.CloseHovered else AllIcons.Actions.Close
                icon.paintIcon(this, g2, bounds.x, bounds.y)
            }
        } finally {
            g2.dispose()
        }
    }
}
