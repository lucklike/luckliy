package com.luckyframework.idea.debug.invoke

/**
 * 骨架重置时的结构合并：类注解、类声明与入口方法签名取自模板；
 * import 区、入口方法体与类体内外的其它成员（字段、工具方法、内部类）保留用户代码。
 *
 * 模板（Args 的 create() 骨架、Result 的 handle() 骨架）与当前文本都按
 * “类声明 → 类体 → 同名入口方法”定位；入口方法被改名或删除时保留整个类体，
 * 在类体开头恢复标准入口方法；只有类结构本身无法解析时才回退到模板。
 */
object DebugCodeSkeletonBody {

    /**
     * 用 [template] 的结构 + [current] 的 import 区、入口方法体与其它成员合成重置结果。
     *
     * 只替换被改坏的类声明、@Component 与入口方法签名；用户增删的 import、
     * import 区内的注释、入口方法体、辅助字段/方法/内部类都按原文保留。
     * 入口方法前后的其它成员与类外的辅助类都按原文拼回，不会被模板覆盖。
     * 入口方法名被改后找不到同名方法时，整个类体原样保留并在开头恢复入口方法。
     */
    fun merge(template: String, current: String): String {
        val templateLayout = layoutOf(template) ?: return template
        val entryName = methodNameBefore(template, templateLayout.entryBodyOpen) ?: return template
        // 入口方法名被改后找不到同名方法：保留类体全部成员，在类体开头恢复标准入口方法
        val currentLayout = layoutOf(current, entryName)
            ?: return mergeWithoutEntry(template, current) ?: template

        // 类体开始到入口签名行首：用户添加的字段、方法、内部类原样保留
        val beforeEntry = current.substring(
            currentLayout.classOpen + 1,
            declarationStart(current, currentLayout.entryNameStart)
                .coerceAtLeast(currentLayout.classOpen + 1)
        )
        // 模板入口方法头（含签名与体开括号）；当前文本已自带换行时不再重复
        val templateEntryHead = template.substring(
            templateLayout.classOpen + 1,
            templateLayout.entryBodyOpen + 1
        )
        // 入口前只有空白时用模板自带换行，避免类体开括号后多出一行
        val keptBeforeEntry = if (beforeEntry.isBlank()) "" else beforeEntry
        val entryHead = when {
            keptBeforeEntry.isEmpty() -> templateEntryHead
            keptBeforeEntry.endsWith("\n") && templateEntryHead.startsWith("\n") ->
                templateEntryHead.removePrefix("\n")
            else -> templateEntryHead
        }
        // 入口方法体、入口后的其它成员、类外辅助类：全部取当前文本
        val body = current.substring(currentLayout.entryBodyOpen + 1, currentLayout.entryBodyClose)
        val afterEntry = current.substring(currentLayout.entryBodyClose + 1, currentLayout.classClose)
        val afterClass = current.substring(currentLayout.classClose + 1)
        return importAdjustedHead(template, current, templateLayout.classOpen + 1) + keptBeforeEntry + entryHead +
            body + "}" + afterEntry + "}" + afterClass
    }

    /**
     * 找不到入口方法（被改名或删除）时的兜底合成：当前类体整体保留，
     * 在类体开头恢复模板入口方法，用户写的字段/方法/内部类一个都不会丢。
     *
     * 类声明、@Component 与 import 区仍按正常规则重置；改名的旧方法作为
     * 普通成员留在类体里，由用户自己决定是否删除或搬回入口方法。
     */
    private fun mergeWithoutEntry(template: String, current: String): String? {
        val templateLayout = layoutOf(template) ?: return null
        val currentRange = classRange(current) ?: return null
        val body = current.substring(currentRange.first + 1, currentRange.second)
        // 模板入口方法：类体开括号后到入口右花括号（含方法体与 TODO 提示）
        val entry = template.substring(templateLayout.classOpen + 1, templateLayout.entryBodyClose + 1)
        val gap = template.substring(templateLayout.entryBodyClose + 1, templateLayout.classClose)
        // 类体内容已自带换行时不再重复，避免类体关闭前多出空行
        val separator = if (body.isEmpty() || body.endsWith("\n")) gap.removePrefix("\n") else gap
        val afterClass = current.substring(currentRange.second + 1)
        return importAdjustedHead(template, current, templateLayout.classOpen + 1) +
            entry + body + separator + "}" + afterClass
    }

    /**
     * 模板头部（注释头、import 区、注解、类声明与类体开括号），其中 import 区换成当前文本的。
     *
     * import 区区间内的空行与注释一起保留；当前文本删光 import 时保持删除状态。
     */
    private fun importAdjustedHead(template: String, current: String, headEnd: Int): String {
        val templateImports = importRange(template) ?: return template.substring(0, headEnd)
        // import 区取当前文本（区间内的空行与注释一起保留）
        val currentImports = importRange(current)
            ?.let { current.substring(it.first, it.second) }
            .orEmpty()
        // 末行没有换行时补一个，避免与模板类声明粘在同一行
        val importsText = if (currentImports.isEmpty() || currentImports.endsWith("\n")) {
            currentImports
        } else {
            currentImports + "\n"
        }
        return template.substring(0, templateImports.first) + importsText +
            template.substring(templateImports.second, headEnd)
    }

    /**
     * 顶层 import 区：第一条 import 所在行行首到最后一条 import 行尾的区间。
     *
     * 区间内的空行与注释随 import 一起保留；注释与字符串里的 import 不算，
     * 类声明之前没有 import 时返回 null（当前文本删光 import 的场景）。
     */
    private fun importRange(source: String): Pair<Int, Int>? {
        val classBrace = firstCodeBrace(source, 0) ?: source.length
        var index = 0
        var start = -1
        var end = -1
        while (index < classBrace) {
            index = skipNonCode(source, index)
            if (index >= classBrace) {
                break
            }
            if (startsImport(source, index)) {
                if (start < 0) {
                    start = lineStart(source, index)
                }
                val semicolon = statementEnd(source, index, classBrace) ?: return null
                end = lineEnd(source, semicolon)
                index = end
            } else {
                index++
            }
        }
        return if (start >= 0) start to end else null
    }

    /** [index] 处是顶层的 import 语句（该行此前只有空白），排除注释里的文本。 */
    private fun startsImport(source: String, index: Int): Boolean {
        if (!source.startsWith("import", index)) {
            return false
        }
        val after = index + "import".length
        if (after >= source.length || !source[after].isWhitespace()) {
            return false
        }
        return source.substring(lineStart(source, index), index).isBlank()
    }

    /** 从 [from] 找到 import 语句的分号；跨行 import 与块注释都不影响。 */
    private fun statementEnd(source: String, from: Int, limit: Int): Int? {
        var index = from
        while (index < limit) {
            index = skipNonCode(source, index)
            if (index >= limit) {
                return null
            }
            if (source[index] == ';') {
                return index
            }
            index++
        }
        return null
    }

    /** [index] 所在行的行首下标。 */
    private fun lineStart(source: String, index: Int): Int {
        val newline = source.lastIndexOf('\n', index - 1)
        return if (newline < 0) 0 else newline + 1
    }

    /** [index] 所在行行尾（含换行符）的下标；末行没有换行时返回文本长度。 */
    private fun lineEnd(source: String, index: Int): Int {
        var end = index
        while (end < source.length && source[end] != '\n') {
            end++
        }
        return if (end < source.length) end + 1 else end
    }

    /**
     * 类布局：类体开/闭花括号与入口方法的位置。
     *
     * [entryNameStart] 只在当前文本上使用（回溯声明行首）；模板布局不关心。
     */
    private class Layout(
        val classOpen: Int,
        val classClose: Int,
        val entryNameStart: Int,
        val entryBodyOpen: Int,
        val entryBodyClose: Int
    )

    private class EntryRange(val nameStart: Int, val bodyOpen: Int, val bodyClose: Int)

    /**
     * 定位类声明与入口方法。[entryName] 为 null 时取类体后的第一个方法（模板）；
     * 否则只在类体顶层找同名方法（避开方法体里的调用与字段初始化）。
     */
    private fun layoutOf(source: String, entryName: String? = null): Layout? {
        val range = classRange(source) ?: return null
        if (entryName == null) {
            val bodyOpen = firstCodeBrace(source, range.first + 1) ?: return null
            val bodyClose = matchingBrace(source, bodyOpen) ?: return null
            return Layout(range.first, range.second, -1, bodyOpen, bodyClose)
        }
        val entry = findEntry(source, range.first, range.second, entryName) ?: return null
        return Layout(range.first, range.second, entry.nameStart, entry.bodyOpen, entry.bodyClose)
    }

    /** 类体开/闭花括号的位置；第一个花括号前必须有 `class` 声明。 */
    private fun classRange(source: String): Pair<Int, Int>? {
        val open = firstCodeBrace(source, 0) ?: return null
        // 第一个花括号前必须有类声明，否则不是骨架结构（回退模板）
        if (!source.substring(0, open).contains("class")) {
            return null
        }
        val close = matchingBrace(source, open) ?: return null
        return open to close
    }

    /** 在类体顶层找入口方法：跳过字段初始化块与其它方法，不进入它们的方法体。 */
    private fun findEntry(source: String, classOpen: Int, classClose: Int, name: String): EntryRange? {
        var index = classOpen + 1
        while (index < classClose) {
            index = skipNonCode(source, index)
            if (index >= classClose) {
                return null
            }
            when {
                source[index] == '{' -> {
                    // 字段初始化块、内部类等：整块跳过，避免误判块内的方法调用
                    val close = matchingBrace(source, index) ?: return null
                    index = close + 1
                }

                isWordAt(source, index, name) -> {
                    val bodyOpen = methodBodyAfterName(source, index + name.length, classClose)
                    if (bodyOpen != null) {
                        val bodyClose = matchingBrace(source, bodyOpen) ?: return null
                        return EntryRange(index, bodyOpen, bodyClose)
                    }
                    index += name.length
                }

                else -> index++
            }
        }
        return null
    }

    /** 方法名之后：匹配参数列表，再找方法体 `{`；抽象方法（`;` 结尾）不算。 */
    private fun methodBodyAfterName(source: String, from: Int, limit: Int): Int? {
        var index = nextCode(source, from, limit)
        if (index >= limit || source[index] != '(') {
            return null
        }
        var depth = 0
        while (index < limit) {
            index = skipNonCode(source, index)
            if (index >= limit) {
                return null
            }
            when (source[index]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) {
                        index++
                        break
                    }
                }
            }
            index++
        }
        while (index < limit) {
            index = nextCode(source, index, limit)
            if (index >= limit) {
                return null
            }
            when (source[index]) {
                '{' -> return index
                ';' -> return null
                else -> index++
            }
        }
        return null
    }

    /** 入口方法名：模板里方法体 `{` 之前最近的标识符。 */
    private fun methodNameBefore(source: String, bodyOpen: Int): String? {
        val paren = source.lastIndexOf('(', bodyOpen)
        if (paren < 0) {
            return null
        }
        var end = paren
        while (end > 0 && source[end - 1].isWhitespace()) {
            end--
        }
        var start = end
        while (start > 0 && isIdentifierPart(source[start - 1])) {
            start--
        }
        return if (start == end) null else source.substring(start, end)
    }

    /**
     * 方法声明行首：签名可以跨行，向上吸收修饰符/返回类型/注解行，
     * 遇到空行或上一条语句（`;` `{` `}`）结束即停。
     *
     * 方法上方的块注释（javadoc）属于声明的一部分：遇到独立的星号斜杠结束行时
     * 进入注释吸收模式，一路吸到斜杠星号开头并把它并入声明，期间不因注释
     * 文本里的分号/花括号误停（否则注释前半会被当成“方法之前的成员”保留，
     * 与模板自带的完整 javadoc 拼出重复块）。
     */
    private fun declarationStart(source: String, nameStart: Int): Int {
        var start = lineStart(source, nameStart)
        var index = start - 1
        var insideBlockComment = false
        while (index > 0) {
            val previousStart = lineStart(source, index)
            val previousLine = source.substring(previousStart, index).trim()
            if (insideBlockComment) {
                // 仍在块注释内：一直吸收到注释开头，期间不因 ; { } 停止
                start = previousStart
                index = previousStart - 1
                if (previousLine.contains("/*")) {
                    insideBlockComment = false
                    break
                }
                continue
            }
            if (previousLine.isEmpty() ||
                previousLine.endsWith(";") ||
                previousLine.endsWith("{") ||
                previousLine.endsWith("}")
            ) {
                break
            }
            // 独立的块注释结束行（*/ 或 * ... */）：并入声明，继续向上吸收整段注释
            if (previousLine.endsWith("*/") &&
                (previousLine.startsWith("*") || previousLine.startsWith("/*"))
            ) {
                insideBlockComment = true
                start = previousStart
                index = previousStart - 1
                continue
            }
            start = previousStart
            index = previousStart - 1
        }
        return start
    }

    /** 从 [start] 起下一个非空白代码字符；注释与字符串一并跳过。 */
    private fun nextCode(source: String, start: Int, limit: Int): Int {
        var index = start
        while (index < limit) {
            index = skipNonCode(source, index)
            if (index >= limit || !source[index].isWhitespace()) {
                return index
            }
            index++
        }
        return index
    }

    /** [index] 处是 [word] 且前后都不是标识符字符。 */
    private fun isWordAt(source: String, index: Int, word: String): Boolean {
        if (!source.startsWith(word, index)) {
            return false
        }
        if (index > 0 && isIdentifierPart(source[index - 1])) {
            return false
        }
        val after = index + word.length
        return after >= source.length || !isIdentifierPart(source[after])
    }

    private fun isIdentifierPart(char: Char): Boolean =
        char.isLetterOrDigit() || char == '_' || char == '$'

    /** 从 [from] 起第一个代码中的 `{`；注释与字符串里的花括号跳过。 */
    private fun firstCodeBrace(source: String, from: Int): Int? {
        var index = from
        while (index < source.length) {
            index = skipNonCode(source, index)
            if (index >= source.length) {
                return null
            }
            if (source[index] == '{') {
                return index
            }
            index++
        }
        return null
    }

    /** [open] 处 `{` 的配对 `}`；扫描时跳过注释与字符串。 */
    private fun matchingBrace(source: String, open: Int): Int? {
        var depth = 0
        var index = open
        while (index < source.length) {
            index = skipNonCode(source, index)
            if (index >= source.length) {
                return null
            }
            when (source[index]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return index
                    }
                }
            }
            index++
        }
        return null
    }

    /**
     * 跳过注释、字符串与字符字面量，返回下一个代码字符下标。
     *
     * 普通字符直接返回自身下标；未闭合的注释/字符串返回文本末尾。
     */
    private fun skipNonCode(source: String, start: Int): Int {
        var index = start
        while (index < source.length) {
            when (source[index]) {
                '/' -> when {
                    index + 1 < source.length && source[index + 1] == '/' -> {
                        index += 2
                        while (index < source.length && source[index] != '\n') {
                            index++
                        }
                    }

                    index + 1 < source.length && source[index + 1] == '*' -> {
                        val end = source.indexOf("*/", index + 2)
                        index = if (end < 0) source.length else end + 2
                    }

                    else -> return index
                }

                '"', '\'' -> {
                    val quote = source[index]
                    index++
                    while (index < source.length) {
                        when (source[index]) {
                            '\\' -> index += 2
                            quote -> {
                                index++
                                break
                            }

                            else -> index++
                        }
                    }
                }

                else -> return index
            }
        }
        return index
    }
}
