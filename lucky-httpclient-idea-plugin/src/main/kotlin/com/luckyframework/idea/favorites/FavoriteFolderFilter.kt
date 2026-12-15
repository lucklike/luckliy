package com.luckyframework.idea.favorites

import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * 收藏夹文件夹过滤条件：按图标颜色与文件夹图标多选过滤收藏树。
 *
 * 颜色与图标两个维度各自为 OR（多选任一命中即可），维度之间为 AND；
 * 空集合表示该维度不限制，两者都为空时不过滤。颜色键统一规范化为
 * 大写 `#RRGGBB`，未设置或非法颜色归为 [DEFAULT_COLOR]；图标键使用
 * [FavoriteFolderIcons.normalize] 归一化，默认图标为 [FavoriteFolderIcons.DEFAULT]。
 */
internal data class FavoriteFolderFilter(
    val colors: Set<String> = emptySet(),
    val icons: Set<String> = emptySet()
) {

    private val normalizedColors: Set<String> = colors.mapTo(LinkedHashSet()) { normalizeColor(it) }

    private val normalizedIcons: Set<String> = icons.mapTo(LinkedHashSet()) { iconKeyOf(it) }

    /** 是否设置了任意过滤条件；未激活时所有文件夹都匹配。 */
    val isActive: Boolean get() = normalizedColors.isNotEmpty() || normalizedIcons.isNotEmpty()

    /** 当前选中的颜色过滤键（按选择顺序）。 */
    val selectedColors: List<String> get() = normalizedColors.toList()

    /** 当前选中的图标过滤键（按选择顺序）。 */
    val selectedIcons: List<String> get() = normalizedIcons.toList()

    fun matches(folder: LuckyFavoriteFolder): Boolean = matchesColor(folder) && matchesIcon(folder)

    fun matchesColor(folder: LuckyFavoriteFolder): Boolean =
        normalizedColors.isEmpty() || colorKeyOf(folder.color) in normalizedColors

    fun matchesIcon(folder: LuckyFavoriteFolder): Boolean =
        normalizedIcons.isEmpty() || iconKeyOf(folder.icon) in normalizedIcons

    /** 指定颜色过滤键是否处于选中状态。 */
    internal fun selectsColor(color: String?): Boolean = normalizeColor(color) in normalizedColors

    /** 指定图标过滤键是否处于选中状态。 */
    internal fun selectsIcon(icon: String?): Boolean = iconKeyOf(icon) in normalizedIcons

    /** 切换一个颜色过滤项；选中则取消，未选中则加入。 */
    fun toggleColor(color: String): FavoriteFolderFilter {
        val key = normalizeColor(color)
        val next = LinkedHashSet(normalizedColors)
        if (!next.remove(key)) {
            next += key
        }
        return copy(colors = next, icons = normalizedIcons)
    }

    /** 切换一个图标过滤项；[icon] 为空表示默认文件夹图标。 */
    fun toggleIcon(icon: String?): FavoriteFolderFilter {
        val key = iconKeyOf(icon)
        val next = LinkedHashSet(normalizedIcons)
        if (!next.remove(key)) {
            next += key
        }
        return copy(colors = normalizedColors, icons = next)
    }

    /** 清空颜色过滤条件，保留图标过滤条件。 */
    fun clearColors(): FavoriteFolderFilter = FavoriteFolderFilter(emptySet(), normalizedIcons)

    /** 清空图标过滤条件，保留颜色过滤条件。 */
    fun clearIcons(): FavoriteFolderFilter = FavoriteFolderFilter(normalizedColors, emptySet())

    companion object {

        /** 颜色过滤键：未设置颜色或非法色值统一使用该标记，与真实色值区分。 */
        const val DEFAULT_COLOR: String = "default"

        /** 未设置任何过滤条件的空过滤。 */
        val EMPTY: FavoriteFolderFilter = FavoriteFolderFilter()

        /** 收藏夹颜色的规范化过滤键：合法色值统一为大写 `#RRGGBB`，其余归为默认色。 */
        fun colorKeyOf(color: String?): String {
            val value = color?.trim().orEmpty()
            if (value.isEmpty() || value.equals(DEFAULT_COLOR, ignoreCase = true)) {
                return DEFAULT_COLOR
            }
            val parsed = FavoriteColors.parse(value) ?: return DEFAULT_COLOR
            return colorHexOf(parsed)
        }

        /** 规范化颜色过滤键；`default` 等非色值字符串归为 [DEFAULT_COLOR]。 */
        fun normalizeColor(color: String?): String = colorKeyOf(color)

        /** 收藏夹图标的规范化过滤键。 */
        fun iconKeyOf(icon: String?): String = FavoriteFolderIcons.normalize(icon)
    }
}

/** 颜色过滤候选项；[colorHex] 为 null 表示默认色（空心圆）。 */
internal data class FavoriteFilterColorOption(
    val key: String,
    val label: String,
    val colorHex: String?
)

/** 图标过滤候选项；[icon] 使用默认色绘制，形状与文件夹图标一致。 */
internal data class FavoriteFilterIconOption(
    val id: String,
    val label: String,
    val icon: Icon
)

/**
 * 过滤候选项收集。
 *
 * 只列出当前收藏夹列表中实际使用的颜色与图标：颜色按「默认色、预设色板、
 * 自定义色」排序，图标顺序与图标选择面板一致，避免出现列表中不存在的
 * 选项导致永远无法命中。
 */
internal object FavoriteFolderFilterOptions {

    fun colors(folders: List<LuckyFavoriteFolder>): List<FavoriteFilterColorOption> {
        val used = LinkedHashSet<String>()
        collectFolders(folders) { used += FavoriteFolderFilter.colorKeyOf(it.color) }
        val options = ArrayList<FavoriteFilterColorOption>()
        if (FavoriteFolderFilter.DEFAULT_COLOR in used) {
            options += FavoriteFilterColorOption(FavoriteFolderFilter.DEFAULT_COLOR, "Default", null)
        }
        val paletteKeys = HashSet<String>()
        FavoriteColors.palette.forEach { (name, hex) ->
            val key = FavoriteFolderFilter.colorKeyOf(hex)
            paletteKeys += key
            if (key in used) {
                options += FavoriteFilterColorOption(key, name, hex)
            }
        }
        // 列表中实际使用的自定义色按出现顺序追加在预设色板之后
        used.filter { it != FavoriteFolderFilter.DEFAULT_COLOR && it !in paletteKeys }
            .forEach { key -> options += FavoriteFilterColorOption(key, key, key) }
        return options
    }

    fun icons(folders: List<LuckyFavoriteFolder>): List<FavoriteFilterIconOption> {
        val used = HashSet<String>()
        collectFolders(folders) { used += FavoriteFolderFilter.iconKeyOf(it.icon) }
        return FavoriteFolderIcons.options
            .filter { (id, _) -> id in used }
            .map { (id, label) ->
                FavoriteFilterIconOption(id, label, FavoriteIcons.folder(null, id))
            }
    }

    private fun collectFolders(
        folders: List<LuckyFavoriteFolder>,
        action: (LuckyFavoriteFolder) -> Unit
    ) {
        folders.forEach { folder ->
            action(folder)
            collectFolders(folder.folders, action)
        }
    }
}

/**
 * 过滤弹窗内容：颜色色块网格 + 图标网格 + Clear Filter 按钮。
 *
 * 点击任意选项立即把新条件通过 [onChange] 交给收藏页重建树，弹窗保持打开
 * 便于连续多选；Clear Filter 在没有任何条件时禁用，清空后恢复完整收藏树。
 */
internal class FavoriteFolderFilterContent(
    folders: List<LuckyFavoriteFolder>,
    initial: FavoriteFolderFilter,
    private val onChange: (FavoriteFolderFilter) -> Unit
) {

    private var current: FavoriteFolderFilter = initial

    private val colorButtons = LinkedHashMap<FavoriteFilterColorOption, JButton>()

    private val iconButtons = LinkedHashMap<FavoriteFilterIconOption, FilterIconButton>()

    private val clearButton = JButton("Clear Filter").apply {
        addActionListener { updateFilter(FavoriteFolderFilter.EMPTY) }
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.empty(10, 12)
        val body = JPanel().apply {
            isOpaque = false
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }
        body.add(sectionLabel("Color", topInset = 0))
        body.add(buildColorGrid(FavoriteFolderFilterOptions.colors(folders)))
        body.add(sectionLabel("Icon", topInset = 8))
        body.add(buildIconGrid(FavoriteFolderFilterOptions.icons(folders)))
        add(body, BorderLayout.CENTER)
        val footer = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.emptyTop(8)
            add(clearButton, BorderLayout.CENTER)
        }
        add(footer, BorderLayout.SOUTH)
    }

    init {
        refresh()
    }

    private fun sectionLabel(text: String, topInset: Int): JBLabel = JBLabel(text).apply {
        isOpaque = false
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
        foreground = UIUtil.getLabelForeground()
        alignmentX = Component.LEFT_ALIGNMENT
        border = JBUI.Borders.empty(topInset, 0, JBUI.scale(4), 0)
    }

    private fun buildColorGrid(options: List<FavoriteFilterColorOption>): JPanel {
        val grid = JPanel().apply {
            isOpaque = false
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            alignmentX = Component.LEFT_ALIGNMENT
        }
        options.chunked(COLOR_COLUMNS).forEach { rowOptions ->
            val row = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(2))).apply {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
            }
            rowOptions.forEach { option ->
                val button = JButton().apply {
                    isContentAreaFilled = false
                    isBorderPainted = false
                    isFocusPainted = false
                    isOpaque = false
                    margin = JBUI.insets(0)
                    border = JBUI.Borders.empty()
                    preferredSize = JBUI.size(24, 24)
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    toolTipText = option.label
                    addActionListener { updateFilter(current.toggleColor(option.key)) }
                }
                colorButtons[option] = button
                row.add(button)
            }
            grid.add(row)
        }
        return grid
    }

    private fun buildIconGrid(options: List<FavoriteFilterIconOption>): JPanel {
        val grid = JPanel().apply {
            isOpaque = false
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            alignmentX = Component.LEFT_ALIGNMENT
        }
        options.chunked(ICON_COLUMNS).forEach { rowOptions ->
            val row = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(2))).apply {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
            }
            rowOptions.forEach { option ->
                val button = FilterIconButton(option.icon, option.label)
                button.addActionListener { updateFilter(current.toggleIcon(option.id)) }
                iconButtons[option] = button
                row.add(button)
            }
            grid.add(row)
        }
        return grid
    }

    private fun refresh() {
        colorButtons.forEach { (option, button) ->
            val selected = current.selectsColor(option.key)
            button.icon = FavoriteIcons.swatch(option.colorHex, selected)
        }
        iconButtons.forEach { (option, button) ->
            button.selectedState = current.selectsIcon(option.id)
        }
        clearButton.isEnabled = current.isActive
    }

    private fun updateFilter(next: FavoriteFolderFilter) {
        if (next == current) {
            return
        }
        current = next
        refresh()
        onChange(next)
    }

    // ---------------------------------------------------------------------------------------------
    // 测试辅助
    // ---------------------------------------------------------------------------------------------

    internal fun colorButtonForTest(key: String?): JButton? {
        val normalized = FavoriteFolderFilter.normalizeColor(key)
        return colorButtons.entries.firstOrNull { it.key.key == normalized }?.value
    }

    internal fun iconButtonForTest(icon: String?): JButton? {
        val normalized = FavoriteFolderFilter.iconKeyOf(icon)
        return iconButtons.entries.firstOrNull { it.key.id == normalized }?.value
    }

    internal fun clearButtonForTest(): JButton = clearButton

    internal fun filterForTest(): FavoriteFolderFilter = current

    private companion object {
        /** 颜色色块每行数量；默认色 + 预设色板正好各占一行多一点。 */
        const val COLOR_COLUMNS = 8

        /** 图标网格每行数量。 */
        const val ICON_COLUMNS = 8
    }
}

/** 颜色过滤摘要图标：已选颜色的小圆点，超过上限时尾部显示 `+N`。 */
internal fun favoriteFilterColorSummaryIcon(colors: List<String>): Icon =
    ColorFilterSummaryIcon(colors)

/** 图标过滤摘要图标：已选图标的小图标，超过上限时尾部显示 `+N`。 */
internal fun favoriteFilterIconSummaryIcon(icons: List<String>): Icon =
    IconFilterSummaryIcon(icons)

private class ColorFilterSummaryIcon(colors: List<String>) : Icon {

    private val dot = JBUI.scale(10)

    private val gap = JBUI.scale(2)

    private val overflowWidth = JBUI.scale(16)

    private val shown = colors.take(MAX_COLOR_SUMMARY_DOTS)

    private val hidden = (colors.size - shown.size).coerceAtLeast(0)

    override fun getIconWidth(): Int {
        if (shown.isEmpty()) {
            return 0
        }
        val dots = shown.size * dot + (shown.size - 1) * gap
        return dots + if (hidden > 0) gap + overflowWidth else 0
    }

    override fun getIconHeight(): Int = dot

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            var cursor = x
            for (key in shown) {
                val color = if (key == FavoriteFolderFilter.DEFAULT_COLOR) {
                    null
                } else {
                    FavoriteColors.parse(key)
                }
                if (color == null) {
                    val inset = JBUI.scale(1)
                    g2.color = DEFAULT_SUMMARY_SWATCH
                    g2.stroke = BasicStroke(JBUI.scale(1).toFloat())
                    g2.drawOval(cursor + inset, y + inset, dot - inset * 2, dot - inset * 2)
                } else {
                    g2.color = color
                    g2.fillOval(cursor, y, dot, dot)
                }
                cursor += dot + gap
            }
            if (hidden > 0) {
                paintSummaryOverflow(g2, c, cursor, y, dot, hidden)
            }
        } finally {
            g2.dispose()
        }
    }
}

private class IconFilterSummaryIcon(icons: List<String>) : Icon {

    private val glyphs = icons.take(MAX_ICON_SUMMARY_GLYPHS).map { FavoriteIcons.folder(null, it) }

    private val hidden = (icons.size - glyphs.size).coerceAtLeast(0)

    private val gap = JBUI.scale(2)

    private val overflowWidth = JBUI.scale(16)

    override fun getIconWidth(): Int {
        if (glyphs.isEmpty()) {
            return 0
        }
        var width = (glyphs.size - 1) * gap
        glyphs.forEach { width += it.iconWidth }
        return width + if (hidden > 0) gap + overflowWidth else 0
    }

    override fun getIconHeight(): Int = glyphs.maxOfOrNull { it.iconHeight } ?: 0

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            val height = iconHeight
            var cursor = x
            for (glyph in glyphs) {
                glyph.paintIcon(c, g2, cursor, y + (height - glyph.iconHeight) / 2)
                cursor += glyph.iconWidth + gap
            }
            if (hidden > 0) {
                paintSummaryOverflow(g2, c, cursor, y, height, hidden)
            }
        } finally {
            g2.dispose()
        }
    }
}

/** 摘要图标尾部超出上限时的 `+N` 文本。 */
private fun paintSummaryOverflow(
    g: Graphics2D,
    component: Component?,
    x: Int,
    y: Int,
    height: Int,
    hidden: Int
) {
    val base = component?.font ?: UIUtil.getLabelFont()
    g.font = base.deriveFont(Font.PLAIN, JBUI.scale(9f))
    g.color = UIUtil.getLabelForeground()
    val metrics = g.fontMetrics
    val baseline = y + (height - metrics.height) / 2 + metrics.ascent
    g.drawString("+$hidden", x, baseline)
}

private const val MAX_COLOR_SUMMARY_DOTS = 4

private const val MAX_ICON_SUMMARY_GLYPHS = 3

private val DEFAULT_SUMMARY_SWATCH = JBColor(Color(0x8A8F98), Color(0xA4A9B3))

/** 图标过滤选项按钮：选中时绘制主题色浅底与描边，未选中只显示图标本身。 */
private class FilterIconButton(
    icon: Icon,
    tooltip: String
) : JButton(icon) {

    var selectedState: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                repaint()
            }
        }

    init {
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(28, 28)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        toolTipText = tooltip
    }

    override fun paintComponent(g: Graphics) {
        if (selectedState) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                val accent = JBColor.namedColor(
                    "Component.focusColor",
                    JBColor(0x3B82F6, 0x5A9CF8)
                )
                g2.color = Color(accent.red, accent.green, accent.blue, 40)
                g2.fillRoundRect(1, 1, width - 2, height - 2, JBUI.scale(6), JBUI.scale(6))
                g2.color = accent
                g2.stroke = BasicStroke(JBUI.scale(1).toFloat())
                g2.drawRoundRect(
                    1,
                    1,
                    width - 3,
                    height - 3,
                    JBUI.scale(6),
                    JBUI.scale(6)
                )
            } finally {
                g2.dispose()
            }
        }
        super.paintComponent(g)
    }
}
