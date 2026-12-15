package com.luckyframework.idea.debug.ui

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.Text
import org.xml.sax.InputSource
import java.io.StringReader
import java.math.BigDecimal
import javax.xml.parsers.DocumentBuilderFactory

/** Result 面板之间可以互相转换的结构化数据格式。 */
internal enum class DebugDataFormat {
    JSON,
    YAML,
    XML,
    PROPERTIES
}

/**
 * Result 正文的数据格式转换。
 *
 * 以 Gson 的 [JsonElement] 为中间模型：JSON 直接解析，XML 用 JDK DOM 解析后
 * 转成同一棵树，再按目标格式重新序列化。YAML 只作为输出格式（不解析 YAML 源），
 * 源文本不是结构化数据、解析失败或超过 [MAX_CONVERT_CHARS] 时返回 null，
 * 由调用方回退到原正文。
 */
internal object DebugResultFormatConverter {

    /**
     * 单次转换的正文上限。
     *
     * 转换发生在 EDT（用户切换数据类型时），超过该长度的正文直接回退，
     * 避免为了一次格式切换阻塞界面。
     */
    const val MAX_CONVERT_CHARS = 1_000_000

    private const val INDENT = "  "

    private val PRETTY_JSON = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create()

    private val YAML_KEY = Regex("[A-Za-z_][A-Za-z0-9_.-]*")

    private val XML_NUMBER = Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?""")

    /**
     * 把 [text] 从 [source] 格式转换为 [target] 格式。
     *
     * [source] 为 null（自动识别为非结构化文本）或与 [target] 相同时，
     * 调用方应直接使用原正文；源格式无法解析时返回 null。
     */
    fun convert(text: String, source: DebugDataFormat?, target: DebugDataFormat): String? {
        if (source == null || text.isBlank() || text.length > MAX_CONVERT_CHARS) {
            return null
        }
        if (source == target) {
            return text
        }
        val element = parse(text, source) ?: return null
        return when (target) {
            DebugDataFormat.JSON -> PRETTY_JSON.toJson(element)
            DebugDataFormat.YAML -> toYaml(element)
            DebugDataFormat.XML -> toXml(element)
            DebugDataFormat.PROPERTIES -> toProperties(element)
        }
    }

    private fun parse(text: String, source: DebugDataFormat): JsonElement? = when (source) {
        DebugDataFormat.JSON -> runCatching { JsonParser.parseString(text) }.getOrNull()
        DebugDataFormat.XML -> parseXml(text)
        // YAML / Properties 源解析暂不支持：切换到其他格式时保持原正文并按目标语言展示
        DebugDataFormat.YAML, DebugDataFormat.PROPERTIES -> null
    }

    // ===== JSON → YAML =====

    private fun toYaml(element: JsonElement): String = buildString {
        appendYaml(this, element, 0)
    }.trimEnd()

    private fun appendYaml(builder: StringBuilder, element: JsonElement, indent: Int) {
        val pad = INDENT.repeat(indent)
        when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                if (obj.size() == 0) {
                    builder.append(pad).append("{}\n")
                    return
                }
                obj.entrySet().forEach { (key, value) ->
                    builder.append(pad).append(yamlKey(key)).append(':')
                    when {
                        value.isJsonObject && value.asJsonObject.size() > 0 -> {
                            builder.append('\n')
                            appendYaml(builder, value, indent + 1)
                        }

                        value.isJsonArray && value.asJsonArray.size() > 0 -> {
                            builder.append('\n')
                            appendYamlArray(builder, value.asJsonArray, indent + 1)
                        }

                        else -> builder.append(' ').append(yamlScalar(value)).append('\n')
                    }
                }
            }

            element.isJsonArray -> appendYamlArray(builder, element.asJsonArray, indent)

            else -> builder.append(pad).append(yamlScalar(element)).append('\n')
        }
    }

    private fun appendYamlArray(builder: StringBuilder, array: JsonArray, indent: Int) {
        val pad = INDENT.repeat(indent)
        if (array.size() == 0) {
            builder.append(pad).append("[]\n")
            return
        }
        array.forEach { item ->
            val nested = (item.isJsonObject && item.asJsonObject.size() > 0) ||
                (item.isJsonArray && item.asJsonArray.size() > 0)
            if (nested) {
                // `-` 单独一行，子内容缩进一级；嵌套对象/数组都能保持合法缩进
                builder.append(pad).append("-\n")
                appendYaml(builder, item, indent + 1)
            } else {
                builder.append(pad).append("- ").append(yamlScalar(item)).append('\n')
            }
        }
    }

    private fun yamlScalar(element: JsonElement): String = when {
        element.isJsonNull -> "null"
        element.isJsonObject -> "{}"
        element.isJsonArray -> "[]"
        else -> {
            val primitive = element.asJsonPrimitive
            if (primitive.isBoolean || primitive.isNumber) {
                primitive.asString
            } else {
                yamlQuoted(primitive.asString)
            }
        }
    }

    /** 常见字段名直接输出，其余用双引号包裹，保证 YAML 合法。 */
    private fun yamlKey(key: String): String =
        if (YAML_KEY.matches(key)) key else yamlQuoted(key)

    private fun yamlQuoted(text: String): String = buildString(text.length + 2) {
        append('"')
        text.forEach { char ->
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

    // ===== JSON → XML =====

    private fun toXml(element: JsonElement): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        appendXmlElement(this, element, "result", 0)
    }.trimEnd()

    private fun appendXmlElement(
        builder: StringBuilder,
        element: JsonElement,
        name: String,
        indent: Int
    ) {
        val pad = INDENT.repeat(indent)
        when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                if (obj.size() == 0) {
                    builder.append(pad).append('<').append(name).append("/>\n")
                    return
                }
                builder.append(pad).append('<').append(name).append(">\n")
                obj.entrySet().forEach { (key, value) ->
                    appendXmlField(builder, key, value, indent + 1)
                }
                builder.append(pad).append("</").append(name).append(">\n")
            }

            element.isJsonArray -> {
                val array = element.asJsonArray
                if (array.size() == 0) {
                    builder.append(pad).append('<').append(name).append("/>\n")
                    return
                }
                builder.append(pad).append('<').append(name).append(">\n")
                array.forEach { item -> appendXmlElement(builder, item, "item", indent + 1) }
                builder.append(pad).append("</").append(name).append(">\n")
            }

            else -> {
                val text = xmlScalar(element)
                if (text.isEmpty()) {
                    builder.append(pad).append('<').append(name).append("/>\n")
                } else {
                    builder.append(pad).append('<').append(name).append('>')
                        .append(escapeXml(text))
                        .append("</").append(name).append(">\n")
                }
            }
        }
    }

    /**
     * 对象字段转 XML。
     *
     * 数组用重复的同名字段表示，反向解析时能重新聚合为数组；
     * 顶层数组没有字段名，元素统一用 `item`。
     */
    private fun appendXmlField(
        builder: StringBuilder,
        key: String,
        value: JsonElement,
        indent: Int
    ) {
        val name = xmlName(key)
        if (value.isJsonArray && value.asJsonArray.size() > 0) {
            value.asJsonArray.forEach { item -> appendXmlElement(builder, item, name, indent) }
        } else {
            appendXmlElement(builder, value, name, indent)
        }
    }

    private fun xmlScalar(element: JsonElement): String = when {
        element.isJsonNull -> ""
        element.isJsonPrimitive -> element.asJsonPrimitive.asString
        else -> ""
    }

    /** JSON 字段名 → 合法的 XML 元素名；非法字符替换为下划线，首字符非法时补前缀。 */
    private fun xmlName(key: String): String {
        val sanitized = buildString(key.length) {
            key.forEach { char ->
                append(if (char.isLetterOrDigit() || char == '_' || char == '-' || char == '.') char else '_')
            }
        }
        val name = sanitized.ifBlank { "field" }
        return if (name.first().isLetter() || name.first() == '_') name else "_$name"
    }

    private fun escapeXml(text: String): String = buildString(text.length) {
        text.forEach { char ->
            when (char) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(char)
            }
        }
    }

    // ===== JSON → Properties =====

    /**
     * JSON 树 → 扁平 properties。
     *
     * 对象字段用 `.` 连接，数组元素用 `[index]` 标记；根节点是数组时
     * 键从 `[0]` 开始，根节点是标量时使用 `value` 作为键。空对象/数组
     * 输出空值行，保留字段存在性。
     */
    private fun toProperties(element: JsonElement): String = buildString {
        appendProperties(this, element, "")
    }.trimEnd()

    private fun appendProperties(builder: StringBuilder, element: JsonElement, prefix: String) {
        when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                if (obj.size() == 0) {
                    if (prefix.isNotEmpty()) {
                        appendPropertyLine(builder, prefix, "")
                    }
                    return
                }
                obj.entrySet().forEach { (key, value) ->
                    val path = if (prefix.isEmpty()) key else "$prefix.$key"
                    appendProperties(builder, value, path)
                }
            }

            element.isJsonArray -> {
                val array = element.asJsonArray
                if (array.size() == 0) {
                    if (prefix.isNotEmpty()) {
                        appendPropertyLine(builder, prefix, "")
                    }
                    return
                }
                array.forEachIndexed { index, item ->
                    val path = if (prefix.isEmpty()) "[$index]" else "$prefix[$index]"
                    appendProperties(builder, item, path)
                }
            }

            else -> appendPropertyLine(builder, prefix.ifEmpty { "value" }, propertyScalar(element))
        }
    }

    private fun appendPropertyLine(builder: StringBuilder, key: String, value: String) {
        builder.append(escapePropertyKey(key))
            .append('=')
            .append(escapePropertyValue(value))
            .append('\n')
    }

    private fun propertyScalar(element: JsonElement): String = when {
        element.isJsonNull -> ""
        element.isJsonPrimitive -> element.asJsonPrimitive.asString
        else -> ""
    }

    /** Properties 键转义：分隔符与空白必须反斜杠转义，行首的 #/! 也需要转义。 */
    private fun escapePropertyKey(key: String): String = buildString(key.length) {
        key.forEachIndexed { index, char ->
            when (char) {
                '\\' -> append("\\\\")
                '=' -> append("\\=")
                ':' -> append("\\:")
                ' ' -> append("\\ ")
                '\t' -> append("\\t")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '#', '!' -> if (index == 0) append('\\').append(char) else append(char)
                else -> append(char)
            }
        }
    }

    /** Properties 值转义：反斜杠、换行与行首空格；中文等值保持原样。 */
    private fun escapePropertyValue(value: String): String = buildString(value.length) {
        value.forEachIndexed { index, char ->
            when (char) {
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                ' ' -> if (index == 0) append("\\ ") else append(char)
                else -> append(char)
            }
        }
    }

    // ===== XML → JSON =====

    internal fun parseXml(text: String): JsonElement? = runCatching {
        val factory = DocumentBuilderFactory.newInstance()
        // 禁止外部实体与 DTD，避免解析不可信结果时读取本地/网络资源
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        val document = factory.newDocumentBuilder().parse(InputSource(StringReader(text)))
        document.documentElement?.let(::elementToJson)
    }.getOrNull()

    /**
     * DOM 元素 → JSON。
     *
     * 无子元素的元素取文本（数字/布尔自动转换）；有子元素时按同名子元素
     * 聚合为数组，属性写成 `@name` 字段，混排文本写入 `#text`。
     */
    private fun elementToJson(element: Element): JsonElement {
        val childElements = ArrayList<Element>()
        val directText = StringBuilder()
        val nodes = element.childNodes
        for (index in 0 until nodes.length) {
            when (val node: Node = nodes.item(index)) {
                is Element -> childElements.add(node)
                is Text -> directText.append(node.data)
                else -> Unit
            }
        }
        if (childElements.isEmpty()) {
            return scalarOfXmlText(directText.toString().trim())
        }
        val result = JsonObject()
        val attributes = element.attributes
        for (index in 0 until attributes.length) {
            val attribute = attributes.item(index)
            result.add("@" + attribute.nodeName, scalarOfXmlText(attribute.nodeValue.orEmpty()))
        }
        val grouped = LinkedHashMap<String, MutableList<JsonElement>>()
        childElements.forEach { child ->
            grouped.getOrPut(child.tagName) { ArrayList() }.add(elementToJson(child))
        }
        grouped.forEach { (name, values) ->
            if (values.size == 1) {
                result.add(name, values[0])
            } else {
                result.add(name, JsonArray().apply { values.forEach { add(it) } })
            }
        }
        directText.toString().trim().takeIf { it.isNotEmpty() }?.let {
            result.add("#text", JsonPrimitive(it))
        }
        return result
    }

    private fun scalarOfXmlText(text: String): JsonElement {
        if (text.isEmpty()) {
            return JsonNull.INSTANCE
        }
        if (text == "true") {
            return JsonPrimitive(true)
        }
        if (text == "false") {
            return JsonPrimitive(false)
        }
        if (XML_NUMBER.matches(text)) {
            return JsonPrimitive(BigDecimal(text))
        }
        return JsonPrimitive(text)
    }
}
