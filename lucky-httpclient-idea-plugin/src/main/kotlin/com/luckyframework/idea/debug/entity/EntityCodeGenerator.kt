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
    SEPARATE_CLASS("Separate files"),

    /**
     * 泛型包装类：把响应里的信封结构（如 `code`/`message`/`data`）抽成可复用的
     * `BaseResult<T>`，`data` 等对象字段单独生成数据类并作为类型实参，每个类一个文件。
     */
    GENERIC_WRAPPER("Generic wrapper class (BaseResult<T>)");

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

/**
 * Lombok 注解里 `access` 属性可选的访问级别，映射到 `lombok.AccessLevel` 常量。
 *
 * [label] 用于设置界面展示，[expression] 是写进生成代码的枚举引用。
 */
internal enum class LombokAccessLevel(val label: String, val expression: String) {
    PUBLIC("public", "AccessLevel.PUBLIC"),
    PROTECTED("protected", "AccessLevel.PROTECTED"),
    PACKAGE("package", "AccessLevel.PACKAGE"),
    PRIVATE("private", "AccessLevel.PRIVATE"),
    MODULE("module", "AccessLevel.MODULE"),
    NONE("none", "AccessLevel.NONE")
}

/**
 * 单个 Lombok 注解的可配置属性。
 *
 * 全部取默认值时表示沿用 Lombok 自身默认，不往生成的注解里写任何属性；各字段
 * 只对对应的注解生效（见 [EntityCodeGenerator] 的属性拼接），无关字段留默认即可。
 * exclude / ofFields 按生成类 id 分别配置（[excludeByClass]/[ofFieldsByClass]），
 * 避免把只存在于某个类的字段写到其它类的注解上导致 Lombok “no such property”。
 */
internal data class LombokAttributeSettings(
    val callSuper: Boolean = false,
    /** 按生成类 id 分组的 exclude 字段名列表。 */
    val excludeByClass: Map<Int, List<String>> = emptyMap(),
    /** 按生成类 id 分组的 ofFields 字段名列表。 */
    val ofFieldsByClass: Map<Int, List<String>> = emptyMap(),
    val includeFieldNames: Boolean = false,
    val doNotUseGetters: Boolean = false,
    val onlyExplicitlyIncluded: Boolean = false,
    val access: LombokAccessLevel? = null,
    val toBuilder: Boolean = false,
    val builderMethodName: String = "",
    val buildMethodName: String = "",
    val staticConstructor: String = ""
) {

    /** 指定生成类的 exclude 字段名；未配置时为空。 */
    fun excludeFor(classId: Int): List<String> = excludeByClass[classId].orEmpty()

    /** 指定生成类的 ofFields 字段名；未配置时为空。 */
    fun ofFieldsFor(classId: Int): List<String> = ofFieldsByClass[classId].orEmpty()

    /** 是否全部为默认值（等价于未做任何属性设置）。 */
    val isBlank: Boolean get() = this == DEFAULT

    companion object {
        val DEFAULT = LombokAttributeSettings()
    }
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

/** 单个生成类的覆盖配置；null 或空字符串表示沿用默认（主类配置或自动分配的类名）。 */
internal data class EntityClassOverride(
    val className: String? = null,
    val packageName: String? = null,
    val moduleName: String? = null,
    /** 该类继承的父类全限定名；null 表示不继承。 */
    val superClassName: String? = null,
    /** 该类实现的接口全限定名列表，保持添加顺序。 */
    val interfaceNames: List<String> = emptyList()
)

/** 一个生成类的描述信息；id 为稳定下标（主类为 0，其余按数据树遍历顺序）。 */
internal data class GeneratedClassDescriptor(
    val id: Int,
    val name: String,
    val packageName: String,
    val moduleName: String,
    val isRoot: Boolean,
    /** 该类按当前命名策略生成的字段名（供 Lombok exclude/ofFields 逐类勾选候选）。 */
    val fieldNames: List<String> = emptyList(),
    /** 泛型包装模式下的外层包装类；其余模式恒为 false。 */
    val isWrapper: Boolean = false
)

/** 实体类生成配置；由弹窗收集后交给 [EntityCodeGenerator]。 */
internal data class EntityGenerationConfig(
    val packageName: String,
    val className: String,
    val nestedMode: NestedClassMode = NestedClassMode.INNER_CLASS,
    val useLombok: Boolean = true,
    val lombokAnnotations: Set<LombokAnnotation> = setOf(LombokAnnotation.DATA),
    /** 各 Lombok 注解的属性设置；缺省或 [LombokAttributeSettings.isBlank] 表示沿用默认。 */
    val lombokAttributes: Map<LombokAnnotation, LombokAttributeSettings> = emptyMap(),
    val serializationFrameworks: Set<SerializationFramework> = emptySet(),
    val fieldNamingStrategy: FieldNamingStrategy = FieldNamingStrategy.SAME_AS_DATA,
    val sourceDescription: String = "",
    /** 根实体类继承的父类全限定名；null 表示不继承。 */
    val superClassName: String? = null,
    /** 根实体类实现的接口全限定名列表。 */
    val interfaceNames: List<String> = emptyList(),
    /** 生成目标模块名；空字符串表示当前接口所在模块。 */
    val moduleName: String = "",
    /** 按类 id（0 为主类）给出的类名/包名/模块覆盖；未提供的类沿用默认。 */
    val classOverrides: Map<Int, EntityClassOverride> = emptyMap(),
    /** 泛型包装模式下外层包装类的默认类名；可在类选择下拉框里按类覆盖改名。 */
    val wrapperClassName: String = "BaseResult"
) {

    /** 实体类的全限定名。 */
    val qualifiedName: String
        get() = if (packageName.isBlank()) className else "$packageName.$className"

    /** 包装类的实际类名；空白时回退默认名。 */
    val effectiveWrapperClassName: String
        get() = wrapperClassName.trim().ifEmpty { EntityCodeGenerator.DEFAULT_WRAPPER_CLASS_NAME }
}

/**
 * 泛型包装模式下接口返回值应有的形态。
 *
 * [wrapperQualifiedName] 与 [argumentText] 用于替换方法返回值（类型实参已是全限定名，
 * 数据字段为数组时形如 `java.util.List<com.x.ItemResponse>`），[displayText] 是提示与
 * 通知里使用的简单名形式。
 */
internal data class GenericReturnType(
    val wrapperQualifiedName: String,
    val wrapperName: String,
    val argumentText: String,
    val displayText: String,
    /** 被替换成类型形参的原始字段名（如 `data`），仅用于界面提示。 */
    val argumentSourceField: String
)

/** 一个待写入磁盘的 Java 源文件。 */
internal data class GeneratedJavaFile(
    val packageName: String,
    val className: String,
    val content: String,
    /** 该文件所属的目标模块名；空字符串表示使用生成配置中的默认模块。 */
    val moduleName: String = "",
    /** 该文件包含的生成类 id（单文件模式包含全部类，独立文件模式只有当前类）。 */
    val classIds: List<Int> = emptyList()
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
    val rootClassName: String,
    /** 全部生成类的描述信息，按稳定 id 排序（主类在首位）。 */
    val classes: List<GeneratedClassDescriptor> = emptyList(),
    /** 泛型包装模式的返回值形态；其余模式为 null。 */
    val genericReturnType: GenericReturnType? = null
) {

    /** 替换返回值后的展示文本（简单类名形式），供提示与通知复用。 */
    fun returnTypeDisplay(): String {
        val base = genericReturnType?.displayText ?: rootClassName
        return if (rootIsArray) "List<$base>" else base
    }
}

/** 数据无法生成实体类时抛出，由服务层转成用户提示。 */
internal class EntityGenerationException(message: String) : RuntimeException(message)

/** 静态映射分析里一个无法与数据 key 对应的字段。 */
internal data class FieldMappingIssue(
    /** 字段在数据中的路径（如 `AIGC.Label`）。 */
    val path: String,
    /** JSON 里的原始 key。 */
    val rawKey: String,
    /** 生成的 Java 字段名。 */
    val fieldName: String,
    /** 该框架实际用来匹配的属性名（与 [rawKey] 不同即映射失败）。 */
    val effectiveName: String
)

/** 一次序列化映射静态分析的结果。 */
internal data class EntityMappingReport(
    /** 本次分析采用的序列化框架。 */
    val framework: SerializationFramework,
    /** true 表示未选择框架，按运行期默认（Jackson）规则分析。 */
    val usedRuntimeDefault: Boolean,
    /** 参与分析的字段总数（含嵌套对象）。 */
    val totalFields: Int,
    /** 映射失败的字段。 */
    val issues: List<FieldMappingIssue>
) {

    val ok: Boolean get() = issues.isEmpty()
}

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
 * 生成分三步：先从数据推断结构（合并数组元素的字段并集与类型）→ 合并属性相同或存在
 * 包含关系的对象类并分配合法且不冲突的类名 → 输出单文件静态内部类、每类一个文件，
 * 或把信封结构抽成 `BaseResult<T>` 包装类加独立数据类。
 * 生成过程完全基于 [JsonElement]，不依赖 PSI，便于单元测试与弹窗实时预览。
 */
internal object EntityCodeGenerator {

    private val INT_MIN = BigInteger.valueOf(Int.MIN_VALUE.toLong())
    private val INT_MAX = BigInteger.valueOf(Int.MAX_VALUE.toLong())
    private val LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE)
    private val LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE)

    /** 字段名与数据 key 不一致但没有选择序列化框架时的错误提示。 */
    const val SERIALIZATION_FRAMEWORK_REQUIRED =
        "Serialization framework must be selected when field names differ from data keys."

    /** 存在首字母大写字段（Jackson 等 getter 驱动框架无法通过命名映射）但未选择序列化框架时的提示。 */
    const val UPPERCASE_FIELD_FRAMEWORK_REQUIRED =
        "Serialization framework must be selected because some field names start with an uppercase letter " +
            "(such as \"Label\"), which Jackson cannot map through getter/setter naming."

    /** 泛型包装模式下包装类的默认类名。 */
    const val DEFAULT_WRAPPER_CLASS_NAME = "BaseResult"

    /** 泛型包装模式下包装类声明的类型形参名。 */
    const val TYPE_VARIABLE = "T"

    /** 响应里没有对象字段可供泛型包装时的错误提示。 */
    const val GENERIC_WRAPPER_FIELD_REQUIRED =
        "Generic wrapper mode needs an object field (such as \"data\") to replace with the type parameter."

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
     * 泛型包装模式下主类槽位属于数据体类，信封结构另生成一个 `BaseResult<T>` 包装类，
     * 返回值形态由 [EntityGenerationOutcome.genericReturnType] 描述。
     */
    fun generate(root: JsonElement, config: EntityGenerationConfig): EntityGenerationOutcome {
        val (rootNode, rootIsArray) = buildRoot(root)
        if (config.serializationFrameworks.isEmpty()) {
            val strategy = config.fieldNamingStrategy
            val message = when {
                hasFieldNameMismatch(rootNode, strategy) -> SERIALIZATION_FRAMEWORK_REQUIRED
                hasUppercaseFieldNames(rootNode, strategy) -> UPPERCASE_FIELD_FRAMEWORK_REQUIRED
                else -> null
            }
            if (message != null) {
                throw EntityGenerationException(message)
            }
        }
        val namer = ClassNamer()
        val split = if (config.nestedMode == NestedClassMode.GENERIC_WRAPPER) {
            GenericSplit.of(rootNode)
        } else {
            null
        }
        if (split == null) {
            namer.registerRoot(rootNode, config.className)
        } else {
            namer.registerGenericRoots(
                split.payloadNode,
                config.className,
                split.wrapperNode,
                config.effectiveWrapperClassName
            )
        }
        val renderer = JavaRenderer(config, namer)
        val files = renderer.render()
        return EntityGenerationOutcome(
            files,
            rootIsArray,
            config.className,
            renderer.classDescriptors,
            split?.let { renderer.genericReturnType(it) }
        )
    }

    /** 按字段命名规范生成的字段名是否与原始数据 key 不一致（含嵌套对象）。 */
    fun hasFieldNameMismatch(root: JsonElement, strategy: FieldNamingStrategy): Boolean {
        val (rootNode, _) = buildRoot(root)
        return hasFieldNameMismatch(rootNode, strategy)
    }

    /**
     * 是否存在首字母大写的生成字段名（含嵌套对象）。
     *
     * 这类 key（如 `Label`、`AIGC`、`ID`）无法通过 getter/setter 命名让 Jackson 正确映射，
     * 必须选择序列化框架补充注解；与 key 是否改写无关，故不同于 [hasFieldNameMismatch]。
     */
    fun hasUppercaseFieldNames(root: JsonElement, strategy: FieldNamingStrategy): Boolean {
        val (rootNode, _) = buildRoot(root)
        return hasUppercaseFieldNames(rootNode, strategy)
    }

    /** 未选择序列化框架时，当前数据是否必须要求选择框架（字段名不一致或首字母大写）。 */
    fun needsSerializationFramework(root: JsonElement, strategy: FieldNamingStrategy): Boolean =
        hasFieldNameMismatch(root, strategy) || hasUppercaseFieldNames(root, strategy)

    // ===== 访问器命名（生成器与映射分析共用，保证单一事实来源） =====

    /**
     * 按 JavaBean 规范推导 getter/setter 的方法名后缀。
     *
     * JavaBean 内省（`java.beans.Introspector.decapitalize`）从 `getXxx` 反推属性名的规则是：
     * 若前两个字符都大写则原样保留（`getID` → `ID`），否则首字母转小写（`getLabel` → `label`）。
     * 为使内省得到的属性名与字段名一致：
     * - 字段首字母小写且次字母大写（如 `iPhone`）：不能大写首字母（否则 `getIPhone` 会被
     *   反推为 `IPhone`），保持原样生成 `getiPhone` → 反推 `iPhone` 与字段一致。
     * - 其余情况（普通驼峰、`isWord`、`ID` 等）：首字母大写即可正确往返。
     */
    internal fun beanSuffix(fieldName: String): String {
        if (fieldName.length >= 2 && fieldName[0].isLowerCase() && fieldName[1].isUpperCase()) {
            return fieldName
        }
        return EntityJavaNames.capitalizeFirst(fieldName)
    }

    internal fun getterName(fieldName: String): String = "get" + beanSuffix(fieldName)

    internal fun setterName(fieldName: String): String = "set" + beanSuffix(fieldName)

    /**
     * 字段是否需要生成显式 getter/setter。
     *
     * 仅针对 Jackson（默认 legacy 命名）会因 Lombok 生成的方法名而推导错误、但可以通过
     * 显式 JavaBean 访问器修正、且无需任何序列化注解的两类字段：
     * 1. Boolean 且名为 `isXxx`（如 `isWord`）：Lombok 生成 `isWord()`，Jackson 得到属性
     *    `word`；显式 `getIsWord()` 才能得到属性 `isWord`。
     * 2. 首字母小写但次字母大写（如 `tSpeakUrl`、`iPhone`）：Lombok 生成 `getTSpeakUrl()`，
     *    Jackson 得到 `tspeakUrl`；显式 `gettSpeakUrl()` 才能得到属性 `tSpeakUrl`。
     *
     * 首字母大写的字段（如 `Label`、`AIGC`、`ID`）无法通过任何 getter 命名修正（Jackson
     * 会把开头连续大写字母全部小写：`getLabel`→`label`、`getAIGC`→`aigc`），不在此生成
     * 无效的显式访问器；这类数据必须选择序列化框架才能正确映射。
     */
    internal fun needsExplicitAccessor(fieldName: String, typeText: String): Boolean {
        if (fieldName.length < 2) {
            return false
        }
        val booleanIsPrefix = typeText == "Boolean" &&
            fieldName.startsWith("is") && fieldName[2].isUpperCase()
        val lowerThenUpper = fieldName[0].isLowerCase() && fieldName[1].isUpperCase()
        return booleanIsPrefix || lowerThenUpper
    }

    // ===== 序列化映射静态分析（“测试”按钮） =====

    /**
     * 静态分析：按当前所选序列化框架的映射规则，预测生成的实体类能否与数据正确往返。
     *
     * 已选择框架时每个字段都会带上该框架注解（值等于原始 key），映射必然一致；未选择
     * 框架时按运行期默认的 Jackson getter 命名规则（[jacksonLegacyProperty]）推导属性名，
     * 报告无法与数据 key 对应的字段。分析复用生成器的 [beanSuffix] / [needsExplicitAccessor]，
     * 与 renderClass 实际生成的访问器保持一致，因此预测结果与生成的代码不会偏离。
     */
    fun analyzeMapping(root: JsonElement, config: EntityGenerationConfig): EntityMappingReport {
        val (rootNode, _) = buildRoot(root)
        val selected = config.serializationFrameworks
        val framework = selected.firstOrNull() ?: SerializationFramework.JACKSON
        val annotated = selected.isNotEmpty()
        val issues = ArrayList<FieldMappingIssue>()
        val counter = intArrayOf(0)
        collectMapping(rootNode, "", framework, config, annotated, issues, counter)
        return EntityMappingReport(framework, !annotated, counter[0], issues)
    }

    private fun collectMapping(
        node: ObjectNode,
        path: String,
        framework: SerializationFramework,
        config: EntityGenerationConfig,
        annotated: Boolean,
        issues: MutableList<FieldMappingIssue>,
        counter: IntArray
    ) {
        val usedNames = HashSet<String>()
        for (field in node.fields) {
            val fieldName = uniqueFieldName(
                EntityJavaNames.fieldName(field.rawKey, config.fieldNamingStrategy),
                usedNames
            )
            usedNames.add(fieldName)
            counter[0]++
            val childPath = if (path.isEmpty()) field.rawKey else "$path.${field.rawKey}"
            val effective = effectiveSerializedKey(field, fieldName, framework, annotated, config)
            if (effective != field.rawKey) {
                issues.add(FieldMappingIssue(childPath, field.rawKey, fieldName, effective))
            }
            val nested = nestedObjectOf(field.type)
            if (nested != null) {
                collectMapping(nested, childPath, framework, config, annotated, issues, counter)
            }
        }
    }

    /** 该字段在指定框架下实际用于匹配 JSON 的属性名。 */
    private fun effectiveSerializedKey(
        field: FieldNode,
        fieldName: String,
        framework: SerializationFramework,
        annotated: Boolean,
        config: EntityGenerationConfig
    ): String {
        if (annotated) {
            return field.rawKey
        }
        return when (framework) {
            SerializationFramework.GSON -> fieldName
            SerializationFramework.JACKSON ->
                jacksonLegacyProperty(jacksonGetterBase(field, fieldName, config))
            else -> fieldName
        }
    }

    /** 生成代码里该字段实际存在的 getter 去前缀后的名字（Lombok 或显式访问器）。 */
    private fun jacksonGetterBase(
        field: FieldNode,
        fieldName: String,
        config: EntityGenerationConfig
    ): String {
        val typeText = if (field.type is ScalarNode &&
            (field.type as ScalarNode).kind == ScalarKind.BOOLEAN
        ) {
            "Boolean"
        } else {
            ""
        }
        val lombokGetter = config.useLombok &&
            (LombokAnnotation.DATA in config.lombokAnnotations ||
                LombokAnnotation.GETTER in config.lombokAnnotations)
        return if (!lombokGetter || needsExplicitAccessor(fieldName, typeText)) {
            beanSuffix(fieldName)
        } else {
            EntityJavaNames.capitalizeFirst(fieldName)
        }
    }

    /**
     * 复刻 Jackson 默认 legacy 命名（`BeanUtil.legacyManglePropertyName`）：
     * 从 getter 去前缀后的名字开头，把连续的大写字母全部小写，直到遇到第一个小写字母为止。
     */
    private fun jacksonLegacyProperty(base: String): String {
        if (base.isEmpty()) {
            return base
        }
        val first = base[0]
        val lowered = first.lowercaseChar()
        if (first == lowered) {
            return base
        }
        val sb = StringBuilder(base.length)
        sb.append(lowered)
        for (index in 1 until base.length) {
            val char = base[index]
            val lower = char.lowercaseChar()
            if (char == lower) {
                sb.append(base, index, base.length)
                break
            }
            sb.append(lower)
        }
        return sb.toString()
    }

    private fun hasUppercaseFieldNames(node: ObjectNode, strategy: FieldNamingStrategy): Boolean {
        val usedNames = HashSet<String>()
        for (field in node.fields) {
            val name = uniqueFieldName(
                EntityJavaNames.fieldName(field.rawKey, strategy),
                usedNames
            )
            usedNames.add(name)
            if (name.isNotEmpty() && name[0].isUpperCase()) {
                return true
            }
            val nested = nestedObjectOf(field.type)
            if (nested != null && hasUppercaseFieldNames(nested, strategy)) {
                return true
            }
        }
        return false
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
        is TypeVarNode -> null
    }

    /**
     * 泛型包装模式下的信封拆分结果。
     *
     * [payloadNode] 是升为主类的对象字段（数据体），[wrapperNode] 是原根对象把该字段
     * 换成类型形参后的包装结构，[payloadIsList] 标记该字段原本是对象数组，
     * [payloadFieldKey] 是该字段在数据里的原始 key。
     */
    private class GenericSplit(
        val payloadNode: ObjectNode,
        val wrapperNode: ObjectNode,
        val payloadIsList: Boolean,
        val payloadFieldKey: String
    ) {

        companion object {

            /** 取第一个含对象的字段作为类型实参；没有对象字段时无法泛型化。 */
            fun of(rootNode: ObjectNode): GenericSplit {
                val index = rootNode.fields.indexOfFirst { nestedObjectOf(it.type) != null }
                if (index < 0) {
                    throw EntityGenerationException(GENERIC_WRAPPER_FIELD_REQUIRED)
                }
                val target = rootNode.fields[index]
                val payloadNode = nestedObjectOf(target.type)!!
                val payloadIsList = target.type is ArrayNode
                val typeVar: TypeNode = if (payloadIsList) {
                    ArrayNode(TypeVarNode(TYPE_VARIABLE))
                } else {
                    TypeVarNode(TYPE_VARIABLE)
                }
                val wrapperFields = rootNode.fields.mapIndexed { position, field ->
                    if (position == index) field.copy(type = typeVar) else field
                }
                return GenericSplit(
                    payloadNode,
                    ObjectNode(wrapperFields),
                    payloadIsList,
                    target.rawKey
                )
            }
        }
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

    /** 泛型包装模式下包装类字段引用的类型形参（渲染为 `T`）。 */
    private data class TypeVarNode(val name: String) : TypeNode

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
        is TypeVarNode -> "TYPE_VAR:${node.name}"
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
        is TypeVarNode -> null
    }

    // ===== 类名分配与结构合并 =====

    private enum class MergeRelation {
        NONE,
        EQUAL,
        LEFT_CONTAINS_RIGHT,
        RIGHT_CONTAINS_LEFT
    }

    /** 按对象身份比较的节点对，用于递归结构比较时避免循环引用。 */
    private class NodePair(private val left: ObjectNode, private val right: ObjectNode) {
        override fun equals(other: Any?): Boolean =
            other is NodePair && other.left === left && other.right === right

        override fun hashCode(): Int =
            31 * System.identityHashCode(left) + System.identityHashCode(right)
    }

    private class ClassNamer {

        /** 类名 → 对象节点，插入顺序即独立文件模式的输出顺序（根类最先）。 */
        val named = LinkedHashMap<String, ObjectNode>()

        private val nameByNode = IdentityHashMap<ObjectNode, String>()

        /** 被合并类的别名：旧类名 → 保留类名（可级联）。 */
        private val mergedAliases = HashMap<String, String>()

        /** 合并后保留的类名 → 代表结构节点（包含关系保留超集节点）。 */
        private val retainedNodes = HashMap<String, ObjectNode>()

        /** 泛型包装模式下包装类分配到的类名；其余模式为 null。 */
        var wrapperName: String? = null
            private set

        fun registerRoot(root: ObjectNode, rootName: String) {
            named[rootName] = root
            nameByNode[root] = rootName
            nameChildren(root, rootName)
            mergeCompatibleClasses(rootName)
        }

        /**
         * 泛型包装模式下同时登记数据类与包装类。
         *
         * 数据类占用主类槽位（id 0、沿用弹窗里输入的类名），包装类紧随其后，保证类
         * 选择下拉框里第二个就是它；两者的子对象各自递归命名。
         */
        fun registerGenericRoots(
            payload: ObjectNode,
            payloadName: String,
            wrapper: ObjectNode,
            wrapperClassName: String
        ) {
            named[payloadName] = payload
            nameByNode[payload] = payloadName
            val resolved = if (named.containsKey(wrapperClassName) ||
                EntityJavaNames.isReservedTypeName(wrapperClassName)
            ) {
                ensureNamed(wrapper, wrapperClassName, payloadName)
            } else {
                named[wrapperClassName] = wrapper
                nameByNode[wrapper] = wrapperClassName
                wrapperClassName
            }
            wrapperName = resolved
            nameChildren(wrapper, resolved)
            nameChildren(payload, payloadName)
            mergeCompatibleClasses(payloadName, resolved)
        }

        fun nameOf(node: ObjectNode): String {
            val raw = nameByNode[node] ?: "Object"
            return resolveClassName(raw)
        }

        private fun resolveClassName(name: String): String {
            var current = name
            while (true) {
                val next = mergedAliases[current] ?: return current
                current = next
            }
        }

        /**
         * 合并属性相同或存在包含关系的生成类。
         *
         * 属性相同（按原始 key 与递归类型判断，忽略字段顺序）保留先出现的类；一方属性包含
         * 另一方时保留属性更完整的超集类，被合并类的 type 引用通过别名统一指向保留类。
         * [protectedNames] 里的类不参与合并（主类与泛型包装类），避免接口返回类型与其他对象结构混用。
         */
        private fun mergeCompatibleClasses(vararg protectedNames: String) {
            val protectedClasses = protectedNames.toSet()
            val order = named.keys.toList()
            named.forEach { (name, node) -> retainedNodes[name] = node }
            while (true) {
                val active = order.filter { it in protectedClasses || resolveClassName(it) == it }
                var merged = false
                outer@ for (i in active.indices) {
                    val leftName = active[i]
                    if (leftName in protectedClasses) {
                        continue
                    }
                    val leftNode = retainedNodes[leftName] ?: continue
                    for (j in i + 1 until active.size) {
                        val rightName = active[j]
                        if (rightName in protectedClasses) {
                            continue
                        }
                        val rightNode = retainedNodes[rightName] ?: continue
                        when (compareClasses(leftNode, rightNode)) {
                            MergeRelation.EQUAL,
                            MergeRelation.LEFT_CONTAINS_RIGHT -> {
                                mergedAliases[rightName] = leftName
                                merged = true
                                break@outer
                            }

                            MergeRelation.RIGHT_CONTAINS_LEFT -> {
                                mergedAliases[leftName] = rightName
                                merged = true
                                break@outer
                            }

                            MergeRelation.NONE -> Unit
                        }
                    }
                }
                if (!merged) {
                    break
                }
            }
            val remaining = LinkedHashMap<String, ObjectNode>()
            order.forEach { name ->
                if (resolveClassName(name) == name) {
                    retainedNodes[name]?.let { remaining[name] = it }
                }
            }
            named.clear()
            named.putAll(remaining)
        }

        private fun compareClasses(left: ObjectNode, right: ObjectNode): MergeRelation =
            compareObjects(left, right, HashSet())

        private fun effectiveNode(node: ObjectNode): ObjectNode {
            val className = nameByNode[node] ?: return node
            return retainedNodes[resolveClassName(className)] ?: node
        }

        private fun compareObjects(
            left: ObjectNode,
            right: ObjectNode,
            visiting: MutableSet<NodePair>
        ): MergeRelation {
            val pair = NodePair(left, right)
            if (!visiting.add(pair)) {
                return MergeRelation.EQUAL
            }
            try {
                val leftFields = left.fields.associateBy { it.rawKey }
                val rightFields = right.fields.associateBy { it.rawKey }
                var leftContains = false
                var rightContains = false
                for (field in leftFields.values) {
                    val other = rightFields[field.rawKey]
                    if (other == null) {
                        leftContains = true
                        continue
                    }
                    when (compareTypes(field.type, other.type, visiting)) {
                        MergeRelation.NONE -> return MergeRelation.NONE
                        MergeRelation.EQUAL -> Unit
                        MergeRelation.LEFT_CONTAINS_RIGHT -> leftContains = true
                        MergeRelation.RIGHT_CONTAINS_LEFT -> rightContains = true
                    }
                }
                for (key in rightFields.keys) {
                    if (key !in leftFields) {
                        rightContains = true
                    }
                }
                return when {
                    leftContains && rightContains -> MergeRelation.NONE
                    leftContains -> MergeRelation.LEFT_CONTAINS_RIGHT
                    rightContains -> MergeRelation.RIGHT_CONTAINS_LEFT
                    else -> MergeRelation.EQUAL
                }
            } finally {
                visiting.remove(pair)
            }
        }

        private fun compareTypes(
            left: TypeNode,
            right: TypeNode,
            visiting: MutableSet<NodePair>
        ): MergeRelation = when {
            left is ScalarNode && right is ScalarNode ->
                if (left.kind == right.kind) MergeRelation.EQUAL else MergeRelation.NONE

            left is TypeVarNode && right is TypeVarNode ->
                if (left.name == right.name) MergeRelation.EQUAL else MergeRelation.NONE

            left is ArrayNode && right is ArrayNode ->
                compareTypes(left.element, right.element, visiting)

            left is ObjectNode && right is ObjectNode -> {
                val leftNode = effectiveNode(left)
                val rightNode = effectiveNode(right)
                if (leftNode === rightNode) {
                    MergeRelation.EQUAL
                } else {
                    compareObjects(leftNode, rightNode, visiting)
                }
            }

            else -> MergeRelation.NONE
        }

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
            is TypeVarNode -> null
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

    private data class ResolvedClass(
        val id: Int,
        val node: ObjectNode,
        val canonicalName: String,
        val name: String,
        val packageName: String,
        val moduleName: String,
        val isRoot: Boolean,
        val superClassName: String?,
        val interfaceNames: List<String>,
        /** 泛型包装模式下的外层包装类（带类型形参）。 */
        val isWrapper: Boolean = false
    ) {

        /** 当前文件的类型引用形式：同包用简单名，否则补 import。 */
        val qualifiedName: String
            get() = if (packageName.isBlank()) name else "$packageName.$name"
    }

    private class JavaRenderer(
        private val config: EntityGenerationConfig,
        private val namer: ClassNamer
    ) {

        private val resolvedClasses: List<ResolvedClass>
        private val resolvedByCanonical: Map<String, ResolvedClass>

        init {
            val separate = config.nestedMode != NestedClassMode.INNER_CLASS
            val wrapperCanonical = namer.wrapperName
            resolvedClasses = namer.named.entries.mapIndexed { id, entry ->
                val isRoot = id == 0
                val canonicalName = entry.key
                val override = config.classOverrides[id]
                val overrideName = override?.className?.trim()?.takeIf { it.isNotEmpty() }
                val name = when {
                    isRoot -> config.className
                    overrideName != null -> overrideName
                    else -> canonicalName
                }
                // 内部类模式所有类与主类共享包名与模块；独立类模式支持逐类覆盖
                val packageName = if (isRoot || !separate) {
                    config.packageName
                } else {
                    override?.packageName?.trim()?.takeIf { it.isNotEmpty() } ?: config.packageName
                }
                val moduleName = if (isRoot || !separate) {
                    config.moduleName
                } else {
                    override?.moduleName?.trim()?.takeIf { it.isNotEmpty() } ?: config.moduleName
                }
                // 主类沿用配置级继承；非主类按类覆盖各自的继承配置
                val superClassName = if (isRoot) {
                    config.superClassName?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    override?.superClassName?.trim()?.takeIf { it.isNotEmpty() }
                }
                val interfaceNames = if (isRoot) {
                    config.interfaceNames
                } else {
                    override?.interfaceNames.orEmpty()
                }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                ResolvedClass(
                    id,
                    entry.value,
                    canonicalName,
                    name,
                    packageName,
                    moduleName,
                    isRoot,
                    superClassName,
                    interfaceNames,
                    !isRoot && canonicalName == wrapperCanonical
                )
            }
            resolvedByCanonical = resolvedClasses.associateBy { it.canonicalName }
        }

        val classDescriptors: List<GeneratedClassDescriptor>
            get() = resolvedClasses.map {
                GeneratedClassDescriptor(
                    it.id,
                    it.name,
                    it.packageName,
                    it.moduleName,
                    it.isRoot,
                    fieldNamesOf(it.node),
                    it.isWrapper
                )
            }

        /**
         * 泛型包装模式下接口返回值应有的形态：`BaseResult<数据类>`。
         *
         * 数据字段原本是对象数组时，类型实参写成 `java.util.List<数据类>`。
         */
        fun genericReturnType(split: GenericSplit): GenericReturnType? {
            val wrapper = resolvedClasses.firstOrNull { it.isWrapper } ?: return null
            val payload = resolvedClasses.firstOrNull { it.isRoot } ?: return null
            val payloadQualifiedName = payload.qualifiedName
            val argumentText = if (split.payloadIsList) {
                "java.util.List<$payloadQualifiedName>"
            } else {
                payloadQualifiedName
            }
            val argumentDisplay = if (split.payloadIsList) {
                "List<${payload.name}>"
            } else {
                payload.name
            }
            return GenericReturnType(
                wrapperQualifiedName = wrapper.qualifiedName,
                wrapperName = wrapper.name,
                argumentText = argumentText,
                displayText = "${wrapper.name}<$argumentDisplay>",
                argumentSourceField = split.payloadFieldKey
            )
        }

        /** 按当前命名策略计算某个类节点的字段名（与 renderClass 里的去重规则一致）。 */
        private fun fieldNamesOf(node: ObjectNode): List<String> {
            val used = HashSet<String>()
            return node.fields.map { field ->
                val name = uniqueFieldName(
                    EntityJavaNames.fieldName(field.rawKey, config.fieldNamingStrategy),
                    used
                )
                used.add(name)
                name
            }
        }

        fun render(): List<GeneratedJavaFile> = when (config.nestedMode) {
            NestedClassMode.INNER_CLASS -> listOf(renderSingleFile())
            NestedClassMode.SEPARATE_CLASS, NestedClassMode.GENERIC_WRAPPER -> renderSeparateFiles()
        }

        private fun renderSingleFile(): GeneratedJavaFile {
            val imports = sortedSetOf<String>()
            val root = resolvedClasses.first()
            val nestedClasses = resolvedClasses.drop(1)
            val rootText = renderClass(
                node = root.node,
                name = root.name,
                depth = 0,
                nested = false,
                isRoot = true,
                imports = imports,
                currentPackage = root.packageName,
                superClassName = root.superClassName,
                interfaceNames = root.interfaceNames,
                classId = root.id,
                inlineNested = nestedClasses
            )
            return GeneratedJavaFile(
                packageName = root.packageName,
                className = root.name,
                content = composeFile(root.packageName, rootText, imports),
                moduleName = root.moduleName,
                classIds = resolvedClasses.map { it.id }
            )
        }

        private fun renderSeparateFiles(): List<GeneratedJavaFile> =
            resolvedClasses.map { resolved ->
                val imports = sortedSetOf<String>()
                val classText = renderClass(
                    node = resolved.node,
                    name = resolved.name,
                    depth = 0,
                    nested = false,
                    isRoot = resolved.isRoot,
                    imports = imports,
                    currentPackage = resolved.packageName,
                    superClassName = resolved.superClassName,
                    interfaceNames = resolved.interfaceNames,
                    classId = resolved.id,
                    isWrapper = resolved.isWrapper
                )
                GeneratedJavaFile(
                    packageName = resolved.packageName,
                    className = resolved.name,
                    content = composeFile(resolved.packageName, classText, imports),
                    moduleName = resolved.moduleName,
                    classIds = listOf(resolved.id)
                )
            }

        private fun composeFile(
            packageName: String,
            classText: String,
            imports: Set<String>
        ): String = buildString {
            if (packageName.isNotBlank()) {
                append("package ").append(packageName).append(";\n\n")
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
            currentPackage: String,
            superClassName: String? = null,
            interfaceNames: List<String> = emptyList(),
            classId: Int = 0,
            inlineNested: List<ResolvedClass> = emptyList(),
            isWrapper: Boolean = false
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
                ResolvedField(field, fieldName, renderType(field.type, imports, currentPackage))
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
            // 未选序列化框架时，才需要为靠命名修正的字段（isXxx / 次字母大写）补显式访问器；
            // 一旦选了框架，每个字段都带 @JsonProperty 等注解，Jackson 按注解映射，
            // getter/setter 命名无所谓，Lombok @Data 生成的普通访问器即可，无需额外显式方法。
            val needsNamingFixAccessors = config.serializationFrameworks.isEmpty()
            if (!useGetter) {
                resolved.forEach { field -> methods.add(renderGetter(field, memberPad)) }
            } else {
                // Lombok 模式：仅在未选框架时，对 Boolean 类型的 isXxx、以及首字母小写次字母
                // 大写（如 tSpeakUrl）的字段补显式 getter，避免 Lombok 生成的 isWord()/getTSpeakUrl()
                // 被 Jackson 推断为 word/tspeakUrl 导致属性不匹配。
                resolved.filter { needsNamingFixAccessors && needsExplicitAccessor(it.name, it.typeText) }
                    .forEach { field -> methods.add(renderGetter(field, memberPad)) }
            }
            if (!useSetter) {
                resolved.forEach { field -> methods.add(renderSetter(field, memberPad)) }
            } else {
                resolved.filter { needsNamingFixAccessors && needsExplicitAccessor(it.name, it.typeText) }
                    .forEach { field -> methods.add(renderSetter(field, memberPad)) }
            }
            if (!useToString) {
                methods.add(renderToString(name, resolved, memberPad))
            }
            if (methods.isNotEmpty()) {
                members.add(methods.joinToString("\n\n"))
            }
            // 单文件模式：其余类都作为根类的静态内部类平铺，彼此可直接按简单类名引用
            inlineNested.forEach { nestedClass ->
                members.add(
                    renderClass(
                        node = nestedClass.node,
                        name = nestedClass.name,
                        depth = depth + 1,
                        nested = true,
                        isRoot = false,
                        imports = imports,
                        currentPackage = currentPackage,
                        superClassName = nestedClass.superClassName,
                        interfaceNames = nestedClass.interfaceNames,
                        classId = nestedClass.id
                    )
                )
            }

            val builder = StringBuilder()
            // 对外类型（接口真正返回的那个类）才写来源注释与 XML 根注解；
            // 泛型包装模式下它是包装类而不是主类
            val isOuter = isWrapper ||
                (isRoot && config.nestedMode != NestedClassMode.GENERIC_WRAPPER)
            builder.append(renderClassJavadoc(pad, isOuter))
            val classAnnotations = ArrayList<String>()
            classAnnotations.addAll(lombokAnnotationLines(imports, classId))
            if (isOuter) {
                classAnnotations.addAll(rootXmlAnnotationLines(name, imports))
            }
            classAnnotations.forEach { builder.append(pad).append(it).append('\n') }
            val declaration = buildString {
                if (nested) {
                    append("public static class ").append(name)
                } else {
                    append("public class ").append(name)
                    if (isWrapper) {
                        append('<').append(TYPE_VARIABLE).append('>')
                    }
                }
                append(renderInheritance(superClassName, interfaceNames, imports, currentPackage))
                append(" {")
            }
            builder.append(pad).append(declaration).append('\n')
            if (members.isNotEmpty()) {
                builder.append(members.joinToString("\n\n")).append('\n')
            }
            builder.append(pad).append('}')
            return builder.toString()
        }

        /** 当前类的 extends / implements 子句；跨包类型自动补充 import 并改用简单名。 */
        private fun renderInheritance(
            superClassName: String?,
            interfaceNames: List<String>,
            imports: MutableSet<String>,
            currentPackage: String
        ): String = buildString {
            val superType = superClassName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { typeReference(it, imports, currentPackage) }
            if (superType != null) {
                append(" extends ").append(superType)
            }
            val interfaces = interfaceNames
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { typeReference(it, imports, currentPackage) }
            if (interfaces.isNotEmpty()) {
                append(" implements ").append(interfaces.joinToString(", "))
            }
        }

        /** 全限定名转为当前文件的类型引用：同包与 java.lang 不写 import，其余补 import 并取简单名。 */
        private fun typeReference(
            qualifiedName: String,
            imports: MutableSet<String>,
            currentPackage: String
        ): String {
            val lastDot = qualifiedName.lastIndexOf('.')
            if (lastDot <= 0) {
                return qualifiedName
            }
            val owner = qualifiedName.substring(0, lastDot)
            val simpleName = qualifiedName.substring(lastDot + 1)
            val samePackage = currentPackage.isNotBlank() && owner == currentPackage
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

        private fun renderType(
            type: TypeNode,
            imports: MutableSet<String>,
            currentPackage: String
        ): String = when (type) {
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
                "List<${renderType(type.element, imports, currentPackage)}>"
            }

            is TypeVarNode -> type.name

            is ObjectNode -> {
                val canonical = namer.nameOf(type)
                val target = resolvedByCanonical[canonical]
                if (target == null) {
                    canonical
                } else {
                    if (target.packageName.isNotBlank() && target.packageName != currentPackage) {
                        imports.add("${target.packageName}.${target.name}")
                    }
                    target.name
                }
            }
        }

        private fun lombokAnnotationLines(imports: MutableSet<String>, classId: Int): List<String> {
            if (!config.useLombok) {
                return emptyList()
            }
            return LombokAnnotation.entries
                .filter { it in config.lombokAnnotations }
                .map { annotation ->
                    imports.add(annotation.importPath)
                    val attributes =
                        lombokAttributeText(annotation, config.lombokAttributes[annotation], classId, imports)
                    if (attributes.isEmpty()) {
                        "@${annotation.annotationName}"
                    } else {
                        "@${annotation.annotationName}($attributes)"
                    }
                }
        }

        /**
         * 拼接单个 Lombok 注解的属性列表（不含外层括号）。
         *
         * 只写对该注解有效且非默认的项；exclude/ofFields 按 [classId] 取当前类的字段；
         * 用到 `access` 时顺带补充 `lombok.AccessLevel` 的 import。
         */
        private fun lombokAttributeText(
            annotation: LombokAnnotation,
            settings: LombokAttributeSettings?,
            classId: Int,
            imports: MutableSet<String>
        ): String {
            if (settings == null || settings.isBlank) {
                return ""
            }
            val parts = ArrayList<String>()
            when (annotation) {
                LombokAnnotation.GETTER, LombokAnnotation.SETTER -> {
                    settings.access?.let {
                        imports.add("lombok.AccessLevel")
                        parts.add("access = ${it.expression}")
                    }
                }

                LombokAnnotation.TO_STRING -> {
                    if (settings.includeFieldNames) {
                        parts.add("includeFieldNames = true")
                    }
                    if (settings.callSuper) {
                        parts.add("callSuper = true")
                    }
                    if (settings.doNotUseGetters) {
                        parts.add("doNotUseGetters = true")
                    }
                    lombokArrayAttribute("exclude", settings.excludeFor(classId))?.let { parts.add(it) }
                    lombokArrayAttribute("ofFields", settings.ofFieldsFor(classId))?.let { parts.add(it) }
                }

                LombokAnnotation.EQUALS_AND_HASH_CODE -> {
                    if (settings.callSuper) {
                        parts.add("callSuper = true")
                    }
                    if (settings.doNotUseGetters) {
                        parts.add("doNotUseGetters = true")
                    }
                    if (settings.onlyExplicitlyIncluded) {
                        parts.add("onlyExplicitlyIncluded = true")
                    }
                    lombokArrayAttribute("exclude", settings.excludeFor(classId))?.let { parts.add(it) }
                    lombokArrayAttribute("ofFields", settings.ofFieldsFor(classId))?.let { parts.add(it) }
                }

                LombokAnnotation.BUILDER -> {
                    if (settings.toBuilder) {
                        parts.add("toBuilder = true")
                    }
                    settings.builderMethodName.trim().takeIf { it.isNotEmpty() }?.let {
                        parts.add("builderMethodName = \"${escapeJavaString(it)}\"")
                    }
                    settings.buildMethodName.trim().takeIf { it.isNotEmpty() }?.let {
                        parts.add("buildMethodName = \"${escapeJavaString(it)}\"")
                    }
                }

                LombokAnnotation.NO_ARGS_CONSTRUCTOR, LombokAnnotation.ALL_ARGS_CONSTRUCTOR -> {
                    settings.access?.let {
                        imports.add("lombok.AccessLevel")
                        parts.add("access = ${it.expression}")
                    }
                    settings.staticConstructor.trim().takeIf { it.isNotEmpty() }?.let {
                        parts.add("staticConstructor = \"${escapeJavaString(it)}\"")
                    }
                }

                LombokAnnotation.DATA -> Unit
            }
            return parts.joinToString(", ")
        }

        /** 把字段名列表渲染成 `name = {"a", "b"}`；为空时返回 null。 */
        private fun lombokArrayAttribute(name: String, values: List<String>): String? {
            val cleaned = values.map { it.trim() }.filter { it.isNotEmpty() }
            if (cleaned.isEmpty()) {
                return null
            }
            val items = cleaned.joinToString(", ") { "\"${escapeJavaString(it)}\"" }
            return "$name = {$items}"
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
