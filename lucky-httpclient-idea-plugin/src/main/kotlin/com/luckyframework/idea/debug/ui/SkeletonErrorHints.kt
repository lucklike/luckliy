package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.event.EditorMouseAdapter
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionAdapter
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.ui.JBColor
import com.intellij.util.IconUtil
import com.intellij.util.ui.JBUI
import com.luckyframework.idea.debug.invoke.DebugCodeSkeletonValidator
import java.awt.Color
import java.awt.Cursor
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon

/**
 * Java 骨架校验错误在代码区域的提示。
 *
 * 两处反馈：出错 token 画平台同款红色波浪线（悬停错误条纹可见消息），
 * 所有提示合并为整块 inlay 落在类体第一行（类声明行下方，靠近骨架又不遮挡
 * 顶部 import）：先独占一行展示「图标 + Restore」链接，再跟错误说明；消息超过
 * 固定宽度时按词折行成多行；鼠标移入链接变为手型，点击即执行 [onRestore]，把
 * 改坏的骨架恢复为初始模板（方法体保留）。提示只存在于编辑器视图层，文本修复
 * 后整批移除重建，不往源码里写任何内容。
 */
internal class SkeletonErrorHints(
    val editor: Editor,
    private val onRestore: (() -> Unit)? = null
) {

    private companion object {
        /** 行尾链接文字：点击后恢复初始骨架。 */
        const val RESTORE_TEXT = "Restore"

        /** 消息与还原链接之间的间隔。 */
        const val LINK_GAP = 10

        /** 链接图标与文字之间的间隔。 */
        const val ICON_GAP = 4

        /** 链接图标比工具栏的 16px 图标小一号，与 11pt 行尾文字等高。 */
        val LINK_ICON: Icon by lazy { IconUtil.scale(AllIcons.Actions.Rollback, null, 0.75f) }

        /** 行尾消息折行的最大宽度（逻辑像素）：超出按词换行，不再拖成长单行。 */
        const val MESSAGE_MAX_WIDTH = 420

        /** 与消息红色区分开的链接色，深浅主题下都保持可读。 */
        val LINK_COLOR = JBColor(Color(0x1A73E8), Color(0x6CB6FF))

        /** 提示块内边距（逻辑像素）：背景框包住文字时留出的呼吸空间。 */
        const val PAD_X = 8
        const val PAD_Y = 5

        /** 提示块背景：浅红调，与错误语义一致且不抢红色文字的对比度。 */
        val BG_COLOR = JBColor(Color(0xFCE9E8), Color(0x39211F))

        /** 提示块描边：比背景深一档的红，勾勒边界。 */
        val BORDER_COLOR = JBColor(Color(0xF1B7B2), Color(0x5C3230))

        /** 背景框圆角直径（逻辑像素）：让提示块看起来更柔和。 */
        const val BOX_ARC = 8
    }

    private val highlights = ArrayList<RangeHighlighter>()

    private val inlays = ArrayList<Inlay<*>>()

    /** 每处行尾提示的还原链接位置；点击命中后恢复骨架。 */
    private val restoreLinks = ArrayList<RestoreLink>()

    private val restoreClickListener = object : EditorMouseAdapter() {
        override fun mousePressed(event: EditorMouseEvent) {
            if (onRestore == null || event.mouseEvent.button != MouseEvent.BUTTON1) {
                return
            }
            if (restoreLinks.any { it.contains(event.mouseEvent.point) }) {
                onRestore.invoke()
            }
        }
    }

    /** 鼠标悬停在链接上时的手型光标；进入前的光标在离开时恢复。 */
    private var hoverCursor: Cursor? = null

    private val restoreHoverListener = object : EditorMouseMotionAdapter() {
        override fun mouseMoved(event: EditorMouseEvent) = updateHoverCursor(event.mouseEvent.point)
    }

    private val restoreExitListener = object : EditorMouseAdapter() {
        override fun mouseExited(event: EditorMouseEvent) = restoreHoverCursor()
    }

    /** 最近一次渲染的错误消息；测试用于断言编辑器内提示内容。 */
    private var lastMessages: List<String> = emptyList()

    init {
        if (onRestore != null) {
            editor.addEditorMouseListener(restoreClickListener)
            editor.addEditorMouseMotionListener(restoreHoverListener)
            editor.addEditorMouseListener(restoreExitListener)
        }
    }

    fun messages(): List<String> = lastMessages

    /** 当前画在编辑器里的错误波浪线数量；测试用于确认高亮已落到代码区。 */
    fun highlighterCount(): Int = highlights.size

    /**
     * 重建提示；[issues] 为空或编辑器已销毁时只清理旧提示。
     *
     * 同一行上的多条错误合并为一条行尾文本，避免 inlay 重叠。
     */
    fun refresh(issues: List<DebugCodeSkeletonValidator.Issue>) {
        clear()
        if (editor.isDisposed || issues.isEmpty()) {
            return
        }
        val document = editor.document
        if (document.textLength == 0) {
            return
        }
        val attributes = editor.colorsScheme.getAttributes(CodeInsightColors.ERRORS_ATTRIBUTES)
        val markup = editor.markupModel
        for (issue in issues) {
            val start = issue.startOffset.coerceIn(0, document.textLength)
            val end = issue.endOffset.coerceIn(start, document.textLength)
            if (end > start) {
                val highlighter = markup.addRangeHighlighter(
                    start,
                    end,
                    HighlighterLayer.ERROR,
                    attributes,
                    HighlighterTargetArea.EXACT_RANGE
                )
                highlighter.errorStripeTooltip = issue.message
                highlights.add(highlighter)
            }
        }
        lastMessages = issues.map { it.message }.distinct()
        val showRestore = onRestore != null
        // 所有提示合并成整块，落在类体第一行（类声明行下方）并按类体缩进整体右移；
        // 找不到类声明行时退回文档最顶端。出错 token 的红色波浪线仍标在原位。
        val rendered = ValidationHintInlay.PREFIX + lastMessages.joinToString("；")
        val anchorLine = classBodyAnchorLine(document)
        if (anchorLine >= 0) {
            val offset = document.getLineEndOffset(anchorLine)
            val indent = bodyIndentPx(document, anchorLine)
            val inlay = editor.inlayModel
                .addBlockElement(offset, true, false, 0, HintRenderer(rendered, showRestore, indent))
            if (inlay != null) {
                inlays.add(inlay)
                if (showRestore) {
                    restoreLinks.add(RestoreLink(inlay, indent))
                }
            }
        } else {
            val inlay = editor.inlayModel
                .addBlockElement(0, false, true, 0, HintRenderer(rendered, showRestore, 0))
            if (inlay != null) {
                inlays.add(inlay)
                if (showRestore) {
                    restoreLinks.add(RestoreLink(inlay, 0))
                }
            }
        }
    }

    /**
     * 类声明行行号：首个“trim 后含 class 且以 `{` 结尾”的行；找不到返回 -1。
     */
    private fun classBodyAnchorLine(document: Document): Int {
        for (line in 0 until document.lineCount) {
            val start = document.getLineStartOffset(line)
            val end = document.getLineEndOffset(line)
            val text = document.getText(TextRange(start, end)).trim()
            if (text.contains("class ") && text.endsWith("{")) {
                return line
            }
        }
        return -1
    }

    /**
     * 类体缩进的像素宽度：用编辑器实际布局（代码字体）算出类体首非空行
     * “首个非空白字符”相对行首的 x 偏移，使提示块左缘与 javadoc 起始行那一列精确对齐。
     */
    private fun bodyIndentPx(document: Document, anchorLine: Int): Int {
        var line = anchorLine + 1
        while (line < document.lineCount &&
            document.getText(
                TextRange(
                    document.getLineStartOffset(line),
                    document.getLineEndOffset(line)
                )
            ).isBlank()
        ) {
            line++
        }
        if (line >= document.lineCount) {
            return JBUI.scale(24)
        }
        val lineStart = document.getLineStartOffset(line)
        val text = document.getText(TextRange(lineStart, document.getLineEndOffset(line)))
        var blanks = 0
        while (blanks < text.length && (text[blanks] == ' ' || text[blanks] == '\t')) {
            blanks++
        }
        if (blanks == 0) {
            return 0
        }
        // 行首与首个非空白字符的可视化坐标 x 差即前导空白的真实像素宽（自动计入制表符）
        val startX = editor.visualPositionToXY(editor.offsetToVisualPosition(lineStart)).x
        val codeX = editor.visualPositionToXY(
            editor.offsetToVisualPosition(lineStart + blanks)
        ).x
        return (codeX - startX).coerceAtLeast(0)
    }

    /** 清空本编辑器上的所有骨架提示。 */
    fun clear() {
        for (inlay in inlays) {
            Disposer.dispose(inlay)
        }
        inlays.clear()
        if (!editor.isDisposed) {
            for (highlighter in highlights) {
                editor.markupModel.removeHighlighter(highlighter)
            }
        }
        highlights.clear()
        restoreLinks.clear()
        restoreHoverCursor()
        lastMessages = emptyList()
    }

    /** 模拟点击第一处提示的还原链接；返回是否真实触发了鼠标事件。 */
    fun clickRestoreForTest(): Boolean {
        if (editor.isDisposed) {
            return false
        }
        val point = restoreClickPoint() ?: return false
        val component = editor.contentComponent
        component.dispatchEvent(
            MouseEvent(
                component,
                MouseEvent.MOUSE_PRESSED,
                System.currentTimeMillis(),
                0,
                point.x,
                point.y,
                1,
                false,
                MouseEvent.BUTTON1
            )
        )
        return true
    }

    /** 第一处提示的还原链接中心点（编辑器组件坐标）；测试用于模拟点击。 */
    private fun restoreClickPoint(): Point? {
        val link = restoreLinks.firstOrNull() ?: return null
        val start = link.start() ?: return null
        return Point(start.x + link.width() / 2, start.y + editor.lineHeight / 2)
    }

    /** 链接命中时切换到小手，离开链接后恢复编辑器原本的光标。 */
    private fun updateHoverCursor(point: Point) {
        if (onRestore == null || editor.isDisposed) {
            return
        }
        if (restoreLinks.any { it.contains(point) }) {
            val component = editor.contentComponent
            if (hoverCursor == null) {
                // 编辑器每次移动都会重设自己的光标，进入前先记下它供离开时恢复
                hoverCursor = component.cursor
            }
            if (component.cursor != Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)) {
                component.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            }
        } else {
            restoreHoverCursor()
        }
    }

    private fun restoreHoverCursor() {
        val previous = hoverCursor ?: return
        if (!editor.isDisposed) {
            editor.contentComponent.cursor = previous
        }
        hoverCursor = null
    }

    /**
     * 块内还原链接的几何：取整块 inlay 左上角为起点，只在这段「图标 + Restore」
     * 区域内响应点击与手型光标。
     */
    private inner class RestoreLink(val inlay: Inlay<*>, val indent: Int) {

        /** 链接起点（图标左上角，已计入缩进与背景内边距）；inlay 失效或编辑器销毁时返回 null。 */
        fun start(): Point? {
            val rect = bounds() ?: return null
            return Point(rect.x + indent + JBUI.scale(PAD_X), rect.y + JBUI.scale(PAD_Y))
        }

        private fun bounds(): Rectangle? =
            if (!editor.isDisposed && inlay.isValid) inlay.bounds else null

        /** 链接宽度：图标 + 图标间距 + Restore 文字。 */
        fun width(): Int {
            val metrics = editor.contentComponent.getFontMetrics(ValidationHintInlay.FONT)
            return LINK_ICON.iconWidth + JBUI.scale(ICON_GAP) + metrics.stringWidth(RESTORE_TEXT)
        }

        fun contains(point: Point): Boolean {
            val start = start() ?: return false
            if (point.y < start.y || point.y >= start.y + editor.lineHeight) {
                return false
            }
            return point.x >= start.x && point.x < start.x + width()
        }
    }

    /** 一条行尾提示：首行「图标 + Restore」链接在前，红色消息在后且按宽度折行。 */
    private class HintRenderer(
        private val message: String,
        private val showRestore: Boolean,
        private val indent: Int
    ) : EditorCustomElementRenderer {

        /** 折行后的消息；首次测量时计算，后续绘制复用。 */
        private var lines: List<String> = emptyList()

        private fun ensureWrapped(inlay: Inlay<*>) {
            if (lines.isNotEmpty()) {
                return
            }
            val metrics = inlay.editor.contentComponent.getFontMetrics(ValidationHintInlay.FONT)
            lines = wrapMessage(metrics)
        }

        /** 按空格分词贪心折行；单个超宽 token 再按字符硬切。 */
        private fun wrapMessage(metrics: FontMetrics): List<String> {
            val maxWidth = JBUI.scale(MESSAGE_MAX_WIDTH)
            val wrapped = ArrayList<String>()
            var line = StringBuilder()
            for (word in message.split(' ')) {
                var token = word
                // 单词本身超宽：先冲掉当前行，再按最大可容纳长度硬切
                while (metrics.stringWidth(token) > maxWidth) {
                    if (line.isNotEmpty()) {
                        wrapped.add(line.toString())
                        line = StringBuilder()
                    }
                    var take = token.length
                    while (take > 1 && metrics.stringWidth(token.substring(0, take)) > maxWidth) {
                        take--
                    }
                    wrapped.add(token.substring(0, take))
                    token = token.substring(take)
                }
                val joined = if (line.isEmpty()) token else "$line $token"
                if (line.isNotEmpty() && metrics.stringWidth(joined) > maxWidth) {
                    wrapped.add(line.toString())
                    line = StringBuilder(token)
                } else {
                    line = StringBuilder(joined)
                }
            }
            if (line.isNotEmpty()) {
                wrapped.add(line.toString())
            }
            return wrapped.ifEmpty { listOf(message) }
        }

        /** 首行链接区域宽度；无链接时为 0。 */
        private fun linkWidth(metrics: FontMetrics): Int =
            if (!showRestore) 0 else LINK_ICON.iconWidth + JBUI.scale(ICON_GAP) +
                metrics.stringWidth(RESTORE_TEXT) + JBUI.scale(LINK_GAP)

        override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            ensureWrapped(inlay)
            val metrics = inlay.editor.contentComponent.getFontMetrics(ValidationHintInlay.FONT)
            val textWidth = lines.maxOf { metrics.stringWidth(it) }
            return indent + JBUI.scale(PAD_X) * 2 + linkWidth(metrics) + textWidth
        }

        /** 折成几行就占几行高；Restore 独占首行时额外多一行，再加上下内边距包住背景框。 */
        override fun calcHeightInPixels(inlay: Inlay<*>): Int {
            ensureWrapped(inlay)
            val extra = if (showRestore) 1 else 0
            return (lines.size + extra) * inlay.editor.lineHeight + JBUI.scale(PAD_Y) * 2
        }

        override fun paint(
            inlay: Inlay<*>,
            g: Graphics,
            targetRegion: Rectangle,
            textAttributes: TextAttributes
        ) {
            ensureWrapped(inlay)
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON
                )
                // 圆角背景框需要形状抗锯齿，否则弧边呈锯齿
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                // 先铺一层浅色圆角背景框 + 描边，按缩进整体右移，让整块提示更醒目柔和
                val arc = JBUI.scale(BOX_ARC).toFloat()
                val boxX = targetRegion.x + indent
                val box = RoundRectangle2D.Float(
                    boxX.toFloat(), targetRegion.y.toFloat(),
                    (targetRegion.width - indent - 1).toFloat(), (targetRegion.height - 1).toFloat(),
                    arc, arc
                )
                g2.color = BG_COLOR
                g2.fill(box)
                g2.color = BORDER_COLOR
                g2.draw(box)
                g2.font = ValidationHintInlay.FONT
                val metrics = g2.fontMetrics
                val lineHeight = inlay.editor.lineHeight
                val padX = JBUI.scale(PAD_X)
                val padY = JBUI.scale(PAD_Y)
                val firstBaseline = targetRegion.y + padY +
                    (lineHeight - metrics.height) / 2 + metrics.ascent
                val left = boxX + padX
                // Restore 链接独占首行；消息从第二行起左对齐，不再挤在链接右侧
                var messageBaseline = firstBaseline
                if (showRestore) {
                    val iconY = targetRegion.y + padY + (lineHeight - LINK_ICON.iconHeight) / 2
                    LINK_ICON.paintIcon(null, g2, left, iconY)
                    val textX = left + LINK_ICON.iconWidth + JBUI.scale(ICON_GAP)
                    g2.color = LINK_COLOR
                    g2.drawString(RESTORE_TEXT, textX, firstBaseline)
                    // 下划线表明这是一段可点击的还原链接
                    val underlineY = firstBaseline + JBUI.scale(2)
                    g2.drawLine(textX, underlineY, textX + metrics.stringWidth(RESTORE_TEXT), underlineY)
                    messageBaseline = firstBaseline + lineHeight
                }
                g2.color = ValidationHintInlay.COLOR
                // 消息各行左对齐，逐行往下画
                for ((index, line) in lines.withIndex()) {
                    g2.drawString(line, left, messageBaseline + index * lineHeight)
                }
            } finally {
                g2.dispose()
            }
        }
    }
}
