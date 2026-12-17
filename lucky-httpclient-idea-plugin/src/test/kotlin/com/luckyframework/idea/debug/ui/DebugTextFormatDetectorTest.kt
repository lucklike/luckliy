package com.luckyframework.idea.debug.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结果文本格式识别：扩展名优先，内容特征兜底。
 */
class DebugTextFormatDetectorTest {

    @Test
    fun `json string from scalar is detected`() {
        assertEquals(
            DebugTextFormat.JSON,
            DebugTextFormatDetector.detect("scalar", """{"name":"lucky","ok":true}""")
        )
        assertEquals(
            DebugTextFormat.JSON,
            DebugTextFormatDetector.detect("text", "[1,2,3]")
        )
        // 宽松解析器会把未加引号的 `[a, b]` 当 JSON；严格校验应保留它给 YAML 判定
        assertEquals(
            DebugTextFormat.TEXT,
            DebugTextFormatDetector.detect("binary", "[a, b]")
        )
    }

    @Test
    fun `truncated json keeps json kind for json payloads`() {
        assertEquals(
            DebugTextFormat.JSON,
            DebugTextFormatDetector.detect("json", """{"name":"lucky","items":[1,2""")
        )
    }

    @Test
    fun `xml and html are detected before generic text`() {
        assertEquals(
            DebugTextFormat.XML,
            DebugTextFormatDetector.detect("text", """<?xml version="1.0"?><root><a>1</a></root>""")
        )
        assertEquals(
            DebugTextFormat.HTML,
            DebugTextFormatDetector.detect("text", "<!DOCTYPE html><html><body>ok</body></html>")
        )
    }

    @Test
    fun `yaml is detected from mapping lines`() {
        val yaml = """
            server:
              port: 8088
            spring:
              application:
                name: ldemo
        """.trimIndent()
        assertEquals(DebugTextFormat.YAML, DebugTextFormatDetector.detect("binary", yaml))
    }

    @Test
    fun `markdown is detected from headings, lists and inline marks`() {
        // AI 回答类正文：粗体标题 + 表情列表项
        val answer = """
            **我的能力：**

            - 📤 支持文件上传
            - 📥 支持结果下载
        """.trimIndent()
        assertEquals(DebugTextFormat.MARKDOWN, DebugTextFormatDetector.detect("text", answer))
        // 围栏代码块与标题共现
        assertEquals(
            DebugTextFormat.MARKDOWN,
            DebugTextFormatDetector.detect("text", "# 标题\n```java\nint a = 1;\n```")
        )
        // 表格分隔行是 Markdown 表格的强特征
        assertEquals(
            DebugTextFormat.MARKDOWN,
            DebugTextFormatDetector.detect("text", "| a | b |\n| --- | --- |\n| 1 | 2 |")
        )
        // 引用 + 链接
        assertEquals(
            DebugTextFormat.MARKDOWN,
            DebugTextFormatDetector.detect("text", "> 说明\n详见 [文档](https://example.com)")
        )
        // 声明格式与文件后缀直接采用，不再嗅探内容
        listOf("markdown", "md", "Markdown").forEach {
            assertEquals("kind=$it", DebugTextFormat.MARKDOWN, DebugTextFormatDetector.detect(it, "hello"))
        }
        listOf("md", "markdown", "mkd", "mdown").forEach {
            assertEquals(
                "extension=$it",
                DebugTextFormat.MARKDOWN,
                DebugTextFormatDetector.detect("file", "hello", it)
            )
        }
    }

    @Test
    fun `markdown does not steal yaml or plain text`() {
        // `- key: value` 是 YAML 序列项，不算 Markdown 列表证据
        val yaml = """
            # 应用配置
            servers:
              - name: alpha
                port: 8080
              - name: beta
                port: 8081
        """.trimIndent()
        assertEquals(DebugTextFormat.YAML, DebugTextFormatDetector.detect("text", yaml))
        // 只有列表项、没有其它 Markdown 特征时仍归 YAML 序列
        assertEquals(DebugTextFormat.YAML, DebugTextFormatDetector.detect("binary", "- a\n- b"))
        // shell/properties 的 `#` 注释行单独不构成 Markdown
        assertEquals(DebugTextFormat.PROPERTIES, DebugTextFormatDetector.detect("text", "# comment\na=1\nb=2"))
        // Markdown 扩展名声明优先于内容：声明为 .md 的正文不会被改判成 YAML
        assertEquals(DebugTextFormat.MARKDOWN, DebugTextFormatDetector.detect("file", "a: 1\nb: 2", "md"))
    }

    @Test
    fun `java source is detected`() {
        assertEquals(
            DebugTextFormat.JAVA,
            DebugTextFormatDetector.detect(
                "text",
                """
                package demo;

                public interface DemoApi {
                    String hello();
                }
                """.trimIndent()
            )
        )
    }

    @Test
    fun `sql is detected`() {
        assertEquals(
            DebugTextFormat.SQL,
            DebugTextFormatDetector.detect("text", "SELECT id, name FROM users WHERE id = 1")
        )
    }

    @Test
    fun `prose is not mistaken for sql`() {
        assertEquals(
            DebugTextFormat.TEXT,
            DebugTextFormatDetector.detect("text", "Select the file from the list and press OK.")
        )
    }

    @Test
    fun `file extension takes precedence`() {
        assertEquals(
            DebugTextFormat.YAML,
            DebugTextFormatDetector.detect("file", "plain text", "yaml")
        )
        assertEquals(
            DebugTextFormat.SQL,
            DebugTextFormatDetector.detect("file", "anything", "sql")
        )
        assertEquals(
            DebugTextFormat.TEXT,
            DebugTextFormatDetector.detect("file", """{"a":1}""", "txt")
        )
    }

    @Test
    fun `properties is detected from entry lines and extension`() {
        val props = """
            # database
            db.url=jdbc:mysql://localhost:3306/demo
            db.user=root
            db.password=123456
        """.trimIndent()
        assertEquals(DebugTextFormat.PROPERTIES, DebugTextFormatDetector.detect("text", props))
        // properties 与展示层别名均按 Properties 展示
        listOf("properties", "props", "ini", "cfg", "conf").forEach { extension ->
            assertEquals(
                "extension=$extension",
                DebugTextFormat.PROPERTIES,
                DebugTextFormatDetector.detect("file", "anything", extension)
            )
        }
    }

    @Test
    fun `yaml is not mistaken for properties`() {
        val yaml = "server:\n  port: 8088\nspring:\n  name: demo"
        assertEquals(DebugTextFormat.YAML, DebugTextFormatDetector.detect("text", yaml))
    }

    @Test
    fun `declared yaml and properties content is recognized`() {
        // YAML：映射、列表项、流式序列、注释与空白
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "a: 1"))
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("yml", "- item"))
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "[a, b]"))
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "[[a], [b]]"))
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "[a, b] # note")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText(
                "yaml",
                "[\"a # b\", c] # note"
            )
        )
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "{a: 1}"))
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "---\na: 1")
        )
        // 多行 YAML：列表项、流式序列、缩进续行与嵌套
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "- a\n- b")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "[a, b]\n[c, d]")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "a:\n  b")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText(
                "yaml",
                "[[a], [b]]\n[c, d] # note"
            )
        )
        assertFalse(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "  hello")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "# c\na: 1\n")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "# c\r\na: 1\r\n")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "# only comment")
        )
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "   \n\t"))
        // 冒号后紧跟非空白不是 YAML 映射；带空白的单行文本是合法映射
        assertFalse(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "http://example.com")
        )
        assertFalse(DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "a:1"))
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "warning: disk full")
        )

        // Properties：=、: 与空白分隔；注释与空白同样保留声明后缀
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a=1"))
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a: 1")
        )
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a 1"))
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a = 1")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText(
                "properties",
                "# c\na=1\n! d"
            )
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText(
                "properties",
                "# only comment\n! tail"
            )
        )
        assertTrue(DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", ""))
        // 声明 .properties 时，含分隔符的单行文本按合法 entry 保留
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText(
                "properties",
                "warning: disk full"
            )
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "hello world")
        )
        assertFalse(DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "hello"))
        assertFalse(DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "=1"))
        // 多行 Properties：冒号/空白分隔 entry 与反斜杠续行
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a: 1\nb: 2")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a 1\nb 2")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a=1\\\n  2")
        )
        assertTrue(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a 1\\\n  2")
        )
        assertFalse(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("yaml", "a: 1\nhello")
        )
        assertFalse(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a=1\nhello")
        )
        assertFalse(
            DebugTextFormatDetector.looksLikeDeclaredStructuredText("properties", "a=1\n=2")
        )
        // properties 别名走自定义文本后缀保留，不经过单行判定；其他格式不参与
        assertFalse(DebugTextFormatDetector.looksLikeDeclaredStructuredText("props", "a=1"))
        assertFalse(DebugTextFormatDetector.looksLikeDeclaredStructuredText("json", "a: 1"))
    }

    @Test
    fun `multi line yaml list items and flow sequences are detected`() {
        assertEquals(
            DebugTextFormat.YAML,
            DebugTextFormatDetector.detect("binary", "- a\n- b")
        )
        assertEquals(
            DebugTextFormat.YAML,
            DebugTextFormatDetector.detect("binary", "[a, b]\n[c, d]")
        )
    }

    @Test
    fun `structured keys are not mistaken for sql or java`() {
        listOf(
            "create: 1",
            "delete: true",
            "update: 1",
            "update=true",
            "select=1",
            "update = true",
            "UPDATE true",
            "DELETE true",
            "INSERT true",
            "class 1",
            "class true"
        ).forEach { text ->
            assertEquals(
                "text=$text",
                DebugTextFormat.TEXT,
                DebugTextFormatDetector.detect("binary", text)
            )
        }
    }

    @Test
    fun `sql commands are still detected with context`() {
        listOf(
            "UPDATE users SET name = 'x' WHERE id = 1",
            "DELETE FROM users WHERE id = 1",
            "INSERT INTO users (id) VALUES (1)",
            "CREATE TABLE users (id INT)",
            "ALTER TABLE users ADD name VARCHAR(20)",
            "DROP TABLE IF EXISTS users",
            "EXPLAIN SELECT * FROM users"
        ).forEach { sql ->
            assertEquals(
                "sql=$sql",
                DebugTextFormat.SQL,
                DebugTextFormatDetector.detect("binary", sql)
            )
        }
    }

    @Test
    fun `unknown content stays text`() {
        assertEquals(
            DebugTextFormat.TEXT,
            DebugTextFormatDetector.detect("scalar", "hello lucky")
        )
    }
}
