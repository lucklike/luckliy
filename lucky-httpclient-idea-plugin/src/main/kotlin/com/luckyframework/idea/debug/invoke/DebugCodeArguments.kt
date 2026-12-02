package com.luckyframework.idea.debug.invoke

import com.google.gson.JsonObject

/**
 * Java 代码参数（[DebugParameterKind.CODE]）的编辑器骨架与协议节点。
 *
 * 接口与抽象类无法用 JSON 实例化，Label 模式给用户一份可编译的类骨架：
 * 用户只需在 `create()` 里返回目标类型实例，launcher 编译并调用该方法。
 * 骨架不带任何框架专用模板，EventListener 等类型由用户自己实现。
 */
object DebugCodeArguments {

    /** 生成类的固定前缀：与参数 index 组合，保证同一方法内唯一。 */
    internal const val CLASS_PREFIX = "LuckyDebugArg"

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
     * 类型名使用全限定名；非默认包的类型补 import，用户可以直接写简单类名。
     * 默认包的类型无法被 import，class 骨架与目标类型处于同一包，保持简单名即可。
     */
    fun skeleton(parameter: DebugParameter): String {
        val className = classNameOf(parameter.index)
        val simpleName = parameter.typeName.substringAfterLast('.')
        val packageName = parameter.typeName.substringBeforeLast('.', "")
        return buildString {
            append("// Return a ").append(parameter.typeName).append(" instance from create().\n")
            append("// This code is compiled and run inside the debug launcher.\n")
            if (packageName.isNotEmpty()) {
                append("import ").append(parameter.typeName).append(";\n\n")
            }
            append("public class ").append(className).append(" {\n")
            append("    public static ").append(simpleName).append(" create() throws Throwable {\n")
            append("        // TODO: return a ").append(simpleName).append(" instance\n")
            append("        return null;\n")
            append("    }\n")
            append("}\n")
        }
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
}
