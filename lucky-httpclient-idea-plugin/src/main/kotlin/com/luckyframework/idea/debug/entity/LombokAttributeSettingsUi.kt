package com.luckyframework.idea.debug.entity

import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants

/**
 * Lombok 选项行末尾的齿轮按钮：点击打开该注解的属性设置弹窗。
 *
 * 图标自绘并居中，与收藏夹过滤按钮同款交互：当该注解已有非默认属性设置时，在齿轮
 * 右下角叠加一个小圆点，方便一眼看出哪几个注解被改过。
 */
internal class LombokSettingsButton(
    tooltip: String,
    initialHasSettings: Boolean = false,
    onClick: () -> Unit
) : JButton() {

    /** 是否存在非默认属性设置；为 true 时绘制右下角小圆点。 */
    var hasSettings: Boolean = initialHasSettings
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
        // 宽度略大于 16px 图标，为右下角小圆点留出溢出空间
        preferredSize = JBUI.size(18, 20)
        toolTipText = tooltip
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener { onClick() }
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val icon = AllIcons.General.GearPlain
            val iconX = (width - icon.iconWidth) / 2
            val iconY = (height - icon.iconHeight) / 2
            icon.paintIcon(this, g2, iconX, iconY)
            if (hasSettings) {
                val dot = JBUI.scale(5)
                val overlap = JBUI.scale(1)
                g2.color = SETTINGS_DOT_COLOR
                g2.fillOval(
                    iconX + icon.iconWidth - dot + overlap,
                    iconY + icon.iconHeight - dot + overlap,
                    dot,
                    dot
                )
            }
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        /** 深色主题浅灰、浅色主题深灰，保证小圆点在两种主题下都可见。 */
        val SETTINGS_DOT_COLOR = JBColor(0x6C707E, 0xD1D3D9)
    }
}

/** access 下拉选项；[level] 为 null 表示沿用 Lombok 默认（不写该属性）。 */
private class AccessChoice(val label: String, val level: LombokAccessLevel?) {
    override fun toString(): String = label
}

private val ACCESS_CHOICES: List<AccessChoice> =
    listOf(AccessChoice("default", null)) + LombokAccessLevel.entries.map { AccessChoice(it.label, it) }

/**
 * 打开单个 Lombok 注解的属性设置弹窗。
 *
 * 只配置 [annotation] 一个注解；exclude/ofFields 的候选按 [classes] 逐个生成类分组，
 * 每个类只列出自己的字段名，避免把只存在于某个类的字段写到其它类注解上导致 Lombok
 * “no such property”。任一控件变化都会把该注解的最新设置通过 [onApply] 回传（含被
 * 清空为默认的情况），调用方据此刷新预览与对应齿轮的圆点状态。
 */
internal fun showLombokAnnotationSettingsPopup(
    owner: JComponent,
    annotation: LombokAnnotation,
    current: LombokAttributeSettings,
    classes: List<GeneratedClassDescriptor>,
    onApply: (LombokAttributeSettings) -> Unit
) {
    val content = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = true
        background = UIUtil.getPanelBackground()
        border = JBUI.Borders.empty(JBUI.scale(6), JBUI.scale(8), JBUI.scale(6), JBUI.scale(8))
    }
    content.add(
        JBLabel("${annotation.displayName} Attributes").apply {
            alignmentX = JComponent.LEFT_ALIGNMENT
            font = UIUtil.getLabelFont().deriveFont(java.awt.Font.BOLD)
            border = JBUI.Borders.emptyBottom(JBUI.scale(4))
        }
    )
    content.add(
        buildAnnotationSection(annotation, current, classes) { settings -> onApply(settings) }
    )

    val scroll = JBScrollPane(
        content,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    ).apply {
        border = JBUI.Borders.empty()
        isOpaque = false
        viewport.isOpaque = false
        preferredSize = Dimension(
            JBUI.scale(380),
            JBUI.scale(minOf(content.preferredSize.height + JBUI.scale(12), 460))
        )
    }
    val popup = JBPopupFactory.getInstance()
        .createComponentPopupBuilder(scroll, null)
        .setResizable(true)
        .setMovable(true)
        .setRequestFocus(true)
        .setCancelOnClickOutside(true)
        .setCancelKeyEnabled(true)
        .setFocusable(true)
        .createPopup()
    popup.showUnderneathOf(owner)
}

/** 构造单个注解的属性分组；[onChange] 在该分组任一控件变化时回传该注解的最新设置。 */
private fun buildAnnotationSection(
    annotation: LombokAnnotation,
    initial: LombokAttributeSettings,
    classes: List<GeneratedClassDescriptor>,
    onChange: (LombokAttributeSettings) -> Unit
): JComponent {
    // 用一个可变盒子承载当前值，控件回调时基于最新值局部更新后整体回传
    val holder = arrayOf(initial)
    fun update(transform: (LombokAttributeSettings) -> LombokAttributeSettings) {
        val next = transform(holder[0])
        holder[0] = next
        onChange(next)
    }

    val section = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        alignmentX = JComponent.LEFT_ALIGNMENT
        border = JBUI.Borders.empty(JBUI.scale(4), 0, JBUI.scale(4), 0)
    }

    when (annotation) {
        LombokAnnotation.GETTER, LombokAnnotation.SETTER -> {
            section.add(accessRow(initial.access) { level -> update { it.copy(access = level) } })
        }

        LombokAnnotation.TO_STRING -> {
            section.add(checkRow("callSuper", initial.callSuper) { checked -> update { it.copy(callSuper = checked) } })
            section.add(checkRow("includeFieldNames", initial.includeFieldNames) { checked -> update { it.copy(includeFieldNames = checked) } })
            section.add(checkRow("doNotUseGetters", initial.doNotUseGetters) { checked -> update { it.copy(doNotUseGetters = checked) } })
            section.add(perClassFieldsRow("exclude", classes, initial.excludeByClass) { map -> update { it.copy(excludeByClass = map) } })
            section.add(perClassFieldsRow("ofFields", classes, initial.ofFieldsByClass) { map -> update { it.copy(ofFieldsByClass = map) } })
        }

        LombokAnnotation.EQUALS_AND_HASH_CODE -> {
            section.add(checkRow("callSuper", initial.callSuper) { checked -> update { it.copy(callSuper = checked) } })
            section.add(checkRow("doNotUseGetters", initial.doNotUseGetters) { checked -> update { it.copy(doNotUseGetters = checked) } })
            section.add(checkRow("onlyExplicitlyIncluded", initial.onlyExplicitlyIncluded) { checked -> update { it.copy(onlyExplicitlyIncluded = checked) } })
            section.add(perClassFieldsRow("exclude", classes, initial.excludeByClass) { map -> update { it.copy(excludeByClass = map) } })
            section.add(perClassFieldsRow("ofFields", classes, initial.ofFieldsByClass) { map -> update { it.copy(ofFieldsByClass = map) } })
        }

        LombokAnnotation.BUILDER -> {
            section.add(checkRow("toBuilder", initial.toBuilder) { checked -> update { it.copy(toBuilder = checked) } })
            section.add(fieldsRow("builderMethodName", listOf(initial.builderMethodName), single = true) { list -> update { it.copy(builderMethodName = list.firstOrNull().orEmpty()) } })
            section.add(fieldsRow("buildMethodName", listOf(initial.buildMethodName), single = true) { list -> update { it.copy(buildMethodName = list.firstOrNull().orEmpty()) } })
        }

        LombokAnnotation.NO_ARGS_CONSTRUCTOR, LombokAnnotation.ALL_ARGS_CONSTRUCTOR -> {
            section.add(accessRow(initial.access) { level -> update { it.copy(access = level) } })
            section.add(fieldsRow("staticConstructor", listOf(initial.staticConstructor), single = true) { list -> update { it.copy(staticConstructor = list.firstOrNull().orEmpty()) } })
        }

        LombokAnnotation.DATA -> section.add(
            JBLabel("@Data has no configurable attributes here.").apply {
                alignmentX = JComponent.LEFT_ALIGNMENT
                foreground = UIUtil.getLabelDisabledForeground()
            }
        )
    }
    return section
}

/** 复选框行。 */
private fun checkRow(label: String, selected: Boolean, onChange: (Boolean) -> Unit): JComponent =
    JBCheckBox(label, selected).apply {
        isOpaque = false
        alignmentX = JComponent.LEFT_ALIGNMENT
        border = JBUI.Borders.empty(1, JBUI.scale(8))
        addActionListener { onChange(isSelected) }
    }

/** access 下拉行。 */
private fun accessRow(current: LombokAccessLevel?, onChange: (LombokAccessLevel?) -> Unit): JComponent {
    val row = LabeledRow("access")
    val combo = ComboBox(ACCESS_CHOICES.toTypedArray()).apply {
        selectedItem = ACCESS_CHOICES.firstOrNull { it.level == current } ?: ACCESS_CHOICES.first()
        toolTipText = "lombok.AccessLevel value; \"default\" keeps the Lombok default"
        addActionListener {
            val choice = selectedItem as? AccessChoice
            onChange(choice?.level)
        }
    }
    row.addControl(combo)
    return row
}

/**
 * 文本输入行；[single] 为 true 时按单个字符串处理，否则按逗号分隔的字段名列表处理。
 */
private fun fieldsRow(
    label: String,
    values: List<String>,
    single: Boolean = false,
    onChange: (List<String>) -> Unit
): JComponent {
    val row = LabeledRow(label)
    val field = com.intellij.ui.components.JBTextField(values.joinToString(if (single) "" else ", ")).apply {
        columns = 18
        toolTipText = if (single) label else "Comma-separated field names"
        document.addDocumentListener(object : javax.swing.event.DocumentListener {
            private fun push() {
                val text = text
                if (single) {
                    onChange(listOf(text.trim()))
                } else {
                    onChange(text.split(',').map { it.trim() }.filter { it.isNotEmpty() })
                }
            }

            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = push()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = push()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = push()
        })
    }
    row.addControl(field)
    return row
}

/**
 * exclude/ofFields 的逐类字段勾选区。
 *
 * 每个生成类单独成组，标题为类名，组内复选框候选来自该类自己的字段名；勾选变化按
 * 类 id 汇总成 `Map<Int, List<String>>`（去掉空列表）回传，供生成器按类拼接注解属性。
 */
private fun perClassFieldsRow(
    label: String,
    classes: List<GeneratedClassDescriptor>,
    selectedByClass: Map<Int, List<String>>,
    onChange: (Map<Int, List<String>>) -> Unit
): JComponent {
    val panel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        alignmentX = JComponent.LEFT_ALIGNMENT
        border = JBUI.Borders.empty(2, JBUI.scale(8))
    }
    panel.add(
        JBLabel(label).apply {
            alignmentX = JComponent.LEFT_ALIGNMENT
            font = UIUtil.getLabelFont().deriveFont(java.awt.Font.BOLD)
        }
    )
    val groups = classes.filter { it.fieldNames.isNotEmpty() }
    if (groups.isEmpty()) {
        panel.add(
            JBLabel("No fields detected in data.").apply {
                alignmentX = JComponent.LEFT_ALIGNMENT
                foreground = UIUtil.getLabelDisabledForeground()
            }
        )
        return panel
    }
    val working = HashMap<Int, List<String>>(selectedByClass)
    fun push() {
        onChange(working.filterValues { it.isNotEmpty() })
    }
    groups.forEach { clazz ->
        val candidates = clazz.fieldNames
        val chosen = LinkedHashSet(working[clazz.id].orEmpty().filter { it in candidates })
        panel.add(
            JBLabel(clazz.name).apply {
                alignmentX = JComponent.LEFT_ALIGNMENT
                foreground = UIUtil.getLabelDisabledForeground()
                border = JBUI.Borders.emptyTop(JBUI.scale(3))
            }
        )
        val flow = JPanel(MultiSelectDropdown.WrapLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(2))).apply {
            isOpaque = false
            alignmentX = JComponent.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }
        candidates.forEach { name ->
            flow.add(
                JBCheckBox(name, name in chosen).apply {
                    isOpaque = false
                    toolTipText = name
                    addActionListener {
                        if (isSelected) {
                            chosen.add(name)
                        } else {
                            chosen.remove(name)
                        }
                        working[clazz.id] = chosen.toList()
                        push()
                    }
                }
            )
        }
        panel.add(flow)
    }
    return panel
}

/** 左侧固定宽度标签 + 右侧控件的一行。 */
private class LabeledRow(labelText: String) : JPanel(java.awt.BorderLayout(JBUI.scale(6), 0)) {
    init {
        isOpaque = false
        alignmentX = JComponent.LEFT_ALIGNMENT
        border = JBUI.Borders.empty(2, JBUI.scale(8))
        add(
            JBLabel(labelText, SwingConstants.LEFT).apply {
                preferredSize = Dimension(JBUI.scale(130), JBUI.scale(24))
            },
            java.awt.BorderLayout.WEST
        )
    }

    fun addControl(control: JComponent) {
        add(control, java.awt.BorderLayout.CENTER)
    }
}

/** 供弹窗测试构造一个注解分组，验证控件与回调联动。 */
internal fun lombokAnnotationSectionForTest(
    annotation: LombokAnnotation,
    initial: LombokAttributeSettings,
    classes: List<GeneratedClassDescriptor>,
    onChange: (LombokAttributeSettings) -> Unit
): JComponent = buildAnnotationSection(annotation, initial, classes, onChange)
