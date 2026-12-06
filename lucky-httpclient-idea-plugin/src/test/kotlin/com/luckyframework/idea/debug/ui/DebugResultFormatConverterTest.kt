package com.luckyframework.idea.debug.ui

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DebugResultFormatConverter] 的转换规则：
 *
 * - JSON → YAML：对象/数组/嵌套结构、字符串引号与转义；
 * - JSON → XML：重复元素表示数组、非法字段名归一化、标量转文本；
 * - XML → JSON：文本类型推断、重复元素聚合、属性转 `@name`；
 * - 无法转换时返回 null，由 Result 面板回退到原正文。
 */
class DebugResultFormatConverterTest {

    @Test
    fun `converts nested json to yaml`() {
        val json = """{"name":"lucky","age":3,"active":true,"none":null,""" +
            """"tags":["a","b"],"user":{"id":1},"empty":{},"list":[]}"""

        val yaml = DebugResultFormatConverter.convert(json, DebugDataFormat.JSON, DebugDataFormat.YAML)

        assertEquals(
            """
            name: "lucky"
            age: 3
            active: true
            none: null
            tags:
              - "a"
              - "b"
            user:
              id: 1
            empty: {}
            list: []
            """.trimIndent(),
            yaml
        )
    }

    @Test
    fun `quotes yaml keys that need escaping`() {
        val yaml = DebugResultFormatConverter.convert(
            """{"first name":"lucky","note":"line\nbreak"}""",
            DebugDataFormat.JSON,
            DebugDataFormat.YAML
        )

        assertEquals(
            """
            "first name": "lucky"
            note: "line\nbreak"
            """.trimIndent(),
            yaml
        )
    }

    @Test
    fun `converts nested json to xml`() {
        val json = """{"name":"lucky","age":3,"active":true,"none":null,""" +
            """"tags":["a","b"],"user":{"id":1},"empty":{},"list":[]}"""

        val xml = DebugResultFormatConverter.convert(json, DebugDataFormat.JSON, DebugDataFormat.XML)

        assertEquals(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <result>
              <name>lucky</name>
              <age>3</age>
              <active>true</active>
              <none/>
              <tags>a</tags>
              <tags>b</tags>
              <user>
                <id>1</id>
              </user>
              <empty/>
              <list/>
            </result>
            """.trimIndent(),
            xml
        )
    }

    @Test
    fun `sanitizes invalid xml element names and escapes text`() {
        val xml = DebugResultFormatConverter.convert(
            """{"1st field":"<a>&b"}""",
            DebugDataFormat.JSON,
            DebugDataFormat.XML
        )

        assertTrue(xml!!.contains("<_1st_field>&lt;a&gt;&amp;b</_1st_field>"))
    }

    @Test
    fun `flattens nested json to properties`() {
        val json = """{"name":"lucky","age":3,"tags":["a","b"],""" +
            """"user":{"id":1},"empty":{},"path":"C:\\tmp"}"""

        val properties = DebugResultFormatConverter.convert(
            json,
            DebugDataFormat.JSON,
            DebugDataFormat.PROPERTIES
        )

        assertEquals(
            """
            name=lucky
            age=3
            tags[0]=a
            tags[1]=b
            user.id=1
            empty=
            path=C:\\tmp
            """.trimIndent(),
            properties
        )
    }

    @Test
    fun `properties uses indexed keys for a root array`() {
        val properties = DebugResultFormatConverter.convert(
            """[{"id":1},{"id":2}]""",
            DebugDataFormat.JSON,
            DebugDataFormat.PROPERTIES
        )

        assertEquals(
            """
            [0].id=1
            [1].id=2
            """.trimIndent(),
            properties
        )
    }

    @Test
    fun `properties escapes keys and keeps unicode values`() {
        val properties = DebugResultFormatConverter.convert(
            """{"first name":"苏慧","a=b":"y","#id":1}""",
            DebugDataFormat.JSON,
            DebugDataFormat.PROPERTIES
        )

        assertEquals(
            """
            first\ name=苏慧
            a\=b=y
            \#id=1
            """.trimIndent(),
            properties
        )
    }

    @Test
    fun `converts xml to json with typed text arrays and attributes`() {
        val xml = """
            <result>
              <name>lucky</name>
              <age>3</age>
              <tags>a</tags>
              <tags>b</tags>
              <user id="7"><name>u</name></user>
            </result>
        """.trimIndent()

        val json = requireNotNull(
            DebugResultFormatConverter.convert(xml, DebugDataFormat.XML, DebugDataFormat.JSON)
        )
        val root = JsonParser.parseString(json).asJsonObject

        assertEquals("lucky", root["name"].asString)
        assertEquals(3, root["age"].asInt)
        assertEquals(listOf("a", "b"), root["tags"].asJsonArray.map { it.asString })
        assertEquals(7, root["user"].asJsonObject["@id"].asInt)
        assertEquals("u", root["user"].asJsonObject["name"].asString)
    }

    @Test
    fun `json to xml and back keeps core values`() {
        val json = """{"name":"lucky","tags":["a","b"],"user":{"id":1}}"""

        val xml = requireNotNull(
            DebugResultFormatConverter.convert(json, DebugDataFormat.JSON, DebugDataFormat.XML)
        )
        val back = requireNotNull(
            DebugResultFormatConverter.convert(xml, DebugDataFormat.XML, DebugDataFormat.JSON)
        )
        val root = JsonParser.parseString(back).asJsonObject

        assertEquals("lucky", root["name"].asString)
        assertEquals(listOf("a", "b"), root["tags"].asJsonArray.map { it.asString })
        assertEquals(1, root["user"].asJsonObject["id"].asInt)
    }

    @Test
    fun `returns original text when source and target match`() {
        val json = "{\"a\":1}"
        assertEquals(
            json,
            DebugResultFormatConverter.convert(json, DebugDataFormat.JSON, DebugDataFormat.JSON)
        )
    }

    @Test
    fun `returns null when conversion is not possible`() {
        assertNull(
            DebugResultFormatConverter.convert("not json", DebugDataFormat.JSON, DebugDataFormat.YAML)
        )
        assertNull(
            DebugResultFormatConverter.convert("{\"a\":1}", null, DebugDataFormat.YAML)
        )
        assertNull(
            DebugResultFormatConverter.convert(
                "x".repeat(DebugResultFormatConverter.MAX_CONVERT_CHARS + 1),
                DebugDataFormat.JSON,
                DebugDataFormat.XML
            )
        )
    }
}
