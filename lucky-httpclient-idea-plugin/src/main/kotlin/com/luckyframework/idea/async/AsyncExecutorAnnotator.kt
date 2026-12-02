package com.luckyframework.idea.async

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLiteralExpression
import com.luckyframework.idea.spel.highlight.SpelTextAttributes

/**
 * `@Async("name")` / `@AsyncExecutor("name")` 线程池属性中的备用池名高亮。
 *
 * 纯文本值在运行期会被 `Context#createExecutor` 当作备用池名查找，这里给
 * 名字本身着色，与普通字符串区分。`#{...}` SpEL 与 `${...}` 占位符由
 * SpEL / Spring 占位符的高亮负责，不在此覆盖。
 */
class AsyncExecutorAnnotator : Annotator {

    private val support = AsyncAnnotationSupport()

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val literal = element as? PsiLiteralExpression ?: return
        val name = support.poolNameOf(literal) ?: return
        // 字面量文本以引号开头，池名从第二个字符开始；值中通常没有转义字符，
        // 即使有也只会少着色末尾少量字符，不会越界
        val start = literal.textRange.startOffset + 1
        holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
            .range(TextRange(start, start + name.length))
            .textAttributes(SpelTextAttributes.ASYNC_EXECUTOR_POOL)
            .create()
    }
}
