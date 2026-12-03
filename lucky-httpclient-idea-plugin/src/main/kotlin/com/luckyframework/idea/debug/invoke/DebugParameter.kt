package com.luckyframework.idea.debug.invoke

/**
 * 方法参数（或对象字段）的调试元数据。
 *
 * typeName 是擦除泛型后的运行期类型名（嵌套类用 `$` 连接，launcher 侧用它定位重载）；
 * genericTypeName 是带泛型实参的全限定名（嵌套类保持源码规范名），只用于代码骨架生成，
 * launcher 不认识它。
 * kind 决定表单控件与类型标签，CODE 表示需要在 Label 模式写 Java 代码
 * 构造实例（接口、抽象类），UNSUPPORTED 表示 P1 不支持的参数类型。
 * [fields] 让对象参数在表单里直接展开成字段输入框，[element] 描述列表元素，
 * 两者共同支撑 JSON 模式的参数骨架；[description] 来自 Javadoc 或文档注解。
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
    val genericTypeName: String = typeName
) {

    /**
     * UI 展示用的简单类型名。
     *
     * 嵌套类的擦除名以 `$` 分隔（`p.Outer$Inner`），展示时取最后一段；
     * 数组保留 `[]`，例如 `p.Outer$Inner[]` → `Inner[]`。
     */
    val simpleTypeName: String
        get() = typeName.substringAfterLast('.').substringAfterLast('$')

    /** Java 简单基本类型（primitive）；包装类如 Integer 不算。 */
    val isPrimitive: Boolean get() = typeName in PRIMITIVE_TYPE_NAMES

    /**
     * Label 模式的默认传参方式。
     *
     * 接口/抽象类必须写代码构造实例，走 Java；基本类型直接输入字面量；
     * 包装类与对象/列表/Map 给出对应的 JSON 值；字符串、枚举等标量
     * 直接输入原文，不需要 JSON 引号。
     */
    val defaultLabelMode: DebugLabelMode
        get() = when {
            kind == DebugParameterKind.CODE -> DebugLabelMode.JAVA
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
