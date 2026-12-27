package com.luckyframework.idea.debug.invoke

/**
 * 校验收件源码是否仍保留 launcher 可执行的基本骨架。
 *
 * 骨架由 [DebugCodeArguments.skeleton] 与 [DebugResultScript.skeleton] 生成：
 * 类上标注 `@Component`、类名固定、入口方法为 public 实例方法。用户正常只改
 * 方法体；一旦误删注解、改掉类名或把入口改成 static，launcher 要等到编译、
 * 反射失败后才报错。这里在编辑期给出同样的约束，让错误直接标在代码区域，
 * 并在执行前拦截。
 *
 * 只做文本级检查：先剔除注释与字符串内容，再匹配类声明、注解与方法签名。
 * 剔除采用等长替换（字符逐个改成空格），错误范围与原文偏移一一对应，
 * 可直接用于编辑器高亮。真正的判据仍在 launcher（编译、反射与 Spring Bean 创建）。
 */
object DebugCodeSkeletonValidator {

    /**
     * 一条骨架错误：消息 + 在源码中的定位范围。
     *
     * [startOffset]/[endOffset] 是半开区间，可直接交给编辑器 markupModel
     * 画波浪线；文档为空时可能退化为零长度区间，由调用方跳过。
     */
    class Issue(val message: String, val startOffset: Int, val endOffset: Int)

    /** 入口方法约定：方法名、参数个数与提示用的签名文本。 */
    private class Entry(val name: String, val parameterCount: Int, val signature: String)

    private val CREATE = Entry("create", 0, "create()")
    private val HANDLE = Entry("handle", 1, "handle(result)")

    /** 类声明：名称后必须是分隔符，避免 `LuckyDebugArg1` 命中 `LuckyDebugArg10`。 */
    private val CLASS_DECLARATION = Regex("""\bclass\s+([A-Za-z_$][\w$]*)""")

    /** @Component 允许简单名或全限定名；`\b` 排除 `@ComponentScan`。 */
    private val COMPONENT_ANNOTATION = Regex("""@\s*(?:[A-Za-z_$][\w$]*\.)*Component\b""")

    /** 参数列表末尾的参数名：它之前的全部文本是类型声明。 */
    private val PARAMETER_NAME = Regex("""[A-Za-z_$][\w$]*\s*$""")

    /** 方法修饰符关键字：返回类型总是位于最后一个修饰符之后、方法名之前。 */
    private val MODIFIER_KEYWORD = Regex(
        """\b(public|protected|private|static|final|synchronized|native|abstract|default|strictfp)\b"""
    )

    /**
     * 方法声明：从行首到方法名之间只有修饰符与返回类型，
     * 参数列表允许跨行（泛型参数里可以出现逗号），之后必须有方法体 `{`。
     */
    private fun methodPattern(name: String) = Regex(
        """(?m)^[ \t]*([^\n;{}]*?)\b${Regex.escape(name)}\s*\(([^)]*)\)[^\n;{}]*\{"""
    )

    /** Label Java 参数：类名由参数 index 决定，入口是 `create()`。 */
    fun validateArgument(index: Int, source: String): List<String> =
        argumentIssues(index, source).map { it.message }

    /** Result Script：类名固定，入口是 `handle(result)`。 */
    fun validateScript(source: String): List<String> =
        scriptIssues(source).map { it.message }

    /** Label Java 参数的骨架错误，带编辑器可用的定位范围。 */
    fun argumentIssues(index: Int, source: String): List<Issue> =
        issues(source, DebugCodeArguments.classNameOf(index), CREATE)

    /** Result Script 的骨架错误，带编辑器可用的定位范围。 */
    fun scriptIssues(source: String): List<Issue> =
        issues(source, DebugResultScript.CLASS_NAME, HANDLE)

    private fun issues(source: String, className: String, entry: Entry): List<Issue> {
        if (source.isBlank()) {
            // 空文本由编码器/launcher 报「代码为空」，这里不重复提示
            return emptyList()
        }
        val code = codeOnly(source)
        val errors = ArrayList<Issue>(3)
        val classMatch = CLASS_DECLARATION.findAll(code).firstOrNull { it.groupValues[1] == className }
        // 类名被改时定位到最近的类声明；完全删掉时退回第一行
        val locate = classMatch ?: CLASS_DECLARATION.find(code)
        val fallback = locate?.let { it.range.first to it.range.last + 1 }
            ?: (0 to (code.indexOf('\n').takeIf { it >= 0 }?.coerceAtLeast(1) ?: code.length))
        if (!hasComponent(code, className)) {
            errors += Issue(
                "Missing @Component on class $className — the launcher creates the instance through Spring",
                fallback.first,
                fallback.second
            )
        }
        if (classMatch == null) {
            errors += Issue(
                "Keep the class declaration: public class $className",
                fallback.first,
                fallback.second
            )
        }
        val declaration = entryDeclaration(code, entry)
        if (declaration == null) {
            errors += Issue("Missing ${entry.signature} method", fallback.first, fallback.second)
        } else {
            val message = when {
                declaration.isStatic ->
                    "${entry.signature} must be an instance method (remove static)"

                !declaration.isPublic -> "${entry.signature} must be public"

                declaration.parameterCount != entry.parameterCount -> if (entry.parameterCount == 0) {
                    "${entry.signature} must not take parameters"
                } else {
                    "${entry.signature} must take exactly one result parameter"
                }

                else -> null
            }
            if (message != null) {
                errors += Issue(message, declaration.nameStart, declaration.nameEnd)
            }
        }
        return errors
    }

    /**
     * @Component 必须标注在骨架类上：只接受类声明之前出现的注解。
     * 方法上的 `@Component`（或其它类上的）不能开启容器创建。
     */
    private fun hasComponent(code: String, className: String): Boolean {
        val declaration = Regex("""\bclass\s+${Regex.escape(className)}\b""").find(code)
        val scope = if (declaration == null) code else code.substring(0, declaration.range.first)
        return COMPONENT_ANNOTATION.containsMatchIn(scope)
    }

    /**
     * 取满足入口签名的第一个声明；都不满足时返回第一个声明，
     * 用于给出最接近的修复提示（static/可见性/参数个数）。
     */
    private fun entryDeclaration(code: String, entry: Entry): MethodDeclaration? {
        val declarations = declarations(code, entry)
        if (declarations.isEmpty()) {
            return null
        }
        return declarations.firstOrNull {
            it.isPublic && !it.isStatic && it.parameterCount == entry.parameterCount
        } ?: declarations.first()
    }

    /** 入口方法名的全部声明，按源码出现顺序。 */
    private fun declarations(code: String, entry: Entry): List<MethodDeclaration> =
        methodPattern(entry.name).findAll(code)
            .map { match -> declaration(match, entry.name) }
            .toList()

    private fun declaration(match: MatchResult, name: String): MethodDeclaration {
        val nameInMatch = Regex("""\b${Regex.escape(name)}\b""").find(match.value)
        val parameters = match.groups[2]
        return MethodDeclaration(
            modifiers = match.groupValues[1],
            modifiersStart = match.groups[1]?.range?.first ?: match.range.first,
            parameterCount = parameterCount(match.groupValues[2]),
            nameStart = match.range.first + (nameInMatch?.range?.first ?: 0),
            nameEnd = match.range.first + (nameInMatch?.range?.last?.plus(1) ?: match.value.length),
            parameterText = parameters?.value.orEmpty(),
            // groups 的 range 是输入文本内的绝对偏移，不需再加 match 起始
            parameterStart = parameters?.range?.first ?: 0,
            parameterEnd = parameters?.let { it.range.last + 1 } ?: 0
        )
    }

    /** 入口参数：类型文本 + 在源码中的定位范围（含修饰符，不含参数名）。 */
    class EntryParameter(val typeText: String, val startOffset: Int, val endOffset: Int)

    /**
     * Result Script 的 handle 入口参数声明。
     *
     * 只有恰好一个 public 实例单参 handle 声明时返回；存在多个重载时
     * launcher 按 accepts() 运行期挑选，静态无法确定命中哪个，不报类型问题。
     */
    fun scriptEntryParameter(source: String): EntryParameter? {
        if (source.isBlank()) {
            return null
        }
        val candidates = declarations(codeOnly(source), HANDLE)
            .filter { it.isPublic && !it.isStatic && it.parameterCount == 1 }
        if (candidates.size != 1) {
            return null
        }
        val declaration = candidates.single()
        val text = declaration.parameterText
        val nameMatch = PARAMETER_NAME.find(text) ?: return null
        val typeText = text.substring(0, nameMatch.range.first).trim()
        if (typeText.isEmpty()) {
            return null
        }
        val start = declaration.parameterStart + (text.length - text.trimStart().length)
        return EntryParameter(typeText, start, start + typeText.length)
    }

    /**
     * Label Java 参数 create() 的声明返回类型。
     *
     * 只有恰好一个 public 实例零参 create 声明时返回；注解与修饰符保留在
     * 文本里，由调用方的类型解析统一剔除。类名是否被改由结构校验负责，
     * 这里不重复判断。
     */
    fun argumentEntryReturnType(source: String): EntryParameter? {
        if (source.isBlank()) {
            return null
        }
        val candidates = declarations(codeOnly(source), CREATE)
            .filter { it.isPublic && !it.isStatic && it.parameterCount == 0 }
        if (candidates.size != 1) {
            return null
        }
        val declaration = candidates.single()
        val text = declaration.modifiers
        val lastModifier = MODIFIER_KEYWORD.findAll(text).lastOrNull()
        val from = lastModifier?.range?.last?.plus(1) ?: 0
        val typeText = text.substring(from).trim()
        if (typeText.isEmpty()) {
            return null
        }
        val start = declaration.modifiersStart + text.indexOf(typeText, from)
        return EntryParameter(typeText, start, start + typeText.length)
    }

    /** 顶层逗号计数参数；`Map<String, Object>` 里的逗号不算。 */
    private fun parameterCount(text: String): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return 0
        }
        var depth = 0
        var count = 1
        for (char in trimmed) {
            when (char) {
                '<' -> depth++
                '>' -> if (depth > 0) depth--
                ',' -> if (depth == 0) count++
            }
        }
        return count
    }

    private class MethodDeclaration(
        val modifiers: String,
        val modifiersStart: Int,
        val parameterCount: Int,
        val nameStart: Int,
        val nameEnd: Int,
        val parameterText: String,
        val parameterStart: Int,
        val parameterEnd: Int
    ) {

        val isStatic: Boolean = Regex("""\bstatic\b""").containsMatchIn(modifiers)

        val isPublic: Boolean = Regex("""\bpublic\b""").containsMatchIn(modifiers)
    }

    /**
     * 把注释与字符串内容替换为空格，只留下代码骨架形状。
     *
     * 逐字符等长替换（换行保留），返回文本与原文长度一致，正则匹配到的
     * 偏移可直接用于原文高亮；注释里的 `@Component`、字符串里的
     * `class LuckyDebugArg0` 都不能算数。
     */
    private fun codeOnly(source: String): String {
        val chars = source.toCharArray()
        val length = chars.size

        fun blank(from: Int, to: Int) {
            for (index in from until to.coerceAtMost(length)) {
                if (chars[index] != '\n') {
                    chars[index] = ' '
                }
            }
        }

        var index = 0
        while (index < length) {
            when {
                index + 1 < length && chars[index] == '/' && chars[index + 1] == '/' -> {
                    val start = index
                    while (index < length && chars[index] != '\n') {
                        index++
                    }
                    blank(start, index)
                }

                index + 1 < length && chars[index] == '/' && chars[index + 1] == '*' -> {
                    val start = index
                    index += 2
                    while (index < length &&
                        !(chars[index] == '*' && index + 1 < length && chars[index + 1] == '/')
                    ) {
                        index++
                    }
                    if (index < length) {
                        index += 2
                    }
                    blank(start, index)
                }

                chars[index] == '"' || chars[index] == '\'' -> {
                    val quote = chars[index]
                    val start = index
                    index++
                    while (index < length && chars[index] != quote) {
                        // 跳过转义字符，避免 \" 提前结束字符串
                        if (chars[index] == '\\') {
                            index++
                        }
                        index++
                    }
                    if (index < length) {
                        index++
                    }
                    blank(start, index)
                }

                else -> index++
            }
        }
        return String(chars)
    }
}
