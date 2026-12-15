package com.luckyframework.idea.debug.entity

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon

/**
 * 序列化框架图标：16 单位网格的圆角徽标加框架缩写字母。
 *
 * 平台没有内置 Jackson/Gson/Fastjson 等图标，这里按框架品牌色自绘，
 * HiDPI 下随 [JBUI.scale] 等比缩放，亮/暗主题使用不同明度的底色。
 */
internal object EntityFrameworkIcons {

    private val ICONS: Map<SerializationFramework, Icon> = mapOf(
        SerializationFramework.JACKSON to BadgeIcon(
            JBColor(Color(0x2E7D32), Color(0x66BB6A)),
            "J"
        ),
        SerializationFramework.GSON to BadgeIcon(
            JBColor(Color(0x1565C0), Color(0x64B5F6)),
            "G"
        ),
        SerializationFramework.FASTJSON to BadgeIcon(
            JBColor(Color(0xC62828), Color(0xEF5350)),
            "F"
        ),
        SerializationFramework.FASTJSON2 to BadgeIcon(
            JBColor(Color(0xAD1457), Color(0xF06292)),
            "F2"
        ),
        SerializationFramework.JACKSON_XML to BadgeIcon(
            JBColor(Color(0x5D4037), Color(0xBCAAA4)),
            "X"
        ),
        SerializationFramework.XSTREAM to BadgeIcon(
            JBColor(Color(0x6A1B9A), Color(0xBA68C8)),
            "XS"
        ),
        SerializationFramework.JAXB to BadgeIcon(
            JBColor(Color(0xEF6C00), Color(0xFFB74D)),
            "JB"
        )
    )

    /** 取得指定序列化框架的图标。 */
    fun iconFor(framework: SerializationFramework): Icon = ICONS.getValue(framework)

    private class BadgeIcon(
        private val background: JBColor,
        private val label: String
    ) : Icon {

        override fun getIconWidth(): Int = JBUI.scale(16)

        override fun getIconHeight(): Int = JBUI.scale(16)

        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
                val unit = iconWidth / 16f
                val originX = x.toFloat()
                val originY = y.toFloat()

                g2.color = background
                g2.fill(
                    RoundRectangle2D.Float(
                        originX + 0.8f * unit,
                        originY + 0.8f * unit,
                        14.4f * unit,
                        14.4f * unit,
                        4.2f * unit,
                        4.2f * unit
                    )
                )

                val fontSize = (if (label.length > 1) 6.6f else 9.4f) * unit
                g2.font = Font(Font.SANS_SERIF, Font.BOLD, 1).deriveFont(fontSize)
                g2.color = Color.WHITE
                val metrics = g2.fontMetrics
                val textWidth = metrics.stringWidth(label)
                val textHeight = metrics.ascent - metrics.descent
                val textX = originX + 8f * unit - textWidth / 2f
                val textY = originY + 8f * unit + textHeight / 2f - 0.2f * unit
                g2.drawString(label, textX, textY)
            } finally {
                g2.dispose()
            }
        }
    }
}
