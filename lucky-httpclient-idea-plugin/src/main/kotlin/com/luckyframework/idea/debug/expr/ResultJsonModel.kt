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

    /** 结构节点；只保留补全需要的形状。 */
    sealed interface Node

    /** JSON 对象：字段名 → 字段值。 */
    data class ObjectNode(val fields: Map<String, Node>) : Node

    /**
     * JSON 对象的 Map 条目（选择/投影中的 `#this`）。
     *
     * Gson 解析出的 JSON 对象运行期是 Map：`.?[]`/`.![]` 的当前元素是
     * `Map.Entry`，`key` 恒为 String，`value` 是各字段值的合并结构。
     */
    data class EntryNode(
        val key: Node = ScalarNode(setOf(ScalarKind.STRING)),
        val value: Node = Unknown
    ) : Node

    /**
     * 键值结构已知、但具体键名未知的 Map（`groupBy`/`countBy` 的返回）。
     *
     * 与 [ObjectNode] 的区别只在于没有具体字段：运行期同样是 Map，
     * 选择/投影的 `#this` 同样是 `Map.Entry`。`groupBy` 单字段的值是
     * 原数组元素列表，多字段则逐层嵌套 Map。
     */
    data class MapNode(
        val key: Node = ScalarNode(setOf(ScalarKind.STRING)),
        val value: Node = Unknown
    ) : Node

    /**
     * 表达式里的字符串字面量，保留原始内容。
     *
     * 运行期仍是 `String`；保留内容只是为了让 `fromJson()`、`jsonPath()`
     * 这类按字面量参数决定返回值的方法能推导出具体结构。
     * JSON 结果里的字符串字段内容未知，仍用 [ScalarNode]。
     */
    data class StringLiteralNode(val value: String) : Node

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

    /**
     * 选择/投影方括号内 `#this` 的元素节点：由外到内逐层解析接收者。
     *
     * 数组取元素，JSON 对象与结构已知的 Map 取 `Map.Entry`，与 Spring 的
     * MapSelection/MapProjection 保持一致。
     */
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
                char == '\'' || char == '"' -> StringLiteralNode(readString())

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
                            val arguments = if (text.getOrNull(offset) == '(') {
                                readBalanced('(', ')')
                            } else {
                                null
                            }
                            methodNode(element ?: rootNode, word, arguments) { argument ->
                                Resolver(argument, element).resolve()
                            }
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
            // 方法调用：字面量参数参与返回结构推导
            val arguments = if (text.getOrNull(offset) == '(') {
                readBalanced('(', ')')
            } else {
                null
            }
            return methodNode(current, name, arguments) { argument ->
                Resolver(argument, element).resolve()
            }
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
            return when (val node = current) {
                is ObjectNode -> node.fields[name]
                is MapNode -> node.value
                else -> null
            }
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

        /** 读取字符串字面量并返回内容；转义字符取原字符，足够解析 JSON 与路径参数。 */
        private fun readString(): String {
            val quote = text[offset]
            offset++
            val content = StringBuilder()
            while (offset < text.length) {
                val char = text[offset]
                if (char == '\\' && offset + 1 < text.length) {
                    content.append(text[offset + 1])
                    offset += 2
                    continue
                }
                offset++
                if (char == quote) {
                    return content.toString()
                }
                content.append(char)
            }
            return content.toString()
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

        /**
         * 数组补全结构最多合并的元素数量。
         *
         * 补全只需要知道元素形状；大结果数组动辄数万项，全量合并会产生
         * 数万次节点分配与字段归并，是表达式结果上屏时的主要 EDT 开销之一。
         */
        private const val MAX_ARRAY_ELEMENTS = 100
        private val ELEMENT_MARKERS = setOf('?', '!', '^', '$')
        private val EMPTY_METHODS = emptyList<MethodMember>()

        private val STRING_NODE = ScalarNode(setOf(ScalarKind.STRING))
        private val NUMBER_NODE = ScalarNode(setOf(ScalarKind.NUMBER))
        private val BOOLEAN_NODE = ScalarNode(setOf(ScalarKind.BOOLEAN))
        private val NULL_NODE = ScalarNode(setOf(ScalarKind.NULL))

        /** 节点支持的方法候选；对象/抽象 Map 是 Map，条目是 Map.Entry，数组是 List，标量按运行时类型。 */
        fun methodsOf(node: Node?): List<MethodMember> = when (node) {
            is ObjectNode -> objectMethods(node)
            is MapNode -> mapNodeMethods(node)
            is EntryNode -> entryMethods(node)
            is ArrayNode -> arrayMethods(node)
            is StringLiteralNode -> scalarMethods(ScalarKind.STRING)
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
            // `Map.Entry` 的 `key`/`value` 按 JavaBean 属性直接取值的结构
            if (node is EntryNode) {
                when (name) {
                    "key" -> return node.key
                    "value" -> return node.value
                }
            }
            return methodsOf(node).firstOrNull { it.name == name }?.returns
        }

        /**
         * 方法调用的返回结构。
         *
         * 开箱方法按「接收者结构 + 实参」推导，而不是一律返回 Object：
         * - `groupBy` 的层级由字段参数个数决定，`countBy` 为 `Map<String, Number>`；
         * - `jsonPath(path)` 按路径在接收者结构上导航；
         * - `fromJson()` 解析字符串字面量；
         * - `get('field')`/`getOrDefault('field', default)` 取具体字段或默认值；
         * - `union(other)` 合并两个集合的元素结构。
         * 其余方法沿用 [memberNode]。
         */
        private fun methodNode(
            target: Node?,
            name: String,
            arguments: String?,
            resolveArgument: (String) -> Node?
        ): Node? {
            val node = target ?: return null
            if (node is ArrayNode && name == "groupBy") {
                val fields = arguments
                    ?.let { splitTopLevel(it, ',').count { argument -> argument.isNotBlank() } }
                    ?: 0
                if (fields > 0) {
                    var grouped: Node = ArrayNode(node.element)
                    repeat(fields) {
                        grouped = MapNode(STRING_NODE, grouped)
                    }
                    return grouped
                }
            }
            if (node is ArrayNode && name == "countBy") {
                return MapNode(STRING_NODE, NUMBER_NODE)
            }
            val args = arguments?.let { splitTopLevel(it, ',') } ?: emptyList()
            val literal = args.firstOrNull()?.let(::stringLiteralValue)
            when (name) {
                "jsonPath" -> return literal?.let { jsonPathNode(node, it) } ?: Unknown

                "fromJson" -> return if (node is StringLiteralNode) {
                    parseJsonNode(node.value) ?: Unknown
                } else {
                    Unknown
                }

                "get", "getOrDefault" -> {
                    val fallback = if (name == "getOrDefault") {
                        args.getOrNull(1)?.let(resolveArgument)
                    } else {
                        null
                    }
                    if (node is ObjectNode) {
                        if (literal != null) {
                            return node.fields[literal] ?: fallback ?: NULL_NODE
                        }
                        return merge(node.fields.values.toList() + listOfNotNull(fallback))
                    }
                    if (node is MapNode && name == "getOrDefault") {
                        return fallback?.let { merge(listOf(node.value, it)) } ?: node.value
                    }
                }

                "union" -> if (node is ArrayNode) {
                    val other = args.firstOrNull()?.let(resolveArgument)
                    return if (other is ArrayNode) {
                        ArrayNode(merge(listOfNotNull(node.element, other.element)))
                    } else {
                        node
                    }
                }
            }
            return memberNode(target, name)
        }

        /** 选择/投影的接收者元素：数组取元素，Map（对象或抽象 Map）取 `Map.Entry`。 */
        private fun elementOf(node: Node): Node? = when (node) {
            is ArrayNode -> node.element
            is ObjectNode -> mapEntryOf(node)
            is MapNode -> EntryNode(node.key, node.value)
            else -> null
        }

        /** Map 条目：键恒为 String，值取所有字段的合并结构（空 Map 时为未知）。 */
        private fun mapEntryOf(map: ObjectNode): EntryNode =
            EntryNode(
                ScalarNode(setOf(ScalarKind.STRING)),
                if (map.fields.isEmpty()) Unknown else merge(map.fields.values.toList())
            )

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

                element.isJsonArray -> {
                    val array = element.asJsonArray
                    val sampled = ArrayList<Node>(minOf(array.size(), MAX_ARRAY_ELEMENTS))
                    var index = 0
                    while (index < array.size() && index < MAX_ARRAY_ELEMENTS) {
                        sampled += nodeOf(array[index], depth + 1)
                        index++
                    }
                    ArrayNode(merge(sampled))
                }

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
            val entries = concrete.filterIsInstance<EntryNode>()
            if (entries.size == concrete.size) {
                return EntryNode(
                    merge(entries.map { it.key }),
                    merge(entries.map { it.value })
                )
            }
            val maps = concrete.filterIsInstance<MapNode>()
            if (maps.size == concrete.size) {
                return MapNode(
                    merge(maps.map { it.key }),
                    merge(maps.map { it.value })
                )
            }
            // 字符串字面量只是内容已知的 String，与普通字符串标量一起合并
            val scalars = concrete.map { value ->
                when (value) {
                    is ScalarNode -> value
                    is StringLiteralNode -> STRING_NODE
                    else -> null
                }
            }
            if (scalars.all { it != null }) {
                return ScalarNode(scalars.filterNotNull().flatMap { it.kinds }.toSet())
            }
            // 混合结构（如 `[1, {...}]`）：取对象形状，够补全常用字段即可
            return concrete.firstOrNull { it is ObjectNode } ?: concrete.first()
        }

        /** 整个实参是字符串字面量时返回其内容；字段、变量、表达式返回 null。 */
        private fun stringLiteralValue(argument: String): String? {
            val trimmed = argument.trim()
            if (trimmed.length < 2) {
                return null
            }
            val quote = trimmed.first()
            if ((quote != '\'' && quote != '"') || trimmed.last() != quote) {
                return null
            }
            val body = trimmed.substring(1, trimmed.length - 1)
            val content = StringBuilder(body.length)
            var index = 0
            while (index < body.length) {
                val char = body[index]
                if (char == '\\' && index + 1 < body.length) {
                    content.append(body[index + 1])
                    index += 2
                    continue
                }
                if (char == quote) {
                    return null
                }
                content.append(char)
                index++
            }
            return content.toString()
        }

        /** 字符串字面量按 JSON 解析后的结构；非法 JSON 返回 null。 */
        private fun parseJsonNode(text: String): Node? =
            runCatching { JsonParser.parseString(text) }
                .getOrNull()
                ?.let { nodeOf(it, 0) }

        /** 路径分词与运行期 `jsonPath()` 一致：`$` 前缀、`.name`、`['name']`、`[0]`。 */
        private fun jsonPathTokens(path: String): List<Any>? {
            val text = path.trim()
            val tokens = ArrayList<Any>()
            var index = if (text.startsWith("$")) 1 else 0
            while (index < text.length) {
                when (text[index]) {
                    '.' -> index++
                    '[' -> {
                        val end = text.indexOf(']', index)
                        if (end < 0) {
                            return null
                        }
                        val raw = text.substring(index + 1, end).trim().trim('\'', '"')
                        tokens += raw.toIntOrNull() ?: raw
                        index = end + 1
                    }

                    else -> {
                        val start = index
                        while (index < text.length && text[index] != '.' && text[index] != '[') {
                            index++
                        }
                        tokens += text.substring(start, index)
                    }
                }
            }
            return tokens
        }

        /**
         * 在已知结构上按路径导航。
         *
         * 路径缺失（对象没有该字段、下标越界、类型不匹配）运行期返回 null，
         * 这里给出 NULL 节点；接收者或路径无法静态确定时才返回 [Unknown]。
         */
        private fun jsonPathNode(target: Node, path: String): Node {
            val tokens = jsonPathTokens(path) ?: return Unknown
            var current: Node = when (target) {
                // 字符串先按 JSON 解析，与运行期一致
                is StringLiteralNode -> parseJsonNode(target.value) ?: return Unknown
                // 普通字符串字段内容未知，可能是任意 JSON；其它标量只能取到自身
                is ScalarNode -> if (ScalarKind.STRING in target.kinds) return Unknown else target
                else -> target
            }
            for (token in tokens) {
                val node = current
                current = if (token is Int) {
                    when (node) {
                        is ArrayNode -> node.element ?: NULL_NODE
                        is ObjectNode, is MapNode, is EntryNode,
                        is ScalarNode, is StringLiteralNode -> NULL_NODE

                        else -> return Unknown
                    }
                } else {
                    when (node) {
                        is ObjectNode -> node.fields[token as String] ?: NULL_NODE
                        is MapNode -> node.value
                        is ArrayNode, is EntryNode,
                        is ScalarNode, is StringLiteralNode -> NULL_NODE

                        else -> return Unknown
                    }
                }
            }
            return current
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
            return mapMethods(STRING_NODE, valuesNode)
        }

        /** 结构已知的 Map：键值类型直接决定 `get`/`values`/`entrySet` 的返回结构。 */
        private fun mapNodeMethods(node: MapNode): List<MethodMember> =
            mapMethods(node.key, node.value)

        /** Map 的成员：具体 JSON 对象与 `groupBy`/`countBy` 的抽象 Map 共用。 */
        private fun mapMethods(key: Node, value: Node?): List<MethodMember> {
            val entry = EntryNode(key, value ?: Unknown)
            return listOf(
                MethodMember("size", "", NUMBER_NODE),
                MethodMember("isEmpty", "", BOOLEAN_NODE),
                MethodMember("get", "Object key", value),
                MethodMember("containsKey", "Object key", BOOLEAN_NODE),
                MethodMember("containsValue", "Object value", BOOLEAN_NODE),
                MethodMember("keySet", "", ArrayNode(key)),
                MethodMember("values", "", ArrayNode(value)),
                MethodMember("entrySet", "", ArrayNode(entry)),
                MethodMember("getOrDefault", "Object key, Object defaultValue", value),
                MethodMember("toJson", "", STRING_NODE),
                MethodMember("toJsonPretty", "", STRING_NODE),
                MethodMember("jsonPath", "String path", Unknown),
                MethodMember("md5", "", STRING_NODE),
                MethodMember("sha256", "", STRING_NODE),
                MethodMember("toString", "", STRING_NODE),
                MethodMember("hashCode", "", NUMBER_NODE)
            )
        }

        /**
         * `Map.Entry` 的方法：与 SpEL 的属性访问保持一致。
         *
         * `key`/`value` 由 [memberNode] 按属性解析，这里补充显式的
         * `getKey()`/`getValue()` 写法；不能出现 Map 的 `size()`/`get()`，
         * 它们在 Entry 上运行期不可用。
         */
        private fun entryMethods(node: EntryNode): List<MethodMember> = listOf(
            MethodMember("getKey", "", node.key),
            MethodMember("getValue", "", node.value),
            MethodMember("toString", "", STRING_NODE),
            MethodMember("hashCode", "", NUMBER_NODE)
        )

        /**
         * 数组在求值时是 Gson 解析出的 ArrayList，除 List 操作外还提供
         * Result 表达式专属的开箱方法（见 [com.luckyframework.idea.spel.evaluator.SpringEvaluatorEngine]）。
         *
         * `stream()`/`forEach()` 依赖 lambda 或匿名内部类，SpEL 无法书写，
         * 不再展示；聚合、排序、去重、分组等直接以集合方法提供。
         */
        private fun arrayMethods(node: ArrayNode): List<MethodMember> = buildList {
            add(MethodMember("size", "", NUMBER_NODE))
            add(MethodMember("isEmpty", "", BOOLEAN_NODE))
            add(MethodMember("get", "int index", node.element))
            add(MethodMember("contains", "Object element", BOOLEAN_NODE))
            add(MethodMember("containsAll", "Collection coll", BOOLEAN_NODE))
            add(MethodMember("indexOf", "Object element", NUMBER_NODE))
            add(MethodMember("lastIndexOf", "Object element", NUMBER_NODE))
            add(MethodMember("subList", "int fromIndex, int toIndex", node))
            add(MethodMember("count", "", NUMBER_NODE))
            add(MethodMember("distinct", "", node))
            add(MethodMember("distinct", "String... fields", node))
            add(MethodMember("order", "", node))
            add(MethodMember("order", "String... fields", node))
            add(MethodMember("orderDesc", "", node))
            add(MethodMember("orderDesc", "String... fields", node))
            add(MethodMember("orderBy", "String... fields", node))
            add(MethodMember("orderByDesc", "String... fields", node))
            add(MethodMember("distinctBy", "String... fields", node))
            add(MethodMember("groupBy", "String... fields", MapNode(STRING_NODE, ArrayNode(node.element))))
            add(MethodMember("first", "", node.element))
            add(MethodMember("last", "", node.element))
            add(MethodMember("reverse", "", node))
            add(MethodMember("limit", "int count", node))
            add(MethodMember("skip", "int count", node))
            add(MethodMember("join", "String separator", STRING_NODE))
            add(MethodMember("takeLast", "int count", node))
            add(MethodMember("dropLast", "int count", node))
            add(MethodMember("elementAt", "int index", node.element))
            add(MethodMember("chunk", "int size", ArrayNode(ArrayNode(node.element))))
            add(MethodMember("sumBy", "String field", NUMBER_NODE))
            add(MethodMember("averageBy", "String field", NUMBER_NODE))
            add(MethodMember("maxBy", "String field", node.element))
            add(MethodMember("minBy", "String field", node.element))
            add(MethodMember("countBy", "String field", MapNode(STRING_NODE, NUMBER_NODE)))
            add(MethodMember("union", "Collection other", node))
            add(MethodMember("intersect", "Collection other", node))
            add(MethodMember("difference", "Collection other", node))
            add(MethodMember("jsonPath", "String path", Unknown))
            add(MethodMember("toJsonPretty", "", STRING_NODE))
            add(MethodMember("flatten", "", (node.element as? ArrayNode)?.let { ArrayNode(it.element) } ?: node))
            add(MethodMember("toJson", "", STRING_NODE))
            if (isNumeric(node.element)) {
                add(MethodMember("sum", "", NUMBER_NODE))
                add(MethodMember("average", "", NUMBER_NODE))
                add(MethodMember("max", "", node.element))
                add(MethodMember("min", "", node.element))
            }
            add(MethodMember("toString", "", STRING_NODE))
            add(MethodMember("hashCode", "", NUMBER_NODE))
        }

        /** 数值元素的判定：只对纯数字标量数组提供聚合补全。 */
        private fun isNumeric(node: Node?): Boolean =
            node is ScalarNode && node.kinds.size == 1 && ScalarKind.NUMBER in node.kinds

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
                MethodMember("replaceAll", "String regex, String replacement", STRING_NODE),
                MethodMember("replaceFirst", "String regex, String replacement", STRING_NODE),
                MethodMember("matches", "String regex", BOOLEAN_NODE),
                MethodMember("split", "String regex", ArrayNode(STRING_NODE)),
                MethodMember("charAt", "int index", STRING_NODE),
                MethodMember("concat", "String str", STRING_NODE),
                MethodMember("repeat", "int count", STRING_NODE),
                MethodMember("equalsIgnoreCase", "String anotherString", BOOLEAN_NODE),
                // 截取、补齐、大小写与子串
                MethodMember("take", "int count", STRING_NODE),
                MethodMember("takeLast", "int count", STRING_NODE),
                MethodMember("drop", "int count", STRING_NODE),
                MethodMember("dropLast", "int count", STRING_NODE),
                MethodMember("padStart", "int length, String pad", STRING_NODE),
                MethodMember("padEnd", "int length, String pad", STRING_NODE),
                MethodMember("removePrefix", "String prefix", STRING_NODE),
                MethodMember("removeSuffix", "String suffix", STRING_NODE),
                MethodMember("capitalize", "", STRING_NODE),
                MethodMember("uncapitalize", "", STRING_NODE),
                MethodMember("normalizeSpace", "", STRING_NODE),
                MethodMember("toCamel", "", STRING_NODE),
                MethodMember("toSnake", "", STRING_NODE),
                MethodMember("toKebab", "", STRING_NODE),
                MethodMember("containsIgnoreCase", "String text", BOOLEAN_NODE),
                MethodMember("startsWithIgnoreCase", "String prefix", BOOLEAN_NODE),
                MethodMember("endsWithIgnoreCase", "String suffix", BOOLEAN_NODE),
                MethodMember("find", "String regex", STRING_NODE),
                MethodMember("findAll", "String regex", ArrayNode(STRING_NODE)),
                MethodMember("extract", "String regex", STRING_NODE),
                MethodMember("extract", "String regex, int group", STRING_NODE),
                MethodMember("isEmail", "", BOOLEAN_NODE),
                MethodMember("isUrl", "", BOOLEAN_NODE),
                MethodMember("reverse", "", STRING_NODE),
                MethodMember("substringBefore", "String delimiter", STRING_NODE),
                MethodMember("substringAfter", "String delimiter", STRING_NODE),
                MethodMember("substringBeforeLast", "String delimiter", STRING_NODE),
                MethodMember("substringAfterLast", "String delimiter", STRING_NODE),
                MethodMember("count", "String text", NUMBER_NODE),
                MethodMember("truncate", "int maxLength", STRING_NODE),
                // 类型转换与格式化
                MethodMember("toInt", "", NUMBER_NODE),
                MethodMember("toLong", "", NUMBER_NODE),
                MethodMember("toDouble", "", NUMBER_NODE),
                MethodMember("toDecimal", "", NUMBER_NODE),
                MethodMember("toBoolean", "", BOOLEAN_NODE),
                MethodMember("isNumber", "", BOOLEAN_NODE),
                MethodMember("formatNumber", "String pattern", STRING_NODE),
                MethodMember("formatTime", "String pattern", STRING_NODE),
                MethodMember("formatTime", "String pattern, String inputPattern", STRING_NODE),
                MethodMember("toTimestamp", "", NUMBER_NODE),
                MethodMember("toDateString", "", STRING_NODE),
                MethodMember("toDateTimeString", "", STRING_NODE),
                MethodMember("toTimeString", "", STRING_NODE),
                MethodMember("prettyJson", "", STRING_NODE),
                MethodMember("jsonPath", "String path", Unknown),
                // JSON / Base64 / URL 编解码与摘要签名
                MethodMember("toJson", "", STRING_NODE),
                MethodMember("fromJson", "", Unknown),
                MethodMember("base64", "", STRING_NODE),
                MethodMember("base64Decode", "", STRING_NODE),
                MethodMember("urlEncode", "", STRING_NODE),
                MethodMember("urlDecode", "", STRING_NODE),
                MethodMember("md5", "", STRING_NODE),
                MethodMember("sha1", "", STRING_NODE),
                MethodMember("sha256", "", STRING_NODE),
                MethodMember("hex", "", STRING_NODE),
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
                MethodMember("negate", "", NUMBER_NODE),
                // 取整与格式化
                MethodMember("round", "", NUMBER_NODE),
                MethodMember("round", "int scale", NUMBER_NODE),
                MethodMember("roundUp", "int scale", NUMBER_NODE),
                MethodMember("roundDown", "int scale", NUMBER_NODE),
                MethodMember("floor", "", NUMBER_NODE),
                MethodMember("ceil", "", NUMBER_NODE),
                MethodMember("truncate", "", NUMBER_NODE),
                MethodMember("clamp", "Number min, Number max", NUMBER_NODE),
                MethodMember("between", "Number min, Number max", BOOLEAN_NODE),
                MethodMember("isInteger", "", BOOLEAN_NODE),
                MethodMember("toPlainString", "", STRING_NODE),
                MethodMember("thousands", "", STRING_NODE),
                MethodMember("toFixed", "int scale", STRING_NODE),
                MethodMember("format", "String pattern", STRING_NODE),
                MethodMember("percent", "", STRING_NODE),
                MethodMember("percent", "int scale", STRING_NODE),
                MethodMember("pow", "int exponent", NUMBER_NODE),
                MethodMember("sqrt", "", NUMBER_NODE),
                MethodMember("sign", "", NUMBER_NODE),
                MethodMember("formatTime", "String pattern", STRING_NODE),
                MethodMember("toTimestamp", "", NUMBER_NODE),
                MethodMember("toDateString", "", STRING_NODE),
                MethodMember("toDateTimeString", "", STRING_NODE),
                MethodMember("toTimeString", "", STRING_NODE),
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
