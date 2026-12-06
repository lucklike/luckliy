package com.luckyframework.idea.debug.ui

import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonProperty
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.invoke.DebugJsonDocumentation
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.font.GlyphVector
import javax.swing.Icon

/** 行尾注释的文本样式；inlay 只负责展示，不写回正文。 */
internal enum class FieldCommentStyle(val prefix: String, val suffix: String) {
    JSON("// ", ""),
    XML("<!-- ", " -->"),
    YAML("# ", ""),
    PROPERTIES("# ", "")
}

/**
 * 结果字段注释：结构化正文行尾的只读说明。
 *
 * 注释不写进结果文本（正文保持原始格式），而是按字段路径匹配字段文档，
 * 用行尾 inlay 绘制对应格式的注释（JSON `//`、XML `<!-- -->`、
 * YAML/Properties `#`）；开关关闭或文本变化时整体重建，避免过期注释
 * 停留在编辑器中。
 */
internal object JsonFieldComments {

    /** 工具栏图标 `[#]`：颜色与平台图标一致，选中背景交给 ActionButton 绘制。 */
    fun icon(): Icon = CommentToggleIcon

    /**
     * 按当前开关重建行尾注释。
     *
     * [comments] 为字段路径 → 说明，[style] 决定展示成哪种格式的注释。
     * 每次先移除旧 inlay，再按最新文本与折叠重建。
     */
    fun refresh(
        editor: Editor,
        comments: Map<String, String>,
        show: Boolean,
        style: FieldCommentStyle = FieldCommentStyle.JSON
    ) {
        if (editor.isDisposed) {
            return
        }
        if (!show && editor.getUserData(COMMENTS_INSTALLED) != true) {
            // 关闭且从未装过注释：每次击键都不必扫描 inlay
            return
        }
        val model = editor.inlayModel
        removeAll(model, editor)
        editor.putUserData(COMMENTS_INSTALLED, null)
        if (!show || comments.isEmpty()) {
            return
        }
        val document = editor.document
        if (document.textLength == 0) {
            return
        }
        val entries = when (style) {
            FieldCommentStyle.JSON -> jsonEntries(editor, comments)
            FieldCommentStyle.XML -> xmlEntries(editor, comments)
            FieldCommentStyle.YAML -> yamlEntries(document, comments)
            FieldCommentStyle.PROPERTIES -> propertiesEntries(document, comments)
        }
        if (entries.isEmpty()) {
            return
        }
        val font = commentFont(editor)
        val color = commentColor(editor)
        for ((offset, text) in entries) {
            model.addAfterLineEndElement(offset, true, CommentRenderer(text, font, color, style))
        }
        editor.putUserData(COMMENTS_INSTALLED, true)
    }

    /** JSON 属性路径 → 行尾偏移；路径规则与 [DebugJsonDocumentation] 一致。 */
    private fun jsonEntries(
        editor: Editor,
        comments: Map<String, String>
    ): List<Pair<Int, String>> {
        val document = editor.document
        val psiManager = psiManagerOf(editor) ?: return emptyList()
        return ApplicationManager.getApplication().runReadAction(
            Computable<List<Pair<Int, String>>> {
                val psiFile = psiManager.getPsiFile(document) as? JsonFile
                    ?: return@Computable emptyList()
                // 同一行有多个属性时（单行 JSON）只保留首条，避免注释堆叠
                val lineEnds = HashSet<Int>()
                PsiTreeUtil.collectElementsOfType(psiFile, JsonProperty::class.java)
                    .sortedBy { it.textOffset }
                    .mapNotNull { property ->
                        val text = lookupComment(comments, DebugJsonDocumentation.pathOf(property))
                            ?: return@mapNotNull null
                        val lineEnd = document.getLineEndOffset(
                            document.getLineNumber(property.textOffset)
                        )
                        if (lineEnds.add(lineEnd)) lineEnd to text else null
                    }
            }
        )
    }

    /**
     * XML 元素路径 → 行尾偏移。
     *
     * 忽略根元素（调试转换结果的根固定是 `result`），子元素路径用 `.` 连接；
     * 同一行有多个元素时只保留首条注释。
     */
    private fun xmlEntries(
        editor: Editor,
        comments: Map<String, String>
    ): List<Pair<Int, String>> {
        val document = editor.document
        val psiManager = psiManagerOf(editor) ?: return emptyList()
        return ApplicationManager.getApplication().runReadAction(
            Computable<List<Pair<Int, String>>> {
                val psiFile = psiManager.getPsiFile(document) as? XmlFile
                    ?: return@Computable emptyList()
                val root = psiFile.rootTag ?: return@Computable emptyList()
                val entries = ArrayList<Pair<Int, String>>()
                val lineEnds = HashSet<Int>()
                fun visit(tag: XmlTag, parents: List<String>) {
                    val path = (parents + tag.name).joinToString(".")
                    lookupComment(comments, path)?.let { text ->
                        val lineEnd = document.getLineEndOffset(document.getLineNumber(tag.textOffset))
                        if (lineEnds.add(lineEnd)) {
                            // XML 注释不能包含 "--"，展示时拆开，避免误导
                            entries += lineEnd to text.replace("--", "- -")
                        }
                    }
                    val next = parents + tag.name
                    tag.subTags.forEach { child -> visit(child, next) }
                }
                root.subTags.forEach { tag -> visit(tag, emptyList()) }
                entries
            }
        )
    }

    /**
     * YAML 键路径 → 行尾偏移（文本解析，不依赖 YAML PSI）。
     *
     * 用缩进栈还原嵌套路径；列表项 `- key: value` 的键归到父级路径下，
     * 数组索引不参与匹配（字段注释按字段名路径组织）。
     */
    private fun yamlEntries(
        document: Document,
        comments: Map<String, String>
    ): List<Pair<Int, String>> {
        val entries = ArrayList<Pair<Int, String>>()
        val lineEnds = HashSet<Int>()
        val parents = ArrayList<Pair<Int, String>>()
        for (line in 0 until document.lineCount) {
            val lineStart = document.getLineStartOffset(line)
            val lineEnd = document.getLineEndOffset(line)
            val raw = document.getText(TextRange(lineStart, lineEnd))
            var content = raw.trimStart()
            if (content.isEmpty() || content.startsWith("#")) {
                continue
            }
            val indent = raw.length - content.length
            if (content == "-") {
                continue
            }
            if (content.startsWith("- ")) {
                content = content.substring(2).trimStart()
            }
            val separator = yamlKeySeparator(content) ?: continue
            val key = unquoteYamlKey(content.substring(0, separator).trim())
            if (key.isEmpty()) {
                continue
            }
            while (parents.isNotEmpty() && parents.last().first >= indent) {
                parents.removeAt(parents.lastIndex)
            }
            val path = (parents.map { it.second } + key).joinToString(".")
            lookupComment(comments, path)?.let { text ->
                if (lineEnds.add(lineEnd)) {
                    entries += lineEnd to text
                }
            }
            if (content.substring(separator + 1).trim().isEmpty()) {
                parents += indent to key
            }
        }
        return entries
    }

    /** Properties 键路径 → 行尾偏移；键按 Java Properties 规则反转义。 */
    private fun propertiesEntries(
        document: Document,
        comments: Map<String, String>
    ): List<Pair<Int, String>> {
        val entries = ArrayList<Pair<Int, String>>()
        val lineEnds = HashSet<Int>()
        for (line in 0 until document.lineCount) {
            val lineStart = document.getLineStartOffset(line)
            val lineEnd = document.getLineEndOffset(line)
            val text = document.getText(TextRange(lineStart, lineEnd)).trim()
            if (text.isEmpty() || text.startsWith("#") || text.startsWith("!")) {
                continue
            }
            val separator = propertySeparator(text) ?: continue
            val key = unescapePropertyKey(text.substring(0, separator).trim())
            lookupComment(comments, key)?.let { comment ->
                if (lineEnds.add(lineEnd)) {
                    entries += lineEnd to comment
                }
            }
        }
        return entries
    }

    /**
     * 提交并取得文档对应的 PSI 管理器；注释按最新 PSI 路径匹配。
     *
     * 注释刷新发生在 EDT（切换数据类型/开关注释）。2024.2+ 平台要求
     * `commitDocument` 处于写安全环境，直接调用会抛 write-intent 异常，
     * 因此把提交包进写操作；提交完成后再进入读操作遍历 PSI。
     */
    private fun psiManagerOf(editor: Editor): PsiDocumentManager? {
        val project = editor.project ?: return null
        val psiManager = PsiDocumentManager.getInstance(project)
        val document = editor.document
        if (!psiManager.isCommitted(document)) {
            ApplicationManager.getApplication().runWriteAction {
                psiManager.commitDocument(document)
            }
        }
        return psiManager
    }

    private fun lookupComment(comments: Map<String, String>, path: String): String? {
        comments[path]?.let { return it }
        // 数组字段在 Properties 里可能带 [index]，回退到去掉索引的字段路径
        val normalized = path.replace(INDEX_SUFFIX, "").trimStart('.')
        return comments[normalized]
    }

    private val INDEX_SUFFIX = Regex("""\[\d+]""")

    /** YAML 键后的冒号位置；忽略引号内的冒号，只接受后跟空白或行尾的冒号。 */
    private fun yamlKeySeparator(text: String): Int? {
        var quote: Char? = null
        var escaped = false
        for (index in text.indices) {
            val char = text[index]
            if (quote != null) {
                if (escaped) {
                    escaped = false
                } else if (char == '\\') {
                    escaped = true
                } else if (char == quote) {
                    quote = null
                }
                continue
            }
            when (char) {
                '"', '\'' -> quote = char
                ':' -> {
                    val next = text.getOrNull(index + 1)
                    if (next == null || next.isWhitespace()) {
                        return index
                    }
                }
            }
        }
        return null
    }

    private fun unquoteYamlKey(key: String): String = when {
        key.length >= 2 && key.first() == '"' && key.last() == '"' ->
            key.substring(1, key.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")

        key.length >= 2 && key.first() == '\'' && key.last() == '\'' ->
            key.substring(1, key.length - 1).replace("''", "'")

        else -> key
    }

    /** 键值分隔符位置；键中被反斜杠转义的 `=`/`:` 跳过。 */
    private fun propertySeparator(text: String): Int? {
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char == '\\') {
                index += 2
                continue
            }
            if (char == '=' || char == ':') {
                return index
            }
            index++
        }
        return null
    }

    /** 反转义 Properties 键，与转换器的转义规则互逆。 */
    private fun unescapePropertyKey(key: String): String {
        val result = StringBuilder(key.length)
        var index = 0
        while (index < key.length) {
            val char = key[index]
            if (char != '\\' || index + 1 >= key.length) {
                result.append(char)
                index++
                continue
            }
            when (val next = key[index + 1]) {
                'u' -> {
                    val code = key.substring(index + 2, minOf(index + 6, key.length))
                        .takeIf { it.length == 4 }
                        ?.toIntOrNull(16)
                    if (code != null) {
                        result.append(code.toChar())
                        index += 6
                    } else {
                        result.append(char)
                        index++
                    }
                }

                't' -> {
                    result.append('\t')
                    index += 2
                }

                'n' -> {
                    result.append('\n')
                    index += 2
                }

                'r' -> {
                    result.append('\r')
                    index += 2
                }

                else -> {
                    result.append(next)
                    index += 2
                }
            }
        }
        return result.toString()
    }

    /** 编辑器中当前挂着的字段注释数量。 */
    fun count(editor: Editor): Int {
        if (editor.isDisposed) {
            return 0
        }
        val document = editor.document
        return editor.inlayModel
            .getAfterLineEndElementsInRange(0, document.textLength, CommentRenderer::class.java)
            .size
    }

    private fun removeAll(model: InlayModel, editor: Editor) {
        if (editor.isDisposed) {
            return
        }
        val length = editor.document.textLength
        val stale = buildList {
            addAll(model.getAfterLineEndElementsInRange(0, length, CommentRenderer::class.java))
            // 兼容上一版的块状注释，切换版本后旧 inlay 也能被清掉
            addAll(model.getBlockElementsInRange(0, length, CommentRenderer::class.java))
        }
        for (inlay in stale) {
            Disposer.dispose(inlay)
        }
    }

    /**
     * 注释字体：使用 UI 字体而不是编辑器等宽字体。
     *
     * JetBrains Mono 等编辑器字体通常不含中文字形，直接绘制会出现方块；
     * UI 字体自带中文回退，字号与正文小一号。
     */
    private fun commentFont(editor: Editor): Font {
        val size = (editor.colorsScheme.editorFontSize - 1).coerceAtLeast(10)
        return JBFont.label().deriveFont(Font.PLAIN, size.toFloat())
    }

    /** 注释颜色：跟随编辑器 scheme 的行注释色，取不到时用弱化前景色。 */
    private fun commentColor(editor: Editor): Color =
        editor.colorsScheme.getAttributes(DefaultLanguageHighlighterColors.LINE_COMMENT)
            ?.foregroundColor
            ?: UIUtil.getInactiveTextColor()

    /** 行尾注释渲染器：按格式前缀/后缀显示，不响应鼠标与编辑。 */
    private class CommentRenderer(
        text: String,
        private val font: Font,
        private val color: Color,
        style: FieldCommentStyle
    ) : EditorCustomElementRenderer {

        private val display = buildString {
            append("  ").append(style.prefix)
            append(text.take(MAX_COMMENT_CHARS))
            if (text.length > MAX_COMMENT_CHARS) {
                append('…')
            }
            append(style.suffix)
        }

        override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            val metrics = inlay.editor.contentComponent.getFontMetrics(font)
            return metrics.stringWidth(display)
        }

        override fun paint(
            inlay: Inlay<*>,
            g: Graphics,
            targetRegion: Rectangle,
            textAttributes: TextAttributes
        ) {
            val g2 = g.create() as Graphics2D
            try {
                g2.font = font
                g2.color = color
                val metrics = g2.fontMetrics
                val baseline = targetRegion.y +
                    (targetRegion.height - metrics.height) / 2 + metrics.ascent
                g2.drawString(display, targetRegion.x, baseline)
            } finally {
                g2.dispose()
            }
        }
    }

    /** 行尾注释的最大字符数：超出时截断，完整内容仍在悬停文档中。 */
    private const val MAX_COMMENT_CHARS = 120

    /** 编辑器上是否已挂着本功能的注释 inlay，用于关闭态快速跳过。 */
    private val COMMENTS_INSTALLED = Key.create<Boolean>("lucky.json.fieldComments.installed")

    /**
     * `[#]` 图标：颜色与平台工具栏图标一致，选中态背景由平台 ActionButton 提供。
     *
     * 三段分开绘制并按墨水宽度排布：`[` 的字形在字符格里靠右、`]` 靠左，
     * 直接写 `"[#]"` 会让 `#` 在方括号之间偏左；`#` 比方括号矮，
     * 垂直中心也要对齐画布中线。
     *
     * 墨水边界取 [GlyphVector.getVisualBounds]（用户空间），不能用
     * [GlyphVector.getPixelBounds]：后者返回设备像素，Retina/HiDPI 的 2x
     * 缩放下数值翻倍，再用于用户空间排版会让图标溢出画布、间距与重心错位。
     */
    private object CommentToggleIcon : Icon {

        /** 深色主题中灰、浅色主题中灰，整体比平台图标更柔和（图三取值）。 */
        private val FOREGROUND = JBColor(Color(0x8A8A8A), Color(0xA8A8A8))

        override fun getIconWidth(): Int = JBUI.scale(18)

        override fun getIconHeight(): Int = JBUI.scale(18)

        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON
                )
                g2.font = Font(Font.SANS_SERIF, Font.BOLD, JBUI.scale(10))
                g2.color = FOREGROUND
                val frc = g2.fontRenderContext
                val leftGlyph = g2.font.createGlyphVector(frc, "[")
                val hashGlyph = g2.font.createGlyphVector(frc, "#")
                val rightGlyph = g2.font.createGlyphVector(frc, "]")
                // 视觉边界是用户空间坐标；像素边界是设备像素，HiDPI 下会翻倍
                val leftBounds = leftGlyph.visualBounds
                val hashBounds = hashGlyph.visualBounds
                val rightBounds = rightGlyph.visualBounds
                val leftWidth = leftBounds.width.toFloat()
                val leftHeight = leftBounds.height.toFloat()
                val hashWidth = hashBounds.width.toFloat()
                val hashHeight = hashBounds.height.toFloat()
                val rightWidth = rightBounds.width.toFloat()
                val rightHeight = rightBounds.height.toFloat()
                val gap = JBUI.scale(0.6f)
                val total = leftWidth + gap + hashWidth + gap + rightWidth
                val centerY = iconHeight / 2f
                var cursor = (iconWidth - total) / 2f
                g2.drawGlyphVector(
                    leftGlyph,
                    x + cursor - leftBounds.x.toFloat(),
                    y + centerY - leftHeight / 2f - leftBounds.y.toFloat()
                )
                cursor += leftWidth + gap
                g2.drawGlyphVector(
                    hashGlyph,
                    x + cursor - hashBounds.x.toFloat(),
                    y + centerY - hashHeight / 2f - hashBounds.y.toFloat()
                )
                cursor += hashWidth + gap
                g2.drawGlyphVector(
                    rightGlyph,
                    x + cursor - rightBounds.x.toFloat(),
                    y + centerY - rightHeight / 2f - rightBounds.y.toFloat()
                )
            } finally {
                g2.dispose()
            }
        }
    }
}