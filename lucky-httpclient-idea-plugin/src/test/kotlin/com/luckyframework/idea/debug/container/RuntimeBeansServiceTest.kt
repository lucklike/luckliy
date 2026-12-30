package com.luckyframework.idea.debug.container

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RuntimeBeansService.parse] 对 OP_BEANS payload 的解析容错：
 * 缺 name 的条目跳过、缺 type 回退 null（合并阶段自然丢弃）、
 * 结构异常整体返回 null 按拉取失败处理。
 */
class RuntimeBeansServiceTest {

    @Test
    fun `parses name type and aliases`() {
        val payload = JsonParser.parseString(
            """
            {"beans":[
                {"name":"userService","type":"demo.UserService","aliases":["userSvc","userService"]},
                {"name":"noType"},
                {"name":"","type":"demo.Broken"},
                {"name":"nullType","type":null}
            ]}
            """.trimIndent()
        ).asJsonObject

        val parsed = RuntimeBeansService.parse(payload) ?: error("payload should parse")

        assertEquals(3, parsed.size)
        val user = parsed.first { it.name == "userService" }
        assertEquals("demo.UserService", user.typeFqn)
        // 与主名重复的别名在解析层就过滤掉
        assertEquals(listOf("userSvc"), user.aliases)
        assertNull(parsed.first { it.name == "noType" }.typeFqn)
        assertNull(parsed.first { it.name == "nullType" }.typeFqn)
        assertTrue(parsed.none { it.name.isEmpty() })
    }

    @Test
    fun `malformed payload parses as failure`() {
        assertNull(RuntimeBeansService.parse(null))
        assertNull(RuntimeBeansService.parse(JsonObject()))
        assertNull(
            RuntimeBeansService.parse(
                JsonParser.parseString("""{"beans":{}}""").asJsonObject
            )
        )
    }
}
