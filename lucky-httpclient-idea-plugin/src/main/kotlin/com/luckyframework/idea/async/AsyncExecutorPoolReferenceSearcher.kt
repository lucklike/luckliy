package com.luckyframework.idea.async

import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.TextOccurenceProcessor
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor

/**
 * 备用池名的引用收集，供 Shift+F6 重命名收集注解用法。
 *
 * 池名不是独立的 PSI 元素，平台默认搜索器无法按名字找到注解里的引用；
 * 这里按池名文本搜索，再回到字面量逐个校验 `isReferenceTo`。只能调用
 * 具体的引用提供器 [AsyncExecutorReferenceProvider.referencesOf]，不能使用
 * `literal.references`：后者会执行全部 contributor，其中 IntelliLang 的
 * 注入会在内部再次发起 `ReferencesSearch`，重入本搜索器导致无限递归。
 */
class AsyncExecutorPoolReferenceSearcher :
    QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {

    override fun processQuery(
        queryParameters: ReferencesSearch.SearchParameters,
        consumer: Processor<in PsiReference>
    ) {
        val target = queryParameters.elementToSearch as? AsyncExecutorPoolNameDeclaration ?: return
        val project = target.project
        if (!project.isInitialized || target.poolName.isEmpty()) {
            return
        }
        val scope = effectiveScope(queryParameters, target)
        val processor = object : TextOccurenceProcessor {
            override fun execute(element: PsiElement, offsetInElement: Int): Boolean {
                val literal = element as? PsiLiteralExpression
                    ?: PsiTreeUtil.getParentOfType(element, PsiLiteralExpression::class.java, false)
                    ?: return true
                val absolute = element.textRange.startOffset + offsetInElement
                val offsetInLiteral = absolute - literal.textRange.startOffset
                for (reference in AsyncExecutorReferenceProvider.referencesOf(literal)) {
                    if (!reference.rangeInElement.containsOffset(offsetInLiteral)) {
                        continue
                    }
                    if (!reference.isReferenceTo(target)) {
                        continue
                    }
                    if (!consumer.process(reference)) {
                        return false
                    }
                }
                return true
            }
        }
        PsiSearchHelper.getInstance(project).processElementsWithWord(
            processor,
            scope,
            target.poolName,
            UsageSearchContext.ANY,
            true
        )
    }

    /**
     * 虚拟声明无法推导所在文件的搜索范围，平台可能给出空 LocalSearchScope；
     * 退回项目范围，保证跨文件的注解引用都能收集到。
     */
    private fun effectiveScope(
        queryParameters: ReferencesSearch.SearchParameters,
        target: AsyncExecutorPoolNameDeclaration
    ): SearchScope {
        val scope = queryParameters.effectiveSearchScope
        return if (scope is LocalSearchScope && scope.scope.isEmpty()) {
            GlobalSearchScope.projectScope(target.project)
        } else {
            scope
        }
    }
}
