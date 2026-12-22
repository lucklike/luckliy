package com.luckyframework.idea.debug.invoke

/**
 * Result 处理脚本的编辑器骨架。
 *
 * 脚本在 launcher 进程内编译执行，能直接拿到方法返回的原生对象：
 * 骨架参数使用方法声明的真实泛型返回类型（如 `Future<String>`），
 * 用户不需要强转即可调用 get()、orElse()、collectList() 等。
 * 骨架类标注 @Component，`handle` 为实例方法：launcher 用 Spring 容器
 * 创建脚本实例，`@Autowired`/`@Value` 字段可直接注入容器中的对象。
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
            val imports = (rendered.imports + DebugCodeArguments.COMPONENT_IMPORT).sorted()
            imports.forEach { append("import ").append(it).append(";\n") }
            append('\n')
            append("@Component\n")
            append("public class ").append(CLASS_NAME).append(" {\n")
            append("    /**\n")
            append("     * Transform the raw method return value into what the Result tab shows.\n")
            append("     *\n")
            append("     * Runs in the launcher after the method returns; ").append(rendered.text)
            append(" result\n")
            append("     * is the raw return value (null for void methods). The value returned\n")
            append("     * here is the value the Result tab displays. Keep @Component, the class\n")
            append("     * name and this handle(result) signature; @Autowired / @Value fields\n")
            append("     * are injected from the running Spring context.\n")
            append("     */\n")
            append("    public Object handle(").append(rendered.text)
                .append(" result) throws Throwable {\n")
            append("        return result;\n")
            append("    }\n")
            append("}\n")
        }
    }
}
