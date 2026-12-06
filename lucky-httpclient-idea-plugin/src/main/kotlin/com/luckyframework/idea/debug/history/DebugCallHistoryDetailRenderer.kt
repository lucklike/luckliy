package com.luckyframework.idea.debug.history

import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import java.awt.Color

/**
 * 历史记录详情区顶部信息的 HTML 渲染。
 *
 * 方法名、状态/耗时/时间、HTTP 方法与路径、模块与返回类型在顶部展示；
 * Arguments / Result / Script 由下方的只读代码编辑器负责。颜色按当前
 * 主题动态解析，切换主题后由面板重新渲染。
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
            // 状态胶囊 + 耗时 + 时间
            append("<div style='margin-top:4px;'>")
            append(badge(record.status, statusBackground))
            append("<span style='color:$secondary;font-size:$META_SIZE;'>")
                .append("&nbsp;&nbsp;").append(record.elapsedMs).append(" ms")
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
            // 模块与返回类型
            append("<div style='margin-top:2px;color:$secondary;font-size:$META_SIZE;'>")
                .append("Module: ").append(escapeHtml(record.moduleName))
            record.returnType?.takeIf { it.isNotBlank() }?.let {
                append("&nbsp;&nbsp;·&nbsp;&nbsp;Return type: ").append(escapeHtml(it))
            }
            append("</div>")

            if (record.truncated) {
                append("<div style='margin-top:8px;color:$secondary;font-size:$HINT_SIZE;font-style:italic;'>")
                    .append("Large arguments or results are truncated in this history.")
                    .append("</div>")
            }
            append("<div style='margin-top:8px;color:$secondary;font-size:$HINT_SIZE;'>")
                .append("Double-click the record or use the open icon to reopen the method ")
                .append("with these arguments and script.")
                .append("</div>")
            append("</body></html>")
        }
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
    private const val METHOD_SIZE = "95%"
    private const val META_SIZE = "85%"
    private const val HINT_SIZE = "80%"

    private val SUCCESS_COLOR = JBColor(Color(0x2C8A46), Color(0x3FA85B))
    private val FAILURE_COLOR = JBColor(Color(0xB33B33), Color(0xCC4C43))
}
