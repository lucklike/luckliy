package com.luckyframework.idea.debug.ui

import org.junit.Assert.assertEquals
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
        assertEquals(
            DebugTextFormat.PROPERTIES,
            DebugTextFormatDetector.detect("file", "anything", "properties")
        )
        assertEquals(
            DebugTextFormat.PROPERTIES,
            DebugTextFormatDetector.detect("file", "anything", "props")
        )
    }

    @Test
    fun `yaml is not mistaken for properties`() {
        val yaml = "server:\n  port: 8088\nspring:\n  name: demo"
        assertEquals(DebugTextFormat.YAML, DebugTextFormatDetector.detect("text", yaml))
    }

    @Test
    fun `unknown content stays text`() {
        assertEquals(
            DebugTextFormat.TEXT,
            DebugTextFormatDetector.detect("scalar", "hello lucky")
        )
    }
}
