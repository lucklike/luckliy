package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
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
import com.intellij.ui.JBColor
import com.intellij.util.IconUtil
import com.intellij.util.ui.JBUI
import com.luckyframework.idea.debug.invoke.DebugCodeSkeletonValidator
import java.awt.Color
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseEvent
import javax.swing.Icon

/**
 * Java 骨架校验错误在代码区域的提示。
 *
 * 两处反馈：出错 token 画平台同款红色波浪线（悬停错误条纹可见消息），
 * 出错行行尾先展示「图标 + Restore」链接，再跟错误说明；鼠标移入链接
 * 变为手型，点击即执行 [onRestore]，把改坏的骨架恢复为初始模板（方法体
 * 保留）。提示只存在于编辑器视图层，文本修复后整批移除重建，不往源码里
 * 写任何内容。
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

        /** 与消息红色区分开的链接色，深浅主题下都保持可读。 */
        val LINK_COLOR = JBColor(Color(0x1A73E8), Color(0x6CB6FF))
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
        val byLineEnd = LinkedHashMap<Int, MutableList<String>>()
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
            val lineEnd = document.getLineEndOffset(document.getLineNumber(start))
            byLineEnd.getOrPut(lineEnd) { ArrayList() }.add(issue.message)
        }
        lastMessages = issues.map { it.message }.distinct()
        val showRestore = onRestore != null
        for ((offset, messages) in byLineEnd) {
            val rendered = ValidationHintInlay.PREFIX + messages.distinct().joinToString("；")
            val inlay = editor.inlayModel
                .addAfterLineEndElement(offset, true, HintRenderer(rendered, showRestore))
            if (inlay != null) {
                inlays.add(inlay)
            }
            if (showRestore) {
                restoreLinks.add(RestoreLink(offset))
            }
        }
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
     * 行尾还原链接的几何：从行末文字起点开始的「图标 + Restore」区域，
     * 只在这段矩形内响应点击与手型光标。
     */
    private inner class RestoreLink(val offset: Int) {

        /** 链接起点（图标左上角）；编辑器已销毁时返回 null。 */
        fun start(): Point? {
            if (editor.isDisposed) {
                return null
            }
            val document = editor.document
            val position = editor.offsetToVisualPosition(offset.coerceIn(0, document.textLength))
            return editor.visualPositionToXY(position)
        }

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

    /** 一条行尾提示：「图标 + Restore」链接在前，红色消息在后。 */
    private class HintRenderer(
        private val message: String,
        private val showRestore: Boolean
    ) : EditorCustomElementRenderer {

        override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            val metrics = inlay.editor.contentComponent.getFontMetrics(ValidationHintInlay.FONT)
            val messageWidth = metrics.stringWidth(message)
            if (!showRestore) {
                return messageWidth
            }
            return LINK_ICON.iconWidth + JBUI.scale(ICON_GAP) + metrics.stringWidth(RESTORE_TEXT) +
                JBUI.scale(LINK_GAP) + messageWidth
        }

        override fun paint(
            inlay: Inlay<*>,
            g: Graphics,
            targetRegion: Rectangle,
            textAttributes: TextAttributes
        ) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON
                )
                g2.font = ValidationHintInlay.FONT
                val metrics = g2.fontMetrics
                val baseline = targetRegion.y +
                    (targetRegion.height - metrics.height) / 2 + metrics.ascent
                var x = targetRegion.x
                if (showRestore) {
                    val iconY = targetRegion.y + (targetRegion.height - LINK_ICON.iconHeight) / 2
                    LINK_ICON.paintIcon(null, g2, x, iconY)
                    x += LINK_ICON.iconWidth + JBUI.scale(ICON_GAP)
                    g2.color = LINK_COLOR
                    g2.drawString(RESTORE_TEXT, x, baseline)
                    // 下划线表明这是一段可点击的还原链接
                    val underlineY = baseline + JBUI.scale(2)
                    g2.drawLine(x, underlineY, x + metrics.stringWidth(RESTORE_TEXT), underlineY)
                    x += metrics.stringWidth(RESTORE_TEXT) + JBUI.scale(LINK_GAP)
                }
                g2.color = ValidationHintInlay.COLOR
                g2.drawString(message, x, baseline)
            } finally {
                g2.dispose()
            }
        }
    }
}
