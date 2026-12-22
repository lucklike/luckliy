package com.luckyframework.idea.debug.history

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * 历史列表中的一行：分组标题或实际调用记录。
 *
 * 分组分两级：先按模块（项目）分组，再按调用发生的自然日分组；
 * 两级分组都可展开/折叠，也都可以整体删除。
 */
internal sealed interface DebugCallHistoryRow {

    enum class GroupLevel {
        /** 模块（项目）分组。 */
        MODULE,

        /** 模块内的日期（天）分组。 */
        DAY
    }

    /**
     * 分组标题。
     *
     * [day] 仅 [GroupLevel.DAY] 有值；[count] 是当前过滤条件下该分组的记录数。
     * [key] 用于折叠状态与删除定位，模块与日期分组的 key 互不冲突。
     */
    data class Group(
        val level: GroupLevel,
        val moduleName: String,
        val day: String?,
        val count: Int,
        val expanded: Boolean
    ) : DebugCallHistoryRow {
        val key: String
            get() = when (level) {
                GroupLevel.MODULE -> "module:$moduleName"
                GroupLevel.DAY -> "day:$moduleName:$day"
            }
    }

    /** 一条调用记录。 */
    data class Call(val record: DebugCallRecord) : DebugCallHistoryRow
}

/**
 * 调用历史的两级分组规则。
 *
 * 模块按名称（不区分大小写）排序；模块内按日期倒序（最新一天在前），
 * 组内保持传入顺序（最新在前）。默认每个模块只展开最近一天的记录，较早
 * 的日期分组折叠；模块分组默认展开。[groupOverrides] 保存用户手动切换过
 * 的分组的显式展开状态（key -> 是否展开），未记录的分组使用上述默认策略。
 * 搜索时强制展开所有分组，避免命中的记录被折叠状态隐藏；清空搜索后恢复。
 */
internal object DebugCallHistoryGrouping {

    /** 记录没有模块名时的分组标题。 */
    const val UNKNOWN_MODULE = "No module"

    private val DAY_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    private val WEEKDAY_LABELS = listOf("W1", "W2", "W3", "W4", "W5", "W6", "W7")

    fun moduleOf(record: DebugCallRecord): String =
        record.moduleName.ifBlank { UNKNOWN_MODULE }

    /** 记录发生日期（系统时区），用于日期分组与按天删除。 */
    fun dayOf(record: DebugCallRecord): String =
        DAY_FORMAT.format(Instant.ofEpochMilli(record.timestampMillis).atZone(ZoneId.systemDefault()))

    /** 日期对应的星期序号（周一为 0、周日为 6）；非法日期返回 null。 */
    fun weekdayIndex(day: String): Int? {
        val date = try {
            LocalDate.parse(day)
        } catch (_: DateTimeParseException) {
            return null
        }
        return date.dayOfWeek.value - 1
    }

    /** 星期序号对应的 W 编码（W1=周一 … W7=周日；越界时返回空字符串）。 */
    fun weekdayLabel(index: Int): String = WEEKDAY_LABELS.getOrElse(index) { "" }

    /** 日期分组标题：日期后附星期编码，如 `2026-12-15 W2`。 */
    fun dayTitle(day: String): String {
        val index = weekdayIndex(day) ?: return day
        return "$day ${weekdayLabel(index)}"
    }

    /**
     * 相对今天的日期标签：今天返回 "Today"、昨天返回 "Yesterday"，其余及非法日期返回 null。
     *
     * [today] 默认取系统时区当前日期，便于测试注入。
     */
    fun relativeDayLabel(day: String, today: LocalDate = LocalDate.now()): String? {
        val date = try {
            LocalDate.parse(day)
        } catch (_: DateTimeParseException) {
            return null
        }
        return when (ChronoUnit.DAYS.between(date, today)) {
            0L -> "Today"
            1L -> "Yesterday"
            else -> null
        }
    }

    fun rows(
        records: List<DebugCallRecord>,
        query: String,
        groupOverrides: Map<String, Boolean>
    ): List<DebugCallHistoryRow> {
        if (records.isEmpty()) {
            return emptyList()
        }
        val modules = LinkedHashMap<String, MutableList<DebugCallRecord>>()
        records.forEach { record ->
            modules.getOrPut(moduleOf(record)) { ArrayList() }.add(record)
        }
        val rows = ArrayList<DebugCallHistoryRow>(records.size + modules.size * 2)
        modules.entries
            .sortedBy { it.key.lowercase() }
            .forEach { (module, moduleRecords) ->
                // 模块分组默认展开，用户显式切换过则以覆盖为准
                val moduleExpanded = query.isNotBlank() ||
                    (groupOverrides["module:$module"] ?: true)
                rows += DebugCallHistoryRow.Group(
                    DebugCallHistoryRow.GroupLevel.MODULE,
                    module,
                    null,
                    moduleRecords.size,
                    moduleExpanded
                )
                if (moduleExpanded) {
                    appendDayGroups(rows, module, moduleRecords, query, groupOverrides)
                }
            }
        return rows
    }

    private fun appendDayGroups(
        rows: MutableList<DebugCallHistoryRow>,
        module: String,
        moduleRecords: List<DebugCallRecord>,
        query: String,
        groupOverrides: Map<String, Boolean>
    ) {
        val days = LinkedHashMap<String, MutableList<DebugCallRecord>>()
        moduleRecords.forEach { record ->
            days.getOrPut(dayOf(record)) { ArrayList() }.add(record)
        }
        // 日期倒序，第一条即最近一天：默认只展开最近一天，较早的折叠
        days.entries.sortedByDescending { it.key }.forEachIndexed { index, (day, dayRecords) ->
            val dayExpanded = query.isNotBlank() ||
                (groupOverrides["day:$module:$day"] ?: (index == 0))
            rows += DebugCallHistoryRow.Group(
                DebugCallHistoryRow.GroupLevel.DAY,
                module,
                day,
                dayRecords.size,
                dayExpanded
            )
            if (dayExpanded) {
                dayRecords.forEach { rows += DebugCallHistoryRow.Call(it) }
            }
        }
    }

    /**
     * 分组覆盖的记录（不受当前搜索过滤影响）。
     *
     * 删除模块/日期分组时使用全量记录，避免搜索态下删掉可见记录后
     * 隐藏记录仍留在分组里；菜单中的数量也用该结果计算。
     */
    fun recordsIn(
        group: DebugCallHistoryRow.Group,
        records: List<DebugCallRecord>
    ): List<DebugCallRecord> = when (group.level) {
        DebugCallHistoryRow.GroupLevel.MODULE ->
            records.filter { moduleOf(it) == group.moduleName }

        DebugCallHistoryRow.GroupLevel.DAY ->
            records.filter {
                moduleOf(it) == group.moduleName && dayOf(it) == group.day
            }
    }
}
