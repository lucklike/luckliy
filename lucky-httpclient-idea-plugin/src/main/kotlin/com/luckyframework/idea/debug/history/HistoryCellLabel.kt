package com.luckyframework.idea.debug.history

import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JLabel
import javax.swing.SwingConstants

/**
 * 历史列表单元格标签：单行自绘文本与搜索高亮，任何情况下都不换行。
 *
 * JLabel 的文本一旦以 `<html>` 开头就会走富文本视图布局：列宽不足时视图
 * 会把内容折行，第二行溢出到相邻行造成串排。纯文本 JLabel 则只做尾部省略、
 * 永不折行。因此命中片段不再包 HTML span，改由本类按 [setCellText] 传入的
 * 区间自绘高亮底色与次要色，绘制时按当前宽度做尾部省略，行为与纯文本一致。
 */
internal open class HistoryCellLabel : JLabel {

    constructor() : super()

    constructor(text: String) : super(text)

    /** 搜索命中区间（基于当前文本偏移）。 */
    private var matchRanges: List<IntRange> = emptyList()

    /** 次要色区间（耗时列括号里的阶段构成）。 */
    private var secondaryRanges: List<IntRange> = emptyList()

    /** 次要色区间的前景色；由渲染器按选中态传入。 */
    private var secondaryForeground: Color = UIUtil.getLabelDisabledForeground()

    /** 胶囊背景色；非空时在文本外绘制圆角胶囊（时间列使用）。 */
    private var pillBackground: Color? = null

    /** 胶囊在文本四周的内边距，已按 UI 缩放。 */
    private var pillHorizontalPadding = 0
    private var pillVerticalPadding = 0

    /** 设置文本外层的胶囊背景；传 null 取消胶囊绘制。 */
    fun setPill(
        background: Color?,
        horizontalPadding: Int = 0,
        verticalPadding: Int = 0
    ) {
        pillBackground = background
        pillHorizontalPadding = horizontalPadding
        pillVerticalPadding = verticalPadding
    }

    /** 更新单元格文本与绘制区间；区间随文本一起在绘制时校验。 */
    fun setCellText(
        text: String,
        matches: List<IntRange>,
        secondary: List<IntRange> = emptyList(),
        secondaryColor: Color = UIUtil.getLabelDisabledForeground()
    ) {
        matchRanges = matches
        secondaryRanges = secondary
        secondaryForeground = secondaryColor
        if (getText() != text) {
            setText(text)
        }
    }

    override fun paintComponent(g: Graphics) {
        // 背景始终填充：分组行文本为空但底色仍由本组件负责绘制
        if (isOpaque) {
            g.color = background
            g.fillRect(0, 0, width, height)
        }
        val content = getText()
        if (content.isNullOrEmpty()) {
            return
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON
            )
            if (pillBackground != null) {
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
            }
            g2.font = font
            paintSingleLine(g2, content)
        } finally {
            g2.dispose()
        }
    }

    /** 按当前宽度绘制一行文本：优先完整显示命中片段，两端空间不足才省略。 */
    private fun paintSingleLine(g2: Graphics2D, content: String) {
        val insets = insets
        val available = width - insets.left - insets.right
        if (available <= 0) {
            return
        }
        val fm = g2.getFontMetrics(font)
        val window = resolveWindow(content, fm, available)
        val shown = window.text
        // 逐字符样式标记：命中段覆盖次要段，绘制时按连续段切分
        val styles = ByteArray(shown.length)
        fillStyles(styles, window.secondary, STYLE_SECONDARY)
        fillStyles(styles, window.matches, STYLE_MATCH)
        val textWidth = fm.stringWidth(shown)
        val x = when (horizontalAlignment) {
            SwingConstants.RIGHT -> width - insets.right - textWidth
            SwingConstants.CENTER -> insets.left + (available - textWidth) / 2
            else -> insets.left
        }
        pillBackground?.let { color ->
            val pillWidth = textWidth + pillHorizontalPadding * 2
            val pillHeight = fm.height + pillVerticalPadding * 2
            val pillX = x - pillHorizontalPadding
            val pillY = insets.top + (height - insets.top - insets.bottom - pillHeight) / 2
            g2.color = color
            g2.fillRoundRect(pillX, pillY, pillWidth, pillHeight, pillHeight, pillHeight)
        }
        val baseline = insets.top + (height - insets.top - insets.bottom - fm.height) / 2 + fm.ascent
        var cursor = x
        var index = 0
        while (index < shown.length) {
            val style = styles[index]
            var end = index
            while (end < shown.length && styles[end] == style) {
                end++
            }
            val part = shown.substring(index, end)
            val partWidth = fm.stringWidth(part)
            when (style) {
                STYLE_MATCH -> {
                    g2.color = MATCH_BACKGROUND
                    g2.fillRect(cursor, baseline - fm.ascent, partWidth, fm.height)
                    g2.color = MATCH_FOREGROUND
                }

                STYLE_SECONDARY -> g2.color = secondaryForeground

                else -> g2.color = foreground
            }
            g2.drawString(part, cursor, baseline)
            cursor += partWidth
            index = end
        }
    }

    /** 单行单元格窗口：截断后的文本与已换算到该文本坐标的区间。 */
    private class CellWindow(
        val text: String,
        val matches: List<IntRange>,
        val secondary: List<IntRange>
    )

    /**
     * 按当前宽度决定可见窗口：优先完整保留搜索命中片段。
     *
     * 命中片段整体放得下时，以它为中心向两侧扩展上下文，两端空间不够才用
     * 省略号；命中片段本身放不下或没有命中时，退化为纯文本的尾部省略。
     * 这样 Method 列搜索时高亮的方法名不会被尾部省略号截掉。
     */
    private fun resolveWindow(content: String, fm: FontMetrics, available: Int): CellWindow {
        val total = content.length
        if (fm.stringWidth(content) <= available) {
            return CellWindow(content, matchRanges, secondaryRanges)
        }
        val ellW = fm.stringWidth(ELLIPSIS)
        val bounds = matchBounds()
        if (bounds == null ||
            fm.stringWidth(content.substring(bounds.first, bounds.last + 1)) + 2 * ellW > available
        ) {
            return tailEllipsize(content, fm, available)
        }
        var start = bounds.first
        var end = bounds.last + 1
        var used = fm.stringWidth(content.substring(start, end))
        fun ellCost(s: Int, e: Int): Int =
            (if (s > 0) ellW else 0) + (if (e < total) ellW else 0)
        while (true) {
            val leftFits = start > 0 &&
                used + fm.charWidth(content[start - 1]) + ellCost(start - 1, end) <= available
            val rightFits = end < total &&
                used + fm.charWidth(content[end]) + ellCost(start, end + 1) <= available
            if (!leftFits && !rightFits) {
                break
            }
            val goLeft = when {
                leftFits && !rightFits -> true
                !leftFits -> false
                else -> (bounds.first - start) <= (end - (bounds.last + 1))
            }
            if (goLeft) {
                used += fm.charWidth(content[start - 1])
                start--
            } else {
                used += fm.charWidth(content[end])
                end++
            }
        }
        val lead = start > 0
        val trail = end < total
        val shown = (if (lead) ELLIPSIS else "") + content.substring(start, end) +
            (if (trail) ELLIPSIS else "")
        val shift = (if (lead) 1 else 0) - start
        return CellWindow(
            shown,
            remapRanges(matchRanges, start, end, shift),
            remapRanges(secondaryRanges, start, end, shift)
        )
    }

    /** 全部命中区间的并集边界；无命中返回 null。 */
    private fun matchBounds(): IntRange? {
        if (matchRanges.isEmpty()) {
            return null
        }
        return matchRanges.minOf { it.first }..matchRanges.maxOf { it.last }
    }

    /** 无命中或命中放不下时的尾部省略：与纯文本 JLabel 行为一致。 */
    private fun tailEllipsize(content: String, fm: FontMetrics, available: Int): CellWindow {
        var end = content.length
        while (end > 0 && fm.stringWidth(content.substring(0, end) + ELLIPSIS) > available) {
            end--
        }
        return CellWindow(
            content.substring(0, end) + ELLIPSIS,
            matchRanges.mapNotNull { it.clampTo(end) },
            secondaryRanges.mapNotNull { it.clampTo(end) }
        )
    }

    /** 把原坐标区间换算到截断后文本的坐标；完全落在窗口外的丢弃。 */
    private fun remapRanges(
        ranges: List<IntRange>,
        start: Int,
        end: Int,
        shift: Int
    ): List<IntRange> =
        ranges.mapNotNull { range ->
            if (range.last + 1 <= start || range.first >= end) {
                return@mapNotNull null
            }
            val from = (maxOf(range.first, start) + shift).coerceAtLeast(0)
            val to = minOf(range.last + 1, end) + shift
            if (to <= from) null else from until to
        }

    private fun fillStyles(styles: ByteArray, ranges: List<IntRange>, style: Byte) {
        for (range in ranges) {
            val from = range.first.coerceAtLeast(0)
            val to = range.last.coerceAtMost(styles.lastIndex)
            for (i in from..to) {
                styles[i] = style
            }
        }
    }

    /** 截断后的区间：完全落在截断点之后的丢弃，否则收窄到截断点。 */
    private fun IntRange.clampTo(limit: Int): IntRange? {
        if (first >= limit) {
            return null
        }
        return first until (last + 1).coerceAtMost(limit)
    }

    private companion object {
        const val ELLIPSIS = "…"

        const val STYLE_SECONDARY: Byte = 1

        const val STYLE_MATCH: Byte = 2

        /** 搜索命中片段：浅色主题黄底深字，深色主题暗金底亮字。 */
        val MATCH_BACKGROUND = JBColor(Color(0xFFE58A), Color(0x5C4A12))
        val MATCH_FOREGROUND = JBColor(Color(0x1F2328), Color(0xFFE58A))
    }
}
