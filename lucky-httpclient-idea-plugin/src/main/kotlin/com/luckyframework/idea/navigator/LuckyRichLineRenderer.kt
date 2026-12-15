package com.luckyframework.idea.navigator

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseEvent

/**
 * 导航树与收藏页共用的行渲染基类。
 *
 * 统一 path 富文本（SpEL 着色、`${...}` 折叠、灰色圆角背景）与行尾注释
 * 预览（定长截断、点击折叠为 `#`）的展示规则，子类只决定每行要追加的
 * 名称、图标和提示文本。折叠与注释折叠状态由持有面板维护，面板重建树后
 * 仍然保持。
 */
internal abstract class LuckyRichLineRenderer : ColoredTreeCellRenderer() {

    /** 当前行渲染出的 path 片段；片段 tag 是它在列表中的下标。 */
    private var pathSegments: List<LuckyPathSegment> = emptyList()

    /** path 实际渲染的文本与样式，用于计算灰色圆角背景的宽度。 */
    private val pathRendered = ArrayList<RenderedPathFragment>()

    /** 当前行的注释；悬停注释片段时展示全文。 */
    private var currentComment: LuckyComment? = null

    /** 已展开的 `${...}` 折叠组；由持有面板维护。 */
    protected abstract val expandedFolds: Set<String>

    /** 已折叠的注释 key；折叠后行尾只显示 `#`。 */
    protected abstract val collapsedComments: Set<String>

    /** 当前搜索词；命中片段用高亮颜色显示，没有搜索的视图返回空串。 */
    protected open val searchText: String get() = ""

    /** 多级搜索的全部搜索条件；默认由 [searchText] 推导，命中任一条件的片段都高亮。 */
    protected open val searchTerms: List<String>
        get() = searchText.takeIf { it.isNotBlank() }?.let(::listOf) ?: emptyList()

    /** 每行渲染前的重置；子类 customizeCellRenderer 开头必须调用。 */
    protected fun resetRichLine() {
        pathSegments = emptyList()
        pathRendered.clear()
        currentComment = null
    }

    /** 追加文本，命中当前搜索词的片段用高亮颜色显示；tag 用于鼠标命中。 */
    protected fun appendHighlighted(
        text: String,
        attributes: SimpleTextAttributes,
        tag: Any? = null
    ) {
        val ranges = LuckySearchHighlight.rangesOf(text, searchTerms)
        if (ranges.isEmpty()) {
            append(text, attributes, tag)
            return
        }
        var cursor = 0
        for (range in ranges) {
            if (range.first > cursor) {
                append(text.substring(cursor, range.first), attributes, tag)
            }
            append(text.substring(range.first, range.last + 1), SEARCH_MATCH_ATTRIBUTES, tag)
            cursor = range.last + 1
        }
        if (cursor < text.length) {
            append(text.substring(cursor), attributes, tag)
        }
    }

    /**
     * 追加 path 富文本：SpEL token 按编辑器同一套颜色着色，
     * `${...}` 默认显示配置值，点击后展开原表达式。
     */
    protected fun appendRichPath(presentation: LuckyPathPresentation) {
        pathSegments = presentation.segments
        val renderedFolds = HashSet<String>()
        for ((index, segment) in presentation.segments.withIndex()) {
            val fold = segment.fold
            if (fold != null && fold.id !in expandedFolds) {
                // 同一折叠组的后续片段不再输出，整段替换为配置值
                if (renderedFolds.add(fold.id)) {
                    val attributes = attributesOf(fold.attributesKey)
                    pathRendered += RenderedPathFragment(fold.text, attributes)
                    appendHighlighted(fold.text, attributes, index)
                }
                continue
            }
            val attributes = attributesOf(segment)
            pathRendered += RenderedPathFragment(segment.text, attributes)
            appendHighlighted(segment.text, attributes, index)
        }
    }

    private fun attributesOf(segment: LuckyPathSegment): SimpleTextAttributes = when {
        segment.grayed -> GRAYED_ATTRIBUTES
        segment.attributesKey == null -> PATH_TEXT_ATTRIBUTES
        else -> attributesOf(segment.attributesKey)
    }

    /**
     * 追加行尾注释：默认展开，直接显示定长预览（超出部分用省略号）；
     * 点击预览折叠后只显示 `#`。预览与 `#` 共用同一个片段 tag，整块都
     * 是点击/悬停热区。
     */
    protected fun appendRichComment(comment: LuckyComment?) {
        if (comment == null) {
            return
        }
        currentComment = comment
        // 分隔空格也带注释 tag：折叠后行内容变短，热区给足容错，避免点到边缘落空
        append("  ", GRAYED_ATTRIBUTES, CommentTag)
        if (comment.key in collapsedComments) {
            append("#", COMMENT_TOGGLE_ATTRIBUTES, CommentTag)
            // `#` 右侧补一个同 tag 空格，折叠标记不会只剩一条细线可点
            append(" ", COMMENT_TOGGLE_ATTRIBUTES, CommentTag)
        } else {
            appendHighlighted(commentPreview(comment.text), COMMENT_ATTRIBUTES, CommentTag)
        }
    }

    /** 注释预览按固定字符数截断，末尾用省略号表示还有内容。 */
    private fun commentPreview(text: String): String =
        if (text.length <= COMMENT_PREVIEW_MAX_CHARS) {
            text
        } else {
            visibleCommentText(text) + "…"
        }

    /**
     * 颜色表里找不到键时回退到键自带的默认属性：其它主题没有为插件
     * 注册 additionalTextAttributes 时，`${...}` 仍需保留下划线约定样式。
     */
    private fun attributesOf(key: TextAttributesKey?): SimpleTextAttributes {
        if (key == null) {
            return REGULAR_ATTRIBUTES
        }
        val attributes = runCatching {
            EditorColorsManager.getInstance().globalScheme.getAttributes(key)
        }.getOrNull()
        val effective = attributes?.takeUnless { it.isEmpty } ?: key.defaultAttributes
        return if (effective == null) {
            REGULAR_ATTRIBUTES
        } else {
            SimpleTextAttributes.fromTextAttributes(effective)
        }
    }

    /** 像素 x 对应的模型片段；非 path 片段（图标、名称、副标题、注释）返回 null。 */
    fun segmentAt(x: Int): LuckyPathSegment? {
        val tag = getFragmentTagAt(x) as? Int ?: return null
        return pathSegments.getOrNull(tag)
    }

    /** 像素 x 是否落在注释开关或注释预览上。 */
    fun isCommentAt(x: Int): Boolean = getFragmentTagAt(x) === CommentTag

    /**
     * path 圆角背景在文本之前绘制；临时关闭 opaque，避免 super 用行背景
     * 覆盖圆角矩形（行背景由 JTree 负责绘制）。
     */
    override fun paintComponent(g: Graphics) {
        paintPathBackground(g)
        val opaque = isOpaque
        isOpaque = false
        try {
            super.paintComponent(g)
        } finally {
            isOpaque = opaque
        }
    }

    private fun paintPathBackground(g: Graphics) {
        val bounds = pathBackgroundBounds() ?: return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = PATH_BACKGROUND
            val arc = JBUI.scale(PATH_BACKGROUND_ARC)
            g2.fillRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, arc, arc)
        } finally {
            g2.dispose()
        }
    }

    /** path 文本在行内的像素范围；没有 path 或尚未布局时返回 null。 */
    private fun pathBackgroundBounds(): Rectangle? {
        if (pathRendered.isEmpty() || width <= 0 || height <= 0) {
            return null
        }
        val start = firstPathPixel() ?: return null
        val metrics = getFontMetrics(font ?: return null)
        val textWidth = pathRendered.sumOf { widthOf(it, metrics) }
        if (textWidth <= 0) {
            return null
        }
        val paddingX = JBUI.scale(PATH_PADDING_X)
        val paddingY = JBUI.scale(PATH_PADDING_Y)
        val blockHeight = (metrics.height + paddingY * 2).coerceAtMost(height)
        if (blockHeight <= 0) {
            return null
        }
        val left = (start - paddingX).coerceAtLeast(0)
        val right = (start + textWidth + paddingX).coerceAtMost(width)
        return if (right <= left) null else Rectangle(left, (height - blockHeight) / 2, right - left, blockHeight)
    }

    /**
     * 首个 path 片段的像素 x。
     *
     * `SimpleColoredComponent` 不公开片段坐标，按 [PATH_SCAN_STEP] 步长采样
     * [getFragmentTagAt] 定位 path 区域，再向左回扫到边界；极小 path 逐像素兜底。
     */
    private fun firstPathPixel(): Int? {
        var x = 0
        while (x < width) {
            if (isPathPixel(x)) {
                var start = x
                while (start > 0 && isPathPixel(start - 1)) {
                    start--
                }
                return start
            }
            x += PATH_SCAN_STEP
        }
        for (pixel in 0 until width) {
            if (isPathPixel(pixel)) {
                return pixel
            }
        }
        return null
    }

    private fun isPathPixel(x: Int): Boolean {
        val tag = getFragmentTagAt(x) as? Int ?: return false
        return tag in pathSegments.indices
    }

    private fun widthOf(fragment: RenderedPathFragment, metrics: FontMetrics): Int {
        val baseFont = font ?: return metrics.stringWidth(fragment.text)
        val style = fragment.attributes.fontStyle
        val styledFont = if (style == baseFont.style) baseFont else baseFont.deriveFont(style)
        return getFontMetrics(styledFont).stringWidth(fragment.text)
    }

    /** 鼠标所在片段的悬停文档；注释片段展示全文，其余无文档时回退整行提示。 */
    override fun getToolTipText(event: MouseEvent): String? {
        if (getFragmentTagAt(event.x) === CommentTag) {
            currentComment?.let { return it.text }
        }
        val tag = getFragmentTagAt(event.x) as? Int
        val documentation = tag?.let { pathSegments.getOrNull(it)?.documentation }
        if (!documentation.isNullOrBlank()) {
            return documentation
        }
        return super.getToolTipText(event)
    }

    private companion object {
        /** 搜索命中片段：浅色主题深橙、深色主题亮橙，树行背景上均清晰可辨。 */
        private val SEARCH_MATCH_ATTRIBUTES = SimpleTextAttributes(
            SimpleTextAttributes.STYLE_BOLD,
            JBColor(Color(0x9E6A03), Color(0xFFAF0A))
        )

        /** path 文本颜色：比方法名更暗，与方法名区分且保持可读性。 */
        private val PATH_TEXT_ATTRIBUTES = SimpleTextAttributes(
            SimpleTextAttributes.STYLE_PLAIN,
            JBColor(Color(0x4B5057), Color(0x9AA4B0))
        )

        /** path 圆角底色：浅色主题淡灰、深色主题略亮的灰。 */
        private val PATH_BACKGROUND = JBColor(Color(0xEBECEF), Color(0x4A4E52))

        private val COMMENT_ATTRIBUTES = SimpleTextAttributes(
            SimpleTextAttributes.STYLE_ITALIC,
            JBColor(Color(0x7A828E), Color(0x9AA4B0))
        )

        /** 注释折叠开关 `#`：加粗灰色，作为行内可点击的提示符。 */
        private val COMMENT_TOGGLE_ATTRIBUTES = SimpleTextAttributes(
            SimpleTextAttributes.STYLE_BOLD,
            JBColor(Color(0x6C707E), Color(0xA8ADB8))
        )

        /** 圆角半径与内边距（逻辑像素，按 DPI 缩放）。 */
        private const val PATH_BACKGROUND_ARC = 6
        private const val PATH_PADDING_X = 4
        private const val PATH_PADDING_Y = 1

        /** 像素采样步长：先粗扫定位 path，再向左回扫边界。 */
        private const val PATH_SCAN_STEP = 4

        private val REGULAR_ATTRIBUTES: SimpleTextAttributes = SimpleTextAttributes.REGULAR_ATTRIBUTES

        private val GRAYED_ATTRIBUTES: SimpleTextAttributes = SimpleTextAttributes.GRAYED_ATTRIBUTES
    }
}

/** 行尾注释预览（组件与方法共用）的最大字符数，超出截断。 */
internal const val COMMENT_PREVIEW_MAX_CHARS = 50

/**
 * 行内实际展示的注释文本（不含省略号）：超出预览上限的尾部不参与展示，
 * 搜索过滤同样只匹配这部分文本，避免命中行内看不到的注释内容。
 */
internal fun visibleCommentText(text: String): String =
    if (text.length <= COMMENT_PREVIEW_MAX_CHARS) {
        text
    } else {
        text.take(COMMENT_PREVIEW_MAX_CHARS).trimEnd()
    }

/** path 实际渲染的一段文本与样式，用于测量圆角背景宽度。 */
private class RenderedPathFragment(val text: String, val attributes: SimpleTextAttributes)

/** 行尾注释片段的 tag：与 path 的下标 tag 区分，用于点击与悬停命中。 */
private object CommentTag
