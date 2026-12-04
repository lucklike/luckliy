package com.luckyframework.idea.debug.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * JSON 转表格的投影规则：对象单行、对象数组多行、嵌套值转 JSON 字符串。
 */
class JsonTableBuilderTest : BasePlatformTestCase() {

    fun `test object array becomes rows with union columns`() {
        val data = JsonTableBuilder.build(
            """
            [
              {"id": 5, "projectName": "a"},
              {"id": 15, "extra": true},
              null
            ]
            """.trimIndent()
        )
        assertNotNull(data)
        assertEquals(listOf("id", "projectName", "extra"), data!!.columns)
        assertEquals(
            listOf(
                listOf("5", "a", ""),
                listOf("15", "", "true"),
                listOf("", "", "")
            ),
            data.rows
        )
    }

    fun `test object with records array stays a single row`() {
        val data = JsonTableBuilder.build(
            """
            {
              "total": 2,
              "records": [
                {"id": 5, "projectName": "a"},
                {"id": 15, "projectName": "b"}
              ]
            }
            """.trimIndent()
        )
        assertNotNull(data)
        // 最外层是对象：按单行展示，records 作为单元格中的 JSON 字符串
        assertEquals(listOf("total", "records"), data!!.columns)
        assertEquals(
            listOf(listOf("2", """[{"id":5,"projectName":"a"},{"id":15,"projectName":"b"}]""")),
            data.rows
        )
    }

    fun `test paginated object keeps outer fields as one row`() {
        val data = JsonTableBuilder.build(
            """
            {
              "pageNum": 1,
              "totalCount": 41771,
              "orderColumns": [],
              "records": [{"id": 6}, {"id": 7}]
            }
            """.trimIndent()
        )
        assertNotNull(data)
        // 分页字段不能被 records 展开覆盖
        assertEquals(listOf("pageNum", "totalCount", "orderColumns", "records"), data!!.columns)
        assertEquals(1, data.rows.size)
        assertEquals("1", data.rows[0][0])
        assertEquals("41771", data.rows[0][1])
        assertEquals("[]", data.rows[0][2])
        assertEquals("""[{"id":6},{"id":7}]""", data.rows[0][3])
    }

    fun `test plain object becomes a single row`() {
        val data = JsonTableBuilder.build(
            """
            {"name": "lucky", "nested": {"a": 1}, "tags": [1, 2], "missing": null}
            """.trimIndent()
        )
        assertNotNull(data)
        assertEquals(listOf("name", "nested", "tags", "missing"), data!!.columns)
        assertEquals(
            listOf(listOf("lucky", """{"a":1}""", "[1,2]", "")),
            data.rows
        )
    }

    fun `test scalar array becomes a single value column`() {
        val data = JsonTableBuilder.build("""["a", "b"]""")
        assertNotNull(data)
        assertEquals(listOf(JsonTableBuilder.VALUE_COLUMN), data!!.columns)
        assertEquals(listOf(listOf("a"), listOf("b")), data.rows)
    }

    fun `test empty array field stays in the single object row`() {
        val data = JsonTableBuilder.build("""{"records": []}""")
        assertNotNull(data)
        assertEquals(listOf("records"), data!!.columns)
        assertEquals(listOf(listOf("[]")), data.rows)
    }

    fun `test empty scalar array keeps the object as a single row`() {
        val data = JsonTableBuilder.build("""{"name": "x", "tags": []}""")
        assertNotNull(data)
        assertEquals(listOf("name", "tags"), data!!.columns)
        // 空数组不再被当成行集，作为普通字段显示紧凑 JSON
        assertEquals(listOf(listOf("x", "[]")), data.rows)
    }

    fun `test empty object has no rows`() {
        val data = JsonTableBuilder.build("{}")
        assertNotNull(data)
        assertTrue(data!!.columns.isEmpty())
        assertTrue(data.rows.isEmpty())
    }

    fun `test invalid json is rejected`() {
        assertNull(JsonTableBuilder.build("{not json"))
        assertNull(JsonTableBuilder.build("null"))
    }
}
