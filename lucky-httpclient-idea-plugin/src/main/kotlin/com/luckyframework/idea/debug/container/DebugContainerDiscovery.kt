package com.luckyframework.idea.debug.container

import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.AnnotatedElementsSearch
import com.luckyframework.idea.spel.spring.SpringBeanModelBridge
import com.luckyframework.idea.spel.symbol.SpelRuntimeSymbols
import com.luckyframework.idea.std.StdHttpClientIndex

/** 一个可运行容器：模块自己声明了 Spring Boot 主类，且模块内有 Lucky 组件。 */
data class DiscoveredContainer(val moduleName: String, val mainClass: String)

/**
 * 列出项目中所有可运行的调试容器。
 *
 * 判定规则与 [DebugContainerService] 启动时一致：带 `@SpringBootApplication`
 * 且声明 public static main 方法，主类必须位于该模块自己的源码中（依赖模块里的
 * 主类不能代表当前模块启动）。除此之外，模块内必须存在**可调试内容**：Lucky
 * 组件（`@LuckyComponent` 组件或 `@StdHttpClient` 接口），或归属该模块的源码
 * Spring Bean——调试入口对普通 Bean 方法同样开放，只按 Lucky 组件过滤会让
 * 纯 Bean 模块（MyBatis Mapper、`@Service` 等）永远进不了容器栏，只能等运行过
 * 一次方法后由已创建容器补齐条目。没有任何可调试内容的普通 Spring Boot 模块
 * 不是本插件要调试的容器，不进入列表。一个模块有多个候选时只保留排序后的
 * 第一个，与启动时的默认主类保持一致。
 *
 * 扫描依赖索引，必须在读锁中调用；索引未就绪时返回 null，由调用方在智能模式
 * 结束后重试，不能把空结果当成「没有可运行容器」。
 */
object DebugContainerDiscovery {

    fun discover(project: Project): List<DiscoveredContainer>? {
        if (DumbService.isDumb(project)) {
            return null
        }
        val annotation = JavaPsiFacade.getInstance(project)
            .findClass(BootMainClassLocator.ANNOTATION, GlobalSearchScope.allScope(project))
            ?: return emptyList()
        val debuggableModules = debuggableModules(project)
        return AnnotatedElementsSearch.searchPsiClasses(annotation, GlobalSearchScope.projectScope(project))
            .findAll()
            .asSequence()
            .filter { it.isValid && it.qualifiedName != null }
            .filter { BootMainClassLocator.hasMainMethod(it) }
            .mapNotNull { psiClass ->
                val module = ModuleUtilCore.findModuleForPsiElement(psiClass) ?: return@mapNotNull null
                DiscoveredContainer(module.name, psiClass.qualifiedName!!)
            }
            .filter { it.moduleName in debuggableModules }
            .sortedWith(compareBy({ it.moduleName.lowercase() }, { it.mainClass }))
            .distinctBy { it.moduleName }
            .toList()
    }

    /**
     * 存在可调试内容的模块。
     *
     * 口径与导航页模块节点一致（Lucky 组件分组 ∪ 源码 Spring Bean 分组）：
     * 组件清单复用侧边栏的扫描结果（`@LuckyComponent` 及其元注解传播、
     * `@HttpRequest` 等接口注解）；`@StdHttpClient` 接口由独立索引提供；
     * 源码 Bean 走 [SpringBeanModelBridge]（Spring 模型 + 自建索引兜底）。
     */
    private fun debuggableModules(project: Project): Set<String> {
        val modules = HashSet<String>()
        val facade = JavaPsiFacade.getInstance(project)
        val scope = GlobalSearchScope.projectScope(project)
        for (component in SpelRuntimeSymbols.components(project)) {
            val psiClass = facade.findClass(component.className, scope) ?: continue
            ModuleUtilCore.findModuleForPsiElement(psiClass)?.let { modules += it.name }
        }
        for (entry in StdHttpClientIndex.getInstance(project).snapshot().entries) {
            ModuleUtilCore.findModuleForPsiElement(entry.clientClass)?.let { modules += it.name }
        }
        modules += sourceBeanModules(project, modules)
        return modules
    }

    /**
     * 拥有归属自身源码 Bean 的模块。
     *
     * 依赖 jar 里的框架 Bean（自动配置类）其声明 PSI 不属于任何模块，跨模块
     * 可见的依赖模块 Bean 归属另一个模块，都不算当前模块的可调试内容——与导航
     * 页按归属过滤源码 Bean 同源，否则框架 Bean 会让所有模块都误判成容器。
     * 已在 [known] 里的模块直接跳过，避免重复读取 Spring 模型。
     */
    private fun sourceBeanModules(project: Project, known: Set<String>): Set<String> {
        val found = LinkedHashSet<String>()
        for (module in ModuleManager.getInstance(project).modules) {
            if (module.name in known) {
                continue
            }
            val beans = runCatching { SpringBeanModelBridge.beansOfModule(module) }
                .onFailure { if (it is ProcessCanceledException) throw it }
                .getOrNull()
                ?: continue
            val ownsSourceBean = beans.asSequence()
                .mapNotNull { it.beanClass }
                .any { it.qualifiedName != null && ModuleUtilCore.findModuleForPsiElement(it) == module }
            if (ownsSourceBean) {
                found += module.name
            }
        }
        return found
    }
}
