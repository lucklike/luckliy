package com.luckyframework.idea.async

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.lang.java.JavaLanguage
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ProcessingContext
import com.luckyframework.idea.spel.activation.LuckyHttpClientPresence

/**
 * `@Async("...")` / `@AsyncExecutor("...")` 里的备用线程池名称补全。
 *
 * 候选来自 [AsyncExecutorPoolIndex]：starter 配置中的
 * `lucky.http-client.thread-pool.alternative.<name>` 与代码中的
 * `factory.addAlternativeAsyncExecutor("<name>", ...)` 注册调用。
 *
 * 只在纯文本值上补全；包含 `#{` 的 SpEL 表达式与包含 `${` 的环境变量
 * 占位符由各自的补全接管。纯文本位置只接受备用池名，添加完候选后
 * 停止其它 contributor，避免属性键、文件路径等无关候选混入。
 */
class AsyncExecutorCompletionContributor : CompletionContributor() {

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement().withLanguage(JavaLanguage.INSTANCE),
            AsyncExecutorCompletionProvider()
        )
    }
}

private class AsyncExecutorCompletionProvider : CompletionProvider<CompletionParameters>() {

    private val support = AsyncAnnotationSupport()

    override fun addCompletions(
        parameters: CompletionParameters,
        context: ProcessingContext,
        result: CompletionResultSet
    ) {
        val literal = PsiTreeUtil.getParentOfType(
            parameters.position,
            PsiLiteralExpression::class.java,
            false
        ) ?: return
        if (!support.isExecutorValue(literal)) {
            return
        }
        if (isExpressionValue(literal)) {
            return
        }
        if (!LuckyHttpClientPresence.getInstance(literal.project)
                .isEnabledForCopy(literal, parameters.originalFile)
        ) {
            return
        }
        for (pool in AsyncExecutorPoolIndex.poolsOf(parameters.originalFile)) {
            result.addElement(
                LookupElementBuilder.create(pool.name)
                    .withIcon(AllIcons.Nodes.Parameter)
                    .withTypeText("alternative executor")
                    .withTailText(" (${pool.source})", true)
            )
        }
        // 线程池属性只接受备用池名：即使当前没有候选，也不应回落到
        // 属性键/文件路径等平台或其他插件的候选
        result.stopHere()
    }

    /** `#{...}` 是 SpEL，`${...}` 是 Spring 占位符，均不按字面量池名处理。 */
    private fun isExpressionValue(literal: PsiLiteralExpression): Boolean {
        val text = literal.text
        return text.contains("#{") || text.contains("\${")
    }
}
