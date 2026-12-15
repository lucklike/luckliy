package com.luckyframework.idea.debug.entity

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.math.BigInteger
import java.util.IdentityHashMap
import java.util.Locale

/** 嵌套类的组织方式。 */
internal enum class NestedClassMode(val label: String) {
    INNER_CLASS("Static inner classes (single file)"),
    SEPARATE_CLASS("Separate files");

    override fun toString(): String = label
}

/** 可选的 Lombok 注解。 */
internal enum class LombokAnnotation(val annotationName: String, val importPath: String) {
    DATA("Data", "lombok.Data"),
    GETTER("Getter", "lombok.Getter"),
    SETTER("Setter", "lombok.Setter"),
    TO_STRING("ToString", "lombok.ToString"),
    EQUALS_AND_HASH_CODE("EqualsAndHashCode", "lombok.EqualsAndHashCode"),
    BUILDER("Builder", "lombok.Builder"),
    NO_ARGS_CONSTRUCTOR("NoArgsConstructor", "lombok.NoArgsConstructor"),
    ALL_ARGS_CONSTRUCTOR("AllArgsConstructor", "lombok.AllArgsConstructor");

    val displayName: String get() = "@$annotationName"
}

/** Java 字段命名规范。 */
internal enum class FieldNamingStrategy(val label: String) {
    SAME_AS_DATA("Same as data (default)"),
    CAMEL_CASE("camelCase"),
    SNAKE_CASE("snake_case");

    override fun toString(): String = label
}

/** 字段序列化注解所属的框架。 */
internal enum class SerializationFramework(val displayName: String) {
    JACKSON("Jackson"),
    GSON("Gson"),
    FASTJSON("Fastjson"),
    FASTJSON2("Fastjson2"),
    JACKSON_XML("Jackson XML"),
    XSTREAM("XStream"),
    JAXB("JAXB")
}

/** 实体类生成配置；由弹窗收集后交给 [EntityCodeGenerator]。 */
internal data class EntityGenerationConfig(
    val packageName: String,
    val className: String,
    val nestedMode: NestedClassMode = NestedClassMode.INNER_CLASS,
    val useLombok: Boolean = true,
    val lombokAnnotations: Set<LombokAnnotation> = setOf(LombokAnnotation.DATA),
    val serializationFrameworks: Set<SerializationFramework> = emptySet(),
    val fieldNamingStrategy: FieldNamingStrategy = FieldNamingStrategy.SAME_AS_DATA,
    val sourceDescription: String = "",
    /** 根实体类继承的父类全限定名；null 表示不继承。 */
    val superClassName: String? = null,
    /** 根实体类实现的接口全限定名列表。 */
    val interfaceNames: List<String> = emptyList(),
    /** 生成目标模块名；空字符串表示当前接口所在模块。 */
    val moduleName: String = ""
) {

    /** 实体类的全限定名。 */
    val qualifiedName: String
        get() = if (packageName.isBlank()) className else "$packageName.$className"
}

/** 一个待写入磁盘的 Java 源文件。 */
internal data class GeneratedJavaFile(
    val packageName: String,
    val className: String,
    val content: String
) {

    val fileName: String get() = "$className.java"

    /** 相对源码根目录的路径，弹窗里展示目标位置与冲突检查都使用它。 */
    val relativePath: String
        get() = if (packageName.isBlank()) fileName else packageName.replace('.', '/') + "/" + fileName
}

/** 一次生成的完整结果：根是否为数组、根类名以及全部 Java 文件。 */
internal data class EntityGenerationOutcome(
    val files: List<GeneratedJavaFile>,
    val rootIsArray: Boolean,
    val rootClassName: String
)

/** 数据无法生成实体类时抛出，由服务层转成用户提示。 */
internal class EntityGenerationException(message: String) : RuntimeException(message)

/**
 * Java 命名与标识符规则。
 *
 * 同时负责字段名/类名的清洗与默认包名、默认类名的推导，供生成器与弹窗校验共用。
 */
internal object EntityJavaNames {

    private val JAVA_KEYWORDS = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
        "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
        "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
        "interface", "long", "native", "new", "package", "private", "protected", "public",
        "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
        "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false",
        "null", "_"
    )

    /** 不能用作生成的类名的类型名：会与 java.lang / 常用 import 或注解简单名冲突。 */
    private val RESERVED_TYPE_NAMES = setOf(
        "Object", "String", "Integer", "Long", "Short", "Byte", "Double", "Float", "Boolean",
        "Character", "Number", "BigDecimal", "BigInteger", "List", "Map", "Set", "Collection",
        "Iterable", "Class", "Enum", "Record", "Override", "Deprecated", "SuppressWarnings",
        "Throwable", "Exception", "RuntimeException",
        "Data", "Getter", "Setter", "ToString", "EqualsAndHashCode", "Builder",
        "NoArgsConstructor", "AllArgsConstructor",
        "JsonProperty", "SerializedName", "JSONField", "JacksonXmlProperty", "JacksonXmlText",
        "JacksonXmlRootElement", "XStreamAlias", "XStreamAsAttribute", "XmlElement",
        "XmlAttribute", "XmlValue", "XmlRootElement", "XmlAccessorType", "XmlAccessType"
    )

    /** 是否为 Java 关键字（含字面量 `true`/`false`/`null`）。 */
    fun isKeyword(text: String): Boolean = text in JAVA_KEYWORDS

    /** 全校验一个 Java 标识符：非空、首字符合法、后续字符合法且不是关键字。 */
    fun isValidIdentifier(text: String): Boolean {
        if (text.isEmpty() || text in JAVA_KEYWORDS) {
            return false
        }
        if (!Character.isJavaIdentifierStart(text[0])) {
            return false
        }
        return text.all { Character.isJavaIdentifierPart(it) }
    }

    /** 校验点分形式的包名，每段都必须是合法标识符。 */
    fun isValidPackageName(text: String): Boolean {
        if (text.isBlank()) {
            return false
        }
        return text.split('.').all { isValidIdentifier(it) }
    }

    /** 校验实体类名：合法标识符且不与常见 Java/注解类型重名。 */
    fun isValidClassName(text: String): Boolean =
        isValidIdentifier(text) && !isReservedTypeName(text)

    /** [RESERVED_TYPE_NAMES] 中的名字生成器不会再使用，避免 import 与同包类冲突。 */
    internal fun isReservedTypeName(text: String): Boolean = text in RESERVED_TYPE_NAMES

    /** 首字母大写，其余字符保持原样。 */
    fun capitalizeFirst(text: String): String {
        if (text.isEmpty()) {
            return text
        }
        return text[0].uppercaseChar() + text.substring(1)
    }

    /**
     * 转成 UpperCamelCase 类名片段。
     *
     * 非字母数字（`_`、`-`、`@`、`#` 等）作为分词边界；单词全部大写时先转小写再首字母大写
     * （`URL` → `Url`），已有驼峰（`userInfo`）只提升首字母。无法得到合法首字符时前置 `Item`。
     */
    fun toUpperCamelCase(raw: String): String {
        val tokens = splitIdentifierTokens(raw)
        if (tokens.isEmpty()) {
            return ""
        }
        val core = if (tokens.size == 1) {
            val token = tokens[0]
            val normalized = if (isAllUpperToken(token)) token.lowercase(Locale.ROOT) else token
            capitalizeFirst(normalized)
        } else {
            tokens.joinToString("") { token ->
                capitalizeFirst(token.lowercase(Locale.ROOT))
            }
        }
        if (core.isEmpty()) {
            return ""
        }
        return if (Character.isJavaIdentifierStart(core[0])) core else "Item$core"
    }

    /**
     * 按命名规范把数据 key 转成 Java 字段名。
     *
     * [FieldNamingStrategy.SAME_AS_DATA] 在 key 本身是合法标识符时原样保留，否则回退清洗；
     * 其余策略分别转成 camelCase 与 snake_case。
     */
    fun fieldName(raw: String, strategy: FieldNamingStrategy): String = when (strategy) {
        FieldNamingStrategy.SAME_AS_DATA -> if (isValidIdentifier(raw)) raw else sanitizeFieldName(raw)
        FieldNamingStrategy.CAMEL_CASE -> sanitizeFieldName(raw)
        FieldNamingStrategy.SNAKE_CASE -> toSnakeCase(raw)
    }

    /**
     * 转成 snake_case 字段名。
     *
     * 非字母数字与驼峰边界都作为分词边界（`userName` → `user_name`、`HTTPResponse` → `http_response`），
     * 关键字追加 `_value` 后缀，非法首字符前置 `field_`，纯符号或空 key 回退为 `field`。
     */
    fun toSnakeCase(raw: String): String {
        val tokens = ArrayList<String>()
        splitIdentifierTokens(raw).forEach { chunk -> tokens.addAll(splitCamelChunk(chunk)) }
        if (tokens.isEmpty()) {
            return "field"
        }
        var name = tokens.joinToString("_") { it.lowercase(Locale.ROOT) }
            .filter { Character.isJavaIdentifierPart(it) }
        if (name.isEmpty()) {
            return "field"
        }
        if (!Character.isJavaIdentifierStart(name[0])) {
            name = "field_$name"
        }
        if (isKeyword(name)) {
            name += "_value"
        }
        return name
    }

    /**
     * 清洗原始字段名为合法的驼峰字段名。
     *
     * 非法字符作为分词边界，关键字追加 `Value` 后缀，纯符号或空 key 回退为 `field`。
     */
    fun sanitizeFieldName(raw: String): String {
        val tokens = splitIdentifierTokens(raw)
        if (tokens.isEmpty()) {
            return "field"
        }
        var name = if (tokens.size == 1) {
            val token = tokens[0]
            val normalized = if (isAllUpperToken(token)) token.lowercase(Locale.ROOT) else token
            lowerFirst(normalized)
        } else {
            buildString {
                append(tokens[0].lowercase(Locale.ROOT))
                for (index in 1 until tokens.size) {
                    append(capitalizeFirst(tokens[index].lowercase(Locale.ROOT)))
                }
            }
        }
        if (name.isEmpty()) {
            name = "field"
        }
        if (!Character.isJavaIdentifierStart(name[0])) {
            name = "field$name"
        }
        name = name.filter { Character.isJavaIdentifierPart(it) }.ifEmpty { "field" }
        if (isKeyword(name)) {
            name += "Value"
        }
        return name
    }

    /** 默认包名：当前接口所在包的 `response` 子包；接口没有包名时退回 `response`。 */
    fun defaultPackageName(interfacePackage: String?): String {
        val pkg = interfacePackage?.trim().orEmpty()
        return if (pkg.isEmpty()) "response" else "$pkg.response"
    }

    /** 默认类名：接口方法名转 UpperCamelCase 后追加 `Response`。 */
    fun defaultClassName(methodName: String): String {
        val base = toUpperCamelCase(methodName)
        return if (base.isEmpty()) "Response" else base + "Response"
    }

    private fun lowerFirst(text: String): String {
        if (text.isEmpty()) {
            return text
        }
        return text[0].lowercaseChar() + text.substring(1)
    }

    private fun isAllUpperToken(token: String): Boolean {
        var hasLetter = false
        for (char in token) {
            if (char.isLowerCase()) {
                return false
            }
            if (char.isLetter()) {
                hasLetter = true
            }
        }
        return hasLetter
    }

    private fun splitIdentifierTokens(raw: String): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        for (char in raw) {
            if (char.isLetterOrDigit()) {
                current.append(char)
            } else if (current.isNotEmpty()) {
                tokens.add(current.toString())
                current.setLength(0)
            }
        }
        if (current.isNotEmpty()) {
            tokens.add(current.toString())
        }
        return tokens
    }

    /** 按驼峰边界切分连续字母数字块：小写/数字后的大写、连续大写末尾后接小写都视为新词。 */
    private fun splitCamelChunk(chunk: String): List<String> {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        for (index in chunk.indices) {
            val char = chunk[index]
            val prev = chunk.getOrNull(index - 1)
            val next = chunk.getOrNull(index + 1)
            val boundary = prev != null && char.isUpperCase() && (
                prev.isLowerCase() || prev.isDigit() ||
                    (prev.isUpperCase() && next != null && next.isLowerCase())
                )
            if (boundary && current.isNotEmpty()) {
                parts.add(current.toString())
                current.setLength(0)
            }
            current.append(char)
        }
        if (current.isNotEmpty()) {
            parts.add(current.toString())
        }
        return parts
    }
}

/**
 * 把解析后的 JSON 数据树生成 Java 实体类源码。
 *
 * 生成分三步：先从数据推断结构（合并数组元素的字段并集与类型）→ 给每个对象分配合法且
 * 不冲突的类名（同结构同名可复用）→ 输出单文件静态内部类或每类一个文件。生成过程完全
 * 基于 [JsonElement]，不依赖 PSI，便于单元测试与弹窗实时预览。
 */
internal object EntityCodeGenerator {

    private val INT_MIN = BigInteger.valueOf(Int.MIN_VALUE.toLong())
    private val INT_MAX = BigInteger.valueOf(Int.MAX_VALUE.toLong())
    private val LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE)
    private val LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE)

    /** 字段名与数据 key 不一致但没有选择序列化框架时的错误提示。 */
    const val SERIALIZATION_FRAMEWORK_REQUIRED =
        "Serialization framework must be selected when field names differ from data keys."

    /** 根数据能否生成实体类：对象，或元素全部为对象（允许 null）的非空数组。 */
    fun supportsRoot(element: JsonElement): Boolean = when {
        element.isJsonObject -> true
        element.isJsonArray -> {
            val array = element.asJsonArray
            array.size() > 0 &&
                array.any { it.isJsonObject } &&
                array.all { it.isJsonObject || it.isJsonNull }
        }

        else -> false
    }

    /**
     * 生成实体类代码。
     *
     * 根为 JSON 数组时，[EntityGenerationOutcome.rootClassName] 对应数组元素实体，
     * [EntityGenerationOutcome.rootIsArray] 为 true，调用方据此决定返回值是实体还是 `List<实体>`。
     */
    fun generate(root: JsonElement, config: EntityGenerationConfig): EntityGenerationOutcome {
        val (rootNode, rootIsArray) = buildRoot(root)
        if (config.serializationFrameworks.isEmpty() &&
            hasFieldNameMismatch(rootNode, config.fieldNamingStrategy)
        ) {
            throw EntityGenerationException(SERIALIZATION_FRAMEWORK_REQUIRED)
        }
        val namer = ClassNamer()
        namer.registerRoot(rootNode, config.className)
        val files = JavaRenderer(config, namer).render()
        return EntityGenerationOutcome(files, rootIsArray, config.className)
    }

    /** 按字段命名规范生成的字段名是否与原始数据 key 不一致（含嵌套对象）。 */
    fun hasFieldNameMismatch(root: JsonElement, strategy: FieldNamingStrategy): Boolean {
        val (rootNode, _) = buildRoot(root)
        return hasFieldNameMismatch(rootNode, strategy)
    }

    private fun hasFieldNameMismatch(node: ObjectNode, strategy: FieldNamingStrategy): Boolean {
        val usedNames = HashSet<String>()
        for (field in node.fields) {
            val name = uniqueFieldName(
                EntityJavaNames.fieldName(field.rawKey, strategy),
                usedNames
            )
            usedNames.add(name)
            if (name != field.rawKey) {
                return true
            }
            val nested = nestedObjectOf(field.type)
            if (nested != null && hasFieldNameMismatch(nested, strategy)) {
                return true
            }
        }
        return false
    }

    private fun nestedObjectOf(type: TypeNode): ObjectNode? = when (type) {
        is ObjectNode -> type
        is ArrayNode -> nestedObjectOf(type.element)
        is ScalarNode -> null
    }

    private fun uniqueFieldName(base: String, used: Set<String>): String {
        if (base !in used) {
            return base
        }
        var suffix = 2
        while (true) {
            val candidate = "$base$suffix"
            if (candidate !in used) {
                return candidate
            }
            suffix++
        }
    }

    // ===== 结构推断 =====

    private enum class ScalarKind {
        BOOLEAN, STRING, INTEGER, LONG, BIG_INTEGER, BIG_DECIMAL, UNKNOWN
    }

    private sealed interface TypeNode

    private data class ScalarNode(val kind: ScalarKind) : TypeNode

    private data class ObjectNode(val fields: List<FieldNode>) : TypeNode

    private data class ArrayNode(val element: TypeNode) : TypeNode

    private data class FieldNode(
        val rawKey: String,
        val type: TypeNode,
        val sample: JsonElement?,
        val todo: String?
    )

    private data class Inferred(val type: TypeNode, val todo: String? = null)

    private fun buildRoot(element: JsonElement): Pair<ObjectNode, Boolean> {
        if (element.isJsonObject) {
            return buildObjectSchema(listOf(element.asJsonObject)) to false
        }
        if (element.isJsonArray) {
            val array = element.asJsonArray
            val objects = ArrayList<JsonObject>()
            var hasUnsupportedItem = false
            for (item in array) {
                when {
                    item.isJsonObject -> objects.add(item.asJsonObject)
                    item.isJsonNull -> Unit
                    else -> hasUnsupportedItem = true
                }
            }
            if (objects.isEmpty() || hasUnsupportedItem) {
                throw EntityGenerationException("只能从对象数据或对象数组生成实体类")
            }
            return buildObjectSchema(objects) to true
        }
        throw EntityGenerationException("只能从对象数据或对象数组生成实体类")
    }

    /** 合并多份对象样例：字段取并集并保持首次出现顺序，同名字段再合并值列表。 */
    private fun buildObjectSchema(objects: List<JsonObject>): ObjectNode {
        val keys = LinkedHashSet<String>()
        objects.forEach { obj -> obj.keySet().forEach { keys.add(it) } }
        val fields = keys.map { key ->
            val values = objects.mapNotNull { it.get(key) }
            val sample = values.lastOrNull { !it.isJsonNull } ?: values.lastOrNull()
            val inferred = inferType(values)
            FieldNode(key, inferred.type, sample, inferred.todo)
        }
        return ObjectNode(fields)
    }

    private fun inferType(values: List<JsonElement>): Inferred {
        val nonNull = values.filterNot { it.isJsonNull }
        if (nonNull.isEmpty()) {
            return Inferred(ScalarNode(ScalarKind.UNKNOWN), "缺少可用样例值（全为 null），类型无法推断")
        }
        if (nonNull.all { it.isJsonPrimitive }) {
            val primitives = nonNull.map { it.asJsonPrimitive }
            return when {
                primitives.all { it.isBoolean } -> Inferred(ScalarNode(ScalarKind.BOOLEAN))
                primitives.all { it.isNumber } -> Inferred(ScalarNode(numberScalarKind(primitives)))
                primitives.all { it.isString } -> Inferred(ScalarNode(ScalarKind.STRING))
                else -> Inferred(ScalarNode(ScalarKind.UNKNOWN), "样例值存在多种类型，已回退为 Object")
            }
        }
        if (nonNull.all { it.isJsonObject }) {
            val schema = buildObjectSchema(nonNull.map { it.asJsonObject })
            if (schema.fields.isEmpty()) {
                return Inferred(ScalarNode(ScalarKind.UNKNOWN), "对象没有字段，无法推断结构")
            }
            return Inferred(schema)
        }
        if (nonNull.all { it.isJsonArray }) {
            val arrays = nonNull.map { it.asJsonArray }
            if (arrays.all { it.size() == 0 }) {
                return Inferred(
                    ArrayNode(ScalarNode(ScalarKind.UNKNOWN)),
                    "数组没有样本元素，元素类型无法推断"
                )
            }
            val elements = arrays.flatMap { it.toList() }
            val inner = inferType(elements)
            if (inner.type is ScalarNode && inner.type.kind == ScalarKind.UNKNOWN) {
                return Inferred(
                    ArrayNode(ScalarNode(ScalarKind.UNKNOWN)),
                    "数组元素类型无法推断，已回退为 List<Object>"
                )
            }
            return Inferred(ArrayNode(inner.type), inner.todo)
        }
        return Inferred(ScalarNode(ScalarKind.UNKNOWN), "样例值结构不一致，已回退为 Object")
    }

    private fun numberScalarKind(primitives: List<JsonPrimitive>): ScalarKind {
        var kind = ScalarKind.INTEGER
        for (primitive in primitives) {
            val text = primitive.asString.trim()
            if (text.contains('.') || text.contains('e') || text.contains('E')) {
                return ScalarKind.BIG_DECIMAL
            }
            val bigInteger = runCatching { BigInteger(text) }.getOrNull() ?: return ScalarKind.BIG_DECIMAL
            val next = when {
                bigInteger < INT_MIN || bigInteger > INT_MAX -> {
                    if (bigInteger < LONG_MIN || bigInteger > LONG_MAX) {
                        ScalarKind.BIG_INTEGER
                    } else {
                        ScalarKind.LONG
                    }
                }

                else -> ScalarKind.INTEGER
            }
            if (rank(next) > rank(kind)) {
                kind = next
            }
        }
        return kind
    }

    private fun rank(kind: ScalarKind): Int = when (kind) {
        ScalarKind.INTEGER -> 0
        ScalarKind.LONG -> 1
        ScalarKind.BIG_INTEGER -> 2
        else -> 3
    }

    /** 结构指纹：字段名与字段类型（递归）完全一致才视为同一个类，用于同名冲突时的复用判断。 */
    private fun fingerprint(node: TypeNode): String = when (node) {
        is ScalarNode -> node.kind.name
        is ArrayNode -> "[" + fingerprint(node.element) + "]"
        is ObjectNode -> node.fields.joinToString(",", "{", "}") { field ->
            "${field.rawKey.length}:${field.rawKey}=${fingerprint(field.type)}"
        }
    }

    /** 字段声明处需要明确的 TODO 说明（空集合、全 null、类型混合等）。 */
    private fun todoOf(node: TypeNode): String? = when (node) {
        is ScalarNode -> if (node.kind == ScalarKind.UNKNOWN) "类型无法推断，已回退为 Object" else null
        is ArrayNode -> {
            todoOf(node.element)?.let { "数组元素类型无法推断，已回退为 List<Object>（$it）" }
        }

        is ObjectNode -> if (node.fields.isEmpty()) "对象没有字段，无法推断结构" else null
    }

    // ===== 类名分配 =====

    private class ClassNamer {

        /** 类名 → 对象节点，插入顺序即独立文件模式的输出顺序（根类最先）。 */
        val named = LinkedHashMap<String, ObjectNode>()

        private val nameByNode = IdentityHashMap<ObjectNode, String>()

        fun registerRoot(root: ObjectNode, rootName: String) {
            named[rootName] = root
            nameByNode[root] = rootName
            nameChildren(root, rootName)
        }

        fun nameOf(node: ObjectNode): String = nameByNode[node] ?: "Object"

        private fun nameChildren(node: ObjectNode, parentName: String) {
            node.fields.forEach { field ->
                val child = nestedObjectOf(field.type) ?: return@forEach
                val suffix = if (field.type is ArrayNode) "Item" else "Info"
                val key = if (field.type is ArrayNode) singularize(field.rawKey) else field.rawKey
                ensureNamed(child, classBaseName(key, suffix), parentName)
            }
        }

        private fun nestedObjectOf(type: TypeNode): ObjectNode? = when (type) {
            is ObjectNode -> type
            is ArrayNode -> nestedObjectOf(type.element)
            is ScalarNode -> null
        }

        private fun ensureNamed(node: ObjectNode, base: String, parentName: String): String {
            nameByNode[node]?.let { return it }
            val signature = fingerprint(node)
            var attempt = 0
            while (true) {
                val candidate = when (attempt) {
                    0 -> base
                    1 -> parentName + base
                    else -> base + attempt
                }
                attempt++
                if (candidate == parentName || EntityJavaNames.isReservedTypeName(candidate)) {
                    continue
                }
                val existing = named[candidate]
                if (existing == null) {
                    named[candidate] = node
                    nameByNode[node] = candidate
                    nameChildren(node, candidate)
                    return candidate
                }
                if (fingerprint(existing) == signature) {
                    // 结构与已有同名类完全一致时直接复用，避免生成重复类
                    nameByNode[node] = candidate
                    return candidate
                }
            }
        }

        private fun classBaseName(rawKey: String, suffix: String): String {
            val camel = EntityJavaNames.toUpperCamelCase(rawKey)
            val base = if (camel.isEmpty()) "Item" else camel
            return if (base.endsWith(suffix)) base else base + suffix
        }

        /** 保守的复数还原：只处理常见后缀，避免把 status/address 这类词截坏。 */
        private fun singularize(rawKey: String): String {
            val lower = rawKey.lowercase(Locale.ROOT)
            if (!lower.matches(Regex("[a-z][a-z0-9]*"))) {
                return rawKey
            }
            return when {
                lower.endsWith("ies") && lower.length > 3 -> rawKey.dropLast(3) + "y"
                lower.endsWith("ses") || lower.endsWith("xes") || lower.endsWith("zes") ||
                    lower.endsWith("ches") || lower.endsWith("shes") -> rawKey.dropLast(2)

                lower.endsWith("s") && !lower.endsWith("ss") && !lower.endsWith("us") &&
                    !lower.endsWith("is") && lower.length > 2 -> rawKey.dropLast(1)

                else -> rawKey
            }
        }
    }

    // ===== Java 源码输出 =====

    private data class ResolvedField(
        val source: FieldNode,
        val name: String,
        val typeText: String
    )

    private class JavaRenderer(
        private val config: EntityGenerationConfig,
        private val namer: ClassNamer
    ) {

        fun render(): List<GeneratedJavaFile> = when (config.nestedMode) {
            NestedClassMode.INNER_CLASS -> listOf(renderSingleFile())
            NestedClassMode.SEPARATE_CLASS -> renderSeparateFiles()
        }

        private fun renderSingleFile(): GeneratedJavaFile {
            val imports = sortedSetOf<String>()
            val rootNode = namer.named.getValue(config.className)
            val nestedClasses = namer.named.entries
                .filter { it.key != config.className }
                .map { it.key to it.value }
            val rootText = renderClass(
                node = rootNode,
                name = config.className,
                depth = 0,
                nested = false,
                isRoot = true,
                imports = imports,
                inlineNested = nestedClasses
            )
            return GeneratedJavaFile(config.packageName, config.className, composeFile(rootText, imports))
        }

        private fun renderSeparateFiles(): List<GeneratedJavaFile> =
            namer.named.map { (name, node) ->
                val imports = sortedSetOf<String>()
                val classText = renderClass(
                    node = node,
                    name = name,
                    depth = 0,
                    nested = false,
                    isRoot = name == config.className,
                    imports = imports
                )
                GeneratedJavaFile(config.packageName, name, composeFile(classText, imports))
            }

        private fun composeFile(classText: String, imports: Set<String>): String = buildString {
            if (config.packageName.isNotBlank()) {
                append("package ").append(config.packageName).append(";\n\n")
            }
            if (imports.isNotEmpty()) {
                imports.sorted().forEach { append("import ").append(it).append(";\n") }
                append("\n")
            }
            append(classText).append("\n")
        }

        private fun renderClass(
            node: ObjectNode,
            name: String,
            depth: Int,
            nested: Boolean,
            isRoot: Boolean,
            imports: MutableSet<String>,
            inlineNested: List<Pair<String, ObjectNode>> = emptyList()
        ): String {
            val pad = "    ".repeat(depth)
            val memberPad = "    ".repeat(depth + 1)
            val usedNames = HashSet<String>()
            val resolved = node.fields.map { field ->
                val fieldName = uniqueFieldName(
                    EntityJavaNames.fieldName(field.rawKey, config.fieldNamingStrategy),
                    usedNames
                )
                usedNames.add(fieldName)
                ResolvedField(field, fieldName, renderType(field.type, imports))
            }

            val members = ArrayList<String>()
            resolved.forEach { field ->
                members.add(renderField(field, memberPad, imports))
            }
            val useGetter = config.useLombok &&
                (LombokAnnotation.DATA in config.lombokAnnotations ||
                    LombokAnnotation.GETTER in config.lombokAnnotations)
            val useSetter = config.useLombok &&
                (LombokAnnotation.DATA in config.lombokAnnotations ||
                    LombokAnnotation.SETTER in config.lombokAnnotations)
            val useToString = config.useLombok &&
                (LombokAnnotation.DATA in config.lombokAnnotations ||
                    LombokAnnotation.TO_STRING in config.lombokAnnotations)
            val methods = ArrayList<String>()
            if (!useGetter) {
                resolved.forEach { field -> methods.add(renderGetter(field, memberPad)) }
            }
            if (!useSetter) {
                resolved.forEach { field -> methods.add(renderSetter(field, memberPad)) }
            }
            if (!useToString) {
                methods.add(renderToString(name, resolved, memberPad))
            }
            if (methods.isNotEmpty()) {
                members.add(methods.joinToString("\n\n"))
            }
            // 单文件模式：其余类都作为根类的静态内部类平铺，彼此可直接按简单类名引用
            inlineNested.forEach { (nestedName, nestedNode) ->
                members.add(
                    renderClass(
                        node = nestedNode,
                        name = nestedName,
                        depth = depth + 1,
                        nested = true,
                        isRoot = false,
                        imports = imports
                    )
                )
            }

            val builder = StringBuilder()
            builder.append(renderClassJavadoc(pad, isRoot))
            val classAnnotations = ArrayList<String>()
            classAnnotations.addAll(lombokAnnotationLines(imports))
            if (isRoot) {
                classAnnotations.addAll(rootXmlAnnotationLines(name, imports))
            }
            classAnnotations.forEach { builder.append(pad).append(it).append('\n') }
            val declaration = buildString {
                if (nested) {
                    append("public static class ").append(name)
                } else {
                    append("public class ").append(name)
                    if (isRoot) {
                        append(renderInheritance(imports))
                    }
                }
                append(" {")
            }
            builder.append(pad).append(declaration).append('\n')
            if (members.isNotEmpty()) {
                builder.append(members.joinToString("\n\n")).append('\n')
            }
            builder.append(pad).append('}')
            return builder.toString()
        }

        /** 根类的 extends / implements 子句；跨包类型自动补充 import 并改用简单名。 */
        private fun renderInheritance(imports: MutableSet<String>): String = buildString {
            val superType = config.superClassName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { typeReference(it, imports) }
            if (superType != null) {
                append(" extends ").append(superType)
            }
            val interfaces = config.interfaceNames
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { typeReference(it, imports) }
            if (interfaces.isNotEmpty()) {
                append(" implements ").append(interfaces.joinToString(", "))
            }
        }

        /** 全限定名转为当前文件的类型引用：同包与 java.lang 不写 import，其余补 import 并取简单名。 */
        private fun typeReference(qualifiedName: String, imports: MutableSet<String>): String {
            val lastDot = qualifiedName.lastIndexOf('.')
            if (lastDot <= 0) {
                return qualifiedName
            }
            val owner = qualifiedName.substring(0, lastDot)
            val simpleName = qualifiedName.substring(lastDot + 1)
            val samePackage = config.packageName.isNotBlank() && owner == config.packageName
            if (!samePackage && owner != "java.lang") {
                imports.add(qualifiedName)
            }
            return simpleName
        }

        private fun renderClassJavadoc(pad: String, isRoot: Boolean): String = buildString {
            append(pad).append("/**\n")
            append(pad).append(" * 由调试结果自动生成的实体类。\n")
            if (isRoot && config.sourceDescription.isNotBlank()) {
                append(pad).append(" * <p>来源：")
                    .append(javadocEscape(config.sourceDescription.trim()))
                    .append("\n")
            }
            append(pad).append(" */\n")
        }

        private fun renderField(
            field: ResolvedField,
            indent: String,
            imports: MutableSet<String>
        ): String {
            val source = field.source
            val builder = StringBuilder()
            val docLines = ArrayList<String>()
            source.sample?.let { sample ->
                docLines.add("示例值：${javadocEscape(sampleText(sample))}")
            }
            if (field.name != source.rawKey) {
                docLines.add("原始字段：<code>${javadocEscape(source.rawKey)}</code>")
            }
            if (docLines.isNotEmpty()) {
                builder.append(indent).append("/**\n")
                docLines.forEach { builder.append(indent).append(" * ").append(it).append('\n') }
                builder.append(indent).append(" */\n")
            }
            serializationAnnotationLines(source.rawKey, annotationFrameworksFor(), imports).forEach { annotation ->
                builder.append(indent).append(annotation).append('\n')
            }
            builder.append(indent).append("private ").append(field.typeText).append(' ')
                .append(field.name).append(';')
            val todo = source.todo ?: todoOf(source.type)
            if (todo != null) {
                builder.append(" // TODO: ").append(todo.replace('\n', ' '))
            }
            return builder.toString()
        }

        private fun renderGetter(field: ResolvedField, indent: String): String = buildString {
            append(indent).append("public ").append(field.typeText).append(' ')
                .append(getterName(field.name)).append("() {\n")
            append(indent).append("    return ").append(field.name).append(";\n")
            append(indent).append('}')
        }

        private fun renderSetter(field: ResolvedField, indent: String): String = buildString {
            append(indent).append("public void ").append(setterName(field.name))
                .append('(').append(field.typeText).append(' ').append(field.name).append(") {\n")
            append(indent).append("    this.").append(field.name).append(" = ").append(field.name).append(";\n")
            append(indent).append('}')
        }

        private fun renderToString(name: String, fields: List<ResolvedField>, indent: String): String = buildString {
            append(indent).append("@Override\n")
            append(indent).append("public String toString() {\n")
            if (fields.isEmpty()) {
                append(indent).append("    return \"").append(escapeJavaString(name)).append("{}\";\n")
            } else {
                append(indent).append("    return \"").append(escapeJavaString(name)).append("{\" +\n")
                fields.forEachIndexed { index, field ->
                    val key = if (index == 0) "${field.name}=" else ", ${field.name}="
                    append(indent).append("            \"").append(escapeJavaString(key))
                        .append("\" + ").append(field.name).append(" +\n")
                }
                append(indent).append("            '}';\n")
            }
            append(indent).append('}')
        }

        private fun renderType(type: TypeNode, imports: MutableSet<String>): String = when (type) {
            is ScalarNode -> when (type.kind) {
                ScalarKind.BOOLEAN -> "Boolean"
                ScalarKind.STRING -> "String"
                ScalarKind.INTEGER -> "Integer"
                ScalarKind.LONG -> "Long"
                ScalarKind.BIG_INTEGER -> {
                    imports.add("java.math.BigInteger")
                    "BigInteger"
                }

                ScalarKind.BIG_DECIMAL -> {
                    imports.add("java.math.BigDecimal")
                    "BigDecimal"
                }

                ScalarKind.UNKNOWN -> "Object"
            }

            is ArrayNode -> {
                imports.add("java.util.List")
                "List<${renderType(type.element, imports)}>"
            }

            is ObjectNode -> namer.nameOf(type)
        }

        private fun lombokAnnotationLines(imports: MutableSet<String>): List<String> {
            if (!config.useLombok) {
                return emptyList()
            }
            return LombokAnnotation.entries
                .filter { it in config.lombokAnnotations }
                .map { annotation ->
                    imports.add(annotation.importPath)
                    "@${annotation.annotationName}"
                }
        }

        private fun rootXmlAnnotationLines(className: String, imports: MutableSet<String>): List<String> {
            if (config.serializationFrameworks.isEmpty()) {
                return emptyList()
            }
            val lines = ArrayList<String>()
            val elementName = escapeJavaString(lowerFirst(className))
            config.serializationFrameworks.forEach { framework ->
                when (framework) {
                    SerializationFramework.JACKSON_XML -> {
                        imports.add("com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement")
                        lines.add("@JacksonXmlRootElement(localName = \"$elementName\")")
                    }

                    SerializationFramework.XSTREAM -> {
                        imports.add("com.thoughtworks.xstream.annotations.XStreamAlias")
                        lines.add("@XStreamAlias(\"$elementName\")")
                    }

                    SerializationFramework.JAXB -> {
                        imports.add("javax.xml.bind.annotation.XmlAccessType")
                        imports.add("javax.xml.bind.annotation.XmlAccessorType")
                        imports.add("javax.xml.bind.annotation.XmlRootElement")
                        lines.add("@XmlRootElement(name = \"$elementName\")")
                        lines.add("@XmlAccessorType(XmlAccessType.FIELD)")
                    }

                    else -> Unit
                }
            }
            return lines
        }

        /** 该字段需要生成的序列化注解框架；key 与字段名不一致时生成前已校验至少选择一个框架。 */
        private fun annotationFrameworksFor(): Set<SerializationFramework> =
            config.serializationFrameworks

        private fun serializationAnnotationLines(
            rawKey: String,
            frameworks: Set<SerializationFramework>,
            imports: MutableSet<String>
        ): List<String> {
            if (frameworks.isEmpty()) {
                return emptyList()
            }
            val lines = ArrayList<String>()
            // Fastjson 与 Fastjson2 的注解简单名相同，同时选中时改用全限定名避免 import 冲突
            val fastjsonConflict =
                SerializationFramework.FASTJSON in frameworks &&
                    SerializationFramework.FASTJSON2 in frameworks
            frameworks.forEach { framework ->
                when (framework) {
                    SerializationFramework.JACKSON -> {
                        imports.add("com.fasterxml.jackson.annotation.JsonProperty")
                        lines.add("@JsonProperty(\"${escapeJavaString(rawKey)}\")")
                    }

                    SerializationFramework.GSON -> {
                        imports.add("com.google.gson.annotations.SerializedName")
                        lines.add("@SerializedName(\"${escapeJavaString(rawKey)}\")")
                    }

                    SerializationFramework.FASTJSON -> {
                        if (fastjsonConflict) {
                            lines.add(
                                "@com.alibaba.fastjson.annotation.JSONField(name = \"${escapeJavaString(rawKey)}\")"
                            )
                        } else {
                            imports.add("com.alibaba.fastjson.annotation.JSONField")
                            lines.add("@JSONField(name = \"${escapeJavaString(rawKey)}\")")
                        }
                    }

                    SerializationFramework.FASTJSON2 -> {
                        if (fastjsonConflict) {
                            lines.add(
                                "@com.alibaba.fastjson2.annotation.JSONField(name = \"${escapeJavaString(rawKey)}\")"
                            )
                        } else {
                            imports.add("com.alibaba.fastjson2.annotation.JSONField")
                            lines.add("@JSONField(name = \"${escapeJavaString(rawKey)}\")")
                        }
                    }

                    SerializationFramework.JACKSON_XML -> {
                        imports.add("com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty")
                        when {
                            rawKey.startsWith("@") -> lines.add(
                                "@JacksonXmlProperty(localName = \"${escapeJavaString(rawKey.substring(1))}\", isAttribute = true)"
                            )

                            rawKey == "#text" -> {
                                imports.add("com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlText")
                                lines.add("@JacksonXmlText")
                            }

                            else -> lines.add("@JacksonXmlProperty(localName = \"${escapeJavaString(rawKey)}\")")
                        }
                    }

                    SerializationFramework.XSTREAM -> {
                        imports.add("com.thoughtworks.xstream.annotations.XStreamAlias")
                        if (rawKey.startsWith("@")) {
                            imports.add("com.thoughtworks.xstream.annotations.XStreamAsAttribute")
                            lines.add("@XStreamAsAttribute")
                            lines.add("@XStreamAlias(\"${escapeJavaString(rawKey.substring(1))}\")")
                        } else {
                            lines.add("@XStreamAlias(\"${escapeJavaString(rawKey)}\")")
                        }
                    }

                    SerializationFramework.JAXB -> when {
                        rawKey.startsWith("@") -> {
                            imports.add("javax.xml.bind.annotation.XmlAttribute")
                            lines.add("@XmlAttribute(name = \"${escapeJavaString(rawKey.substring(1))}\")")
                        }

                        rawKey == "#text" -> {
                            imports.add("javax.xml.bind.annotation.XmlValue")
                            lines.add("@XmlValue")
                        }

                        else -> {
                            imports.add("javax.xml.bind.annotation.XmlElement")
                            lines.add("@XmlElement(name = \"${escapeJavaString(rawKey)}\")")
                        }
                    }
                }
            }
            return lines
        }

        private fun getterName(fieldName: String): String =
            "get" + EntityJavaNames.capitalizeFirst(fieldName)

        private fun setterName(fieldName: String): String =
            "set" + EntityJavaNames.capitalizeFirst(fieldName)

        private fun lowerFirst(text: String): String {
            if (text.isEmpty()) {
                return text
            }
            return text[0].lowercaseChar() + text.substring(1)
        }

        /** 字段样例值展示：压缩成单行并截断，避免大对象把注释撑爆。 */
        private fun sampleText(sample: JsonElement): String {
            if (sample is JsonNull) {
                return "null"
            }
            val text = sample.toString().replace(Regex("\\s+"), " ").trim()
            return if (text.length > 100) text.substring(0, 100) + "..." else text
        }

        private fun javadocEscape(text: String): String = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("*/", "*&#47;")

        private fun escapeJavaString(text: String): String = buildString(text.length + 8) {
            for (char in text) {
                when (char) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    else -> if (char < ' ') {
                        append("\\u").append(String.format(Locale.ROOT, "%04X", char.code))
                    } else {
                        append(char)
                    }
                }
            }
        }
    }
}
