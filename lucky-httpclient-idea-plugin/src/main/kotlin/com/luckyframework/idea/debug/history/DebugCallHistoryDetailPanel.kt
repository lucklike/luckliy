package com.luckyframework.idea.debug.history

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.intellij.icons.AllIcons
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.json.JsonFileType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.SystemInfo
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.AsyncProcessIcon
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.DebugRenderLimits
import com.luckyframework.idea.debug.invoke.DebugBundleItem
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.invoke.DebugResultBundle
import com.luckyframework.idea.debug.ui.ArgsTabIcon
import com.luckyframework.idea.debug.ui.DebugResultEditorFolding
import com.luckyframework.idea.debug.ui.DebugTextFormat
import com.luckyframework.idea.debug.ui.DebugTextFormatDetector
import com.luckyframework.idea.debug.ui.ParameterTab
import com.luckyframework.idea.debug.ui.ResultTabIcon
import com.luckyframework.idea.debug.ui.ScriptTabIcon
import com.luckyframework.idea.debug.ui.runInWriteSafeContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Desktop
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagLayout
import java.awt.Point
import java.awt.Rectangle
import java.awt.datatransfer.StringSelection
import java.awt.event.ItemEvent
import java.io.File
import java.util.Locale
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants

/**
 * 历史详情面板：顶部信息 + Args / Result / Script 三个只读代码页签。
 *
 * Label 模式的 Args 页按参数分页展示（参数胶囊 + 当前参数的只读代码页），
 * 与调试页的参数标签一致；Json/Form 模式仍是一整段快照。
 *
 * 代码页使用平台编辑器（只读 viewer）：语法高亮跟随文件类型，折叠区域由
 * [DebugResultEditorFolding] 按内容格式安装，右侧竖排工具栏提供复制与格式化，
 * 可选中复制但不能编辑。
 */
internal class DebugCallHistoryDetailPanel(
    private val project: Project,
    private val onOpenRecord: (DebugCallRecord) -> Unit
) {

    /** 历史服务：打开详情时从这里按需拉回 payload（参数/脚本/结果均外置）。 */
    private val historyService: DebugCallHistoryService = DebugCallHistoryService.getInstance(project)

    private val cards = JPanel(CardLayout())

    private val emptyLabel = JBLabel(
        "<html><div style='text-align:center;'>Select a call to inspect its arguments and result." +
            "<br>" + (if (SystemInfo.isMac) "⌘-click" else "Ctrl-click") +
            " several calls to compare them side by side.</div></html>",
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
        preferredSize = Dimension(0, JBUI.scale(130))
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
    private val resultSection = CodeSection("Result")
    private val bundleSection = BundleSection()
    private val scriptSection = CodeSection("Script")

    /** Result 页的两种形态：普通只读代码页与可还原的 bundle 条目视图。 */
    private val resultCards = JPanel(CardLayout()).apply {
        add(resultSection.component, RESULT_CODE_CARD)
        add(bundleSection.component, RESULT_BUNDLE_CARD)
    }

    /** Result 页当前是否展示 bundle 视图；供测试钩子判断当前形态。 */
    private var resultShowsBundle = false

    private var currentRecord: DebugCallRecord? = null

    /** 面板是否已销毁；后台读盘回调据此放弃渲染，避免触碰失效编辑器。 */
    private var disposed = false

    /** 打开大记录后台读盘时，盖在正文区上方的加载遮罩（头部保持即时可见）。 */
    private val bodyLoadingIcon = AsyncProcessIcon("Loading call detail").apply {
        alignmentX = Component.CENTER_ALIGNMENT
    }

    /** 加载遮罩：不透明底色与正文一致，中央是平台转圈图标与提示。 */
    private val bodyLoadingOverlay = JPanel(GridBagLayout()).apply {
        isOpaque = true
        background = JBColor.PanelBackground
        isVisible = false
        add(
            JPanel().apply {
                isOpaque = false
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                add(bodyLoadingIcon)
                add(Box.createVerticalStrut(JBUI.scale(10)))
                add(
                    JBLabel("Loading…").apply {
                        foreground = UIUtil.getLabelDisabledForeground()
                        alignmentX = Component.CENTER_ALIGNMENT
                    }
                )
            }
        )
    }

    /** 正文叠层宿主：铺满 tabs 与加载遮罩，遮罩恒在最上层，读盘时盖住空白正文。 */
    private val bodyHost = object : JPanel() {
        override fun doLayout() {
            val bounds = Rectangle(0, 0, width, height)
            tabs.bounds = bounds
            bodyLoadingOverlay.bounds = bounds
        }

        override fun getPreferredSize(): Dimension = tabs.preferredSize
    }.apply {
        isOpaque = true
        background = JBColor.PanelBackground
        layout = null
        add(tabs)
        add(bodyLoadingOverlay)
        setComponentZOrder(bodyLoadingOverlay, 0)
    }

    private val detailCard = JPanel(BorderLayout()).apply {
        add(headerArea, BorderLayout.NORTH)
        add(bodyHost, BorderLayout.CENTER)
    }

    val component: JComponent = cards.apply {
        border = JBUI.Borders.customLine(JBColor.border(), 1, 0, 0, 0)
        add(emptyLabel, EMPTY_CARD)
        add(detailCard, DETAIL_CARD)
    }

    init {
        // Args/Result/Script 页签复用调试页的自绘图标，与对比页保持一致
        tabs.addTab("Args", ArgsTabIcon, argumentsPage.component, null)
        tabs.addTab("Result", ResultTabIcon, resultCards, null)
        show(null)
    }

    /** 展示一条记录；null 时显示空状态提示并禁用跳转。 */
    fun show(record: DebugCallRecord?) {
        currentRecord = record
        openButton.isEnabled = record != null
        if (record == null) {
            resultShowsBundle = false
            bundleSection.clear()
            hideBodyLoading()
            (cards.layout as CardLayout).show(cards, EMPTY_CARD)
            return
        }
        // 头部只依赖元数据，先立即渲染，避免正文读盘期间整块空白
        header.text = DebugCallHistoryDetailRenderer.headerHtml(record)
        header.caretPosition = 0
        headerScroll.viewport.viewPosition = Point(0, 0)
        (cards.layout as CardLayout).show(cards, DETAIL_CARD)
        val cached = historyService.peekCachedPayload(record)
        if (cached != null || ApplicationManager.getApplication().isUnitTestMode) {
            // 命中缓存，或单测（invokeAndWait 内 show 后立即断言正文）：同步渲染
            hideBodyLoading()
            renderBody(record, cached ?: historyService.loadPayload(record))
            return
        }
        // 首次展示且正文可能上百 MB：payload 的 Files.readAllBytes + 解码放到后台线程，
        // 读回后仅当用户仍停留在该记录才渲染，避免冻结 EDT
        // 读盘期间用加载遮罩盖住正文（头部已即时渲染），避免正文空白或残留上一条
        showBodyLoading()
        val targetId = record.id
        ApplicationManager.getApplication().executeOnPooledThread {
            val payload = historyService.loadPayload(record)
            ApplicationManager.getApplication().invokeLater {
                // 面板已销毁/项目已关闭 → 编辑器已失效，不能再渲染；
                // 用户已换选其它记录（id 单调递增不复用）→ 丢弃过期回调
                if (disposed || project.isDisposed || currentRecord?.id != targetId) {
                    return@invokeLater
                }
                hideBodyLoading()
                renderBody(record, payload)
            }
        }
    }

    /** 正文加载遮罩显隐：进入后台读盘时点亮转圈，上屏或失效时收起。 */
    private fun showBodyLoading() {
        if (!bodyLoadingOverlay.isVisible) {
            bodyLoadingOverlay.isVisible = true
            bodyLoadingIcon.resume()
        }
    }

    private fun hideBodyLoading() {
        if (bodyLoadingOverlay.isVisible) {
            bodyLoadingOverlay.isVisible = false
            bodyLoadingIcon.suspend()
        }
    }

    /** 用已就绪的 payload 渲染 Args / Result / Script 正文；必须在 EDT 上调用。 */
    private fun renderBody(record: DebugCallRecord, payload: DebugCallPayload) {
        // 一次性拉回 payload，同屏内 Args/Result/Script 共用，服务内部有 LRU
        argumentsPage.show(record, payload)
        showResult(record, payload)

        val script = payload.scriptSource?.takeIf { it.isNotBlank() }
        ensureScriptTab(script != null)
        if (script != null) {
            scriptSection.show(script, DebugTextFormat.JAVA)
        }
        cards.revalidate()
        cards.repaint()
    }

    /** 主题切换后重新渲染头部 HTML（编辑器由平台自行跟随主题）。 */
    fun refreshTheme() = show(currentRecord)

    /**
     * 面板销毁：置位后后台读盘回调不再触碰已失效的编辑器。
     *
     * 由父面板 [DebugCallHistoryPanel.dispose] 在组件销毁时调用；本面板不是
     * Disposable，靠此标志防止 executeOnPooledThread 的回调打到已释放组件。
     */
    fun dispose() {
        disposed = true
        bodyLoadingIcon.suspend()
        bodyLoadingIcon.dispose()
        // 各代码页的格式化动效同样显式释放，与 bodyLoadingIcon 对齐：
        // 后台美化回调已靠 disposed 作废，这里停止残留的转圈定时器
        argumentsPage.dispose()
        resultSection.dispose()
        scriptSection.dispose()
    }

    private fun ensureScriptTab(present: Boolean) {
        val index = tabs.indexOfComponent(scriptSection.component)
        if (present && index < 0) {
            // 顺序固定为 Args、Script、Result
            tabs.insertTab("Script", ScriptTabIcon, scriptSection.component, null, 1)
        } else if (!present && index >= 0) {
            tabs.removeTabAt(index)
        }
    }

    /** 展示 Result 页：能还原出 bundle 清单时切换到条目视图，否则回退只读代码页。 */
    private fun showResult(record: DebugCallRecord, payload: DebugCallPayload) {
        val text = payload.resultText
        val bundle = DebugCallHistoryBundle.parse(record, text)
        if (bundle != null) {
            bundleSection.show(record, bundle)
            resultShowsBundle = true
            (resultCards.layout as CardLayout).show(resultCards, RESULT_BUNDLE_CARD)
        } else {
            // 离开 bundle 视图时清空旧记录/条目/动作，避免切回旧记录时沿用过期选中项
            bundleSection.clear()
            resultSection.show(
                text,
                DebugTextFormatDetector.detect(record.resultKind.orEmpty(), text)
            )
            resultShowsBundle = false
            (resultCards.layout as CardLayout).show(resultCards, RESULT_CODE_CARD)
        }
        resultCards.revalidate()
        resultCards.repaint()
    }

    /** 用系统默认程序打开本机文件；bundle 历史条目的 File 动作与调试页行为一致。 */
    private fun openFile(file: File) {
        runCatching {
            if (!Desktop.isDesktopSupported()) {
                error("Desktop API is not supported")
            }
            Desktop.getDesktop().open(file)
        }.onFailure {
            Messages.showErrorDialog(project, "Cannot open ${file.path}: ${it.message}", "Open File")
        }
    }

    /** 在系统文件管理器中定位本机文件。 */
    private fun showInFolder(file: File) {
        runCatching {
            if (!Desktop.isDesktopSupported()) {
                error("Desktop API is not supported")
            }
            Desktop.getDesktop().browseFileDirectory(file)
        }.onFailure {
            Messages.showErrorDialog(
                project,
                "Cannot show ${file.path} in the file manager: ${it.message}",
                "Show in Folder"
            )
        }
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
        private val singleSection = CodeSection("Args")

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

        fun show(record: DebugCallRecord, payload: DebugCallPayload) {
            // 同一条记录重复展示（服务刷新、主题切换）时保留编辑器状态；
            // 头部 HTML 由外层面板另行重绘
            if (record.id == shownRecordId) {
                return
            }
            shownRecordId = record.id
            arguments = DebugCallHistoryArguments.labelArgumentsOf(record, payload)
            if (arguments.isEmpty()) {
                showWholeArguments(record, payload.argumentsText)
            } else {
                showParameterArguments()
            }
            component.revalidate()
            component.repaint()
        }

        /** 当前显示在 Args 页上的编辑器；用于测试与文件类型查询。 */
        fun currentField(): EditorTextField? = currentSection()?.fieldForTest()

        /** 释放本参数页所有代码页（整段 + 逐参数）的格式化动效。 */
        fun dispose() {
            singleSection.dispose()
            parameterSections.values.forEach { it.dispose() }
        }

        /** 当前显示在 Args 页上的代码页；无选中参数时为空。 */
        fun currentSection(): CodeSection? = when {
            arguments.isEmpty() -> singleSection
            else -> selectedIndex?.let { parameterSections[it] }
        }

        fun tabTitles(): List<String> = parameterTabs.values.map { it.text }

        fun selectByName(name: String) {
            parameterTabs.entries
                .firstOrNull { (_, tab) -> tab.text == name }
                ?.let { (index, _) -> selectParameter(index) }
        }

        fun parameterBarVisible(): Boolean = header.isVisible

        fun typeHintText(): String? = typeHint.text.takeIf { typeHint.isVisible }

        private fun showWholeArguments(record: DebugCallRecord, argumentsText: String) {
            header.isVisible = false
            parameterBar.removeAll()
            parameterTabs.clear()
            selectedIndex = null
            singleSection.show(argumentsText, wholeArgumentsLanguage(record, argumentsText))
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
                CodeSection("argument:$index").also { cards.add(it.component, parameterCardName(index)) }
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

        private fun wholeArgumentsLanguage(record: DebugCallRecord, argumentsText: String): DebugTextFormat =
            when (record.argumentMode) {
                DebugCallArgumentMode.JSON -> DebugTextFormat.JSON
                // Label 但没有参数快照（极旧记录）时退回内容识别
                else -> DebugTextFormatDetector.detect("", argumentsText)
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

    /**
     * 单个代码页：文件类型随内容格式变化时重建只读编辑器，右侧竖排工具栏。
     *
     * 工具栏固定为 Copy / Format：Copy 直接取编辑器正文；Format 用平台
     * 格式化器重排正文，依赖文档对应的 PsiFile（虚拟 PSI 文档），
     * 纯文本或格式化器缺失时入口隐藏/置灰。HTML 的 PSI 在后台准备，
     * 就绪后文档热切换并刷新按钮状态。
     */
    private inner class CodeSection(private val toolbarId: String) {

        private val holder = JPanel(BorderLayout())
        private var language: DebugTextFormat? = null
        private var field: EditorTextField? = null

        /** 是否使用虚拟 PSI 文档；超大正文退回普通文档，不再折叠/格式化。 */
        private var psiEnabled = true

        /** 完整正文（未截断）：Copy 取全文，而非截断后的编辑器内容。 */
        private var fullText: String = ""

        /** 大正文后台美化期间的转圈图标与遮罩（盖住编辑器，避免用户以为无响应）。 */
        private val formatIcon = AsyncProcessIcon("Formatting").apply {
            alignmentX = Component.CENTER_ALIGNMENT
        }
        private val formatOverlay = JPanel(GridBagLayout()).apply {
            isOpaque = true
            background = JBColor.PanelBackground
            isVisible = false
            add(
                JPanel().apply {
                    isOpaque = false
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    add(formatIcon)
                    add(Box.createVerticalStrut(JBUI.scale(10)))
                    add(
                        JBLabel("Formatting…").apply {
                            foreground = UIUtil.getLabelDisabledForeground()
                            alignmentX = Component.CENTER_ALIGNMENT
                        }
                    )
                }
            )
        }

        /** 格式化代次：重新展示或再次格式化时作废进行中的后台美化回调。 */
        private var formatGeneration = 0

        private val copyAction = object : AnAction(
            "Copy",
            "Copy the text to the clipboard",
            AllIcons.Actions.Copy
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) = copyText()

            override fun update(e: AnActionEvent) {
                // 用 fullText 判断：截断预览时编辑器只有前缀，但完整正文仍可复制
                e.presentation.isEnabled = fullText.isNotEmpty()
            }
        }

        private val formatAction = object : AnAction(
            "Format",
            "Reformat the text using the IDE code style",
            AllIcons.Actions.ReformatCode
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) = formatText()

            override fun update(e: AnActionEvent) {
                val current = language
                // 纯文本没有可格式化的结构：隐藏按钮而不是置灰
                e.presentation.isVisible = current != null && current != DebugTextFormat.TEXT
                val available = formatAvailable()
                e.presentation.isEnabled = available
                e.presentation.description = when {
                    available -> "Reformat the text using the IDE code style"
                    current != null && !supportsFormatting(current) ->
                        "Reformat the text (no formatter available for this format)"
                    else -> "Reformat the text (nothing to format yet)"
                }
            }
        }

        private val toolbar = ActionManager.getInstance()
            .createActionToolbar(
                "LuckyHttpClient.History.$toolbarId",
                DefaultActionGroup().apply {
                    add(copyAction)
                    add(formatAction)
                },
                false
            )
            .apply { setTargetComponent(holder) }

        val component: JComponent get() = holder

        fun fieldForTest(): EditorTextField? = field

        fun formatAvailableForTest(): Boolean = formatAvailable()

        fun formatForTest() = formatText()

        /** 复制只取当前正文；空文档时按钮已置灰，这里再兜底。 */
        fun copyForTest() = copyText()

        fun toolbarOnRightForTest(): Boolean =
            (holder.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === toolbar.component

        fun show(text: String, language: DebugTextFormat) {
            // 重新展示：作废进行中的后台美化，收起可能残留的格式化遮罩
            formatGeneration++
            hideFormatOverlay()
            // 记住完整正文供 Copy 使用；截断预览只影响编辑器装载的内容
            fullText = text
            val oversized = DebugCallHistoryRenderGuard.isOversized(text)
            // 超大正文只装载有界前缀：避免在 EDT 上把最多 100MB 一次性 setText 冻结界面
            val display = if (oversized) DebugCallHistoryRenderGuard.preview(text) else text
            // 截断预览强制纯文本、不建 PSI：半截结构化正文的高亮/折叠/格式化只会误导
            val renderLanguage = if (oversized) DebugTextFormat.TEXT else language
            val psiEnabled = !oversized && display.length <= DebugRenderLimits.MAX_RENDERED_CHARS
            if (field == null || this.language != renderLanguage || this.psiEnabled != psiEnabled) {
                rebuild(renderLanguage, psiEnabled)
            }
            val current = field ?: return
            // 主题切换（LafManagerListener）、服务通知等非用户活动路径也会走到这里，
            // 写正文与提交 PSI 必须处于写安全上下文；写安全时同步，否则排队
            runInWriteSafeContext {
                val editor = current.getEditor(false)
                if (editor?.isDisposed == true) return@runInWriteSafeContext
                current.text = display
                if (!oversized) {
                    editor?.let { DebugResultEditorFolding.install(it, project, renderLanguage) }
                }
                toolbar.updateActionsAsync()
            }
        }

        private fun rebuild(language: DebugTextFormat, psiEnabled: Boolean) {
            val created = DebugCallHistoryCodeEditor.create(project, language, psiEnabled) {
                // HTML 虚拟 PSI 就绪并热切换后：折叠由 create 重装，这里刷新按钮状态
                toolbar.updateActionsAsync()
            }
            holder.removeAll()
            holder.add(wrapWithOverlay(created), BorderLayout.CENTER)
            holder.add(toolbar.component, BorderLayout.EAST)
            holder.revalidate()
            holder.repaint()
            field = created
            this.language = language
            this.psiEnabled = psiEnabled
            toolbar.updateActionsAsync()
        }

        /** 把编辑器与格式化遮罩叠成一层：遮罩恒在最上层，格式化时盖住编辑器。 */
        private fun wrapWithOverlay(editorField: JComponent): JComponent =
            object : JPanel() {
                override fun doLayout() {
                    val bounds = Rectangle(0, 0, width, height)
                    editorField.bounds = bounds
                    formatOverlay.bounds = bounds
                }

                override fun getPreferredSize(): Dimension = editorField.preferredSize
            }.apply {
                isOpaque = true
                background = JBColor.PanelBackground
                layout = null
                add(editorField)
                add(formatOverlay)
                setComponentZOrder(formatOverlay, 0)
            }

        private fun copyText() {
            // 取完整正文而非编辑器内容：截断预览时编辑器只有有界前缀
            val text = fullText
            if (text.isEmpty()) {
                return
            }
            CopyPasteManager.getInstance().setContents(StringSelection(text))
        }

        /** 用平台格式化器重排正文；格式化后折叠区按新文本重建。 */
        private fun formatText() {
            val current = field ?: return
            val currentLanguage = language ?: return
            val editor = current.getEditor(false) ?: return
            val document = editor.document
            if (document.textLength == 0) {
                return
            }
            // 大 JSON 的生产格式化：Gson 纯文本美化是纯计算，放后台线程跑，
            // 期间转圈遮罩持续播放且不冻 EDT；小正文与其它语言仍走平台格式化器。
            // 单测保持同步（invokeAndWait 后断言正文），不后台、不叠遮罩。
            val text = document.text
            if (!ApplicationManager.getApplication().isUnitTestMode &&
                currentLanguage == DebugTextFormat.JSON &&
                text.length > SYNC_FORMAT_CHARS
            ) {
                formatJsonInBackground(current, text)
                return
            }
            formatWithPlatform(editor, document)
        }

        /** 大 JSON 后台纯文本美化：解析/序列化在后台，回 EDT 写正文并重建折叠。 */
        private fun formatJsonInBackground(current: EditorTextField, source: String) {
            showFormatOverlay()
            val generation = ++formatGeneration
            AppExecutorUtil.getAppExecutorService().execute {
                val pretty = runCatching {
                    PRETTY_JSON.toJson(JsonParser.parseString(source))
                }.getOrNull()
                runInWriteSafeContext {
                    // 期间换选/切页/再次格式化会推进 generation，作废过期回调
                    if (disposed || generation != formatGeneration) {
                        hideFormatOverlay()
                        return@runInWriteSafeContext
                    }
                    hideFormatOverlay()
                    if (pretty != null && pretty != source && current == field) {
                        current.text = pretty
                        current.getEditor(false)?.let {
                            DebugResultEditorFolding.install(it, project, DebugTextFormat.JSON)
                        }
                    }
                    toolbar.updateActionsAsync()
                }
            }
        }

        /** 平台格式化器重排正文（小正文与其它语言）；与调试页一致地静默降级。 */
        private fun formatWithPlatform(editor: Editor, document: Document) {
            val currentLanguage = language ?: return
            val psiManager = PsiDocumentManager.getInstance(project)
            val psiFile = ApplicationManager.getApplication().runReadAction(
                Computable { psiManager.getPsiFile(document) }
            ) ?: return
            val before = document.text
            // 畸形 PSI（解析错误、HTML 语言替换）上 reformatText 可能抛错：
            // 与调试页一致地静默降级，不让 AnAction 弹出无意义的错误提示
            val formatted = runCatching {
                WriteCommandAction.runWriteCommandAction(project) {
                    psiManager.commitDocument(document)
                    CodeStyleManager.getInstance(project).reformatText(psiFile, 0, document.textLength)
                    psiManager.commitDocument(document)
                }
                // 命令结束后再读文本，确保延迟格式化已写回文档
                document.text
            }.getOrNull() ?: return
            if (formatted != before) {
                DebugResultEditorFolding.install(editor, project, currentLanguage)
            }
            toolbar.updateActionsAsync()
        }

        private fun showFormatOverlay() {
            if (!formatOverlay.isVisible) {
                formatOverlay.isVisible = true
                formatIcon.resume()
            }
        }

        private fun hideFormatOverlay() {
            if (formatOverlay.isVisible) {
                formatOverlay.isVisible = false
                formatIcon.suspend()
            }
        }

        /** 面板销毁时显式停止并释放格式化动效，与 bodyLoadingIcon 对齐。 */
        fun dispose() {
            formatIcon.suspend()
            formatIcon.dispose()
        }

        /** 只有结构化格式且文档能对应到 PsiFile 时才能格式化。 */
        private fun formatAvailable(): Boolean {
            val current = field ?: return false
            val currentLanguage = language ?: return false
            if (!supportsFormatting(currentLanguage)) {
                return false
            }
            val document = current.document
            if (document.textLength == 0) {
                return false
            }
            return hasPsiFile(document)
        }

        private fun hasPsiFile(document: Document): Boolean =
            ApplicationManager.getApplication().runReadAction(
                Computable { PsiDocumentManager.getInstance(project).getPsiFile(document) != null }
            )

        /**
         * 当前格式是否有平台格式化器。
         *
         * YAML 依赖 YAML 插件、SQL 依赖 Ultimate 数据库插件；插件缺失时文件
         * 类型退化为纯文本，格式化入口置灰而不是点击无反应。
         * Markdown 没有可用的平台格式化器（重排会改动正文），始终不格式化。
         */
        private fun supportsFormatting(language: DebugTextFormat): Boolean = when (language) {
            DebugTextFormat.JSON,
            DebugTextFormat.XML,
            DebugTextFormat.HTML,
            DebugTextFormat.JAVA -> true
            DebugTextFormat.YAML,
            DebugTextFormat.PROPERTIES,
            DebugTextFormat.SQL -> !isPlainTextFileType(DebugCallHistoryCodeEditor.fileTypeOf(language))
            DebugTextFormat.MARKDOWN,
            DebugTextFormat.TEXT -> false
        }

        private fun isPlainTextFileType(fileType: FileType): Boolean =
            fileType is PlainTextFileType ||
                fileType.name.equals("PLAIN_TEXT", ignoreCase = true) ||
                fileType.name.equals("UNKNOWN", ignoreCase = true)
    }

    /** Bundle 条目下拉项：展示格式化后的标签，同时携带原始条目。 */
    private data class BundleChoice(
        val item: DebugBundleItem,
        val label: String
    ) {
        override fun toString(): String = label
    }

    /**
     * 历史 Bundle 结果页：摘要 + 条目切换 + 逐项详情与动作。
     *
     * 历史只保存 [DebugCallRecordFactory.describeResult] 的条目清单，不含二进制
     * 内容。Binary 条目只展示名称与大小并说明内容未保存；File 条目保留调用时
     * 的本地路径，仍可打开文件或在文件夹中显示；Skipped 条目展示跳过原因。
     * 右上角工具栏提供 Copy，可复制原始清单快照。
     */
    private inner class BundleSection {

        private var record: DebugCallRecord? = null
        private var bundle: DebugResultBundle? = null
        private var selectedIndex = -1
        private var updatingSelection = false
        private var lastDetailText = ""

        private val summaryLabel = JBLabel().apply {
            foreground = UIUtil.getLabelForeground()
            border = JBUI.Borders.empty(4, 10, 4, 0)
        }

        private val copyAction = object : AnAction(
            "Copy",
            "Copy the result snapshot to the clipboard",
            AllIcons.Actions.Copy
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) = copyText()

            override fun update(e: AnActionEvent) {
                // 用 resultSizeChars 判断是否有内容，避免每次 update 都触发文件读取
                e.presentation.isEnabled = (record?.resultSizeChars ?: 0) > 0
            }
        }

        private val toolbar = ActionManager.getInstance()
            .createActionToolbar(
                "LuckyHttpClient.History.bundle",
                DefaultActionGroup().apply { add(copyAction) },
                false
            )

        private val combo = ComboBox<BundleChoice>().apply {
            isFocusable = false
            font = UIUtil.getLabelFont()
            maximumRowCount = 16
            isEnabled = false
            val current = preferredSize
            preferredSize = Dimension(JBUI.scale(320), current.height)
            addItemListener { event ->
                if (event.stateChange == ItemEvent.SELECTED && !updatingSelection) {
                    (event.item as? BundleChoice)?.let { select(it.item.index) }
                }
            }
        }

        private val actions = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, JBUI.scale(8), 0, 0)
        }

        private val detailPane = JEditorPane().apply {
            isEditable = false
            contentType = "text/html"
            putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
            font = UIUtil.getLabelFont()
            background = JBColor.PanelBackground
            border = JBUI.Borders.empty(8, 10)
        }

        private val detailScroll = JBScrollPane(detailPane).apply {
            border = JBUI.Borders.empty()
            viewport.background = JBColor.PanelBackground
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }

        private val selectorRow = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 10, 6, 10)
            add(combo, BorderLayout.WEST)
            add(actions, BorderLayout.CENTER)
        }

        private val header = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(summaryLabel, BorderLayout.CENTER)
            add(toolbar.component, BorderLayout.EAST)
        }

        val component: JComponent = JPanel(BorderLayout()).apply {
            add(
                JPanel(BorderLayout()).apply {
                    isOpaque = false
                    add(header, BorderLayout.NORTH)
                    add(selectorRow, BorderLayout.SOUTH)
                },
                BorderLayout.NORTH
            )
            add(detailScroll, BorderLayout.CENTER)
        }

        init {
            toolbar.setTargetComponent(component)
        }

        fun show(record: DebugCallRecord, bundle: DebugResultBundle) {
            // 同一条记录重复展示（主题切换、服务刷新）时保留选中条目
            val sameRecord = this.record?.id == record.id
            val preferredIndex = if (sameRecord) selectedIndex else -1
            this.record = record
            this.bundle = bundle
            summaryLabel.text = summaryText(bundle)
            rebuildItems(bundle, preferredIndex)
        }

        /** 离开 bundle 视图后释放旧记录、下拉模型、动作与详情，不留存过期状态。 */
        fun clear() {
            record = null
            bundle = null
            selectedIndex = -1
            lastDetailText = ""
            summaryLabel.text = ""
            updatingSelection = true
            combo.model = DefaultComboBoxModel<BundleChoice>()
            combo.isEnabled = false
            combo.toolTipText = null
            updatingSelection = false
            actions.removeAll()
            actions.revalidate()
            actions.repaint()
        }

        private fun rebuildItems(current: DebugResultBundle, preferredIndex: Int) {
            updatingSelection = true
            val model = DefaultComboBoxModel<BundleChoice>()
            current.items.forEach { model.addElement(BundleChoice(it, itemLabel(it))) }
            combo.model = model
            combo.isEnabled = current.items.isNotEmpty()
            if (current.items.isEmpty()) {
                selectedIndex = -1
                combo.selectedIndex = -1
                combo.toolTipText = null
                updatingSelection = false
                actions.removeAll()
                actions.revalidate()
                actions.repaint()
                showEmptyDetail()
                return
            }
            val target = current.items.firstOrNull { it.index == preferredIndex }
                ?: current.items.first()
            combo.selectedIndex = current.items.indexOf(target)
            updatingSelection = false
            select(target.index)
        }

        /** 切换当前条目：同步下拉与动作按钮，刷新详情。 */
        private fun select(index: Int) {
            val current = bundle ?: return
            val item = current.items.firstOrNull { it.index == index } ?: return
            selectedIndex = index
            val position = (0 until combo.itemCount)
                .firstOrNull { combo.getItemAt(it).item.index == index }
            if (position != null && combo.selectedIndex != position) {
                updatingSelection = true
                combo.selectedIndex = position
                updatingSelection = false
            }
            combo.toolTipText = itemTooltip(item)
            rebuildActions(item)
            showDetail(item)
        }

        /** 逐项动作：File 条目可在本机打开或定位；其余条目没有动作。 */
        private fun rebuildActions(item: DebugBundleItem) {
            actions.removeAll()
            if (item is DebugBundleItem.File) {
                val file = File(item.path)
                val missingTip = "The file was missing when the call was recorded"
                val open = JButton("Open").apply {
                    isEnabled = item.exists
                    toolTipText = if (item.exists) "Open ${item.path}" else missingTip
                    addActionListener { openFile(file) }
                }
                val folder = JButton("Show in Folder").apply {
                    isEnabled = item.exists
                    toolTipText = if (item.exists) {
                        "Show ${item.path} in the file manager"
                    } else {
                        missingTip
                    }
                    addActionListener { showInFolder(file) }
                }
                actions.add(open)
                actions.add(folder)
            }
            actions.revalidate()
            actions.repaint()
        }

        private fun showDetail(item: DebugBundleItem) {
            val heading = "#${item.index}  ${item.name}"
            val meta = when (item) {
                is DebugBundleItem.Binary ->
                    "Binary · Size: ${formatSize(item.size)}"

                is DebugBundleItem.File ->
                    "File · Size: ${formatSize(item.size)} · " +
                        if (item.exists) "Exists" else "Missing"

                is DebugBundleItem.Skipped ->
                    "Skipped · Reason: ${item.reason}"
            }
            val note = when (item) {
                is DebugBundleItem.Binary ->
                    "Binary content is not stored in call history. " +
                        "Re-run the call to preview or save it."

                is DebugBundleItem.File -> if (item.exists) {
                    "The file is on this machine. Use Open or Show in Folder to inspect it."
                } else {
                    "The file was missing when this call was recorded."
                }

                is DebugBundleItem.Skipped -> if (item.reason == "item limit" || item.reason == "budget exhausted") {
                    // 历史记录只保存文本快照，没有结果会话：标注不可懒加载并引导重跑
                    "This item was not transferred. Lazy loading is not available for history " +
                        "records. Re-run the call to load it."
                } else {
                    "This item was not transferred, so there is no content to show."
                }
            }
            val plain = buildString {
                append(heading).append('\n')
                append("Type: ").append(meta).append('\n')
                if (item is DebugBundleItem.File) {
                    append("Path: ").append(item.path).append('\n')
                }
                append(note)
            }
            val html = buildString {
                append("<html><body style='color:")
                    .append(hexOf(UIUtil.getLabelForeground()))
                    .append(";'>")
                append("<div style='font-weight:bold;'>")
                    .append(escapeHtml(heading))
                    .append("</div>")
                append("<div style='margin-top:4px;'>")
                    .append(escapeHtml("Type: $meta"))
                    .append("</div>")
                if (item is DebugBundleItem.File) {
                    append("<div style='margin-top:2px;'>")
                        .append(escapeHtml("Path: ${item.path}"))
                        .append("</div>")
                }
                append("<div style='margin-top:8px;color:")
                    .append(hexOf(UIUtil.getLabelDisabledForeground()))
                    .append(";'>")
                    .append(escapeHtml(note))
                    .append("</div>")
                append("</body></html>")
            }
            lastDetailText = plain
            detailPane.text = html
            detailPane.caretPosition = 0
        }

        private fun showEmptyDetail() {
            lastDetailText = "This bundle is empty."
            detailPane.text = "<html><body style='color:" +
                hexOf(UIUtil.getLabelDisabledForeground()) +
                ";'>This bundle is empty.</body></html>"
            detailPane.caretPosition = 0
        }

        /** 摘要行：条目数、跳过数与还原出的二进制总大小。 */
        private fun summaryText(current: DebugResultBundle): String {
            val skipped = current.items.count { it is DebugBundleItem.Skipped }
            return buildString {
                append("Bundle · ")
                    .append(current.items.size)
                    .append(if (current.items.size == 1) " item" else " items")
                if (skipped > 0) {
                    append(" (").append(skipped).append(" skipped)")
                }
                if (current.items.any { it is DebugBundleItem.Binary }) {
                    append(" · ").append(formatSize(current.totalBytes))
                }
            }
        }

        private fun itemLabel(item: DebugBundleItem): String = when (item) {
            is DebugBundleItem.Binary ->
                "#${item.index}  ${item.name} · Binary · ${formatSize(item.size)}"

            is DebugBundleItem.File ->
                "#${item.index}  ${item.name} · File · ${formatSize(item.size)}" +
                    if (item.exists) "" else " · missing"

            is DebugBundleItem.Skipped ->
                "#${item.index}  ${item.name} · Skipped · ${item.reason}"
        }

        private fun itemTooltip(item: DebugBundleItem): String = when (item) {
            is DebugBundleItem.Binary ->
                "${item.name} · Binary · ${formatSize(item.size)}"

            is DebugBundleItem.File -> "${item.name} · ${item.path}"
            is DebugBundleItem.Skipped -> "${item.name} · Skipped · ${item.reason}"
        }

        private fun formatSize(size: Long): String = when {
            size < 0 -> "unknown"
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", size / 1024.0)
            else -> String.format(Locale.ROOT, "%.1f MB", size / (1024.0 * 1024.0))
        }

        private fun copyText() {
            val rec = record ?: return
            val text = historyService.loadPayload(rec).resultText
            if (text.isEmpty()) {
                return
            }
            CopyPasteManager.getInstance().setContents(StringSelection(text))
        }

        private fun hexOf(color: Color): String =
            String.format(Locale.ROOT, "#%06X", color.rgb and 0xFFFFFF)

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

        fun summaryForTest(): String = summaryLabel.text.orEmpty()

        fun itemLabelsForTest(): List<String> =
            (0 until combo.itemCount).map { combo.getItemAt(it).label }

        fun selectedIndexForTest(): Int = selectedIndex

        fun comboEnabledForTest(): Boolean = combo.isEnabled

        fun detailTextForTest(): String = lastDetailText

        fun actionTextsForTest(): List<String> =
            (0 until actions.componentCount).mapNotNull {
                (actions.getComponent(it) as? JButton)?.text
            }

        fun actionEnabledForTest(): List<Boolean> =
            (0 until actions.componentCount).mapNotNull {
                (actions.getComponent(it) as? JButton)?.isEnabled
            }

        fun selectForTest(index: Int) {
            val position = (0 until combo.itemCount)
                .firstOrNull { combo.getItemAt(it).item.index == index } ?: return
            combo.selectedIndex = position
        }

        fun copyActionForTest(): AnAction = copyAction

        /** 内部是否仍保留旧记录/条目/动作状态；离开 bundle 视图后应为 false。 */
        fun hasRetainedStateForTest(): Boolean =
            record != null || bundle != null || selectedIndex != -1 ||
                combo.itemCount > 0 || actions.componentCount > 0 || lastDetailText.isNotEmpty()
    }

    internal fun tabTitlesForTest(): List<String> =
        (0 until tabs.tabCount).map { tabs.getTitleAt(it) }

    /** 页签图标；供测试验证 Args/Result/Script 图标已装配。 */
    internal fun tabIconsForTest(): List<Icon?> =
        (0 until tabs.tabCount).map { tabs.getIconAt(it) }

    /** 跳转按钮是否可用；无选中记录时应为 false。 */
    internal fun openButtonEnabledForTest(): Boolean = openButton.isEnabled

    /** 模拟点击头部跳转按钮；0ms 避免测试等待按钮动画。 */
    internal fun clickOpenForTest() = openButton.doClick(0)

    internal fun editorTextForTest(tabTitle: String): String? =
        codeFieldForTest(tabTitle)?.text

    /** 代码页的文件类型：决定语法高亮（JSON/Java 等）。 */
    internal fun fileTypeNameForTest(tabTitle: String): String? =
        codeFieldForTest(tabTitle)?.fileType?.name

    /** 代码页是否为只读 viewer；不依赖编辑器实例是否已创建。 */
    internal fun viewerForTest(tabTitle: String): Boolean? =
        codeFieldForTest(tabTitle)?.isViewer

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

    /** 代码页的编辑器组件；测试用于强制创建编辑器与断言工具栏。 */
    internal fun codeFieldForTest(tabTitle: String): EditorTextField? = fieldForTest(tabTitle)

    /** 代码页折叠模型中的区域数量；为 0 说明左侧不会出现折叠箭头。 */
    internal fun foldRegionCountForTest(tabTitle: String): Int =
        fieldForTest(tabTitle)?.getEditor(false)?.foldingModel?.allFoldRegions?.size ?: 0

    /** 代码页的 Format 按钮当前是否可用。 */
    internal fun formatEnabledForTest(tabTitle: String): Boolean? =
        sectionForTest(tabTitle)?.formatAvailableForTest()

    /** 模拟点击代码页的 Format 按钮。 */
    internal fun formatForTest(tabTitle: String) = sectionForTest(tabTitle)?.formatForTest()

    /** 代码页右侧工具栏是否竖排在正文东侧。 */
    internal fun toolbarOnRightForTest(tabTitle: String): Boolean? =
        sectionForTest(tabTitle)?.toolbarOnRightForTest()

    /** 模拟点击代码页的 Copy 按钮。 */
    internal fun copyForTest(tabTitle: String) = sectionForTest(tabTitle)?.copyForTest()

    /** Result 页当前是否展示可还原的 bundle 条目视图；否则展示只读代码页。 */
    internal fun resultShowsBundleForTest(): Boolean = resultShowsBundle

    /** bundle 摘要行；非 bundle 视图时为 null。 */
    internal fun bundleSummaryForTest(): String? =
        if (resultShowsBundle) bundleSection.summaryForTest() else null

    /** bundle 条目下拉的全部标签；非 bundle 视图时为空。 */
    internal fun bundleItemLabelsForTest(): List<String> =
        if (resultShowsBundle) bundleSection.itemLabelsForTest() else emptyList()

    /** 当前选中的 bundle 条目下标；非 bundle 视图或空集合时为 -1。 */
    internal fun selectedBundleItemIndexForTest(): Int =
        if (resultShowsBundle) bundleSection.selectedIndexForTest() else -1

    /** 模拟在下拉中切换条目；非 bundle 视图时忽略。 */
    internal fun selectBundleItemForTest(index: Int) {
        if (resultShowsBundle) {
            bundleSection.selectForTest(index)
        }
    }

    /** 当前条目详情的纯文本快照；非 bundle 视图时为 null。 */
    internal fun bundleDetailForTest(): String? =
        if (resultShowsBundle) bundleSection.detailTextForTest() else null

    /** 当前条目动作按钮的文案；非 File 条目为空。 */
    internal fun bundleItemActionTextsForTest(): List<String> =
        if (resultShowsBundle) bundleSection.actionTextsForTest() else emptyList()

    /** 当前条目动作按钮是否可用；File 缺失时均为 false。 */
    internal fun bundleItemActionEnabledForTest(): List<Boolean> =
        if (resultShowsBundle) bundleSection.actionEnabledForTest() else emptyList()

    /** bundle 条目下拉是否可用；空集合或非 bundle 视图时为 false。 */
    internal fun bundleComboEnabledForTest(): Boolean =
        resultShowsBundle && bundleSection.comboEnabledForTest()

    /** bundle 工具栏的 Copy 动作本身；非 bundle 视图时为 null。 */
    internal fun bundleCopyActionForTest(): AnAction? =
        if (resultShowsBundle) bundleSection.copyActionForTest() else null

    /** bundle 视图内部是否保留旧记录/条目/动作状态；离开视图后应复位为 false。 */
    internal fun bundleHasRetainedStateForTest(): Boolean =
        bundleSection.hasRetainedStateForTest()

    private fun sectionForTest(tabTitle: String): CodeSection? = when (tabTitle) {
        "Args" -> argumentsPage.currentSection()
        "Result" -> resultSection
        "Script" -> scriptSection
        else -> null
    }

    private companion object {
        /** 生产环境超过该字符数的 JSON 走后台纯文本美化（与调试页一致），避免平台格式化冻 EDT。 */
        private const val SYNC_FORMAT_CHARS = 20_000

        /** 纯文本 JSON 美化器：不建 PSI、不触发平台格式化。 */
        private val PRETTY_JSON = GsonBuilder().setPrettyPrinting().create()

        private const val EMPTY_CARD = "empty"
        private const val DETAIL_CARD = "detail"
        /** 非 Label 模式整段编辑器在 Args 卡片中的名字。 */
        private const val SINGLE_CARD = "arguments"
        private const val PARAMETER_CARD_PREFIX = "argument:"
        /** Result 页的只读代码页与 bundle 条目视图卡片名。 */
        private const val RESULT_CODE_CARD = "result-code"
        private const val RESULT_BUNDLE_CARD = "result-bundle"
    }
}
