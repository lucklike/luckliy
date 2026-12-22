package com.luckyframework.idea.debug.invoke

import com.google.gson.JsonObject

/**
 * Java 代码参数（[DebugParameterKind.CODE]）的编辑器骨架与协议节点。
 *
 * 接口与抽象类无法用 JSON 实例化，Label 模式给用户一份可编译的类骨架：
 * 用户只需在 `create()` 里返回目标类型实例，launcher 编译并调用该方法。
 * 骨架类标注 @Component：launcher 用 Spring 容器创建实例，`@Autowired`/`@Value`
 * 字段可直接注入容器中的对象。EventListener 等类型仍由用户自己实现。
 */
object DebugCodeArguments {

    /** 生成类的固定前缀：与参数 index 组合，保证同一方法内唯一。 */
    internal const val CLASS_PREFIX = "LuckyDebugArg"

    /** 骨架类的 Spring 注解：launcher 按它决定用容器创建实例并注入依赖。 */
    internal const val COMPONENT_IMPORT = "org.springframework.stereotype.Component"

    private val PACKAGE_PATTERN = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")

    /**
     * 优先匹配 public 类：launcher 编译时文件名必须与 public 类同名。
     * 用户删掉 public 时退回任意 class 声明。
     */
    private val PUBLIC_CLASS_PATTERN =
        Regex("""(?m)^\s*public[^\n]*?\bclass\s+([A-Za-z_$][\w$]*)""")
    private val CLASS_PATTERN = Regex("""(?m)\bclass\s+([A-Za-z_$][\w$]*)""")

    fun classNameOf(index: Int): String = CLASS_PREFIX + index

    /**
     * 参数编辑器的初始 Java 源码。
     *
     * 返回类型按 [DebugParameter.genericTypeName] 展开泛型实参，否则用户实现的
     * `ResultHandler<Response>` 之类方法签名会退化成裸类型。类型名用简单名 + import；
     * 默认包的类型无法被 import，class 骨架与目标类型处于同一包，保持简单名即可。
     * 骨架固定标注 @Component，`create()` 为实例方法，注入字段可直接使用。
     */
    fun skeleton(parameter: DebugParameter): String {
        val className = classNameOf(parameter.index)
        val returnType = renderType(parameter.genericTypeName)
        val simpleName = parameter.simpleTypeName
        return buildString {
            val imports = (returnType.imports + COMPONENT_IMPORT).sorted()
            imports.forEach { append("import ").append(it).append(";\n") }
            append('\n')
            append("@Component\n")
            append("public class ").append(className).append(" {\n")
            append("    /**\n")
            append("     * Build the argument value handed to the target method.\n")
            append("     *\n")
            append("     * The debug launcher compiles this class against your project classpath\n")
            append("     * and creates it as a Spring bean, so @Autowired / @Value fields are\n")
            append("     * injected from the running context. Return a ").append(simpleName)
            append(" instance;\n")
            append("     * keep the class name, @Component and this create() signature.\n")
            append("     */\n")
            append("    public ").append(returnType.text).append(" create() throws Throwable {\n")
            val defaultValue = defaultValueOf(parameter.typeName)
            // 引用类型只能由用户构造实例；基本类型给合法字面量，骨架直接可编译
            if (defaultValue == "null") {
                append("        // TODO: return a ").append(simpleName).append(" instance\n")
            }
            append("        return ").append(defaultValue).append(";\n")
            append("    }\n")
            append("}\n")
        }
    }

    /** create() 的默认返回值：基本类型给字面量，引用类型给 null。 */
    private fun defaultValueOf(typeName: String): String = when (typeName) {
        "boolean" -> "false"
        "char" -> "'a'"
        "byte", "short", "int", "long", "float", "double" -> "0"
        else -> "null"
    }

    /** 协议节点：launcher 按 source 编译，className 只用于错误提示与缓存。 */
    fun javaNode(source: String): JsonObject = JsonObject().apply {
        addProperty("type", "java")
        addProperty("className", binaryNameOf(source).orEmpty())
        addProperty("source", source)
    }

    /** 从源码里解析包名 + 类名；解析不到时返回 null，由 launcher 给出编译错误。 */
    fun binaryNameOf(source: String): String? {
        val className = PUBLIC_CLASS_PATTERN.find(source)?.groupValues?.get(1)
            ?: CLASS_PATTERN.find(source)?.groupValues?.get(1)
            ?: return null
        val packageName = PACKAGE_PATTERN.find(source)?.groupValues?.get(1)
            ?.takeIf { it.isNotBlank() }
        return if (packageName == null) className else "$packageName.$className"
    }

    /**
     * 泛型类型文本 → 源码里的简单名 + import 列表。
     *
     * [DebugParameter.genericTypeName] 是 collector 生成的规范文本（无多余空格），
     * 这里按顶层逗号拆分类型实参，把每个全限定名换成简单名并收集 import。
     */
    internal fun renderType(name: String): RenderedType {
        val trimmed = name.trim()
        if (trimmed.startsWith("?")) {
            val variance = when {
                trimmed.startsWith("? extends ") -> "? extends "
                trimmed.startsWith("? super ") -> "? super "
                else -> return RenderedType("?", emptySet())
            }
            val bound = renderType(trimmed.removePrefix(variance))
            return RenderedType(variance + bound.text, bound.imports)
        }
        val genericStart = trimmed.indexOf('<')
        // 数组维度在泛型实参之后：先整体剥掉 [] 再解析泛型，
        // 否则 substring(length - 1) 会切掉 ']' 而不是 '>'
        if (trimmed.endsWith("[]")) {
            val component = renderType(trimmed.removeSuffix("[]"))
            return RenderedType(component.text + "[]", component.imports)
        }
        if (genericStart < 0) {
            return renderRawType(trimmed)
        }
        val raw = renderRawType(trimmed.substring(0, genericStart))
        val arguments = splitTypeArguments(trimmed.substring(genericStart + 1, trimmed.length - 1))
            .map { renderType(it) }
        return RenderedType(
            raw.text + arguments.joinToString(", ", "<", ">") { it.text },
            raw.imports + arguments.flatMap { it.imports }
        )
    }

    /** 裸类型名（不含泛型实参与数组维度）→ 简单名 + import。 */
    private fun renderRawType(name: String): RenderedType {
        // 默认包的类型不能 import，与骨架类同包，保留简单名即可
        if (!name.contains('.')) {
            return RenderedType(name, emptySet())
        }
        // java.lang 的顶层类无需 import，嵌套类仍需显式 import
        val topLevelJavaLang =
            name.startsWith("java.lang.") && !name.removePrefix("java.lang.").contains('.')
        return RenderedType(
            name.substringAfterLast('.'),
            if (topLevelJavaLang) emptySet() else setOf(name)
        )
    }

    /** 按顶层逗号拆分类型实参，保留嵌套泛型与通配符里的逗号。 */
    private fun splitTypeArguments(text: String): List<String> {
        val arguments = ArrayList<String>()
        var depth = 0
        var start = 0
        text.forEachIndexed { index, char ->
            when (char) {
                '<' -> depth++
                '>' -> depth--
                ',' -> if (depth == 0) {
                    arguments += text.substring(start, index)
                    start = index + 1
                }
            }
        }
        arguments += text.substring(start)
        return arguments
    }

    internal data class RenderedType(val text: String, val imports: Set<String>)
}
