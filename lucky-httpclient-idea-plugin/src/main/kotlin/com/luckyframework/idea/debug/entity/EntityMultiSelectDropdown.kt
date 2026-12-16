package com.luckyframework.idea.debug.entity

import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

/**
 * 外观与下拉框一致的多选组件。
 *
 * 摘要区域把已选项显示为胶囊标签（可带图标）；点击整个控件弹出带复选框的选项面板，
 * 勾选后立即回调并保持弹出面板打开，方便连续多选。空选择显示占位文本并表示不启用
 * 对应功能（如不使用 Lombok 或序列化注解）。选项行可带图标与悬停提示。
 *
 * [trailingComponent] 可为每个选项行末尾追加一个组件（如 Lombok 齿轮按钮），点击它
 * 不会切换该行复选框；每次弹出面板重建行时都会重新调用，因此其状态能反映最新配置。
 */
internal class MultiSelectDropdown<T>(
    availableItems: List<T>,
    initialSelection: Set<T> = emptySet(),
    private val optionText: (T) -> String,
    private val optionIcon: (T) -> Icon? = { null },
    private val optionTooltip: (T) -> String? = { null },
    private val trailingComponent: (T) -> JComponent? = { null },
    private val emptyText: String = "None",
    private val onSelectionChanged: (Set<T>) -> Unit = {}
) : JPanel(BorderLayout(JBUI.scale(4), 0)) {

    private val items: List<T> = availableItems.toList()
    private val selected = LinkedHashSet<T>()

    private val openPopupOnClick = object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) {
            if (isEnabled && SwingUtilities.isLeftMouseButton(e)) {
                showOptionsPopup()
            }
        }
    }

    private val summaryPanel = JPanel(
        WrapLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(2))
    ).apply {
        isOpaque = false
        border = JBUI.Borders.empty(JBUI.scale(3), JBUI.scale(6), JBUI.scale(3), 0)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(openPopupOnClick)
    }

    private val emptyLabel = JBLabel(emptyText).apply {
        isOpaque = false
        foreground = UIUtil.getLabelDisabledForeground()
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(openPopupOnClick)
    }

    private val arrowLabel = JBLabel(AllIcons.General.ArrowDown).apply {
        border = JBUI.Borders.emptyRight(JBUI.scale(6))
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(openPopupOnClick)
    }

    /** 当前已选项，按选项声明顺序排列。 */
    val selectedItems: Set<T>
        get() = items.filter { it in selected }.toCollection(LinkedHashSet())

    /** 当前摘要文本（逗号分隔；未选择时显示 [emptyText]）。 */
    val summaryText: String
        get() = summarize()

    /** 摘要区域展示为胶囊的文案列表（空选择时为空列表）。 */
    val summaryChipTexts: List<String>
        get() = items.filter { it in selected }.map { optionText(it) }

    init {
        items.forEach { item -> if (item in initialSelection) selected.add(item) }
        isOpaque = true
        background = UIUtil.getTextFieldBackground()
        border = JBUI.Borders.customLine(JBColor.border(), 1)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(openPopupOnClick)
        add(summaryPanel, BorderLayout.CENTER)
        add(arrowLabel, BorderLayout.EAST)
        updateSummary()
    }

    /** 以编程方式更新选中项，不触发 [onSelectionChanged]。 */
    fun setSelectedItems(newSelection: Set<T>) {
        selected.clear()
        items.forEach { item -> if (item in newSelection) selected.add(item) }
        updateSummary()
    }

    /** 切换某一项的选中状态并触发 [onSelectionChanged]（与点击选项行一致）。 */
    fun toggleItem(item: T) {
        if (item !in items) {
            return
        }
        setItemSelected(item, item !in selected)
    }

    private fun setItemSelected(item: T, selectedNow: Boolean) {
        if (item !in items) {
            return
        }
        val changed = if (selectedNow) selected.add(item) else selected.remove(item)
        if (!changed) {
            return
        }
        updateSummary()
        onSelectionChanged(selectedItems)
    }

    private fun updateSummary() {
        val text = summarize()
        summaryPanel.removeAll()
        toolTipText = text
        summaryPanel.toolTipText = text
        if (selected.isEmpty()) {
            emptyLabel.toolTipText = text
            emptyLabel.foreground = UIUtil.getLabelDisabledForeground()
            summaryPanel.add(emptyLabel)
        } else {
            items.filter { it in selected }.forEach { item ->
                val chip = ChipLabel(
                    optionText(item),
                    optionIcon(item),
                    optionTooltip(item) ?: optionText(item),
                    onClick = { if (isEnabled) showOptionsPopup() },
                    onRemove = { if (isEnabled) setItemSelected(item, false) }
                )
                summaryPanel.add(chip)
            }
        }
        arrowLabel.toolTipText = text
        summaryPanel.revalidate()
        summaryPanel.repaint()
        revalidate()
        repaint()
    }

    private fun summarize(): String =
        if (selected.isEmpty()) {
            emptyText
        } else {
            items.filter { it in selected }.joinToString(", ") { optionText(it) }
        }

    private fun showOptionsPopup() {
        if (items.isEmpty()) {
            return
        }
        val content = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = true
            background = UIUtil.getPanelBackground()
            border = JBUI.Borders.empty(JBUI.scale(4))
        }
        items.forEach { item ->
            content.add(buildOptionRow(item))
        }
        val contentWidth = content.preferredSize.width.coerceAtLeast(
            maxOf(width, JBUI.scale(220))
        )
        content.preferredSize = Dimension(contentWidth, content.preferredSize.height)
        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(content, null)
            .setResizable(false)
            .setMovable(false)
            .setRequestFocus(true)
            .setCancelOnClickOutside(true)
            .setCancelKeyEnabled(true)
            .setFocusable(true)
            .createPopup()
        popup.showUnderneathOf(this)
    }

    private fun buildOptionRow(item: T): OptionRow {
        val row = OptionRow()
        val checkBox = JBCheckBox().apply {
            isOpaque = false
            isSelected = item in selected
            toolTipText = optionTooltip(item)
            addActionListener {
                setItemSelected(item, isSelected)
            }
        }
        val toggleOnClick = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e)) {
                    checkBox.doClick()
                }
            }
        }
        row.add(checkBox)
        val icon = optionIcon(item)
        if (icon != null) {
            row.add(Box.createHorizontalStrut(JBUI.scale(4)))
            row.add(
                JBLabel(icon).apply {
                    toolTipText = optionTooltip(item)
                    addMouseListener(toggleOnClick)
                }
            )
        }
        row.add(Box.createHorizontalStrut(JBUI.scale(6)))
        row.add(
            JBLabel(optionText(item)).apply {
                toolTipText = optionTooltip(item)
                addMouseListener(toggleOnClick)
            }
        )
        row.add(Box.createHorizontalGlue())
        trailingComponent(item)?.let { trailing ->
            row.add(trailing)
        }
        row.addMouseListener(toggleOnClick)
        installOptionRowHover(row)
        return row
    }

    /** 为整行及其子组件安装悬停监听，鼠标在复选框、图标、文字与空白区域间移动时高亮保持连续。 */
    private fun installOptionRowHover(row: OptionRow) {
        val hoverListener = object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                row.isHovered = true
            }

            override fun mouseExited(e: MouseEvent) {
                val pointInRow = SwingUtilities.convertPoint(e.component, e.point, row)
                if (!row.contains(pointInRow)) {
                    row.isHovered = false
                }
            }
        }
        fun install(component: Component) {
            component.addMouseListener(hoverListener)
            if (component is Container) {
                component.components.forEach { install(it) }
            }
        }
        install(row)
    }

    /** 模拟点击指定胶囊的删除区域，供弹窗测试验证胶囊删除。 */
    internal fun removeChipForTest(index: Int) {
        chipAt(index)?.clickRemoveForTest()
    }

    /** 构造指定选项行，供测试验证悬停效果。 */
    internal fun optionRowForTest(index: Int): JPanel? =
        if (index in items.indices) buildOptionRow(items[index]) else null

    /** 指定选项行当前是否处于悬停高亮状态。 */
    internal fun optionRowHoveredForTest(row: JPanel): Boolean =
        (row as? OptionRow)?.isHovered == true

    /** 指定胶囊是否预留了可点击的删除区域。 */
    internal fun chipHasRemoveAreaForTest(index: Int): Boolean =
        chipAt(index)?.hasRemoveAreaForTest() ?: false

    private fun chipAt(index: Int): ChipLabel? {
        if (index !in 0 until summaryPanel.componentCount) {
            return null
        }
        return summaryPanel.getComponent(index) as? ChipLabel
    }

    internal fun chipComponentForTest(index: Int): Component? =
        if (index in 0 until summaryPanel.componentCount) summaryPanel.getComponent(index) else null

    /** 选项行：鼠标移入时绘制圆角高亮背景，提升可点击区域的可感知性。 */
    private class OptionRow : JPanel() {

        var isHovered: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
                    repaint()
                }
            }

        init {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            isOpaque = false
            border = JBUI.Borders.empty(JBUI.scale(3), JBUI.scale(4))
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        }

        override fun getMaximumSize(): Dimension =
            Dimension(Int.MAX_VALUE, preferredSize.height)

        override fun paintComponent(g: Graphics) {
            if (isHovered && width > 0 && height > 0) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    g2.color = OPTION_HOVER_BACKGROUND
                    val arc = JBUI.scale(6)
                    g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
                } finally {
                    g2.dispose()
                }
            }
            super.paintComponent(g)
        }
    }

    /** 摘要中的圆角胶囊标签：品牌浅色底、细边框、圆角，右侧带删除符号。 */
    private class ChipLabel(
        text: String,
        icon: Icon?,
        tooltip: String,
        private val onClick: () -> Unit,
        private val onRemove: () -> Unit
    ) : JLabel(text, icon, SwingConstants.LEFT) {

        init {
            isOpaque = false
            font = UIUtil.getLabelFont()
            foreground = CHIP_FOREGROUND
            iconTextGap = JBUI.scale(3)
            border = JBUI.Borders.empty(JBUI.scale(2), JBUI.scale(7), JBUI.scale(2), JBUI.scale(4))
            toolTipText = tooltip
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (!isEnabled || !SwingUtilities.isLeftMouseButton(e)) {
                        return
                    }
                    dispatchClick(e.point)
                }
            })
        }

        override fun getPreferredSize(): Dimension {
            val base = super.getPreferredSize()
            return Dimension(base.width + JBUI.scale(CLOSE_SLOT_WIDTH), base.height)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
                // 半像素内缩让 1px 轮廓完整落在组件内，避免顶部/左侧描边被边界裁掉一半
                val shapeWidth = width - 1f
                val shapeHeight = height - 1f
                if (shapeWidth > 0f && shapeHeight > 0f) {
                    val arc = shapeHeight
                    val shape = RoundRectangle2D.Float(0.5f, 0.5f, shapeWidth, shapeHeight, arc, arc)
                    g2.color = CHIP_BACKGROUND
                    g2.fill(shape)
                    g2.color = CHIP_BORDER
                    g2.stroke = BasicStroke(1f)
                    g2.draw(shape)
                }
            } finally {
                g2.dispose()
            }
            super.paintComponent(g)
            paintCloseSymbol(g)
        }

        /** 在胶囊右侧槽位绘制 ×，点击该区域移除当前项。 */
        private fun paintCloseSymbol(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val half = JBUI.scale(3)
                val cx = width - JBUI.scale(CLOSE_SLOT_WIDTH) / 2
                val cy = height / 2
                g2.color = CLOSE_FOREGROUND
                g2.stroke = BasicStroke(1.5f)
                g2.drawLine(cx - half, cy - half, cx + half, cy + half)
                g2.drawLine(cx - half, cy + half, cx + half, cy - half)
            } finally {
                g2.dispose()
            }
        }

        private fun dispatchClick(point: Point) {
            val effectiveWidth = if (width > 0) width else preferredSize.width
            if (isRemoveArea(point, effectiveWidth)) {
                onRemove()
            } else {
                onClick()
            }
        }

        private fun isRemoveArea(point: Point, effectiveWidth: Int): Boolean =
            point.x >= effectiveWidth - JBUI.scale(CLOSE_HIT_WIDTH) && point.x <= effectiveWidth

        internal fun clickRemoveForTest() {
            val size = preferredSize
            val effectiveWidth = if (width > 0) width else size.width
            val effectiveHeight = if (height > 0) height else size.height
            dispatchClick(
                Point(effectiveWidth - JBUI.scale(CLOSE_SLOT_WIDTH) / 2, effectiveHeight / 2)
            )
        }

        internal fun hasRemoveAreaForTest(): Boolean {
            val size = preferredSize
            val effectiveWidth = if (width > 0) width else size.width
            return isRemoveArea(Point(effectiveWidth - 1, size.height / 2), effectiveWidth)
        }

        private companion object {
            const val CLOSE_SLOT_WIDTH = 16
            const val CLOSE_HIT_WIDTH = 18
        }
    }

    /** 支持自动换行的 FlowLayout，保证多选胶囊超出宽度时摘要高度正确；Lombok 属性弹窗的字段候选也复用。 */
    class WrapLayout(
        align: Int,
        hgap: Int,
        vgap: Int
    ) : FlowLayout(align, hgap, vgap) {

        override fun preferredLayoutSize(target: Container): Dimension = layoutSize(target, true)

        override fun minimumLayoutSize(target: Container): Dimension = layoutSize(target, false)

        private fun layoutSize(target: Container, preferred: Boolean): Dimension {
            synchronized(target.treeLock) {
                val insets = target.insets
                val horizontalInsetsAndGap = insets.left + insets.right + hgap * 2
                val targetWidth = target.width
                val maxWidth = if (targetWidth - horizontalInsetsAndGap > 0) {
                    targetWidth - horizontalInsetsAndGap
                } else {
                    Int.MAX_VALUE
                }
                val dim = Dimension(0, 0)
                val rows = ArrayList<Dimension>()
                val row = Rectangle(0, 0, 0, 0)
                for (index in 0 until target.componentCount) {
                    val component = target.getComponent(index)
                    if (!component.isVisible) {
                        continue
                    }
                    val size = if (preferred) component.preferredSize else component.minimumSize
                    if (row.x == 0 || row.x + size.width <= maxWidth) {
                        row.width += size.width + hgap
                        row.height = row.height.coerceAtLeast(size.height)
                        row.x += size.width + hgap
                    } else {
                        rows.add(Dimension(row.width, row.height))
                        row.setBounds(0, 0, size.width + hgap, size.height)
                        row.x = size.width + hgap
                    }
                }
                if (row.x > 0) {
                    rows.add(Dimension(row.width, row.height))
                }
                rows.forEach { r ->
                    dim.width = dim.width.coerceAtLeast(r.width)
                    dim.height += r.height + vgap
                }
                if (rows.isNotEmpty()) {
                    dim.height -= vgap
                }
                dim.width += horizontalInsetsAndGap
                dim.height += insets.top + insets.bottom + vgap * 2
                val scrollPane = SwingUtilities.getAncestorOfClass(JScrollPane::class.java, target)
                if (scrollPane != null && target.isValid) {
                    dim.width -= horizontalInsetsAndGap
                }
                return dim
            }
        }
    }

    private companion object {
        val CHIP_BACKGROUND = JBColor(Color(0xEAF2FE), Color(0x2E4364))
        val CHIP_BORDER = JBColor(Color(0xBBD4FA), Color(0x4A6A96))
        val CHIP_FOREGROUND = JBColor(Color(0x1E3A5F), Color(0xD7E6FA))
        val CLOSE_FOREGROUND = JBColor(Color(0x3D5A80), Color(0xBFD6F5))
        val OPTION_HOVER_BACKGROUND = JBColor(Color(0xE9EBEE), Color(0x3F4248))
    }
}
