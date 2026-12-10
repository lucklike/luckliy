package com.luckyframework.idea.debug.history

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
        COLUMN_DURATION -> "${record.elapsedMs} ms"
        else -> ""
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
