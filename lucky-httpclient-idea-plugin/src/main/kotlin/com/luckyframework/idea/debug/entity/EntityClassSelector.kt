package com.luckyframework.idea.debug.entity

import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer

/** 类选择下拉框的选项；[isRoot] 标识主类，[isWrapper] 标识泛型包装类，其余为衍生类。 */
internal data class EntityClassChoice(
    val id: Int,
    val name: String,
    val isRoot: Boolean,
    val isWrapper: Boolean = false
) {
    override fun toString(): String = name
}

/** 类在 UI 中的类型标签文案。 */
internal fun entityClassKindLabel(isRoot: Boolean, isWrapper: Boolean = false): String = when {
    isWrapper -> "Wrapper"
    isRoot -> "Main"
    else -> "Derived"
}

/**
 * 类选择下拉渲染：胶囊标签区分主类、泛型包装类与衍生类，后跟类图标与类名。
 *
 * 折叠显示（index < 0）沿用下拉框背景；弹出列表行按选中状态使用列表前景/背景色。
 */
internal class EntityClassChoiceRenderer(
    private val combo: ComboBox<EntityClassChoice>
) : ListCellRenderer<EntityClassChoice> {

    override fun getListCellRendererComponent(
        list: JList<out EntityClassChoice>?,
        value: EntityClassChoice?,
        index: Int,
        selected: Boolean,
        cellHasFocus: Boolean
    ): Component {
        val choice = value ?: return JBLabel()
        val inPopup = index >= 0
        val rowBackground = when {
            !inPopup -> combo.background ?: JBColor.PanelBackground
            selected && list != null -> list.selectionBackground
            list != null -> list.background
            else -> JBColor.PanelBackground
        }
        val rowForeground = when {
            !inPopup -> if (combo.isEnabled) {
                UIUtil.getLabelForeground()
            } else {
                UIUtil.getLabelDisabledForeground()
            }
            selected && list != null -> list.selectionForeground
            list != null -> list.foreground
            else -> UIUtil.getLabelForeground()
        }
        val tooltip = classChoiceTooltip(choice)
        val row = JPanel(BorderLayout(JBUI.scale(5), 0)).apply {
            isOpaque = true
            background = rowBackground
            border = if (inPopup) {
                JBUI.Borders.empty(3, 6, 3, 6)
            } else {
                JBUI.Borders.empty(0, 2, 0, 2)
            }
            toolTipText = tooltip
        }
        val leading = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            isOpaque = false
            add(
                ClassKindPill(choice.isRoot, choice.isWrapper).apply {
                    toolTipText = tooltip
                }
            )
            add(Box.createHorizontalStrut(JBUI.scale(5)))
            add(
                JBLabel(AllIcons.Nodes.Class).apply {
                    isOpaque = false
                    toolTipText = tooltip
                }
            )
        }
        row.add(leading, BorderLayout.WEST)
        row.add(
            JBLabel(choice.name).apply {
                isOpaque = false
                font = UIUtil.getLabelFont()
                foreground = rowForeground
                toolTipText = tooltip
            },
            BorderLayout.CENTER
        )
        return row
    }

    private fun classChoiceTooltip(choice: EntityClassChoice): String =
        "${entityClassKindLabel(choice.isRoot, choice.isWrapper)} class: ${choice.name}"
}

/** 类选择项前的圆角胶囊标签，底色随主类/泛型包装类/衍生类区分。 */
private class ClassKindPill(isRoot: Boolean, isWrapper: Boolean) : JLabel(
    entityClassKindLabel(isRoot, isWrapper)
) {

    private val palette = when {
        isWrapper -> WRAPPER_PALETTE
        isRoot -> MAIN_PALETTE
        else -> DERIVED_PALETTE
    }

    init {
        isOpaque = false
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D - 1f)
        foreground = palette.foreground
        border = JBUI.Borders.empty(JBUI.scale(1), JBUI.scale(6), JBUI.scale(1), JBUI.scale(6))
    }

    override fun getPreferredSize(): Dimension {
        val base = super.getPreferredSize()
        return Dimension(base.width, maxOf(base.height, JBUI.scale(16)))
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val width = width - 1
            val height = height - 1
            if (width > 0 && height > 0) {
                val arc = height
                g2.color = palette.background
                g2.fillRoundRect(0, 0, width, height, arc, arc)
                g2.color = palette.border
                g2.drawRoundRect(0, 0, width, height, arc, arc)
            }
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }

    private data class PillPalette(
        val background: JBColor,
        val border: JBColor,
        val foreground: JBColor
    )

    private companion object {
        val MAIN_PALETTE = PillPalette(
            background = JBColor(Color(0xE8F1FF), Color(0x2D4668)),
            border = JBColor(Color(0xB7CEF3), Color(0x4B6890)),
            foreground = JBColor(Color(0x1D4E89), Color(0xC9DDFF))
        )
        val DERIVED_PALETTE = PillPalette(
            background = JBColor(Color(0xF1EAFB), Color(0x46345E)),
            border = JBColor(Color(0xD5BDEE), Color(0x6D5587)),
            foreground = JBColor(Color(0x5B2E91), Color(0xE3D1FA))
        )
        val WRAPPER_PALETTE = PillPalette(
            background = JBColor(Color(0xE6F5EC), Color(0x274A38)),
            border = JBColor(Color(0xB4DFC8), Color(0x43765C)),
            foreground = JBColor(Color(0x1C6843), Color(0xB8E6CC))
        )
    }
}

/** 代码预览中选中类声明前的 gutter 图标标记。 */
internal class EntityClassDeclarationGutterRenderer(
    private val isRoot: Boolean,
    private val isWrapper: Boolean,
    private val className: String
) : GutterIconRenderer() {

    override fun getIcon(): Icon = AllIcons.Nodes.Class

    override fun getTooltipText(): String =
        "${entityClassKindLabel(isRoot, isWrapper)} class: $className"

    override fun getAccessibleName(): String = tooltipText ?: className

    override fun getAlignment(): Alignment = Alignment.RIGHT

    override fun equals(other: Any?): Boolean =
        other is EntityClassDeclarationGutterRenderer &&
            other.isRoot == isRoot &&
            other.isWrapper == isWrapper &&
            other.className == className

    override fun hashCode(): Int = 31 * (31 * isRoot.hashCode() + isWrapper.hashCode()) + className.hashCode()
}
