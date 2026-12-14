package com.luckyframework.idea.debug.ui

import com.google.gson.JsonParser

/** Result 正文支持的文本格式。 */
internal enum class DebugTextFormat(val label: String) {
    JSON("Json"),
    XML("Xml"),
    HTML("Html"),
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

    private val YAML_KEY = Regex("""^[^\s:#][^:]*:\s*(.*)$""")
    private val YAML_ITEM = Regex("""^-\s+\S.*$""")
    private val PROPERTIES_ENTRY = Regex("""^[^\s#!][^=]*=.*$""")
    private val JAVA_DECL = Regex(
        """(?m)^\s*(?:(?:public|protected|private|abstract|final|static|sealed|non-sealed)\s+)*(?:class|interface|enum|record)\s+\w+"""
    )
    private val JAVA_UNIT = Regex("""(?m)^\s*(?:package|import)\s+[\w.*]+\s*;""")
    private val SQL_KEYWORD = Regex(
        """(?is)^\s*(?:(?:--[^\n]*\n)|(?:/\*.*?\*/\s*))*\s*(select|insert|update|delete|create|alter|drop|merge|truncate|explain|grant|revoke|with)\b"""
    )
    private val SQL_SHAPE = Regex(
        """\b(SELECT|FROM|WHERE|JOIN|INSERT|UPDATE|DELETE)\b"""
    )

    /**
     * 识别正文格式。
     *
     * [kind] 为 `json`/`response` 时保留宽松 JSON 识别（截断/带注释的 JSON
     * 仍按 JSON 展示）；其他 kind 只有在内容能严格解析为 JSON 时才识别。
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

    private fun extensionFormat(extension: String?): DebugTextFormat? = when (extension?.lowercase()) {
        "json" -> DebugTextFormat.JSON
        "xml" -> DebugTextFormat.XML
        "html", "htm" -> DebugTextFormat.HTML
        "yml", "yaml" -> DebugTextFormat.YAML
        "properties", "props" -> DebugTextFormat.PROPERTIES
        "java" -> DebugTextFormat.JAVA
        "sql" -> DebugTextFormat.SQL
        "txt", "text" -> DebugTextFormat.TEXT
        else -> null
    }

    private fun isJson(text: String): Boolean =
        runCatching { JsonParser.parseString(text) }.isSuccess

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
     * YAML 识别：至少两行 `key:` 映射，或“一个映射 + 一个列表项”。
     *
     * 单行标量、JSON、Java、SQL 不会被识别为 YAML；普通 `http://` 文本
     * 通常只有一行映射，也不会命中。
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
        if (lines.first() == "---") {
            return true
        }
        val mappings = lines.count { YAML_KEY.matches(it) }
        val items = lines.count { YAML_ITEM.matches(it) }
        return mappings >= 2 || (mappings >= 1 && items >= 1)
    }

    /**
     * Properties 识别：至少两行 `key=value`，忽略注释行。
     *
     * YAML 也接受 `key: value`，这里只认 `=`，避免把 YAML 抢成 Properties。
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
     * SQL 识别：首个关键字为 SQL 命令。
     *
     * `SELECT`/`WITH` 还要求出现 FROM/WHERE/JOIN 等上下文词，
     * 避免把 “Select the file…” 这类普通说明文字识别成 SQL。
     */
    private fun looksLikeSql(text: String): Boolean {
        val match = SQL_KEYWORD.find(text) ?: return false
        val keyword = match.groupValues[1].lowercase()
        return when (keyword) {
            // SELECT/WITH 需要 SQL 结构特征：大写 SQL 关键字或运算符/逗号，
            // 避免 “Select the file from the list…” 这类说明文字被误判
            "select", "with" -> SQL_SHAPE.containsMatchIn(text) ||
                text.any { it == '*' || it == ',' || it == '=' || it == ';' || it == '(' }
            else -> true
        }
    }
}
