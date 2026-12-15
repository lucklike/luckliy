package com.luckyframework.idea.debug.entity

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.luckyframework.idea.debug.ui.DebugDataFormat
import com.luckyframework.idea.debug.ui.DebugResultFormatConverter
import java.math.BigDecimal
import java.util.Locale

/**
 * 把 Result 正文解析为 Gson 的 [JsonElement] 树，作为实体类生成的统一数据模型。
 *
 * - JSON 直接解析；
 * - XML 复用 [DebugResultFormatConverter] 的 XML → JSON 规则（属性转 `@name`、
 *   重复元素聚合为数组、混排文本写 `#text`）；
 * - YAML 与 Properties 由本类内置的轻量解析器解析，输出与 JSON 等价的树；
 * - 解析失败或文本为空时返回 null，由调用方提示用户。
 */
internal object EntityDataParser {

    private val PRETTY = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create()

    private val YAML_NUMBER = Regex("""[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?""")

    /** 数字文本（整数或小数），用于 XML / YAML / Properties 标量的类型推断。 */
    internal val NUMBER_TEXT = Regex("""[-+]?\d+(?:\.\d+)?(?:[eE][-+]?\d+)?""")

    /** 解析 [text]；[format] 为 null 时按 JSON 解析。 */
    fun parse(text: String, format: DebugDataFormat?): JsonElement? {
        if (text.isBlank()) {
            return null
        }
        return runCatching {
            when (format) {
                DebugDataFormat.JSON, null -> JsonParser.parseString(text)
                DebugDataFormat.XML -> parseXml(text)
                DebugDataFormat.YAML -> parseYaml(text)
                DebugDataFormat.PROPERTIES -> parseProperties(text)
            }
        }.getOrNull()?.takeUnless { it.isJsonNull }
    }

    /** 美化输出，用于弹窗中的数据预览；超过 [maxChars] 时截断并标注。 */
    fun prettyPrint(element: JsonElement, maxChars: Int): String {
        val text = runCatching { PRETTY.toJson(element) }.getOrDefault(element.toString())
        if (text.length <= maxChars) {
            return text
        }
        return text.substring(0, maxChars) + "\n... (preview truncated)"
    }

    /** 格式名称：JSON/XML/YAML/Properties。 */
    fun displayName(format: DebugDataFormat): String = when (format) {
        DebugDataFormat.JSON -> "JSON"
        DebugDataFormat.XML -> "XML"
        DebugDataFormat.YAML -> "YAML"
        DebugDataFormat.PROPERTIES -> "Properties"
    }

    private fun parseXml(text: String): JsonElement? = DebugResultFormatConverter.parseXml(text)

    // ===== YAML =====

    private data class YamlLine(val indent: Int, val text: String)

    private data class BlockScalarHeader(
        val prefix: String,
        val folded: Boolean,
        val chomp: Char
    )

    private fun parseYaml(text: String): JsonElement? {
        val tokens = tokenizeYaml(text)
        if (tokens.isEmpty()) {
            return null
        }
        return YamlParser(tokens).parse()
    }

    /**
     * YAML 预扫描：
     * - 展开前导 Tab、去掉注释与文档分隔符；
     * - 块标量（`|` / `>`）折叠成 JSON 字符串字面量，避免内容被后续扫描破坏；
     * - 把 `- key: value` 拆成 `-` 加缩进的 `key: value` 两行，解析器只需处理
     *   "块 = 映射 / 序列 / 标量"三种结构。
     */
    private fun tokenizeYaml(text: String): List<YamlLine> {
        val rawLines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val tokens = ArrayList<YamlLine>()
        var index = 0
        while (index < rawLines.size) {
            val raw = rawLines[index]
            index++
            if (raw.isBlank()) {
                continue
            }
            val (indent, indentedContent) = splitYamlIndent(raw)
            val content = stripYamlComment(indentedContent)
            if (content.isBlank() || content == "---" || content == "...") {
                continue
            }
            val blockHeader = detectBlockScalarHeader(content)
            if (blockHeader != null) {
                val collected = ArrayList<String>()
                var nextIndex = index
                while (nextIndex < rawLines.size) {
                    val nextRaw = rawLines[nextIndex]
                    if (nextRaw.isBlank()) {
                        collected.add("")
                        nextIndex++
                        continue
                    }
                    if (leadingIndentCount(nextRaw) <= indent) {
                        break
                    }
                    collected.add(nextRaw)
                    nextIndex++
                }
                while (collected.isNotEmpty() && collected.last().isBlank()) {
                    collected.removeAt(collected.size - 1)
                }
                val baseIndent = collected
                    .filter { it.isNotBlank() }
                    .minOfOrNull { leadingIndentCount(it) }
                    ?: (indent + 2)
                val lines = collected.map { line ->
                    if (line.isBlank()) "" else line.substring(minOf(baseIndent, line.length))
                }
                val value = buildBlockScalar(lines, blockHeader.folded, blockHeader.chomp)
                // 序列项内嵌块标量（`- key: |`）同样要拆成 `-` 与缩进后的 `key: value`
                splitYamlLine(
                    indent,
                    blockHeader.prefix + " " + quoteJsonString(value),
                    tokens
                )
                index = nextIndex
                continue
            }
            splitYamlLine(indent, content, tokens)
        }
        return tokens
    }

    private fun splitYamlLine(indent: Int, content: String, tokens: MutableList<YamlLine>) {
        if (!isYamlSequenceLine(content)) {
            tokens.add(YamlLine(indent, content))
            return
        }
        val afterDash = content.substring(1)
        if (afterDash.isBlank()) {
            tokens.add(YamlLine(indent, "-"))
            return
        }
        // "-" 后必须跟空白才是序列项；"-1" 这类负数仍是标量
        if (!afterDash.first().isWhitespace()) {
            tokens.add(YamlLine(indent, content))
            return
        }
        val spaces = afterDash.takeWhile { it == ' ' }.length
        val rest = afterDash.substring(spaces).trimEnd()
        val restIndent = indent + 1 + spaces
        if (rest == "-" || rest.startsWith("- ") || findYamlMappingColon(rest) >= 0) {
            tokens.add(YamlLine(indent, "-"))
            splitYamlLine(restIndent, rest, tokens)
        } else {
            tokens.add(YamlLine(indent, content))
        }
    }

    private fun splitYamlIndent(raw: String): Pair<Int, String> {
        var indent = 0
        var index = 0
        while (index < raw.length) {
            when (raw[index]) {
                ' ' -> indent++
                '\t' -> indent += 2
                else -> break
            }
            index++
        }
        return indent to raw.substring(index)
    }

    private fun leadingIndentCount(raw: String): Int {
        var indent = 0
        var index = 0
        while (index < raw.length) {
            when (raw[index]) {
                ' ' -> indent++
                '\t' -> indent += 2
                else -> return indent
            }
            index++
        }
        return indent
    }

    private fun stripYamlComment(text: String): String {
        var single = false
        var double = false
        var escaped = false
        text.forEachIndexed { index, char ->
            if (double) {
                if (escaped) {
                    escaped = false
                } else if (char == '\\') {
                    escaped = true
                } else if (char == '"') {
                    double = false
                }
                return@forEachIndexed
            }
            if (single) {
                if (char == '\'') {
                    single = false
                }
                return@forEachIndexed
            }
            when (char) {
                '"' -> double = true
                '\'' -> single = true
                '#' -> if (index == 0 || text[index - 1].isWhitespace()) {
                    return text.substring(0, index).trimEnd()
                }
            }
        }
        return text.trimEnd()
    }

    private fun detectBlockScalarHeader(text: String): BlockScalarHeader? {
        if (text.startsWith("- ")) {
            val rest = text.substring(2).trimStart()
            parseBlockIndicator(rest)?.let { indicator ->
                return BlockScalarHeader("-", indicator.first, indicator.second)
            }
            val colon = findYamlMappingColon(rest)
            if (colon >= 0) {
                val valuePart = rest.substring(colon + 1).trimStart()
                parseBlockIndicator(valuePart)?.let { indicator ->
                    val prefix = "- " + rest.substring(0, colon + 1).trimEnd()
                    return BlockScalarHeader(prefix, indicator.first, indicator.second)
                }
            }
            return null
        }
        val colon = findYamlMappingColon(text)
        if (colon >= 0) {
            val valuePart = text.substring(colon + 1).trimStart()
            parseBlockIndicator(valuePart)?.let { indicator ->
                val prefix = text.substring(0, colon + 1).trimEnd()
                return BlockScalarHeader(prefix, indicator.first, indicator.second)
            }
        }
        return null
    }

    /** 解析 `|` / `>` 及其 chomp 标记，返回 (是否折叠, chomp 字符)。 */
    private fun parseBlockIndicator(text: String): Pair<Boolean, Char>? {
        val value = text.trim()
        if (value.isEmpty() || (value[0] != '|' && value[0] != '>')) {
            return null
        }
        val folded = value[0] == '>'
        val rest = value.substring(1).trim()
        var chomp = ' '
        rest.forEach { char ->
            when (char) {
                '-', '+' -> chomp = char
                in '1'..'9' -> Unit
                else -> return null
            }
        }
        return folded to chomp
    }

    private fun buildBlockScalar(lines: List<String>, folded: Boolean, chomp: Char): String {
        val body = if (!folded) {
            lines.joinToString("\n")
        } else {
            val builder = StringBuilder()
            var pendingBlank = 0
            for (line in lines) {
                if (line.isEmpty()) {
                    pendingBlank++
                    continue
                }
                if (builder.isNotEmpty()) {
                    if (pendingBlank > 0) {
                        repeat(pendingBlank) { builder.append('\n') }
                    } else {
                        builder.append(' ')
                    }
                }
                builder.append(line)
                pendingBlank = 0
            }
            builder.toString()
        }
        return when (chomp) {
            '-' -> body.trimEnd('\n')
            '+' -> if (body.endsWith("\n")) body else body + "\n"
            else -> if (body.isEmpty()) "" else body.trimEnd('\n') + "\n"
        }
    }

    private fun quoteJsonString(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') append("\\u%04X".format(char.code)) else append(char)
            }
        }
        append('"')
    }

    private fun isYamlSequenceLine(text: String): Boolean =
        text == "-" || text.startsWith("- ")

    /** 查找块映射的 `:`：忽略引号内以及后一个字符不是空白的冒号（URL、时间等）。 */
    private fun findYamlMappingColon(text: String): Int {
        var single = false
        var double = false
        var escaped = false
        var depth = 0
        text.forEachIndexed { index, char ->
            if (double) {
                if (escaped) escaped = false
                else if (char == '\\') escaped = true
                else if (char == '"') double = false
                return@forEachIndexed
            }
            if (single) {
                if (char == '\'') single = false
                return@forEachIndexed
            }
            when (char) {
                '"' -> double = true
                '\'' -> single = true
                '[', '{' -> depth++
                ']', '}' -> if (depth > 0) depth--
                ':' -> if (depth == 0 && (index + 1 == text.length || text[index + 1].isWhitespace())) {
                    return index
                }
            }
        }
        return -1
    }

    private class YamlParser(private val tokens: List<YamlLine>) {

        private var index = 0

        fun parse(): JsonElement {
            val first = tokens.first()
            val result = parseBlock(first.indent)
            if (index < tokens.size) {
                throw IllegalArgumentException("Unexpected YAML content: ${tokens[index].text}")
            }
            return result
        }

        private fun parseBlock(indent: Int): JsonElement {
            val line = tokens[index]
            return when {
                isYamlSequenceLine(line.text) -> parseSequence(indent)
                findYamlMappingColon(line.text) >= 0 -> parseMapping(indent)
                else -> {
                    index++
                    parseValueText(line.text)
                }
            }
        }

        private fun parseMapping(indent: Int): JsonObject {
            val obj = JsonObject()
            while (index < tokens.size) {
                val line = tokens[index]
                if (line.indent < indent) {
                    break
                }
                if (line.indent > indent) {
                    throw IllegalArgumentException("Unexpected YAML indentation: ${line.text}")
                }
                if (isYamlSequenceLine(line.text)) {
                    break
                }
                val colon = findYamlMappingColon(line.text)
                if (colon < 0) {
                    throw IllegalArgumentException("Invalid YAML mapping entry: ${line.text}")
                }
                val key = parseYamlKey(line.text.substring(0, colon).trim())
                val rest = line.text.substring(colon + 1).trim()
                index++
                val value: JsonElement = if (rest.isEmpty()) {
                    if (index < tokens.size &&
                        (tokens[index].indent > indent ||
                            (tokens[index].indent == indent && isYamlSequenceLine(tokens[index].text)))
                    ) {
                        parseBlock(tokens[index].indent)
                    } else {
                        JsonNull.INSTANCE
                    }
                } else {
                    parseValueText(rest)
                }
                obj.add(key, value)
            }
            return obj
        }

        private fun parseSequence(indent: Int): JsonArray {
            val array = JsonArray()
            while (index < tokens.size) {
                val line = tokens[index]
                if (line.indent != indent || !isYamlSequenceLine(line.text)) {
                    break
                }
                if (line.text.trim() == "-") {
                    index++
                    val value = if (index < tokens.size && tokens[index].indent > indent) {
                        parseBlock(tokens[index].indent)
                    } else {
                        JsonNull.INSTANCE
                    }
                    array.add(value)
                } else {
                    val rest = line.text.substring(1).trimStart()
                    index++
                    array.add(parseValueText(rest))
                }
            }
            return array
        }

        private fun parseYamlKey(rawKey: String): String {
            if (rawKey.length >= 2 &&
                ((rawKey.startsWith("'") && rawKey.endsWith("'")) ||
                    (rawKey.startsWith("\"") && rawKey.endsWith("\"")))
            ) {
                return scalarString(rawKey)
            }
            return rawKey
        }

        private fun parseValueText(raw: String): JsonElement {
            val text = raw.trim()
            if (text.isEmpty()) {
                return JsonNull.INSTANCE
            }
            if (text.startsWith("[") && text.endsWith("]")) {
                return parseFlowSequence(text.substring(1, text.length - 1))
            }
            if (text.startsWith("{") && text.endsWith("}")) {
                return parseFlowMapping(text.substring(1, text.length - 1))
            }
            return parseScalar(text)
        }

        private fun parseFlowSequence(body: String): JsonArray {
            val array = JsonArray()
            if (body.isBlank()) {
                return array
            }
            splitTopLevel(body).forEach { part ->
                array.add(parseValueText(part))
            }
            return array
        }

        private fun parseFlowMapping(body: String): JsonObject {
            val obj = JsonObject()
            if (body.isBlank()) {
                return obj
            }
            splitTopLevel(body).forEach { part ->
                val colon = findFlowColon(part)
                if (colon >= 0) {
                    val key = parseYamlKey(part.substring(0, colon).trim())
                    obj.add(key, parseValueText(part.substring(colon + 1)))
                }
            }
            return obj
        }

        private fun splitTopLevel(text: String): List<String> {
            val parts = ArrayList<String>()
            val current = StringBuilder()
            var single = false
            var double = false
            var escaped = false
            var depth = 0
            text.forEach { char ->
                when {
                    double -> {
                        current.append(char)
                        if (escaped) escaped = false
                        else if (char == '\\') escaped = true
                        else if (char == '"') double = false
                    }

                    single -> {
                        current.append(char)
                        if (char == '\'') single = false
                    }

                    char == '"' -> {
                        double = true
                        current.append(char)
                    }

                    char == '\'' -> {
                        single = true
                        current.append(char)
                    }

                    char == '[' || char == '{' -> {
                        depth++
                        current.append(char)
                    }

                    char == ']' || char == '}' -> {
                        if (depth > 0) depth--
                        current.append(char)
                    }

                    char == ',' && depth == 0 -> {
                        parts.add(current.toString())
                        current.setLength(0)
                    }

                    else -> current.append(char)
                }
            }
            if (current.isNotEmpty()) {
                parts.add(current.toString())
            }
            return parts
        }

        private fun findFlowColon(text: String): Int {
            var single = false
            var double = false
            var escaped = false
            var depth = 0
            text.forEachIndexed { index, char ->
                if (double) {
                    if (escaped) escaped = false
                    else if (char == '\\') escaped = true
                    else if (char == '"') double = false
                    return@forEachIndexed
                }
                if (single) {
                    if (char == '\'') single = false
                    return@forEachIndexed
                }
                when (char) {
                    '"' -> double = true
                    '\'' -> single = true
                    '[', '{' -> depth++
                    ']', '}' -> if (depth > 0) depth--
                    ':' -> if (depth == 0) return index
                }
            }
            return -1
        }

        private fun parseScalar(raw: String): JsonElement {
            if (raw.length >= 2 && raw.startsWith("'") && raw.endsWith("'")) {
                return JsonPrimitive(raw.substring(1, raw.length - 1).replace("''", "'"))
            }
            if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                return JsonPrimitive(unescapeDoubleQuoted(raw.substring(1, raw.length - 1)))
            }
            return when (raw.lowercase(Locale.ROOT)) {
                "null", "~" -> JsonNull.INSTANCE
                "true" -> JsonPrimitive(true)
                "false" -> JsonPrimitive(false)
                else -> if (YAML_NUMBER.matches(raw)) {
                    JsonPrimitive(BigDecimal(raw))
                } else {
                    JsonPrimitive(raw)
                }
            }
        }

        private fun scalarString(raw: String): String = when {
            raw.length >= 2 && raw.startsWith("'") && raw.endsWith("'") ->
                raw.substring(1, raw.length - 1).replace("''", "'")

            raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"") ->
                unescapeDoubleQuoted(raw.substring(1, raw.length - 1))

            else -> raw
        }

        private fun unescapeDoubleQuoted(raw: String): String = buildString(raw.length) {
            var index = 0
            while (index < raw.length) {
                val char = raw[index]
                if (char != '\\' || index + 1 >= raw.length) {
                    append(char)
                    index++
                    continue
                }
                val next = raw[index + 1]
                when (next) {
                    'n' -> { append('\n'); index += 2 }
                    'r' -> { append('\r'); index += 2 }
                    't' -> { append('\t'); index += 2 }
                    'b' -> { append('\b'); index += 2 }
                    'f' -> { append('\u000C'); index += 2 }
                    '"' -> { append('"'); index += 2 }
                    '\\' -> { append('\\'); index += 2 }
                    '/' -> { append('/'); index += 2 }
                    'u' -> {
                        val hex = raw.substring(index + 2, minOf(index + 6, raw.length))
                        val code = hex.toIntOrNull(16)
                        if (hex.length == 4 && code != null) {
                            append(code.toChar())
                            index += 6
                        } else {
                            append(next)
                            index += 2
                        }
                    }

                    else -> {
                        append(next)
                        index += 2
                    }
                }
            }
        }
    }

    // ===== Properties =====

    /**
     * Properties 扁平键转嵌套树：
     * - 支持标准注释、续行与反斜杠转义；
     * - 键按 `.` 分段、`[index]` 表示数组下标（与 JSON → Properties 的输出一致）；
     * - 值按布尔/数字/null 推断类型，空值保留为空字符串。
     */
    private fun parseProperties(text: String): JsonElement? {
        val entries = readPropertyEntries(text)
        if (entries.isEmpty()) {
            return null
        }
        var root: JsonElement? = null
        for ((key, rawValue) in entries) {
            val path = parsePropertyPath(key)
            if (path.isEmpty()) {
                continue
            }
            val value = parsePropertyValue(rawValue)
            root = setPropertyPath(root, path, value)
        }
        return root
    }

    private fun readPropertyEntries(text: String): List<Pair<String, String>> {
        val physicalLines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val logicalLines = ArrayList<String>()
        val current = StringBuilder()
        var continuing = false
        for (line in physicalLines) {
            if (continuing) {
                current.append(line.trimStart())
            } else {
                val trimmed = line.trimStart()
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                    continue
                }
                current.setLength(0)
                current.append(trimmed)
            }
            var backslashes = 0
            var checkIndex = current.length - 1
            while (checkIndex >= 0 && current[checkIndex] == '\\') {
                backslashes++
                checkIndex--
            }
            if (backslashes % 2 == 1) {
                current.deleteCharAt(current.length - 1)
                continuing = true
            } else {
                logicalLines.add(current.toString())
                continuing = false
            }
        }
        if (current.isNotEmpty()) {
            logicalLines.add(current.toString())
        }
        return logicalLines.mapNotNull { parsePropertyLine(it) }
    }

    private fun parsePropertyLine(line: String): Pair<String, String>? {
        val keyBuilder = StringBuilder()
        var index = 0
        var escaped = false
        while (index < line.length) {
            val char = line[index]
            if (!escaped && (char == '=' || char == ':' || char.isWhitespace())) {
                break
            }
            if (!escaped && char == '\\') {
                escaped = true
                keyBuilder.append(char)
            } else {
                escaped = false
                keyBuilder.append(char)
            }
            index++
        }
        while (index < line.length && line[index].isWhitespace()) {
            index++
        }
        if (index < line.length && (line[index] == '=' || line[index] == ':')) {
            index++
        }
        while (index < line.length && line[index].isWhitespace()) {
            index++
        }
        val key = unescapeProperty(keyBuilder.toString())
        val value = unescapeProperty(line.substring(index))
        if (key.isEmpty()) {
            return null
        }
        return key to value
    }

    private fun unescapeProperty(raw: String): String = buildString(raw.length) {
        var index = 0
        while (index < raw.length) {
            val char = raw[index]
            if (char != '\\' || index + 1 >= raw.length) {
                append(char)
                index++
                continue
            }
            val next = raw[index + 1]
            when (next) {
                'n' -> { append('\n'); index += 2 }
                'r' -> { append('\r'); index += 2 }
                't' -> { append('\t'); index += 2 }
                'f' -> { append('\u000C'); index += 2 }
                'u' -> {
                    val hex = raw.substring(index + 2, minOf(index + 6, raw.length))
                    val code = hex.toIntOrNull(16)
                    if (hex.length == 4 && code != null) {
                        append(code.toChar())
                        index += 6
                    } else {
                        append(next)
                        index += 2
                    }
                }

                else -> { append(next); index += 2 }
            }
        }
    }

    private sealed interface PathSegment {
        data class Property(val name: String) : PathSegment
        data class Index(val index: Int) : PathSegment
    }

    private fun parsePropertyPath(key: String): List<PathSegment> {
        val segments = ArrayList<PathSegment>()
        val nameBuilder = StringBuilder()
        var index = 0
        fun flushName() {
            if (nameBuilder.isNotEmpty()) {
                segments.add(PathSegment.Property(nameBuilder.toString()))
                nameBuilder.setLength(0)
            }
        }
        while (index < key.length) {
            when (val char = key[index]) {
                '.' -> {
                    flushName()
                    index++
                }

                '[' -> {
                    val end = key.indexOf(']', index + 1)
                    val rawIndex = if (end > index) key.substring(index + 1, end) else ""
                    val arrayIndex = rawIndex.toIntOrNull()
                    if (arrayIndex != null && arrayIndex >= 0) {
                        flushName()
                        segments.add(PathSegment.Index(arrayIndex))
                        index = end + 1
                    } else {
                        nameBuilder.append(char)
                        index++
                    }
                }

                else -> {
                    nameBuilder.append(char)
                    index++
                }
            }
        }
        flushName()
        return segments
    }

    private fun parsePropertyValue(raw: String): JsonElement = when (raw.lowercase(Locale.ROOT)) {
        "null" -> JsonNull.INSTANCE
        "true" -> JsonPrimitive(true)
        "false" -> JsonPrimitive(false)
        else -> if (NUMBER_TEXT.matches(raw)) {
            JsonPrimitive(BigDecimal(raw))
        } else {
            JsonPrimitive(raw)
        }
    }

    private fun setPropertyPath(root: JsonElement?, path: List<PathSegment>, value: JsonElement): JsonElement {
        val first = path.first()
        val actualRoot: JsonElement = when (first) {
            is PathSegment.Index -> if (root is JsonArray) root else JsonArray()
            is PathSegment.Property -> if (root is JsonObject) root else JsonObject()
        }
        setPropertyValue(actualRoot, path, 0, value)
        return actualRoot
    }

    private fun setPropertyValue(
        container: JsonElement,
        path: List<PathSegment>,
        position: Int,
        value: JsonElement
    ) {
        val segment = path[position]
        val last = position == path.lastIndex
        val nextIsIndex = !last && path[position + 1] is PathSegment.Index
        if (last) {
            when (segment) {
                is PathSegment.Property -> if (container is JsonObject) container.add(segment.name, value)
                is PathSegment.Index -> if (container is JsonArray) ensureArraySize(container, segment.index + 1).set(segment.index, value)
            }
            return
        }
        when (segment) {
            is PathSegment.Property -> {
                if (container !is JsonObject) {
                    return
                }
                val existing = container.get(segment.name)
                val child: JsonElement = when {
                    existing != null && !existing.isJsonNull -> {
                        if (nextIsIndex && existing is JsonArray) existing
                        else if (!nextIsIndex && existing is JsonObject) existing
                        else if (nextIsIndex) JsonArray() else JsonObject()
                    }

                    nextIsIndex -> JsonArray()
                    else -> JsonObject()
                }
                container.add(segment.name, child)
                setPropertyValue(child, path, position + 1, value)
            }

            is PathSegment.Index -> {
                if (container !is JsonArray) {
                    return
                }
                ensureArraySize(container, segment.index + 1)
                val existing = container.get(segment.index)
                val child: JsonElement = when {
                    existing != null && !existing.isJsonNull -> {
                        if (nextIsIndex && existing is JsonArray) existing
                        else if (!nextIsIndex && existing is JsonObject) existing
                        else if (nextIsIndex) JsonArray() else JsonObject()
                    }

                    nextIsIndex -> JsonArray()
                    else -> JsonObject()
                }
                container.set(segment.index, child)
                setPropertyValue(child, path, position + 1, value)
            }
        }
    }

    private fun ensureArraySize(array: JsonArray, size: Int): JsonArray {
        while (array.size() < size) {
            array.add(JsonNull.INSTANCE)
        }
        return array
    }
}
