package com.luckyframework.idea.debug.history

import com.intellij.icons.AllIcons
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.json.JsonFileType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.ui.DebugResultEditorFolding
import com.luckyframework.idea.debug.ui.DebugTextFormat
import com.luckyframework.idea.debug.ui.DebugTextFormatDetector
import com.luckyframework.idea.debug.ui.ParameterTab
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Point
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.text.EditorKit

/**
 * 历史详情面板：顶部信息 + Args / Result / Script 三个只读代码页签。
 *
 * Label 模式的 Args 页按参数分页展示（参数胶囊 + 当前参数的只读代码页），
 * 与调试页的参数标签一致；Json/Form 模式仍是一整段快照。
 *
 * 代码页使用平台编辑器（只读 viewer）：语法高亮跟随文件类型，折叠区域由
 * [DebugResultEditorFolding] 按内容格式安装，可选中复制但不能编辑。
 */
internal class DebugCallHistoryDetailPanel(
    private val project: Project,
    private val onOpenRecord: (DebugCallRecord) -> Unit
) {

    private val cards = JPanel(CardLayout())

    private val emptyLabel = JBLabel(
        "Select a call to inspect its arguments and result.",
        SwingConstants.CENTER
    ).apply {
        foreground = UIUtil.getLabelDisabledForeground()
    }

    /** 顶部信息：方法名、状态、请求、模块与返回类型（HTML 富文本）。 */
    private val header = JEditorPane().apply {
        isEditable = false
        contentType = "text/html"
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
        font = UIUtil.getLabelFont()
        background = JBColor.PanelBackground
        border = JBUI.Borders.empty(6, 10)
    }

    /** 头部固定高度，内容过多时自身滚动，避免挤压下方代码页。 */
    private val headerScroll = JBScrollPane(header).apply {
        border = JBUI.Borders.empty()
        preferredSize = Dimension(0, JBUI.scale(108))
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
        viewport.background = JBColor.PanelBackground
    }

    /** 头部右上角的跳转按钮：打开当前记录对应的调试页。 */
    private val openButton = JButton(AllIcons.Actions.Execute).apply {
        toolTipText = "Open this call in the Debug tab"
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(2)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(24, 24)
        isEnabled = false
        addActionListener { currentRecord?.let(onOpenRecord) }
    }

    /** 头部 = 可滚动的信息区 + 右上角跳转按钮。 */
    private val headerArea = JPanel(BorderLayout()).apply {
        add(headerScroll, BorderLayout.CENTER)
        add(
            JPanel(BorderLayout()).apply {
                isOpaque = true
                background = JBColor.PanelBackground
                border = JBUI.Borders.empty(4, 0, 0, 4)
                add(openButton, BorderLayout.NORTH)
            },
            BorderLayout.EAST
        )
    }

    private val tabs = JTabbedPane()

    private val argumentsPage = ArgumentsPage()
    private val resultSection = CodeSection()
    private val scriptSection = CodeSection()

    private var currentRecord: DebugCallRecord? = null

    private val detailCard = JPanel(BorderLayout()).apply {
        add(headerArea, BorderLayout.NORTH)
        add(tabs, BorderLayout.CENTER)
    }

    val component: JComponent = cards.apply {
        border = JBUI.Borders.customLine(JBColor.border(), 1, 0, 0, 0)
        add(emptyLabel, EMPTY_CARD)
        add(detailCard, DETAIL_CARD)
    }

    init {
        tabs.addTab("Args", argumentsPage.component)
        tabs.addTab("Result", resultSection.component)
        show(null)
    }

    /** 展示一条记录；null 时显示空状态提示并禁用跳转。 */
    fun show(record: DebugCallRecord?) {
        currentRecord = record
        openButton.isEnabled = record != null
        if (record == null) {
            (cards.layout as CardLayout).show(cards, EMPTY_CARD)
            return
        }
        header.text = DebugCallHistoryDetailRenderer.headerHtml(record)
        header.caretPosition = 0
        headerScroll.viewport.viewPosition = Point(0, 0)

        argumentsPage.show(record)
        resultSection.show(record.resultText, resultLanguage(record))

        val script = record.scriptSource?.takeIf { it.isNotBlank() }
        ensureScriptTab(script != null)
        if (script != null) {
            scriptSection.show(script, DebugTextFormat.JAVA)
        }
        (cards.layout as CardLayout).show(cards, DETAIL_CARD)
        cards.revalidate()
        cards.repaint()
    }

    /** 主题切换后重新渲染头部 HTML（编辑器由平台自行跟随主题）。 */
    fun refreshTheme() = show(currentRecord)

    private fun ensureScriptTab(present: Boolean) {
        val index = tabs.indexOfComponent(scriptSection.component)
        if (present && index < 0) {
            // 顺序固定为 Args、Script、Result
            tabs.insertTab("Script", null, scriptSection.component, null, 1)
        } else if (!present && index >= 0) {
            tabs.removeTabAt(index)
        }
    }

    private fun resultLanguage(record: DebugCallRecord): DebugTextFormat =
        DebugTextFormatDetector.detect(record.resultKind.orEmpty(), record.resultText)

    private fun fileTypeOf(language: DebugTextFormat): FileType = when (language) {
        DebugTextFormat.JSON -> JsonFileType.INSTANCE
        DebugTextFormat.XML -> FileTypeManager.getInstance().getFileTypeByExtension("xml")
        DebugTextFormat.HTML -> FileTypeManager.getInstance().getFileTypeByExtension("html")
        DebugTextFormat.YAML -> FileTypeManager.getInstance().getFileTypeByExtension("yaml")
        DebugTextFormat.PROPERTIES -> FileTypeManager.getInstance().getFileTypeByExtension("properties")
        DebugTextFormat.JAVA -> JavaFileType.INSTANCE
        DebugTextFormat.SQL -> FileTypeManager.getInstance().getFileTypeByExtension("sql")
        DebugTextFormat.TEXT -> PlainTextFileType.INSTANCE
    }

    /**
     * Args 页。
     *
     * Label 模式的历史记录为每个参数保存了独立输入，这里按调试页的参数标签
     * 形式展示：顶部是参数胶囊（模式图标 + 参数名），下方只显示当前参数的
     * 只读代码页，避免多段 JSON/Java 代码平铺后无法分辨归属。Json/Form 模式
     * 仍使用整段编辑器——JSON 字段名与表单行本身已经带有参数标识。
     */
    private inner class ArgumentsPage {

        private val parameterBar = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
            isOpaque = false
        }

        /** 参数多时单行横向滚动，不换行撑高 Args 页。 */
        private val parameterBarScroll = JBScrollPane(parameterBar).apply {
            isOpaque = false
            border = JBUI.Borders.empty()
            viewport.isOpaque = false
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        }

        /** 当前参数的类型提示：简单类型名常驻，完整类型放在 tooltip。 */
        private val typeHint = JBLabel().apply {
            foreground = UIUtil.getLabelDisabledForeground()
            font = UIUtil.getLabelFont().deriveFont(
                (UIUtil.getLabelFont().size2D - 1f).coerceAtLeast(11f)
            )
            border = JBUI.Borders.empty(0, JBUI.scale(8), 0, JBUI.scale(10))
            isVisible = false
        }

        private val header = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 6, 2, 0)
            add(parameterBarScroll, BorderLayout.CENTER)
            add(typeHint, BorderLayout.EAST)
            isVisible = false
        }

        private val cards = JPanel(CardLayout())

        /** 非 Label 模式的整段编辑器。 */
        private val singleSection = CodeSection()

        /** 参数 index → 只读代码页；切换标签时保留滚动与折叠状态。 */
        private val parameterSections = LinkedHashMap<Int, CodeSection>()

        /** 参数 index → 已写入内容的记录 id；同一条记录切回标签时不再重设文本。 */
        private val preparedRecords = HashMap<Int, Long>()

        private val parameterTabs = LinkedHashMap<Int, ParameterTab>()

        private var arguments: List<DebugHistoryArgument> = emptyList()

        private var shownRecordId: Long? = null

        private var selectedIndex: Int? = null

        val component: JComponent = JPanel(BorderLayout()).apply {
            add(header, BorderLayout.NORTH)
            add(cards, BorderLayout.CENTER)
        }

        init {
            cards.add(singleSection.component, SINGLE_CARD)
        }

        fun show(record: DebugCallRecord) {
            // 同一条记录重复展示（服务刷新、主题切换）时保留编辑器状态；
            // 头部 HTML 由外层面板另行重绘
            if (record.id == shownRecordId) {
                return
            }
            shownRecordId = record.id
            arguments = DebugCallHistoryArguments.labelArgumentsOf(record)
            if (arguments.isEmpty()) {
                showWholeArguments(record)
            } else {
                showParameterArguments()
            }
            component.revalidate()
            component.repaint()
        }

        /** 当前显示在 Args 页上的编辑器；用于测试与文件类型查询。 */
        fun currentField(): EditorTextField? = when {
            arguments.isEmpty() -> singleSection.fieldForTest()
            else -> selectedIndex?.let { parameterSections[it]?.fieldForTest() }
        }

        fun tabTitles(): List<String> = parameterTabs.values.map { it.text }

        fun selectByName(name: String) {
            parameterTabs.entries
                .firstOrNull { (_, tab) -> tab.text == name }
                ?.let { (index, _) -> selectParameter(index) }
        }

        fun parameterBarVisible(): Boolean = header.isVisible

        fun typeHintText(): String? = typeHint.text.takeIf { typeHint.isVisible }

        private fun showWholeArguments(record: DebugCallRecord) {
            header.isVisible = false
            parameterBar.removeAll()
            parameterTabs.clear()
            selectedIndex = null
            singleSection.show(record.argumentsText, wholeArgumentsLanguage(record))
            showCard(SINGLE_CARD)
        }

        private fun showParameterArguments() {
            header.isVisible = true
            parameterBar.removeAll()
            parameterTabs.clear()
            arguments.forEach { argument ->
                val tab = ParameterTab(
                    label = argument.name,
                    font = editorFont(),
                    onSelect = { selectParameter(argument.index) }
                ).apply {
                    // 模式图标只作展示：历史是只读快照，不提供模式切换
                    modeIcon = modeIconOf(argument.mode)
                    toolTipText = argumentTooltip(argument)
                }
                parameterTabs[argument.index] = tab
                parameterBar.add(tab)
            }
            // 新记录里仍存在相同下标的参数时保留选中项，否则回到第一个参数
            val index = selectedIndex?.takeIf { parameterTabs.containsKey(it) }
                ?: arguments.first().index
            selectParameter(index)
            parameterBar.revalidate()
            parameterBar.repaint()
        }

        private fun selectParameter(index: Int) {
            val argument = arguments.firstOrNull { it.index == index } ?: return
            selectedIndex = index
            parameterTabs.forEach { (i, tab) -> tab.isSelected = i == index }
            parameterBar.repaint()
            val section = parameterSections.getOrPut(index) {
                CodeSection().also { cards.add(it.component, parameterCardName(index)) }
            }
            // 只有当前记录第一次选中该参数时才写入文本，切回标签不重置滚动/折叠
            if (preparedRecords[index] != shownRecordId) {
                section.show(argument.text, languageOf(argument.mode))
                preparedRecords[index] = shownRecordId ?: 0L
            }
            typeHint.text = simpleTypeName(argument.typeName)
            typeHint.toolTipText = argument.typeName.orEmpty()
            typeHint.isVisible = !argument.typeName.isNullOrBlank()
            header.revalidate()
            header.repaint()
            showCard(parameterCardName(index))
        }

        private fun showCard(name: String) {
            (cards.layout as CardLayout).show(cards, name)
            cards.revalidate()
            cards.repaint()
        }

        private fun wholeArgumentsLanguage(record: DebugCallRecord): DebugTextFormat =
            when (record.argumentMode) {
                DebugCallArgumentMode.JSON -> DebugTextFormat.JSON
                // Label 但没有参数快照（极旧记录）时退回内容识别
                else -> DebugTextFormatDetector.detect("", record.argumentsText)
            }

        /** 单个参数的编辑器语言由当时的传参方式决定。 */
        private fun languageOf(mode: DebugLabelMode): DebugTextFormat = when (mode) {
            DebugLabelMode.SIMPLE -> DebugTextFormat.TEXT
            DebugLabelMode.JSON -> DebugTextFormat.JSON
            DebugLabelMode.JAVA -> DebugTextFormat.JAVA
        }

        private fun modeIconOf(mode: DebugLabelMode): Icon = when (mode) {
            DebugLabelMode.SIMPLE -> AllIcons.FileTypes.Text
            DebugLabelMode.JSON -> JsonFileType.INSTANCE.icon ?: AllIcons.FileTypes.Text
            DebugLabelMode.JAVA -> JavaFileType.INSTANCE.icon ?: AllIcons.FileTypes.Java
        }

        private fun argumentTooltip(argument: DebugHistoryArgument): String = buildString {
            append(argument.name)
            argument.typeName?.takeIf { it.isNotBlank() }?.let { append(" : ").append(it) }
            append(" — ").append(modeLabel(argument.mode)).append(" mode")
            append("\nRead-only snapshot of this call")
        }

        private fun modeLabel(mode: DebugLabelMode): String = when (mode) {
            DebugLabelMode.SIMPLE -> "Simple"
            DebugLabelMode.JSON -> "Json"
            DebugLabelMode.JAVA -> "Java"
        }

        /** 类型提示只显示简单名，完整类型名在 tooltip 里。 */
        private fun simpleTypeName(typeName: String?): String {
            if (typeName.isNullOrBlank()) {
                return ""
            }
            return typeName.substringAfterLast('.').substringAfterLast('$')
        }

        private fun parameterCardName(index: Int): String = "$PARAMETER_CARD_PREFIX$index"
    }

    /** 参数标签与编辑器使用与调试页一致的编辑器字体。 */
    private fun editorFont(): Font = runCatching {
        val scheme = EditorColorsManager.getInstance().globalScheme
        Font(scheme.editorFontName, Font.PLAIN, scheme.editorFontSize)
    }.getOrDefault(UIUtil.getLabelFont())

    /** 单个代码页：文件类型随内容格式变化时重建只读编辑器。 */
    private inner class CodeSection {

        private val holder = JPanel(BorderLayout())
        private var language: DebugTextFormat? = null
        private var field: EditorTextField? = null

        val component: JComponent get() = holder

        fun fieldForTest(): EditorTextField? = field

        fun show(text: String, language: DebugTextFormat) {
            if (field == null || this.language != language) {
                rebuild(language)
            }
            val current = field ?: return
            current.text = text
            current.getEditor(false)?.let { editor ->
                DebugResultEditorFolding.install(editor, project, language)
            }
        }

        private fun rebuild(language: DebugTextFormat) {
            val created = EditorTextField("", project, fileTypeOf(language)).apply {
                setViewer(true)
                setOneLineMode(false)
                addSettingsProvider { editor ->
                    editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
                    editor.settings.apply {
                        isLineNumbersShown = true
                        isFoldingOutlineShown = true
                        isAutoCodeFoldingEnabled = false
                        isUseSoftWraps = false
                    }
                    // 代码页必须能横向/纵向滚动：显式打开两条滚动条
                    (editor as? EditorEx)?.apply {
                        setVerticalScrollbarVisible(true)
                        setHorizontalScrollbarVisible(true)
                        scrollPane?.apply {
                            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
                            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
                        }
                    }
                    // 编辑器创建栈里不提交 PSI：折叠安装延迟到当前事件之后
                    ApplicationManager.getApplication().invokeLater {
                        if (!editor.isDisposed) {
                            DebugResultEditorFolding.install(editor, project, language)
                        }
                    }
                }
            }
            holder.removeAll()
            holder.add(created, BorderLayout.CENTER)
            holder.revalidate()
            holder.repaint()
            field = created
            this.language = language
        }
    }

    internal fun tabTitlesForTest(): List<String> =
        (0 until tabs.tabCount).map { tabs.getTitleAt(it) }

    /** 跳转按钮是否可用；无选中记录时应为 false。 */
    internal fun openButtonEnabledForTest(): Boolean = openButton.isEnabled

    /** 模拟点击头部跳转按钮；0ms 避免测试等待按钮动画。 */
    internal fun clickOpenForTest() = openButton.doClick(0)

    internal fun editorTextForTest(tabTitle: String): String? =
        fieldForTest(tabTitle)?.text

    /** 代码页的文件类型：决定语法高亮（JSON/Java 等）。 */
    internal fun fileTypeNameForTest(tabTitle: String): String? =
        fieldForTest(tabTitle)?.fileType?.name

    /** 代码页是否为只读 viewer；不依赖编辑器实例是否已创建。 */
    internal fun viewerForTest(tabTitle: String): Boolean? =
        fieldForTest(tabTitle)?.isViewer

    /** Label 模式参数胶囊的标题（参数名）；非 Label 模式为空。 */
    internal fun argumentTabTitlesForTest(): List<String> = argumentsPage.tabTitles()

    /** 切换到指定参数名对应的标签页。 */
    internal fun selectArgumentTabForTest(name: String) = argumentsPage.selectByName(name)

    /** Args 页是否显示了参数标签栏。 */
    internal fun argumentTabBarVisibleForTest(): Boolean = argumentsPage.parameterBarVisible()

    /** 当前参数的类型提示（简单类型名）；无类型时返回 null。 */
    internal fun argumentTypeHintForTest(): String? = argumentsPage.typeHintText()

    private fun fieldForTest(tabTitle: String): EditorTextField? = when (tabTitle) {
        "Args" -> argumentsPage.currentField()
        "Result" -> resultSection.fieldForTest()
        "Script" -> scriptSection.fieldForTest()
        else -> null
    }

    private companion object {
        private const val EMPTY_CARD = "empty"
        private const val DETAIL_CARD = "detail"
        /** 非 Label 模式整段编辑器在 Args 卡片中的名字。 */
        private const val SINGLE_CARD = "arguments"
        private const val PARAMETER_CARD_PREFIX = "argument:"
    }
}
