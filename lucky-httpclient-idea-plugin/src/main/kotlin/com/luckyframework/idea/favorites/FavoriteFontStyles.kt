package com.luckyframework.idea.favorites

import com.intellij.ui.SimpleTextAttributes

/**
 * 收藏夹名称的字体样式。
 *
 * 持久化为逗号分隔的 token（如 `bold,italic`）：
 * - `null` 表示默认样式（加粗、颜色跟随收藏夹颜色），旧收藏夹保持原样；
 * - 空字符串表示显式的无样式（普通字体）。
 *
 * 样式是多选组合，菜单里用平台 ToggleAction 的原生勾选列表示。
 */
internal object FavoriteFontStyles {

    enum class Style(val token: String, val label: String, val attribute: Int) {
        BOLD("bold", "Bold", SimpleTextAttributes.STYLE_BOLD),
        ITALIC("italic", "Italic", SimpleTextAttributes.STYLE_ITALIC),
        UNDERLINE("underline", "Underline", SimpleTextAttributes.STYLE_UNDERLINE),
        STRIKETHROUGH("strikethrough", "Strikethrough", SimpleTextAttributes.STYLE_STRIKEOUT)
    }

    /** 持久化的样式集合；[value] 为 null 时返回默认的加粗。 */
    fun parse(value: String?): Set<Style> =
        if (value == null) setOf(Style.BOLD) else parseTokens(value)

    fun parseTokens(value: String): Set<Style> =
        value.split(',')
            .mapNotNull { token ->
                val trimmed = token.trim()
                Style.entries.firstOrNull { it.token == trimmed }
            }
            .toSet()

    /** 序列化为稳定的顺序，避免勾选顺序不同导致 XML 抖动。 */
    fun serialize(styles: Set<Style>): String =
        Style.entries.filter { it in styles }.joinToString(",") { it.token }

    fun styleMask(styles: Set<Style>): Int =
        styles.fold(SimpleTextAttributes.STYLE_PLAIN) { mask, style -> mask or style.attribute }
}
