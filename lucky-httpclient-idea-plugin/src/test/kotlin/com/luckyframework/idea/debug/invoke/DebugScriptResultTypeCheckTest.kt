package com.luckyframework.idea.debug.invoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Result Script 入口参数类型与返回类型的兼容性检查：
 * 类查询用 [DebugScriptResultTypeCheck.Probe] 注入，不依赖 PSI 环境。
 */
class DebugScriptResultTypeCheckTest {

    /** demo.Base 是接口；demo.Sub 继承 demo.TransResult；demo.Unrelated 与两者都不相干。 */
    private val probe = FakeProbe(
        classes = mapOf(
            "java.lang.Object" to false,
            "java.lang.String" to false,
            "java.lang.Integer" to false,
            "java.lang.CharSequence" to true,
            "java.io.Serializable" to true,
            "demo.TransResult" to false,
            "demo.Sub" to false,
            "demo.Base" to true,
            "demo.Unrelated" to false,
            "demo.Outer.Inner" to false
        ),
        parents = mapOf(
            "java.lang.String" to setOf("java.lang.CharSequence", "java.lang.Object"),
            "java.lang.Integer" to setOf("java.lang.Number", "java.lang.Object"),
            "java.lang.CharSequence" to setOf("java.lang.Object"),
            "java.io.Serializable" to emptySet(),
            "demo.TransResult" to setOf("demo.Base", "java.lang.Object"),
            "demo.Sub" to setOf("demo.TransResult", "demo.Base", "java.lang.Object"),
            "demo.Base" to emptySet(),
            "demo.Unrelated" to setOf("java.lang.Object"),
            "demo.Outer.Inner" to setOf("java.lang.Object")
        )
    )

    @Test
    fun `unrelated parameter type is reported`() {
        val issue = check("String", "demo.TransResult")
        assertNotNull(issue)
        assertTrue(issue!!.message, issue.message.contains("String"))
        assertTrue(issue.message, issue.message.contains("TransResult"))
    }

    @Test
    fun `issue offsets point at the parameter type`() {
        val source = script("String")
        val issue = check(source = source, returnType = "demo.TransResult")
        assertEquals("String", source.substring(issue!!.startOffset, issue.endOffset))
    }

    @Test
    fun `object parameter always passes`() {
        assertNull(check("Object", "demo.TransResult"))
    }

    @Test
    fun `wider parameter type passes`() {
        // 参数是返回类型的父接口：协变，launcher accepts() 能命中
        assertNull(check("Base", "demo.TransResult"))
        assertNull(check("java.io.Serializable", "demo.TransResult"))
    }

    @Test
    fun `narrower parameter type passes`() {
        // 用户主动收窄到子类型：运行期实际对象可能命中，不报
        assertNull(check("Sub", "demo.TransResult"))
    }

    @Test
    fun `interface parameter passes`() {
        // 返回类型的运行期子类可能实现任意接口，静态无法排除
        assertNull(check("Unrelated", "demo.TransResult", extraClasses = true))
    }

    @Test
    fun `unresolvable parameter type passes`() {
        assertNull(check("NotImported", "demo.TransResult"))
    }

    @Test
    fun `primitive parameter type unrelated to return is reported`() {
        // 基本类型映射包装类后不再被当作无法解析放行
        val issue = check("int", "demo.TransResult")
        assertNotNull(issue)
        assertTrue(issue!!.message, issue.message.contains("Integer"))
    }

    @Test
    fun `simple name without import resolves through project index`() {
        val source = script("Unrelated")
        val probe = FakeProbe(
            this.probe.classes,
            this.probe.parents,
            byName = mapOf("Unrelated" to listOf("demo.Unrelated"))
        )
        val issue = DebugScriptResultTypeCheck.issueFor(source, "demo.TransResult", probe)
        assertNotNull(issue)
        assertEquals("Unrelated", source.substring(issue!!.startOffset, issue.endOffset))
    }

    @Test
    fun `ambiguous simple name still passes`() {
        val source = script("Unrelated")
        val probe = FakeProbe(
            this.probe.classes,
            this.probe.parents,
            byName = mapOf("Unrelated" to listOf("demo.Unrelated", "other.Unrelated"))
        )
        assertNull(DebugScriptResultTypeCheck.issueFor(source, "demo.TransResult", probe))
    }

    @Test
    fun `nested class binary name resolves to psi name`() {
        val source = script("Inner", imports = listOf("demo.Outer.Inner"))
        assertNull(check(source = source, returnType = "demo.Outer\$Inner"))
    }

    @Test
    fun `array covariance passes and mismatch reports`() {
        assertNull(check("Object[]", "demo.TransResult[]"))
        assertNull(check("Base[]", "demo.TransResult[]"))
        assertNotNull(check("String[]", "demo.TransResult[]"))
        // 维度不同保守放行
        assertNull(check("String[]", "demo.TransResult[][]"))
    }

    @Test
    fun `wrapper and primitive pass`() {
        assertNull(check("Integer", "int"))
        assertNull(check("int", "java.lang.Integer"))
    }

    @Test
    fun `generated skeleton passes its own return type`() {
        val target = DebugTarget(
            moduleName = "demo",
            className = "demo.Api",
            methodName = "trans",
            parameters = emptyList(),
            signature = "trans(java.lang.String)",
            returnType = DebugParameter(
                index = 0,
                name = "result",
                typeName = "demo.TransResult",
                kind = DebugParameterKind.OBJECT
            )
        )
        assertNull(check(source = DebugResultScript.skeleton(target), returnType = "demo.TransResult"))
    }

    @Test
    fun `multiple handle overloads skip the check`() {
        val source = script("String").replace(
            "        return result;",
            "        return result;\n    }\n\n    public Object handle(demo.TransResult result) throws Throwable {\n        return result;"
        )
        assertNull(check(source = source, returnType = "demo.TransResult"))
    }

    @Test
    fun `argument create with unrelated return type is reported`() {
        val source = argScript("String")
        val issue = DebugScriptResultTypeCheck.argumentIssueFor(source, "demo.TransResult", probe)
        assertNotNull(issue)
        assertEquals("String", source.substring(issue!!.startOffset, issue.endOffset))
    }

    @Test
    fun `argument create compatible return types pass`() {
        assertNull(argumentCheck("Object"))
        // 子类型：实例一定是参数类型的实例
        assertNull(argumentCheck("Sub"))
        // 声明返回类型是接口：实例可能同时继承参数类并实现它
        assertNull(argumentCheck("java.io.Serializable"))
        // 参数类型是接口：实例可能是它的实现子类
        assertNull(argumentCheck("String", parameterType = "demo.Base"))
        // 无法解析的类型保守放行
        assertNull(argumentCheck("NotImported"))
    }

    @Test
    fun `argument generated skeleton passes its own parameter type`() {
        val parameter = DebugParameter(
            index = 0,
            name = "listener",
            typeName = "demo.TransResult",
            kind = DebugParameterKind.CODE
        )
        val source = DebugCodeArguments.skeleton(parameter)
        assertNull(argumentCheck(source = source, parameterType = "demo.TransResult"))
    }

    private fun argumentCheck(
        returnType: String = "String",
        parameterType: String = "demo.TransResult",
        source: String = argScript(returnType)
    ): DebugCodeSkeletonValidator.Issue? =
        DebugScriptResultTypeCheck.argumentIssueFor(source, parameterType, probe)

    private fun check(
        parameterType: String = "String",
        returnType: String,
        source: String = script(parameterType),
        extraClasses: Boolean = false
    ): DebugCodeSkeletonValidator.Issue? {
        val effective = if (extraClasses) {
            // Unrelated 作为接口参数：放行
            FakeProbe(
                probe.classes + ("demo.Unrelated" to true),
                probe.parents
            )
        } else {
            probe
        }
        return DebugScriptResultTypeCheck.issueFor(source, returnType, effective)
    }

    private fun script(parameterType: String, imports: List<String> = emptyList()): String = buildString {
        appendLine("import org.springframework.stereotype.Component;")
        imports.forEach { appendLine("import $it;") }
        appendLine()
        appendLine("@Component")
        appendLine("public class LuckyDebugResultScript {")
        appendLine("    public Object handle($parameterType result) throws Throwable {")
        appendLine("        return result;")
        appendLine("    }")
        append("}")
    }

    private fun argScript(returnType: String, imports: List<String> = emptyList()): String = buildString {
        appendLine("import org.springframework.stereotype.Component;")
        imports.forEach { appendLine("import $it;") }
        appendLine()
        appendLine("@Component")
        appendLine("public class LuckyDebugArg0 {")
        appendLine("    public $returnType create() throws Throwable {")
        appendLine("        return null;")
        appendLine("    }")
        append("}")
    }

    private class FakeProbe(
        val classes: Map<String, Boolean>,
        val parents: Map<String, Set<String>> = emptyMap(),
        val byName: Map<String, List<String>> = emptyMap()
    ) : DebugScriptResultTypeCheck.Probe {

        override fun exists(fqn: String): Boolean = classes.containsKey(fqn)

        override fun isInterface(fqn: String): Boolean = classes[fqn] == true

        override fun isInheritorOrSelf(childFqn: String, parentFqn: String): Boolean =
            childFqn == parentFqn || parentFqn in ancestors(childFqn)

        override fun findBySimpleName(name: String): List<String> = byName[name].orEmpty()

        private fun ancestors(fqn: String): Set<String> {
            val result = LinkedHashSet<String>()
            val queue = ArrayDeque(listOf(fqn))
            while (queue.isNotEmpty()) {
                parents[queue.removeFirst()]?.forEach {
                    if (result.add(it)) {
                        queue.add(it)
                    }
                }
            }
            return result
        }
    }
}
