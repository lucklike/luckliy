package com.luckyframework.idea.navigator

import com.intellij.openapi.diagnostic.Logger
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
import com.luckyframework.idea.spel.settings.LuckyHttpClientSettings
import com.luckyframework.idea.spel.symbol.SpelRuntimeSymbols
import com.luckyframework.idea.spel.symbol.SpelSymbol
import com.luckyframework.idea.spel.symbol.SpelSymbolKind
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
    OTHER("other", 6.0)
}

/**
 * 容器节点类型：项目模块、外部库容器，或外部库中的单个依赖包。
 *
 * [LIBRARY] 是固定的「External Libraries」节点，[JAR] 是它下面的
 * 单个依赖库（通常是一个三方 jar），按库名区分组件来源。
 */
enum class LuckyProjectKind { MODULE, LIBRARY, JAR }

/** 顶层节点清单：项目模块按名称排序，外部依赖库固定排在最后。 */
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
        append('P').append(node.name).append('\u0001').append(node.kind).append('\u0002')
        for (group in node.groups) {
            append('G').append(group.kind).append('\u0001')
                .append(group.title).append('\u0001')
                .append(group.priority).append('\u0002')
            for (pkg in group.packages) {
                append('K').append(pkg.name).append('\u0002')
                for (component in pkg.components) {
                    append('C').append(component.qualifiedName).append('\u0001')
                        .append(component.title).append('\u0001')
                        .append(component.subtitle ?: "\u0000").append('\u0001')
                        .append(component.baseUrl?.text ?: "\u0000").append('\u0001')
                        .append(component.comment?.text ?: "\u0000").append('\u0002')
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
 */
data class LuckyProjectNode(
    val name: String,
    val groups: List<LuckyGroupNode>,
    val kind: LuckyProjectKind = LuckyProjectKind.MODULE,
    val children: List<LuckyProjectNode> = emptyList()
) {

    /** 该节点自身分组下的组件数。 */
    val ownComponentCount: Int get() = groups.sumOf { it.components.size }

    /** 该节点及全部子节点下的组件总数，用于行内计数。 */
    val componentCount: Int get() = ownComponentCount + children.sumOf { it.componentCount }
}

/**
 * 一个分组，按包名再分一级，组件行展示在包节点下。
 *
 * [title] 是文件夹名称，来自组件注解的 `group`；[priority] 越小越靠前，
 * 来自组件注解的 `priority`（同一组取组内最小值）。[kind] 只作为无法读取
 * 注解属性时的兜底类型和组件项渲染依据，不代表显示名称。
 */
data class LuckyGroupNode(
    val kind: LuckyGroupKind,
    val packages: List<LuckyPackageNode>,
    val title: String = kind.title,
    val priority: Double = kind.priority
) {

    /** 分组下的全部组件；需要平铺列表的调用方直接使用。 */
    val components: List<LuckyComponentNode> get() = packages.flatMap { it.components }
}

/** 分组内的包节点：[name] 是完整包名，无包声明的组件统一使用「默认包」。 */
data class LuckyPackageNode(val name: String, val components: List<LuckyComponentNode>)

/**
 * 一个 Lucky 组件。
 *
 * [subtitle] 是行内副文本：HTTP 接口写类级 baseUrl，其余组件写包名，
 * 让同一分组内的组件仍然可区分。[baseUrl] 是同一 URL 的富文本版本
 * （SpEL 着色、`${...}` 折叠、悬停文档与点击跳转），非 HTTP 组件为 null。
 * [comment] 是类声明上的注释，与接口方法注释共用折叠展示逻辑。
 */
data class LuckyComponentNode(
    val title: String,
    val qualifiedName: String,
    val subtitle: String?,
    val psiClass: PsiClass,
    val items: List<LuckyItemNode>,
    val baseUrl: LuckyPathPresentation? = null,
    val comment: LuckyComment? = null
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
     * 方法为 null。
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
        override val comment: LuckyComment? = null
    ) : LuckyItemNode()

    /** SpEL 函数：灰色文字是方法签名或返回类型。 */
    data class Function(
        override val name: String,
        override val subtitle: String?,
        override val element: PsiElement,
        override val comment: LuckyComment? = null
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

    /** 三路来源合并后的一项：同一全限定名只保留首次出现的分组与类实例。 */
    private class LuckySource(
        val psiClass: PsiClass,
        val kind: LuckyGroupKind,
        val type: String,
        val group: String,
        val priority: Double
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
        if (sources.isEmpty()) {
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
        if (moduleSources.isNotEmpty()) {
            nodes += moduleNodes(project, moduleSources, previousByName, dirtyModules)
        }
        if (librarySources.isNotEmpty()) {
            // 依赖库只读；源码模块的声明变化不会改变外部库分组，直接复用旧节点
            val reusableLibrary = if (dirtyModules != null) {
                previous?.projects?.firstOrNull { it.kind == LuckyProjectKind.LIBRARY }
            } else {
                null
            }
            nodes += reusableLibrary ?: externalLibrariesNode(project, librarySources)
        }
        return LuckyNavigatorModel(nodes)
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
     * `ldemo` 之下时作为 `ldemo` 的子节点。没有任何 Lucky 组件的模块会被
     * 剪掉；父模块即使自身没有组件，只要子模块有组件也会保留，用于承载层级。
     */
    private fun moduleNodes(
        project: Project,
        sources: List<LuckySource>,
        previousByName: Map<String, LuckyProjectNode>,
        dirtyModules: Set<String>?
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
            val node = projectNode(
                project,
                name,
                byModule[name].orEmpty(),
                LuckyProjectKind.MODULE,
                children
            )
            return node.takeIf { it.componentCount > 0 }
        }

        return topLevel.sortedWith(String.CASE_INSENSITIVE_ORDER).mapNotNull { nodeOf(it) }
    }

    /**
     * 外部库树：`External Libraries` 下按依赖库（通常是一个三方 jar）分节点，
     * 每个 jar 节点下再按固定分组、包、组件展示。
     */
    private fun externalLibrariesNode(project: Project, sources: List<LuckySource>): LuckyProjectNode {
        val jars = sources
            .groupBy { libraryNameOf(project, it.psiClass) }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { (name, entries) ->
                projectNode(project, name, entries, LuckyProjectKind.JAR)
            }
        return LuckyProjectNode(
            EXTERNAL_LIBRARIES,
            emptyList(),
            LuckyProjectKind.LIBRARY,
            jars
        )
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
                                runCatching { componentNode(project, source.psiClass, source.type) }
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

    private fun componentNode(project: Project, psiClass: PsiClass, type: String): LuckyComponentNode {
        val items = when (type) {
            TYPE_API, TYPE_DATABASE -> apiItemsOf(project, psiClass)
            TYPE_FUNCTION -> functionItemsOf(project, psiClass)
            else -> apiItemsOf(project, psiClass) + functionItemsOf(project, psiClass)
        }
        val baseUrl = LuckyRequestInfo.baseUrlPresentationOf(project, psiClass)
        return LuckyComponentNode(
            title = psiClass.name ?: psiClass.qualifiedName.orEmpty(),
            qualifiedName = psiClass.qualifiedName.orEmpty(),
            subtitle = baseUrl?.text ?: packageOf(psiClass),
            psiClass = psiClass,
            items = items,
            baseUrl = baseUrl,
            comment = componentCommentOf(project, psiClass)
        )
    }

    /**
     * 接口方法：自身声明的 + 从父接口/父类继承的，只取非静态、非构造方法。
     *
     * `@StdHttpClient` 接口的所有方法都会被代理成请求，请求方法按运行期规则
     * 取值（见 [httpMethodOf]）。路径优先取方法上的注解 URL，其次回退到 YAML
     * 中的 `method-configs.<apiId>.path`，都没有时显示 `/`。HTTP 方法固定排在
     * 非 HTTP 方法前面（同一组内保持声明顺序）。
     */
    private fun apiItemsOf(project: Project, psiClass: PsiClass): List<LuckyItemNode.Api> {
        val entry = StdHttpClientIndex.getInstance(project).entryOf(psiClass)
        val apiIdByMethod = entry?.methods?.associate { it.method to it.apiId }.orEmpty()
        return LuckyApiMethods.of(psiClass)
            .map { method ->
                val apiId = apiIdByMethod[method] ?: method.name
                val httpMethod = LuckyRequestInfo.httpMethodOf(method, entry, apiId)
                val path = LuckyRequestInfo.pathPresentationOf(method, entry, apiId, httpMethod)
                LuckyItemNode.Api(
                    name = method.name,
                    httpMethod = httpMethod,
                    subtitle = path?.text,
                    signature = if (httpMethod == null) methodSignatureOf(method, psiClass) else null,
                    element = method,
                    ownerClass = psiClass,
                    path = path,
                    declaredIn = method.containingClass?.takeIf { it != psiClass }?.name,
                    comment = methodCommentOf(project, psiClass, method)
                )
            }
            // sortedBy 是稳定排序：两组内部保持方法声明顺序
            .sortedBy { it.httpMethod == null }
    }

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
                    comment = (declaration as? PsiMethod)?.let { methodCommentOf(project, psiClass, it) }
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
                    comment = methodCommentOf(project, psiClass, method)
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

        /** 根注解兜底的组件来源；其分组可能来自上层注解，不能覆盖标准客户端约定。 */
        private const val SOURCE_ROOT = "root"

        /** 无包声明的组件统一归入该包节点。 */
        const val DEFAULT_PACKAGE = "Default Package"

        /** 依赖 jar 中 Lucky 组件的顶层节点名称，与 Project 视图的命名保持一致。 */
        const val EXTERNAL_LIBRARIES = "External Libraries"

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
