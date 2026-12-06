package com.luckyframework.idea.debug.history

import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JLabel
import javax.swing.SwingConstants

/**
 * 历史标记胶囊：圆角底色、可选水平渐变，文字色按底色自动取黑/白。
 *
 * 宽度超出可用空间时用省略号截断，完整文案放在 tooltip 上；列表渲染器
 * 与标记编辑对话框的实时预览共用同一绘制逻辑，保证所见即所得。
 */
internal class DebugTagChip : JLabel() {

    private var startColor: Color = UIUtil.getLabelForeground()
    private var endColor: Color? = null

    init {
        isOpaque = false
        verticalAlignment = SwingConstants.CENTER
    }

    /** 按标记内容更新胶囊；[maxWidth] 为胶囊可占用的最大宽度。 */
    fun update(tag: DebugCallTag, baseFont: Font, maxWidth: Int) {
        val start = DebugCallTagColors.parse(tag.color)
        val end = if (tag.gradient) {
            tag.colorEnd?.takeIf { it.isNotBlank() }?.let(DebugCallTagColors::parse)
        } else {
            null
        }
        startColor = start
        endColor = end
        foreground = DebugCallTagColors.foregroundFor(start, end)
        font = baseFont.deriveFont((baseFont.size2D - 1f).coerceAtLeast(6f))
        border = JBUI.Borders.empty(1, 7, 1, 7)
        toolTipText = tag.text
        text = fit(safeText(tag.text), maxWidth)
        revalidate()
        repaint()
    }

    /** 以 `<html>` 开头的用户文案会被 JLabel 当富文本解析，前置零宽空格规避。 */
    private fun safeText(value: String): String =
        if (value.trimStart().startsWith("<html>", ignoreCase = true)) {
            "\u200B$value"
        } else {
            value
        }

    private fun fit(value: String, maxWidth: Int): String {
        val available = maxWidth - insets.left - insets.right
        if (available <= 0) {
            return ""
        }
        val metrics = getFontMetrics(font)
        if (metrics.stringWidth(value) <= available) {
            return value
        }
        var end = value.length
        while (end > 0 && metrics.stringWidth(value.substring(0, end) + "…") > available) {
            end--
        }
        return value.substring(0, end) + "…"
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON
            )
            val end = endColor
            if (end == null) {
                g2.color = startColor
            } else {
                // 水平渐变：胶囊从左到右平滑过渡
                g2.paint = GradientPaint(
                    0f,
                    0f,
                    startColor,
                    width.coerceAtLeast(1).toFloat(),
                    0f,
                    end
                )
            }
            // 圆角半径取组件高度，得到完整胶囊形状
            val arc = height
            g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }
}
