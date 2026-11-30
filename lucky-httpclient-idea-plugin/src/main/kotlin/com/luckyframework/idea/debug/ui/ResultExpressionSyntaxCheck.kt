package com.luckyframework.idea.debug.ui

import com.intellij.openapi.util.TextRange
import com.luckyframework.idea.spel.lexer.SpelSyntaxParser
import com.luckyframework.idea.spel.model.SpelFragment

/**
 * 结果表达式栏的实时结构检查。
 *
 * 复用注解 SpEL 的递归下降解析器（Spring 官方语法），不依赖模块 classpath，
 * 输入时就能发现未闭合括号、`.` 后缺少成员等明显错误；求值阶段的完整
 * Spring 解析错误仍由 [com.luckyframework.idea.debug.expr.ResultExpressionEvaluator]
 * 负责，并通过弹窗提示。
 */
internal object ResultExpressionSyntaxCheck {

    private val parser = SpelSyntaxParser()

    /** 返回第一个结构错误；空表达式不检查。 */
    fun check(text: String): String? {
        if (text.isBlank()) {
            return null
        }
        unclosedStringOffset(text)?.let { offset ->
            return "第 ${offset + 1} 个字符：字符串缺少结束引号"
        }
        // 裸表达式原文即值文本：片段范围与表达式范围一致，偏移不需要换算。
        val fragment = SpelFragment(
            textRange = TextRange(0, text.length),
            expressionRange = TextRange(0, text.length),
            content = text,
            closed = true
        )
        val problem = parser.problemsOf(text, fragment).firstOrNull() ?: return null
        val offset = problem.range.startOffset.coerceIn(0, text.length)
        return "第 ${offset + 1} 个字符：${problem.message}"
    }

    /**
     * 词法器遇到未闭合字符串会一直吞到文本末尾，语法解析因此无从判断；
     * 这里补一个最小结构检查（单引号内 `''` 视为转义）。
     */
    private fun unclosedStringOffset(text: String): Int? {
        var quote: Char? = null
        var quoteStart = -1
        var index = 0
        while (index < text.length) {
            val current = text[index]
            when {
                quote == null && (current == '\'' || current == '"') -> {
                    quote = current
                    quoteStart = index
                }

                quote != null && current == '\\' -> index++

                quote != null && current == quote -> {
                    if (quote == '\'' && index + 1 < text.length && text[index + 1] == '\'') {
                        index++
                    } else {
                        quote = null
                    }
                }
            }
            index++
        }
        return if (quote != null) quoteStart else null
    }
}
