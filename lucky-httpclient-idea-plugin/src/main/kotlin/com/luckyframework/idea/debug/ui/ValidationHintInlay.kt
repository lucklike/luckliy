package com.luckyframework.idea.debug.ui

import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.RenderingHints

/**
 * 编辑器内校验提示的统一样式：行尾红色文本，不参与文档内容。
 *
 * JSON 参数校验与 Java 骨架校验共用同一套颜色/字体，深浅主题下
 * 与 Result 失败态保持同一种红。
 */
internal object ValidationHintInlay {

    /** 行尾与代码文本之间留出的间隔，不带括号或图标。 */
    const val PREFIX = "  "

    /** 与 Result 失败态同一组红色，深浅主题下都保持可读。 */
    val COLOR = JBColor(Color(0xC0392B), Color(0xF28B82))

    /** UI 字体带中文回退，不能直接用 SansSerif。 */
    val FONT: Font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, 11f)

    fun renderer(text: String): EditorCustomElementRenderer = Renderer(text)

    /** 行尾渲染，不参与文档内容。 */
    private class Renderer(private val text: String) : EditorCustomElementRenderer {

        override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            val metrics = inlay.editor.contentComponent.getFontMetrics(FONT)
            return metrics.stringWidth(text)
        }

        override fun paint(
            inlay: Inlay<*>,
            g: Graphics,
            targetRegion: Rectangle,
            textAttributes: TextAttributes
        ) {
            val g2 = g.create() as java.awt.Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON
                )
                g2.font = FONT
                g2.color = COLOR
                val metrics = g2.fontMetrics
                val baseline = targetRegion.y +
                    (targetRegion.height - metrics.height) / 2 + metrics.ascent
                g2.drawString(text, targetRegion.x, baseline)
            } finally {
                g2.dispose()
            }
        }
    }
}
