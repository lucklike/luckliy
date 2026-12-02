package com.luckyframework.idea.spel.spring

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.Key
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiAnnotationMemberValue
import com.intellij.psi.PsiArrayInitializerMemberValue
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.AnnotatedElementsSearch
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.luckyframework.idea.LuckyModificationTrackers

/**
 * `@Bean` 方法定义的 Bean 索引。
 *
 * Spring 插件的官方模型是首选数据源，但它按模块模型懒加载：项目刚打开或
 * 模块尚未完成建模时可能暂时为空，而 `@Bean` 方法名/自定义名又无法由
 * 「类名首字母小写」反推（`@Bean("tdiTable")` 对应 `TdiTable` 并不存在），
 * 会造成 `@Bean("tdiTable")` 被误报为未解析。
 *
 * 这里按 PSI 直接收集 `@Bean` 方法，作为模型的补充来源：
 * - Bean 名取 `@Bean("name")` / `@Bean(name = {"a", "b"})` 的第一个名字，
 *   未显式命名时取方法名（与 Spring 的运行期规则一致）；
 * - 类型取方法返回类型，声明 PSI 就是方法本身，补全文档与跳转都指向
 *   `@Bean` 方法；
 * - 结果按模块缓存，注解值与声明结构变化后由 [LuckyModificationTrackers.structure]
 *   丢弃；dumb mode 返回空，避免访问索引。
 *
 * 社区版没有 Spring 插件时同样生效，`@Bean` 名字不再退化为类名猜测。
 */
internal object SpringBeanConfigIndex {

    private const val BEAN_ANNOTATION = "org.springframework.context.annotation.Bean"

    private val cacheKey: Key<CachedValue<List<SpringBeanDefinition>>> =
        Key.create("lucky.spring.config.bean.model")

    fun beansOf(module: Module): List<SpringBeanDefinition> {
        if (DumbService.isDumb(module.project)) {
            return emptyList()
        }
        return CachedValuesManager.getManager(module.project).getCachedValue(
            module,
            cacheKey,
            CachedValueProvider<List<SpringBeanDefinition>> {
                CachedValueProvider.Result.create(
                    scan(module),
                    LuckyModificationTrackers.structure(module.project),
                    ProjectRootModificationTracker.getInstance(module.project)
                )
            },
            false
        )
    }

    private fun scan(module: Module): List<SpringBeanDefinition> {
        val project = module.project
        val scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module, true)
        val annotation = runCatching {
            JavaPsiFacade.getInstance(project).findClass(BEAN_ANNOTATION, scope)
        }.getOrNull() ?: return emptyList()
        val methods = runCatching {
            AnnotatedElementsSearch.searchElements(annotation, scope, PsiMethod::class.java).findAll()
        }.getOrElse { emptyList() }
        val result = LinkedHashMap<String, SpringBeanDefinition>()
        for (method in methods) {
            val bean = definitionOf(method) ?: continue
            if (bean.name in result) {
                continue
            }
            result[bean.name] = bean
        }
        return result.values.toList()
    }

    private fun definitionOf(method: PsiMethod): SpringBeanDefinition? {
        val annotation = method.getAnnotation(BEAN_ANNOTATION) ?: return null
        val declared = declaredNames(annotation)
        val name = declared.firstOrNull() ?: method.name
        if (name.isBlank()) {
            return null
        }
        val returnType = method.returnType
        val beanClass = runCatching { (returnType as? PsiClassType)?.resolve() }.getOrNull()
        return SpringBeanDefinition(
            name = name,
            aliases = declared.drop(1).filter { it != name },
            typeText = beanClass?.qualifiedName ?: returnType?.canonicalText,
            beanClass = beanClass,
            declaration = method,
            fileName = method.containingFile?.name,
            icon = SpringBeanModelBridge.beanIcon(beanClass, method)
        )
    }

    /** `@Bean` 的显式名字：`value` 与 `name` 是互为别名的两个属性。 */
    private fun declaredNames(annotation: PsiAnnotation): List<String> {
        for (pair in annotation.parameterList.attributes) {
            val attribute = pair.name ?: "value"
            if (attribute != NAME_ATTRIBUTE && attribute != VALUE_ATTRIBUTE) {
                continue
            }
            val names = namesOf(pair.value)
            if (names.isNotEmpty()) {
                return names
            }
        }
        return emptyList()
    }

    private fun namesOf(value: PsiAnnotationMemberValue?): List<String> = when (value) {
        is PsiLiteralExpression -> listOfNotNull((value.value as? String)?.takeIf { it.isNotBlank() })
        is PsiArrayInitializerMemberValue -> value.initializers.flatMap { namesOf(it) }
        else -> emptyList()
    }

    private const val NAME_ATTRIBUTE = "name"

    private const val VALUE_ATTRIBUTE = "value"
}
