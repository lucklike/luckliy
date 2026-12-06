package com.luckyframework.idea.debug.invoke

/**
 * Result 处理脚本的编辑器骨架。
 *
 * 脚本在 launcher 进程内编译执行，能直接拿到方法返回的原生对象：
 * 骨架参数使用方法声明的真实泛型返回类型（如 `Future<String>`），
 * 用户不需要强转即可调用 get()、orElse()、collectList() 等。
 * 入口方法名固定为 `handle`，返回 `Object`；脚本返回值就是 Result 展示的结果。
 */
object DebugResultScript {

    /** 生成类的固定类名；launcher 编译时按源码解析，类名不可与参数骨架冲突。 */
    const val CLASS_NAME = "LuckyDebugResultScript"

    /**
     * 初始 Java 源码。
     *
     * void 方法使用 Object（方法返回 null），其余类型展开泛型实参；
     * 与参数骨架一样用简单名 + import，默认包类型保留简单名。
     */
    fun skeleton(target: DebugTarget): String {
        val resultType = target.returnType?.genericTypeName?.takeIf { it.isNotBlank() }
            ?: "java.lang.Object"
        val rendered = DebugCodeArguments.renderType(resultType)
        return buildString {
            append("// This code is compiled and run inside the debug launcher after the method returns.\n")
            append("// `result` is the raw method return value; return the value Result should display.\n")
            append("// void methods receive null. Files written here are local to the launcher process.\n")
            append("// Blocking work needs its own timeout: the invoke RPC times out after 60 seconds.\n")
            val imports = rendered.imports.sorted()
            if (imports.isNotEmpty()) {
                imports.forEach { append("import ").append(it).append(";\n") }
                append('\n')
            }
            append("public class ").append(CLASS_NAME).append(" {\n")
            append("    public static Object handle(").append(rendered.text)
                .append(" result) throws Throwable {\n")
            append("        return result;\n")
            append("    }\n")
            append("}\n")
        }
    }
}
