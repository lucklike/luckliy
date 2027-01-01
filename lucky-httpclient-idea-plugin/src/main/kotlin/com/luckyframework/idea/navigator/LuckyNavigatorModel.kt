package com.luckyframework.idea.navigator

import com.intellij.facet.FacetManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocCommentOwner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiType
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.search.GlobalSearchScope
import com.luckyframework.idea.LuckyApiMethods
import com.luckyframework.idea.debug.container.RuntimeBeansService
import com.luckyframework.idea.spel.settings.LuckyHttpClientSettings
import com.luckyframework.idea.spel.symbol.SpelRuntimeSymbols
import com.luckyframework.idea.spel.symbol.SpelSymbol
import com.luckyframework.idea.spel.symbol.SpelSymbolKind
import com.luckyframework.idea.spel.spring.SpringBeanModelBridge
import com.luckyframework.idea.std.StdHttpClientIndex

/**
 * 内置分组的兜底标题与优先级。
 *
 * 展示分组以 `@LuckyComponent#group` 为准，优先级以 `@LuckyComponent#priority` 为准；
 * 只有旧版本注解未提供这些属性时才回退到这里。声明顺序与兜底优先级保持一致。
 */
enum class LuckyGroupKind(val title: String, val priority: Double) {
    STD_CLIENT("std", 0.0),
    API("httpclient", 1.0),
    DATABASE("db", 2.0),
    FUNCTION("function", 3.0),
    CONFIG("config", 4.0),
    SUPPORT("support", 5.0),
    OTHER("other", 6.0),

    /** Spring 容器 Bean；业务与框架分组共用该类型，标题与优先级见构建常量。 */
    SPRING_BEAN("spring", 7.0)
}

/**
 * 容器节点类型：项目模块、外部库容器、外部库中的单个依赖包，
 * 或 Spring Bean 顶层容器。
 *
 * [LIBRARY] 是固定的「External Libraries」节点，[JAR] 是它下面的
 * 单个依赖库（通常是一个三方 jar），按库名区分组件来源。
 * [SPRING_BEANS] 是固定的「spring components」节点，挂在各自拥有 Bean 的
 * 模块节点之下（子项目有自己的容器，不与父项目混放），
 * 容器自带分组/组件（内部不再有模块文件夹）。
 */
enum class LuckyProjectKind { MODULE, LIBRARY, JAR, SPRING_BEANS }

/** 顶层节点清单：项目模块按名称排序（Spring Beans 容器嵌套在对应模块之下），外部依赖库固定排在最后。 */
data class LuckyNavigatorModel(val projects: List<LuckyProjectNode>) {

    /**
     * 导航栏展示内容的语义签名。
     *
     * 只包含分组、包、组件与条目文本，不包含 PSI 对象：PSI 重解析或结构计数
     * 抖动但可见内容未变时，签名一致，导航栏可以跳过整棵树的重建。
     */
    fun contentSignature(): String = buildString(512) {
        for (project in projects) {
            appendProject(project)
        }
    }

    private fun StringBuilder.appendProject(node: LuckyProjectNode) {
        append('P').append(node.name).append('\u0001').append(node.kind)
        // 懒加载容器：未推导的分组层与来源清单参与签名，推导后签名必变
        if (node.unloaded || node.pending.isNotEmpty()) {
            append('\u0001').append("S").append(node.pending.size)
            node.pending.forEach { append('\u0003').append(it.className) }
        }
        append('\u0002')
        for (group in node.groups) {
            append('G').append(group.kind).append('\u0001')
                .append(group.title).append('\u0001')
                .append(group.priority).append('\u0002')
            if (group.unloaded) {
                append('U').append(group.sources.size).append('\u0002')
                group.sources.forEach { append('\u0003').append(it.className) }
                continue
            }
            for (pkg in group.packages) {
                append('K').append(pkg.name).append('\u0002')
                if (pkg.unloaded) {
                    append('U').append(pkg.sources.size).append('\u0002')
                    pkg.sources.forEach { append('\u0003').append(it.className) }
                    continue
                }
                for (component in pkg.components) {
                    append('C').append(component.qualifiedName).append('\u0001')
                        .append(component.title).append('\u0001')
                        .append(component.subtitle ?: "\u0000").append('\u0001')
                        .append(component.baseUrl?.text ?: "\u0000").append('\u0001')
                        .append(component.comment?.text ?: "\u0000").append('\u0001')
                        .append(component.beanName ?: "\u0000").append('\u0002')
                    // 未展开组件：只签名字段，方法层不参与比较
                    if (component.unloaded) {
                        append('U').append('\u0002')
                        continue
                    }
                    for (item in component.items) {
                        append('I').append(item.name).append('\u0001')
                            .append(item.subtitle ?: "\u0000").append('\u0001')
                            .append(item.comment?.text ?: "\u0000").append('\u0001')
                        when (item) {
                            is LuckyItemNode.Api -> append(item.httpMethod ?: "\u0000")
                                .append('\u0001').append(item.signature ?: "\u0000")
                                .append('\u0001').append(item.path?.text ?: "\u0000")
                                .append('\u0001').append(item.declaredIn ?: "\u0000")
                            is LuckyItemNode.Function -> append('F')
                        }
                        append('\u0002')
                    }
                }
            }
        }
        for (child in node.children) {
            appendProject(child)
        }
    }
}

/**
 * 一个容器节点下的完整树。
 *
 * [kind] 区分项目模块、外部库与依赖包：项目模块按内容根目录嵌套，
 * 依赖 jar 中的 Lucky 组件（框架内置 API/函数以及三方扩展）先归入
 * 「External Libraries」，再按 jar 分节点，不和当前项目的源码混在一起。
 * [children] 是嵌套的子模块或子依赖库。
 * [pending] 是尚未推导成组的组件来源：懒加载模式下模块、外部库 jar 与
 * Spring Beans 容器构建时只挂来源清单，分组/包/组件的分层推导推迟到
 * 用户展开节点时（见 [LuckyNavigatorModelBuilder.deriveContainer]）。
 * [unloaded] 标记该容器的分组层尚未构建；推导完成后为 false。
 */
data class LuckyProjectNode internal constructor(
    val name: String,
    val groups: List<LuckyGroupNode>,
    val kind: LuckyProjectKind = LuckyProjectKind.MODULE,
    val children: List<LuckyProjectNode> = emptyList(),
    internal val pending: List<LuckyNavigatorModelBuilder.LuckySource> = emptyList(),
    internal val unloaded: Boolean = false
) {

    /** 该节点自身分组下的组件数（未推导分组按来源清单计数）。 */
    val ownComponentCount: Int get() = groups.sumOf { it.componentCount }

    /** 该节点及全部子节点下的组件总数（含懒加载待推导的来源），用于行内计数。 */
    val componentCount: Int get() = ownComponentCount + pending.size + children.sumOf { it.componentCount }
}

/**
 * 一个分组，按包名再分一级，组件行展示在包节点下。
 *
 * [title] 是文件夹名称，来自组件注解的 `group`；[priority] 越小越靠前，
 * 来自组件注解的 `priority`（同一组取组内最小值）。[kind] 只作为无法读取
 * 注解属性时的兜底类型和组件项渲染依据，不代表显示名称。
 * [unloaded] 为真时 [sources] 是该分组的组件来源、[packages] 尚未拆分，
 * 展开分组时才推导包层级（见 [LuckyNavigatorModelBuilder.derivePackages]）。
 */
data class LuckyGroupNode internal constructor(
    val kind: LuckyGroupKind,
    val packages: List<LuckyPackageNode>,
    val title: String = kind.title,
    val priority: Double = kind.priority,
    internal val sources: List<LuckyNavigatorModelBuilder.LuckySource> = emptyList(),
    internal val unloaded: Boolean = false
) {

    /** 分组下的全部组件；需要平铺列表的调用方直接使用。 */
    val components: List<LuckyComponentNode> get() = packages.flatMap { it.components }

    /** 分组下的组件总数（未推导包层级时按来源清单计数）。 */
    val componentCount: Int
        get() = if (unloaded) sources.size else packages.sumOf { it.componentCount }
}

/**
 * 分组内的包节点：[name] 是完整包名，无包声明的组件统一使用「默认包」。
 * [unloaded] 为真时 [sources] 是包内组件来源、组件行尚未构建，
 * 展开包时才产出组件行（见 [LuckyNavigatorModelBuilder.loadPackageRows]）。
 */
data class LuckyPackageNode internal constructor(
    val name: String,
    val components: List<LuckyComponentNode>,
    internal val sources: List<LuckyNavigatorModelBuilder.LuckySource> = emptyList(),
    internal val unloaded: Boolean = false
) {

    /** 包内组件总数（组件行未构建时按来源清单计数）。 */
    val componentCount: Int get() = if (unloaded) sources.size else components.size
}

/**
 * 一个 Lucky 组件或 Spring Bean。
 *
 * [subtitle] 是行内副文本：HTTP 接口写类级 baseUrl，Bean 写主 Bean 名，
 * 其余组件写包名，让同一分组内的组件仍然可区分。[baseUrl] 是同一 URL 的富文本版本
 * （SpEL 着色、`${...}` 折叠、悬停文档与点击跳转），非 HTTP 组件为 null。
 * [comment] 是类声明上的注释，与接口方法注释共用折叠展示逻辑。
 * [beanName] 非空时该节点是容器真实单例（invokeMode=bean）；[icon] 是
 * Spring 插件给出的 Bean 图标，社区版为 null 由视图层回退。
 * [unloaded] 为真时该行只推导到组件层，方法/函数项尚未收集，
 * 展开组件才补全（见 [LuckyNavigatorModelBuilder.loadComponentItems]）；
 * [source] 保留构建来源，供补全时复用同一建模口径。
 */
data class LuckyComponentNode internal constructor(
    val title: String,
    val qualifiedName: String,
    val subtitle: String?,
    val psiClass: PsiClass,
    val items: List<LuckyItemNode>,
    val baseUrl: LuckyPathPresentation? = null,
    val comment: LuckyComment? = null,
    val beanName: String? = null,
    val icon: javax.swing.Icon? = null,
    internal val unloaded: Boolean = false,
    internal val source: LuckyNavigatorModelBuilder.LuckySource? = null
)

/**
 * 组件或方法行尾的注释预览。
 *
 * [key] 由声明本身生成（类全限定名，或类全限定名 + 方法名 + 参数类型），
 * 与源码位置无关，重建模型后也不会变化，供视图层记忆折叠状态；[text]
 * 已归一化为单行文本。
 */
data class LuckyComment(val key: String, val text: String)

/** 组件展开后的接口方法或函数。 */
sealed class LuckyItemNode {

    abstract val name: String

    abstract val subtitle: String?

    abstract val element: PsiElement

    /** 方法注释；没有注释时为 null，行内不展示任何标记。 */
    abstract val comment: LuckyComment?

    /**
     * 接口方法：[httpMethod] 为 GET/POST 等，未声明时为 null。
     *
     * HTTP 方法用 [subtitle] 展示路径；[path] 是同一路径的富文本版本
     * （SpEL 着色、`${...}` 折叠、悬停文档与点击跳转）。非 HTTP 方法用
     * [signature] 展示完整签名，避免大量重载方法在树中无法区分。
     *
     * [ownerClass] 是展示该方法的组件类：方法可能声明在父接口/父类中，
     * 调试目标、baseUrl 与 YAML 配置都要回到组件类而不是声明类。
     * [declaredIn] 是继承方法的声明类简称，用于行内标注来源；自身声明的
     * 方法为 null。[beanName] 从所属组件继承：非空时调试页按容器单例执行。
     * [icon] 是方法行在编辑器 gutter 上的 Spring / Mybatis 标记图标
     * （Spring 优先，见 [LuckyGutterIcons]），建模时在 read action 中采集；
     * 两类标记都没有时为 null，视图层回退通用方法图标。
     */
    data class Api(
        override val name: String,
        val httpMethod: String?,
        override val subtitle: String?,
        val signature: String?,
        override val element: PsiElement,
        val ownerClass: PsiClass? = null,
        val path: LuckyPathPresentation? = null,
        val declaredIn: String? = null,
        override val comment: LuckyComment? = null,
        val beanName: String? = null,
        val icon: javax.swing.Icon? = null
    ) : LuckyItemNode()

    /** SpEL 函数：灰色文字是方法签名或返回类型。[icon] 规则同 [Api.icon]。 */
    data class Function(
        override val name: String,
        override val subtitle: String?,
        override val element: PsiElement,
        override val comment: LuckyComment? = null,
        val icon: javax.swing.Icon? = null
    ) : LuckyItemNode()
}

/**
 * 侧边栏模型的构建器。
 *
 * 组件来源三路并集（与补全、检查同源，避免同一份代码在不同能力里清单不一致）：
 *
 * 1. `@LuckyComponent` 类：来自 [SpelRuntimeSymbols]，按注解的 `group` 分组；
 * 2. `@StdHttpClient` 接口：来自 [StdHttpClientIndex] 快照，注解未提供分组时兜底到 std；
 * 3. 注册的函数类：来自 [SpelRuntimeSymbols] 的函数清单，注解未提供分组时兜底到 function。
 *
 * 项目源码组件按所属模块分组，模块按内容根目录的嵌套关系组成层级；依赖
 * jar 中的组件归入 [EXTERNAL_LIBRARIES]，再按依赖库（jar）分类。没有任何
 * Lucky 组件且没有可见子节点的模块/依赖包不展示。
 *
 * 扫描必须在 read action 中执行；dumb 模式或插件关闭时返回空模型。
 */
class LuckyNavigatorModelBuilder {

    /**
     * 单个库类读取失败不能影响整棵导航树。
     *
     * 附件 sources 后，库方法访问 `navigationElement` 会触发 IDE 读取
     * sources.jar 中的源码内容；持久化 VFS 的个别记录损坏时会抛
     * `InvalidRecordIdException`。这里按组件隔离异常，只跳过坏节点。
     */
    private val logger = Logger.getInstance(LuckyNavigatorModelBuilder::class.java)

    /**
     * 启动模块名 → 已构建的源码 Bean 组件；增量构建时未脏模块直接复用，
     * 避免每次刷新都重建整个 Spring Beans 容器的方法/注释清单。
     * 全量构建（dirtyModules 为 null）时清空重建。
     */
    private val springBeanComponents = HashMap<String, List<LuckyComponentNode>>()

    /**
     * 模块名 → 上次扫描出的源码 Bean 来源清单（懒加载骨架复用）：
     * 有缓存的容器展开时纯推导即可，不再触碰 Spring 模型。
     */
    private val springBeanSources = HashMap<String, List<LuckySource>>()

    /** 上次容器扫描发现的框架 Bean：库名 → 来源清单，骨架挂进外部库 jar。 */
    private val frameworkBeanJars = LinkedHashMap<String, List<LuckySource>>()

    /**
     * 一个 Bean 声明。同一实现类可以注册多个 Bean（`@Bean` 方法、多名字），
     * 所以 Bean 项以 类全限定名+主名 去重，[beanName] 决定运行期 getBean 的目标；
     * 非 Bean 来源该字段为 null。
     *
     * [className] 是构建时就读出的全限定名字符串：懒加载骨架的分组/包/组件行
     * 推导只消费该字符串，在 EDT 上执行也不会触碰 PSI。
     */
    internal class LuckySource(
        val psiClass: PsiClass,
        val kind: LuckyGroupKind,
        val type: String,
        val group: String,
        val priority: Double,
        val beanName: String? = null,
        val beanIcon: javax.swing.Icon? = null,
        /** 框架 Bean 只展示自身声明的浅层方法清单，跳过 HTTP 探测与注释读取。 */
        val shallowBeanItems: Boolean = false,
        val className: String = psiClass.qualifiedName ?: psiClass.name ?: ""
    )

    /**
     * 构建导航模型。
     *
     * [previous] 与 [dirtyModules] 用于声明修改后的增量构建：只有脏模块
     * （直接包含变更文件，或子模块脏的父模块）重新构建，其余模块直接复用
     * 上一次的节点，避免整棵树的组件/包分组与 PSI 查找重复执行。
     * [dirtyModules] 为 null 时执行全量构建（首次、配置/根变化、手动刷新）。
     */
    fun build(
        project: Project,
        previous: LuckyNavigatorModel? = null,
        dirtyModules: Set<String>? = null
    ): LuckyNavigatorModel {
        if (!LuckyHttpClientSettings.getInstance().isEnabled || DumbService.isDumb(project)) {
            return LuckyNavigatorModel(emptyList())
        }
        val sources = LinkedHashMap<String, LuckySource>()
        collectComponents(project, sources)
        collectStdClients(project, sources)
        collectFunctionClasses(project, sources)
        // Spring Bean 容器挂在各自模块节点之下（子项目有自己的容器）：
        // Lucky 组件在自己的分组里展示，不再重复进 Spring Beans 容器；
        // 类在依赖 jar 里的框架 Bean 另按 jar 归入 External Libraries，不混进模块容器
        val beanSplit = runCatching { springBeanNodes(project, dirtyModules, sources.keys) }
            .onFailure {
                if (it is ProcessCanceledException) throw it
                logger.warn("Cannot build the Spring Beans nodes", it)
            }
            .getOrNull()
        val beanModuleComponents = beanSplit?.moduleBeans.orEmpty()
        val beanJarSources = beanSplit?.libraryJars.orEmpty()
        if (sources.isEmpty() && beanModuleComponents.isEmpty() && beanJarSources.isEmpty()) {
            return LuckyNavigatorModel(emptyList())
        }

        val (librarySources, moduleSources) = sources.values
            .partition { isLibraryClass(project, it.psiClass) }
        val previousByName = if (previous != null && dirtyModules != null) {
            projectNodesByName(previous)
        } else {
            emptyMap()
        }
        val nodes = ArrayList<LuckyProjectNode>()
        val moduleTree = if (moduleSources.isNotEmpty() || beanModuleComponents.isNotEmpty()) {
            moduleNodes(project, moduleSources, previousByName, dirtyModules, beanModuleComponents)
        } else {
            emptyList()
        }
        nodes += moduleTree
        if (librarySources.isNotEmpty() || beanJarSources.isNotEmpty()) {
            // 外部库懒加载：jar 节点只带来源清单，内容等用户展开时再构建。
            // 已加载完且本轮没有框架 Bean 变化的 jar 直接复用（依赖 jar 只读，
            // 全量刷新也不丢已展开内容；Bean 清单随容器启停变化时才重置）
            val previousLibrary = previous?.projects
                ?.firstOrNull { it.kind == LuckyProjectKind.LIBRARY }
            nodes += externalLibrariesNode(project, librarySources, beanJarSources, previousLibrary)
        }
        return LuckyNavigatorModel(nodes)
    }

    /**
     * 懒加载骨架：初始只产出模块层级与「哪里可能有内容」。
     *
     * 与 [build] 共享三路组件来源与库/源码划分，但只把来源清单挂进
     * [LuckyProjectNode.pending]：分组/包/组件层一律等视图层按展开事件
     * 逐层调用 [deriveContainer]、[derivePackages]、[loadPackageRows]、
     * [loadComponentItems] 推导；Spring Bean 清单整体推迟到容器展开
     * （[loadSpringBeanSources]），骨架只用廉价探针判断容器节点是否展示。
     * 未脏模块直接复用 [previous] 的已加载子树；必须在 read action 中调用。
     */
    fun buildSkeleton(
        project: Project,
        previous: LuckyNavigatorModel? = null,
        dirtyModules: Set<String>? = null
    ): LuckyNavigatorModel {
        if (!LuckyHttpClientSettings.getInstance().isEnabled || DumbService.isDumb(project)) {
            return LuckyNavigatorModel(emptyList())
        }
        val sources = LinkedHashMap<String, LuckySource>()
        collectComponents(project, sources)
        collectStdClients(project, sources)
        collectFunctionClasses(project, sources)
        val (librarySources, moduleSources) = sources.values
            .partition { isLibraryClass(project, it.psiClass) }
        val previousByName = if (previous != null && dirtyModules != null) {
            projectNodesByName(previous)
        } else {
            emptyMap()
        }
        val nodes = ArrayList<LuckyProjectNode>()
        nodes += skeletonModuleNodes(project, moduleSources, previousByName, dirtyModules, sources.keys)
        // 框架 Bean 的 jar 分组只在容器扫描过之后可见：骨架直接复用上次扫描缓存，
        // 不再触发 Spring 模型读取；未扫过的外部库 jar 保持纯来源清单
        if (librarySources.isNotEmpty() || frameworkBeanJars.isNotEmpty()) {
            val previousLibrary = previous?.projects
                ?.firstOrNull { it.kind == LuckyProjectKind.LIBRARY }
            nodes += externalLibrariesNode(
                project,
                librarySources,
                frameworkBeanJars.map { it.key to it.value },
                previousLibrary
            )
        }
        return LuckyNavigatorModel(nodes)
    }

    /**
     * 懒加载骨架的模块树：结构与 [moduleNodes] 一致，节点只挂来源清单。
     *
     * 模块自身即使没有 Lucky 组件，只要 Spring 探针为真也要保留（容器
     * 挂在它下面）；探针只查兜底索引 / Spring facet / 运行期容器，
     * 不做 Spring 模型扫描。
     */
    private fun skeletonModuleNodes(
        project: Project,
        sources: List<LuckySource>,
        previousByName: Map<String, LuckyProjectNode>,
        dirtyModules: Set<String>?,
        luckyNames: Set<String>
    ): List<LuckyProjectNode> {
        val byModule = sources.groupBy { moduleNameOf(project, it.psiClass) }
        val modules = ModuleManager.getInstance(project).modules
        val moduleNames = modules.map { it.name }
        val locations = modules.mapNotNull { module ->
            ModuleRootManager.getInstance(module).contentRoots.firstOrNull()
                ?.let { LuckyModuleLocation(module.name, it.path) }
        }
        val parentOf = moduleParentsOf(locations)
        val childrenOf = parentOf.entries.groupBy({ it.value }, { it.key })
        val topLevel = LinkedHashSet<String>()
        topLevel += moduleNames.filter { it !in parentOf }
        // 没有内容根的源码模块（极少见）无法参与嵌套，作为顶层节点处理
        topLevel += byModule.keys.filter { name -> locations.none { it.name == name } }

        fun subtreeDirty(name: String, seen: MutableSet<String>): Boolean {
            if (!seen.add(name)) {
                return false
            }
            if (name in dirtyModules.orEmpty()) {
                return true
            }
            return childrenOf[name].orEmpty().any { subtreeDirty(it, seen) }
        }

        val probed = HashMap<String, Boolean>()
        /** 骨架阶段该模块是否可能出现 Bean（决定是否展示容器节点）。 */
        fun mayHaveBeans(name: String): Boolean = probed.getOrPut(name) {
            if (springBeanSources[name]?.isNotEmpty() == true) {
                return@getOrPut true
            }
            val module = modules.firstOrNull { it.name == name } ?: return@getOrPut false
            runCatching {
                SpringBeanModelBridge.hasIndexBeans(module) ||
                    FacetManager.getInstance(module).allFacets.any {
                        it.type.getStringId() == SPRING_FACET_ID
                    } ||
                    RuntimeBeansService.getInstance(project).beans(module.name) != null
            }.getOrDefault(false)
        }

        val visited = HashSet<String>()
        fun nodeOf(name: String): LuckyProjectNode? {
            if (!visited.add(name)) {
                return null
            }
            if (dirtyModules != null && !subtreeDirty(name, HashSet())) {
                previousByName[name]?.let { return it }
            }
            val children = childrenOf[name].orEmpty()
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
                .mapNotNull { nodeOf(it) }
            val pending = byModule[name].orEmpty()
            val beanContainer = springBeanContainerSkeleton(name, mayHaveBeans(name))
            val node = LuckyProjectNode(
                name,
                emptyList(),
                LuckyProjectKind.MODULE,
                children + listOfNotNull(beanContainer),
                pending,
                unloaded = true
            )
            return node.takeIf { it.componentCount > 0 }
        }

        return topLevel.sortedWith(String.CASE_INSENSITIVE_ORDER).mapNotNull { nodeOf(it) }
    }

    /**
     * Spring Beans 容器的骨架节点：只带缓存来源（推导过）或空清单（待扫描）。
     *
     * 扫描结果按模块缓存在构建器里；本轮已扫过则把来源直接挂进
     * [LuckyProjectNode.pending]，容器展开纯推导；没扫过但探针为真时
     * 容器仍需展示，展开时调用 [loadSpringBeanSources] 补扫。
     */
    private fun springBeanContainerSkeleton(moduleName: String, hasBeans: Boolean): LuckyProjectNode? {
        val cached = springBeanSources[moduleName]
        if (cached != null && cached.isNotEmpty()) {
            return LuckyProjectNode(
                SPRING_BEANS, emptyList(), LuckyProjectKind.SPRING_BEANS,
                emptyList(), cached, unloaded = true
            )
        }
        if (!hasBeans) {
            return null
        }
        return LuckyProjectNode(
            SPRING_BEANS, emptyList(), LuckyProjectKind.SPRING_BEANS,
            emptyList(), emptyList(), unloaded = true
        )
    }

    /**
     * 按全限定名构建单个组件节点。
     *
     * 收藏页展开组件收藏时复用与导航树相同的组件建模（方法收集、HTTP 方法
     * 与路径解析、注释），保证两处展示一致。必须在 read action 中调用；插件
     * 关闭、dumb 模式、类不存在或组件构建失败时返回 null。
     */
    fun buildComponent(project: Project, className: String): LuckyComponentNode? {
        if (!LuckyHttpClientSettings.getInstance().isEnabled || DumbService.isDumb(project)) {
            return null
        }
        val psiClass = findClass(project, className) ?: return null
        // 类型决定条目收集范围（API/DATABASE 取方法，FUNCTION 取注册函数）；
        // 找不到元数据时按混合组件处理，与全量构建的兜底一致
        val type = SpelRuntimeSymbols.components(project)
            .firstOrNull { it.className == className }
            ?.type
            ?: ""
        return runCatching { componentNode(project, psiClass, type) }
            .onFailure {
                // 取消信号必须继续向上传播，不能当成构建失败吞掉
                if (it is ProcessCanceledException) throw it
                logger.warn("Cannot build the Lucky component node $className", it)
            }
            .getOrNull()
    }

    /** 把模型里的模块节点按名称展开成索引，供增量构建复用。 */
    private fun projectNodesByName(model: LuckyNavigatorModel): Map<String, LuckyProjectNode> {
        val result = LinkedHashMap<String, LuckyProjectNode>()
        fun visit(node: LuckyProjectNode) {
            // Spring Beans 容器按模块级组件缓存单独复用（见 [springBeanNodes]）；
            // 不进这里的索引，避免同名覆盖源码模块节点
            if (node.kind == LuckyProjectKind.SPRING_BEANS) {
                return
            }
            result[node.name] = node
            node.children.forEach(::visit)
        }
        model.projects.forEach(::visit)
        return result
    }

    /**
     * 模块树。
     *
     * 模块的内容根目录互相嵌套时按层级展示，例如 `auth-server` 的内容根位于
     * `ldemo` 之下时作为 `ldemo` 的子节点。[beanComponents] 是各模块自己的
     * 源码 Bean 组件：拥有 Bean 的模块在自己的节点下挂 Spring Beans 容器
     * （子项目不共用父项目的容器）。没有任何 Lucky 组件也没有 Bean 的模块
     * 会被剪掉；父模块即使自身没有组件，只要子模块有组件也会保留，用于承载层级。
     */
    private fun moduleNodes(
        project: Project,
        sources: List<LuckySource>,
        previousByName: Map<String, LuckyProjectNode>,
        dirtyModules: Set<String>?,
        beanComponents: Map<String, List<LuckyComponentNode>> = emptyMap()
    ): List<LuckyProjectNode> {
        val byModule = sources.groupBy { moduleNameOf(project, it.psiClass) }
        val locations = ModuleManager.getInstance(project).modules.mapNotNull { module ->
            ModuleRootManager.getInstance(module).contentRoots.firstOrNull()
                ?.let { LuckyModuleLocation(module.name, it.path) }
        }
        val parentOf = moduleParentsOf(locations)
        val childrenOf = parentOf.entries.groupBy({ it.value }, { it.key })
        val topLevel = LinkedHashSet<String>()
        topLevel += locations.map { it.name }.filter { it !in parentOf }
        // 没有内容根的源码模块（极少见）无法参与嵌套，作为顶层节点处理
        topLevel += byModule.keys.filter { name -> locations.none { it.name == name } }
        topLevel += beanComponents.keys.filter { name -> locations.none { it.name == name } }

        /**
         * 模块自身或其子模块是否脏。
         *
         * 子模块变化时父节点必须重建以容纳新的子节点；父节点重建时
         * 未变化的子模块仍会在 [nodeOf] 里复用旧节点。
         */
        fun subtreeDirty(name: String, seen: MutableSet<String>): Boolean {
            if (!seen.add(name)) {
                return false
            }
            if (name in dirtyModules.orEmpty()) {
                return true
            }
            return childrenOf[name].orEmpty().any { subtreeDirty(it, seen) }
        }

        val visited = HashSet<String>()
        fun nodeOf(name: String): LuckyProjectNode? {
            if (!visited.add(name)) {
                return null
            }
            if (dirtyModules != null && !subtreeDirty(name, HashSet())) {
                previousByName[name]?.let { return it }
            }
            val children = childrenOf[name].orEmpty()
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
                .mapNotNull { nodeOf(it) }
            // 本模块自己的源码 Bean 挂本模块下的 Spring Beans 容器，
            // 不与父/子项目的容器混放
            val beanContainer = beanComponents[name]
                ?.takeIf { it.isNotEmpty() }
                ?.let { springBeanContainer(it) }
            val node = projectNode(
                project,
                name,
                byModule[name].orEmpty(),
                LuckyProjectKind.MODULE,
                children + listOfNotNull(beanContainer)
            )
            return node.takeIf { it.componentCount > 0 }
        }

        return topLevel.sortedWith(String.CASE_INSENSITIVE_ORDER).mapNotNull { nodeOf(it) }
    }

    /**
     * 外部库树：`External Libraries` 下按依赖库（通常是一个三方 jar）分节点，
     * 每个 jar 节点下再按固定分组、包、组件展示。
     *
     * Spring 容器注册的框架 Bean（类在 jar 里）也挂进所属 jar：[beanJars]
     * 是按库名聚合的清单，与 Lucky 组件来源共用同一个 jar 节点与分组构建。
     *
     * 懒加载：jar 节点构建时只把组件来源装进 [LuckyProjectNode.pending]，
     * 不展开分组/包/组件；[previousLibrary] 是上一轮的库节点，其中已加载
     * 完且本轮没有框架 Bean 的 jar 直接复用，其余一律回到未加载状态，
     * 等视图层调用 [deriveContainer] 再构建内容。
     */
    internal fun externalLibrariesNode(
        project: Project,
        sources: List<LuckySource>,
        beanJars: List<Pair<String, List<LuckySource>>> = emptyList(),
        previousLibrary: LuckyProjectNode? = null
    ): LuckyProjectNode {
        val componentJars = sources.groupBy { libraryNameOf(project, it.psiClass) }
        val beansByName = beanJars.groupBy({ it.first }, { it.second }).mapValues { it.value.flatten() }
        val previousJars = previousLibrary?.children?.associateBy { it.name }
        val jars = (componentJars.keys + beansByName.keys)
            .distinct()
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .map { name ->
                val previous = previousJars?.get(name)
                if (previous != null && previous.pending.isEmpty() && name !in beansByName) {
                    previous
                } else {
                    LuckyProjectNode(
                        name,
                        emptyList(),
                        LuckyProjectKind.JAR,
                        emptyList(),
                        componentJars[name].orEmpty() + beansByName[name].orEmpty()
                    )
                }
            }
        return LuckyProjectNode(
            EXTERNAL_LIBRARIES,
            emptyList(),
            LuckyProjectKind.LIBRARY,
            jars
        )
    }

    /**
     * 展开容器：把来源清单推导成分组（纯字符串，可在 EDT 直接调用）。
     *
     * 模块/依赖 jar 展开后先呈现分组行，包层等分组展开再拆；Spring Beans
     * 容器没有分组行（视图层直接渲染包），一次推导到包层。推导只消费
     * [LuckySource] 的字符串字段，不触碰 PSI。
     */
    fun deriveContainer(container: LuckyProjectNode): LuckyProjectNode {
        if (!container.unloaded && container.pending.isEmpty()) {
            return container
        }
        // 未扫描的 Spring Beans 容器没有来源清单，推导无意义，等扫描结果回填
        if (container.kind == LuckyProjectKind.SPRING_BEANS &&
            container.pending.isEmpty() && container.groups.isEmpty()
        ) {
            return container
        }
        val groups = if (container.pending.isEmpty()) {
            container.groups
        } else {
            stubGroups(container.pending, flattenPackages = container.kind == LuckyProjectKind.SPRING_BEANS)
        }
        return container.copy(groups = groups, pending = emptyList(), unloaded = false)
    }

    /** 展开分组：把来源清单拆成未加载的包节点（纯字符串）。 */
    fun derivePackages(group: LuckyGroupNode): LuckyGroupNode {
        if (!group.unloaded) {
            return group
        }
        return group.copy(
            unloaded = false,
            packages = stubPackages(group.sources, group.kind)
        )
    }

    /**
     * 展开包：为包内来源构建组件行（先纯推导占位，可在 EDT 调用）。
     *
     * 行内容只有名称、Bean 名与包名副标题；baseUrl 富文本与类注释需要
     * 读 PSI，由视图层随后调用 [loadPackageRows] 在后台补齐。
     */
    fun derivePackageRows(pkg: LuckyPackageNode): LuckyPackageNode {
        if (!pkg.unloaded) {
            return pkg
        }
        return pkg.copy(unloaded = false, components = stubComponents(pkg.sources))
    }

    /**
     * 后台补齐包内组件行的类级信息（baseUrl、注释、副标题）。
     *
     * 必须在 read action 中调用；已带方法项的组件（搜索阶段单独加载过）
     * 原样保留，不覆盖回未加载状态。
     */
    fun loadPackageRows(project: Project, pkg: LuckyPackageNode): LuckyPackageNode {
        val rows = pkg.sources.mapNotNull { source ->
            runCatching { componentNode(project, source, withItems = false) }
                .onFailure {
                    if (it is ProcessCanceledException) throw it
                    logger.warn("Cannot build the Lucky component row ${source.className}", it)
                }
                .getOrNull()
        }
        val loadedByIdentity = pkg.components
            .filterNot { it.unloaded }
            .associateBy { componentIdentity(it) }
        return pkg.copy(
            unloaded = false,
            components = rows.map { loadedByIdentity[componentIdentity(it)] ?: it }
        )
    }

    /**
     * 展开组件：补全方法/函数项，产出完整组件节点。
     *
     * 必须在 read action 中调用；来源丢失（外部构造的节点）时原样返回。
     */
    fun loadComponentItems(project: Project, component: LuckyComponentNode): LuckyComponentNode {
        val source = component.source ?: return component
        if (!component.unloaded) {
            return component
        }
        return runCatching { componentNode(project, source) }
            .onFailure {
                if (it is ProcessCanceledException) throw it
                logger.warn("Cannot build the Lucky component items ${source.className}", it)
            }
            .getOrNull() ?: component
    }

    /** 组件行的身份键：同一实现类可能注册多个 Bean，按 类名+Bean 名区分。 */
    internal fun componentIdentity(component: LuckyComponentNode): String =
        component.qualifiedName + '#' + component.beanName.orEmpty()

    /**
     * 容器扫描结果：模块自己的源码 Bean 来源 + 类在依赖 jar 里的框架 Bean
     * （库名 → 来源清单，需并入外部库 jar 节点）。
     */
    internal class SpringBeanScan internal constructor(
        val moduleSources: List<LuckySource>,
        val frameworkJars: List<Pair<String, List<LuckySource>>>
    )

    /**
     * 展开未扫描过的 Spring Beans 容器：扫描该模块的 Bean 清单。
     *
     * 必须在 read action 中调用；这是全导航树最重的一步（Spring 模型 +
     * 运行期校正），因此整体推迟到用户点开容器。结果按模块缓存，
     * 供后续骨架构建直接推导；扫描不可用（桥接缺失）时返回 null。
     */
    internal fun loadSpringBeanSources(
        project: Project,
        moduleName: String,
        luckyNames: Set<String>
    ): SpringBeanScan? {
        val module = ModuleManager.getInstance(project).findModuleByName(moduleName) ?: return null
        val split = runCatching { beanSourcesOf(project, module, luckyNames) }
            .onFailure {
                if (it is ProcessCanceledException) throw it
                logger.warn("Cannot scan the Spring Beans of module $moduleName", it)
            }
            .getOrNull() ?: return null
        springBeanSources[moduleName] = split.first
        split.second.forEach { (jar, list) -> frameworkBeanJars[jar] = list }
        return SpringBeanScan(split.first, split.second)
    }

    /** 当前构建器已知的 Lucky 组件全限定名（容器扫描时排除重复展示）。 */
    fun luckyComponentNames(project: Project): Set<String> {
        val names = HashSet<String>()
        val sources = LinkedHashMap<String, LuckySource>()
        collectComponents(project, sources)
        collectStdClients(project, sources)
        collectFunctionClasses(project, sources)
        names += sources.keys
        return names
    }

    /** 来源清单 → 分组桩；[flattenPackages] 时一并拆到包层（Spring 容器用）。 */
    private fun stubGroups(sources: List<LuckySource>, flattenPackages: Boolean): List<LuckyGroupNode> {
        val groups = sources
            .groupBy { it.group }
            .map { (title, list) ->
                LuckyGroupNode(
                    kind = list.first().kind,
                    packages = if (flattenPackages) stubPackages(list, list.first().kind) else emptyList(),
                    title = title,
                    priority = list.minOf { it.priority },
                    sources = list.sortedBy { it.className.substringAfterLast('.') },
                    unloaded = !flattenPackages
                )
            }
            .sortedWith(compareBy({ it.priority }, { it.title.lowercase() }))
        return groups
    }

    /** 来源清单 → 未加载包桩：包名取类全限定名的字符串前缀。 */
    private fun stubPackages(sources: List<LuckySource>, kind: LuckyGroupKind): List<LuckyPackageNode> =
        sources
            .groupBy { sourcePackageOf(it) }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { (pkg, list) ->
                LuckyPackageNode(
                    pkg,
                    emptyList(),
                    list.sortedBy { it.className.substringAfterLast('.') },
                    unloaded = true
                )
            }

    /** 来源清单 → 未加载组件行（纯字符串推导，不读 PSI）。 */
    private fun stubComponents(sources: List<LuckySource>): List<LuckyComponentNode> =
        sources.map { source ->
            val className = source.className
            val pkg = sourcePackageOf(source)
            LuckyComponentNode(
                title = className.substringAfterLast('.'),
                qualifiedName = className,
                subtitle = if (source.beanName != null) {
                    listOfNotNull(source.beanName, pkg.takeIf { it != DEFAULT_PACKAGE }).joinToString(" \u00b7 ")
                } else {
                    pkg.takeIf { it != DEFAULT_PACKAGE }
                },
                psiClass = source.psiClass,
                items = emptyList(),
                beanName = source.beanName,
                icon = source.beanIcon,
                unloaded = true,
                source = source
            )
        }

    /** 包名（字符串口径，与 [packageOf] 一致）；无包声明回退默认包。 */
    private fun sourcePackageOf(source: LuckySource): String =
        source.className.substringBeforeLast('.', "").ifEmpty { DEFAULT_PACKAGE }

    /**
     * 搜索第一段（即时）：把整个模型纯字符串推导到组件行层。
     *
     * 类名/包名/分组名命中的结果立即可见；方法路径与注释需要组件项，
     * 由视图层第二段后台加载后追加命中。EDT 可调用，不触碰 PSI。
     */
    fun deriveForSearch(model: LuckyNavigatorModel): LuckyNavigatorModel {
        fun derive(node: LuckyProjectNode): LuckyProjectNode {
            val derived = if (node.kind == LuckyProjectKind.SPRING_BEANS && node.pending.isEmpty()) {
                // 未扫描的 Bean 容器没有可推导的清单，保持原样等扫描结果
                node
            } else {
                deriveContainer(node)
            }
            val groups = derived.groups.map { group ->
                val packages = derivePackages(group)
                packages.copy(packages = packages.packages.map { derivePackageRows(it) })
            }
            return derived.copy(
                groups = groups,
                children = derived.children.map { derive(it) }
            )
        }
        return LuckyNavigatorModel(model.projects.map { derive(it) })
    }

    /** 依赖库名称（如 `Maven: ...`）；拿不到库信息时回退到 jar 文件名。 */
    private fun libraryNameOf(project: Project, psiClass: PsiClass): String {
        val file = psiClass.containingFile?.virtualFile ?: return UNKNOWN_LIBRARY
        val name = runCatching {
            ProjectFileIndex.getInstance(project)
                .getOrderEntriesForFile(file)
                .filterIsInstance<LibraryOrderEntry>()
                .firstOrNull()
                ?.libraryName
        }.getOrNull()
        if (!name.isNullOrBlank()) {
            return name
        }
        val jarPath = file.path.substringBefore("!/", file.path)
        return jarPath.substringAfterLast('/').substringAfterLast('\\')
            .takeIf { it.endsWith(".jar", ignoreCase = true) }
            ?: UNKNOWN_LIBRARY
    }

    /** 依赖 jar 中的类归入外部库：包括内容根之外的依赖，以及项目内以库方式引入的 jar。 */
    private fun isLibraryClass(project: Project, psiClass: PsiClass): Boolean {
        val file = psiClass.containingFile?.virtualFile ?: return false
        val index = ProjectFileIndex.getInstance(project)
        return index.isInLibrary(file) || !index.isInContent(file)
    }

    /**
     * `@StdHttpClient` 接口兜底：元注解链未命中时仍按 std 展示。
     *
     * 主扫描已经从 `@StdHttpClient` 注解声明上读到 group/priority；这里只补
     * 索引检索不到的接口，分组取注解约定的 std，与旧版 jar 保持一致。
     */
    private fun collectStdClients(project: Project, result: MutableMap<String, LuckySource>) {
        for (entry in StdHttpClientIndex.getInstance(project).snapshot().entries) {
            val name = entry.clientClass.qualifiedName ?: continue
            result.putIfAbsent(
                name,
                LuckySource(
                    entry.clientClass,
                    LuckyGroupKind.STD_CLIENT,
                    TYPE_API,
                    LuckyGroupKind.STD_CLIENT.title,
                    LuckyGroupKind.STD_CLIENT.priority
                )
            )
        }
    }

    private fun collectComponents(project: Project, result: MutableMap<String, LuckySource>) {
        // 标准客户端接口即使同时带 @HttpRequest，也应归入 std 而不是 httpclient
        val stdClientNames = StdHttpClientIndex.getInstance(project).snapshot().entries
            .mapNotNullTo(HashSet()) { it.clientClass.qualifiedName }
        for (meta in SpelRuntimeSymbols.components(project)) {
            val psiClass = findClass(project, meta.className) ?: continue
            // 注解声明本身是组件身份的载体，不作为侧边栏组件展示
            if (psiClass.isAnnotationType) {
                continue
            }
            val stdClient = meta.className in stdClientNames
            val kind = if (stdClient) LuckyGroupKind.STD_CLIENT else groupKindOf(meta.type, psiClass)
            // 根注解兜底拿到的分组可能来自 @HttpRequest 等上层注解，标准客户端以 std 为准
            val trusted = !stdClient || meta.source != SOURCE_ROOT
            result.putIfAbsent(
                meta.className,
                LuckySource(
                    psiClass = psiClass,
                    kind = kind,
                    type = meta.type,
                    group = if (trusted) meta.group ?: kind.title else kind.title,
                    priority = if (trusted) meta.priority ?: kind.priority else kind.priority
                )
            )
        }
    }

    private fun collectFunctionClasses(project: Project, result: MutableMap<String, LuckySource>) {
        val components = SpelRuntimeSymbols.components(project).associateBy { it.className }
        val owners = SpelRuntimeSymbols.functions(project)
            .asSequence()
            .filter { it.kind == SpelSymbolKind.FUNCTION }
            .mapNotNull { it.owner }
            .distinct()
        for (owner in owners) {
            val psiClass = findClass(project, owner) ?: continue
            val meta = components[owner]
            val kind = meta?.let { groupKindOf(it.type, psiClass) } ?: LuckyGroupKind.FUNCTION
            result.putIfAbsent(
                owner,
                LuckySource(
                    psiClass = psiClass,
                    kind = kind,
                    type = meta?.type ?: TYPE_FUNCTION,
                    group = meta?.group ?: kind.title,
                    priority = meta?.priority ?: kind.priority
                )
            )
        }
    }

    /**
     * Spring Bean 拆分结果：模块名 → 该模块自己的源码 Bean 组件（容器由
     * 模块树挂在各自节点下）；类在依赖 jar 里的框架 Bean 按库名聚合，
     * 归入 External Libraries。
     */
    private class SpringBeanSplit(
        val moduleBeans: Map<String, List<LuckyComponentNode>>,
        val libraryJars: List<Pair<String, List<LuckySource>>>
    )

    /**
     * Spring Bean 清单拆分：按模块归集的源码 Bean 组件 + 框架 Bean 的 jar 聚合。
     *
     * 候选来自 [SpringBeanModelBridge]（Spring 插件模型 + 自建索引兜底）；
     * Bean 类在依赖库里的（自动配置、框架类）不再混进模块容器，按 jar
     * 归入 External Libraries，并只展示浅层方法清单（跳过 HTTP 探测与
     * 注释读取，避免数百个框架 Bean 把后台构建拖垮）。各模块的源码
     * Bean 组件按模块名缓存在构建器里：增量构建时未脏模块直接复用
     * 已构建组件；框架 Bean 清单每次构建都重新收集。[luckyNames] 是
     * Lucky 组件的全限定名集合：它们已在 std/httpclient 等分组展示，
     * 不再重复进源码 Bean 容器。
     */
    private fun springBeanNodes(
        project: Project,
        dirtyModules: Set<String>?,
        luckyNames: Set<String>
    ): SpringBeanSplit {
        if (dirtyModules == null) {
            springBeanComponents.clear()
        }
        val moduleBeans = LinkedHashMap<String, List<LuckyComponentNode>>()
        val libraryBeans = LinkedHashMap<String, MutableList<LuckySource>>()
        for (module in ModuleManager.getInstance(project).modules) {
            // 只复用未脏模块的缓存；脏模块必须重新扫描（Bean 声明与
            // Lucky 组件集都可能变化）
            val cached = if (dirtyModules != null && module.name !in dirtyModules) {
                springBeanComponents[module.name]
            } else {
                null
            }
            val split = runCatching { beanSourcesOf(project, module, luckyNames) }
                .onFailure {
                    if (it is ProcessCanceledException) throw it
                }
                .getOrNull()
            if (split == null) {
                // 桥接不可用时保留上次缓存，不丢该模块的源码 Bean 清单
                cached?.takeIf { it.isNotEmpty() }?.let { moduleBeans[module.name] = it }
                continue
            }
            val sourceEntries = split.first
            split.second.forEach { (jar, list) ->
                frameworkBeanJars[jar] = list
                libraryBeans.getOrPut(jar) { ArrayList() } += list
            }
            springBeanSources[module.name] = sourceEntries
            val components = when {
                cached != null -> cached
                sourceEntries.isEmpty() -> emptyList()
                else -> projectNode(project, module.name, sourceEntries, LuckyProjectKind.MODULE)
                    .groups
                    .flatMap { it.components }
            }
            springBeanComponents[module.name] = components
            if (components.isNotEmpty()) {
                moduleBeans[module.name] = components
            }
        }
        return SpringBeanSplit(moduleBeans, libraryBeans.map { it.key to it.value.toList() })
    }

    /**
     * 单模块 Bean 清单采集：Spring 模型 + 兜底索引 → 源码/框架 Bean 来源拆分。
     *
     * 全量构建（[springBeanNodes]）与懒加载容器扫描共用；返回 null 表示
     * 桥接不可用、拿不到任何 Bean。源码 Bean 排除 Lucky 组件与跨模块串扰，
     * 框架 Bean 按所属库名聚合、只走浅层方法清单。
     */
    private fun beanSourcesOf(
        project: Project,
        module: Module,
        luckyNames: Set<String>
    ): Pair<List<LuckySource>, List<Pair<String, List<LuckySource>>>>? {
        val beans = SpringBeanModelBridge.beansOfModule(module) ?: return null
        val sourceEntries = ArrayList<LuckySource>()
        val framework = LinkedHashMap<String, MutableList<LuckySource>>()
        for (bean in beans) {
            val psiClass = bean.beanClass ?: continue
            if (psiClass.qualifiedName == null) {
                continue
            }
            val frameworkBean = isLibraryClass(project, psiClass)
            if (!frameworkBean) {
                // 源码 Bean 必须属于当前模块；搜索 scope 会看到依赖/被依赖模块的
                // @Bean 类，不跳过会导致同一 Bean 出现在多个模块的容器中
                val owner = ModuleUtilCore.findModuleForPsiElement(psiClass) ?: continue
                if (owner.name != module.name) continue
                // Lucky 组件在 std/httpclient 等分组已有展示，容器里排除
                if (psiClass.qualifiedName in luckyNames) continue
            }
            val source = LuckySource(
                psiClass = psiClass,
                kind = LuckyGroupKind.SPRING_BEAN,
                type = TYPE_BEAN,
                group = if (frameworkBean) SPRING_FRAMEWORK_GROUP else SPRING_GROUP,
                priority = if (frameworkBean) PRIORITY_SPRING_FRAMEWORK else LuckyGroupKind.SPRING_BEAN.priority,
                beanName = bean.name,
                beanIcon = bean.icon,
                shallowBeanItems = frameworkBean,
                className = psiClass.qualifiedName.orEmpty()
            )
            if (frameworkBean) {
                framework.getOrPut(libraryNameOf(project, psiClass)) { ArrayList() } += source
            } else {
                sourceEntries += source
            }
        }
        return sourceEntries to framework.map { it.key to it.value.toList() }
    }

    /**
     * 把单个模块的源码 Bean 组件装进该模块自己的 Spring Beans 容器节点：
     * 容器内部不再有模块文件夹，组件按包名归组展示。
     */
    private fun springBeanContainer(components: List<LuckyComponentNode>): LuckyProjectNode {
        val byPackage = components
            .groupBy { it.qualifiedName.substringBeforeLast('.', "").ifEmpty { DEFAULT_PACKAGE } }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
        val group = LuckyGroupNode(
            kind = LuckyGroupKind.SPRING_BEAN,
            packages = byPackage.map { (pkg, list) -> LuckyPackageNode(pkg, list) },
            title = SPRING_GROUP,
            priority = LuckyGroupKind.SPRING_BEAN.priority
        )
        return LuckyProjectNode(SPRING_BEANS, listOf(group), LuckyProjectKind.SPRING_BEANS)
    }

    private fun projectNode(
        project: Project,
        name: String,
        entries: List<LuckySource>,
        kind: LuckyProjectKind,
        children: List<LuckyProjectNode> = emptyList()
    ): LuckyProjectNode {
        val groups = entries
            .groupBy { it.group }
            .map { (title, list) ->
                val byPackage = list
                    .sortedBy { it.psiClass.name ?: it.psiClass.qualifiedName ?: "" }
                    .groupBy { packageOf(it.psiClass) ?: DEFAULT_PACKAGE }
                    .toSortedMap(String.CASE_INSENSITIVE_ORDER)
                LuckyGroupNode(
                    kind = list.first().kind,
                    packages = byPackage.map { (pkg, sources) ->
                        LuckyPackageNode(
                            pkg,
                            sources.mapNotNull { source ->
                                // 单个组件的 PSI/VFS 读取失败只丢掉这一个节点，
                                // 不能把异常抛到 build() 导致整个导航树变空
                                runCatching { componentNode(project, source) }
                                    .onFailure {
                                        // 取消信号必须继续向上传播，不能当成坏节点吞掉
                                        if (it is ProcessCanceledException) throw it
                                        logger.warn(
                                            "Cannot build the Lucky component node " +
                                                source.psiClass.qualifiedName,
                                            it
                                        )
                                    }
                                    .getOrNull()
                            }
                        )
                    },
                    title = title,
                    priority = list.minOf { it.priority }
                )
            }
            // priority 小的在前；同优先级按分组名字母序，保证展示顺序稳定
            .sortedWith(compareBy({ it.priority }, { it.title.lowercase() }))
        return LuckyProjectNode(name, groups, kind, children)
    }

    private fun componentNode(project: Project, psiClass: PsiClass, type: String): LuckyComponentNode =
        componentNode(project, LuckySource(psiClass, LuckyGroupKind.OTHER, type, "", 0.0))

    /**
     * 组件建模。[withItems] 为 false 时只读类级信息（baseUrl、注释），
     * 方法/函数项推迟到组件展开时再收集（懒加载的包层加载）。
     */
    private fun componentNode(
        project: Project,
        source: LuckySource,
        withItems: Boolean = true
    ): LuckyComponentNode {
        val psiClass = source.psiClass
        val items = when {
            !withItems -> emptyList()
            source.beanName != null && source.shallowBeanItems -> shallowBeanItemsOf(psiClass, source.beanName)
            source.beanName != null -> apiItemsOf(project, psiClass, source.beanName)
            source.type == TYPE_API || source.type == TYPE_DATABASE -> apiItemsOf(project, psiClass, null)
            source.type == TYPE_FUNCTION -> functionItemsOf(project, psiClass)
            else -> apiItemsOf(project, psiClass, null) + functionItemsOf(project, psiClass)
        }
        val baseUrl = if (source.beanName != null) null else LuckyRequestInfo.baseUrlPresentationOf(project, psiClass)
        val subtitle = when {
            source.beanName != null ->
                listOfNotNull(source.beanName, packageOf(psiClass)).joinToString(" \u00b7 ")
            baseUrl != null -> baseUrl.text
            else -> packageOf(psiClass)
        }
        return LuckyComponentNode(
            title = psiClass.name ?: psiClass.qualifiedName.orEmpty(),
            qualifiedName = psiClass.qualifiedName.orEmpty(),
            subtitle = subtitle,
            psiClass = psiClass,
            items = items,
            baseUrl = baseUrl,
            comment = componentCommentOf(project, psiClass),
            beanName = source.beanName,
            icon = source.beanIcon,
            unloaded = !withItems,
            source = source
        )
    }

    /**
     * 接口方法：自身声明的 + 从父接口/父类继承的，只取非静态、非构造方法。
     *
     * `@StdHttpClient` 接口的所有方法都会被代理成请求，请求方法按运行期规则
     * 取值（见 [httpMethodOf]）。路径优先取方法上的注解 URL，其次回退到 YAML
     * 中的 `method-configs.<apiId>.path`，都没有时显示 `/`。端点行固定排在
     * 普通方法前面（同一组内保持声明顺序）。
     *
     * Spring Bean 的 controller 方法没有 Lucky 注解，按 [LuckySpringEndpoints]
     * 解析 `@RequestMapping` 族，展示口径与 Lucky 组件一致（方法名 + 路径）。
     */
    private fun apiItemsOf(
        project: Project,
        psiClass: PsiClass,
        beanName: String? = null
    ): List<LuckyItemNode.Api> {
        val entry = StdHttpClientIndex.getInstance(project).entryOf(psiClass)
        val apiIdByMethod = entry?.methods?.associate { it.method to it.apiId }.orEmpty()
        return LuckyApiMethods.of(psiClass)
            .map { method ->
                val apiId = apiIdByMethod[method] ?: method.name
                var httpMethod = LuckyRequestInfo.httpMethodOf(method, entry, apiId)
                var path = LuckyRequestInfo.pathPresentationOf(method, entry, apiId, httpMethod)
                if (httpMethod == null && path == null) {
                    // 框架注解没有命中时再看 Spring MVC 声明
                    LuckySpringEndpoints.of(method, psiClass)?.let { spring ->
                        httpMethod = spring.httpMethod
                        path = spring.path
                    }
                }
                LuckyItemNode.Api(
                    name = method.name,
                    httpMethod = httpMethod,
                    subtitle = path?.text,
                    // 有路径就是对外端点，即使 Spring 没限定请求方法也按接口行展示
                    signature = if (httpMethod == null && path == null) {
                        methodSignatureOf(method, psiClass)
                    } else {
                        null
                    },
                    element = method,
                    ownerClass = psiClass,
                    path = path,
                    declaredIn = method.containingClass?.takeIf { it != psiClass }?.name,
                    comment = methodCommentOf(project, psiClass, method),
                    beanName = beanName,
                    icon = gutterIconOf(method)
                )
            }
            // sortedBy 是稳定排序：两组内部保持方法声明顺序。端点行（有 path）
            // 在前，Spring 的 `@RequestMapping` 不限定请求方法时也属于端点
            .sortedBy { it.path == null }
    }

    /**
     * 框架 Bean 的浅层方法清单：只取自身声明的 public 实例方法。
     *
     * 框架类动辄继承链很深且带大量 getter，完整展开（含继承、HTTP 探测、
     * 注释）会把后台构建拖垮；行内直接展示签名，调试仍按 getBean 单例执行。
     */
    private fun shallowBeanItemsOf(psiClass: PsiClass, beanName: String): List<LuckyItemNode.Api> =
        psiClass.methods
            .filter {
                !it.isConstructor &&
                    !it.hasModifierProperty(PsiModifier.STATIC) &&
                    it.hasModifierProperty(PsiModifier.PUBLIC) &&
                    it.containingClass?.qualifiedName != JAVA_OBJECT
            }
            .map { method ->
                LuckyItemNode.Api(
                    name = method.name,
                    httpMethod = null,
                    subtitle = null,
                    signature = methodSignatureOf(method, psiClass),
                    element = method,
                    ownerClass = psiClass,
                    beanName = beanName,
                    icon = gutterIconOf(method)
                )
            }


    /**
     * 方法行的 Spring / Mybatis gutter 标记图标（见 [LuckyGutterIcons]）。
     *
     * 必须在建模的 read action 中调用，渲染期不再触碰 PSI；非方法声明
     * 或两类标记都没有时返回 null，由视图层回退通用方法图标。
     */
    private fun gutterIconOf(element: PsiElement): javax.swing.Icon? =
        (element as? PsiMethod)?.let { LuckyGutterIcons.iconOf(it) }

    /**
     * 非 HTTP 方法的完整签名，格式与 Structure 视图一致：
     * `method(String, int): void`。
     *
     * 继承方法的类型参数按组件类的祖先链替换：`Child extends Base<User>`
     * 中 Base 声明的 `E` 展示为 `User`；方法声明在组件类自身时保持原样
     * （组件自己的类型参数没有实参可替换）。
     */
    private fun methodSignatureOf(method: PsiMethod, owner: PsiClass): String {
        val substitutor = LuckyGenericTypes.substitutorFor(method, owner)
        fun render(type: PsiType): String =
            LuckyGenericTypes.substitute(type, substitutor).presentableText
        val parameters = method.parameterList.parameters.joinToString(", ") { render(it.type) }
        val returnType = method.returnType?.let(::render) ?: "void"
        return "${method.name}($parameters): $returnType"
    }

    /**
     * 方法注释：Javadoc 优先，没有时收集方法前紧邻的 `//` / `/* */` 注释。
     *
     * key 只取声明本身（类 + 方法名 + 参数类型），与源码位置无关，
     * 重建模型后也不会变化，折叠状态可以跨刷新保持。
     */
    private fun methodCommentOf(project: Project, owner: PsiClass, method: PsiMethod): LuckyComment? {
        val text = commentTextOf(project, method) ?: return null
        val parameters = method.parameterList.parameters
            .joinToString(",") { it.type.presentableText }
        val ownerName = owner.qualifiedName ?: owner.name ?: ""
        return LuckyComment("$ownerName#${method.name}($parameters)", text)
    }

    /** 组件注释：只以类全限定名作 key，与方法注释的 key 天然区分。 */
    private fun componentCommentOf(project: Project, psiClass: PsiClass): LuckyComment? {
        val text = commentTextOf(project, psiClass) ?: return null
        return LuckyComment(psiClass.qualifiedName ?: psiClass.name ?: "", text)
    }

    /**
     * 注释文本。
     *
     * 库中的声明以 class 文件 PSI（`ClsClass`/`ClsMethod`）参与建模，
     * `docComment` 恒为 null：附件 sources 时真正带注释的是 navigationElement
     * 指向的源码声明；依赖 jar 没有 sources、但同名源码就在当前项目里时，
     * 按全限定名与签名回退到项目源码。
     */
    private fun commentTextOf(project: Project, owner: PsiDocCommentOwner): String? = runCatching {
        directCommentOf(owner)?.let { return@runCatching it }
        // navigationElement 会触发 sources.jar 源码镜像加载；VFS 内容损坏时
        // 只放弃这条注释，不能中断整个组件/模型构建
        val navigated = owner.navigationElement as? PsiDocCommentOwner
        if (navigated != null && navigated !== owner && navigated.isValid) {
            directCommentOf(navigated)?.let { return@runCatching it }
        }
        val source = sourceDeclarationOf(project, owner) ?: return@runCatching null
        directCommentOf(source)
    }.onFailure {
        if (it is ProcessCanceledException) throw it
        // 注释读取失败只影响当前声明，按 debug 记录，避免损坏的源码记录刷屏
        logger.debug("Cannot read the declaration comment of ${owner.name}", it)
    }.getOrNull()

    /** 声明自身的注释：Javadoc 优先，其次收集紧邻的 `//` / `/* */` 注释。 */
    private fun directCommentOf(owner: PsiDocCommentOwner): String? {
        val doc = owner.docComment?.text
        if (doc != null) {
            normalizeComment(doc)?.let { return it }
        }
        // 行注释紧邻注解或声明时会被并入节点，作为 modifier list 之前的子节点
        val leading = ArrayList<String>()
        var child = owner.firstChild
        while (child != null) {
            when (child) {
                is PsiWhiteSpace -> child = child.nextSibling
                is PsiComment -> {
                    leading += child.text
                    child = child.nextSibling
                }

                else -> break
            }
        }
        // 没有并入节点的注释仍可能作为前一个兄弟节点存在
        val before = ArrayList<String>()
        var sibling = owner.prevSibling
        while (sibling != null) {
            when (sibling) {
                is PsiWhiteSpace -> sibling = sibling.prevSibling
                is PsiComment -> {
                    before.add(0, sibling.text)
                    sibling = sibling.prevSibling
                }

                else -> break
            }
        }
        return (before + leading)
            .mapNotNull(::normalizeComment)
            .joinToString(" ")
            .takeIf { it.isNotEmpty() }
    }

    /**
     * 库声明在项目源码中的同名方法/类。
     *
     * 依赖以 jar 形式消费同项目源码模块时没有 sources 可附件，class 文件里
     * 也不写 Javadoc；只能按全限定名与参数类型回到项目源码取注释。
     */
    private fun sourceDeclarationOf(project: Project, owner: PsiDocCommentOwner): PsiDocCommentOwner? {
        val declaringClass = when (owner) {
            is PsiClass -> owner
            is PsiMethod -> owner.containingClass ?: return null
            else -> return null
        }
        if (!isLibraryClass(project, declaringClass)) {
            return null
        }
        val qualifiedName = declaringClass.qualifiedName ?: return null
        val sourceClass = runCatching {
            JavaPsiFacade.getInstance(project).findClass(qualifiedName, GlobalSearchScope.projectScope(project))
        }.getOrNull() ?: return null
        // 项目作用域也可能命中项目内以 jar 方式引入的同名 class，必须排除
        if (isLibraryClass(project, sourceClass)) {
            return null
        }
        if (owner is PsiClass) {
            return sourceClass
        }
        val method = owner as PsiMethod
        return sourceClass.findMethodsByName(method.name, false)
            .firstOrNull { sameParameters(it, method) }
    }

    /** 重载按参数类型区分，与导出/导入的写法无关。 */
    private fun sameParameters(left: PsiMethod, right: PsiMethod): Boolean {
        val leftParameters = left.parameterList.parameters
        val rightParameters = right.parameterList.parameters
        return leftParameters.size == rightParameters.size &&
            leftParameters.zip(rightParameters).all { (a, b) ->
                a.type.canonicalText == b.type.canonicalText
            }
    }

    /**
     * 注释归一化为单行：去掉文档注释与行注释的起始、结束标记和行首 `*`，
     * 块标签（`@param` 等）及其后续内容不再参与预览，其余描述行用空格拼接。
     */
    private fun normalizeComment(raw: String): String? {
        val text = raw.lines()
            .map { line ->
                line.trim()
                    .removePrefix("/**")
                    .removePrefix("/*")
                    .removePrefix("//")
                    .removeSuffix("*/")
                    .trim()
                    .removePrefix("*")
                    .trim()
            }
            .takeWhile { !it.startsWith("@") }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        return text.takeIf { it.isNotEmpty() }
    }

    /**
     * 函数项：优先使用注册函数清单（已应用 `@FunctionFilter` 与 `@FunctionAlias`），
     * 类不在注册清单中时降级为 public static 方法。
     */
    private fun functionItemsOf(project: Project, psiClass: PsiClass): List<LuckyItemNode.Function> {
        val registered = SpelRuntimeSymbols.functions(project)
            .filter {
                it.kind == SpelSymbolKind.FUNCTION &&
                    it.owner == psiClass.qualifiedName &&
                    it.declaration != null
            }
        if (registered.isNotEmpty()) {
            return registered.map { symbol ->
                val declaration = symbol.declaration!!
                LuckyItemNode.Function(
                    name = symbol.name,
                    subtitle = symbol.signature ?: symbol.type ?: NO_PATH,
                    element = declaration,
                    comment = (declaration as? PsiMethod)?.let { methodCommentOf(project, psiClass, it) },
                    icon = gutterIconOf(declaration)
                )
            }
        }
        return psiClass.methods
            .filter { it.isPublicStaticFunction() }
            .filterNot { method -> method.hasAnnotation(FUNCTION_FILTER) }
            .map { method ->
                // 与 apiItemsOf 一致：继承的泛型声明按组件类实参展开后再展示
                val substitutor = LuckyGenericTypes.substitutorFor(method, psiClass)
                LuckyItemNode.Function(
                    name = method.name,
                    subtitle = method.returnType
                        ?.let { LuckyGenericTypes.substitute(it, substitutor) }
                        ?.presentableText ?: NO_PATH,
                    element = method,
                    comment = methodCommentOf(project, psiClass, method),
                    icon = gutterIconOf(method)
                )
            }
    }

    /** `@LuckyComponent#type` → 分组；规则与 gutter 调试图标共用。 */
    private fun groupKindOf(type: String, psiClass: PsiClass): LuckyGroupKind =
        LuckyComponentKinds.of(type, psiClass)

    private fun moduleNameOf(project: Project, psiClass: PsiClass): String =
        ModuleUtilCore.findModuleForPsiElement(psiClass)?.name ?: project.name

    private fun packageOf(psiClass: PsiClass): String? =
        psiClass.qualifiedName?.substringBeforeLast('.', "")?.takeIf { it.isNotEmpty() }

    private fun findClass(project: Project, fqName: String): PsiClass? = runCatching {
        JavaPsiFacade.getInstance(project).findClass(fqName, GlobalSearchScope.allScope(project))
    }.getOrNull()

    private fun PsiMethod.isPublicStaticFunction(): Boolean =
        !isConstructor &&
            hasModifierProperty(PsiModifier.PUBLIC) &&
            hasModifierProperty(PsiModifier.STATIC)

    private fun PsiMethod.hasAnnotation(fqName: String): Boolean =
        (modifierList?.annotations ?: emptyArray<PsiAnnotation>()).any { it.qualifiedName == fqName }

    companion object {
        private const val FUNCTION_FILTER = "com.luckyframework.httpclient.proxy.spel.FunctionFilter"

        private const val NO_PATH = "-"

        /** `@LuckyComponent#type` 取值；决定组件项按 HTTP 方法还是 SpEL 函数展示。 */
        private const val TYPE_API = "API"
        private const val TYPE_DATABASE = "DATABASE"
        private const val TYPE_FUNCTION = "FUNCTION"

        /** Spring Bean 项的方法收集标识（业务/框架都按 API 方法清单展示）。 */
        private const val TYPE_BEAN = "BEAN"

        /** 业务/框架 Bean 分组标题；框架组排在业务组之后，视图层按标题决定默认展开。 */
        const val SPRING_GROUP = "spring"
        const val SPRING_FRAMEWORK_GROUP = "spring-framework"
        private const val PRIORITY_SPRING_FRAMEWORK = 7.5

        /** 浅层方法清单里排除的 Object 声明类。 */
        private const val JAVA_OBJECT = "java.lang.Object"

        /** 根注解兜底的组件来源；其分组可能来自上层注解，不能覆盖标准客户端约定。 */
        private const val SOURCE_ROOT = "root"

        /** 懒加载骨架判断模块是否可能有 Bean 的 Spring facet 类型 id。 */
        private const val SPRING_FACET_ID = "spring"

        /** 无包声明的组件统一归入该包节点。 */
        const val DEFAULT_PACKAGE = "Default Package"

        /** 依赖 jar 中 Lucky 组件的顶层节点名称，与 Project 视图的命名保持一致。 */
        const val EXTERNAL_LIBRARIES = "External Libraries"

        /** Spring Bean 容器的节点名称（嵌套在所属项目模块之下，展示在 config 分组之后）。 */
        const val SPRING_BEANS = "spring components"

        /** 拿不到库信息时使用的依赖包名称。 */
        private const val UNKNOWN_LIBRARY = "Unknown Library"
    }
}

/** 模块在磁盘上的内容根，用于推导模块之间的父子关系。 */
internal data class LuckyModuleLocation(val name: String, val path: String)

/**
 * 按内容根目录的嵌套关系推导父模块：取路径最深的祖先模块。
 * 内容根相同或互不包含的模块没有父子关系。
 */
internal fun moduleParentsOf(modules: Collection<LuckyModuleLocation>): Map<String, String> =
    modules.mapNotNull { child ->
        modules.asSequence()
            .filter { it.name != child.name && isAncestorPath(it.path, child.path) }
            .maxByOrNull { it.path.length }
            ?.let { child.name to it.name }
    }.toMap()

/** 大小写不敏感的严格路径包含，兼容 Windows 的 `/` 与 `\`。 */
internal fun isAncestorPath(ancestor: String, path: String): Boolean {
    val parent = ancestor.trimEnd('\\', '/').replace('\\', '/')
    val child = path.trimEnd('\\', '/').replace('\\', '/')
    if (parent.equals(child, ignoreCase = true)) {
        return false
    }
    return child.startsWith("$parent/", ignoreCase = true)
}

/**
 * 导航树的搜索过滤。
 *
 * 大小写不敏感的包含匹配，匹配范围是行内可见信息：模块/依赖库名、分组标题、
 * 包名、组件名/全限定名/副标题/注释预览，以及方法名/路径/请求方法/签名/
 * 继承来源/注释预览。多级搜索为 AND 语义：
 *
 * - 祖先节点或组件行自身可见信息已覆盖的条件不再向下要求；
 * - 组件行自身覆盖全部条件时保留它的全部方法，并保持折叠；
 * - 剩余条件需要由方法满足时，只保留同时覆盖全部剩余条件的方法；没有
 *   命中方法时整个组件不展示。默认展开由视图层按 [autoExpandedComponents]
 *   决定。
 */
object LuckyNavigatorFilter {

    fun filter(model: LuckyNavigatorModel, query: String): LuckyNavigatorModel =
        filter(model, listOf(query))

    /**
     * 多级搜索：每个条件都须命中（AND 语义）。空白条件忽略；没有任何有效
     * 条件时返回原模型。
     */
    fun filter(model: LuckyNavigatorModel, queries: Collection<String>): LuckyNavigatorModel {
        val needles = normalize(queries)
        if (needles.isEmpty()) {
            return model
        }
        return LuckyNavigatorModel(
            model.projects.mapNotNull { project -> filterContainer(project, emptyList(), needles) }
        )
    }

    /**
     * 搜索时默认展开的组件：仍有条件需要由方法满足、且存在方法命中的组件
     * 全限定名。组件行自身（含祖先可见信息）已覆盖全部条件时保持折叠，
     * 展开后显示全部方法。
     */
    fun autoExpandedComponents(model: LuckyNavigatorModel, query: String): Set<String> =
        autoExpandedComponents(model, listOf(query))

    /** 多级搜索时默认展开的组件，判断规则与单条件一致。 */
    fun autoExpandedComponents(
        model: LuckyNavigatorModel,
        queries: Collection<String>
    ): Set<String> {
        val needles = normalize(queries)
        if (needles.isEmpty()) {
            return emptySet()
        }
        val result = HashSet<String>()
        model.projects.forEach { project ->
            collectAutoExpanded(project, emptyList(), needles, result)
        }
        return result
    }

    private fun normalize(queries: Collection<String>): List<String> =
        queries.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun filterContainer(
        container: LuckyProjectNode,
        inheritedTexts: List<String>,
        needles: List<String>
    ): LuckyProjectNode? {
        val context = inheritedTexts + container.name.lowercase()
        val groups = container.groups.mapNotNull { group -> filterGroup(group, context, needles) }
        val children = container.children.mapNotNull { child ->
            filterContainer(child, context, needles)
        }
        if (groups.isEmpty() && children.isEmpty()) {
            return null
        }
        return container.copy(groups = groups, children = children)
    }

    private fun filterGroup(
        group: LuckyGroupNode,
        inheritedTexts: List<String>,
        needles: List<String>
    ): LuckyGroupNode? {
        val context = inheritedTexts + group.title.lowercase()
        val packages = group.packages.mapNotNull { pkg ->
            val packageContext = context + pkg.name.lowercase()
            val components = pkg.components.mapNotNull { component ->
                filterComponent(component, packageContext, needles)
            }
            if (components.isEmpty()) null else pkg.copy(components = components)
        }
        return if (packages.isEmpty()) null else group.copy(packages = packages)
    }

    private fun filterComponent(
        component: LuckyComponentNode,
        inheritedTexts: List<String>,
        needles: List<String>
    ): LuckyComponentNode? {
        val rowContext = rowContextOf(component, inheritedTexts)
        val remaining = unmatched(needles, rowContext)
        // 组件行自身可见信息已覆盖全部条件：保留完整方法清单供手动展开
        if (remaining.isEmpty()) {
            return component
        }
        val items = component.items.filter { item -> matchesItem(rowContext, item, remaining) }
        if (items.isEmpty()) {
            return null
        }
        return component.copy(items = items)
    }

    private fun rowContextOf(
        component: LuckyComponentNode,
        inheritedTexts: List<String>
    ): List<String> = buildList(inheritedTexts.size + 4) {
        addAll(inheritedTexts)
        add(component.title.lowercase())
        add(component.qualifiedName.lowercase())
        component.subtitle?.let { add(it.lowercase()) }
        component.comment?.text?.let { add(visibleCommentText(it).lowercase()) }
    }

    private fun itemTexts(item: LuckyItemNode): List<String> = when (item) {
        is LuckyItemNode.Api -> listOfNotNull(
            item.name,
            item.httpMethod,
            item.subtitle,
            item.signature,
            item.declaredIn,
            item.comment?.text?.let(::visibleCommentText)
        )
        is LuckyItemNode.Function -> listOfNotNull(
            item.name,
            item.subtitle,
            item.comment?.text?.let(::visibleCommentText)
        )
    }.map { it.lowercase() }

    private fun matchesItem(
        rowContext: List<String>,
        item: LuckyItemNode,
        needles: Collection<String>
    ): Boolean {
        val texts = rowContext + itemTexts(item)
        return needles.all { needle -> texts.any { it.contains(needle) } }
    }

    private fun unmatched(needles: Collection<String>, texts: Collection<String>): List<String> =
        needles.filter { needle -> texts.none { it.contains(needle) } }

    private fun collectAutoExpanded(
        container: LuckyProjectNode,
        inheritedTexts: List<String>,
        needles: List<String>,
        result: MutableSet<String>
    ) {
        val context = inheritedTexts + container.name.lowercase()
        container.groups.forEach { group ->
            collectGroupAutoExpanded(group, context, needles, result)
        }
        container.children.forEach { child ->
            collectAutoExpanded(child, context, needles, result)
        }
    }

    private fun collectGroupAutoExpanded(
        group: LuckyGroupNode,
        inheritedTexts: List<String>,
        needles: List<String>,
        result: MutableSet<String>
    ) {
        val context = inheritedTexts + group.title.lowercase()
        group.packages.forEach { pkg ->
            val packageContext = context + pkg.name.lowercase()
            pkg.components.forEach { component ->
                val rowContext = rowContextOf(component, packageContext)
                val remaining = unmatched(needles, rowContext)
                if (remaining.isNotEmpty() &&
                    component.items.any { item -> matchesItem(rowContext, item, remaining) }
                ) {
                    result += component.qualifiedName
                }
            }
        }
    }
}
