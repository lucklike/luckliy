package com.luckyframework.idea.debug.history

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.ColorChooser
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent as SwingDocumentEvent

/**
 * 历史记录标记的编辑对话框：输入文案、选择颜色（预设色 / 取色器自定义 /
 * 左右渐变），并实时预览胶囊效果。
 *
 * 颜色选择采用「双色槽 + 单色板」：From / To 两个颜色槽显示当前颜色，
 * 点击槽切换编辑目标，下方色板与取色器始终作用于选中的槽；渐变关闭时
 * To 槽置灰。已有标记时预填内容，并在左下角提供「Remove Tag」。
 */
class DebugCallHistoryTagDialog(
    private val project: Project,
    private val current: DebugCallTag?
) : DialogWrapper(project) {

    private val textField = JBTextField(current?.text.orEmpty()).apply {
        emptyText.text = "Tag text, e.g. regression or needs review"
        columns = 24
    }

    /** 起点色；渐变关闭时它是胶囊的唯一底色。 */
    private var fromColor: String =
        DebugCallTagColors.normalize(current?.color ?: DebugCallTagColors.DEFAULT)

    /** 渐变结束色；渐变关闭时仍保留，重新勾选后可直接复用。 */
    private var toColor: String = DebugCallTagColors.normalize(
        current?.colorEnd ?: defaultGradientEnd(fromColor)
    )

    /** 当前色板/取色器作用的颜色槽；false = From，true = To。 */
    private var editingTo = false

    private val palette = TagColorPalette(fromColor) { hex -> applyColor(hex) }

    private val fromSlot = ColorSlot("From") {
        editingTo = false
        syncEditor()
    }

    private val toSlot = ColorSlot("To") {
        if (gradientCheck.isSelected) {
            editingTo = true
            syncEditor()
        }
    }

    private val gradientCheck = JBCheckBox("Gradient", current?.gradient == true).apply {
        toolTipText = "Blend the tag color from left to right"
        addActionListener {
            // 取消渐变后色板回到起点色编辑，避免继续修改一个不显示的槽
            if (!isSelected) {
                editingTo = false
            }
            syncEditor()
        }
    }

    private val customColorButton = JButton("Custom...").apply {
        isFocusable = false
        addActionListener { chooseCustomColor() }
    }

    /** 实时预览：与列表中的胶囊使用同一绘制组件。 */
    private val preview = DebugTagChip().apply {
        alignmentX = Component.LEFT_ALIGNMENT
    }

    /** 用户点击了「Remove Tag」；调用方据此清除标记而不是保存新内容。 */
    var removeRequested: Boolean = false
        private set

    /** 输入框内容与两端颜色；仅在对话框正常确认时使用。 */
    val resultTag: DebugCallTag
        get() = DebugCallTag(
            text = textField.text.trim(),
            color = fromColor,
            colorEnd = if (gradientCheck.isSelected) toColor else null
        )

    init {
        title = if (current == null) "Add Tag" else "Edit Tag"
        setOKButtonText("Save")
        textField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: SwingDocumentEvent) = syncPreview()
        })
        syncEditor()
        init()
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(4, 0)
        add(
            JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                add(labeled("Tag text"))
                add(Box.createVerticalStrut(JBUI.scale(6)))
                add(
                    textField.apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
                    }
                )
                add(Box.createVerticalStrut(JBUI.scale(14)))
                add(labeled("Color"))
                add(Box.createVerticalStrut(JBUI.scale(6)))
                add(
                    JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
                        isOpaque = false
                        alignmentX = Component.LEFT_ALIGNMENT
                        add(fromSlot)
                        add(toSlot)
                    }
                )
                add(Box.createVerticalStrut(JBUI.scale(8)))
                add(palette.apply { alignmentX = Component.LEFT_ALIGNMENT })
                add(Box.createVerticalStrut(JBUI.scale(8)))
                add(
                    JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
                        isOpaque = false
                        alignmentX = Component.LEFT_ALIGNMENT
                        add(customColorButton)
                        add(gradientCheck)
                    }
                )
                add(Box.createVerticalStrut(JBUI.scale(10)))
                add(labeled("Preview"))
                add(Box.createVerticalStrut(JBUI.scale(4)))
                add(
                    JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
                        isOpaque = false
                        alignmentX = Component.LEFT_ALIGNMENT
                        add(preview)
                    }
                )
            },
            BorderLayout.CENTER
        )
        preferredSize = Dimension(JBUI.scale(400), JBUI.scale(320))
    }

    override fun doValidate(): ValidationInfo? {
        val text = textField.text.trim()
        return when {
            text.isEmpty() -> ValidationInfo("Tag text must not be blank.", textField)
            text.length > MAX_TAG_TEXT_LENGTH -> ValidationInfo(
                "Tag text is too long (max $MAX_TAG_TEXT_LENGTH characters).",
                textField
            )

            else -> null
        }
    }

    override fun createLeftSideActions(): Array<Action> {
        if (current == null) {
            return emptyArray()
        }
        return arrayOf(
            object : AbstractAction("Remove Tag") {
                override fun actionPerformed(event: ActionEvent) {
                    removeRequested = true
                    close(OK_EXIT_CODE)
                }
            }
        )
    }

    /** 测试：切换色板作用的颜色槽（与点击色槽一致；渐变未开启时 To 无效）。 */
    internal fun selectSlotForTest(to: Boolean) {
        if (to && !gradientCheck.isSelected) {
            return
        }
        editingTo = to
        syncEditor()
    }

    /** 测试：模拟勾选/取消渐变。 */
    internal fun setGradientForTest(enabled: Boolean) {
        gradientCheck.isSelected = enabled
        if (!enabled) {
            editingTo = false
        }
        syncEditor()
    }

    /** 测试：模拟点击色板中的颜色（作用于当前槽）。 */
    internal fun selectColorForTest(hex: String) = applyColor(hex)

    private fun labeled(text: String): JBLabel = JBLabel(text).apply {
        alignmentX = Component.LEFT_ALIGNMENT
    }

    /** 同步色槽选中态、色板高亮、取色按钮与预览胶囊。 */
    private fun syncEditor() {
        if (editingTo && !gradientCheck.isSelected) {
            editingTo = false
        }
        val toEnabled = gradientCheck.isSelected
        fromSlot.update(
            DebugCallTagColors.parse(fromColor),
            active = !editingTo,
            enabled = true
        )
        toSlot.update(
            DebugCallTagColors.parse(toColor),
            active = editingTo,
            enabled = toEnabled
        )
        palette.showColor(if (editingTo) toColor else fromColor)
        customColorButton.icon = ColorDotIcon(
            DebugCallTagColors.parse(if (editingTo) toColor else fromColor)
        )
        customColorButton.toolTipText = if (editingTo) {
            "Choose a custom gradient end color"
        } else {
            "Choose a custom tag color"
        }
        syncPreview()
    }

    /** 只刷新预览胶囊；文案输入时不需要重排色槽与色板。 */
    private fun syncPreview() {
        val tag = DebugCallTag(
            text = textField.text.trim().ifEmpty { "tag" },
            color = fromColor,
            colorEnd = if (gradientCheck.isSelected) toColor else null
        )
        preview.update(tag, UIUtil.getLabelFont(), JBUI.scale(240))
        preview.revalidate()
        preview.repaint()
    }

    /** 把颜色应用到当前编辑槽；色板与取色器共用这一入口。 */
    private fun applyColor(hex: String) {
        val normalized = DebugCallTagColors.normalize(hex)
        if (editingTo && gradientCheck.isSelected) {
            toColor = normalized
        } else {
            fromColor = normalized
        }
        syncEditor()
    }

    /** 平台取色器：自定义当前编辑槽的颜色。 */
    private fun chooseCustomColor() {
        val initial = DebugCallTagColors.parse(if (editingTo) toColor else fromColor)
        val chosen = ColorChooser.chooseColor(
            project,
            window,
            "Tag Color",
            initial
        ) ?: return
        applyColor(DebugCallTagColors.hex(chosen))
    }

    /** 未指定过结束色时，默认取色板中起点色的下一个颜色，形成自然渐变。 */
    private fun defaultGradientEnd(fromHex: String): String {
        val start = DebugCallTagColors.parse(fromHex)
        val index = DebugCallTagColors.PALETTE.indexOfFirst {
            it.equals(DebugCallTagColors.hex(start), ignoreCase = true)
        }
        return if (index >= 0) {
            DebugCallTagColors.PALETTE[(index + 1) % DebugCallTagColors.PALETTE.size]
        } else {
            "#7150A8"
        }
    }

    /** 按钮上的小圆点图标，指示当前编辑槽的颜色。 */
    private class ColorDotIcon(private val color: Color) : Icon {

        override fun paintIcon(component: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                g2.color = color
                g2.fillOval(x, y, size, size)
            } finally {
                g2.dispose()
            }
        }

        override fun getIconWidth(): Int = size

        override fun getIconHeight(): Int = size

        private companion object {
            val size: Int = JBUI.scale(12)
        }
    }

    /**
     * From / To 颜色槽：显示当前颜色与十六进制值，点击切换色板/取色器的
     * 编辑目标；渐变关闭时 To 槽置灰且不可点击。
     */
    private class ColorSlot(
        private val title: String,
        private val onClick: () -> Unit
    ) : JComponent() {

        private var fill: Color = Color.GRAY
        private var active = false
        private var slotEnabled = true

        init {
            preferredSize = JBUI.size(150, 30)
            minimumSize = preferredSize
            maximumSize = preferredSize
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(event: MouseEvent) {
                    if (slotEnabled) {
                        onClick()
                    }
                }
            })
        }

        fun update(color: Color, active: Boolean, enabled: Boolean) {
            fill = color
            this.active = active
            slotEnabled = enabled
            toolTipText = if (enabled) {
                "Edit the $title color; the palette below applies to this slot"
            } else {
                "Enable Gradient to edit the end color"
            }
            cursor = Cursor.getPredefinedCursor(
                if (enabled) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR
            )
            repaint()
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                val arc = JBUI.scale(8)
                g2.color = when {
                    !slotEnabled -> JBColor(Color(0xF2F3F5), Color(0x323438))
                    active -> JBColor(Color(0xE8F0FB), Color(0x36485E))
                    else -> JBColor(Color(0xFAFBFC), Color(0x2F3134))
                }
                g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
                g2.color = when {
                    !slotEnabled -> JBColor(Color(0xD8DBDF), Color(0x45484C))
                    active -> JBColor(Color(0x2F6FBE), Color(0x4A88C7))
                    else -> JBColor(Color(0xD0D4D9), Color(0x4A4D51))
                }
                g2.stroke = BasicStroke(if (active) 2f else 1f)
                g2.drawRoundRect(1, 1, width - 3, height - 3, arc, arc)

                val dotSize = JBUI.scale(14)
                val dotX = JBUI.scale(9)
                val dotY = (height - dotSize) / 2
                g2.color = if (slotEnabled) {
                    fill
                } else {
                    JBColor(Color(0xC8CBD0), Color(0x55585C))
                }
                g2.fillOval(dotX, dotY, dotSize, dotSize)

                val font = UIUtil.getLabelFont()
                g2.font = font
                g2.color = if (slotEnabled) {
                    UIUtil.getLabelForeground()
                } else {
                    UIUtil.getLabelDisabledForeground()
                }
                val metrics = g2.fontMetrics
                val textY = (height - metrics.height) / 2 + metrics.ascent
                g2.drawString(title, dotX + dotSize + JBUI.scale(7), textY)

                if (slotEnabled) {
                    g2.font = font.deriveFont((font.size2D - 1f).coerceAtLeast(10f))
                    g2.color = UIUtil.getLabelDisabledForeground()
                    val hexText = DebugCallTagColors.hex(fill)
                    val textWidth = g2.fontMetrics.stringWidth(hexText)
                    g2.drawString(hexText, width - JBUI.scale(9) - textWidth, textY)
                }
            } finally {
                g2.dispose()
            }
        }
    }

    /** 三行可选色块；点击设置当前编辑槽的颜色。 */
    private class TagColorPalette(initialColor: String, private val onSelect: (String) -> Unit) :
        JPanel(
            GridLayout(
                0,
                DebugCallTagColors.COLUMNS,
                JBUI.scale(7),
                JBUI.scale(7)
            )
        ) {

        private val swatches: List<TagColorSwatch>

        init {
            isOpaque = false
            swatches = DebugCallTagColors.PALETTE.map { hex ->
                TagColorSwatch(hex, hex.equals(initialColor, ignoreCase = true))
            }
            swatches.forEach { swatch ->
                swatch.addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(event: MouseEvent) = select(swatch.hex)
                })
                add(swatch)
            }
        }

        /** 高亮当前编辑槽的颜色；自定义色不在色板中时不选中任何色块。 */
        fun showColor(hex: String) {
            swatches.forEach { it.isSelected = it.hex.equals(hex, ignoreCase = true) }
        }

        private fun select(hex: String) {
            showColor(hex)
            onSelect(hex)
        }
    }

    /** 单个圆形色块；选中时在外侧绘制主题前景色描边。 */
    private class TagColorSwatch(val hex: String, isSelected: Boolean) : JComponent() {

        private val fill = DebugCallTagColors.parse(hex)

        var isSelected: Boolean = isSelected
            set(value) {
                field = value
                repaint()
            }

        init {
            preferredSize = JBUI.size(22, 22)
            minimumSize = preferredSize
            maximumSize = preferredSize
            toolTipText = hex
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                // GridLayout 会把色块单元格拉宽，圆形按单元格中心绘制
                val diameter = minOf(width, height)
                val originX = (width - diameter) / 2
                val originY = (height - diameter) / 2
                if (isSelected) {
                    g2.color = JBColor.foreground()
                    g2.stroke = BasicStroke(2f)
                    g2.drawOval(originX + 1, originY + 1, diameter - 3, diameter - 3)
                }
                g2.color = fill
                val inset = if (isSelected) JBUI.scale(5) else JBUI.scale(3)
                val fillDiameter = (diameter - inset * 2).coerceAtLeast(1)
                g2.fillOval(
                    originX + inset,
                    originY + inset,
                    fillDiameter,
                    fillDiameter
                )
            } finally {
                g2.dispose()
            }
        }
    }

    companion object {
        /** 标记文案上限：胶囊只做短分类，过长的内容放不进列表。 */
        const val MAX_TAG_TEXT_LENGTH = 30
    }
}
