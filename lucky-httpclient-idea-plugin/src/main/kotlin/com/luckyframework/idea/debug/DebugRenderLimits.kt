package com.luckyframework.idea.debug

/**
 * Result 正文的展示阈值。
 *
 * 只决定渲染载体，不截断数据，也不改变逻辑类型：正文不超过该字符数时
 * 按原格式美化、折叠、语法高亮；超过时只把正文放进纯文本编辑器，
 * 跳过 PSI、折叠、高亮与字段注释，类型标签、格式化、表格与 SpEL
 * 等工具栏能力保持不变，避免大结果卡住 EDT。
 */
internal object DebugRenderLimits {

    /**
     * 超过该字符数的正文改用纯文本渲染，用户点 Format Result 后再完整渲染。
     *
     * 3M 字符约为 3MB ASCII / 9MB 中文：尽量让大多数接口结果保持完整渲染，
     * 首次构建 PSI/折叠/高亮会明显变慢，但仍在可接受范围内。
     */
    const val MAX_RENDERED_CHARS = 3_000_000
}
