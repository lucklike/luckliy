package com.luckyframework.idea.debug.history

import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import java.awt.Color

/**
 * 历史记录详情区顶部信息的 HTML 渲染。
 *
 * 方法名、状态/耗时/时间、HTTP 方法与路径、返回类型在顶部展示；
 * 模块名由上方列表的分组标题承担，参数与结果由下方的只读代码编辑器负责。
 * 颜色按当前主题动态解析，切换主题后由面板重新渲染。
 */
internal object DebugCallHistoryDetailRenderer {

    fun emptyHtml(): String {
        val secondary = hex(UIUtil.getLabelDisabledForeground())
        return "<html><body style='color:$secondary;'>" +
            "<div style='margin-top:8px;'>Select a call to inspect its arguments and result.</div>" +
            "</body></html>"
    }

    fun headerHtml(record: DebugCallRecord): String {
        val foreground = hex(UIUtil.getLabelForeground())
        val secondary = hex(UIUtil.getLabelDisabledForeground())
        val statusBackground = hex(if (record.success) SUCCESS_COLOR else FAILURE_COLOR)

        return buildString {
            // 用百分比而不是像素：HTML 的 px 在 HiDPI 下会被放大，导致详情比列表明显更大
            append("<html><body style='color:$foreground;'>")
            // 标记胶囊 + 方法全名
            append("<div style='font-size:$METHOD_SIZE;font-weight:bold;'>")
            record.tag?.takeIf { it.text.isNotBlank() }?.let { tag ->
                append(tagBadge(tag))
                append("&nbsp;")
            }
            append(escapeHtml(record.displayName))
                .append("</div>")
            // 状态胶囊 + 耗时 + 时间；准备阶段明显时耗时括号注明方法执行耗时
            append("<div style='margin-top:4px;'>")
            append(badge(record.status, statusBackground))
            append("<span style='color:$secondary;font-size:$META_SIZE;'>")
                .append("&nbsp;&nbsp;")
                .append(escapeHtml(DebugCallHistorySearch.formatDuration(record)))
                .append("&nbsp;&nbsp;·&nbsp;&nbsp;")
                .append(escapeHtml(DebugCallHistorySearch.formatTimestamp(record.timestampMillis)))
                .append("</span></div>")
            // HTTP 方法徽标 + 完整请求地址（baseUrl + path；旧记录没有 baseUrl 时只有 path）
            record.fullRequestUrl.takeIf { it.isNotBlank() }?.let { url ->
                append("<div style='margin-top:4px;'>")
                record.httpMethod?.takeIf { method -> method.isNotBlank() }?.let { method ->
                    append(badge(method, httpMethodColor(method)))
                    append("&nbsp;")
                }
                append("<span style='font-size:$META_SIZE;'>")
                    .append(escapeHtml(url))
                    .append("</span></div>")
            }
            // 返回类型；模块名由上方的分组标题承担，不再重复展示
            record.returnType?.takeIf { it.isNotBlank() }?.let {
                append("<div style='margin-top:2px;color:$secondary;font-size:$META_SIZE;'>")
                    .append("Return type: ").append(escapeHtml(it))
                    .append("</div>")
            }

            // 只有旧版本保存的历史可能被截断：提示当前快照不完整
            if (record.truncated) {
                append("<div style='margin-top:8px;color:$secondary;font-size:$HINT_SIZE;font-style:italic;'>")
                    .append("Large arguments or results are truncated in this history.")
                    .append("</div>")
            }
            append("</body></html>")
        }
    }

    /**
     * 对比视图的列头：#序号、调用时间、状态与耗时。
     *
     * 列头用 HTML 而不是纯文本，状态颜色与列表的 SUCCESS/FAILURE 配色保持一致；
     * 字号使用百分比，HiDPI 下与详情页顶部信息同步缩放。
     */
    fun compareColumnTitleHtml(record: DebugCallRecord, index: Int): String {
        val secondary = hex(UIUtil.getLabelDisabledForeground())
        val statusColor = hex(if (record.success) SUCCESS_COLOR else FAILURE_COLOR)
        return "<html><div style='font-size:$METHOD_SIZE;'><b>#${index + 1}</b>&nbsp;" +
            "<span style='color:$secondary;font-size:$META_SIZE;'>" +
            escapeHtml(DebugCallHistorySearch.formatTimeOfDay(record.timestampMillis)) +
            "</span></div>" +
            "<div style='font-size:$META_SIZE;'>" +
            "<span style='color:$statusColor;font-weight:bold;'>" + escapeHtml(record.status) +
            "</span><span style='color:$secondary;'>&nbsp;&nbsp;" +
            escapeHtml(DebugCallHistorySearch.formatDuration(record)) +
            "</span></div></html>"
    }

    /**
     * 对比视图顶部信息：被选中的方法与逐项对照表。
     *
     * [selected] 为用户选中的全部记录，[shown] 为实际展示的前几条；两者数量
     * 不同时在副标题中说明。对照表同一行的取值不完全相同时，取值单元格加粗并
     * 使用强调色，相同的行保持普通前景色，便于一眼定位差异。
     * 表格占满整行宽度且不设左侧描述列：n 个取值列均分全宽，
     * 使每个 #n 列的起点与下方编辑器列（两列 diff 左右各半、
     * 多列 GridLayout 均分）严格对齐。
     */
    fun compareHeaderHtml(
        selected: List<DebugCallRecord>,
        shown: List<DebugCallRecord>
    ): String {
        if (shown.isEmpty()) {
            return emptyHtml()
        }
        val foreground = hex(UIUtil.getLabelForeground())
        val secondary = hex(UIUtil.getLabelDisabledForeground())
        val diff = hex(DIFF_COLOR)
        val names = selected.map { it.displayName }.distinct()
        return buildString {
            append("<html><body style='color:$foreground;'>")
            append("<div style='font-size:$METHOD_SIZE;font-weight:bold;'>")
                .append(escapeHtml(names.first()))
            if (names.size > 1) {
                append("<span style='font-weight:normal;'> +")
                    .append(names.size - 1)
                    .append(" more</span>")
            }
            append("</div>")
            append("<div style='margin-top:2px;color:$secondary;font-size:$META_SIZE;'>")
                .append("Comparing ")
                .append(shown.size)
                .append(if (shown.size == 1) " call" else " calls")
            if (shown.size < selected.size) {
                append(" (the first ").append(shown.size).append(" of ")
                    .append(selected.size).append(" selected)")
            }
            append("</div>")
            val columnWidth = 100 / shown.size
            append("<table width='100%' cellspacing='0' cellpadding='2' style='font-size:$META_SIZE;margin-top:6px;'>")
            append("<tr>")
            shown.indices.forEach { index ->
                append("<td width='").append(columnWidth)
                    .append("%' style='color:$secondary;'><b>#").append(index + 1).append("</b></td>")
            }
            append("</tr>")
            appendCompareRow(
                shown.map { DebugCallHistorySearch.formatTimestamp(it.timestampMillis) },
                secondary,
                diff,
                columnWidth
            )
            appendCompareRow(shown.map { it.status }, secondary, diff, columnWidth)
            appendCompareRow(
                shown.map { DebugCallHistorySearch.formatDuration(it) },
                secondary,
                diff,
                columnWidth
            )
            appendCompareRow(shown.map { it.requestLabel }, secondary, diff, columnWidth)
            appendCompareRow(shown.map { it.moduleName }, secondary, diff, columnWidth)
            appendCompareRow(shown.map { it.returnType.orEmpty() }, secondary, diff, columnWidth)
            append("</table>")
            append("<div style='margin-top:6px;color:$secondary;font-size:$HINT_SIZE;'>")
                .append("Two calls open the side-by-side diff; three or four are compared in columns. ")
                .append(if (SystemInfo.isMac) "⌘-click" else "Ctrl-click")
                .append(" rows in the list to add or remove calls from this comparison.")
                .append("</div>")
            append("</body></html>")
        }
    }

    /** 对照表的一行：取值的单元格在存在差异时加粗并使用强调色；列宽与表头 #n 列一致。 */
    private fun StringBuilder.appendCompareRow(
        values: List<String>,
        labelColor: String,
        diffColor: String,
        columnWidth: Int
    ) {
        val trimmed = values.map { it.trim() }
        val differs = trimmed.distinct().size > 1
        append("<tr>")
        trimmed.forEach { value ->
            // 取值列内留一点左侧空隙，不另设间隔列以免破坏与编辑器的对齐
            if (differs) {
                append("<td width='").append(columnWidth)
                    .append("%' style='color:").append(diffColor).append(";font-weight:bold;'>")
            } else {
                append("<td width='").append(columnWidth).append("%'>")
            }
            append("&nbsp;&nbsp;")
            if (value.isEmpty()) {
                append("<span style='color:").append(labelColor).append(";'>&mdash;</span>")
            } else {
                append(escapeHtml(value))
            }
            append("</td>")
        }
        append("</tr>")
    }

    /** 状态/HTTP 方法徽标：浅色底块 + 白色粗体文字。 */
    private fun badge(text: String, background: String): String =
        "<span style='background-color:$background;color:#FFFFFF;font-weight:bold;font-size:$META_SIZE;'>&nbsp;" +
            escapeHtml(text) + "&nbsp;</span>"

    /**
     * 用户标记：底色取标记色，文字色按亮度自动选黑/白（HTML 无圆角）。
     *
     * Swing HTML 不支持 CSS 渐变，渐变标记用两端混合色近似整体观感。
     */
    private fun tagBadge(tag: DebugCallTag): String {
        val start = DebugCallTagColors.parse(tag.color)
        val background = if (tag.gradient) {
            val end = tag.colorEnd?.takeIf { it.isNotBlank() }
                ?.let(DebugCallTagColors::parse)
            if (end != null) DebugCallTagColors.blend(start, end) else start
        } else {
            start
        }
        val foreground = DebugCallTagColors.foregroundFor(background)
        return "<span style='background-color:${hex(background)};color:${hex(foreground)};" +
            "font-size:$META_SIZE;'>&nbsp;" + escapeHtml(tag.text) + "&nbsp;</span>"
    }

    private fun httpMethodColor(method: String): String {
        val bright = JBColor.isBright()
        return when (method.uppercase()) {
            "GET" -> if (bright) "#2C8A46" else "#3FA85B"
            "POST" -> if (bright) "#2F6FBE" else "#4385D6"
            "PUT" -> if (bright) "#B97A0C" else "#D39422"
            "DELETE" -> if (bright) "#B33B33" else "#CC4C43"
            "PATCH" -> if (bright) "#0E7F7F" else "#229999"
            "HEAD" -> if (bright) "#7150A8" else "#8A69C4"
            "OPTIONS" -> if (bright) "#5B6B7C" else "#75879A"
            else -> if (bright) "#6E7681" else "#8B949E"
        }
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

    private fun hex(color: Color): String = String.format("#%06X", color.rgb and 0xFFFFFF)

    /**
     * 详情相对字号。
     *
     * 使用百分比而不是像素：HTML 的 px 在 HiDPI 下会被放大，导致详情明显大于
     * 记录列表；百分比以 HTML 默认字体为基准，缩放行为与列表字体一致。
     */
    private const val METHOD_SIZE = "110%"
    private const val META_SIZE = "100%"
    private const val HINT_SIZE = "90%"

    private val SUCCESS_COLOR = JBColor(Color(0x2C8A46), Color(0x3FA85B))
    private val FAILURE_COLOR = JBColor(Color(0xB33B33), Color(0xCC4C43))

    /** 对比视图中取值不同的单元格颜色：与 PUT 同色系的琥珀色，只看差异时不刺眼。 */
    private val DIFF_COLOR = JBColor(Color(0xB97A0C), Color(0xD39422))

    /**
     * 代码页中差异片段的底色：与对照表强调色同系的半透明琥珀色。
     *
     * 同一对象被多个只读编辑器共用；JBColor 在绘制时按当前主题解析，
     * 切换主题后无需重新安装高亮器。
     */
    fun diffHighlightAttributes(): TextAttributes = DIFF_HIGHLIGHT

    private val DIFF_HIGHLIGHT = TextAttributes().apply {
        backgroundColor = JBColor(Color(0xF6DFA8), Color(0x574114))
    }
}
