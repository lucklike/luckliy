package com.luckyframework.idea.async

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.Key
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiField
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import com.luckyframework.idea.LuckyModificationTrackers
import com.luckyframework.idea.spel.activation.ModuleResolver
import com.luckyframework.idea.spel.environment.SpringEnvironmentService
import com.luckyframework.idea.spel.environment.SpringPropertyDefinition

/**
 * 一个可用的备用线程池；[source] 是配置文件名或注册调用的文件名。
 *
 * [definitions] 是配置文件中声明该池的键位置（`alternative.<name>.*`
 * 的每一行），[registrations] 是代码中 `addAlternativeAsyncExecutor`
 * 注册调用的参数表达式；跳转优先配置，悬停文档同时展示两者。
 */
data class AsyncExecutorPool(
    val name: String,
    val source: String,
    val definitions: List<SpringPropertyDefinition> = emptyList(),
    val registrations: List<PsiElement> = emptyList()
) {

    /**
     * 跳转目标：已激活 profile 中最后加载的配置定义（运行期生效的那一份）。
     *
     * 未激活 profile 里的定义只参与候选与展示，不可作为首选目标；
     * 没有配置定义时由 [primaryRegistration] 兜底。
     */
    val primaryDefinition: SpringPropertyDefinition?
        get() = definitions
            .filter { it.rank != null }
            .maxWithOrNull(compareBy<SpringPropertyDefinition> { it.order }.thenBy { it.rank ?: -1 })
            ?: definitions.firstOrNull()

    /** 代码注册调用的第一个有效位置。 */
    val primaryRegistration: PsiElement?
        get() = registrations.firstOrNull { it.isValid }
}

/**
 * 备用线程池名称索引。
 *
 * `@Async("name")` / `@AsyncExecutor("name")` 的纯文本值在运行期通过
 * `HttpClientProxyObjectFactory#getAlternativeAsyncExecutor(name)` 查找，
 * 名称只有两个来源：
 *
 * - `lucky.http-client.thread-pool.alternative.<name>.*` 配置
 *   （`LuckyHttpAutoConfiguration` 绑定的 `threadPool` 字段；旧版 starter
 *   字段名为 `asyncThreadPool`，对应 `async-thread-pool` 写法，一并识别）；
 * - 代码中 `factory.addAlternativeAsyncExecutor("<name>", ...)` 的注册调用，
 *   字符串常量会按 `computeConstantValue` 解析。
 *
 * 结果按模块缓存：配置修改、Java 修改与依赖模型变化都会让缓存失效。
 * 候选集合与输入前缀无关，补全时由平台负责前缀过滤。
 */
internal object AsyncExecutorPoolIndex {

    private val CACHE_KEY: Key<CachedValue<List<AsyncExecutorPool>>> =
        Key.create("lucky.httpclient.async.executor.pools")

    fun poolsOf(element: PsiElement): List<AsyncExecutorPool> {
        if (DumbService.isDumb(element.project)) {
            return emptyList()
        }
        val module = ModuleResolver.moduleOf(element) ?: return emptyList()
        return CachedValuesManager.getManager(module.project).getCachedValue(
            module,
            CACHE_KEY,
            CachedValueProvider<List<AsyncExecutorPool>> {
                CachedValueProvider.Result.create(
                    scan(module),
                    PsiModificationTracker.MODIFICATION_COUNT,
                    LuckyModificationTrackers.configFiles(module.project),
                    ProjectRootModificationTracker.getInstance(module.project)
                )
            },
            false
        )
    }

    private fun scan(module: Module): List<AsyncExecutorPool> {
        // 同一池名可能同时出现在配置与代码中，也可能在多个文件/多次注册：
        // 按名字合并所有定义与注册位置，供补全去重、跳转与悬停文档
        val merged = LinkedHashMap<String, MutableList<AsyncExecutorPool>>()
        for (pool in configPools(module) + codePools(module)) {
            merged.getOrPut(pool.name) { ArrayList() } += pool
        }
        return merged.map { (name, parts) ->
            AsyncExecutorPool(
                name = name,
                source = parts.first().source,
                definitions = parts.flatMap { it.definitions }
                    .distinctBy { it.file.path + ":" + it.keyOffset },
                registrations = parts.flatMap { it.registrations }.distinct()
            )
        }.sortedBy { it.name }
    }

    /** `lucky.http-client.thread-pool.alternative.<name>` 下的配置段。 */
    private fun configPools(module: Module): List<AsyncExecutorPool> {
        val model = SpringEnvironmentService.getInstance(module.project).modelFor(module)
        // 一个池有多个属性键（core-pool-size 等），按池名聚合它们的定义位置
        val byName = LinkedHashMap<String, MutableList<SpringPropertyDefinition>>()
        for (key in model.allKeys()) {
            val name = alternativePoolName(key) ?: continue
            byName.getOrPut(name) { ArrayList() } += model.definitionsOf(key)
        }
        return byName.map { (name, definitions) ->
            val distinct = definitions.distinctBy { it.file.path + ":" + it.keyOffset }
            AsyncExecutorPool(
                name = name,
                source = distinct.firstOrNull()?.fileName ?: "config",
                definitions = distinct
            )
        }
    }

    /**
     * 从扁平配置键中取出备用池名。
     *
     * 现行 starter 的 `HttpClientProxyObjectFactoryConfiguration#threadPool`
     * 对应 `lucky.http-client.thread-pool.alternative.<name>`；旧版字段名
     * `asyncThreadPool` 对应 `async-thread-pool`。Spring Boot 的宽松绑定允许
     * kebab/camel/下划线三种写法，这里规整段名后比较，并精确要求前三段，
     * 避免把其它 `alternative` 配置误当成线程池。
     */
    private fun alternativePoolName(key: String): String? {
        val parts = key.split('.')
        if (parts.size < 5) {
            return null
        }
        if (!parts[0].equals(LUCKY_PREFIX, ignoreCase = true)) {
            return null
        }
        if (normalizeSegment(parts[1]) != HTTP_CLIENT_SEGMENT) {
            return null
        }
        if (normalizeSegment(parts[2]) !in THREAD_POOL_SEGMENTS) {
            return null
        }
        if (normalizeSegment(parts[3]) != ALTERNATIVE_SEGMENT) {
            return null
        }
        return parts[4].takeIf { it.isNotEmpty() }
    }

    /** 宽松绑定：忽略大小写、`-` 与 `_` 后的段名。 */
    private fun normalizeSegment(segment: String): String =
        segment.replace("-", "").replace("_", "").lowercase()

    /** 代码中 `addAlternativeAsyncExecutor("name", ...)` 的调用点。 */
    private fun codePools(module: Module): List<AsyncExecutorPool> {
        val project = module.project
        val factory = JavaPsiFacade.getInstance(project)
            .findClass(FACTORY_FQN, GlobalSearchScope.allScope(project)) ?: return emptyList()
        val scope = GlobalSearchScope.projectScope(project)
        val result = ArrayList<AsyncExecutorPool>()
        for (method in factory.findMethodsByName(REGISTER_METHOD, false)) {
            val references = runCatching {
                ReferencesSearch.search(method, scope).findAll()
            }.getOrElse { emptyList() }
            for (reference in references) {
                val call = PsiTreeUtil.getParentOfType(
                    reference.element,
                    PsiMethodCallExpression::class.java
                ) ?: continue
                val argument = call.argumentList.expressions.firstOrNull() ?: continue
                val name = constantStringOf(argument) ?: continue
                val source = reference.element.containingFile?.name ?: "code"
                result += AsyncExecutorPool(name, source, registrations = listOf(argument))
            }
        }
        return result
    }

    /**
     * 字面量是否为 `addAlternativeAsyncExecutor("<name>", ...)` 的第一个参数。
     *
     * 注册调用的池名参数同样是池名的声明位置，重命名从这里发起时要与注解、
     * 配置键联动；判定同时要求方法属于工厂类，避免同名普通方法误命中。
     */
    fun isRegistrationArgument(literal: PsiLiteralExpression): Boolean {
        if (literal.value !is String) {
            return false
        }
        val call = PsiTreeUtil.getParentOfType(
            literal,
            PsiMethodCallExpression::class.java,
            false
        ) ?: return false
        if (call.argumentList.expressions.firstOrNull() !== literal) {
            return false
        }
        val method = call.resolveMethod() ?: return false
        return method.name == REGISTER_METHOD &&
            method.containingClass?.qualifiedName == FACTORY_FQN
    }

    /** 字符串字面量或可解析的编译期常量。 */
    private fun constantStringOf(expression: PsiExpression): String? {
        (expression as? PsiLiteralExpression)?.let {
            return (it.value as? String)?.takeIf { value -> value.isNotEmpty() }
        }
        val field = (expression as? PsiReferenceExpression)?.resolve() as? PsiField ?: return null
        // 常量字段优先读初始化器：注解/PSI 桥接下 computeConstantValue 可能返回 null
        (field.initializer as? PsiLiteralExpression)?.let {
            (it.value as? String)?.takeIf { value -> value.isNotEmpty() }?.let { value -> return value }
        }
        return (field.computeConstantValue() as? String)?.takeIf { it.isNotEmpty() }
    }

    private const val LUCKY_PREFIX = "lucky"

    private const val HTTP_CLIENT_SEGMENT = "httpclient"

    private const val ALTERNATIVE_SEGMENT = "alternative"

    /** `thread-pool`（现行）与 `async-thread-pool`（旧版字段名）的规整形式。 */
    private val THREAD_POOL_SEGMENTS = setOf("threadpool", "asyncthreadpool")

    private const val FACTORY_FQN =
        "com.luckyframework.httpclient.proxy.HttpClientProxyObjectFactory"

    private const val REGISTER_METHOD = "addAlternativeAsyncExecutor"
}
