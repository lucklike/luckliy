package com.luckyframework.idea.async

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.TextOccurenceProcessor
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.PsiTreeUtil
import com.luckyframework.idea.spel.activation.LuckyHttpClientPresence

/**
 * 配置文件中的备用池名反向跳转到 Java 使用位置。
 *
 * 注解里的池名有引用可以正向跳到配置声明，但配置键只是普通 YAML 键，
 * 没有指向 Java 的引用；这里在光标位于池名键上时，按池名收集注解属性
 * 与注册调用参数作为目标，多个使用位置由平台弹出选择列表。
 *
 * 只在池名键上提供目标：池的属性行（`core-pool-size` 等）不接管，
 * 避免抢占属性值自己的跳转。
 */
class AsyncExecutorConfigGotoDeclarationHandler : GotoDeclarationHandler {

    private val support = AsyncAnnotationSupport()

    override fun getGotoDeclarationTargets(
        sourceElement: PsiElement?,
        offset: Int,
        editor: Editor?
    ): Array<PsiElement>? {
        val element = sourceElement ?: return null
        val hit = AsyncExecutorConfigLocator.poolAtElement(element) ?: return null
        val project = element.project
        val presence = LuckyHttpClientPresence.getInstance(project)
        if (!presence.isEnabledFor(element)) {
            return null
        }
        val targets = LinkedHashSet<PsiElement>()
        targets += annotationUsages(project, hit.name, presence)
        targets += hit.pool.registrations.filter { it.isValid }
        return targets.takeIf { it.isNotEmpty() }?.toTypedArray()
    }

    /**
     * 注解里以纯文本使用该池名的地方。
     *
     * 注册调用参数已由索引按池收集，无需再搜；注解字面量只能按文本搜索。
     * 逐个校验走 [AsyncAnnotationSupport.poolNameOf]，与补全、跳转和重命名
     * 共用同一判定，避免把同名的普通字符串当成池名引用。
     */
    private fun annotationUsages(
        project: Project,
        poolName: String,
        presence: LuckyHttpClientPresence
    ): List<PsiElement> {
        val result = ArrayList<PsiElement>()
        PsiSearchHelper.getInstance(project).processElementsWithWord(
            TextOccurenceProcessor { element, _ ->
                val literal = element as? PsiLiteralExpression
                    ?: PsiTreeUtil.getParentOfType(element, PsiLiteralExpression::class.java, false)
                if (literal != null && literal.isValid && literal.value == poolName &&
                    support.poolNameOf(literal) == poolName && presence.isEnabledFor(literal)
                ) {
                    result += literal
                }
                true
            },
            GlobalSearchScope.projectScope(project),
            searchWord(poolName),
            UsageSearchContext.ANY,
            true
        )
        return result
    }

    /**
     * 文本搜索用的单词。
     *
     * 平台按标识符切词，含连字符的池名（`max-13`）整串搜不到；取第一个
     * 标识符段，回调里再对完整池名做精确校验。
     */
    private fun searchWord(poolName: String): String =
        poolName.takeWhile { it.isJavaIdentifierPart() }.takeIf { it.isNotEmpty() } ?: poolName
}
