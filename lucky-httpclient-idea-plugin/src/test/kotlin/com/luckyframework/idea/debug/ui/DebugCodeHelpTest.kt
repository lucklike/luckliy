package com.luckyframework.idea.debug.ui

import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import com.luckyframework.idea.debug.invoke.DebugTarget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 帮助文档：完整说明两个代码骨架的约定，并给出可直接参考的示例。
 */
class DebugCodeHelpTest {

    @Test
    fun `argument help explains the skeleton and shows an example`() {
        val html = DebugCodeHelp.argumentBody(parameter())

        assertTrue(html, html.contains("Java argument code"))
        assertTrue(html, html.contains("<b>listener</b>"))
        assertTrue(html, html.contains("<code>com.example.EventListener&lt;java.lang.String&gt;</code>"))
        assertTrue(html, html.contains("@Component"))
        assertTrue(html, html.contains("create()"))
        assertTrue(html, html.contains("Spring bean"))
        assertTrue(html, html.contains("Reset"))
        assertTrue(html, html.contains("Restore"))
        assertTrue(html, html.contains("<pre>"))
        assertTrue(html, html.contains("LuckyDebugArg0"))
        // 类型里的 < > 必须转义，否则 Swing HTML 会截断文档
        assertFalse(html, html.contains("com.example.EventListener<java.lang.String>"))
    }

    @Test
    fun `script help shows the declared result type and an example`() {
        val html = DebugCodeHelp.scriptBody(target("java.util.concurrent.Future<java.lang.String>"))

        assertTrue(html, html.contains("Result script"))
        assertTrue(html, html.contains("Declared result type"))
        assertTrue(html, html.contains("<code>java.util.concurrent.Future&lt;java.lang.String&gt;</code>"))
        assertTrue(html, html.contains("handle"))
        assertTrue(html, html.contains("60 seconds"))
        assertTrue(html, html.contains("<pre>"))
        assertTrue(html, html.contains("LuckyDebugResultScript"))
    }

    @Test
    fun `script help falls back to Object for void methods`() {
        val html = DebugCodeHelp.scriptBody(target(null))

        assertTrue(html, html.contains("<code>java.lang.Object</code>"))
        assertTrue(html, html.contains("void methods receive <code>null</code>"))
    }

    private fun parameter(): DebugParameter = DebugParameter(
        index = 0,
        name = "listener",
        typeName = "com.example.EventListener",
        kind = DebugParameterKind.CODE,
        genericTypeName = "com.example.EventListener<java.lang.String>"
    )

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
