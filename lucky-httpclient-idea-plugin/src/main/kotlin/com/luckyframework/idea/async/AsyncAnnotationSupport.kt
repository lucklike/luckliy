package com.luckyframework.idea.async

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassObjectAccessExpression
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiNameValuePair
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil

/**
 * `@Async` / `@AsyncExecutor` 及其组合注解的静态识别。
 *
 * 只回答补全需要的两个问题：字符串字面量是否位于异步注解的线程池属性上，
 * 以及该属性是否沿 `@AliasFor` 链最终映射到 `@AsyncExecutor#executor`。
 *
 * 语义与运行期 Spring 的合并注解保持一致：
 * - 直接使用 `@Async("name")` / `@AsyncExecutor("name")`；
 * - 属性名可以是 `value`、`executor`，或组合注解里经 `@AliasFor` 映射的属性；
 * - `@AliasFor` 支持注解内别名、跨注解别名与多级链；
 * - 组合注解（如 `@BizAsync`）通过元注解递归识别。
 *
 * 因此 `@Async(concurrency = "5")` 不会被当成线程池名称。
 */
class AsyncAnnotationSupport {

    /**
     * 线程池属性的纯文本池名；不是异步注解属性、空串或值为 `#{...}` SpEL /
     * `${...}` 占位符时返回 null。补全、着色、跳转与悬停共用同一判定。
     */
    fun poolNameOf(literal: PsiLiteralExpression): String? {
        val value = literal.value as? String ?: return null
        if (value.isEmpty()) {
            return null
        }
        val text = literal.text
        if (text.contains("#{") || text.contains("\${")) {
            return null
        }
        return value.takeIf { isExecutorValue(literal) }
    }

    /** 字符串字面量是否为异步注解的线程池属性值。 */
    fun isExecutorValue(literal: PsiLiteralExpression): Boolean {
        val pair = PsiTreeUtil.getParentOfType(literal, PsiNameValuePair::class.java) ?: return false
        // 数组/多值初始化的元素不是单个池名
        if (pair.value !== literal) {
            return false
        }
        val annotation = PsiTreeUtil.getParentOfType(pair, PsiAnnotation::class.java) ?: return false
        val declaration = asyncExecutorDeclaration(annotation) ?: return false
        // 单独写 `@Async("name")` 时属性名为 null，即 value
        val attributeName = pair.name ?: "value"
        val method = declaration.findMethodsByName(attributeName, false).firstOrNull()
            ?: return false
        return mapsTo(method, declaration, ASYNC_EXECUTOR, EXECUTOR_ATTRIBUTE)
    }

    /** 注解本身或任意层元注解携带 `@AsyncExecutor` 时返回其声明。 */
    fun asyncExecutorDeclaration(annotation: PsiAnnotation): PsiClass? {
        val declaration = annotation.resolveAnnotationType() ?: return null
        if (declaration.qualifiedName == ASYNC_EXECUTOR) {
            return declaration
        }
        return findMeta(declaration, ASYNC_EXECUTOR, HashSet(), 0)
    }

    private fun findMeta(
        declaration: PsiClass,
        targetFqName: String,
        visited: MutableSet<String>,
        depth: Int
    ): PsiClass? {
        if (depth > MAX_DEPTH) {
            return null
        }
        val fqName = declaration.qualifiedName ?: return null
        if (!visited.add(fqName)) {
            return null
        }
        for (meta in declaration.modifierList?.annotations ?: emptyArray()) {
            if (meta.qualifiedName == targetFqName) {
                return meta.resolveAnnotationType()
            }
            val metaDeclaration = meta.resolveAnnotationType() ?: continue
            findMeta(metaDeclaration, targetFqName, visited, depth + 1)?.let { return it }
        }
        return null
    }

    /** 属性是否沿 `@AliasFor` 链最终映射到目标注解的目标属性。 */
    private fun mapsTo(
        method: PsiMethod,
        declaration: PsiClass,
        targetFqName: String,
        targetAttribute: String,
        depth: Int = 0
    ): Boolean {
        if (depth > MAX_DEPTH) {
            return false
        }
        val currentFqName = declaration.qualifiedName ?: return false
        if (currentFqName == targetFqName && method.name == targetAttribute) {
            return true
        }
        val alias = findAliasFor(method) ?: return false
        val annotationFqName = readClassAttribute(alias, "annotation")
            ?.takeUnless { it == JAVA_LANG_ANNOTATION }
            ?: currentFqName
        val attribute = readStringAttribute(alias, "attribute")?.takeIf { it.isNotBlank() }
            ?: readStringAttribute(alias, "value")?.takeIf { it.isNotBlank() }
            ?: method.name
        if (annotationFqName == targetFqName && attribute == targetAttribute) {
            return true
        }
        val targetDeclaration = if (annotationFqName == currentFqName) {
            declaration
        } else {
            resolveClass(declaration, annotationFqName) ?: return false
        }
        val targetMethod = targetDeclaration.findMethodsByName(attribute, false).firstOrNull()
            ?: return false
        return mapsTo(targetMethod, targetDeclaration, targetFqName, targetAttribute, depth + 1)
    }

    private fun findAliasFor(owner: PsiModifierListOwner): PsiAnnotation? {
        owner.getAnnotation(ALIAS_FOR)?.let { return it }
        // spring-core 不在 classpath 时 FQ 名无法解析，退化为按简单名匹配
        return owner.modifierList?.annotations?.firstOrNull {
            it.qualifiedName == ALIAS_FOR || it.nameReferenceElement?.referenceName == "AliasFor"
        }
    }

    private fun readClassAttribute(annotation: PsiAnnotation, name: String): String? {
        val value = annotation.findAttributeValue(name) as? PsiClassObjectAccessExpression ?: return null
        val classType = value.operand.type as? PsiClassType ?: return null
        return classType.resolve()?.qualifiedName
    }

    private fun readStringAttribute(annotation: PsiAnnotation, name: String): String? =
        runCatching { (annotation.findAttributeValue(name) as? PsiLiteralExpression)?.value as? String }
            .getOrNull()

    private fun resolveClass(context: PsiClass, fqName: String): PsiClass? =
        JavaPsiFacade.getInstance(context.project)
            .findClass(fqName, GlobalSearchScope.allScope(context.project))

    companion object {
        private const val ASYNC_EXECUTOR =
            "com.luckyframework.httpclient.proxy.annotations.AsyncExecutor"
        private const val ALIAS_FOR = "org.springframework.core.annotation.AliasFor"
        private const val JAVA_LANG_ANNOTATION = "java.lang.annotation.Annotation"
        private const val EXECUTOR_ATTRIBUTE = "executor"
        private const val MAX_DEPTH = 16
    }
}
