package com.luckyframework.idea.debug.invoke

/**
 * 方法参数（或对象字段）的调试元数据。
 *
 * typeName 是方法声明视角的擦除类型名（嵌套类用 `$` 连接），launcher 用它
 * 匹配运行期签名定位重载；继承方法在这里仍是父接口类型变量擦除后的 Object。
 * displayTypeName 是组件视角的擦除类型名，UI 展示用：继承方法会按组件类的
 * 类型实参展开（`BaseDBApi<User>` 的 `E` → `p.User`）。
 * genericTypeName 是带泛型实参的全限定名（嵌套类保持源码规范名），只用于代码骨架生成，
 * launcher 不认识它。
 * kind 决定表单控件与类型标签，CODE 表示需要在 Label 模式写 Java 代码
 * 构造实例（接口、抽象类），UNSUPPORTED 表示 P1 不支持的参数类型。
 * [fields] 让对象参数在表单里直接展开成字段输入框，[element]/[mapValue] 描述
 * 列表元素与 Map 值，[jsonCreatable] 决定 Json 模式是否可用；
 * [description] 来自 Javadoc 或文档注解。
 */
data class DebugParameter(
    val index: Int,
    val name: String,
    val typeName: String,
    val kind: DebugParameterKind,
    val enumConstants: List<String> = emptyList(),
    val required: Boolean = true,
    val unsupportedReason: String? = null,
    /** 参数/字段说明；没有文档时为 null。 */
    val description: String? = null,
    /** OBJECT 的可解析字段；为空表示按原始 JSON 编辑。 */
    val fields: List<DebugParameter> = emptyList(),
    /** LIST 的元素结构；元素类型无法解析时为 null。 */
    val element: DebugParameter? = null,
    /** 带泛型实参的全限定类型名，例如 `p.ResultHandler<p.Response>`；无泛型时等于 [typeName]。 */
    val genericTypeName: String = typeName,
    /**
     * 能否由 JSON 反序列化出实例。
     *
     * 参数自身、字段或元素类型缺少 Jackson 创建入口（无参构造、@JsonCreator、
     * record 等）时为 false：Json/Form 模式在 launcher 里构造实例必然失败，
     * 默认改用 Label 模式的 Java 代码。接口/抽象类同样是 false。
     */
    val jsonCreatable: Boolean = true,
    /** MAP 的值结构；值类型无法解析或未参数化时为 null。 */
    val mapValue: DebugParameter? = null,
    /** JSR-380 / Hibernate Validator 约束；来自参数、字段上的校验注解。 */
    val validationRules: List<DebugValidationRule> = emptyList(),
    /**
     * 组件视角的擦除类型名，只用于 UI 展示与类型提示。
     *
     * 继承方法按组件类的类型实参替换后取值，保证调试页展示的不是
     * 父接口类型变量擦除后的 Object；非继承方法等于 [typeName]。
     */
    val displayTypeName: String = typeName
) {

    /**
     * UI 展示用的简单类型名。
     *
     * 嵌套类的擦除名以 `$` 分隔（`p.Outer$Inner`），展示时取最后一段；
     * 数组保留 `[]`，例如 `p.Outer$Inner[]` → `Inner[]`。
     */
    val simpleTypeName: String
        get() = displayTypeName.substringAfterLast('.').substringAfterLast('$')

    /** Java 简单基本类型（primitive）；包装类如 Integer 不算。 */
    val isPrimitive: Boolean get() = typeName in PRIMITIVE_TYPE_NAMES

    /**
     * Label 模式的默认传参方式。
     *
     * 接口/抽象类与没有 Jackson 创建入口的实体必须写代码构造实例，走 Java；
     * 基本类型直接输入字面量；包装类与对象/列表/Map 给出对应的 JSON 值；
     * 字符串、枚举等标量直接输入原文，不需要 JSON 引号。
     */
    val defaultLabelMode: DebugLabelMode
        get() = when {
            // JSON 无法构造实例的类型只能写 Java 代码，避免执行时才报反序列化错误
            kind == DebugParameterKind.CODE || !jsonCreatable -> DebugLabelMode.JAVA
            isPrimitive -> DebugLabelMode.SIMPLE
            // 包装类型：Boolean/Byte/Short/Integer/Long/Float/Double/Character，
            // 以及数值包装类 BigDecimal/BigInteger
            kind == DebugParameterKind.BOOLEAN ||
                kind == DebugParameterKind.INT ||
                kind == DebugParameterKind.LONG ||
                kind == DebugParameterKind.DOUBLE ||
                kind == DebugParameterKind.CHAR ||
                kind == DebugParameterKind.DECIMAL ||
                kind == DebugParameterKind.BIGINT -> DebugLabelMode.JSON
            kind == DebugParameterKind.LIST ||
                kind == DebugParameterKind.MAP ||
                kind == DebugParameterKind.OBJECT ||
                kind == DebugParameterKind.UNSUPPORTED -> DebugLabelMode.JSON
            else -> DebugLabelMode.SIMPLE
        }

    private companion object {
        private val PRIMITIVE_TYPE_NAMES = setOf(
            "boolean", "byte", "short", "int", "long", "float", "double", "char"
        )
    }
}

/** Label 模式单个参数的传参方式。 */
enum class DebugLabelMode {
    /** 简单模式：直接输入字符串、数字、小数等字面量。 */
    SIMPLE,

    /** JSON 模式：输入该参数实体对应的 JSON 值。 */
    JSON,

    /** Java 模式：编写返回参数实例的 Java 代码。 */
    JAVA
}

/**
 * Label 模式提交给编码器的单参数输入。
 *
 * [index] 对应 [DebugParameter.index]，[mode] 是用户当前选择的传参方式，
 * [text] 是编辑器里的原始文本；编码时按 mode 分派，不依赖表单值。
 */
data class DebugLabelInput(
    val index: Int,
    val mode: DebugLabelMode,
    val text: String
)

/**
 * 单条校验规则：JSR-380（javax/jakarta）与 Hibernate Validator 常见约束的快照。
 *
 * 插件进程不加载用户依赖里的校验实现，也不实例化注解，只保存约束类型与
 * 注解属性（如 `@Size(max = 10)` → `SIZE` + `max=10`），由本地校验器求值。
 */
data class DebugValidationRule(
    val kind: DebugValidationKind,
    val attributes: Map<String, String> = emptyMap()
) {
    /** 数值型属性；缺失或无法解析时返回 null。 */
    fun longAttribute(name: String): Long? = attributes[name]?.trim()?.toLongOrNull()

    fun decimalAttribute(name: String): java.math.BigDecimal? =
        attributes[name]?.trim()?.let { runCatching { java.math.BigDecimal(it) }.getOrNull() }

    fun booleanAttribute(name: String, default: Boolean = true): Boolean =
        attributes[name]?.trim()?.toBooleanStrictOrNull() ?: default
}

/** 支持的校验约束类型。 */
enum class DebugValidationKind {
    NOT_NULL,
    NOT_EMPTY,
    NOT_BLANK,
    SIZE,
    LENGTH,
    MIN,
    MAX,
    DECIMAL_MIN,
    DECIMAL_MAX,
    POSITIVE,
    POSITIVE_OR_ZERO,
    NEGATIVE,
    NEGATIVE_OR_ZERO,
    DIGITS,
    PATTERN,
    EMAIL,
    RANGE
}

enum class DebugParameterKind {
    STRING,
    BOOLEAN,
    INT,
    LONG,
    DOUBLE,
    CHAR,
    DECIMAL,
    BIGINT,
    ENUM,
    FILE,
    BYTES,
    LIST,
    MAP,
    OBJECT,
    /** 接口/抽象类参数：JSON 无法实例化，改在 Label 模式写 Java 代码。 */
    CODE,
    UNSUPPORTED
}
