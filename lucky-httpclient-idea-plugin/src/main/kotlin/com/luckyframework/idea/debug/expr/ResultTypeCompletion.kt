package com.luckyframework.idea.debug.expr

import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.luckyframework.idea.spel.completion.LUCKY_FRAMEWORK_PREFIX
import com.luckyframework.idea.spel.evaluator.EvaluatorPolicy

/**
 * Result 表达式的类型候选与 `T(...)` 静态成员。
 *
 * Result 页的补全没有注解上下文（没有 `@SPELImport` 的导入包），类型只来自
 * 项目类路径：`T(`、`new`、`instanceof` 之后按「常用纯计算包短名 + 项目类全限定名」
 * 给出候选，规则与求值引擎（[EvaluatorPolicy.SIMPLE_TYPE_PACKAGES]）保持一致，
 * 插入的文本运行期一定能解析。
 *
 * `T(Math)` 这类类型引用之后只列静态成员：SpEL 通过反射访问 `Class`，
 * 实例成员在这个位置不可用。
 */
internal class ResultTypeCompletion(private val project: Project) {

    /**
     * `T(`、`new`、`instanceof` 之后的类型候选。
     *
     * [word] 是光标前的当前单词，[typePrefix] 是已经输入并确认的包限定前缀
     * （`T(java.util.Arr` 为 `java.util.`）。无前缀时按简单名做包含匹配；
     * 有前缀时按限定名匹配，插入名去掉已输入的包前缀，避免把包路径重复插一遍。
     */
    fun typeCandidates(word: String, typePrefix: String): List<TypeCandidate> {
        if (DumbService.isDumb(project)) {
            return emptyList()
        }
        val facade = JavaPsiFacade.getInstance(project)
        val scope = GlobalSearchScope.allScope(project)
        val candidates = LinkedHashMap<String, TypeCandidate>()
        val commonPackages = HashSet<String>()

        fun consider(psiClass: PsiClass) {
            if (candidates.size >= MAX_COLLECTED) {
                return
            }
            val simpleName = psiClass.name ?: return
            val qualifiedName = psiClass.qualifiedName ?: return
            val insertText = insertName(qualifiedName, typePrefix) ?: return
            if (!matches(simpleName, qualifiedName, word, typePrefix)) {
                return
            }
            if (candidates.containsKey(qualifiedName)) {
                return
            }
            candidates[qualifiedName] = TypeCandidate(simpleName, qualifiedName, insertText)
            if (packageOf(qualifiedName) in EvaluatorPolicy.SIMPLE_TYPE_PACKAGES) {
                commonPackages += qualifiedName
            }
        }

        // 已输入包前缀：该包的直接成员优先，避免被短名缓存的哈希序挤掉
        if (typePrefix.isNotEmpty()) {
            facade.findPackage(typePrefix.removeSuffix("."))?.classes?.forEach(::consider)
        }
        // 常用纯计算包：T(Math)/T(List) 等可以省略包名，输入首字母后必须稳定出现
        for (packageName in EvaluatorPolicy.SIMPLE_TYPE_PACKAGES) {
            facade.findPackage(packageName)?.classes?.forEach(::consider)
        }
        addShortNameCandidates(scope, word, candidates.keys, ::consider)

        return candidates.values.sortedWith(
            compareBy<TypeCandidate> { rank(it, word, typePrefix) }
                .thenBy { if (it.qualifiedName in commonPackages) 0 else 1 }
                .thenBy { it.simpleName.lowercase() }
                .thenBy { it.qualifiedName }
        ).take(MAX_TYPE_CANDIDATES)
    }

    /**
     * `T(...)` 中类型名对应的静态字段与方法。
     *
     * 类型解析顺序：全限定名直查 → 常用纯计算包短名 → 项目短名缓存
     * （框架类优先），与求值引擎的解析规则一致。类型不存在时返回空列表，
     * 由调用方决定是否回退。
     */
    fun staticMembers(typeName: String): List<StaticMember> {
        if (DumbService.isDumb(project)) {
            return emptyList()
        }
        val psiClass = findTypeReference(typeName) ?: return emptyList()
        val members = ArrayList<StaticMember>()
        val seen = HashSet<String>()
        for (field in psiClass.allFields) {
            if (!isPublicStatic(field)) {
                continue
            }
            val name = field.name
            if (!seen.add(name)) {
                continue
            }
            members += StaticMember(name, field.type.presentableText, null, field)
        }
        for (method in psiClass.allMethods) {
            if (method.isConstructor || !isPublicStatic(method)) {
                continue
            }
            // 重载方法同名不同参：按签名去重，保留每个可调用的重载
            val signature = signatureOf(method)
            if (!seen.add(signature)) {
                continue
            }
            members += StaticMember(
                method.name,
                method.returnType?.presentableText ?: "void",
                presentationOf(method),
                method
            )
        }
        return members
    }

    /** 短名候选：按「完全相同 > 前缀命中 > 仅包含」分桶，保证高相关类型先入列表。 */
    private fun addShortNameCandidates(
        scope: GlobalSearchScope,
        word: String,
        collected: Set<String>,
        consider: (PsiClass) -> Unit
    ) {
        val cache = runCatching { PsiShortNamesCache.getInstance(project) }.getOrNull() ?: return
        val names = runCatching { cache.allClassNames }.getOrElse { return }
        val exact = ArrayList<String>()
        val prefixed = ArrayList<String>()
        val contained = ArrayList<String>()
        for (shortName in names) {
            // 已输入包前缀时短名只是粗筛：最终仍按限定名匹配，子包里的同名类会被排除
            if (word.isNotEmpty() && !shortName.contains(word, true)) {
                continue
            }
            when {
                word.isEmpty() || shortName.equals(word, true) -> exact += shortName
                shortName.startsWith(word, true) -> prefixed += shortName
                else -> contained += shortName
            }
        }
        exact.sort()
        prefixed.sort()
        contained.sort()

        outer@ for (bucket in listOf(exact, prefixed, contained)) {
            for (shortName in bucket) {
                if (collected.size >= MAX_COLLECTED) {
                    break@outer
                }
                val classes = runCatching {
                    cache.getClassesByName(shortName, scope)
                }.getOrElse { PsiClass.EMPTY_ARRAY }
                // 同名类全部列出（右侧限定名区分），框架类优先：短名缓存的首个
                // 同名类可能是无关依赖，与 SpEL 补全的取舍保持一致
                classes.sortedByDescending {
                    it.qualifiedName?.startsWith(LUCKY_FRAMEWORK_PREFIX) == true
                }.forEach(consider)
            }
        }
    }

    /** 插入文本：无前缀时按常用包决定短名/全限定名，有前缀时去掉已输入的包前缀。 */
    private fun insertName(qualifiedName: String, typePrefix: String): String? {
        if (typePrefix.isEmpty()) {
            return if (packageOf(qualifiedName) in EvaluatorPolicy.SIMPLE_TYPE_PACKAGES) {
                qualifiedName.substringAfterLast('.')
            } else {
                qualifiedName
            }
        }
        if (!qualifiedName.startsWith(typePrefix, false)) {
            return null
        }
        return qualifiedName.substring(typePrefix.length).takeIf { it.isNotEmpty() }
    }

    private fun matches(
        simpleName: String,
        qualifiedName: String,
        word: String,
        typePrefix: String
    ): Boolean {
        if (word.isEmpty()) {
            return true
        }
        if (typePrefix.isNotEmpty()) {
            return qualifiedName.startsWith(typePrefix, false) &&
                qualifiedName.substring(typePrefix.length).startsWith(word, true)
        }
        return simpleName.contains(word, true)
    }

    /** 排序组：完全相同 > 前缀命中 > 仅包含。 */
    private fun rank(candidate: TypeCandidate, word: String, typePrefix: String): Int {
        if (word.isEmpty()) {
            return 0
        }
        val visible = if (typePrefix.isEmpty()) {
            candidate.simpleName
        } else {
            candidate.qualifiedName.substring(typePrefix.length)
        }
        return when {
            visible.equals(word, true) -> 0
            visible.startsWith(word, true) -> 1
            else -> 2
        }
    }

    private fun packageOf(qualifiedName: String): String =
        qualifiedName.substringBeforeLast('.', "")

    private fun isPublicStatic(member: PsiModifierListOwner): Boolean =
        member.hasModifierProperty(PsiModifier.PUBLIC) &&
            member.hasModifierProperty(PsiModifier.STATIC)

    private fun signatureOf(method: PsiMethod): String {
        val parameters = method.parameterList.parameters.joinToString(", ") {
            it.type.presentableText
        }
        return "${method.name}($parameters)"
    }

    private fun presentationOf(method: PsiMethod): String {
        val parameters = method.parameterList.parameters.joinToString(", ") {
            "${it.type.presentableText} ${it.name}"
        }
        return "${method.name}($parameters)"
    }

    /** 类型引用的类查找：全限定名 → 常用包短名 → 短名缓存（框架类优先）。 */
    private fun findTypeReference(typeName: String): PsiClass? {
        val cleaned = cleanTypeName(typeName) ?: return null
        val facade = JavaPsiFacade.getInstance(project)
        val scope = GlobalSearchScope.allScope(project)
        facade.findClass(cleaned, scope)?.let { return it }
        if (!cleaned.contains('.')) {
            for (packageName in EvaluatorPolicy.SIMPLE_TYPE_PACKAGES) {
                facade.findClass("$packageName.$cleaned", scope)?.let { return it }
            }
        }
        if (cleaned.contains('.')) {
            return null
        }
        val candidates = runCatching {
            PsiShortNamesCache.getInstance(project).getClassesByName(cleaned, scope)
        }.getOrElse { PsiClass.EMPTY_ARRAY }
        return candidates.firstOrNull { it.qualifiedName?.startsWith(LUCKY_FRAMEWORK_PREFIX) == true }
            ?: candidates.firstOrNull()
    }

    private fun cleanTypeName(typeName: String): String? {
        var name = typeName.trim()
        while (name.endsWith("[]")) {
            name = name.removeSuffix("[]").trim()
        }
        if (name.endsWith("...")) {
            name = name.removeSuffix("...").trim()
        }
        val generic = name.indexOf('<')
        if (generic >= 0) {
            name = name.substring(0, generic).trim()
        }
        name = name.substringAfterLast(' ').trim()
        return name.takeIf { it.isNotEmpty() }
    }

    private companion object {
        /** 与 SpEL 补全一致的类型候选上限，避免一次补全解析过多类。 */
        const val MAX_TYPE_CANDIDATES = 200

        /** 收集上限：按相关度排序后再截断，避免哈希序让高相关类型被提前丢弃。 */
        const val MAX_COLLECTED = MAX_TYPE_CANDIDATES * 2
    }
}

/** 一个类型候选：列表展示简单类名，右侧显示限定名，插入文本按 `T()` 规则计算。 */
internal data class TypeCandidate(
    val simpleName: String,
    val qualifiedName: String,
    /** 实际插入的文本：无前缀时按常用包决定短名/全限定名，有前缀时去掉包前缀。 */
    val insertText: String
)

/** `T(...)` 之后的静态成员：字段的 [signature] 为 null，方法携带展示签名。 */
internal data class StaticMember(
    val name: String,
    val typeText: String,
    val signature: String?,
    val psi: PsiNamedElement
)
