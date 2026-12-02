package com.luckyframework.idea.async

import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.util.ProcessingContext
import com.luckyframework.idea.spel.activation.LuckyHttpClientPresence
import com.luckyframework.idea.spel.environment.SpringPropertyDefinition

/**
 * `@Async("name")` / `@AsyncExecutor("name")` 中备用池名的跳转。
 *
 * 池名的运行期来源只有配置 `lucky.http-client.thread-pool.alternative.<name>`
 * 与代码 `factory.addAlternativeAsyncExecutor("<name>", ...)`；引用直接
 * 跳转到生效的配置声明（光标落在池名所在行），仅在池名只由代码注册时
 * 跳转到注册调用，不弹出多目标选择框。
 *
 * 池名不在索引中、SpEL `#{...}` 或占位符 `${...}` 不提供引用，避免出现
 * 无法跳转的可点击提示。
 */
class AsyncExecutorReferenceContributor : PsiReferenceContributor() {

    override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
        registrar.registerReferenceProvider(
            PlatformPatterns.psiElement(PsiLiteralExpression::class.java),
            AsyncExecutorReferenceProvider()
        )
    }
}

class AsyncExecutorReferenceProvider : PsiReferenceProvider() {

    private val support = AsyncAnnotationSupport()

    override fun getReferencesByElement(
        element: PsiElement,
        context: ProcessingContext
    ): Array<PsiReference> {
        val literal = element as? PsiLiteralExpression ?: return PsiReference.EMPTY_ARRAY
        val name = support.poolNameOf(literal) ?: return PsiReference.EMPTY_ARRAY
        if (DumbService.isDumb(literal.project)) {
            return PsiReference.EMPTY_ARRAY
        }
        if (!LuckyHttpClientPresence.getInstance(literal.project).isEnabledFor(literal)) {
            return PsiReference.EMPTY_ARRAY
        }
        val pool = AsyncExecutorPoolIndex.poolsOf(literal).firstOrNull { it.name == name }
            ?: return PsiReference.EMPTY_ARRAY
        if (targetOf(literal, pool) == null) {
            return PsiReference.EMPTY_ARRAY
        }
        return arrayOf(
            AsyncExecutorPoolReference(literal, TextRange(1, 1 + name.length)) {
                targetOf(literal, pool)
            }
        )
    }

    /**
     * 唯一跳转目标：优先生效的配置声明，没有配置时才落到代码注册调用。
     *
     * 配置定义保存的是 VirtualFile + 偏移，文件编辑后仍然有效；注册调用的
     * PSI 由索引缓存随 PSI 修改失效保证有效，这里再做一次有效性检查。
     */
    private fun targetOf(anchor: PsiLiteralExpression, pool: AsyncExecutorPool): PsiElement? {
        pool.primaryDefinition?.let { definition ->
            configTargetOf(anchor.project, definition, pool.name)?.let { return it }
        }
        return pool.primaryRegistration
    }

    /**
     * 配置声明里的光标位置：优先落在池名所在行（YAML 的 `<name>:` 行），
     * 找不到时退回键起点，保证始终跳到对应的配置处。
     */
    private fun configTargetOf(
        project: Project,
        definition: SpringPropertyDefinition,
        poolName: String
    ): PsiElement? {
        val file = PsiManager.getInstance(project).findFile(definition.file) ?: return null
        val text = file.text
        if (text.isEmpty()) {
            return null
        }
        val offset = AsyncExecutorConfigLocator.poolNameOffset(text, poolName, definition.keyOffset)
            ?: definition.keyOffset
        return file.findElementAt(offset.coerceIn(0, text.length - 1))
    }

    companion object {

        /** 无状态可共享：构造参数只是无状态的注解解析器。 */
        private val SHARED = AsyncExecutorReferenceProvider()

        /** 直接收取本提供器生成的引用，供测试使用且不触发其它 contributor。 */
        internal fun referencesOf(literal: PsiLiteralExpression): Array<PsiReference> =
            SHARED.getReferencesByElement(literal, ProcessingContext())
    }
}

/**
 * 池名引用：解析到配置声明或注册调用，并参与重命名。
 *
 * 重命名以 [AsyncExecutorPoolNameDeclaration] 为声明目标；本引用负责把新名字
 * 写回注解字面量，配置键与注册参数由声明统一写回，因此 Ctrl+Click 与
 * Shift+F6 共用同一套池名判定。
 */
private class AsyncExecutorPoolReference(
    element: PsiLiteralExpression,
    rangeInElement: TextRange,
    private val targetProvider: () -> PsiElement?
) : PsiReferenceBase<PsiLiteralExpression>(element, rangeInElement, true) {

    override fun resolve(): PsiElement? = targetProvider()

    override fun isReferenceTo(element: PsiElement): Boolean =
        (element is AsyncExecutorPoolNameDeclaration && element.poolName == value) ||
            super.isReferenceTo(element)

    override fun handleElementRename(newElementName: String): PsiElement {
        if (newElementName == value) {
            return element
        }
        return ElementManipulators.handleContentChange(element, rangeInElement, newElementName)
    }
}
