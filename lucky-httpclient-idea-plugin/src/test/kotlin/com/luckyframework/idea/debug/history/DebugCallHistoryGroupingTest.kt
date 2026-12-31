package com.luckyframework.idea.debug.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DebugCallHistoryGrouping] 的两级分组规则：
 *
 * - 先按模块、再按日期分组，模块按名称排序、日期倒序；
 * - 模块与日期分组各自折叠时只保留标题；
 * - 搜索时强制展开所有分组；
 * - 分组删除范围取全量记录（不受搜索过滤影响）。
 */
class DebugCallHistoryGroupingTest {

    @Test
    fun `groups by module then day and keeps newest first`() {
        val records = listOf(
            record(4, "module-b"),
            record(3, "module-a"),
            record(2, "module-b"),
            record(1, "module-a")
        )

        val rows = DebugCallHistoryGrouping.rows(records, "", emptyMap())
        val modules = rows.filterIsInstance<DebugCallHistoryRow.Group>()
            .filter { it.level == DebugCallHistoryRow.GroupLevel.MODULE }
        val days = rows.filterIsInstance<DebugCallHistoryRow.Group>()
            .filter { it.level == DebugCallHistoryRow.GroupLevel.DAY }
        val calls = rows.filterIsInstance<DebugCallHistoryRow.Call>()

        assertEquals(listOf("module-a", "module-b"), modules.map { it.moduleName })
        assertEquals(listOf(2, 2), modules.map { it.count })
        assertEquals(2, days.size)
        assertTrue(days.all { it.moduleName in setOf("module-a", "module-b") })
        assertEquals(listOf(3L, 1L, 4L, 2L), calls.map { it.record.id })
    }

    @Test
    fun `collapsed module hides day groups and records`() {
        val rows = DebugCallHistoryGrouping.rows(
            listOf(record(2, "module-a"), record(1, "module-b")),
            "",
            mapOf("module:module-a" to false)
        )

        assertEquals(
            listOf(
                "module:module-a:1:false",
                "module:module-b:1:true",
                "day:module-b:1970-01-01:1:true",
                "call:1"
            ),
            signatures(rows)
        )
    }

    @Test
    fun `collapsed day hides only that day`() {
        val rows = DebugCallHistoryGrouping.rows(
            listOf(record(2, "module-a"), record(1, "module-b")),
            "",
            mapOf("day:module-a:1970-01-01" to false)
        )

        assertEquals(
            listOf(
                "module:module-a:1:true",
                "day:module-a:1970-01-01:1:false",
                "module:module-b:1:true",
                "day:module-b:1970-01-01:1:true",
                "call:1"
            ),
            signatures(rows)
        )
    }

    @Test
    fun `search forces every group expanded`() {
        val rows = DebugCallHistoryGrouping.rows(
            listOf(record(2, "module-a"), record(1, "module-b")),
            "query",
            mapOf("module:module-a" to false, "day:module-b:1970-01-01" to false)
        )

        assertTrue(rows.filterIsInstance<DebugCallHistoryRow.Group>().all { it.expanded })
        assertEquals(2, rows.filterIsInstance<DebugCallHistoryRow.Call>().size)
    }

    @Test
    fun `by default only the newest day of each module is expanded`() {
        val dayOne = 1_700_000_000_000L
        val dayTwo = dayOne + 86_400_000L
        val rows = DebugCallHistoryGrouping.rows(
            listOf(
                record(3, "module-a", dayTwo),
                record(2, "module-a", dayOne),
                record(1, "module-b", dayOne)
            ),
            "",
            emptyMap()
        )
        val moduleADays = rows.filterIsInstance<DebugCallHistoryRow.Group>()
            .filter { it.level == DebugCallHistoryRow.GroupLevel.DAY && it.moduleName == "module-a" }
            .associate { it.day!! to it.expanded }

        // 最近一天展开、较早一天默认折叠
        assertEquals(
            mapOf(
                DebugCallHistoryGrouping.dayOf(record(3, "module-a", dayTwo)) to true,
                DebugCallHistoryGrouping.dayOf(record(2, "module-a", dayOne)) to false
            ),
            moduleADays
        )
        // 折叠的较早天不展示其记录，只保留最近天与另一模块的记录
        assertEquals(
            listOf(3L, 1L),
            rows.filterIsInstance<DebugCallHistoryRow.Call>().map { it.record.id }
        )
    }

    @Test
    fun `day title appends W weekday code after date`() {
        assertEquals("2026-12-15 W2", DebugCallHistoryGrouping.dayTitle("2026-12-15"))
        assertEquals("2026-12-14 W1", DebugCallHistoryGrouping.dayTitle("2026-12-14"))
        assertEquals("2026-12-13 W7", DebugCallHistoryGrouping.dayTitle("2026-12-13"))
        // 非法日期保持原样，不影响分组标题渲染
        assertEquals("not-a-day", DebugCallHistoryGrouping.dayTitle("not-a-day"))
        assertNull(DebugCallHistoryGrouping.weekdayIndex("not-a-day"))
    }

    @Test
    fun `weekday labels cover W1 through W7`() {
        val days = listOf(
            "2026-12-14" to "W1",
            "2026-12-15" to "W2",
            "2026-12-16" to "W3",
            "2026-12-17" to "W4",
            "2026-12-18" to "W5",
            "2026-12-19" to "W6",
            "2026-12-20" to "W7"
        )
        assertEquals((0..6).toList(), days.map { DebugCallHistoryGrouping.weekdayIndex(it.first) })
        assertEquals(days.map { it.second }, (0..6).map { DebugCallHistoryGrouping.weekdayLabel(it) })
    }

    @Test
    fun `blank module name uses placeholder group`() {
        val rows = DebugCallHistoryGrouping.rows(listOf(record(1, "")), "", emptyMap())
        val module = rows.filterIsInstance<DebugCallHistoryRow.Group>()
            .single { it.level == DebugCallHistoryRow.GroupLevel.MODULE }

        assertEquals(DebugCallHistoryGrouping.UNKNOWN_MODULE, module.moduleName)
    }

    @Test
    fun `recordsIn group returns full scope ignoring search`() {
        val dayOne = 1_700_000_000_000
        val dayTwo = dayOne + 86_400_000
        val records = listOf(
            record(3, "module-a", dayTwo),
            record(2, "module-a", dayOne),
            record(1, "module-b", dayOne)
        )

        val moduleGroup = DebugCallHistoryRow.Group(
            DebugCallHistoryRow.GroupLevel.MODULE,
            "module-a",
            null,
            2,
            true
        )
        val dayGroup = DebugCallHistoryRow.Group(
            DebugCallHistoryRow.GroupLevel.DAY,
            "module-a",
            DebugCallHistoryGrouping.dayOf(records[1]),
            1,
            true
        )

        assertEquals(
            listOf(3L, 2L),
            DebugCallHistoryGrouping.recordsIn(moduleGroup, records).map { it.id }
        )
        assertEquals(
            listOf(2L),
            DebugCallHistoryGrouping.recordsIn(dayGroup, records).map { it.id }
        )
    }

    @Test
    fun `relative day label marks today and yesterday`() {
        val today = java.time.LocalDate.of(2026, 12, 22)
        assertEquals("Today", DebugCallHistoryGrouping.relativeDayLabel("2026-12-22", today))
        assertEquals("Yesterday", DebugCallHistoryGrouping.relativeDayLabel("2026-12-21", today))
        assertNull(DebugCallHistoryGrouping.relativeDayLabel("2026-12-20", today))
        // 未来天与非法日期都不标记
        assertNull(DebugCallHistoryGrouping.relativeDayLabel("2026-12-23", today))
        assertNull(DebugCallHistoryGrouping.relativeDayLabel("not-a-day", today))
    }

    private fun signatures(rows: List<DebugCallHistoryRow>): List<String> = rows.map { row ->
        when (row) {
            is DebugCallHistoryRow.Group -> if (row.level == DebugCallHistoryRow.GroupLevel.MODULE) {
                "module:${row.moduleName}:${row.count}:${row.expanded}"
            } else {
                "day:${row.moduleName}:${row.day}:${row.count}:${row.expanded}"
            }

            is DebugCallHistoryRow.Call -> "call:${row.record.id}"
        }
    }

    private fun record(
        id: Long,
        module: String,
        timestamp: Long = id
    ): DebugCallRecord = DebugCallRecord(
        id = id,
        timestampMillis = timestamp,
        moduleName = module,
        className = "demo.Api",
        methodName = "call$id",
        parameterTypes = emptyList(),
        httpMethod = null,
        requestPath = null,
        success = true,
        status = "SUCCESS",
        elapsedMs = 1,
        returnType = null,
        resultKind = null,
        truncated = false,
        payloadFile = "",
        argumentFingerprint = 0L,
        scriptFingerprint = 0L,
        resultSizeChars = 0
    )
}
