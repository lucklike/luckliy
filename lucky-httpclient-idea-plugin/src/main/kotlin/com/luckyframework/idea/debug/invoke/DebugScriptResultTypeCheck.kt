package com.luckyframework.idea.debug.invoke

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.psi.util.InheritanceUtil
import com.luckyframework.idea.LuckyModificationTrackers
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * 调试源码与目标方法类型的兼容性检查。
 *
 * 脚本/参数代码都是独立的类，与目标方法没有任何静态引用，IDE 的 Java
 * 检查看不到两者的类型关系；launcher 运行期用反射调用，类型不相干时
 * 直到 invoke/isInstance 才报错。这里在编辑期与执行入口做同语义的
 * 可赋值检查，两处场景方向相反但规则一致（完全不相干才报）：
 * - Result Script：handle 参数类型必须能接住方法返回值；
 * - Label Java：create() 返回类型的实例必须能作为目标参数传入。
 *
 * 两侧任一为接口时都放行：实际实例可能同时继承一侧并实现另一侧，
 * 静态无法排除命中；父类型（协变）与子类型（主动收窄）同样放行。
 * 任何无法静态解析的类型一律放行，避免误报。
 *
 * 纯逻辑在 [issueFor]/[argumentIssueFor]：类查询通过 [Probe] 注入，
 * 单元测试不依赖 PSI 环境。
 */
object DebugScriptResultTypeCheck {

    /** 类层次查询抽象；生产实现基于 PSI 索引。 */
    interface Probe {
        fun exists(fqn: String): Boolean
        fun isInterface(fqn: String): Boolean
        fun isInheritorOrSelf(childFqn: String, parentFqn: String): Boolean

        /**
         * 按简单名查项目内的类 FQN；仅在 import 全部落空时兜底。
         * 默认无命中：只注入层次信息的测试 Probe 不受影响。
         */
        fun findBySimpleName(name: String): List<String> = emptyList()
    }

    private const val OBJECT = "java.lang.Object"

    private val IMPORT = Regex("""(?m)^\s*import\s+(?:static\s+)?([\w.$]+(?:\.\*)?)\s*;""")

    private val ANNOTATION = Regex("""@\w+(\s*\([^{}]*\))?""")

    /** 类型文本的合法字符：标识符、包分隔符与嵌套类分隔符。 */
    private val TYPE_TEXT = Regex("""[A-Za-z_$][\w$.]*""")

    /** 基本类型 -> 包装类：launcher 的 accepts() 把两者视为互相兼容。 */
    private val WRAPPERS = mapOf(
        "boolean" to "java.lang.Boolean",
        "byte" to "java.lang.Byte",
        "short" to "java.lang.Short",
        "int" to "java.lang.Integer",
        "long" to "java.lang.Long",
        "float" to "java.lang.Float",
        "double" to "java.lang.Double",
        "char" to "java.lang.Character"
    )

    /** Result Script：handle 参数类型 vs 方法返回类型（项目级入口）。 */
    fun incompatibleIssue(
        project: Project,
        source: String,
        returnType: DebugParameter?
    ): DebugCodeSkeletonValidator.Issue? {
        val returnFqn = returnType?.typeName?.takeIf { it.isNotBlank() && it != "void" }
            ?: return null
        return projectIssue(project, source) { issueFor(source, returnFqn, it) }
    }

    /** Label Java：create() 返回类型 vs 目标参数类型（项目级入口）。 */
    fun incompatibleArgumentIssue(
        project: Project,
        source: String,
        parameter: DebugParameter?
    ): DebugCodeSkeletonValidator.Issue? {
        val parameterFqn = parameter?.typeName?.takeIf { it.isNotBlank() && it != "void" }
            ?: return null
        return projectIssue(project, source) { argumentIssueFor(source, parameterFqn, it) }
    }

    private fun projectIssue(
        project: Project,
        source: String,
        check: (Probe) -> DebugCodeSkeletonValidator.Issue?
    ): DebugCodeSkeletonValidator.Issue? {
        if (source.isBlank() || project.isDefault) {
            return null
        }
        return ReadAction.compute<DebugCodeSkeletonValidator.Issue?, RuntimeException> {
            check(PsiProbe(project))
        }
    }

    /** 纯逻辑层：脚本源码 + 方法返回类型 FQN + 注入的类查询。 */
    fun issueFor(
        source: String,
        returnFqn: String,
        probe: Probe
    ): DebugCodeSkeletonValidator.Issue? = check(
        source,
        returnFqn,
        DebugCodeSkeletonValidator.scriptEntryParameter(source),
        probe
    ) { declared, target ->
        "handle(result) parameter type '$declared' is incompatible with the method " +
            "return type '$target' — the launcher invokes handle() reflectively and " +
            "the call will fail with argument type mismatch"
    }

    /** 纯逻辑层：参数源码 + 目标参数类型 FQN + 注入的类查询。 */
    fun argumentIssueFor(
        source: String,
        parameterFqn: String,
        probe: Probe
    ): DebugCodeSkeletonValidator.Issue? = check(
        source,
        parameterFqn,
        DebugCodeSkeletonValidator.argumentEntryReturnType(source),
        probe
    ) { declared, target ->
        "create() return type '$declared' is incompatible with the parameter type " +
            "'$target' — the launcher passes the created value to the target method " +
            "and the call will fail with argument type mismatch"
    }

    /**
     * 公共判定：入口声明类型 [entry] 与目标类型 [targetFqn] 是否完全不相干。
     *
     * [message] 收到（声明侧简单名，目标侧简单名），由两处场景各自组装提示。
     */
    private fun check(
        source: String,
        targetFqn: String,
        entry: DebugCodeSkeletonValidator.EntryParameter?,
        probe: Probe,
        message: (declared: String, target: String) -> String
    ): DebugCodeSkeletonValidator.Issue? {
        if (entry == null) {
            return null
        }
        val declared = normalizeType(entry.typeText) ?: return null
        val target = normalizeType(targetFqn) ?: return null
        // 数组维度不同无法直接比较，保守放行
        if (declared.dimensions != target.dimensions) {
            return null
        }
        val imports = importNames(source)
        val declaredFqn = resolveTypeFqn(declared.component, imports, probe) ?: return null
        if (declaredFqn == OBJECT) {
            return null
        }
        // 基本类型统一映射成包装类（launcher accepts() 两者互认），
        // 映射后 int vs Integer 直接命中相等判断
        val targetComponent = WRAPPERS[target.component] ?: target.component
        if (declaredFqn == targetComponent) {
            return null
        }
        if (!probe.exists(targetComponent)) {
            return null
        }
        // 任一方向是接口：实际实例可能同时继承另一侧并实现它，静态无法排除
        if (probe.isInterface(declaredFqn) || probe.isInterface(targetComponent)) {
            return null
        }
        // 协变（声明类型是目标类型的父类型）与收窄（其子类型）都放行
        if (probe.isInheritorOrSelf(targetComponent, declaredFqn) ||
            probe.isInheritorOrSelf(declaredFqn, targetComponent)
        ) {
            return null
        }
        return DebugCodeSkeletonValidator.Issue(
            message(simpleName(declaredFqn), simpleName(targetComponent)),
            entry.startOffset,
            entry.endOffset
        )
    }

    /** 类型声明文本 -> 组件 FQN + 数组维度；无法识别的文本返回 null。 */
    private fun normalizeType(raw: String): TypeRef? {
        var text = ANNOTATION.replace(raw, " ").replace("...", "[]").trim()
        var dimensions = 0
        while (text.endsWith("[]")) {
            dimensions++
            text = text.removeSuffix("[]").trim()
        }
        text = text.substringBefore('<').trim()
        val token = text.split(' ').filterNot { it == "final" }.singleOrNull() ?: return null
        if (token.isEmpty() || !TYPE_TEXT.matches(token)) {
            return null
        }
        return TypeRef(token.replace('$', '.'), dimensions)
    }

    private fun importNames(source: String): List<String> {
        val stripped = source
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""(?m)//[^\n]*"""), " ")
        return IMPORT.findAll(stripped).map { it.groupValues[1] }.toList()
    }

    /**
     * 类型文本 -> FQN：基本类型直接映射包装类；全限定名直接用；
     * 简单名按显式 import、通配 import、java.lang 的顺序探测。
     * 全部落空再按简单名查项目索引（用户改类型时删了 import 的场景），
     * 唯一命中才采纳；多个同名类无法确定，返回 null 放行。
     */
    private fun resolveTypeFqn(name: String, imports: List<String>, probe: Probe): String? {
        WRAPPERS[name]?.let { return it }
        if ('.' in name) {
            return name.takeIf { probe.exists(it) }
        }
        imports.firstOrNull { it.endsWith(".$name") && probe.exists(it) }?.let { return it }
        val candidates = imports
            .filter { it.endsWith(".*") }
            .map { it.removeSuffix("*") + name } + "java.lang.$name"
        candidates.firstOrNull { probe.exists(it) }?.let { return it }
        return probe.findBySimpleName(name).singleOrNull()
    }

    private fun simpleName(fqn: String): String = fqn.substringAfterLast('.')

    private class TypeRef(val component: String, val dimensions: Int)

    /** 同一 PSI 结构版本内的类查询结果；只缓存名称/布尔值，不持有 PSI 引用。 */
    private class ProbeCache {
        @Volatile
        var key: Pair<Long, Long>? = null

        val exists = ConcurrentHashMap<String, Boolean>()
        val interfaces = ConcurrentHashMap<String, Boolean>()
        val inheritors = ConcurrentHashMap<InheritanceQuery, Boolean>()
        val simpleNames = ConcurrentHashMap<String, List<String>>()

        @Synchronized
        fun ensureCurrent(current: Pair<Long, Long>) {
            if (key == current) {
                return
            }
            key = current
            exists.clear()
            interfaces.clear()
            inheritors.clear()
            simpleNames.clear()
        }

        fun clear() {
            key = null
            exists.clear()
            interfaces.clear()
            inheritors.clear()
            simpleNames.clear()
        }
    }

    private data class InheritanceQuery(val child: String, val parent: String)

    private val caches = Collections.synchronizedMap(WeakHashMap<Project, ProbeCache>())

    private fun cacheOf(project: Project): ProbeCache =
        synchronized(caches) { caches.getOrPut(project) { ProbeCache() } }

    /** 声明结构或项目根变化后查询结果可能变化，按两个版本号分组缓存。 */
    private fun currentCacheKey(project: Project): Pair<Long, Long> =
        LuckyModificationTrackers.structure(project).modificationCount to
            LuckyModificationTrackers.roots(project)

    /** 基于 PSI 索引的实现；必须在 read action 内使用。 */
    private class PsiProbe(private val project: Project) : Probe {

        private val facade = JavaPsiFacade.getInstance(project)
        private val scope = GlobalSearchScope.allScope(project)
        private val cache = cacheOf(project)

        private fun ensureCache() {
            val current = currentCacheKey(project)
            if (cache.key != current) {
                cache.ensureCurrent(current)
            }
        }

        override fun exists(fqn: String): Boolean {
            ensureCache()
            cache.exists[fqn]?.let { return it }
            ProgressManager.checkCanceled()
            val value = find(fqn) != null
            cache.exists[fqn] = value
            return value
        }

        override fun isInterface(fqn: String): Boolean {
            ensureCache()
            cache.interfaces[fqn]?.let { return it }
            if (!exists(fqn)) {
                cache.interfaces[fqn] = false
                return false
            }
            ProgressManager.checkCanceled()
            val value = find(fqn)?.isInterface == true
            cache.interfaces[fqn] = value
            return value
        }

        override fun isInheritorOrSelf(childFqn: String, parentFqn: String): Boolean {
            ensureCache()
            val query = InheritanceQuery(childFqn, parentFqn)
            cache.inheritors[query]?.let { return it }
            ProgressManager.checkCanceled()
            val child = find(childFqn)
            val value = if (child == null) {
                false
            } else {
                // 同名类可能多处存在，逐个比对；任一祖先链命中即认为兼容
                facade.findClasses(parentFqn, scope).any {
                    ProgressManager.checkCanceled()
                    InheritanceUtil.isInheritorOrSelf(child, it, true)
                }
            }
            cache.inheritors[query] = value
            return value
        }

        override fun findBySimpleName(name: String): List<String> {
            ensureCache()
            cache.simpleNames[name]?.let { return it }
            ProgressManager.checkCanceled()
            val value = PsiShortNamesCache.getInstance(project)
                .getClassesByName(name, scope)
                .mapNotNull { it.qualifiedName }
                .toList()
            cache.simpleNames[name] = value
            return value
        }

        private fun find(fqn: String) = facade.findClass(fqn, scope)
    }
}
