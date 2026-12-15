package com.luckyframework.idea.debug.entity

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon

/**
 * Result 工具栏的「生成实体类」图标：文档卡片加右下角的强调色加号。
 *
 * 形状按 16 单位网格绘制，再按当前缩放比例换算为像素，HiDPI 下保持清晰。
 */
internal object EntityGenerateIcon : Icon {

    private val PAPER = JBColor(Color(0xF4F6F9), Color(0x3B3E43))
    private val OUTLINE = JBColor(Color(0x6B7A8F), Color(0xA8B4C4))
    private val ACCENT = JBColor(Color(0x2F6FBE), Color(0x6CA8FF))
    private val PLUS = JBColor(Color.WHITE, Color(0x1E1F22))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val unit = iconWidth / 16f
            val originX = x.toFloat()
            val originY = y.toFloat()

            // 文档卡片
            val paper = RoundRectangle2D.Float(
                originX + 1.8f * unit,
                originY + 1.5f * unit,
                10.4f * unit,
                12.8f * unit,
                2.8f * unit,
                2.8f * unit
            )
            g2.color = PAPER
            g2.fill(paper)
            g2.color = OUTLINE
            g2.stroke = BasicStroke(unit * 1.15f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(paper)

            // 卡片上的两行文字示意
            g2.stroke = BasicStroke(unit * 1.05f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(
                Line2D.Float(
                    originX + 4.2f * unit,
                    originY + 5.6f * unit,
                    originX + 9.6f * unit,
                    originY + 5.6f * unit
                )
            )
            g2.draw(
                Line2D.Float(
                    originX + 4.2f * unit,
                    originY + 8.4f * unit,
                    originX + 8.2f * unit,
                    originY + 8.4f * unit
                )
            )

            // 右下角加号圆徽标
            val centerX = originX + 11.6f * unit
            val centerY = originY + 11.8f * unit
            val radius = 4.0f * unit
            g2.color = ACCENT
            g2.fill(Ellipse2D.Float(centerX - radius, centerY - radius, radius * 2f, radius * 2f))
            g2.color = PLUS
            g2.stroke = BasicStroke(unit * 1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val arm = 2.25f * unit
            g2.draw(Line2D.Float(centerX - arm, centerY, centerX + arm, centerY))
            g2.draw(Line2D.Float(centerX, centerY - arm, centerX, centerY + arm))
        } finally {
            g2.dispose()
        }
    }
}
