package com.luckyframework.idea.debug.invoke

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Result 处理脚本骨架：入口参数使用方法的真实泛型返回类型。
 */
class DebugResultScriptTest {

    @Test
    fun `skeleton uses the declared generic return type`() {
        val source = DebugResultScript.skeleton(target("java.util.concurrent.Future<java.lang.String>"))

        assertTrue(source.contains("import java.util.concurrent.Future;"))
        assertTrue(source.contains("import org.springframework.stereotype.Component;"))
        assertTrue(source.contains("@Component"))
        assertTrue(source.contains("public Object handle(Future<String> result)"))
        assertTrue(source.contains("return result;"))
        assertTrue(source.contains("class ${DebugResultScript.CLASS_NAME}"))
    }

    @Test
    fun `void method receives an Object parameter`() {
        val source = DebugResultScript.skeleton(target(null))

        assertTrue(source.contains("public Object handle(Object result)"))
        assertTrue(source.contains("@Component"))
        assertFalse(source.contains("import java.lang.Object;"))
    }

    private fun target(genericTypeName: String?): DebugTarget {
        val returnType = genericTypeName?.let {
            DebugParameter(
                index = 0,
                name = "result",
                typeName = it.substringBefore('<'),
                kind = DebugParameterKind.OBJECT,
                genericTypeName = it
            )
        }
        return DebugTarget(
            moduleName = "demo",
            className = "demo.Api",
            methodName = "get",
            parameters = emptyList(),
            signature = "get()",
            returnType = returnType
        )
    }
}
