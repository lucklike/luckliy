package com.luckyframework.idea.debug.ui

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.ui.ColorUtil
import java.awt.Color
import java.awt.GraphicsEnvironment

/**
 * 帮助页代码块的 Java 语法着色。
 *
 * 帮助弹窗是 Swing 的 JEditorPane，只支持 HTML 3.2 的内联样式，因此高亮
 * 在 Markdown 渲染阶段完成：按词法把代码切成带 `<font color>` 的片段。
 * 颜色取自当前编辑器的配色方案，深色/浅色主题下与代码编辑器保持一致。
 */
internal object DebugCodeHighlighter {

    /** 关键字与基本类型共用关键字色，与编辑器里的 Java 语法着色一致。 */
    private val KEYWORDS = setOf(
        "abstract", "assert", "break", "case", "catch", "class", "const", "continue",
        "default", "do", "else", "enum", "extends", "final", "finally", "for", "goto",
        "if", "implements", "import", "instanceof", "interface", "native", "new",
        "package", "private", "protected", "public", "return", "sealed", "static",
        "strictfp", "super", "switch", "synchronized", "this", "throw", "throws",
        "transient", "try", "var", "volatile", "while", "yield", "permits", "record"
    )

    private val LITERALS = setOf(
        "boolean", "byte", "char", "short", "int", "long", "float", "double", "void",
        "true", "false", "null"
    )

    /** 高亮整段 Java 代码，输出可以直接放进 JEditorPane 的 HTML 片段。 */
    fun highlight(code: String): String {
        val palette = CodePalette.current()
        val out = StringBuilder(code.length + code.length / 3)
        var index = 0
        while (index < code.length) {
            val ch = code[index]
            when {
                ch == '/' && code.startsWith("//", index) -> {
                    val end = code.indexOf('\n', index).let { if (it < 0) code.length else it }
                    emit(out, code.substring(index, end), palette.comment)
                    index = end
                }
                ch == '/' && code.startsWith("/*", index) -> {
                    val end = code.indexOf("*/", index + 2).let { if (it < 0) code.length else it + 2 }
                    emit(out, code.substring(index, end), palette.comment)
                    index = end
                }
                ch == '"' || ch == '\'' -> {
                    val end = scanQuoted(code, index)
                    emit(out, code.substring(index, end), palette.string)
                    index = end
                }
                ch == '@' && index + 1 < code.length && Character.isJavaIdentifierStart(code[index + 1]) -> {
                    val end = scanIdentifier(code, index + 1)
                    emit(out, code.substring(index, end), palette.annotation)
                    index = end
                }
                Character.isJavaIdentifierStart(ch) -> {
                    val end = scanIdentifier(code, index)
                    val word = code.substring(index, end)
                    val color = when {
                        word in KEYWORDS || word in LITERALS -> palette.keyword
                        // 首字母大写的标识符按类型着色：String、ObjectMapper、EventListener
                        word.first().isUpperCase() -> palette.type
                        else -> null
                    }
                    emit(out, word, color)
                    index = end
                }
                ch.isDigit() -> {
                    val end = scanNumber(code, index)
                    emit(out, code.substring(index, end), palette.number)
                    index = end
                }
                else -> {
                    out.append(escape(ch.toString()))
                    index++
                }
            }
        }
        return out.toString()
    }

    /**
     * 代码块的等宽字体：优先编辑器字体，字体未安装时回退到逻辑等宽字体。
     *
     * 只写字体名时 Swing 找不到字体会静默回退成普通字体，代码块就失去
     * 等宽效果，因此这里先检查字体是否真的可用。
     */
    fun monoFontFamily(): String {
        val editorFont = runCatching {
            EditorColorsManager.getInstance().globalScheme.editorFontName
        }.getOrNull()
        if (editorFont.isNullOrBlank()) {
            return "Monospaced"
        }
        val installed = runCatching {
            GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames
                .any { it.equals(editorFont, ignoreCase = true) }
        }.getOrDefault(false)
        return if (installed) editorFont else "Monospaced"
    }

    private fun scanIdentifier(code: String, start: Int): Int {
        var index = start
        while (index < code.length && Character.isJavaIdentifierPart(code[index])) {
            index++
        }
        return index
    }

    /** Java 字符串/字符字面量不跨行：遇到行尾或未转义的引号就结束。 */
    private fun scanQuoted(code: String, start: Int): Int {
        val quote = code[start]
        var index = start + 1
        while (index < code.length) {
            val ch = code[index]
            if (ch == '\\' && index + 1 < code.length) {
                index += 2
                continue
            }
            if (ch == quote) {
                return index + 1
            }
            if (ch == '\n') {
                return index
            }
            index++
        }
        return index
    }

    private fun scanNumber(code: String, start: Int): Int {
        var index = start
        while (index < code.length) {
            val ch = code[index]
            if (ch.isLetterOrDigit() || ch == '_') {
                index++
                continue
            }
            // 只有小数点后仍是数字才属于字面量，避免把 1.toString() 的点吞进来
            if (ch == '.' && index + 1 < code.length && code[index + 1].isDigit()) {
                index++
                continue
            }
            break
        }
        return index
    }

    private fun emit(out: StringBuilder, text: String, color: String?) {
        if (color == null) {
            out.append(escape(text))
            return
        }
        out.append("<font color=\"").append(color).append("\">")
        out.append(escape(text))
        out.append("</font>")
    }

    /** JEditorPane 的 HTML 3.2 解析器会把裸 `<`、`>` 当标签，必须转义。 */
    private fun escape(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(ch)
            }
        }
    }
}

/**
 * 代码块高亮用到的颜色。
 *
 * 全部从当前配色方案读取；没有方案（单元测试等无 IDE 环境）时退回
 * Darcula 的经典配色，保证帮助页在任何环境下都可读。颜色串已带 `#`。
 */
internal class CodePalette(
    val foreground: String,
    val keyword: String,
    val string: String,
    val comment: String,
    val number: String,
    val annotation: String,
    val type: String
) {

    companion object {

        fun current(): CodePalette {
            val scheme = runCatching { EditorColorsManager.getInstance().globalScheme }.getOrNull()
            fun color(key: TextAttributesKey, fallback: Int): String {
                val foreground = scheme?.let {
                    runCatching { it.getAttributes(key)?.foregroundColor }.getOrNull()
                }
                return "#" + ColorUtil.toHex(foreground ?: Color(fallback))
            }

            return CodePalette(
                foreground = "#" + ColorUtil.toHex(scheme?.defaultForeground ?: Color(0xA9B7C6)),
                keyword = color(DefaultLanguageHighlighterColors.KEYWORD, 0xCC7832),
                string = color(DefaultLanguageHighlighterColors.STRING, 0x6A8759),
                comment = color(DefaultLanguageHighlighterColors.LINE_COMMENT, 0x808080),
                number = color(DefaultLanguageHighlighterColors.NUMBER, 0x6897BB),
                annotation = color(DefaultLanguageHighlighterColors.METADATA, 0xBBB529),
                type = color(DefaultLanguageHighlighterColors.CLASS_REFERENCE, 0xA9B7C6)
            )
        }
    }
}
