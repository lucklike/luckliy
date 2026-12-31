package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.DebugRenderLimits

/**
 * 历史详情/对比正文的展示截断守卫。
 *
 * 单条结果正文的存储硬上限是 [DebugCallHistoryService.MAX_RESULT_HARD_CAP_CHARS]
 * （100MB 字符）。而 [DebugRenderLimits.MAX_RENDERED_CHARS] 只决定要不要建 PSI、
 * 折叠与高亮，并不截断写进编辑器的正文——把上百 MB 文本一次性 `setText` 到 Swing
 * 文档、或喂给平台 diff，都会在 EDT 上做 O(n) 建行索引/排版而冻结界面。
 *
 * 这里补一层「实际展示上限」：正文不超过 [MAX_DISPLAYED_CHARS] 时原样返回（沿用
 * 既有完整渲染）；超过时只保留有界前缀并追加一行截断提示，调用方据此把编辑器
 * 退回纯文本、跳过 PSI/折叠/格式化，完整正文仍可通过复制获取。
 */
internal object DebugCallHistoryRenderGuard {

    /**
     * 实际写进编辑器的正文上限：与 [DebugRenderLimits.MAX_RENDERED_CHARS] 对齐，
     * 保证不超过该阈值的正文仍走原有的完整渲染，只有更大的才截断预览。
     */
    const val MAX_DISPLAYED_CHARS = DebugRenderLimits.MAX_RENDERED_CHARS

    /** 正文是否超出展示上限、需要截断为预览。 */
    fun isOversized(text: String): Boolean = text.length > MAX_DISPLAYED_CHARS

    /**
     * 生成用于编辑器展示的正文：不超上限原样返回，超限截断为有界前缀并追加提示行。
     */
    fun preview(text: String): String {
        if (!isOversized(text)) {
            return text
        }
        val total = text.length
        return text.substring(0, MAX_DISPLAYED_CHARS) +
            "\n\n… [Content truncated: showing first " + MAX_DISPLAYED_CHARS +
            " of " + total + " characters. Use Copy to get the full text.]"
    }
}
