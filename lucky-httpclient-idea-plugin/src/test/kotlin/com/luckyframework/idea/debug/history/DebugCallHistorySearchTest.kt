package com.luckyframework.idea.debug.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DebugCallHistorySearch] 的过滤与高亮规则：
 *
 * - Time / Method / Status / Duration 四列都能命中；
 * - 原有参数、路径、完整类名搜索保持可用；
 * - 高亮只包裹匹配片段并保留原文本大小写；
 * - 无命中时返回纯文本，命中时做 HTML 转义。
 */
class DebugCallHistorySearchTest {

    @Test
    fun `time column shows time of day only`() {
        val record = record()
        val cell = DebugCallHistorySearch.cellText(
            record,
            DebugCallHistorySearch.COLUMN_TIME
        )

        assertEquals(DebugCallHistorySearch.formatTimeOfDay(record.timestampMillis), cell)
        // 日期由天分组承载，列表时间不再包含年月日
        assertFalse(cell.contains("-"))
    }

    @Test
    fun `matches all four displayed columns`() {
        val record = record()
        val time = DebugCallHistorySearch.formatTimestamp(record.timestampMillis)

        assertTrue(DebugCallHistorySearch.matches(record, time.substring(0, 10)))
        assertTrue(DebugCallHistorySearch.matches(record, time.substring(11, 16)))
        assertTrue(DebugCallHistorySearch.matches(record, "dbuserapi#getusers"))
        assertTrue(DebugCallHistorySearch.matches(record, "success"))
        assertTrue(DebugCallHistorySearch.matches(record, "140 ms"))
    }

    @Test
    fun `keeps searching raw record information`() {
        val record = record()

        assertTrue(DebugCallHistorySearch.matches(record, "demo.api.db.dbuserapi"))
        assertTrue(DebugCallHistorySearch.matches(record, "/users"))
        assertTrue(DebugCallHistorySearch.matches(record, "lucky"))
        assertFalse(DebugCallHistorySearch.matches(record, "not-present"))
    }

    @Test
    fun `full request url participates in filtering`() {
        val record = record().copy(baseUrl = "https://openapi.youdo.com")

        assertTrue(DebugCallHistorySearch.matches(record, "openapi.youdo.com"))
        assertTrue(DebugCallHistorySearch.matches(record, "https://openapi.youdo.com/users"))
    }

    @Test
    fun `tag text participates in filtering`() {
        val record = record().copy(tag = DebugCallTag("regression", "#D1453B"))

        assertTrue(DebugCallHistorySearch.matches(record, "regression"))
        assertTrue(DebugCallHistorySearch.matches(record, "REGRESSION"))
        assertFalse(DebugCallHistorySearch.matches(record, "smoke"))
    }

    @Test
    fun `blank query keeps every record`() {
        assertTrue(DebugCallHistorySearch.matches(record(), "   "))
    }

    @Test
    fun `highlight wraps matched fragment and keeps original case`() {
        val html = DebugCallHistorySearch.highlight(
            "SUCCESS",
            "ces",
            "#FFE58A",
            "#1F2328"
        )

        assertTrue(html.startsWith("<html>"))
        assertTrue(html.endsWith("</html>"))
        assertTrue(html.contains("SU"))
        assertTrue(html.contains(">CES</span>"))
        assertTrue(html.contains("background-color:#FFE58A"))
    }

    @Test
    fun `highlight returns plain text when nothing matches`() {
        assertEquals(
            "SUCCESS",
            DebugCallHistorySearch.highlight("SUCCESS", "xyz", "#FFE58A", "#1F2328")
        )
        assertEquals(
            "SUCCESS",
            DebugCallHistorySearch.highlight("SUCCESS", "", "#FFE58A", "#1F2328")
        )
    }

    @Test
    fun `highlight escapes html characters`() {
        val html = DebugCallHistorySearch.highlight("<a>", "a", "#FFE58A", "#1F2328")

        assertTrue(html.contains("&lt;"))
        assertTrue(html.contains("a</span>"))
        assertFalse(html.contains("<a>"))
    }

    @Test
    fun `highlight wraps every occurrence`() {
        val html = DebugCallHistorySearch.highlight("1 ms 11 ms", "ms", "#FFE58A", "#1F2328")

        assertEquals(2, Regex("background-color:").findAll(html).count())
    }

    private fun record(): DebugCallRecord = DebugCallRecord(
        id = 1,
        // 固定时间戳；测试只按格式化后的子串匹配，不依赖具体时区
        timestampMillis = 1_700_000_000_000,
        moduleName = "demo",
        className = "demo.api.db.DBUserApi",
        methodName = "getUsers",
        parameterTypes = emptyList(),
        httpMethod = "GET",
        requestPath = "/users",
        argumentsText = """{"name":"lucky"}""",
        scriptSource = null,
        success = true,
        status = "SUCCESS",
        elapsedMs = 140,
        returnType = "void",
        resultKind = "void",
        resultText = "done",
        truncated = false
    )
}
