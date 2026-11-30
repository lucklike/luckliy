package com.luckyframework.idea.debug.ui

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter

/**
 * 结果表达式编辑器的 SpEL 语法高亮。
 *
 * `EditorTextField` 没有文件编辑器上下文，annotator/daemon 不会运行；
 * 这里按 [SpelTokenizer] 的词法单元直接在标记模型上画文本属性，颜色取自
 * 编辑器 color scheme 的 SpEL 键（`LUCKY_SPEL_*`，带平台默认 fallback）。
 * 文档变化后立即重建：表达式很短，这样每次按键都能看到最新着色，
 * 不会出现“只有第一次输入有高亮”的空窗。
 */
internal class ResultExpressionHighlighter(private val editor: Editor) {

    private val highlighters = ArrayList<RangeHighlighter>()

    private val documentListener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            // 重建涉及 markupModel 与词法解析：任何一步失败都不能影响后续输入的高亮
            runCatching {
                if (!editor.isDisposed) {
                    rebuild()
                }
            }
        }
    }

    fun install() {
        if (editor.isDisposed) {
            return
        }
        // 输入框首次创建编辑器时 markupModel 可能尚未就绪；
        // 安装失败不能冒成 EDT 未捕获异常，监听注册与首次绘制分开兜底，
        // 保证即使首次重建失败，后续输入仍会触发高亮
        runCatching { editor.document.addDocumentListener(documentListener) }
        runCatching { rebuild() }
    }

    fun dispose() {
        // 编辑器可能已被平台重建/释放，但文档仍由 PSI 文件持有：
        // 监听器必须尽可能摘掉，避免高亮器随文档变化继续执行
        runCatching { editor.document.removeDocumentListener(documentListener) }
        clear()
        highlighters.clear()
    }

    private fun rebuild() {
        if (editor.isDisposed) {
            return
        }
        clear()
        val text = editor.document.text
        if (text.isEmpty()) {
            return
        }
        val scheme = editor.colorsScheme
        for (span in ResultExpressionTokens.spansOf(text)) {
            val key = span.key ?: continue
            val textAttributes = scheme.getAttributes(key) ?: continue
            highlighters += editor.markupModel.addRangeHighlighter(
                span.range.startOffset,
                span.range.endOffset,
                HighlighterLayer.SYNTAX,
                textAttributes,
                HighlighterTargetArea.EXACT_RANGE
            )
        }
    }

    private fun clear() {
        if (editor.isDisposed) {
            highlighters.clear()
            return
        }
        val markupModel = editor.markupModel
        for (highlighter in highlighters) {
            // 文档变化可能让平台先行移除高亮器，重复移除会抛异常并中断本次重建
            runCatching { markupModel.removeHighlighter(highlighter) }
        }
        highlighters.clear()
    }

    /** 当前挂载的编辑器；测试断言编辑器重建后高亮器跟随重建。 */
    internal fun editorForTest(): Editor = editor

    /** 当前已绘制的高亮片段数。 */
    internal fun highlightCountForTest(): Int = highlighters.size
}
