package com.luckyframework.idea.spel.spring

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.Key
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiModificationTracker
import com.luckyframework.idea.debug.container.RuntimeBeansService
import com.luckyframework.idea.spel.activation.ModuleResolver
import javax.swing.Icon

/**
 * Spring Bean 模型中的一个 Bean。
 *
 * [name] 是主 Bean 名，[aliases] 是 `@Bean({"a", "b"})` 等声明的别名；
 * [beanClass] 是 Bean 的实际类型（`@Bean` 方法返回类型 / 组件类），
 * [declaration] 是声明 PSI（`@Bean` 方法、`@Component` 类或 XML 标签），
 * [icon] 是 Spring 插件给出的 Bean 图标（@Bean 方法/组件类/抽象 Bean 各不相同），
 * 补全文档与 Ctrl+Click 都指向 [declaration]。
 */
internal class SpringBeanDefinition(
    val name: String,
    val aliases: List<String>,
    val typeText: String?,
    val beanClass: PsiClass?,
    val declaration: PsiElement?,
    val fileName: String?,
    val icon: Icon?
) {
    /** 主名与别名都可以用于 `#{@name}` 引用。 */
    val names: List<String>
        get() = if (aliases.isEmpty()) listOf(name) else listOf(name) + aliases
}

/**
 * Spring 插件 Bean 模型桥接（可选 Ultimate 能力）。
 *
 * 直接 API 调用放在 [SpringBeanModelAccessImpl]：本类只持有中性接口
 * [SpringBeanModelAccess]，Spring 插件缺失时不会请求该服务，实现类也就
 * 不会加载，社区版因此不会触发 [NoClassDefFoundError]。
 *
 * 相比内置的「类名首字母小写 + Impl」启发式，官方模型能识别：
 * `@Bean` 方法名、`@Bean("name")`/`@Bean(name = {...})`、`@Component("name")`、
 * 别名集合与 XML Bean，并能拿到真实的 Bean 类型与声明 PSI。
 *
 * 返回值约定：`null` 表示桥接不可用或无法给出任何 Bean（没有 Spring 插件、
 * 模块没有 Spring 模型、dumb mode、读取失败），调用方应回退内置启发式；
 * 非空列表是模型与兜底索引的合并结果。空列表不会从这里返回。
 */
internal object SpringBeanModelBridge {

    private const val SPRING_PLUGIN_ID = "com.intellij.spring"

    /**
     * Spring 插件存在时才向平台请求实现服务：实现类直接引用
     * `com.intellij.spring.*`，社区版不会触碰它。
     */
    private val access: SpringBeanModelAccess? by lazy {
        if (PluginManagerCore.getPlugin(PluginId.getId(SPRING_PLUGIN_ID)) == null) {
            return@lazy null
        }
        runCatching { service<SpringBeanModelAccess>() }.getOrNull()
    }

    /** 按模块缓存的 Spring 模型扁平化结果：只保存成功读取到的非空模型。 */
    private class SpringModelEntry(
        val beans: List<SpringBeanDefinition>,
        val stamp: Long
    )

    /**
     * 缓存放模块的 user data 而不是静态 Map：模块被卸载后条目随模块一起释放，
     * 不会在插件类加载器里长期持有 `Module` 引用。
     */
    private val modelKey: Key<SpringModelEntry> = Key.create("lucky.spring.bean.model")

    /** Spring 插件可用时才尝试桥接；单个模块的读取失败在 [beansOf] 内转为 null。 */
    val isAvailable: Boolean
        get() = access != null

    /** 当前元素所属模块的全部 Bean；null 表示桥接不可用。 */
    fun beans(anchor: PsiElement?): List<SpringBeanDefinition>? {
        val module = moduleOf(anchor) ?: return null
        return beansOf(module)
    }

    /**
     * 指定模块的全部 Bean（Spring 模型 + 兜底索引，再按运行期清单校正）。
     *
     * 导航树的 Spring Beans 分组按模块直接拉取，没有 PSI 锚点；
     * null 表示没有任何可见 Bean。容器就绪时运行期数据覆盖静态结果，
     * 见 [withRuntimeCorrection]。
     */
    fun beansOfModule(module: Module): List<SpringBeanDefinition>? =
        withRuntimeCorrection(module, beansOf(module))

    /**
     * 兜底索引是否可见 Bean：导航骨架的轻量探针，只查索引，不触发
     * Spring 模型的重扫描；探针为真不代表一定有 Bean。
     */
    fun hasIndexBeans(module: Module): Boolean =
        runCatching { fallbackBeansOf(module).isNotEmpty() }.getOrDefault(false)

    /**
     * 运行期清单对静态 PSI 扫描的校正：真实容器数据覆盖静态结果。
     *
     * - 静态 Bean 的名字（主名或任一别名）出现在运行期清单里才保留：
     *   声明 PSI 更清晰，方法清单仍按声明类型展示；
     * - 容器里没有的静态 Bean（条件注解未生效、未被扫描等）剔除；
     * - 静态扫不到的运行期 Bean（starter 自动配置等）按类型 FQCN 反查
     *   PSI 补充；类型缺失或解析不到的条目跳过。
     *
     * [runtime] 为 null（容器未启动或清单不可得）时原样返回静态结果；
     * 合并后为空按本对象约定返回 null。
     */
    private fun withRuntimeCorrection(
        module: Module,
        static: List<SpringBeanDefinition>?
    ): List<SpringBeanDefinition>? {
        val runtime = RuntimeBeansService.getInstance(module.project).beans(module.name) ?: return static
        val runtimeNames = HashSet<String>()
        runtime.forEach { bean ->
            runtimeNames += bean.name
            runtimeNames += bean.aliases
        }
        val kept = static.orEmpty().filter { bean -> bean.names.any { it in runtimeNames } }
        val keptNames = HashSet<String>()
        kept.forEach { bean -> keptNames += bean.names }
        val facade = JavaPsiFacade.getInstance(module.project)
        val scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module, true)
        val extra = runtime
            .filter { bean -> bean.name !in keptNames && bean.aliases.none { it in keptNames } }
            .mapNotNull { bean ->
                val fqn = bean.typeFqn ?: return@mapNotNull null
                val psiClass = runCatching { facade.findClass(fqn, scope) }.getOrNull()
                    ?: return@mapNotNull null
                SpringBeanDefinition(
                    name = bean.name,
                    aliases = bean.aliases.filter { it != bean.name },
                    typeText = fqn,
                    beanClass = psiClass,
                    declaration = psiClass,
                    fileName = psiClass.containingFile?.name,
                    icon = null
                )
            }
        return (kept + extra).ifEmpty { null }
    }

    /**
     * Spring 插件对 Bean 声明给出的图标；桥接不可用（社区版）时返回 null，
     * 由调用方回退平台图标。
     */
    fun beanIcon(beanClass: PsiClass?, declaration: PsiElement?): Icon? =
        access?.let { runCatching { it.iconOf(beanClass, declaration) }.getOrNull() }

    /** 按主名或别名查找 Bean。 */
    fun bean(anchor: PsiElement?, name: String): SpringBeanDefinition? {
        if (name.isBlank()) {
            return null
        }
        return beans(anchor)?.firstOrNull { name == it.name || name in it.aliases }
    }

    /**
     * 名字匹配的 Bean 声明类；null 表示桥接不可用。
     *
     * `@Bean` 方法的声明 PSI 是方法本身，类型来自 `getBeanClass()`；
     * 只有拿不到 Bean 类型时才退回声明 PSI 中的类。
     */
    fun beanClasses(anchor: PsiElement?, name: String): List<PsiClass>? {
        val matched = beans(anchor)?.filter { name == it.name || name in it.aliases } ?: return null
        return matched
            .mapNotNull { it.beanClass ?: it.declaration as? PsiClass }
            .distinctBy { it.qualifiedName }
    }

    /**
     * 当前元素所属模块；跨模块的 YAML/Java 文本都以所在模块的模型为准。
     *
     * 不能用 `ModuleUtilCore.findModuleForPsiElement`：它依赖 ProjectFileIndex，
     * 文件刚打开、索引尚未就绪时会返回 null，导致 Bean 查找退化为类名猜测；
     * [ModuleResolver] 只读模块模型与内容根，任何线程与索引阶段都稳定。
     */
    fun moduleOf(anchor: PsiElement?): Module? =
        anchor?.let { runCatching { ModuleResolver.moduleOf(it) }.getOrNull() }

    /**
     * Spring 模型是首选来源；Lucky 组件与 `@Bean` 方法索引按运行期规则补充。
     *
     * Lucky 的 `@HttpClient`/`@LuckyComponent` 接口由
     * `ImportBeanDefinitionRegistrar` 注册，`@Bean` 方法名/自定义名也无法由
     * 类名反推，官方模型都可能暂时看不到：Spring 模型没有的名字由兜底索引
     * 补充，已有同名 Bean 时不重复添加；没有 Spring 插件时也返回兜底结果，
     * 让 `@Bean` 检查与补全在社区版同样可用。
     *
     * 返回值约定：`null` 表示模型与兜底索引都无法给出任何 Bean，调用方可以
     * 回退类名启发式；空列表不在这里出现。
     */
    private fun beansOf(module: Module): List<SpringBeanDefinition>? {
        val springBeans = springBeansOf(module)
        val fallbackBeans = fallbackBeansOf(module)
        if (springBeans == null) {
            // Spring 模型暂时不可判定（未建模/读取失败）：兜底索引仍是可用的
            // 解析目标，模型就绪后下一次访问重新合并
            return fallbackBeans.ifEmpty { null }
        }
        return merge(springBeans, fallbackBeans)
    }

    private fun fallbackBeansOf(module: Module): List<SpringBeanDefinition> =
        merge(LuckyBeanIndex.beansOf(module), SpringBeanConfigIndex.beansOf(module))

    /** 主来源优先；补充来源只添加主名与别名都不冲突的 Bean。 */
    private fun merge(
        primary: List<SpringBeanDefinition>,
        extra: List<SpringBeanDefinition>
    ): List<SpringBeanDefinition> {
        if (extra.isEmpty()) {
            return primary
        }
        val names = primary.flatMapTo(HashSet()) { it.names }
        return primary + extra.filter { bean -> bean.names.none { it in names } }
    }

    /**
     * Spring 模型的扁平化结果，按 PSI 版本缓存。
     *
     * 只缓存成功读取到的非空模型：项目刚打开时模型可能暂时为空，若把空结果
     * 也缓存住，`@Bean` 名字会在整个会话里被误报为未解析，直到用户编辑触发
     * PSI 计数变化；空结果直接返回 null，下一次访问重新读取模型。
     */
    private fun springBeansOf(module: Module): List<SpringBeanDefinition>? {
        val access = access ?: return null
        if (DumbService.isDumb(module.project)) {
            return null
        }
        val stamp = PsiModificationTracker.getInstance(module.project).modificationCount
        val cached = module.getUserData(modelKey)
        if (cached != null && cached.stamp == stamp) {
            return cached.beans
        }
        val beans = runCatching { access.beans(module) }.getOrNull() ?: return null
        if (beans.isEmpty()) {
            return null
        }
        module.putUserData(modelKey, SpringModelEntry(beans, stamp))
        return beans
    }
}
