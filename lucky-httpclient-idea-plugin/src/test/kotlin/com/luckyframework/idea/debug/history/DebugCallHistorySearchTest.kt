package com.luckyframework.idea.debug.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun `duration shows method execution when prepare stage is significant`() {
        val record = record().copy(elapsedMs = 1738, prepareMs = 1426, executeMs = 312)
        val cell = DebugCallHistorySearch.cellText(record, DebugCallHistorySearch.COLUMN_DURATION)

        // 总耗时包含首次容器初始化；括号注明方法本身只花了 312 ms
        assertEquals("1.7 s (exec 312 ms)", cell)
        assertTrue(DebugCallHistorySearch.hasStageSplit(record))
        // 阶段耗时文本同样参与过滤
        assertTrue(DebugCallHistorySearch.matches(record, "exec 312"))
        assertTrue(DebugCallHistorySearch.matches(record, "1738 ms"))
    }

    @Test
    fun `duration stays single value when prepare stage is negligible or unknown`() {
        // 普通调用：准备只有几毫秒，展开括号反而干扰阅读
        val cheap = record().copy(elapsedMs = 140, prepareMs = 3, executeMs = 132)
        assertEquals(
            "140 ms",
            DebugCallHistorySearch.cellText(cheap, DebugCallHistorySearch.COLUMN_DURATION)
        )
        assertFalse(DebugCallHistorySearch.hasStageSplit(cheap))

        // 旧记录/旧 launcher 没有阶段数据
        val legacy = record()
        assertEquals(
            "140 ms",
            DebugCallHistorySearch.cellText(legacy, DebugCallHistorySearch.COLUMN_DURATION)
        )
        assertFalse(DebugCallHistorySearch.hasStageSplit(legacy))
    }

    @Test
    fun `duration tooltip splits stages in occurrence order`() {
        val split = record().copy(elapsedMs = 1738, prepareMs = 1426, executeMs = 312)
        assertEquals(
            "Prepare 1.4 s · Execute 312 ms · Total 1.7 s",
            DebugCallHistorySearch.durationTooltip(split)
        )

        // 旧记录没有任何阶段数据时不给 tooltip 行，避免显示 -1
        assertNull(DebugCallHistorySearch.durationTooltip(record()))
        // 准备阶段失败时 executeMs 为 -1，只展示已测部分
        assertEquals(
            "Prepare 500 ms · Total 500 ms",
            DebugCallHistorySearch.durationTooltip(
                record().copy(elapsedMs = 500, prepareMs = 500, executeMs = -1)
            )
        )
    }

    @Test
    fun `duration shows container startup before the call`() {
        // 启动后自动执行的首次调用：1730ms 是方法执行，启动耗时单独列出
        val record = record().copy(elapsedMs = 1730, startupMs = 12_400, prepareMs = 0, executeMs = 1717)
        val cell = DebugCallHistorySearch.cellText(record, DebugCallHistorySearch.COLUMN_DURATION)

        assertEquals("1.7 s (startup 12.4 s)", cell)
        assertTrue(DebugCallHistorySearch.hasStartup(record))
        assertFalse(DebugCallHistorySearch.hasStageSplit(record))
        assertTrue(DebugCallHistorySearch.matches(record, "startup 12.4"))
    }

    @Test
    fun `duration combines startup and execution split`() {
        val record = record().copy(elapsedMs = 1738, startupMs = 12_400, prepareMs = 1426, executeMs = 312)

        assertEquals(
            "1.7 s (startup 12.4 s · exec 312 ms)",
            DebugCallHistorySearch.cellText(record, DebugCallHistorySearch.COLUMN_DURATION)
        )
        assertEquals(
            "Container startup 12.4 s · Prepare 1.4 s · Execute 312 ms · Total 1.7 s",
            DebugCallHistorySearch.durationTooltip(record)
        )
    }

    @Test
    fun `startup under one second stays hidden`() {
        val record = record().copy(elapsedMs = 140, startupMs = 900, prepareMs = 0, executeMs = 132)
        assertEquals(
            "140 ms",
            DebugCallHistorySearch.cellText(record, DebugCallHistorySearch.COLUMN_DURATION)
        )
    }

    @Test
    fun `duration still searchable by raw milliseconds after unit switch`() {
        val record = record().copy(elapsedMs = 3395)
        val cell = DebugCallHistorySearch.cellText(record, DebugCallHistorySearch.COLUMN_DURATION)

        assertEquals("3.4 s", cell)
        // 列表显示 3.4 s 后，仍可按原始毫秒值或原始文本检索
        assertTrue(DebugCallHistorySearch.matches(record, "3395"))
        assertTrue(DebugCallHistorySearch.matches(record, "3395 ms"))
        assertTrue(DebugCallHistorySearch.matches(record, "3.4 s"))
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
