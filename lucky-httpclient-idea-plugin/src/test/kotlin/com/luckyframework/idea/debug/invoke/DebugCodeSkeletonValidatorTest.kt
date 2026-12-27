package com.luckyframework.idea.debug.invoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 骨架校验器只做文本级检查：入口方法可见性/参数个数、类名与 @Component。
 * 校验对象既可以是生成的模板，也可以是用户改坏后的源码片段。
 */
class DebugCodeSkeletonValidatorTest {

    @Test
    fun `generated argument skeleton passes validation`() {
        val skeleton = DebugCodeArguments.skeleton(
            parameter("listener", "demo.EventListener", DebugParameterKind.CODE)
        )
        assertTrue(skeleton.contains("@Component"))
        assertEquals(emptyList<String>(), DebugCodeSkeletonValidator.validateArgument(0, skeleton))
    }

    @Test
    fun `generated script skeleton passes validation`() {
        val skeleton = DebugResultScript.skeleton(target())
        assertTrue(skeleton.contains("@Component"))
        assertEquals(emptyList<String>(), DebugCodeSkeletonValidator.validateScript(skeleton))
    }

    @Test
    fun `blank source is treated as no code`() {
        assertEquals(emptyList<String>(), DebugCodeSkeletonValidator.validateArgument(0, "   "))
        assertEquals(emptyList<String>(), DebugCodeSkeletonValidator.validateScript(""))
    }

    @Test
    fun `missing component annotation is reported`() {
        val errors = DebugCodeSkeletonValidator.validateArgument(
            0,
            argumentSkeleton().replace("@Component\n", "")
        )
        assertEquals(
            listOf("Missing @Component on class LuckyDebugArg0 — the launcher creates the instance through Spring"),
            errors
        )
    }

    @Test
    fun `component inside comment does not count`() {
        val errors = DebugCodeSkeletonValidator.validateArgument(
            0,
            argumentSkeleton().replace("@Component", "// @Component")
        )
        assertEquals(1, errors.size)
        assertTrue(errors.single(), errors.single().contains("@Component"))
    }

    @Test
    fun `renamed class is reported`() {
        val errors = DebugCodeSkeletonValidator.validateArgument(
            0,
            argumentSkeleton().replace("public class LuckyDebugArg0", "public class Renamed")
        )
        assertEquals(listOf("Keep the class declaration: public class LuckyDebugArg0"), errors)
    }

    @Test
    fun `static create method is reported`() {
        val errors = DebugCodeSkeletonValidator.validateArgument(
            0,
            argumentSkeleton().replace("public Object create()", "public static Object create()")
        )
        assertEquals(listOf("create() must be an instance method (remove static)"), errors)
    }

    @Test
    fun `non public create method is reported`() {
        val errors = DebugCodeSkeletonValidator.validateArgument(
            0,
            argumentSkeleton().replace("public Object create()", "Object create()")
        )
        assertEquals(listOf("create() must be public"), errors)
    }

    @Test
    fun `create method with parameters is reported`() {
        val errors = DebugCodeSkeletonValidator.validateArgument(
            0,
            argumentSkeleton().replace("public Object create()", "public Object create(String value)")
        )
        assertEquals(listOf("create() must not take parameters"), errors)
    }

    @Test
    fun `missing create method is reported`() {
        val errors = DebugCodeSkeletonValidator.validateArgument(
            0,
            argumentSkeleton().replace("create", "build")
        )
        assertEquals(listOf("Missing create() method"), errors)
    }

    @Test
    fun `script handle with generic parameter counts as one parameter`() {
        val source = """
            import java.util.Map;
            import org.springframework.stereotype.Component;

            @Component
            public class LuckyDebugResultScript {
                public Object handle(Map<String, Object> result) throws Throwable {
                    return result;
                }
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), DebugCodeSkeletonValidator.validateScript(source))
    }

    @Test
    fun `script missing handle method is reported`() {
        val errors = DebugCodeSkeletonValidator.validateScript(
            scriptSource().replace("handle", "process")
        )
        assertEquals(listOf("Missing handle(result) method"), errors)
    }

    @Test
    fun `script static handle is reported`() {
        val errors = DebugCodeSkeletonValidator.validateScript(
            scriptSource().replace("public Object handle(", "public static Object handle(")
        )
        assertEquals(listOf("handle(result) must be an instance method (remove static)"), errors)
    }

    @Test
    fun `script handle with two parameters is reported`() {
        val errors = DebugCodeSkeletonValidator.validateScript(
            scriptSource().replace(
                "public Object handle(Object result)",
                "public Object handle(Object result, String extra)"
            )
        )
        assertEquals(listOf("handle(result) must take exactly one result parameter"), errors)
    }

    @Test
    fun `issues carry offsets that point at the offending token`() {
        val source = argumentSkeleton().replace(
            "public Object create()",
            "public static Object create()"
        )
        val issue = DebugCodeSkeletonValidator.argumentIssues(0, source).single()
        assertEquals("create", source.substring(issue.startOffset, issue.endOffset))
    }

    @Test
    fun `missing component issue covers the class declaration`() {
        val source = argumentSkeleton().replace("@Component\n", "")
        val issue = DebugCodeSkeletonValidator.argumentIssues(0, source).single()
        assertTrue(
            "issue should point at the class declaration but was ${issue.startOffset}..${issue.endOffset}",
            source.substring(issue.startOffset, issue.endOffset).contains("class LuckyDebugArg0")
        )
    }

    @Test
    fun `script entry parameter exposes type text and offsets`() {
        val source = scriptSource().replace("handle(Object result", "handle(final String result")
        val entry = DebugCodeSkeletonValidator.scriptEntryParameter(source)
        assertEquals("final String", entry?.typeText)
        assertEquals("final String", source.substring(entry!!.startOffset, entry.endOffset))
    }

    @Test
    fun `script entry parameter is null for multiple overloads`() {
        val source = scriptSource().replace(
            "        return result;",
            "        return result;\n    }\n\n    public Object handle(String result) throws Throwable {\n        return result;"
        )
        assertEquals(null, DebugCodeSkeletonValidator.scriptEntryParameter(source))
    }

    @Test
    fun `script entry parameter is null when handle is broken`() {
        assertEquals(null, DebugCodeSkeletonValidator.scriptEntryParameter(scriptSource().replace("handle(", "handles(")))
        assertEquals(
            null,
            DebugCodeSkeletonValidator.scriptEntryParameter(
                scriptSource().replace("handle(Object result", "handle(Object result, String extra")
            )
        )
    }

    @Test
    fun `argument entry return type exposes text and offsets`() {
        // final 是修饰符被剥离；注解保留在文本里由类型解析剔除
        val source = argumentSkeleton().replace("public Object create", "public final @Nullable Object create")
        val entry = DebugCodeSkeletonValidator.argumentEntryReturnType(source)
        assertEquals("@Nullable Object", entry?.typeText)
        assertEquals(
            "@Nullable Object",
            source.substring(entry!!.startOffset, entry.endOffset)
        )
    }

    @Test
    fun `argument entry return type is null for multiple create declarations`() {
        val source = argumentSkeleton().replace(
            "        return null;",
            "        return null;\n    }\n\n    public Object create() throws Throwable {\n        return null;"
        )
        assertEquals(null, DebugCodeSkeletonValidator.argumentEntryReturnType(source))
    }

    @Test
    fun `argument entry return type is null when create is broken`() {
        // 非 public / 带参数：交给结构校验报错，类型检查跳过；正常骨架返回类型可提取
        assertEquals(
            null,
            DebugCodeSkeletonValidator.argumentEntryReturnType(
                argumentSkeleton().replace("public Object create", "Object create")
            )
        )
        assertEquals(
            null,
            DebugCodeSkeletonValidator.argumentEntryReturnType(
                argumentSkeleton().replace("create()", "create(String x)")
            )
        )
        assertEquals(
            "Object",
            DebugCodeSkeletonValidator.argumentEntryReturnType(argumentSkeleton())?.typeText
        )
    }

    private fun argumentSkeleton(): String = """
        import org.springframework.stereotype.Component;

        @Component
        public class LuckyDebugArg0 {
            public Object create() throws Throwable {
                return null;
            }
        }
    """.trimIndent()

    private fun scriptSource(): String = """
        import org.springframework.stereotype.Component;

        @Component
        public class LuckyDebugResultScript {
            public Object handle(Object result) throws Throwable {
                return result;
            }
        }
    """.trimIndent()

    private fun target() = DebugTarget(
        moduleName = "demo",
        className = "demo.WeatherService",
        methodName = "query",
        parameters = listOf(parameter("city", "java.lang.String", DebugParameterKind.STRING)),
        signature = "query(java.lang.String)",
        returnType = parameter("result", "java.lang.String", DebugParameterKind.STRING)
    )

    private fun parameter(
        name: String,
        typeName: String,
        kind: DebugParameterKind
    ) = DebugParameter(
        index = 0,
        name = name,
        typeName = typeName,
        kind = kind
    )
}
