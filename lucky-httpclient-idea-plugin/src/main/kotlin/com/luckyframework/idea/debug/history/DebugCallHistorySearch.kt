package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.DebugElapsedFormat
import com.luckyframework.idea.debug.invoke.DebugTarget
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 历史列表的列定义、显示文本、过滤与高亮规则。
 *
 * 过滤同时覆盖表格四列（Time/Method/Status/Duration）与记录中的原始信息
 * （完整类名、请求路径、参数、结果）；高亮只作用于表格列文本，保证用户
 * 看到的命中片段与过滤条件一致。纯函数，便于单测。
 */
object DebugCallHistorySearch {

    const val COLUMN_TIME = 0
    const val COLUMN_METHOD = 1
    const val COLUMN_STATUS = 2
    const val COLUMN_DURATION = 3

    val COLUMNS = arrayOf("Time", "Method", "Status", "Duration")

    private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val TIME_OF_DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    /** 详情/提示使用的完整日期时间格式。 */
    fun formatTimestamp(timestampMillis: Long): String =
        TIME_FORMAT.format(Instant.ofEpochMilli(timestampMillis).atZone(ZoneId.systemDefault()))

    /** 列表 Time 列：日期已由天分组承载，这里只显示时分秒。 */
    fun formatTimeOfDay(timestampMillis: Long): String =
        TIME_OF_DAY_FORMAT.format(Instant.ofEpochMilli(timestampMillis).atZone(ZoneId.systemDefault()))

    /** 某一列用于显示与过滤的文本。 */
    fun cellText(record: DebugCallRecord, column: Int): String = when (column) {
        COLUMN_TIME -> formatTimeOfDay(record.timestampMillis)
        COLUMN_METHOD -> shortMethodName(record)
        COLUMN_STATUS -> if (record.success) "SUCCESS" else record.status
        COLUMN_DURATION -> formatDuration(record)
        else -> ""
    }

    /**
     * 准备阶段耗时达到该阈值才在 Duration 中展开方法执行耗时。
     *
     * 首次调用取工厂 bean/创建代理会触发容器初始化，准备耗时通常达数百毫秒；
     * 之后的普通调用准备只有几毫秒，保持单值展示更紧凑。
     */
    private const val STAGE_DETAIL_MIN_MS = 50L

    /** 容器启动耗时达到该阈值才在 Duration 中附带展示（低于 1 秒按普通调用处理）。 */
    private const val STARTUP_DETAIL_MIN_MS = 1_000L

    /** 该记录是否需要把准备阶段与方法执行区分开。 */
    fun hasStageSplit(record: DebugCallRecord): Boolean =
        record.prepareMs >= STAGE_DETAIL_MIN_MS && record.executeMs >= 0L

    /** 该记录是否在调用前触发了容器启动（编译 + launcher 进程 + Spring 启动）。 */
    fun hasStartup(record: DebugCallRecord): Boolean =
        record.startupMs >= STARTUP_DETAIL_MIN_MS

    /**
     * Duration 括号内的补充信息（startup 在前，按发生顺序）；
     * 没有值得展示的阶段时返回 null。
     */
    fun durationSuffix(record: DebugCallRecord): String? {
        val parts = ArrayList<String>(2)
        if (hasStartup(record)) {
            parts += "startup ${DebugElapsedFormat.format(record.startupMs)}"
        }
        if (hasStageSplit(record)) {
            parts += "exec ${DebugElapsedFormat.format(record.executeMs)}"
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /**
     * Duration 列与详情共用的耗时文本。
     *
     * [DebugCallRecord.elapsedMs] 是方法调用本身的耗时（含首次准备）；
     * 调用前触发了容器启动时用括号补上启动耗时，准备阶段明显时
     * 再补充方法执行耗时，避免把“等容器”误读成方法本身慢。
     * 数值按量级切换单位，见 [DebugElapsedFormat]。
     */
    fun formatDuration(record: DebugCallRecord): String {
        val elapsed = DebugElapsedFormat.format(record.elapsedMs)
        val suffix = durationSuffix(record) ?: return elapsed
        return "$elapsed ($suffix)"
    }

    /**
     * 列表悬停提示的阶段耗时拆分；没有任何阶段数据（旧记录）时返回 null。
     *
     * 容器启动不属于 [DebugCallRecord.elapsedMs]，单独列出才能解释
     * “这次为什么等了很久”；准备阶段失败时 executeMs 为 -1，只显示已测部分。
     */
    fun durationTooltip(record: DebugCallRecord): String? {
        val parts = ArrayList<String>(4)
        if (record.startupMs >= 0L) {
            parts += "Container startup ${DebugElapsedFormat.format(record.startupMs)}"
        }
        if (record.prepareMs >= 0L) {
            parts += "Prepare ${DebugElapsedFormat.format(record.prepareMs)}"
        }
        if (record.executeMs >= 0L) {
            parts += "Execute ${DebugElapsedFormat.format(record.executeMs)}"
        }
        if (parts.isEmpty()) {
            return null
        }
        parts += "Total ${DebugElapsedFormat.format(record.elapsedMs)}"
        return parts.joinToString(" · ")
    }

    /** 方法列短名：简单类名 + 方法名；完整类名放在 tooltip。 */
    fun shortMethodName(record: DebugCallRecord): String =
        record.className.substringAfterLast('.') + "#" + record.methodName

    /**
     * 记录是否命中查询词。
     *
     * 先匹配表格四列，再回退到记录搜索文本（完整类名、路径、参数、结果）；
     * 查询词为空白时不过滤。
     */
    fun matches(record: DebugCallRecord, query: String): Boolean {
        if (query.isBlank()) {
            return true
        }
        val lower = query.lowercase()
        for (column in COLUMNS.indices) {
            if (cellText(record, column).lowercase().contains(lower)) {
                return true
            }
        }
        // Time 列只显示时分秒；仍允许按完整日期时间检索记录
        if (formatTimestamp(record.timestampMillis).contains(lower)) {
            return true
        }
        // Duration 列已按量级切换单位；仍允许按原始毫秒值检索（如 3395、3395 ms）
        if ("${record.elapsedMs} ms".contains(lower)) {
            return true
        }
        return record.searchText.contains(lower)
    }

    /**
     * 高亮单元格文本中的查询词。
     *
     * 没有命中时原样返回纯文本（避免不必要的 HTML 解析）；命中时返回 HTML，
     * 匹配片段使用调用方传入的背景/前景色，其余文本继承单元格前景色。
     */
    fun highlight(text: String, query: String, background: String, foreground: String): String {
        if (text.isEmpty() || query.isBlank()) {
            return text
        }
        val lowerQuery = query.lowercase()
        val lowerText = text.lowercase()
        if (!lowerText.contains(lowerQuery)) {
            return text
        }
        val html = StringBuilder("<html>")
        var index = 0
        while (index < text.length) {
            val match = lowerText.indexOf(lowerQuery, index)
            if (match < 0) {
                html.append(escapeHtml(text.substring(index)))
                break
            }
            html.append(escapeHtml(text.substring(index, match)))
            html.append("<span style=\"background-color:")
                .append(background)
                .append(";color:")
                .append(foreground)
                .append(";\">")
                .append(escapeHtml(text.substring(match, match + query.length)))
                .append("</span>")
            index = match + query.length
        }
        return html.append("</html>").toString()
    }

    private fun escapeHtml(text: String): String = buildString(text.length) {
        text.forEach { char ->
            when (char) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(char)
            }
        }
    }
}

/**
 * 方法维度的过滤条件。
 *
 * 从调试标签右键「Show Call History」进入时生成：只保留同一方法（类名 +
 * 方法名；参数类型列表非空时还要求签名一致）的调用记录，与搜索框的
 * 文本过滤叠加使用——先按方法范围收窄，再在范围内按文本过滤。
 */
data class DebugCallMethodFilter(
    val className: String,
    val methodName: String,
    val parameterTypes: List<String> = emptyList()
) {

    /** 工具栏过滤标签的短文案：简单类名#方法名。 */
    val label: String get() = className.substringAfterLast('.') + "#" + methodName

    /** tooltip：完整类名与参数类型，重载方法也能区分。 */
    val tooltip: String
        get() = buildString {
            append(className).append('#').append(methodName)
            append('(').append(parameterTypes.joinToString(", ")).append(')')
        }

    fun matches(record: DebugCallRecord): Boolean =
        record.className == className &&
            record.methodName == methodName &&
            (parameterTypes.isEmpty() || record.parameterTypes == parameterTypes)

    companion object {
        fun of(target: DebugTarget): DebugCallMethodFilter =
            DebugCallMethodFilter(target.className, target.methodName, target.parameterTypes)
    }
}
