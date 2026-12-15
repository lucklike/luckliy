package com.luckyframework.idea.debug.entity

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.luckyframework.idea.debug.ui.DebugDataFormat
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [EntityDataParser] 的解析规则：
 *
 * - JSON 直接解析为对象/数组；
 * - XML 复用格式转换器的规则（属性 `@name`、重复子元素聚合为数组）；
 * - YAML/Properties 解析为等价的嵌套树，包含序列项块标量与点分路径数组。
 */
class EntityDataParserTest {

    @Test
    fun `json object parses standard json`() {
        val root = EntityDataParser.parse(
            """
            {
              "id": 1,
              "name": "demo",
              "tags": ["a", "b"],
              "active": true,
              "nested": {"score": 1.5}
            }
            """.trimIndent(),
            DebugDataFormat.JSON
        )
        assertNotNull(root)
        val obj = root!!.asJsonObject
        assertEquals(1, obj.get("id").asInt)
        assertEquals("demo", obj.get("name").asString)
        assertEquals(listOf("a", "b"), obj.getAsJsonArray("tags").map { it.asString })
        assertTrue(obj.get("active").asBoolean)
        assertEquals(BigDecimal("1.5"), obj.getAsJsonObject("nested").get("score").asBigDecimal)
    }

    @Test
    fun `xml converts attributes repeated elements and text`() {
        val root = EntityDataParser.parse(
            """
            <result id="42" type="page">
              <name>demo</name>
              <items>
                <item><id>1</id><title>a</title></item>
                <item><id>2</id><title>b</title></item>
              </items>
              <empty/>
              <flag>true</flag>
            </result>
            """.trimIndent(),
            DebugDataFormat.XML
        )
        assertNotNull(root)
        val obj = root!!.asJsonObject
        assertEquals("42", obj.get("@id").asString)
        assertEquals("page", obj.get("@type").asString)
        assertEquals("demo", obj.get("name").asString)
        val items = obj.getAsJsonObject("items")
        val itemArray = items.getAsJsonArray("item")
        assertEquals(2, itemArray.size())
        val first = itemArray[0].asJsonObject
        assertEquals(1, first.get("id").asInt)
        assertEquals("a", first.get("title").asString)
        assertEquals(2, itemArray[1].asJsonObject.get("id").asInt)
        assertTrue(obj.get("empty").isJsonNull)
        assertTrue(obj.get("flag").asBoolean)
    }

    @Test
    fun `yaml parses nested mappings sequences and scalars`() {
        val root = EntityDataParser.parse(
            """
            # comment
            name: demo
            enabled: true
            count: 3
            ratio: 1.5
            empty: null
            tags:
              - alpha
              - beta
            items:
              - id: 1
                title: first
              - id: 2
                title: second
            flow: [a, b]
            object: {x: 1, y: "two"}
            """.trimIndent(),
            DebugDataFormat.YAML
        )
        assertNotNull(root)
        val obj = root!!.asJsonObject
        assertEquals("demo", obj.get("name").asString)
        assertTrue(obj.get("enabled").asBoolean)
        assertEquals(3, obj.get("count").asInt)
        assertEquals(BigDecimal("1.5"), obj.get("ratio").asBigDecimal)
        assertTrue(obj.get("empty").isJsonNull)
        assertEquals(listOf("alpha", "beta"), obj.getAsJsonArray("tags").map { it.asString })
        val items = obj.getAsJsonArray("items")
        assertEquals(2, items.size())
        assertEquals(1, items[0].asJsonObject.get("id").asInt)
        assertEquals("first", items[0].asJsonObject.get("title").asString)
        assertEquals(2, items[1].asJsonObject.get("id").asInt)
        assertEquals("second", items[1].asJsonObject.get("title").asString)
        assertEquals(listOf("a", "b"), obj.getAsJsonArray("flow").map { it.asString })
        val nested = obj.getAsJsonObject("object")
        assertEquals(1, nested.get("x").asInt)
        assertEquals("two", nested.get("y").asString)
    }

    @Test
    fun `yaml block scalars inside mappings and sequence items keep text`() {
        val root = EntityDataParser.parse(
            """
            message: |
              line one
              line two
            items:
              - name: first
                description: |
                  multi
                  line
              - name: second
                description: >
                  folded
                  text
            """.trimIndent(),
            DebugDataFormat.YAML
        )
        assertNotNull(root)
        val obj = root!!.asJsonObject
        assertEquals("line one\nline two\n", obj.get("message").asString)
        val items = obj.getAsJsonArray("items")
        assertEquals(2, items.size())
        val first = items[0].asJsonObject
        assertEquals("first", first.get("name").asString)
        assertEquals("multi\nline\n", first.get("description").asString)
        val second = items[1].asJsonObject
        assertEquals("second", second.get("name").asString)
        assertEquals("folded text\n", second.get("description").asString)
    }

    @Test
    fun `yaml handles quotes escapes comments and document markers`() {
        val root = EntityDataParser.parse(
            """
            ---
            url: https://example.com/a#frag
            quoted: "say \"hi\"\t!"
            single: 'it''s ok'
            inline: value # trailing comment
            ...
            """.trimIndent(),
            DebugDataFormat.YAML
        )
        assertNotNull(root)
        val obj = root!!.asJsonObject
        assertEquals("https://example.com/a#frag", obj.get("url").asString)
        assertEquals("say \"hi\"\t!", obj.get("quoted").asString)
        assertEquals("it's ok", obj.get("single").asString)
        assertEquals("value", obj.get("inline").asString)
    }

    @Test
    fun `properties builds nested objects and arrays from dotted keys`() {
        val root = EntityDataParser.parse(
            """
            # comment
            ! another comment
            user.name=alice
            user.age=20
            user.active=true
            user.score=98.5
            user.none=null
            items[0].id=1
            items[0].name=first
            items[1].id=2
            items[1].name=second
            tags[0]=a
            tags[1]=b
            empty=
            continued=hello \
              world
            escaped\ key=line\nbreak
            """.trimIndent(),
            DebugDataFormat.PROPERTIES
        )
        assertNotNull(root)
        val obj = root!!.asJsonObject
        val user = obj.getAsJsonObject("user")
        assertEquals("alice", user.get("name").asString)
        assertEquals(20, user.get("age").asInt)
        assertTrue(user.get("active").asBoolean)
        assertEquals(BigDecimal("98.5"), user.get("score").asBigDecimal)
        assertTrue(user.get("none").isJsonNull)
        val items = obj.getAsJsonArray("items")
        assertEquals(2, items.size())
        assertEquals(1, items[0].asJsonObject.get("id").asInt)
        assertEquals("first", items[0].asJsonObject.get("name").asString)
        assertEquals(2, items[1].asJsonObject.get("id").asInt)
        assertEquals("second", items[1].asJsonObject.get("name").asString)
        assertEquals(listOf("a", "b"), obj.getAsJsonArray("tags").map { it.asString })
        assertEquals("", obj.get("empty").asString)
        assertEquals("hello world", obj.get("continued").asString)
        assertEquals("line\nbreak", obj.get("escaped key").asString)
    }

    @Test
    fun `invalid and empty inputs return null`() {
        assertNull(EntityDataParser.parse("", DebugDataFormat.JSON))
        assertNull(EntityDataParser.parse("   ", DebugDataFormat.YAML))
        assertNull(EntityDataParser.parse("{not json", DebugDataFormat.JSON))
        assertNull(EntityDataParser.parse("<root><a></root>", DebugDataFormat.XML))
        assertNull(EntityDataParser.parse("=value", DebugDataFormat.PROPERTIES))
        assertNull(EntityDataParser.parse("null", DebugDataFormat.JSON))
        assertEquals(0, EntityDataParser.parse("{}", null)!!.asJsonObject.size())
    }

    @Test
    fun `pretty print formats json and truncates long previews`() {
        val obj = JsonObject()
        obj.addProperty("name", "demo")
        obj.add("list", JsonArray().apply {
            add(JsonPrimitive(1))
            add(JsonPrimitive(2))
        })
        val pretty = EntityDataParser.prettyPrint(obj, 1000)
        assertTrue(pretty.contains("\n"))
        assertTrue(pretty.contains("\"name\": \"demo\""))
        val longObj = JsonObject()
        longObj.addProperty("text", "x".repeat(500))
        val truncated = EntityDataParser.prettyPrint(longObj, 40)
        assertEquals(40 + "\n... (preview truncated)".length, truncated.length)
        assertTrue(truncated.endsWith("\n... (preview truncated)"))
    }

    @Test
    fun `display name maps data formats`() {
        assertEquals("JSON", EntityDataParser.displayName(DebugDataFormat.JSON))
        assertEquals("XML", EntityDataParser.displayName(DebugDataFormat.XML))
        assertEquals("YAML", EntityDataParser.displayName(DebugDataFormat.YAML))
        assertEquals("Properties", EntityDataParser.displayName(DebugDataFormat.PROPERTIES))
    }
}
