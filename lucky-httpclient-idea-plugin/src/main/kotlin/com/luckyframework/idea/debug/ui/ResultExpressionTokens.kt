package com.luckyframework.idea.debug.ui

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.util.TextRange
import com.luckyframework.idea.spel.highlight.SpelTokenAttributes
import com.luckyframework.idea.spel.lexer.SpelTokenizer
import com.luckyframework.idea.spel.model.SpelFragment

/**
 * 表达式文本切分后的高亮片段。
 *
 * [key] 为 null 表示空白或无法识别的字符：编辑器直接跳过，胶囊按默认前景色补字。
 */
internal data class ResultExpressionSpan(val range: TextRange, val key: TextAttributesKey?)

/**
 * 结果表达式的高亮片段来源：编辑器与胶囊共用同一套词法结果，避免两处着色漂移。
 */
internal object ResultExpressionTokens {

    private val tokenizer = SpelTokenizer()

    /** 覆盖整段文本的片段序列；token 之间的空白以 null key 补齐。 */
    fun spansOf(text: String): List<ResultExpressionSpan> {
        if (text.isEmpty()) {
            return emptyList()
        }
        val fragment = SpelFragment(
            textRange = TextRange(0, text.length),
            expressionRange = TextRange(0, text.length),
            content = text,
            closed = true
        )
        val tokens = runCatching { tokenizer.tokenize(text, fragment) }.getOrDefault(emptyList())
        val keys = SpelTokenAttributes.attributesOf(tokens)
        val spans = ArrayList<ResultExpressionSpan>(tokens.size + 2)
        var cursor = 0
        for ((index, token) in tokens.withIndex()) {
            val start = token.range.startOffset.coerceIn(0, text.length)
            val end = token.range.endOffset.coerceIn(start, text.length)
            if (start > cursor) {
                spans += ResultExpressionSpan(TextRange(cursor, start), null)
            }
            if (start < end) {
                spans += ResultExpressionSpan(TextRange(start, end), keys.getOrNull(index))
                cursor = end
            }
        }
        if (cursor < text.length) {
            spans += ResultExpressionSpan(TextRange(cursor, text.length), null)
        }
        return spans
    }
}
