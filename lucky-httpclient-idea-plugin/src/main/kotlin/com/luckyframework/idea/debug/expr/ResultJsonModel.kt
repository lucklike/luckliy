package com.luckyframework.idea.debug.expr

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import com.luckyframework.idea.spel.lexer.SpelElementScope

/**
 * 结果 JSON 的轻量结构模型，用于结果表达式补全。
 *
 * 模型来自「当前 `#root` 的实际 JSON 文本」，而不是方法签名的静态类型：
 * 泛型在运行时被擦除，只有实际值能给出字段名。数组元素按字段并集合并，
 * 空数组或元素无结构时退化为标量。
 */
class ResultJsonModel private constructor(private val rootNode: Node) {

    /** 结构节点；只保留补全需要的三类形状。 */
    sealed interface Node

    /** JSON 对象：字段名 → 字段值。 */
    data class ObjectNode(val fields: Map<String, Node>) : Node

    /** JSON 数组：元素合并后的结构；元素全为 null 时为 [ScalarNode] NULL。 */
    data class ArrayNode(val element: Node?) : Node

    /** 标量；数组里混合多种标量时 [kinds] 会有多个值。 */
    data class ScalarNode(val kinds: Set<ScalarKind>) : Node

    /** 深度超限或无法识别的结构。 */
    object Unknown : Node

    enum class ScalarKind { STRING, NUMBER, BOOLEAN, NULL }

    /** 补全候选中一个 JDK 方法的展示信息与返回结构。 */
    data class MethodMember(
        val name: String,
        val parameters: String,
        val returns: Node?,
        /** 返回结构无法映射为 JSON 节点时的展示类型，如 `Stream`、`void`。 */
        val displayType: String? = null
    )

    /** 根节点；`#root` 的类型提示使用。 */
    val root: Node
        get() = rootNode

    /** 解析表达式文本最终的值节点；无法静态推断时返回 null。 */
    fun resolve(expression: String, element: Node? = null): Node? =
        Resolver(expression, element).resolve()

    /** 选择/投影方括号内 `#this` 的元素节点：由外到内逐层解析接收者。 */
    fun resolveElement(scopes: List<SpelElementScope>): Node? {
        var element: Node? = null
        for (scope in scopes) {
            val base = resolve(scope.base, element) ?: return null
            element = elementOf(base) ?: return null
        }
        return element
    }

    /**
     * 表达式链的递归下降解析器。
     *
     * 只解析「取值链」：`#root`/`#this`、`.` 成员与方法、`[index]`/`['key']`、
     * `.?[...]`/`.^[...]`/`.$[...]` 选择与 `.![...]` 投影、`{k: v}` 内联 Map。
     * 其它内容（运算符、三元、类型引用）视为无法推断，返回 null。
     */
    private inner class Resolver(
        private val text: String,
        private val element: Node?
    ) {

        private var offset = 0
        private var current: Node? = null

        fun resolve(): Node? {
            skipWhitespace()
            if (offset >= text.length) {
                return null
            }
            current = primary()
            skipWhitespace()
            while (offset < text.length) {
                when {
                    text[offset] == '.' -> {
                        offset++
                        skipWhitespace()
                        val marker = text.getOrNull(offset)
                        current = if (marker != null && marker in ELEMENT_MARKERS &&
                            text.getOrNull(offset + 1) == '['
                        ) {
                            selection(marker)
                        } else {
                            member()
                        }
                    }

                    text[offset] == '[' -> current = index()
                    else -> return null
                }
                if (current == null) {
                    return null
                }
                skipWhitespace()
            }
            return current
        }

        private fun primary(): Node? {
            skipWhitespace()
            if (offset >= text.length) {
                return null
            }
            val char = text[offset]
            return when {
                char == '#' -> hashVariable()
                char == '{' -> inlineCollection()
                char == '\'' || char == '"' -> {
                    readString()
                    ScalarNode(setOf(ScalarKind.STRING))
                }

                char == '(' -> {
                    readBalanced('(', ')')
                    Unknown
                }

                char == '-' || char.isDigit() -> {
                    skipNumber()
                    ScalarNode(setOf(ScalarKind.NUMBER))
                }

                char.isJavaIdentifierStart() -> {
                    val word = readWord()
                    when (word) {
                        "true", "false" -> ScalarNode(setOf(ScalarKind.BOOLEAN))
                        "null" -> ScalarNode(setOf(ScalarKind.NULL))
                        // SpEL 允许省略 `#root`：裸标识符按当前上下文（元素或根）的成员解析
                        else -> {
                            if (text.getOrNull(offset) == '(') {
                                readBalanced('(', ')')
                            }
                            memberNode(element ?: rootNode, word)
                        }
                    }
                }

                else -> {
                    offset++
                    null
                }
            }
        }

        private fun hashVariable(): Node? {
            if (matches("#root")) {
                offset += "#root".length
                return rootNode
            }
            if (matches("#this")) {
                offset += "#this".length
                return element ?: Unknown
            }
            // 其它 `#变量`：类型未知
            offset++
            while (offset < text.length && isWordPart(text[offset])) {
                offset++
            }
            return Unknown
        }

        private fun matches(name: String): Boolean =
            text.startsWith(name, offset) && !isWordPart(text.getOrNull(offset + name.length))

        private fun member(): Node? {
            val start = offset
            while (offset < text.length && isWordPart(text[offset])) {
                offset++
            }
            if (offset == start) {
                return null
            }
            val name = text.substring(start, offset)
            // 方法调用：参数不参与静态推断
            if (text.getOrNull(offset) == '(') {
                readBalanced('(', ')')
            }
            return memberNode(current, name)
        }

        private fun index(): Node? {
            val inner = readBalanced('[', ']') ?: return null
            val key = inner.trim()
            if (key.isEmpty()) {
                return null
            }
            if (key.toIntOrNull() != null) {
                return (current as? ArrayNode)?.element
            }
            val name = unquote(key) ?: return null
            return (current as? ObjectNode)?.fields?.get(name)
        }

        private fun selection(marker: Char): Node? {
            // offset 指向标记字符，`[` 紧邻其后
            if (text.getOrNull(offset) != marker || text.getOrNull(offset + 1) != '[') {
                return null
            }
            offset++
            val inner = readBalanced('[', ']') ?: return null
            val array = current ?: return null
            val elementNode = elementOf(array) ?: Unknown
            if (marker == '!') {
                return ArrayNode(Resolver(inner, elementNode).resolve())
            }
            // `?`/`^`/`$` 过滤只保留元素，结构不变
            return array
        }

        private fun inlineCollection(): Node? {
            val inner = readBalanced('{', '}') ?: return null
            if (topLevelIndexOf(inner, ':') >= 0) {
                val fields = LinkedHashMap<String, Node>()
                for (entry in splitTopLevel(inner, ',')) {
                    val separator = topLevelIndexOf(entry, ':')
                    if (separator < 0) {
                        continue
                    }
                    val key = unquote(entry.substring(0, separator).trim()) ?: continue
                    val value = Resolver(entry.substring(separator + 1), element).resolve()
                    fields[key] = value ?: Unknown
                }
                return ObjectNode(fields)
            }
            val items = splitTopLevel(inner, ',').mapNotNull { Resolver(it, element).resolve() }
            return ArrayNode(merge(items))
        }

        private fun skipWhitespace() {
            while (offset < text.length && text[offset].isWhitespace()) {
                offset++
            }
        }

        private fun readWord(): String {
            val start = offset
            while (offset < text.length && (text[offset].isJavaIdentifierPart() || text[offset] == '$')) {
                offset++
            }
            return text.substring(start, offset)
        }

        private fun skipNumber() {
            while (offset < text.length) {
                val char = text[offset]
                if (char.isDigit() || char == '.' || char == 'e' || char == 'E' ||
                    char == '+' || char == '-' || char == 'x' || char == 'X'
                ) {
                    offset++
                } else {
                    break
                }
            }
        }

        private fun readString() {
            val quote = text[offset]
            offset++
            while (offset < text.length) {
                val char = text[offset]
                if (char == '\\') {
                    offset += 2
                    continue
                }
                offset++
                if (char == quote) {
                    return
                }
            }
        }

        /** 从当前 [open] 读到配对的 [close]，返回内部文本并移动到 [close] 之后。 */
        private fun readBalanced(open: Char, close: Char): String? {
            if (text.getOrNull(offset) != open) {
                return null
            }
            val start = offset + 1
            var depth = 1
            var quote: Char? = null
            var index = start
            while (index < text.length) {
                val char = text[index]
                if (quote != null) {
                    when {
                        char == '\\' -> {
                            index += 2
                            continue
                        }

                        char == quote -> quote = null
                    }
                    index++
                    continue
                }
                when (char) {
                    '\'', '"' -> quote = char
                    open -> depth++
                    close -> {
                        depth--
                        if (depth == 0) {
                            offset = index + 1
                            return text.substring(start, index)
                        }
                    }
                }
                index++
            }
            return null
        }
    }

    companion object {

        private const val MAX_DEPTH = 8
        private const val MAX_FIELDS = 200
        private val ELEMENT_MARKERS = setOf('?', '!', '^', '$')
        private val EMPTY_METHODS = emptyList<MethodMember>()

        private val STRING_NODE = ScalarNode(setOf(ScalarKind.STRING))
        private val NUMBER_NODE = ScalarNode(setOf(ScalarKind.NUMBER))
        private val BOOLEAN_NODE = ScalarNode(setOf(ScalarKind.BOOLEAN))

        /** 节点支持的方法候选；对象是 Map，数组是 List，标量按运行时类型。 */
        fun methodsOf(node: Node?): List<MethodMember> = when (node) {
            is ObjectNode -> objectMethods(node)
            is ArrayNode -> arrayMethods(node)
            is ScalarNode -> node.kinds
                .flatMap { scalarMethods(it) }
                .distinctBy { it.name to it.parameters }

            else -> EMPTY_METHODS
        }

        /**
         * 成员访问（字段或方法调用）的结果节点；字段优先于同名方法。
         *
         * 只覆盖结果处理中常用的方法，无法推断时返回 null。
         */
        private fun memberNode(target: Node?, name: String): Node? {
            val node = target ?: return null
            if (node is ObjectNode) {
                node.fields[name]?.let { return it }
            }
            return methodsOf(node).firstOrNull { it.name == name }?.returns
        }

        /** 选择/投影的接收者元素：数组取元素，对象按 Map 取值合并。 */
        private fun elementOf(node: Node): Node? = when (node) {
            is ArrayNode -> node.element
            is ObjectNode -> if (node.fields.isEmpty()) null else merge(node.fields.values.toList())
            else -> null
        }

        /** 解析结果 JSON；不是合法 JSON 时返回 null（调用方据此关闭补全模型）。 */
        fun parse(body: String): ResultJsonModel? {
            val element = runCatching { JsonParser.parseString(body) }.getOrNull() ?: return null
            return ResultJsonModel(nodeOf(element, 0))
        }

        /**
         * 方法签名的静态回退模型：运行时 JSON 解析失败、或实际值为空（如空数组）时，
         * 用参数收集器给出的字段树补充结构。
         */
        fun fromParameter(parameter: DebugParameter?): ResultJsonModel? {
            val node = parameter?.let { nodeOfParameter(it, 0) } ?: return null
            if (node == Unknown) {
                return null
            }
            return ResultJsonModel(node)
        }

        private fun nodeOfParameter(parameter: DebugParameter, depth: Int): Node {
            if (depth > MAX_DEPTH) {
                return Unknown
            }
            return when (parameter.kind) {
                DebugParameterKind.OBJECT -> if (parameter.fields.isEmpty()) {
                    Unknown
                } else {
                    ObjectNode(
                        parameter.fields.take(MAX_FIELDS).associate {
                            it.name to nodeOfParameter(it, depth + 1)
                        }
                    )
                }

                DebugParameterKind.LIST ->
                    ArrayNode(parameter.element?.let { nodeOfParameter(it, depth + 1) })

                DebugParameterKind.STRING, DebugParameterKind.CHAR, DebugParameterKind.ENUM ->
                    ScalarNode(setOf(ScalarKind.STRING))

                DebugParameterKind.BOOLEAN -> ScalarNode(setOf(ScalarKind.BOOLEAN))

                DebugParameterKind.INT, DebugParameterKind.LONG, DebugParameterKind.DOUBLE,
                DebugParameterKind.DECIMAL, DebugParameterKind.BIGINT ->
                    ScalarNode(setOf(ScalarKind.NUMBER))

                else -> Unknown
            }
        }

        private fun nodeOf(element: JsonElement, depth: Int): Node {
            if (depth > MAX_DEPTH) {
                return Unknown
            }
            return when {
                element.isJsonObject -> {
                    val fields = LinkedHashMap<String, Node>()
                    for ((key, value) in element.asJsonObject.entrySet()) {
                        if (fields.size >= MAX_FIELDS) {
                            break
                        }
                        fields[key] = nodeOf(value, depth + 1)
                    }
                    ObjectNode(fields)
                }

                element.isJsonArray ->
                    ArrayNode(merge(element.asJsonArray.map { nodeOf(it, depth + 1) }))

                element.isJsonPrimitive -> ScalarNode(setOf(kindOf(element.asJsonPrimitive)))
                else -> ScalarNode(setOf(ScalarKind.NULL))
            }
        }

        private fun kindOf(primitive: JsonPrimitive): ScalarKind = when {
            primitive.isString -> ScalarKind.STRING
            primitive.isBoolean -> ScalarKind.BOOLEAN
            else -> ScalarKind.NUMBER
        }

        /** 数组合并：对象取字段并集，数组递归合并，标量取类型并集。 */
        private fun merge(nodes: List<Node>): Node {
            if (nodes.isEmpty()) {
                return ScalarNode(setOf(ScalarKind.NULL))
            }
            if (nodes.size == 1) {
                return nodes[0]
            }
            val concrete = nodes.filter { it != Unknown }
            if (concrete.isEmpty()) {
                return Unknown
            }
            if (concrete.size == 1) {
                return concrete[0]
            }
            val objects = concrete.filterIsInstance<ObjectNode>()
            if (objects.size == concrete.size) {
                return ObjectNode(mergeFields(objects))
            }
            val arrays = concrete.filterIsInstance<ArrayNode>()
            if (arrays.size == concrete.size) {
                return ArrayNode(merge(arrays.mapNotNull { it.element }))
            }
            val scalars = concrete.filterIsInstance<ScalarNode>()
            if (scalars.size == concrete.size) {
                return ScalarNode(scalars.flatMap { it.kinds }.toSet())
            }
            // 混合结构（如 `[1, {...}]`）：取对象形状，够补全常用字段即可
            return concrete.firstOrNull { it is ObjectNode } ?: concrete.first()
        }

        private fun mergeFields(objects: List<ObjectNode>): Map<String, Node> {
            val keys = LinkedHashSet<String>()
            objects.forEach { keys.addAll(it.fields.keys) }
            val fields = LinkedHashMap<String, Node>()
            for (key in keys) {
                if (fields.size >= MAX_FIELDS) {
                    break
                }
                fields[key] = merge(objects.mapNotNull { it.fields[key] })
            }
            return fields
        }

        private fun objectMethods(node: ObjectNode): List<MethodMember> {
            val valuesNode = if (node.fields.isEmpty()) null else merge(node.fields.values.toList())
            return listOf(
                MethodMember("size", "", NUMBER_NODE),
                MethodMember("isEmpty", "", BOOLEAN_NODE),
                MethodMember("get", "Object key", valuesNode),
                MethodMember("containsKey", "Object key", BOOLEAN_NODE),
                MethodMember("keySet", "", ArrayNode(STRING_NODE)),
                MethodMember("values", "", ArrayNode(valuesNode)),
                MethodMember("entrySet", "", null),
                MethodMember("toString", "", STRING_NODE),
                MethodMember("hashCode", "", NUMBER_NODE)
            )
        }

        /**
         * 数组在求值时是 Gson 解析出的 ArrayList，因此除 List 操作外，
         * Collection 的 stream/forEach/iterator 等方法也能直接调用；
         * 它们的返回值无法映射回 JSON 结构，只用于补全方法名与展示类型。
         */
        private fun arrayMethods(node: ArrayNode): List<MethodMember> = listOf(
            MethodMember("size", "", NUMBER_NODE),
            MethodMember("isEmpty", "", BOOLEAN_NODE),
            MethodMember("get", "int index", node.element),
            MethodMember("contains", "Object element", BOOLEAN_NODE),
            MethodMember("containsAll", "Collection coll", BOOLEAN_NODE),
            MethodMember("indexOf", "Object element", NUMBER_NODE),
            MethodMember("lastIndexOf", "Object element", NUMBER_NODE),
            MethodMember("subList", "int fromIndex, int toIndex", node),
            MethodMember("stream", "", null, "Stream"),
            MethodMember("parallelStream", "", null, "Stream"),
            MethodMember("forEach", "Consumer action", null, "void"),
            MethodMember("iterator", "", null, "Iterator"),
            MethodMember("toString", "", STRING_NODE),
            MethodMember("hashCode", "", NUMBER_NODE)
        )

        private fun scalarMethods(kind: ScalarKind): List<MethodMember> = when (kind) {
            ScalarKind.STRING -> listOf(
                MethodMember("length", "", NUMBER_NODE),
                MethodMember("isEmpty", "", BOOLEAN_NODE),
                MethodMember("isBlank", "", BOOLEAN_NODE),
                MethodMember("trim", "", STRING_NODE),
                MethodMember("strip", "", STRING_NODE),
                MethodMember("toUpperCase", "", STRING_NODE),
                MethodMember("toLowerCase", "", STRING_NODE),
                MethodMember("substring", "int beginIndex", STRING_NODE),
                MethodMember("substring", "int beginIndex, int endIndex", STRING_NODE),
                MethodMember("contains", "CharSequence s", BOOLEAN_NODE),
                MethodMember("startsWith", "String prefix", BOOLEAN_NODE),
                MethodMember("endsWith", "String suffix", BOOLEAN_NODE),
                MethodMember("indexOf", "String str", NUMBER_NODE),
                MethodMember("lastIndexOf", "String str", NUMBER_NODE),
                MethodMember("replace", "CharSequence target, CharSequence replacement", STRING_NODE),
                MethodMember("matches", "String regex", BOOLEAN_NODE),
                MethodMember("split", "String regex", ArrayNode(STRING_NODE)),
                MethodMember("charAt", "int index", STRING_NODE),
                MethodMember("concat", "String str", STRING_NODE),
                MethodMember("repeat", "int count", STRING_NODE),
                MethodMember("equalsIgnoreCase", "String anotherString", BOOLEAN_NODE),
                MethodMember("toString", "", STRING_NODE),
                MethodMember("hashCode", "", NUMBER_NODE)
            )

            ScalarKind.NUMBER -> listOf(
                MethodMember("intValue", "", NUMBER_NODE),
                MethodMember("longValue", "", NUMBER_NODE),
                MethodMember("doubleValue", "", NUMBER_NODE),
                MethodMember("floatValue", "", NUMBER_NODE),
                MethodMember("shortValue", "", NUMBER_NODE),
                MethodMember("byteValue", "", NUMBER_NODE),
                MethodMember("abs", "", NUMBER_NODE),
                MethodMember("toString", "", STRING_NODE),
                MethodMember("hashCode", "", NUMBER_NODE)
            )

            ScalarKind.BOOLEAN -> listOf(
                MethodMember("booleanValue", "", BOOLEAN_NODE),
                MethodMember("toString", "", STRING_NODE),
                MethodMember("hashCode", "", NUMBER_NODE)
            )

            ScalarKind.NULL -> listOf(
                MethodMember("toString", "", STRING_NODE),
                MethodMember("hashCode", "", NUMBER_NODE)
            )
        }

        /** 顶层分隔符拆分（忽略字符串与括号内部）。 */
        private fun splitTopLevel(text: String, separator: Char): List<String> {
            val parts = ArrayList<String>()
            var depth = 0
            var quote: Char? = null
            var start = 0
            var index = 0
            while (index < text.length) {
                val char = text[index]
                if (quote != null) {
                    when {
                        char == '\\' -> {
                            index += 2
                            continue
                        }

                        char == quote -> quote = null
                    }
                    index++
                    continue
                }
                when (char) {
                    '\'', '"' -> quote = char
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> if (depth > 0) depth--
                    else -> if (char == separator && depth == 0) {
                        parts += text.substring(start, index)
                        start = index + 1
                    }
                }
                index++
            }
            parts += text.substring(start)
            return parts
        }

        /** 顶层分隔符位置；`?:` 的冒号不算（内联 Map 的值可能是三元）。 */
        private fun topLevelIndexOf(text: String, separator: Char): Int {
            var depth = 0
            var quote: Char? = null
            var index = 0
            while (index < text.length) {
                val char = text[index]
                if (quote != null) {
                    when {
                        char == '\\' -> {
                            index += 2
                            continue
                        }

                        char == quote -> quote = null
                    }
                    index++
                    continue
                }
                when (char) {
                    '\'', '"' -> quote = char
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> if (depth > 0) depth--
                    else -> if (char == separator && depth == 0 &&
                        !(separator == ':' &&
                            (text.getOrNull(index - 1) == '?' || text.getOrNull(index + 1) == ':'))
                    ) {
                        return index
                    }
                }
                index++
            }
            return -1
        }

        private fun unquote(text: String): String? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) {
                return null
            }
            if (trimmed.length >= 2 && (trimmed.first() == '\'' || trimmed.first() == '"') &&
                trimmed.last() == trimmed.first()
            ) {
                return trimmed.substring(1, trimmed.length - 1)
            }
            return trimmed
        }

        private fun isWordPart(char: Char?): Boolean =
            char != null && (char.isJavaIdentifierPart() || char == '$')
    }
}
