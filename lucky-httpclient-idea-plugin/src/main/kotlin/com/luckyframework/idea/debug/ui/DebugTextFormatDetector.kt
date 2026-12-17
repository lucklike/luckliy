package com.luckyframework.idea.debug.ui

import java.util.Locale

/** Result 正文支持的文本格式。 */
internal enum class DebugTextFormat(val label: String) {
    JSON("Json"),
    XML("Xml"),
    HTML("Html"),
    MARKDOWN("Markdown"),
    YAML("Yaml"),
    PROPERTIES("Properties"),
    JAVA("Java"),
    SQL("Sql"),
    TEXT("Txt")
}

/**
 * 文本结果格式识别。
 *
 * 文件结果优先按扩展名判断；String/二进制文本没有扩展名时按内容特征识别。
 * 启发式只用于默认展示，识别错误时用户可以在数据类型下拉框手动切换。
 */
internal object DebugTextFormatDetector {

    /** 内容嗅探上限：超大文本不做完整 JSON 解析/关键字扫描，避免 EDT 卡顿。 */
    private const val MAX_SNIFF_CHARS = 256 * 1024

    /** YAML 映射行：冒号后必须是空白或行尾，避免把 `http://` 误认成 key: value。 */
    private val YAML_KEY = Regex("""^[^\s:#][^:]*:(?:\s+.*)?$""")
    private val YAML_ITEM = Regex("""^(?:-\s+\S.*|-\s*)$""")

    /** 多行 Properties 探测只认 `=`，避免把 YAML 的 `key: value` 抢成 Properties。 */
    private val PROPERTIES_ENTRY = Regex("""^[^\s#!][^=]*=.*$""")

    /** 单行 Properties entry：接受 `=`、`:` 与空白分隔，key 后必须有分隔符。 */
    private val PROPERTIES_SINGLE_LINE_ENTRY = Regex("""^[^\s=:]+(?:\s*[=:]\s*|\s+).*$""")
    private val JAVA_DECL = Regex(
        """(?m)^\s*(?:(?:public|protected|private|abstract|final|static|sealed|non-sealed)\s+)*(?:class|interface|enum|record)\s+(?!(?:true|false|null)\b)[A-Za-z_$][\w$]*"""
    )
    private val JAVA_UNIT = Regex("""(?m)^\s*(?:package|import)\s+[\w.*]+\s*;""")
    private val SQL_KEYWORD = Regex(
        """(?is)^\s*(?:(?:--[^\n]*\n)|(?:/\*.*?\*/\s*))*\s*(select|insert|update|delete|create|alter|drop|merge|truncate|explain|grant|revoke|with)\b"""
    )
    private val SQL_SHAPE = Regex(
        """\b(SELECT|FROM|WHERE|JOIN|INSERT|UPDATE|DELETE)\b"""
    )

    /** 列表项：与 YAML 序列项同形，只在剩余内容不是 `key: value` 时算作 Markdown 证据。 */
    private val MD_BULLET = Regex("""^ {0,3}(?:[-*+]|\d+[.)])\s+\S.*$""")
    private val MD_TASK_ITEM = Regex("""^ {0,3}(?:[-*+]|\d+[.)])\s+\[[\sXx]]\s""")
    private val MD_HEADING = Regex("""^ {0,3}#{1,6}\s+\S""")
    private val MD_FENCE = Regex("""^ {0,3}(?:```|~~~)""")
    private val MD_QUOTE = Regex("""^ {0,3}>\s?\S""")
    private val MD_EMPHASIS = Regex("""\*\*[^*\n]+\*\*|__[^_\n]+__""")

    /** 链接与图片：`[文本](目标)`/`![替代文本](目标)`；下标后立即调用的代码（`a['k'](x)`）不算。 */
    private val MD_LINK = Regex("""(?<![)\]'\w])!?\[[^\[\]\n]+]\([^()\n]*\)""")

    /** Markdown 嗅探扫描的行数上限：与 [MAX_SNIFF_CHARS] 一起限制 EDT 开销。 */
    private const val MAX_MARKDOWN_SNIFF_LINES = 240

    /** 非 SELECT/WITH 关键字后的 SQL 结构上下文，避免 `update=true`、`create 1` 等配置内容被当成 SQL。 */
    private val SQL_INSERT_CONTEXT = Regex("""(?i)^(?:ignore\s+)?into\b""")
    private val SQL_UPDATE_CONTEXT = Regex("""(?i)\bset\b""")
    private val SQL_DELETE_CONTEXT = Regex("""(?i)\bfrom\b""")
    private val SQL_DDL_CONTEXT = Regex(
        """(?i)\b(?:table|database|schema|index|view|materialized|procedure|function|trigger|sequence|user|role|type|domain|extension|tablespace|unique|temp(?:orary)?)\b"""
    )
    private val SQL_MERGE_CONTEXT = Regex("""(?i)\b(?:into|using)\b""")
    private val SQL_EXPLAIN_CONTEXT = Regex("""(?i)\b(?:select|insert|update|delete|analyze|plan|format)\b""")
    private val SQL_GRANT_CONTEXT = Regex("""(?i)\b(?:on|to|from|all|usage)\b""")

    /** [looksLikeMarkdown] 的强标记位：同一种类只计一次，用于统计「不同种类」数量。 */
    private const val MARKDOWN_HEADING = 1
    private const val MARKDOWN_FENCE = 2
    private const val MARKDOWN_QUOTE = 4
    private const val MARKDOWN_EMPHASIS = 8
    private const val MARKDOWN_LINK = 16
    private const val MARKDOWN_TASK = 32

    /**
     * 识别正文格式。
     *
     * [kind] 为 `json` 且内容以 `{`/`[` 开头时保留宽松 JSON 识别（截断/带注释的 JSON
     * 仍按 JSON 展示）；其他 kind 只有在内容能严格解析为 JSON（超长文本按开头兜底）时才识别。
     * kind 为 `markdown`/`md` 时按声明格式直接采用，不再嗅探内容。
     */
    fun detect(kind: String, body: String, fileExtension: String? = null): DebugTextFormat {
        if (body.isBlank()) {
            return DebugTextFormat.TEXT
        }
        extensionFormat(fileExtension)?.let { return it }

        val trimmed = body.trimStart()
        val startsJson = trimmed.startsWith("{") || trimmed.startsWith("[")
        val normalizedKind = kind.lowercase()
        if (normalizedKind == "json" && startsJson) {
            return DebugTextFormat.JSON
        }
        if (normalizedKind == "markdown" || normalizedKind == "md") {
            return DebugTextFormat.MARKDOWN
        }
        if (startsJson) {
            // 超大/不完整的 JSON 无法完整解析，按开头识别即可保留格式化与表格入口
            val sample = body.take(MAX_SNIFF_CHARS)
            if (body.length > MAX_SNIFF_CHARS || isJson(sample)) {
                return DebugTextFormat.JSON
            }
        }

        val sample = body.take(MAX_SNIFF_CHARS)
        if (looksLikeHtml(sample)) {
            return DebugTextFormat.HTML
        }
        if (looksLikeXml(sample)) {
            return DebugTextFormat.XML
        }
        // Markdown 放在 YAML 之前：Markdown 的 `- 列表` 与 `**粗体**` 会命中 YAML 结构行，
        // 反过来 YAML 的 `key: value` 序列不会命中 Markdown 的强标记（见 looksLikeMarkdown）
        if (looksLikeMarkdown(sample)) {
            return DebugTextFormat.MARKDOWN
        }
        if (looksLikeYaml(sample)) {
            return DebugTextFormat.YAML
        }
        if (looksLikeJava(sample)) {
            return DebugTextFormat.JAVA
        }
        if (looksLikeSql(sample)) {
            return DebugTextFormat.SQL
        }
        // Properties 放在 SQL 之后：SQL 中的 `SET a=1` 等行也可能命中 key=value 形式
        if (looksLikeProperties(sample)) {
            return DebugTextFormat.PROPERTIES
        }
        return DebugTextFormat.TEXT
    }

    /**
     * 按声明的结构化文本后缀校验内容：单行与多行都接受。
     *
     * YAML（`yaml`/`yml`）接受映射（`a: 1`）、列表项（`- item`）、流式序列
     * （含嵌套与行内注释）、文档标记与缩进续行；Properties（`properties`）接受
     * `=`/`:`/空白分隔的 entry、`#`/`!` 注释以及反斜杠续行。忽略注释与空行后
     * 没有有效行（纯注释或空白）时同样返回 true（与空文件保留原名一致）。
     *
     * [extension] 只接受规范格式后缀 `yaml`/`yml`/`properties`；properties 别名
     * （`props`/`ini`/`cfg`/`conf`）在保存命名中按自定义文本后缀直接保留，不经过该判定。
     */
    fun looksLikeDeclaredStructuredText(extension: String, text: String): Boolean =
        when (extension.lowercase(Locale.ROOT)) {
            "yaml", "yml" -> looksLikeYamlText(text)
            "properties" -> looksLikePropertiesText(text)
            else -> false
        }

    /** 校验 YAML 文本：所有有效行都必须是合法结构、缩进续行或文档标记。 */
    private fun looksLikeYamlText(text: String): Boolean {
        var sawStructured = false
        for (raw in text.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue
            }
            val content = stripYamlInlineComment(trimmed).trimEnd()
            if (content.isEmpty()) {
                continue
            }
            if (content == "---" || content == "...") {
                sawStructured = false
                continue
            }
            if (YAML_KEY.matches(content) ||
                YAML_ITEM.matches(content) ||
                isYamlFlowSequence(content)
            ) {
                sawStructured = true
                continue
            }
            // 缩进行只能作为前面结构行的嵌套值或续行
            if (sawStructured && raw.firstOrNull()?.isWhitespace() == true) {
                continue
            }
            return false
        }
        return true
    }

    /** 校验 Properties 文本：逐行校验 entry，并合并反斜杠续行。 */
    private fun looksLikePropertiesText(text: String): Boolean {
        val pending = StringBuilder()
        var continuing = false
        for (raw in text.lineSequence()) {
            val trimmed = raw.trim()
            if (!continuing) {
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                    continue
                }
                pending.setLength(0)
                pending.append(trimmed)
            } else {
                pending.append(raw.trimStart())
            }
            if (endsWithPropertiesContinuation(pending)) {
                pending.setLength(pending.length - 1)
                continuing = true
                continue
            }
            if (!PROPERTIES_SINGLE_LINE_ENTRY.matches(pending.toString())) {
                return false
            }
            continuing = false
            pending.setLength(0)
        }
        if (!continuing) {
            return true
        }
        // 末尾反斜杠没有后续行：按去掉续行符后的内容校验
        val tail = pending.toString()
        return tail.isNotEmpty() && PROPERTIES_SINGLE_LINE_ENTRY.matches(tail)
    }

    /** Properties 行尾奇数个反斜杠表示续行。 */
    private fun endsWithPropertiesContinuation(line: CharSequence): Boolean {
        var backslashes = 0
        var index = line.length - 1
        while (index >= 0 && line[index] == '\\') {
            backslashes++
            index--
        }
        return backslashes % 2 == 1
    }

    /** 去掉 YAML 行内注释：`#` 只在引号外且位于行首或空白之后才开始注释。 */
    private fun stripYamlInlineComment(line: String): String {
        var quote: Char? = null
        var escaped = false
        for (index in line.indices) {
            val ch = line[index]
            if (quote != null) {
                when {
                    escaped -> escaped = false
                    quote == '"' && ch == '\\' -> escaped = true
                    ch == quote -> quote = null
                }
                continue
            }
            when {
                ch == '\'' || ch == '"' -> quote = ch
                ch == '#' && (index == 0 || line[index - 1].isWhitespace()) ->
                    return line.substring(0, index)
            }
        }
        return line
    }

    /** 流式序列：方括号配对（支持嵌套与引号），允许尾随行内注释。 */
    private fun isYamlFlowSequence(line: String): Boolean {
        val code = stripYamlInlineComment(line).trimEnd()
        if (code.length < 2 || code.first() != '[' || code.last() != ']') {
            return false
        }
        var depth = 0
        var quote: Char? = null
        var escaped = false
        for (ch in code) {
            if (quote != null) {
                when {
                    escaped -> escaped = false
                    quote == '"' && ch == '\\' -> escaped = true
                    ch == quote -> quote = null
                }
                continue
            }
            when (ch) {
                '\'', '"' -> quote = ch
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth < 0) {
                        return false
                    }
                }
            }
        }
        return quote == null && depth == 0
    }

    private fun extensionFormat(extension: String?): DebugTextFormat? =
        when (extension?.lowercase(Locale.ROOT)) {
            "json" -> DebugTextFormat.JSON
            "xml" -> DebugTextFormat.XML
            "html", "htm" -> DebugTextFormat.HTML
            "yml", "yaml" -> DebugTextFormat.YAML
            "md", "markdown", "mdown", "mkd" -> DebugTextFormat.MARKDOWN
            // properties 的常见别名在展示层同样按 Properties 源码展示
            "properties", "props", "ini", "cfg", "conf" -> DebugTextFormat.PROPERTIES
            "java" -> DebugTextFormat.JAVA
            "sql" -> DebugTextFormat.SQL
            "txt", "text" -> DebugTextFormat.TEXT
            else -> null
        }

    /** 非 json 类型按严格 JSON 校验，避免把 `[a, b]` 这类 YAML 流式序列当成 JSON。 */
    private fun isJson(text: String): Boolean = DebugContentTypeDetector.isStrictJson(text)

    /** HTML 识别：跳过前导注释后只看开头。 */
    private fun looksLikeHtml(text: String): Boolean {
        var head = text.trimStart()
        while (head.startsWith("<!--")) {
            val end = head.indexOf("-->")
            if (end < 0) {
                return false
            }
            head = head.substring(end + 3).trimStart()
        }
        val sniff = head.take(128).lowercase()
        return sniff.startsWith("<!doctype html") || sniff.startsWith("<html")
    }

    /** XML 识别：XML 声明，或以标签开头且含闭合标签/自闭合标签。 */
    private fun looksLikeXml(text: String): Boolean {
        val trimmed = text.trimStart()
        if (trimmed.startsWith("<?xml", ignoreCase = true)) {
            return true
        }
        if (!trimmed.startsWith("<")) {
            return false
        }
        return trimmed.contains("</") || trimmed.endsWith("/>")
    }

    /**
     * Markdown 识别：要求出现多种块级/行内标记，避免抢走 YAML、shell 注释与普通正文。
     *
     * 表格分隔行（`| --- | :-: |`）单独充分；其余情况要求至少两种不同的强标记
     * （标题/围栏代码块/引用/链接图片/强调/任务列表），或「一种强标记 + Markdown 列表项」。
     * 列表项与 YAML 序列同形，只在行内容不是 `key: value` 时计入；`# 注释` 叠加
     * `- key: value` 这种 YAML 配置形态因此仍识别为 YAML。
     */
    private fun looksLikeMarkdown(text: String): Boolean {
        var strong = 0
        var bullets = 0
        var yamlEntries = 0
        var scanned = 0
        for (raw in text.lineSequence()) {
            if (++scanned > MAX_MARKDOWN_SNIFF_LINES) {
                break
            }
            val line = raw.trimEnd()
            if (line.isBlank()) {
                continue
            }
            if (isMarkdownTableDivider(line)) {
                return true
            }
            if (MD_HEADING.containsMatchIn(line)) {
                strong = strong or MARKDOWN_HEADING
            }
            if (MD_FENCE.containsMatchIn(line)) {
                strong = strong or MARKDOWN_FENCE
            }
            if (MD_QUOTE.containsMatchIn(line)) {
                strong = strong or MARKDOWN_QUOTE
            }
            if (MD_EMPHASIS.containsMatchIn(line)) {
                strong = strong or MARKDOWN_EMPHASIS
            }
            if (MD_LINK.containsMatchIn(line)) {
                strong = strong or MARKDOWN_LINK
            }
            if (MD_TASK_ITEM.containsMatchIn(line)) {
                strong = strong or MARKDOWN_TASK
            }
            val trimmed = line.trim()
            val bullet = MD_BULLET.find(trimmed)
            when {
                bullet != null -> {
                    val item = trimmed.substring(bullet.range.last + 1).trim()
                    // `- key: value` 是 YAML 序列项的常见写法，不能当作 Markdown 列表证据
                    if (YAML_KEY.matches(item)) {
                        yamlEntries++
                    } else {
                        bullets++
                    }
                }
                YAML_KEY.matches(trimmed) || isYamlFlowSequence(trimmed) -> yamlEntries++
            }
        }
        // 围栏代码块、任务列表、粗体强调与链接是 Markdown 特有语法，
        // 出现时不让 YAML 证据否决识别
        val exclusive = strong and (MARKDOWN_FENCE or MARKDOWN_TASK or MARKDOWN_EMPHASIS or MARKDOWN_LINK)
        if (yamlEntries >= 2 && exclusive == 0) {
            return false
        }
        val kinds = Integer.bitCount(strong)
        return kinds >= 2 || (kinds >= 1 && bullets >= 1)
    }

    /** Markdown 表格分隔行：只由 `|`、`-`、`:` 与空白组成，同时含竖线与至少一条横线。 */
    private fun isMarkdownTableDivider(line: String): Boolean =
        line.contains('|') && line.contains("--") &&
            line.all { it == '|' || it == '-' || it == ':' || it.isWhitespace() }

    /**
     * YAML 识别：至少两行 YAML 结构行（映射、列表项或流式序列）。
     *
     * 单行标量、JSON、Java、SQL 不会被识别为 YAML；`key:` 后必须跟空白或行尾，
     * 普通 `http://` 文本不会被当成映射。
     */
    private fun looksLikeYaml(text: String): Boolean {
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .take(80)
            .toList()
        if (lines.isEmpty()) {
            return false
        }
        if (stripYamlInlineComment(lines.first()).trim() == "---") {
            return true
        }
        val structured = lines.count { line ->
            YAML_KEY.matches(line) || YAML_ITEM.matches(line) || isYamlFlowSequence(line)
        }
        return structured >= 2
    }

    /**
     * 多行 Properties 识别：至少两行 `key=value`，忽略注释行。
     *
     * YAML 也接受 `key: value`，多行探测只认 `=`，避免把 YAML 抢成 Properties；
     * 单行/多行合法 entry（含 `:`/空白分隔）由 [looksLikeDeclaredStructuredText] 校验。
     */
    private fun looksLikeProperties(text: String): Boolean {
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }
            .take(80)
            .toList()
        if (lines.size < 2) {
            return false
        }
        return lines.count { PROPERTIES_ENTRY.matches(it) } >= 2
    }

    /** Java 识别：包/导入声明，或类/接口/枚举/record 声明。 */
    private fun looksLikeJava(text: String): Boolean =
        JAVA_UNIT.containsMatchIn(text) || JAVA_DECL.containsMatchIn(text)

    /**
     * SQL 识别：首个关键字为 SQL 命令，且必须有对应 SQL 结构。
     *
     * `SELECT`/`WITH` 要求出现 FROM/WHERE/JOIN 等上下文词；其他命令要求
     * `SET`/`INTO`/`FROM`/DDL 对象等后续结构，并且关键字后不能直接跟 `:`/`=`
     * （那是 YAML 映射 / Properties entry），避免把配置内容误判为 SQL。
     */
    private fun looksLikeSql(text: String): Boolean {
        val match = SQL_KEYWORD.find(text) ?: return false
        val keyword = match.groupValues[1].lowercase(Locale.ROOT)
        val tail = text.substring(match.range.last + 1).trimStart()
        if (tail.isEmpty() || tail.startsWith(":") || tail.startsWith("=")) {
            return false
        }
        val textHasShape = SQL_SHAPE.containsMatchIn(text)
        // 只检查关键字之后的内容，避免大写的 `UPDATE true` 等配置行靠关键字本身命中
        val tailHasShape = SQL_SHAPE.containsMatchIn(tail)
        return when (keyword) {
            // SELECT/WITH 需要 SQL 结构特征：大写 SQL 关键字或运算符/逗号，
            // 避免 “Select the file from the list…” 这类说明文字被误判
            "select", "with" -> textHasShape ||
                text.any { it == '*' || it == ',' || it == '=' || it == ';' || it == '(' }
            "insert" -> SQL_INSERT_CONTEXT.containsMatchIn(tail) || tailHasShape
            "update" -> SQL_UPDATE_CONTEXT.containsMatchIn(tail) || tailHasShape
            "delete" -> SQL_DELETE_CONTEXT.containsMatchIn(tail) || tailHasShape
            "create", "alter", "drop", "truncate" ->
                SQL_DDL_CONTEXT.containsMatchIn(tail) || tailHasShape
            "merge" -> SQL_MERGE_CONTEXT.containsMatchIn(tail) || tailHasShape
            "explain" -> SQL_EXPLAIN_CONTEXT.containsMatchIn(tail) || tailHasShape
            "grant", "revoke" -> SQL_GRANT_CONTEXT.containsMatchIn(tail) || tailHasShape
            else -> false
        }
    }
}
