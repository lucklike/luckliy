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
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.Point
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.text.EditorKit

/**
 * 历史详情面板：顶部信息 + Arguments / Result / Script 三个只读代码页签。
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

    private val argumentsSection = CodeSection()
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
        tabs.addTab("Args", argumentsSection.component)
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

        argumentsSection.show(argumentsCode(record), argumentsLanguage(record))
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

    /**
     * Args 代码页内容：Label 模式的历史快照带 `参数名 (类型) [模式]` 说明行，
     * 这里去掉说明行，只保留实际提交的代码/JSON 内容。
     */
    private fun argumentsCode(record: DebugCallRecord): String {
        if (record.argumentMode != DebugCallArgumentMode.LABEL) {
            return record.argumentsText
        }
        return record.argumentsText.lineSequence()
            .filterNot { ARGUMENT_HEADER.matches(it.trim()) }
            .joinToString("\n")
            .trim()
    }

    private fun argumentsLanguage(record: DebugCallRecord): DebugTextFormat = when (record.argumentMode) {
        DebugCallArgumentMode.JSON -> DebugTextFormat.JSON
        DebugCallArgumentMode.LABEL ->
            if (record.labelArguments.any { it.mode == DebugLabelMode.JAVA }) {
                DebugTextFormat.JAVA
            } else {
                DebugTextFormatDetector.detect("", record.argumentsText)
            }

        DebugCallArgumentMode.FORM -> DebugTextFormatDetector.detect("", record.argumentsText)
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

    private fun fieldForTest(tabTitle: String): EditorTextField? = when (tabTitle) {
        "Args" -> argumentsSection.fieldForTest()
        "Result" -> resultSection.fieldForTest()
        "Script" -> scriptSection.fieldForTest()
        else -> null
    }

    private companion object {
        private const val EMPTY_CARD = "empty"
        private const val DETAIL_CARD = "detail"

        /** Label 模式的参数说明行：`page (java.lang.String) [JAVA]`。 */
        private val ARGUMENT_HEADER = Regex(""".+ \(.+\) \[(?:SIMPLE|JSON|JAVA)]""")
    }
}
