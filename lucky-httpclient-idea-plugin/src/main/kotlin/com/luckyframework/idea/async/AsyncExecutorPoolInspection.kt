package com.luckyframework.idea.async

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.TextRange
import com.intellij.psi.JavaElementVisitor
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiLiteralExpression
import com.luckyframework.idea.spel.activation.LuckyHttpClientPresence
import com.luckyframework.idea.spel.activation.ModuleResolver

/**
 * 未定义的备用线程池检查。
 *
 * `@Async("name")` / `@AsyncExecutor("name")` 的纯文本值在运行期由
 * `getAlternativeAsyncExecutor(name)` 查找，找不到时直接抛
 * `AsyncExecutorNotFountException`；名称只可能来自配置
 * `lucky.http-client.thread-pool.alternative.<name>.*` 或代码
 * `factory.addAlternativeAsyncExecutor("<name>", ...)`，因此索引中不存在的
 * 名字按错误报出（红色波浪线）。
 *
 * `#{...}` SpEL 与 `${...}` 占位符运行期可能计算出任意名字，不参与检查；
 * 空串回退默认池，同样不报。不属于任何模块的文件跳过，避免把索引范围
 * 之外的正确定义误报为错误。
 */
class AsyncExecutorPoolInspection : LocalInspectionTool() {

    private val support = AsyncAnnotationSupport()

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
        object : JavaElementVisitor() {
            override fun visitLiteralExpression(expression: PsiLiteralExpression) {
                inspect(holder, expression)
            }
        }

    private fun inspect(holder: ProblemsHolder, literal: PsiLiteralExpression) {
        val name = support.poolNameOf(literal) ?: return
        val project = literal.project
        if (DumbService.isDumb(project)) {
            return
        }
        if (ModuleResolver.moduleOf(literal) == null) {
            return
        }
        if (!LuckyHttpClientPresence.getInstance(project).isEnabledFor(literal)) {
            return
        }
        if (AsyncExecutorPoolIndex.poolsOf(literal).any { it.name == name }) {
            return
        }
        holder.registerProblem(
            literal,
            "未定义的备用线程池 '$name'：配置与代码注册中均未找到该名称",
            ProblemHighlightType.ERROR,
            // 字面量文本以引号开头，池名从第二个字符开始
            TextRange(1, 1 + name.length)
        )
    }
}
