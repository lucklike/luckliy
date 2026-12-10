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

        assertTrue(html, html.contains("<h1>Java argument code</h1>"))
        assertTrue(html, html.contains("<strong>listener</strong>"))
        assertTrue(html, html.contains("<code>com.example.EventListener&lt;java.lang.String&gt;</code>"))
        assertTrue(html, html.contains("@Component"))
        assertTrue(html, html.contains("create()"))
        assertTrue(html, html.contains("Spring bean"))
        assertTrue(html, html.contains("Reset"))
        assertTrue(html, html.contains("Restore"))
        assertTrue(html, html.contains("<pre><code class=\"language-java\">"))
        // 代码块内的 Java token 应带内联颜色，而不是一整块纯文本
        assertTrue(html, html.contains("<font color="))
        assertTrue(html, html.contains(">public</font>"))
        assertTrue(html, html.contains(">@Component</font>"))
        assertTrue(html, html.contains("LuckyDebugArg0"))
        // Markdown 引擎必须转义代码里的 < >，否则 Swing HTML 会截断文档
        assertFalse(html, html.contains("com.example.EventListener<java.lang.String>"))
    }

    @Test
    fun `script help shows the declared result type and an example`() {
        val html = DebugCodeHelp.scriptBody(target("java.util.concurrent.Future<java.lang.String>"))

        assertTrue(html, html.contains("<h1>Result script</h1>"))
        assertTrue(html, html.contains("Declared result type"))
        assertTrue(html, html.contains("<code>java.util.concurrent.Future&lt;java.lang.String&gt;</code>"))
        assertTrue(html, html.contains("handle"))
        assertTrue(html, html.contains("60 seconds"))
        assertTrue(html, html.contains("<pre><code class=\"language-java\">"))
        assertTrue(html, html.contains("<font color="))
        assertTrue(html, html.contains("LuckyDebugResultScript"))
    }

    @Test
    fun `script help falls back to Object for void methods`() {
        val html = DebugCodeHelp.scriptBody(target(null))

        assertTrue(html, html.contains("<code>java.lang.Object</code>"))
        assertTrue(html, html.contains("<code>void</code> methods"))
        assertTrue(html, html.contains("receive <code>null</code>"))
    }

    @Test
    fun `java code blocks are highlighted with palette colors`() {
        val html = DebugCodeHighlighter.highlight(
            "public class Demo {\n" +
                "    String text = \"x\"; // note\n" +
                "    int count = 42;\n" +
                "}"
        )

        assertTrue(html, html.contains(">public</font>"))
        assertTrue(html, html.contains(">class</font>"))
        assertTrue(html, html.contains(">Demo</font>"))
        assertTrue(html, html.contains(">String</font>"))
        assertTrue(html, html.contains(">// note</font>"))
        assertTrue(html, html.contains(">42</font>"))
        // 字符串字面量自身也要包上颜色
        assertFalse(html, html.contains("\"x\";"))
    }

    @Test
    fun `code block font falls back to a monospaced family`() {
        assertTrue(DebugCodeHighlighter.monoFontFamily().isNotBlank())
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
