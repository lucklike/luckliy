package com.luckyframework.idea.debug.invoke

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.util.Base64

/**
 * 表单值与 JSON 文本到协议参数的转换。
 *
 * 输出是「类型标签 + 值」的数组，由 launcher 按方法签名还原。
 * 插件进程不加载用户类型，因此这里只做字面量层面的判断；
 * List/Map/POJO 的嵌套值保持原始 JSON，由 launcher 按目标泛型转换。
 */
object DebugArgumentCodec {

    class CodecException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

    fun encodeForm(values: Map<String, String>, parameters: List<DebugParameter>): JsonArray {
        val result = JsonArray()
        for (parameter in parameters) {
            if (parameter.kind == DebugParameterKind.UNSUPPORTED) {
                throw CodecException("参数 ${parameter.name} 暂不支持：${parameter.unsupportedReason ?: "类型不支持"}")
            }
            val text = values[parameter.name]
            if (parameter.kind == DebugParameterKind.CODE && text.isNullOrBlank()) {
                throw CodecException("参数 ${parameter.name} 需要 Java 代码，请在 Label 模式中填写")
            }
            // 表单最终也编码为 JSON，没有 Jackson 创建入口的类型同样无法构造
            if (parameter.kind != DebugParameterKind.CODE && !parameter.jsonCreatable) {
                throw jsonNotCreatable(parameter)
            }
            if (text.isNullOrBlank()) {
                if (parameter.required && parameter.kind != DebugParameterKind.STRING) {
                    throw CodecException("参数 ${parameter.name} 不能为空")
                }
                result.add(
                    if (parameter.kind == DebugParameterKind.STRING) stringNode("") else nullNode()
                )
                continue
            }
            result.add(encodeText(text, parameter))
        }
        return result
    }

    fun encodeJson(text: String, parameters: List<DebugParameter>): JsonArray {
        parameters.firstOrNull { it.kind == DebugParameterKind.CODE }?.let {
            throw CodecException("参数 ${it.name} 是 Java 代码参数，请在 Label 模式中填写")
        }
        parameters.firstOrNull { !it.jsonCreatable }?.let { throw jsonNotCreatable(it) }
        val element = parseJson(text, null)
        if (element.isJsonArray) {
            return encodeByPosition(element.asJsonArray, parameters)
        }
        if (element.isJsonObject) {
            return encodeByName(element.asJsonObject, parameters)
        }
        throw CodecException("JSON 必须是对象或数组")
    }

    /**
     * Label 模式编码：每个参数按自己选择的传参方式转换。
     *
     * SIMPLE 直接按类型编码字面量（字符串不加引号），JSON 解析编辑器里的
     * JSON 值，JAVA 交给 launcher 编译执行。空值规则与 [encodeForm] 一致：
     * 非字符串的必填参数留空时报错，字符串留空按空串提交。
     */
    fun encodeLabel(inputs: List<DebugLabelInput>, parameters: List<DebugParameter>): JsonArray {
        val byIndex = inputs.associateBy { it.index }
        val result = JsonArray()
        for (parameter in parameters) {
            if (parameter.kind == DebugParameterKind.UNSUPPORTED) {
                throw CodecException("参数 ${parameter.name} 暂不支持：${parameter.unsupportedReason ?: "类型不支持"}")
            }
            val input = byIndex[parameter.index]
            val mode = input?.mode ?: parameter.defaultLabelMode
            val text = input?.text.orEmpty()
            if (mode == DebugLabelMode.JAVA) {
                if (text.isBlank()) {
                    throw CodecException("参数 ${parameter.name} 需要 Java 代码")
                }
                result.add(DebugCodeArguments.javaNode(text))
                continue
            }
            // 接口/抽象类只能用代码实例化，Simple/Json 无法表达
            if (parameter.kind == DebugParameterKind.CODE) {
                throw CodecException("参数 ${parameter.name} 是接口或抽象类，请使用 Java 模式")
            }
            // Json 子模式同样依赖 Jackson 构造实例
            if (!parameter.jsonCreatable) {
                throw jsonNotCreatable(parameter)
            }
            if (text.isBlank()) {
                if (parameter.required && parameter.kind != DebugParameterKind.STRING) {
                    throw CodecException("参数 ${parameter.name} 不能为空")
                }
                result.add(
                    if (parameter.kind == DebugParameterKind.STRING) stringNode("") else nullNode()
                )
                continue
            }
            result.add(
                if (mode == DebugLabelMode.SIMPLE) {
                    encodeText(text, parameter)
                } else {
                    encodeElement(parseJson(text, parameter), parameter)
                }
            )
        }
        return result
    }

    /**
     * 表单空值的输入提示。
     *
     * 只描述该类型可接受的字面量形态，不参与编码；UI 放在 label 的
     * tooltip 与输入框提示里，避免用户面对 List/POJO 时不知道要填什么。
     */
    fun exampleOf(parameter: DebugParameter): String = when (parameter.kind) {
        DebugParameterKind.STRING -> "text"
        DebugParameterKind.BOOLEAN -> "true / false"
        DebugParameterKind.INT, DebugParameterKind.LONG -> "123"
        DebugParameterKind.DOUBLE, DebugParameterKind.DECIMAL -> "1.5"
        DebugParameterKind.BIGINT -> "12345678901234567890"
        DebugParameterKind.CHAR -> "a"
        DebugParameterKind.ENUM -> parameter.enumConstants.firstOrNull() ?: "ENUM_CONSTANT"
        DebugParameterKind.FILE -> "C:\\path\\to\\file"
        DebugParameterKind.BYTES -> "Base64 text or a local file"
        DebugParameterKind.LIST -> "[1, 2, 3]"
        DebugParameterKind.MAP -> "{\"key\": \"value\"}"
        DebugParameterKind.OBJECT -> "{\"field\": \"value\"}"
        DebugParameterKind.CODE -> "Java code (Label mode)"
        DebugParameterKind.UNSUPPORTED -> parameter.unsupportedReason ?: "unsupported type"
    }

    /**
     * JSON 参数模式的模板：按参数名生成字段结构的纯 JSON 骨架。
     *
     * 模板不再写 `//` 注释：字段类型与 Javadoc 说明由
     * [DebugJsonDocumentation] 在悬停 key 时展示，避免注释挤占编辑区。
     * 用户仍可手写注释，[parseJson] 会先去掉；列表元素可解析时给一条
     * 示例元素，否则给空数组。
     */
    fun sampleJson(parameters: List<DebugParameter>): String = renderObject(parameters, "", false)

    /**
     * 表单里列表/Map/无法展开对象的初始文本。
     *
     * 列表元素是对象时生成带注释的单元素骨架，用户只填值、不用记字段名；
     * 标量列表、Map 与未知对象给空容器，避免误发示例数据。
     */
    fun formTemplateOf(parameter: DebugParameter): String = when (parameter.kind) {
        DebugParameterKind.LIST -> renderList(parameter.element, "", true)
        DebugParameterKind.MAP, DebugParameterKind.OBJECT -> "{}"
        DebugParameterKind.CODE -> ""
        else -> exampleOf(parameter)
    }

    /**
     * Label 模式单个参数的初始 JSON 值。
     *
     * 与整段 JSON 模板共用同一套渲染：对象/列表展开字段骨架，
     * 字符串给空串、数字给 0、布尔给 false，保证编辑器内容始终是合法 JSON。
     */
    fun labelTemplateOf(parameter: DebugParameter): String = renderValue(parameter, "", false)

    /**
     * Simple 模式的初始文本：标量给类型示例，字符串类不带引号。
     *
     * 与 [labelTemplateOf] 的区别是编辑器内容就是最终提交的字面量，
     * 字符串不需要再包一层 JSON 引号；容器仍沿用 JSON 骨架。
     */
    fun simpleTemplateOf(parameter: DebugParameter): String = when (parameter.kind) {
        DebugParameterKind.STRING,
        DebugParameterKind.FILE,
        DebugParameterKind.BYTES,
        DebugParameterKind.CODE -> ""
        DebugParameterKind.CHAR -> "a"
        DebugParameterKind.BOOLEAN -> "false"
        DebugParameterKind.INT,
        DebugParameterKind.LONG,
        DebugParameterKind.DOUBLE,
        DebugParameterKind.DECIMAL,
        DebugParameterKind.BIGINT -> "0"
        DebugParameterKind.ENUM -> parameter.enumConstants.firstOrNull().orEmpty()
        else -> labelTemplateOf(parameter)
    }

    /** Simple 文本 → JSON 模式文本：字符串类补引号，其余保留字面量。 */
    fun jsonTextOfSimpleText(parameter: DebugParameter, simpleText: String): String = when {
        isTextKind(parameter) -> quote(simpleText)
        else -> simpleText
    }

    /**
     * JSON 模式文本 → Simple 文本：标量取字面量，容器原样保留 JSON 文本。
     *
     * 切换模式不能因编辑器内容不完整而阻断：解析失败时原样返回。
     */
    fun simpleTextOfJsonText(parameter: DebugParameter, jsonText: String): String {
        if (parameter.kind == DebugParameterKind.LIST ||
            parameter.kind == DebugParameterKind.MAP ||
            parameter.kind == DebugParameterKind.OBJECT
        ) {
            // 容器在两种模式下都是 JSON 文本，保留缩进与手写注释
            return jsonText
        }
        val text = jsonText.trim()
        if (text.isEmpty()) {
            return ""
        }
        val element = runCatching { JsonParser.parseString(stripComments(text)) }.getOrNull()
            ?: return text
        if (element.isJsonNull) {
            return ""
        }
        return if (element.isJsonPrimitive) element.asString else element.toString()
    }

    /**
     * 表单值 → Label 编辑器文本。
     *
     * 字符串类参数补 JSON 引号，容器与数字/布尔直接沿用表单文本；
     * 编辑器因此始终显示带语法高亮的合法 JSON。
     */
    fun labelTextOfFormValue(parameter: DebugParameter, formValue: String): String =
        when (parameter.kind) {
            DebugParameterKind.STRING,
            DebugParameterKind.CHAR,
            DebugParameterKind.ENUM,
            DebugParameterKind.FILE,
            DebugParameterKind.BYTES -> quote(formValue)
            else -> formValue
        }

    /**
     * 表单值 → Label JSON 编辑器文本：以完整字段模板为底，用表单已有值覆盖。
     *
     * 表单会跳过留空字段，直接使用表单 JSON 会让参数对应的 JSON 缺少字段；
     * 这里先渲染完整骨架，再把表单值合并进去，保证覆盖参数的所有字段。
     */
    fun labelJsonTextOfFormValue(parameter: DebugParameter, formValue: String): String {
        if (parameter.kind != DebugParameterKind.OBJECT) {
            return labelTextOfFormValue(parameter, formValue)
        }
        val template = runCatching { JsonParser.parseString(labelTemplateOf(parameter)) }.getOrNull()
            ?: return labelTextOfFormValue(parameter, formValue)
        val actual = runCatching { JsonParser.parseString(stripComments(formValue)) }.getOrNull()
            ?: return labelTextOfFormValue(parameter, formValue)
        if (!template.isJsonObject || !actual.isJsonObject) {
            return labelTextOfFormValue(parameter, formValue)
        }
        return SAMPLE_GSON.toJson(mergeInto(template.deepCopy(), actual))
    }

    /** 模板与表单值合并：表单里已有的键覆盖模板，模板独有的键保留。 */
    private fun mergeInto(template: JsonElement, actual: JsonElement): JsonElement {
        if (template.isJsonObject && actual.isJsonObject) {
            val result = template.asJsonObject
            for ((key, value) in actual.asJsonObject.entrySet()) {
                val existing = result.get(key)
                result.add(key, if (existing != null) mergeInto(existing, value) else value)
            }
            return result
        }
        return actual
    }

    /**
     * Label 编辑器文本 → 表单值：容器保留 JSON 文本，标量取字面量文本。
     *
     * 编辑器内容按 JSON 解析；不是合法 JSON 时抛 [CodecException]，
     * 由执行入口统一提示，与表单字段错误同一套文案。
     */
    fun formValueOfLabelText(parameter: DebugParameter, labelText: String): String {
        // Java 代码不是 JSON，原样保留缩进与注释，由 launcher 直接编译
        if (parameter.kind == DebugParameterKind.CODE) {
            return labelText
        }
        val text = labelText.trim()
        if (text.isEmpty()) {
            return ""
        }
        val element = parseJson(text, parameter)
        if (element.isJsonNull) {
            return ""
        }
        return when (parameter.kind) {
            DebugParameterKind.LIST,
            DebugParameterKind.MAP,
            DebugParameterKind.OBJECT -> element.toString()
            else -> if (element.isJsonPrimitive) {
                element.asString
            } else {
                throw CodecException("参数 ${parameter.name} 必须是标量值")
            }
        }
    }

    /**
     * 从整段 JSON 里取某个参数的值，格式化后作为 Label 编辑器的初始文本。
     * 文本为空、不是 JSON 对象或缺少该参数时返回 null。
     */
    fun labelTextOfJsonValue(parameter: DebugParameter, jsonText: String): String? {
        // Java 代码参数不出现在 JSON 模板里，始终使用代码骨架
        if (parameter.kind == DebugParameterKind.CODE || jsonText.isBlank()) {
            return null
        }
        val root = runCatching { JsonParser.parseString(stripComments(jsonText)) }.getOrNull()
            ?: return null
        if (!root.isJsonObject) {
            return null
        }
        val value = root.asJsonObject.get(parameter.name) ?: return null
        if (value.isJsonNull) {
            return null
        }
        return SAMPLE_GSON.toJson(value)
    }

    /**
     * 整段 JSON → 表单值：按参数名（数组按位置）取同名值。
     *
     * 容器保留 JSON 文本，标量取字面量文本，可直接写回表单控件；
     * 文本为空、不是合法 JSON 或缺少某个参数时，该参数不出现在结果里，
     * 切换模式时也就不会覆盖目标模式已有的内容。
     */
    fun formValuesOfJsonText(parameters: List<DebugParameter>, jsonText: String): Map<String, String> {
        if (jsonText.isBlank()) {
            return emptyMap()
        }
        val root = runCatching { JsonParser.parseString(stripComments(jsonText)) }.getOrNull()
            ?: return emptyMap()
        return when {
            root.isJsonObject -> parameters
                .filter { it.kind != DebugParameterKind.CODE }
                .mapNotNull { parameter ->
                    val value = root.asJsonObject.get(parameter.name)?.takeIf { !it.isJsonNull }
                    value?.let { parameter.name to formTextOf(it) }
                }.toMap()

            root.isJsonArray && root.asJsonArray.size() == parameters.size ->
                parameters.mapIndexedNotNull { index, parameter ->
                    if (parameter.kind == DebugParameterKind.CODE) {
                        return@mapIndexedNotNull null
                    }
                    val value = root.asJsonArray[index]?.takeIf { !it.isJsonNull }
                    value?.let { parameter.name to formTextOf(it) }
                }.toMap()

            else -> emptyMap()
        }
    }

    /**
     * 表单值 → 整段 JSON：以 [baseJson] 为底，按参数名写回用户输入。
     *
     * 字符串类参数补引号，数字/布尔按字面量写入，容器按 JSON 解析；
     * 空值只在底稿已有该键时清理，底稿里没有的键保持原样，
     * 因此未输入过的参数（以及手写注释）不会被模式切换冲掉。
     */
    fun jsonTextWithFormValues(
        parameters: List<DebugParameter>,
        values: Map<String, String>,
        baseJson: String
    ): String {
        val base = runCatching { JsonParser.parseString(stripComments(baseJson)) }.getOrNull()
        if (base != null && base.isJsonArray && base.asJsonArray.size() == parameters.size) {
            val array = base.asJsonArray.deepCopy()
            parameters.forEachIndexed { index, parameter ->
                if (parameter.kind == DebugParameterKind.CODE) {
                    return@forEachIndexed
                }
                values[parameter.name]?.let { array.set(index, elementOfFormValue(parameter, it)) }
            }
            return if (array == base) baseJson else SAMPLE_GSON.toJson(array)
        }
        val root = base?.takeIf { it.isJsonObject }?.asJsonObject?.deepCopy() ?: JsonObject()
        for (parameter in parameters) {
            // Java 代码参数不进入 JSON：切换模式时不能把代码写进 JSON 文本
            if (parameter.kind == DebugParameterKind.CODE) {
                continue
            }
            val text = values[parameter.name] ?: continue
            if (text.isBlank()) {
                if (root.has(parameter.name)) {
                    if (isTextKind(parameter)) {
                        root.add(parameter.name, JsonPrimitive(""))
                    } else {
                        root.remove(parameter.name)
                    }
                }
                continue
            }
            root.add(parameter.name, elementOfFormValue(parameter, text))
        }
        return if (base != null && root == base) baseJson else SAMPLE_GSON.toJson(root)
    }

    private fun formTextOf(element: JsonElement): String =
        if (element.isJsonPrimitive) element.asString else element.toString()

    /** 字符串类参数在 JSON 里是带引号的文本，其余类型按字面量解析。 */
    private fun isTextKind(parameter: DebugParameter): Boolean = when (parameter.kind) {
        DebugParameterKind.STRING,
        DebugParameterKind.CHAR,
        DebugParameterKind.ENUM,
        DebugParameterKind.FILE,
        DebugParameterKind.BYTES -> true
        else -> false
    }

    /** 表单文本 → JSON 元素：容器与数字/布尔按字面量解析，解析失败时退化为字符串。 */
    private fun elementOfFormValue(parameter: DebugParameter, text: String): JsonElement = when {
        isTextKind(parameter) -> JsonPrimitive(text)
        text.isBlank() -> JsonNull.INSTANCE
        else -> runCatching { JsonParser.parseString(stripComments(text)) }.getOrNull()
            ?: JsonPrimitive(text)
    }

    private fun renderObject(
        fields: List<DebugParameter>,
        indent: String,
        withComments: Boolean
    ): String {
        if (fields.isEmpty()) {
            return "{}"
        }
        val childIndent = "$indent  "
        val body = fields.joinToString(",\n") { field ->
            buildString {
                if (withComments) {
                    append(childIndent).append("// ").append(commentOf(field)).append('\n')
                }
                append(childIndent).append(quote(field.name)).append(": ")
                append(renderValue(field, childIndent, withComments))
            }
        }
        return "{\n$body\n$indent}"
    }

    private fun renderValue(
        parameter: DebugParameter,
        indent: String,
        withComments: Boolean
    ): String = when (parameter.kind) {
        DebugParameterKind.STRING,
        DebugParameterKind.FILE,
        DebugParameterKind.BYTES -> "\"\""
        DebugParameterKind.CHAR -> "\"a\""
        DebugParameterKind.BOOLEAN -> "false"
        DebugParameterKind.INT,
        DebugParameterKind.LONG,
        DebugParameterKind.DOUBLE,
        DebugParameterKind.DECIMAL,
        DebugParameterKind.BIGINT -> "0"
        DebugParameterKind.ENUM -> quote(parameter.enumConstants.firstOrNull().orEmpty())
        DebugParameterKind.LIST -> renderList(parameter.element, indent, withComments)
        DebugParameterKind.MAP -> "{}"
        DebugParameterKind.OBJECT ->
            if (parameter.fields.isEmpty()) "{}" else renderObject(parameter.fields, indent, withComments)
        DebugParameterKind.CODE -> "null"
        DebugParameterKind.UNSUPPORTED -> "null"
    }

    private fun renderList(element: DebugParameter?, indent: String, withComments: Boolean): String {
        if (element == null) {
            return "[]"
        }
        if (element.kind == DebugParameterKind.OBJECT && element.fields.isNotEmpty()) {
            val childIndent = "$indent  "
            val item = renderObject(element.fields, childIndent, withComments)
            return "[\n$childIndent$item\n$indent]"
        }
        return "[]"
    }

    /** 注释一行：类型 + 文档说明；没有文档时保留类型，骨架依旧可读。 */
    private fun commentOf(parameter: DebugParameter): String {
        val type = parameter.simpleTypeName
        val description = parameter.description
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val text = if (description == null) type else "$type · $description"
        return text.take(COMMENT_MAX_LENGTH).replace("*/", "* /")
    }

    private fun quote(value: String): String = SAMPLE_GSON.toJson(value)

    /**
     * 对象字段值 → 普通 JSON 元素。
     *
     * 表单把对象字段拆成了独立输入框，提交前需要重新组装 JSON 对象；
     * 这里只做字面量校验与类型转换，协议包装仍由 [encodeForm] 完成。
     */
    fun fieldElement(parameter: DebugParameter, text: String): JsonElement = when (parameter.kind) {
        DebugParameterKind.STRING -> JsonPrimitive(text)
        DebugParameterKind.BOOLEAN -> booleanNode(text)["value"]
        DebugParameterKind.INT -> intNode(text)["value"]
        // long 在协议里是字符串，组装 JSON 时必须还原成数字
        DebugParameterKind.LONG -> JsonPrimitive(longNode(text)["value"].asLong)
        DebugParameterKind.DOUBLE -> doubleElement(text)
        DebugParameterKind.CHAR -> charNode(text)["value"]
        DebugParameterKind.DECIMAL -> JsonPrimitive(decimalNode(text)["value"].asString.toBigDecimal())
        DebugParameterKind.BIGINT -> JsonPrimitive(bigintNode(text)["value"].asString.toBigInteger())
        DebugParameterKind.ENUM -> enumNode(text, parameter)["value"]
        DebugParameterKind.FILE -> fileNode(text)["value"]
        DebugParameterKind.BYTES -> base64Node(text)["value"]
        DebugParameterKind.LIST -> parseContainer(text, parameter, array = true)
        DebugParameterKind.MAP -> parseContainer(text, parameter, array = false)
        DebugParameterKind.OBJECT -> parseContainer(text, parameter, array = false)
        DebugParameterKind.CODE -> throw CodecException(
            "参数 ${parameter.name} 是 Java 代码参数，请在 Label 模式中填写"
        )
        DebugParameterKind.UNSUPPORTED -> throw CodecException(
            "参数 ${parameter.name} 暂不支持：${parameter.unsupportedReason ?: "类型不支持"}"
        )
    }

    private fun doubleElement(text: String): JsonElement {
        val raw = doubleNode(text)["value"].asString
        if (raw == "NaN" || raw.contains("Infinity")) {
            throw CodecException("JSON 不支持 NaN/Infinity：$text")
        }
        return JsonPrimitive(raw.toDouble())
    }

    private fun parseContainer(text: String, parameter: DebugParameter, array: Boolean): JsonElement {
        val element = parseJson(text, parameter)
        val valid = if (array) element.isJsonArray else element.isJsonObject
        if (!valid) {
            val expected = if (array) "JSON 数组" else "JSON 对象"
            throw CodecException("参数 ${parameter.name} 必须是$expected")
        }
        return element
    }

    private fun encodeByPosition(values: JsonArray, parameters: List<DebugParameter>): JsonArray {
        if (values.size() != parameters.size) {
            throw CodecException("JSON 数组长度与参数数量不一致：期望 ${parameters.size}，实际 ${values.size()}")
        }
        val result = JsonArray()
        parameters.forEachIndexed { index, parameter ->
            result.add(encodeElement(values[index], parameter))
        }
        return result
    }

    private fun encodeByName(values: JsonObject, parameters: List<DebugParameter>): JsonArray {
        val result = JsonArray()
        for (parameter in parameters) {
            val value = values.get(parameter.name)
            if (value == null || value.isJsonNull) {
                if (parameter.required && parameter.kind != DebugParameterKind.STRING) {
                    throw CodecException("缺少参数 ${parameter.name}")
                }
                result.add(
                    if (parameter.kind == DebugParameterKind.STRING) stringNode("") else nullNode()
                )
                continue
            }
            result.add(encodeElement(value, parameter))
        }
        return result
    }

    private fun encodeText(text: String, parameter: DebugParameter): JsonObject =
        when (parameter.kind) {
            DebugParameterKind.CODE -> DebugCodeArguments.javaNode(text)
            DebugParameterKind.STRING -> stringNode(text)
            DebugParameterKind.BOOLEAN -> booleanNode(text)
            DebugParameterKind.INT -> intNode(text)
            DebugParameterKind.LONG -> longNode(text)
            DebugParameterKind.DOUBLE -> doubleNode(text)
            DebugParameterKind.CHAR -> charNode(text)
            DebugParameterKind.DECIMAL -> decimalNode(text)
            DebugParameterKind.BIGINT -> bigintNode(text)
            DebugParameterKind.ENUM -> enumNode(text, parameter)
            DebugParameterKind.FILE -> fileNode(text)
            DebugParameterKind.BYTES -> base64Node(text)
            DebugParameterKind.LIST -> listNode(parseJson(text, parameter))
            DebugParameterKind.MAP -> mapNode(parseJson(text, parameter))
            DebugParameterKind.OBJECT -> objectJsonNode(parseJson(text, parameter))
            DebugParameterKind.UNSUPPORTED -> throw CodecException(
                "参数 ${parameter.name} 暂不支持：${parameter.unsupportedReason ?: "类型不支持"}"
            )
        }

    private fun encodeElement(element: JsonElement, parameter: DebugParameter): JsonObject {
        if (element.isJsonNull) {
            return nullNode()
        }
        return when (parameter.kind) {
            DebugParameterKind.STRING -> stringNode(element.asString)
            DebugParameterKind.BOOLEAN -> booleanNode(element.asString)
            DebugParameterKind.INT -> intNode(element.asString)
            DebugParameterKind.LONG -> longNode(element.asString)
            DebugParameterKind.DOUBLE -> doubleNode(element.asString)
            DebugParameterKind.CHAR -> charNode(element.asString)
            DebugParameterKind.DECIMAL -> decimalNode(element.asString)
            DebugParameterKind.BIGINT -> bigintNode(element.asString)
            DebugParameterKind.ENUM -> enumNode(element.asString, parameter)
            DebugParameterKind.FILE -> fileNode(element.asString)
            DebugParameterKind.BYTES -> base64Node(element.asString)
            DebugParameterKind.LIST -> listNode(element)
            DebugParameterKind.MAP -> mapNode(element)
            DebugParameterKind.OBJECT -> objectJsonNode(element)
            DebugParameterKind.CODE -> throw CodecException(
                "参数 ${parameter.name} 是 Java 代码参数，请在 Label 模式中填写"
            )
            DebugParameterKind.UNSUPPORTED -> throw CodecException(
                "参数 ${parameter.name} 暂不支持：${parameter.unsupportedReason ?: "类型不支持"}"
            )
        }
    }

    private fun parseJson(text: String, parameter: DebugParameter?): JsonElement =
        runCatching { JsonParser.parseString(stripComments(text)) }
            .getOrElse {
                val prefix = parameter?.let { "参数 ${it.name} " } ?: ""
                throw CodecException("${prefix}不是合法 JSON：${it.message}")
            }

    /** 类型没有 Jackson 创建入口时的统一提示：引导用户改用 Java 模式。 */
    private fun jsonNotCreatable(parameter: DebugParameter): CodecException =
        CodecException(
            "参数 ${parameter.name}（${parameter.displayTypeName}）无法由 JSON 构造：" +
                "缺少无参构造方法或 @JsonCreator，请在 Label 模式中使用 Java 代码"
        )

    /**
     * 去掉 JSON 文本里的行注释与块注释。
     *
     * 骨架模板带注释，直接交给 Gson 会报错；字符串里的斜杠不处理。
     * 注释只用于编辑阅读，提交给 launcher 前一律剔除。
     */
    fun stripComments(text: String): String {
        val out = StringBuilder(text.length)
        var index = 0
        var inString = false
        var escaped = false
        while (index < text.length) {
            val c = text[index]
            if (inString) {
                out.append(c)
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                index++
                continue
            }
            when {
                c == '"' -> {
                    inString = true
                    out.append(c)
                    index++
                }
                c == '/' && index + 1 < text.length && text[index + 1] == '/' -> {
                    while (index < text.length && text[index] != '\n') {
                        index++
                    }
                }
                c == '/' && index + 1 < text.length && text[index + 1] == '*' -> {
                    index += 2
                    while (index + 1 < text.length && !(text[index] == '*' && text[index + 1] == '/')) {
                        index++
                    }
                    index = (index + 2).coerceAtMost(text.length)
                }
                else -> {
                    out.append(c)
                    index++
                }
            }
        }
        return out.toString()
    }

    private fun stringNode(value: String) = JsonObject().apply {
        addProperty("type", "string")
        addProperty("value", value)
    }

    private fun booleanNode(value: String): JsonObject {
        val normalized = value.trim().lowercase()
        if (normalized != "true" && normalized != "false") {
            throw CodecException("布尔值只能是 true/false：$value")
        }
        return JsonObject().apply {
            addProperty("type", "boolean")
            addProperty("value", normalized == "true")
        }
    }

    private fun intNode(value: String): JsonObject {
        val parsed = value.trim().toLongOrNull()
            ?: throw CodecException("不是合法整数：$value")
        return JsonObject().apply {
            addProperty("type", "int")
            addProperty("value", parsed)
        }
    }

    private fun longNode(value: String): JsonObject {
        value.trim().toLongOrNull() ?: throw CodecException("不是合法 long：$value")
        return JsonObject().apply {
            addProperty("type", "long")
            addProperty("value", value.trim())
        }
    }

    private fun doubleNode(value: String): JsonObject {
        val trimmed = value.trim()
        val special = trimmed == "NaN" || trimmed == "Infinity" || trimmed == "-Infinity"
        if (!special && trimmed.toDoubleOrNull() == null) {
            throw CodecException("不是合法浮点数：$value")
        }
        return JsonObject().apply {
            addProperty("type", "double")
            addProperty("value", trimmed)
        }
    }

    private fun charNode(value: String): JsonObject {
        if (value.length != 1) {
            throw CodecException("字符参数只接受单个字符：$value")
        }
        return JsonObject().apply {
            addProperty("type", "char")
            addProperty("value", value)
        }
    }

    private fun decimalNode(value: String): JsonObject {
        value.trim().toBigDecimalOrNull() ?: throw CodecException("不是合法小数：$value")
        return JsonObject().apply {
            addProperty("type", "decimal")
            addProperty("value", value.trim())
        }
    }

    private fun bigintNode(value: String): JsonObject {
        value.trim().toBigIntegerOrNull() ?: throw CodecException("不是合法大整数：$value")
        return JsonObject().apply {
            addProperty("type", "bigint")
            addProperty("value", value.trim())
        }
    }

    private fun enumNode(value: String, parameter: DebugParameter): JsonObject {
        val name = value.trim()
        if (parameter.enumConstants.isNotEmpty() && name !in parameter.enumConstants) {
            throw CodecException("枚举值不存在：${parameter.displayTypeName}.$name")
        }
        return JsonObject().apply {
            addProperty("type", "enum")
            addProperty("value", name)
        }
    }

    private fun fileNode(value: String) = JsonObject().apply {
        addProperty("type", "file")
        addProperty("value", value.trim())
    }

    private fun base64Node(value: String): JsonObject {
        val trimmed = value.trim()
        runCatching { Base64.getDecoder().decode(trimmed) }
            .getOrElse { throw CodecException("不是合法 Base64：$value") }
        return JsonObject().apply {
            addProperty("type", "base64")
            addProperty("value", trimmed)
        }
    }

    private fun listNode(element: JsonElement): JsonObject {
        if (!element.isJsonArray) {
            throw CodecException("列表参数必须是 JSON 数组")
        }
        return JsonObject().apply {
            addProperty("type", "list")
            add("value", element)
        }
    }

    private fun mapNode(element: JsonElement): JsonObject {
        if (!element.isJsonObject) {
            throw CodecException("Map 参数必须是 JSON 对象")
        }
        return JsonObject().apply {
            addProperty("type", "map")
            add("value", element)
        }
    }

    private fun objectJsonNode(element: JsonElement): JsonObject = JsonObject().apply {
        addProperty("type", "object")
        addProperty("json", element.toString())
    }

    private fun nullNode() = JsonObject().apply {
        addProperty("type", "null")
    }

    private val SAMPLE_GSON = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create()

    /** 骨架注释的最大长度，避免一行注释撑满编辑器。 */
    private const val COMMENT_MAX_LENGTH = 120
}
