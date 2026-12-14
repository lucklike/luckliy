package com.luckyframework.idea.favorites

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ColorChooser
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent

/**
 * 新建/编辑收藏夹对话框：名称、图标、字体样式、图标颜色与字体颜色一次选好。
 *
 * [folder] 为空时是新建，初始值为默认样式（默认文件夹图标、主题图标色、
 * 加粗、字体颜色跟随图标色）；不为空时预填现有值用于编辑。
 * 选择结果通过只读属性暴露，由面板写回服务，对话框自身不依赖服务。
 */
internal class FavoriteFolderDialog(
    private val project: Project,
    folder: LuckyFavoriteFolder? = null
) : DialogWrapper(project, true) {

    private val nameField = JBTextField(folder?.name.orEmpty())

    private val preview = JBLabel()

    /** 收藏夹图标颜色；null 表示主题默认色。 */
    private var iconColor: String? = folder?.color

    /** 当前图标标识；null 表示默认文件夹图标。 */
    private var icon: String? = folder?.icon

    /** 名称字体颜色；null 表示跟随 [iconColor]，[FONT_COLOR_DEFAULT] 表示主题默认前景色。 */
    private var fontColor: String? = folder?.fontColor

    /** 名称字体样式；默认加粗，与收藏树的默认样式一致。 */
    private val fontStyles: MutableSet<FavoriteFontStyles.Style> =
        FavoriteFontStyles.parse(folder?.fontStyle).toMutableSet()

    private val iconButton = JButton()

    /** 图标颜色候选：预设色板 + 主题默认色。 */
    private val iconColorEntries: List<Pair<String?, String>> =
        FavoriteColors.palette.map { (name, hex) -> hex to name } + (null to "Default")

    /** 字体颜色候选：预设色板 + 主题默认前景色 + 跟随图标颜色。 */
    private val fontColorEntries: List<Pair<String?, String>> =
        FavoriteColors.palette.map { (name, hex) -> hex to name } +
            (FONT_COLOR_DEFAULT to "Default") +
            (null to "Follow Icon Color")

    private val iconColorRow = ColorRow(
        title = "Icon Color",
        entries = iconColorEntries,
        display = { it },
        read = { iconColor },
        write = { iconColor = it }
    )

    private val fontColorRow = ColorRow(
        title = "Folder Font Color",
        entries = fontColorEntries,
        display = { if (it == FONT_COLOR_DEFAULT) null else it ?: iconColor },
        read = { fontColor },
        write = { fontColor = it }
    )

    /** 对话框确认后的收藏夹名称。 */
    val folderName: String get() = nameField.text.trim()

    /** 选择的图标颜色；null 表示主题默认色。 */
    val iconColorValue: String? get() = iconColor

    /** 选择的图标标识；null 表示默认文件夹图标。 */
    val iconValue: String?
        get() = icon?.takeIf { FavoriteFolderIcons.normalize(it) != FavoriteFolderIcons.DEFAULT }

    /** 选择的字体颜色；null 表示跟随图标颜色，[FONT_COLOR_DEFAULT] 表示主题默认前景色。 */
    val fontColorValue: String? get() = fontColor

    /** 字体样式 token；null 表示默认加粗，空串表示显式无样式。 */
    val fontStyleValue: String?
        get() = when {
            fontStyles == setOf(FavoriteFontStyles.Style.BOLD) -> null
            else -> FavoriteFontStyles.serialize(fontStyles)
        }

    init {
        val editing = folder != null
        title = if (editing) "Edit Favorite Folder" else "New Favorite Folder"
        setOKButtonText(if (editing) "Save" else "Create")
        init()
        refreshControls()
    }

    override fun createCenterPanel(): JComponent {
        nameField.emptyText.text = "Folder name"
        nameField.columns = 28
        nameField.document.addDocumentListener(
            object : DocumentAdapter() {
                override fun textChanged(event: DocumentEvent) = refreshPreview()
            }
        )
        preview.iconTextGap = JBUI.scale(6)
        iconButton.apply {
            // 图标与文字整体在按钮内水平、竖直居中
            horizontalAlignment = SwingConstants.CENTER
            verticalAlignment = SwingConstants.CENTER
            iconTextGap = JBUI.scale(6)
            toolTipText = "Choose Folder Icon"
            addActionListener { chooseIcon() }
        }
        return FormBuilder.createFormBuilder()
            .addLabeledComponent("Folder name:", nameField)
            .addLabeledComponent("Icon:", iconButton)
            .addLabeledComponent("Font:", buildFontPanel())
            .addLabeledComponent("Icon color:", iconColorRow.build())
            .addLabeledComponent("Font color:", fontColorRow.build())
            .addLabeledComponent("Preview:", preview)
            .panel
    }

    override fun doValidate(): ValidationInfo? =
        if (nameField.text.isBlank()) {
            ValidationInfo("Folder name cannot be empty.", nameField)
        } else {
            null
        }

    private fun buildFontPanel(): JPanel {
        val panel = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0))
        panel.isOpaque = false
        FavoriteFontStyles.Style.entries.forEach { style ->
            // 选项文案用对应样式展示（粗体/斜体/下划线/删除线），选择效果一目了然
            val box = JCheckBox(style.showcaseLabel, style in fontStyles)
            box.isOpaque = false
            box.addActionListener {
                if (box.isSelected) {
                    fontStyles += style
                } else {
                    fontStyles -= style
                }
                refreshPreview()
            }
            panel.add(box)
        }
        return panel
    }

    /** 颜色/图标/字体选择变化后统一刷新色板选中态、图标按钮与预览。 */
    private fun refreshControls() {
        iconColorRow.refresh()
        fontColorRow.refresh()

        val currentIcon = FavoriteFolderIcons.normalize(icon)
        iconButton.icon = FavoriteIcons.folder(iconColor, icon)
        iconButton.text = FavoriteFolderIcons.options
            .firstOrNull { it.first == currentIcon }?.second ?: "Folder"

        refreshPreview()
    }

    private fun refreshPreview() {
        var swingStyle = Font.PLAIN
        if (FavoriteFontStyles.Style.BOLD in fontStyles) {
            swingStyle = swingStyle or Font.BOLD
        }
        if (FavoriteFontStyles.Style.ITALIC in fontStyles) {
            swingStyle = swingStyle or Font.ITALIC
        }
        preview.font = UIUtil.getLabelFont().deriveFont(swingStyle)
        preview.icon = FavoriteIcons.folder(iconColor, icon)

        var text = escapeXml(nameField.text.trim().ifEmpty { "Folder name" })
        if (FavoriteFontStyles.Style.STRIKETHROUGH in fontStyles) {
            text = "<strike>$text</strike>"
        }
        if (FavoriteFontStyles.Style.UNDERLINE in fontStyles) {
            text = "<u>$text</u>"
        }
        val hex = when (fontColor) {
            // 主题默认前景色：HTML 不指定颜色
            FONT_COLOR_DEFAULT -> null
            else -> fontColor ?: iconColor
        }
        preview.text = if (hex == null) {
            "<html>$text</html>"
        } else {
            "<html><font color='${hex.uppercase()}'>$text</font></html>"
        }
    }

    private fun chooseIcon() {
        val current = FavoriteFolderIcons.normalize(icon)
        val choices = FavoriteFolderIcons.options.map { (id, name) ->
            IconChoice(id, name, FavoriteIcons.folder(iconColor, id), id == current)
        }
        val popup = JBPopupFactory.getInstance()
            .createPopupChooserBuilder(choices)
            .setRenderer(IconChoiceRenderer())
            .setTitle("Folder Icon")
            .setItemChosenCallback { choice ->
                icon = choice.id.takeIf { it != FavoriteFolderIcons.DEFAULT }
                refreshControls()
            }
            .createPopup()
        popup.showUnderneathOf(iconButton)
    }

    /** 与历史记录「添加标签」色板一致的圆形色块按钮外观。 */
    private fun swatchButton(tooltip: String, onClick: () -> Unit): JButton =
        JButton().apply {
            isContentAreaFilled = false
            isBorderPainted = false
            margin = JBUI.insets(0)
            // 色块即按钮内容：去掉边框内边距，22px 圆形才能完整居中绘制
            border = JBUI.Borders.empty()
            preferredSize = JBUI.size(22, 22)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = tooltip
            addActionListener { onClick() }
        }

    /**
     * 一行颜色选择：预设色板 + 特殊项（默认/跟随）+ 自定义色块 + 取色器。
     *
     * [entries] 每项为“持久化值 to 提示文案”；选中态与自定义色块都由
     * [read]/[display] 推导，选择结果通过 [write] 写回。[display] 用于
     * “跟随图标颜色”与“主题默认色”这类继承项的实际展示色。
     */
    private inner class ColorRow(
        private val title: String,
        private val entries: List<Pair<String?, String>>,
        private val display: (String?) -> String?,
        private val read: () -> String?,
        private val write: (String?) -> Unit
    ) {

        private val buttons = ArrayList<JButton>()

        private val customButton = JButton()

        private val pickerButton = JButton()

        fun build(): JPanel {
            // 间距与历史记录色板一致：22px 色块 + 7px 间隔
            val panel = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(7), 0))
            panel.isOpaque = false
            entries.forEach { (value, label) ->
                val button = swatchButton(label) { pick(value) }
                buttons += button
                panel.add(button)
            }
            customButton.apply {
                isContentAreaFilled = false
                isBorderPainted = false
                margin = JBUI.insets(0)
                border = JBUI.Borders.empty()
                preferredSize = JBUI.size(22, 22)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addActionListener { pickCustomColor() }
            }
            panel.add(customButton)
            pickerButton.apply {
                isContentAreaFilled = false
                isBorderPainted = false
                margin = JBUI.insets(0)
                border = JBUI.Borders.empty()
                preferredSize = JBUI.size(22, 22)
                icon = AllIcons.Actions.Colors
                toolTipText = "Choose Color..."
                addActionListener { pickCustomColor() }
            }
            panel.add(pickerButton)
            return panel
        }

        fun refresh() {
            val value = read()
            buttons.forEachIndexed { index, button ->
                val entry = entries[index].first
                val selected = if (entry == null) value == null else entry.equals(value, true)
                button.icon = FavoriteIcons.swatch(display(entry), selected)
            }
            // 取色器选出的颜色不在预设列表时，单独展示一条选中的自定义色
            val custom = value != null && value != FONT_COLOR_DEFAULT &&
                FavoriteColors.palette.none { it.second.equals(value, true) }
            customButton.isVisible = custom
            customButton.icon = FavoriteIcons.swatch(value, selected = true)
            customButton.toolTipText = value
        }

        private fun pick(hex: String?) {
            write(hex)
            refreshControls()
        }

        private fun pickCustomColor() {
            val current = read()
            val initialHex = current ?: display(current)
            val initial = FavoriteColors.parse(initialHex) ?: UIUtil.getLabelForeground()
            @Suppress("DEPRECATION")
            val chosen = ColorChooser.chooseColor(project, pickerButton, title, initial) ?: return
            pick(colorHexOf(chosen))
        }
    }
}

/** 颜色转 `#RRGGBB`，用于持久化与预览 HTML。 */
internal fun colorHexOf(color: Color): String =
    String.format(java.util.Locale.ROOT, "#%02X%02X%02X", color.red, color.green, color.blue)

/** 预览文字是 HTML，名称里的特殊字符需要转义。 */
private fun escapeXml(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")

/** 字体选项文案用对应的富文本样式展示，复选框本体仍由平台 L&F 绘制。 */
private val FavoriteFontStyles.Style.showcaseLabel: String
    get() = when (this) {
        FavoriteFontStyles.Style.BOLD -> "<html><b>$label</b></html>"
        FavoriteFontStyles.Style.ITALIC -> "<html><i>$label</i></html>"
        FavoriteFontStyles.Style.UNDERLINE -> "<html><u>$label</u></html>"
        FavoriteFontStyles.Style.STRIKETHROUGH -> "<html><strike>$label</strike></html>"
    }
