package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.util.PsiNavigationSupport
import com.intellij.json.JsonFileType
import com.intellij.json.editor.folding.JsonFoldingBuilder
import com.intellij.json.psi.JsonFile
import com.intellij.lang.xml.XmlFoldingBuilder
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.pom.Navigatable
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.xml.XmlFile
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.expr.ResultExpressionEvaluator
import com.luckyframework.idea.debug.expr.ResultExpressionRegistry
import com.luckyframework.idea.debug.expr.ResultJsonModel
import com.luckyframework.idea.debug.expr.SpringResultExpressionEvaluator
import com.luckyframework.idea.debug.invoke.DebugJsonDocumentation
import com.luckyframework.idea.debug.invoke.DebugParameter
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Result 页的只读结果视图。
 *
 * 正文不再用 `JTextArea` 渲染，而是换成与 Logs 相同的平台编辑器：
 * 字体、前景/背景色都取自编辑器 color scheme，两个页签视觉一致。
 * 编辑器左侧固定显示行号；JSON/XML/HTML 结果分别装上平台折叠区域
 * （JSON 用 `JsonFoldingBuilder`，XML/HTML 用 `XmlFoldingBuilder`），
 * 并启用对应文件类型的语法高亮，折叠箭头可直接点击。
 *
 * 元信息（Return type / Result kind / Elapsed）从正文挪到正文上方：
 * 这样行号从 JSON 第一行开始计数，复制结果也不会把元信息带进剪贴板。
 */
internal class DebugResultView(
    private val project: Project,
    /** 求值表达式时用来加载 spring-expression 的模块；由导航面板按当前接口提供。 */
    private val moduleProvider: () -> Module? = { null },
    /** 表达式求值器；测试注入同步实现，默认反射调用模块 classpath 里的 Spring。 */
    private val expressionEvaluator: ResultExpressionEvaluator = SpringResultExpressionEvaluator(),
    /** 求值执行器；默认走应用线程池，测试可传同步执行。 */
    private val expressionExecutor: (Runnable) -> Unit =
        { AppExecutorUtil.getAppExecutorService().execute(it) },
    /** 表达式错误提示；默认弹窗，测试注入收集器断言错误文本。 */
    private val expressionErrorReporter: (String) -> Unit = { message ->
        Messages.showErrorDialog(project, message, "SpEL 表达式错误")
    }
) : Disposable {

    private val disposable = Disposer.newDisposable("lucky.debug.result")

    /**
     * 结果 JSON 背后的虚拟 PSI 文件。
     *
     * 折叠区域由 JSON folding builder 基于 PSI 构建；纯 document 没有 PsiFile，
     * 编辑器只会高亮、不会出现折叠箭头。
     */
    private val jsonPsiFile = PsiFileFactory.getInstance(project)
        .createFileFromText(JSON_FILE_NAME, JsonFileType.INSTANCE, "")

    private val jsonFoldingBuilder = JsonFoldingBuilder()

    /** XML/HTML 共用平台 [XmlFoldingBuilder]：平台也把它注册给 HTML 语言。 */
    private val xmlFoldingBuilder = XmlFoldingBuilder()

    /**
     * XML/HTML 编辑器文件类型。
     *
     * 按扩展名在运行时取而不是直接引用 `XmlFileType`/`HtmlFileType`：
     * 2024.1 中它们在平台 `app.jar`，2026.3 起移到 xml-plugin，
     * 直接引用会让插件在缺少 XML 支持的平台上类加载失败。
     */
    private val xmlFileType: FileType = FileTypeManager.getInstance().getFileTypeByExtension("xml")
    private val htmlFileType: FileType = FileTypeManager.getInstance().getFileTypeByExtension("html")

    /** XML/HTML 结果背后的虚拟 PSI 文件：平台折叠 builder 只能基于 PSI 计算折叠区。 */
    private val xmlPsiFile = PsiFileFactory.getInstance(project)
        .createFileFromText(XML_FILE_NAME, xmlFileType, "")
    private val htmlPsiFile = PsiFileFactory.getInstance(project)
        .createFileFromText(HTML_FILE_NAME, htmlFileType, "")

    /** 折叠重建是否已排队；连续请求只保留最后一个待处理项。 */
    private val foldingScheduled = AtomicBoolean(false)

    /** 待处理的折叠重建：编辑器与语言成对保存，避免新旧结果串用。 */
    private val pendingFolding = AtomicReference<Pair<Editor, ResultLanguage>?>(null)

    /** 正文软换行开关；与 Logs 一致，默认单行显示，长行横向滚动。 */
    private var wrapLines = false

    /** 字段注释开关；默认关闭，开启后在 JSON 字段行尾显示 Javadoc 说明。 */
    private var showComments = false

    /** 当前结果的字段路径 → 单行说明；没有文档的字段不进入结果。 */
    private var fieldComments: Map<String, String> = emptyMap()

    /** 当前展示的正文卡片，决定工具栏动作是否可用。 */
    private var currentCard = CARD_PLAIN

    private val jsonField = object : EditorTextField(
        jsonPsiFile.viewProvider.document,
        project,
        JsonFileType.INSTANCE
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            // 编辑器首次创建时文档可能已有内容（结果先于显示写入）
            installFoldRegions(editor, ResultLanguage.JSON)
        }
    }.apply { configureEditor() }

    private val xmlField = object : EditorTextField(
        xmlPsiFile.viewProvider.document,
        project,
        xmlFileType
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            installFoldRegions(editor, ResultLanguage.XML)
        }
    }.apply { configureEditor() }

    private val htmlField = object : EditorTextField(
        htmlPsiFile.viewProvider.document,
        project,
        htmlFileType
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            installFoldRegions(editor, ResultLanguage.HTML)
        }
    }.apply { configureEditor() }

    private val plainField = EditorTextField("", project, PlainTextFileType.INSTANCE)
        .apply { configureEditor() }

    /** 编辑器统一配置：行号 + 折叠栏 + 编辑器字体。 */
    private fun EditorTextField.configureEditor() {
        // 只读 viewer：可选中/复制/折叠，但不能输入
        setViewer(true)
        setOneLineMode(false)
        minimumSize = Dimension(0, 0)
        addSettingsProvider { editor ->
            // 与 Logs 控制台看齐：字体、前景/背景色都取全局编辑器 scheme；
            // EditorTextField 新建的编辑器在未显示时不一定继承它
            editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
            editor.settings.apply {
                isLineNumbersShown = true
                isFoldingOutlineShown = true
                // 结果默认全部展开，折叠全部按钮由用户手动触发
                isAutoCodeFoldingEnabled = false
                isUseSoftWraps = wrapLines
                isCaretRowShown = false
                isWhitespacesShown = false
                isRightMarginShown = false
                additionalLinesCount = 0
                additionalColumnsCount = 0
            }
            editor.foldingModel.isFoldingEnabled = true
            // EditorTextField 默认隐藏滚动条；结果超出可视区后需要能滚动查看
            editor.setVerticalScrollbarVisible(true)
            // 默认单行显示，长行需要横向滚动条
            editor.setHorizontalScrollbarVisible(true)
        }
    }

    // ===== 元信息行 =====

    /**
     * 元信息字体：平台 UI 字体（Dialog），比正文小一号。
     *
     * 不能跟随编辑器字体（JetBrains Mono 等）按名字新建 Font：
     * 主字体不含 CJK 字形，Swing 标签渲染中文（如错误标题“内部错误”）会变成方框；
     * 编辑器能显示中文靠的是 JBR 的文本层回退，标签不会继承。
     * UI 字体（Dialog）自带中文回退，字号仍与编辑器正文保持错落。
     */
    private val metaFont: Font = runCatching {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val size = (scheme.editorFontSize - 1).coerceAtLeast(11).toFloat()
        UIUtil.getLabelFont().deriveFont(Font.PLAIN, size)
    }.getOrDefault(UIUtil.getLabelFont())

    /** 胶囊统一字体：小号粗体；类型片段也用它，三个胶囊字重保持一致。 */
    private val pillFont: Font = metaFont.deriveFont(Font.BOLD)

    /** 编辑器背景：与 Logs 控制台同一 scheme 背景。 */
    private val editorBackground: Color
        get() = runCatching { EditorColorsManager.getInstance().globalScheme.defaultBackground }
            .getOrDefault(UIUtil.getPanelBackground())

    /**
     * 返回值类型胶囊：外层类与泛型参数在胶囊内分开着色，各自独立跳转。
     *
     * 不用单个超链接组件：`PageResult<TdiProfileKeypoint>` 需要两个可点击片段，
     * 且容器类与类型参数要用不同颜色区分。
     */
    private val typePill = PillPanel(TYPE_PILL_PALETTE.background)

    /** 当前展示的类型片段；悬停提示与点击目标都从这里取。 */
    private var typeSegments: List<TypeSegment> = emptyList()

    /** 失败结果：错误标题放进类型胶囊，用错误色文字展示。 */
    private val errorTitleLabel = EllipsisLabel().apply {
        font = pillFont
    }

    /** 第一个胶囊：SUCCESS / ERROR。 */
    private val statusBadge = PillBadge(pillFont)

    /** 元信息行最右侧的数据类型文字：无胶囊背景，颜色取自平台文件类型图标。 */
    private val kindLabel = JBLabel().apply {
        isOpaque = false
        font = pillFont
        border = JBUI.Borders.empty(0, 4, 0, 0)
    }

    /**
     * SpEL 表达式图标：只在 JSON 结果时出现，选中后展开胶囊下方的表达式输入框。
     *
     * 放在数据类型文字的左侧，仍贴整行最右侧，不挤占胶囊行。
     */
    private val expressionToggle = ExpressionToggleLabel().apply {
        toolTipText = "展开 SpEL 表达式栏"
        isVisible = false
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(event)) {
                    setExpressionBarVisible(!expressionBar.isVisible)
                }
            }
        })
    }

    /** 元信息行右侧：表达式图标 + 数据类型文字。 */
    private val kindArea = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(2), 0)).apply {
        isOpaque = false
        add(expressionToggle)
        add(kindLabel)
    }

    /** 已应用表达式的结果；按顺序叠加，取消只能从最后一条开始。 */
    private data class AppliedExpression(val expression: String, val json: String)

    private val appliedExpressions = ArrayList<AppliedExpression>()

    /** 当前结果的原始 JSON 正文，表达式全部取消后回到它。 */
    private var originalJsonBody: String? = null

    /** 返回类型字段树：作为表达式补全的静态回退模型。 */
    private var originalReturnFields: DebugParameter? = null

    private var expressionBusy = false

    /** 求值/结果切换的代次：异步返回时丢弃过期结果。 */
    private var expressionGeneration = 0

    /** 视图已释放：异步求值返回后不再触碰 Swing 组件。 */
    private var disposed = false

    /** 表达式栏：胶囊 + 输入框；求值、取消与错误提示都由视图回调处理。 */
    private val expressionBar = ResultExpressionBar(
        project,
        onApply = { applyExpression(it) },
        onRemoveLast = { removeLastExpression() },
        onEditLast = { editLastExpression() },
        onError = { expressionErrorReporter(it) }
    ).also { it.registerModels(null, null) }

    /** 第二个胶囊：执行时间；只用数值与单位，暖色胶囊与状态/类型区分。 */
    private val elapsedBadge = PillBadge(pillFont).apply {
        style(TIMING_PALETTE.background, TIMING_PALETTE.foreground)
    }

    // ===== 正文 =====

    /** HTML 结果的原始正文：预览卡片渲染它，源码卡片仍显示规范化后的文本。 */
    private var htmlSource: String? = null

    /** 相对资源（CSS/JS/图片）的基准地址；取请求的 baseUrl。 */
    private var htmlBaseUrl: String? = null

    /** 预览关闭后回到的源码卡片；HTML 只可能来自文本正文。 */
    private var sourceCard = CARD_PLAIN

    /** HTML 预览容器；JCEF 浏览器首次预览时才创建。 */
    private val htmlPanel = JPanel(BorderLayout()).apply {
        isOpaque = true
        background = editorBackground
    }

    private var htmlBrowser: Any? = null

    private val cards = JPanel(CardLayout()).apply {
        add(jsonField, CARD_JSON)
        add(xmlField, CARD_XML)
        add(htmlField, CARD_HTML_SOURCE)
        add(plainField, CARD_PLAIN)
        add(htmlPanel, CARD_HTML)
    }

    // ===== 工具栏 =====

    private val formatAction = object : AnAction(
        "Format Result",
        "Reformat the JSON/XML/HTML result using the IDE code style",
        AllIcons.Actions.ReformatCode
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = formatCurrent()

        override fun update(e: AnActionEvent) {
            val available = formatAvailable()
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
            e.presentation.description = formatDescription()
        }
    }

    /** HTML 预览开关：只在结果是 HTML 时出现，点击在源码与渲染页之间切换。 */
    private val previewAction = object : ToggleAction(
        "Preview HTML",
        "Render the HTML result as a page; without JCEF it opens in the system browser",
        AllIcons.General.Web
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = currentCard == CARD_HTML

        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (state) {
                showHtmlPreview()
            } else {
                showSource()
            }
        }

        override fun update(e: AnActionEvent) {
            val available = htmlSource != null
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
            e.presentation.icon = AllIcons.General.Web
        }
    }

    /** 字段注释开关：工具栏第一个图标，默认关闭。 */
    private val commentAction = object : ToggleAction(
        "Show Field Comments",
        "Show Javadoc comments after JSON fields",
        JsonFieldComments.icon()
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = showComments

        override fun setSelected(e: AnActionEvent, state: Boolean) = setShowComments(state)

        override fun update(e: AnActionEvent) {
            val available = currentCard == CARD_JSON && jsonField.document.textLength > 0
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
            e.presentation.icon = JsonFieldComments.icon()
        }
    }

    private val collapseAction = object : AnAction(
        "Collapse All",
        "Fold every JSON object/array and XML/HTML tag block",
        AllIcons.Actions.Collapseall
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = setAllRegionsExpanded(false)

        override fun update(e: AnActionEvent) {
            val available = isEditorCard() && foldRegionCount() > 0
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
        }
    }

    private val expandAction = object : AnAction(
        "Expand All",
        "Unfold every folded JSON object/array and XML/HTML tag block",
        AllIcons.Actions.Expandall
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = setAllRegionsExpanded(true)

        override fun update(e: AnActionEvent) {
            val available = isEditorCard() && foldRegionCount() > 0
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
        }
    }

    private val wrapAction = object : ToggleAction(
        "Wrap Lines",
        "Wrap long result lines; disabled keeps one line and scrolls horizontally",
        AllIcons.Actions.ToggleSoftWrap
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = wrapLines

        override fun setSelected(e: AnActionEvent, state: Boolean) = setWrapLines(state)
    }

    private val copyAction = object : AnAction(
        "Copy Result",
        "Copy the result body to the clipboard",
        AllIcons.Actions.Copy
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = copyResult()

        override fun update(e: AnActionEvent) {
            val available = hasText()
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
        }
    }

    /** 结果工具栏：与 Logs 一样竖排在正文右侧。 */
    private val toolbar = ActionManager.getInstance()
        .createActionToolbar(
            "LuckyHttpClient.DebugResult",
            DefaultActionGroup().apply {
                add(commentAction)
                add(formatAction)
                add(previewAction)
                add(copyAction)
                add(collapseAction)
                add(expandAction)
                add(wrapAction)
            },
            false
        )
        .apply { setTargetComponent(this@DebugResultView.cards) }

    /** 元信息单行：状态、执行时间、返回值类型；数据类型文字单独贴最右侧。 */
    private val metaRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
        isOpaque = false
        add(statusBadge)
        add(elapsedBadge)
        add(typePill)
    }

    private val metaPanel = JPanel(BorderLayout()).apply {
        isOpaque = true
        background = editorBackground
        border = JBUI.Borders.empty(2, 8, 2, 6)
        // 三个胶囊左对齐，表达式图标与数据类型文字贴最右侧
        add(metaRow, BorderLayout.WEST)
        add(kindArea, BorderLayout.EAST)
        isVisible = false
    }

    /** 元信息行 + 表达式栏：输入框显示在胶囊行下方、正文上方。 */
    private val headerPanel = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(metaPanel, BorderLayout.NORTH)
        add(expressionBar, BorderLayout.CENTER)
    }

    /** 正文容器：编辑器居中，工具栏竖排在右侧（与 Logs 一致）。 */
    private val bodyPanel = JPanel(BorderLayout()).apply {
        add(cards, BorderLayout.CENTER)
        add(toolbar.component, BorderLayout.EAST)
    }

    private val rootPanel = JPanel(BorderLayout()).apply {
        add(headerPanel, BorderLayout.NORTH)
        add(bodyPanel, BorderLayout.CENTER)
    }

    /** Result 页使用的组件；提示条由调用方放在它上方。 */
    val component: JPanel get() = rootPanel

    init {
        jsonField.setDisposedWith(disposable)
        xmlField.setDisposedWith(disposable)
        htmlField.setDisposedWith(disposable)
        plainField.setDisposedWith(disposable)
        Disposer.register(disposable, expressionBar)
    }

    /**
     * 成功结果：JSON/XML/HTML 走对应文件类型的高亮与折叠，其余文本走普通编辑器。
     *
     * [comments] 为返回类型字段的路径 → 说明，字段注释开关开启时绘制到行尾。
     * [fields] 是返回类型的字段结构，挂到 JSON 虚拟文件上供悬停 key 展示文档。
     * [baseUrl] 是请求的基准地址，HTML 预览用它解析相对资源。
     */
    fun showSuccess(
        returnType: String?,
        kind: String,
        body: String,
        elapsedMs: Long,
        comments: Map<String, String> = emptyMap(),
        fields: DebugParameter? = null,
        baseUrl: String? = null,
        truncated: Boolean = false
    ) {
        metaPanel.isVisible = true
        statusBadge.text = SUCCESS_BADGE_TEXT
        statusBadge.style(SUCCESS_PALETTE.background, SUCCESS_PALETTE.foreground)
        // JSON/XML/HTML 各自使用带语法高亮的编辑器；普通文本保持纯净
        val language = resultLanguage(kind, body)
        showKind(kindVisual(kind, body, language), truncated)
        renderReturnType(returnType?.takeIf { it.isNotBlank() } ?: "?")
        updateElapsed(elapsedMs)
        fieldComments = comments
        // HTML 保留原文供预览；正文仍先按源码展示，预览由工具栏按钮触发
        htmlSource = body.takeIf { language == ResultLanguage.HTML }
        htmlBaseUrl = baseUrl
        // 新结果重置表达式栈：只有 JSON 结果允许继续变换
        originalJsonBody = body.takeIf { language == ResultLanguage.JSON }
        originalReturnFields = fields
        resetExpressions()
        // 悬停字段 key 的文档与行尾注释共用同一份返回类型字段索引
        DebugJsonDocumentation.attachFields(jsonPsiFile, if (language == ResultLanguage.JSON) fields else null)
        showBody(body, language)
        refreshMeta()
    }

    /** 失败结果：状态胶囊变红，第三个胶囊展示错误标题，正文是消息与堆栈。 */
    fun showFailure(title: String, body: String, elapsedMs: Long) {
        fieldComments = emptyMap()
        htmlSource = null
        htmlBaseUrl = null
        originalJsonBody = null
        originalReturnFields = null
        resetExpressions()
        // 失败正文是纯文本，清掉上一个结果留下的字段文档索引
        DebugJsonDocumentation.attachFields(jsonPsiFile, null)
        metaPanel.isVisible = true
        statusBadge.text = ERROR_BADGE_TEXT
        statusBadge.style(ERROR_PALETTE.background, ERROR_PALETTE.foreground)
        // 失败正文是纯文本：数据类型文字显示 TXT
        showKind(TEXT_KIND)
        showErrorTitle(title)
        updateElapsed(elapsedMs)
        showBody(body, ResultLanguage.TEXT)
        refreshMeta()
    }

    /** 普通提示（容器未启动、启动失败等）：不展示元信息行。 */
    fun showMessage(text: String) {
        fieldComments = emptyMap()
        htmlSource = null
        htmlBaseUrl = null
        originalJsonBody = null
        originalReturnFields = null
        resetExpressions()
        DebugJsonDocumentation.attachFields(jsonPsiFile, null)
        metaPanel.isVisible = false
        kindLabel.text = ""
        kindLabel.toolTipText = null
        showBody(text, ResultLanguage.TEXT)
        refreshMeta()
    }

    fun clear() = showMessage("")

    // ===== SpEL 表达式 =====

    /** 图标切换表达式栏；展开时把焦点交给输入框。 */
    private fun setExpressionBarVisible(visible: Boolean) {
        if (expressionBar.isVisible == visible) {
            return
        }
        expressionBar.isVisible = visible
        expressionToggle.setSelected(visible)
        expressionToggle.toolTipText = if (visible) "收起 SpEL 表达式栏" else "展开 SpEL 表达式栏"
        headerPanel.revalidate()
        headerPanel.repaint()
        if (visible) {
            expressionBar.requestInputFocus()
        }
    }

    /** 新结果/清空时重置表达式栈：隐藏输入框、清空胶囊与补全模型。 */
    private fun resetExpressions() {
        expressionGeneration++
        expressionBusy = false
        appliedExpressions.clear()
        expressionBar.setBusy(false)
        expressionBar.clearInput()
        expressionBar.setApplied(emptyList())
        setExpressionBarVisible(false)
        expressionToggle.isVisible = originalJsonBody != null
        updateExpressionModels()
    }

    /**
     * 应用一条表达式：`#root` 是原始结果或上一条表达式的结果。
     *
     * 求值交给注入的执行器；返回时用代次校验丢弃过期结果，
     * 失败保留输入并弹窗提示错误。
     */
    private fun applyExpression(expression: String) {
        val original = originalJsonBody ?: return
        if (expressionBusy) {
            return
        }
        val rootJson = appliedExpressions.lastOrNull()?.json ?: original
        expressionBusy = true
        expressionBar.setBusy(true)
        val generation = ++expressionGeneration
        val module = moduleProvider()
        expressionExecutor(
            Runnable {
                val outcome = expressionEvaluator.evaluate(expression, rootJson, module)
                ApplicationManager.getApplication().invokeLater {
                    if (disposed || project.isDisposed || generation != expressionGeneration) {
                        return@invokeLater
                    }
                    expressionBusy = false
                    expressionBar.setBusy(false)
                    val json = outcome.json
                    if (!outcome.isSuccess || json == null) {
                        expressionErrorReporter(outcome.error ?: "表达式求值失败")
                        // 弹窗关闭后回到输入框，方便直接修改失败表达式
                        expressionBar.requestInputFocus()
                        return@invokeLater
                    }
                    appliedExpressions += AppliedExpression(expression, json)
                    expressionBar.setApplied(appliedExpressions.map { it.expression })
                    expressionBar.clearInput()
                    // 回车提交会重建编辑器（setBusy），求值完成主动交回焦点
                    expressionBar.requestInputFocus()
                    showExpressionResult(json)
                }
            }
        )
    }

    /**
     * 取消最后一条表达式：结果回退到上一条表达式的输出，全部取消后回到原始 JSON。
     *
     * 胶囊只允许关闭最后一条，因此这里是严格的 LIFO。
     */
    private fun removeLastExpression() {
        if (appliedExpressions.isEmpty()) {
            return
        }
        expressionGeneration++
        expressionBusy = false
        expressionBar.setBusy(false)
        appliedExpressions.removeAt(appliedExpressions.lastIndex)
        expressionBar.setApplied(appliedExpressions.map { it.expression })
        val body = appliedExpressions.lastOrNull()?.json ?: originalJsonBody ?: return
        showExpressionResult(body)
    }

    /**
     * 双击最后一条胶囊：取回输入框继续编辑。
     *
     * 表达式按顺序叠加，只有栈顶能取回；取回同时回退结果，
     * 修改后回车会重新求值并追加到栈顶。
     */
    private fun editLastExpression() {
        if (appliedExpressions.isEmpty() || expressionBusy) {
            return
        }
        val expression = appliedExpressions.last().expression
        removeLastExpression()
        expressionBar.beginEdit(expression)
    }

    /** 展示表达式结果：JSON 编辑器 + 折叠/注释/补全模型与正文保持同步。 */
    private fun showExpressionResult(json: String) {
        showBody(json, ResultLanguage.JSON)
        // 结果只做紧凑序列化；缩进与换行交给平台格式化器，与编辑器 Reformat Code 一致
        formatWithPlatform(jsonPsiFile)
        updateJsonDocumentation()
        refreshComments()
        updateExpressionModels()
        refreshMeta()
    }

    /** 表达式结果与返回类型字段不对应：应用期间移除 key 的悬停文档。 */
    private fun updateJsonDocumentation() {
        DebugJsonDocumentation.attachFields(
            jsonPsiFile,
            if (appliedExpressions.isEmpty()) originalReturnFields else null
        )
    }

    /** 当前 `#root` 的补全结构：运行时 JSON 优先，返回类型字段树兜底。 */
    private fun updateExpressionModels() {
        val original = originalJsonBody
        if (original == null) {
            expressionBar.updateModels(null, null)
            return
        }
        val current = appliedExpressions.lastOrNull()?.json ?: original
        expressionBar.updateModels(
            ResultJsonModel.parse(current),
            ResultExpressionRegistry.declaredModel(originalReturnFields)
        )
    }

    /** 右上角数据类型文字：只换文案与颜色，不参与胶囊行布局；超限正文追加截断标记。 */
    private fun showKind(visual: KindVisual, truncated: Boolean = false) {
        kindLabel.text = if (truncated) "${visual.text}（已截断）" else visual.text
        kindLabel.toolTipText = if (truncated) TRUNCATED_HINT else null
        kindLabel.foreground = visual.color
    }

    var wrapLinesEnabled: Boolean
        get() = wrapLines
        set(value) = setWrapLines(value)

    /**
     * 正文替换。
     *
     * 按结果语言选编辑器：JSON/XML/HTML 都带语法高亮与折叠，
     * 其余文本走 [plainField]；四者字体与行号行为一致，
     * 卡片切换不影响工具栏状态。
     */
    private fun showBody(text: String, language: ResultLanguage) {
        val body = normalizeForEditor(text)
        // 新正文总是先显示源码；HTML 预览由工具栏按钮主动切换
        sourceCard = cardOf(language)
        currentCard = sourceCard
        when (language) {
            ResultLanguage.JSON -> {
                jsonField.setText(body)
                scheduleFoldRegions(jsonField.getEditor(false), language)
            }
            ResultLanguage.XML -> {
                xmlField.setText(body)
                scheduleFoldRegions(xmlField.getEditor(false), language)
                refreshComments()
            }
            ResultLanguage.HTML -> {
                htmlField.setText(body)
                scheduleFoldRegions(htmlField.getEditor(false), language)
                refreshComments()
            }
            ResultLanguage.TEXT -> {
                plainField.setText(body)
                // 文本结果没有 JSON 字段，移除残留的行尾注释
                refreshComments()
            }
        }
        (cards.layout as CardLayout).show(cards, currentCard)
        // 新结果从第一行开始阅读；编辑器延迟创建时由 onEditorAdded 负责定位
        val editor = cardField(currentCard)?.getEditor(false)
        runCatching { editor?.scrollingModel?.scrollVertically(0) }
        toolbar.updateActionsAsync()
    }

    /** 语言对应的源码卡片。 */
    private fun cardOf(language: ResultLanguage): String = when (language) {
        ResultLanguage.JSON -> CARD_JSON
        ResultLanguage.XML -> CARD_XML
        ResultLanguage.HTML -> CARD_HTML_SOURCE
        ResultLanguage.TEXT -> CARD_PLAIN
    }

    /** 卡片对应的编辑器；HTML 预览卡片不是编辑器。 */
    private fun cardField(card: String): EditorTextField? = when (card) {
        CARD_JSON -> jsonField
        CARD_XML -> xmlField
        CARD_HTML_SOURCE -> htmlField
        CARD_PLAIN -> plainField
        else -> null
    }

    /** 卡片对应的结果语言；预览卡片按纯文本处理。 */
    private fun languageOfCard(card: String): ResultLanguage = when (card) {
        CARD_JSON -> ResultLanguage.JSON
        CARD_XML -> ResultLanguage.XML
        CARD_HTML_SOURCE -> ResultLanguage.HTML
        else -> ResultLanguage.TEXT
    }

    /** 当前是否停在某个源码编辑器卡片上（预览卡片不算）。 */
    private fun isEditorCard(): Boolean = cardField(currentCard) != null

    /**
     * 编辑器展示前的正文规范化。
     *
     * - `\r\n` / 孤立的 `\r` 统一成 `\n`：编辑器只认 `\n`，残留的 `\r` 在软换行下
     *   会被挤到续行，多出不可见的行；
     * - 去掉每行行尾空白：表格类文本用空格对齐列，行尾空格超出可视宽度时
     *   会被软换行折到下一行，表现为「不足一行的文本下方多出一个空行」。
     */
    private fun normalizeForEditor(text: String): String {
        if (text.isEmpty()) {
            return text
        }
        val unified = if ('\r' in text) text.replace("\r\n", "\n").replace('\r', '\n') else text
        return TRAILING_WHITESPACE.replace(unified, "")
    }

    // ===== HTML 预览 =====

    /** 结果语言：可解析 JSON 走 JSON，其次 HTML/XML，其余按纯文本展示。 */
    private fun resultLanguage(kind: String, body: String): ResultLanguage = when {
        isJsonKind(kind) && looksLikeJson(body) -> ResultLanguage.JSON
        looksLikeHtml(body) -> ResultLanguage.HTML
        looksLikeXml(body) -> ResultLanguage.XML
        else -> ResultLanguage.TEXT
    }

    /** HTML 结果识别：跳过前导注释后只看开头，避免对整段文本做无谓扫描。 */
    private fun looksLikeHtml(text: String): Boolean {
        var head = text.trimStart()
        while (head.startsWith("<!--")) {
            val end = head.indexOf("-->")
            if (end < 0) {
                return false
            }
            head = head.substring(end + 3).trimStart()
        }
        val sniff = head.take(HTML_SNIFF_CHARS).lowercase(Locale.ROOT)
        return sniff.startsWith("<!doctype html") || sniff.startsWith("<html")
    }

    /**
     * 切到 HTML 预览。
     *
     * JCEF 不可用或加载失败时退回系统浏览器：预览卡片不切换，
     * 源码视图保持不变。
     */
    private fun showHtmlPreview() {
        val html = htmlSource ?: return
        val browser = ensureHtmlBrowser()
        if (browser == null) {
            openInBrowser(html)
            toolbar.updateActionsAsync()
            return
        }
        val baseUrl = htmlBaseUrl?.takeIf { it.isNotBlank() } ?: "about:blank"
        if (!HtmlPreviewBridge.load(browser, html, baseUrl)) {
            openInBrowser(html)
            toolbar.updateActionsAsync()
            return
        }
        currentCard = CARD_HTML
        (cards.layout as CardLayout).show(cards, CARD_HTML)
        toolbar.updateActionsAsync()
    }

    /** 回到源码卡片；预览开关取消时使用。 */
    private fun showSource() {
        currentCard = sourceCard
        (cards.layout as CardLayout).show(cards, sourceCard)
        toolbar.updateActionsAsync()
    }

    /** 首次预览时才创建 JCEF；环境不支持时返回 null。 */
    private fun ensureHtmlBrowser(): Any? {
        htmlBrowser?.let { return it }
        val browser = HtmlPreviewBridge.create() ?: return null
        val component = HtmlPreviewBridge.component(browser) ?: return null
        htmlBrowser = browser
        htmlPanel.add(component, BorderLayout.CENTER)
        htmlPanel.revalidate()
        htmlPanel.repaint()
        return browser
    }

    /** JCEF 不可用时的兜底：写临时文件并用系统浏览器打开。 */
    private fun openInBrowser(html: String) {
        runCatching {
            val file = FileUtil.createTempFile("lucky-result", ".html", true)
            Files.write(file.toPath(), withBaseTag(html).toByteArray(StandardCharsets.UTF_8))
            BrowserUtil.browse(file)
        }
    }

    /** 系统浏览器打开的是临时文件：把请求地址写进 `<base>`，相对资源才能加载。 */
    private fun withBaseTag(html: String): String {
        val base = htmlBaseUrl?.takeIf { it.isNotBlank() } ?: return html
        if (html.contains("<base ", ignoreCase = true)) {
            return html
        }
        val head = html.indexOf("<head", ignoreCase = true)
        if (head < 0) {
            return html
        }
        val headEnd = html.indexOf('>', head)
        if (headEnd < 0) {
            return html
        }
        val href = base.replace("\"", "%22")
        return html.substring(0, headEnd + 1) + "\n<base href=\"$href\">" + html.substring(headEnd + 1)
    }

    /** 元信息显隐后重新布局，提示条与正文仍然贴紧。 */
    private fun refreshMeta() {
        headerPanel.revalidate()
        rootPanel.revalidate()
        rootPanel.repaint()
    }

    private fun updateElapsed(elapsedMs: Long) {
        elapsedBadge.isVisible = elapsedMs > 0
        elapsedBadge.text = if (elapsedMs > 0) "$elapsedMs ms" else ""
    }

    /** 失败时第三个胶囊展示错误标题；去掉与状态胶囊重复的 ERROR 前缀。 */
    private fun showErrorTitle(title: String) {
        errorTitleLabel.text = title.removePrefix("$ERROR_BADGE_TEXT ").ifBlank { title }
        errorTitleLabel.toolTipText = title
        errorTitleLabel.foreground = errorForeground()
        typeSegments = emptyList()
        typePill.removeAll()
        typePill.add(errorTitleLabel)
        typePill.revalidate()
        typePill.repaint()
    }

    /**
     * 重建返回类型行：每个类名一个可点击片段，分隔符保持普通文本。
     *
     * 外层容器类与泛型参数使用不同颜色，每个片段的 tooltip 与点击目标
     * 都是它自己的全路径，不再是整个返回类型。
     */
    private fun renderReturnType(type: String) {
        typeSegments = splitReturnType(type)
        typePill.removeAll()
        for (segment in typeSegments) {
            val qualifiedName = segment.qualifiedName
            val color = segment.color
            if (qualifiedName == null || color == null) {
                typePill.add(JBLabel(segment.text).apply {
                    font = pillFont
                    foreground = TYPE_PILL_PALETTE.foreground
                })
            } else {
                typePill.add(TypeNameLink(segment.text, qualifiedName, color))
            }
        }
        typePill.revalidate()
        typePill.repaint()
    }

    /**
     * 把完整类型拆成「类名片段 + 分隔符片段」。
     *
     * 第一个出现在深度 0 的类名视为外层容器类，其余类名是泛型参数；
     * 基本类型与 `extends`/`super` 等关键字不可点击。
     */
    private fun splitReturnType(type: String): List<TypeSegment> {
        val segments = ArrayList<TypeSegment>()
        var depth = 0
        var outerAssigned = false
        var cursor = 0
        for (match in TYPE_NAME_TOKEN.findAll(type)) {
            if (match.range.first > cursor) {
                val gap = type.substring(cursor, match.range.first)
                segments += TypeSegment(gap)
                gap.forEach { char ->
                    when (char) {
                        '<' -> depth++
                        '>' -> depth = (depth - 1).coerceAtLeast(0)
                    }
                }
            }
            val token = match.value
            val simpleName = token.substringAfterLast('.')
            when {
                token in TYPE_LITERALS -> segments += TypeSegment(token)
                depth == 0 && !outerAssigned -> {
                    // 容器类：PageResult<T> 里的 PageResult
                    segments += TypeSegment(simpleName, token, TYPE_LINK_COLOR)
                    outerAssigned = true
                }
                else -> {
                    // 泛型参数：PageResult<TdiProfileKeypoint> 里的 TdiProfileKeypoint
                    segments += TypeSegment(simpleName, token, TYPE_ARGUMENT_LINK_COLOR)
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < type.length) {
            segments += TypeSegment(type.substring(cursor))
        }
        return segments
    }

    /**
     * 点击某个类型片段：解析该类并跳转到源码。
     *
     * 类型解析与导航描述符都依赖索引/PSI，放到后台读操作中执行；
     * 索引未就绪时等智能模式恢复再跳，避免点击无反应。
     */
    private fun openTypeSource(qualifiedName: String) {
        if (project.isDisposed) {
            return
        }
        if (DumbService.isDumb(project)) {
            DumbService.getInstance(project).runWhenSmart { openTypeSource(qualifiedName) }
            return
        }
        ReadAction.nonBlocking<Navigatable?> {
            val psiClass = resolveTypeClass(qualifiedName) ?: return@nonBlocking null
            PsiNavigationSupport.getInstance().getDescriptor(psiClass.navigationElement)
        }.finishOnUiThread(ModalityState.nonModal()) { descriptor ->
            if (!project.isDisposed) {
                descriptor?.navigate(true)
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 把全路径类名解析为 PSI 类；无法解析时返回 null。 */
    private fun resolveTypeClass(qualifiedName: String): PsiClass? {
        val psiType = runCatching {
            JavaPsiFacade.getElementFactory(project).createTypeFromText(qualifiedName, null)
        }.getOrNull()
        return (psiType as? PsiClassType)?.resolve()
    }

    /**
     * 数据类型文字与配色：文案跟随正文语言，颜色取自平台文件类型图标主色，
     * 与结果编辑器的视觉一致。
     *
     * JSON / HTML / XML 由 kind 与正文开头识别；二进制只在 Base64 头部
     * 命中常见图片魔数时显示 IMAGE，否则回退到 kind 本身（如 BYTES）。
     */
    private fun kindVisual(kind: String, body: String, language: ResultLanguage): KindVisual = when {
        language == ResultLanguage.JSON -> KindVisual(JSON_BADGE_TEXT, JSON_KIND_COLOR)
        language == ResultLanguage.HTML -> KindVisual(HTML_BADGE_TEXT, HTML_KIND_COLOR)
        language == ResultLanguage.XML -> KindVisual(XML_BADGE_TEXT, XML_KIND_COLOR)
        looksLikeImage(kind, body) -> KindVisual(IMAGE_BADGE_TEXT, IMAGE_KIND_COLOR)
        kind.equals("text", ignoreCase = true) -> TEXT_KIND
        else -> KindVisual(kind.uppercase(Locale.ROOT), NEUTRAL_KIND_COLOR)
    }

    /**
     * XML 结果识别：XML 声明，或以标签开头且含闭合标签的正文。
     *
     * HTML 在调用前已经排除；要求出现 `</` 可避免 `<no rows>` 这类
     * 普通文本被当成标签语言。
     */
    private fun looksLikeXml(text: String): Boolean {
        val trimmed = text.trimStart()
        if (trimmed.startsWith("<?xml", ignoreCase = true)) {
            return true
        }
        return trimmed.startsWith("<") && trimmed.contains("</")
    }

    /** 二进制结果的 Base64 头部是否命中常见图片魔数。 */
    private fun looksLikeImage(kind: String, body: String): Boolean {
        if (!kind.equals("bytes", ignoreCase = true)) {
            return false
        }
        val base64 = body.substringAfter("\n\n", "").trimStart()
        return IMAGE_BASE64_PREFIXES.any { base64.startsWith(it) }
    }

    private fun errorForeground(): Color = runCatching {
        EditorColorsManager.getInstance().globalScheme
            .getAttributes(CodeInsightColors.ERRORS_ATTRIBUTES)?.foregroundColor
    }.getOrNull() ?: JBColor.RED

    /** 只把结构化结果交给 JSON 编辑器；普通文本保持原样。 */
    private fun isJsonKind(kind: String): Boolean {
        val normalized = kind.lowercase(Locale.ROOT)
        return normalized == "json" || normalized == "response"
    }

    /**
     * 结果是否按 JSON 展示。
     *
     * kind 已经限定为 JSON/response，正文以 `{` 或 `[` 开头即按 JSON 处理：
     * 严格解析会把带 `//` 注释或尾部截断的响应判成纯文本，连高亮、折叠和
     * 格式化一起丢掉；平台 JSON 解析器与格式化器对这两类输入本身就能容错。
     * 大文本建 PSI 与折叠区域会卡住 EDT，超过阈值仍按普通文本展示。
     */
    private fun looksLikeJson(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_STRUCTURED_CHARS) {
            return false
        }
        return trimmed[0] == '{' || trimmed[0] == '['
    }

    // ===== 折叠 =====

    /**
     * 重建编辑器折叠区。
     *
     * JSON 沿用平台 [JsonFoldingBuilder]（PSI 对象/数组占位符）；
     * XML/HTML 用平台 [XmlFoldingBuilder]（平台同样把它注册给 HTML 语言），
     * 折叠区全部基于 PSI 计算，占位符与 IDE 编辑器内一致。
     */
    private fun installFoldRegions(editor: Editor, language: ResultLanguage) {
        if (editor.isDisposed) {
            return
        }
        val document = editor.document
        if (document.textLength == 0) {
            if (language == ResultLanguage.JSON) {
                refreshComments(editor)
            }
            return
        }
        val ranges = foldRanges(document, language)
        val foldingModel = editor.foldingModel
        ApplicationManager.getApplication().runReadAction(
            Runnable {
                foldingModel.runBatchFoldingOperation {
                    for (region in foldingModel.allFoldRegions.toList()) {
                        foldingModel.removeFoldRegion(region)
                    }
                    for (range in ranges) {
                        foldingModel.addFoldRegion(range.start, range.end, range.placeholder)
                    }
                }
            }
        )
        // 折叠区域装好后「折叠/展开全部」才可用
        if (language == ResultLanguage.JSON) {
            refreshComments(editor)
        }
        toolbar.updateActionsAsync()
    }

    /** 按语言计算折叠区：全部交给平台 folding builder，且都基于 PSI。 */
    private fun foldRanges(document: Document, language: ResultLanguage): List<FoldRange> = when (language) {
        ResultLanguage.JSON -> jsonFoldRanges(document)
        ResultLanguage.XML, ResultLanguage.HTML ->
            if (document.textLength > MAX_STRUCTURED_CHARS) emptyList() else xmlFoldRanges(document)
        ResultLanguage.TEXT -> emptyList()
    }

    private fun jsonFoldRanges(document: Document): List<FoldRange> {
        val psiManager = PsiDocumentManager.getInstance(project)
        if (!psiManager.isCommitted(document)) {
            // 折叠范围必须和最新文本对齐，先提交 PSI
            psiManager.commitDocument(document)
        }
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = psiManager.getPsiFile(document)
                if (psiFile !is JsonFile) {
                    return@Computable emptyList()
                }
                jsonFoldingBuilder.buildFoldRegions(psiFile.node, document)
                    .mapNotNull { descriptor ->
                        val range = descriptor.range
                        if (range.isEmpty || range.endOffset > document.textLength) {
                            return@mapNotNull null
                        }
                        val placeholder = descriptor.placeholderText
                            ?: jsonFoldingBuilder.getPlaceholderText(descriptor.element)
                            ?: "..."
                        FoldRange(range.startOffset, range.endOffset, placeholder)
                    }
            }
        )
    }

    /** XML/HTML 折叠区：平台 [XmlFoldingBuilder] 基于 XmlTag 生成，HTML 的 XmlFile 同样适用。 */
    private fun xmlFoldRanges(document: Document): List<FoldRange> {
        val psiManager = PsiDocumentManager.getInstance(project)
        if (!psiManager.isCommitted(document)) {
            // 折叠范围必须和最新文本对齐，先提交 PSI
            psiManager.commitDocument(document)
        }
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = psiManager.getPsiFile(document)
                if (psiFile !is XmlFile) {
                    return@Computable emptyList()
                }
                xmlFoldingBuilder.buildFoldRegions(psiFile, document, false)
                    .mapNotNull { descriptor ->
                        val range = descriptor.range
                        if (range.isEmpty || range.endOffset > document.textLength) {
                            return@mapNotNull null
                        }
                        val placeholder = descriptor.placeholderText
                            ?: xmlFoldingBuilder.getPlaceholderText(descriptor.element)
                            ?: "..."
                        FoldRange(range.startOffset, range.endOffset, placeholder)
                    }
            }
        )
    }

    /** 按开关重建字段行尾注释；编辑器尚未创建时跳过。 */
    private fun refreshComments(editor: Editor? = jsonField.getEditor(false)) {
        if (editor == null) {
            return
        }
        // 表达式结果与返回类型字段不再对应：应用期间不画原字段注释
        val comments = if (appliedExpressions.isEmpty()) fieldComments else emptyMap()
        JsonFieldComments.refresh(editor, comments, showComments && currentCard == CARD_JSON)
    }

    /** 切换字段注释：立即重建 inlay，并刷新工具栏图标状态。 */
    private fun setShowComments(value: Boolean) {
        if (showComments == value) {
            return
        }
        showComments = value
        refreshComments()
        toolbar.updateActionsAsync()
    }

    private fun scheduleFoldRegions(editor: Editor?, language: ResultLanguage) {
        if (editor == null) {
            return
        }
        pendingFolding.set(editor to language)
        if (!foldingScheduled.compareAndSet(false, true)) {
            return
        }
        ApplicationManager.getApplication().invokeLater {
            foldingScheduled.set(false)
            val pending = pendingFolding.getAndSet(null) ?: return@invokeLater
            val pendingEditor = pending.first
            if (!pendingEditor.isDisposed) {
                installFoldRegions(pendingEditor, pending.second)
            }
        }
    }

    /** 当前源码卡片的编辑器；HTML 预览卡片没有编辑器。 */
    private fun currentEditor(): Editor? = cardField(currentCard)?.getEditor(false)

    private fun foldRegionCount(): Int = currentEditor()?.foldingModel?.allFoldRegions?.size ?: 0

    private fun setAllRegionsExpanded(expanded: Boolean) {
        val editor = currentEditor() ?: return
        ApplicationManager.getApplication().runReadAction(
            Runnable {
                editor.foldingModel.runBatchFoldingOperation {
                    for (region in editor.foldingModel.allFoldRegions) {
                        region.isExpanded = expanded
                    }
                }
            }
        )
        toolbar.updateActionsAsync()
    }

    // ===== 工具栏动作 =====

    private fun currentText(): String = when (currentCard) {
        // 预览卡片没有编辑器：复制/工具栏按原始 HTML 源码处理
        CARD_HTML -> htmlSource.orEmpty()
        else -> cardField(currentCard)?.text.orEmpty()
    }

    /** 只判断文档长度，避免 action 每次更新都复制整段正文。 */
    private fun hasText(): Boolean = when (currentCard) {
        CARD_HTML -> !htmlSource.isNullOrEmpty()
        else -> (cardField(currentCard)?.document?.textLength ?: 0) > 0
    }

    /** 当前卡片能否格式化：只限 JSON/XML/HTML 源码卡片，且正文不超过阈值。 */
    private fun formatAvailable(): Boolean {
        if (!isEditorCard() || languageOfCard(currentCard) == ResultLanguage.TEXT) {
            return false
        }
        val length = cardField(currentCard)?.document?.textLength ?: 0
        return length in 1..MAX_STRUCTURED_CHARS
    }

    /** 格式化动作的悬停说明：三种结构化正文都遵循 IDE 代码风格。 */
    private fun formatDescription(): String = when (languageOfCard(currentCard)) {
        ResultLanguage.JSON -> "Reformat the JSON result using the IDE code style"
        ResultLanguage.XML -> "Reformat the XML result using the IDE code style"
        ResultLanguage.HTML -> "Reformat the HTML result using the IDE code style"
        ResultLanguage.TEXT -> "Reformat the result"
    }

    /** 按当前卡片语言分派格式化；纯文本没有可重排的结构，直接忽略。 */
    private fun formatCurrent() {
        when (languageOfCard(currentCard)) {
            ResultLanguage.JSON -> formatWithPlatform(jsonPsiFile)
            ResultLanguage.XML -> formatWithPlatform(xmlPsiFile)
            ResultLanguage.HTML -> formatWithPlatform(htmlPsiFile)
            ResultLanguage.TEXT -> Unit
        }
    }

    /**
     * 结构化正文美化：JSON/XML/HTML 统一交给平台格式化器，与编辑器里的
     * Reformat Code 同一套实现；缩进、换行、注释排版都遵循 IDE 代码风格。
     * 平台对带注释与不完整 JSON 同样有效，格式化后重建折叠区。
     */
    private fun formatWithPlatform(psiFile: PsiFile) {
        val field = cardField(currentCard) ?: return
        val document = field.document
        if (document.textLength == 0 || document.textLength > MAX_STRUCTURED_CHARS) {
            return
        }
        val before = document.text
        val formatted = runCatching {
            ApplicationManager.getApplication().runWriteAction(
                Computable {
                    val psiManager = PsiDocumentManager.getInstance(project)
                    psiManager.commitDocument(document)
                    CodeStyleManager.getInstance(project).reformatText(psiFile, 0, document.textLength)
                    psiManager.commitDocument(document)
                    document.text
                }
            )
        }.getOrNull() ?: return
        if (formatted == before) {
            return
        }
        scheduleFoldRegions(field.getEditor(false), languageOfCard(currentCard))
    }

    private fun copyResult() {
        val text = currentText()
        if (text.isEmpty()) {
            return
        }
        CopyPasteManager.getInstance().setContents(StringSelection(text))
    }

    private fun setWrapLines(value: Boolean) {
        wrapLines = value
        for (field in listOf(jsonField, xmlField, htmlField, plainField)) {
            field.getEditor(false)?.settings?.isUseSoftWraps = value
        }
        toolbar.updateActionsAsync()
    }

    override fun dispose() {
        disposed = true
        htmlBrowser?.let { HtmlPreviewBridge.dispose(it) }
        htmlBrowser = null
        Disposer.dispose(disposable)
    }

    // ===== 测试钩子 =====

    internal fun ensureEditorForTest(): Editor? {
        val field = cardField(currentCard) ?: return null
        val editor = field.getEditor(true) ?: return null
        installFoldRegions(editor, languageOfCard(currentCard))
        return editor
    }

    internal fun foldRegionCountForTest(): Int = foldRegionCount()

    internal fun jsonModeForTest(): Boolean = currentCard == CARD_JSON

    /** 当前结果是否使用 XML 源码编辑器。 */
    internal fun xmlModeForTest(): Boolean = currentCard == CARD_XML

    /** 当前结果是否使用 HTML 源码编辑器（不是 JCEF 预览卡片）。 */
    internal fun htmlSourceModeForTest(): Boolean = currentCard == CARD_HTML_SOURCE

    /** 当前源码编辑器的文件类型；XML/HTML 结果应为对应平台文件类型。 */
    internal fun currentFileTypeForTest(): FileType? = cardField(currentCard)?.fileType

    /** 当前结果是否识别为 HTML：决定预览按钮是否可用。 */
    internal fun htmlPreviewAvailableForTest(): Boolean = htmlSource != null

    /** 当前正文是否处于 HTML 预览卡片。 */
    internal fun htmlPreviewShownForTest(): Boolean = currentCard == CARD_HTML

    internal fun lineNumbersShownForTest(): Boolean =
        cardField(currentCard)?.getEditor(true)?.settings?.isLineNumbersShown ?: false

    internal fun fontFamilyForTest(): String? =
        cardField(currentCard)?.getEditor(true)?.colorsScheme?.editorFontName

    internal fun textForTest(): String = currentText()

    /** 模拟点击结果工具栏的 Format；按当前卡片语言分派。 */
    internal fun formatForTest() = formatCurrent()

    /** 当前卡片是否可用格式化动作。 */
    internal fun formatAvailableForTest(): Boolean = formatAvailable()

    /** 字段注释开关的当前状态；默认关闭。 */
    internal fun commentsEnabledForTest(): Boolean = showComments

    /** 切换字段注释开关，验证行尾注释数量。 */
    internal fun setCommentsForTest(value: Boolean) = setShowComments(value)

    /** JSON 编辑器中的字段注释 inlay 数量。 */
    internal fun commentInlayCountForTest(): Int =
        jsonField.getEditor(true)?.let { JsonFieldComments.count(it) } ?: 0

    /** 结果 JSON 背后的虚拟 PSI 文件；用于验证悬停 key 的字段文档。 */
    internal fun jsonPsiFileForTest(): PsiFile = jsonPsiFile

    /** 正文工具条是否竖排在编辑器右侧。 */
    internal fun toolbarOnRightForTest(): Boolean =
        (bodyPanel.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === toolbar.component

    /** 正文工具条当前是否可见；随结果内容直接显示，不依赖鼠标悬停。 */
    internal fun toolbarVisibleForTest(): Boolean = toolbar.component.isVisible

    /** 返回类型行展示的拼接文本：应为去掉包名的简单类型，如 List<PageResult>。 */
    internal fun returnTypeLinkTextForTest(): String = typeSegments.joinToString("") { it.text }

    /** 每个可点击类名片段的悬停提示：应为该类自己的全路径。 */
    internal fun returnTypeSegmentTooltipsForTest(): List<String> =
        typeSegments.mapNotNull { it.qualifiedName }

    /** 每个可点击类名片段的前景色；外层容器类与泛型参数应不同。 */
    internal fun returnTypeSegmentColorsForTest(): List<Color> =
        typeSegments.mapNotNull { it.color }

    /** 每个可点击类名片段解析到的类限定名；用于验证点击跳转目标。 */
    internal fun resolvedReturnTypeSegmentsForTest(): List<String> =
        ApplicationManager.getApplication().runReadAction(
            Computable {
                typeSegments.mapNotNull { it.qualifiedName }
                    .mapNotNull { resolveTypeClass(it)?.qualifiedName }
            }
        )

    /** 元信息胶囊顺序：状态、执行时间、返回值类型。 */
    internal fun metaPillsInOrderForTest(): Boolean {
        val layout = metaPanel.layout as? BorderLayout ?: return false
        val row = layout.getLayoutComponent(BorderLayout.WEST) as? JPanel ?: return false
        val pills = row.components
        return pills.size == 3 &&
            pills[0] === statusBadge &&
            pills[1] === elapsedBadge &&
            pills[2] === typePill
    }

    /** 数据类型文字是否贴在元信息行最右侧，且不在胶囊行里。 */
    internal fun kindLabelOnRightForTest(): Boolean {
        val layout = metaPanel.layout as? BorderLayout ?: return false
        val area = layout.getLayoutComponent(BorderLayout.EAST) as? JPanel ?: return false
        return area.components.lastOrNull() === kindLabel
    }

    /** 当前结果是否提供 SpEL 表达式入口（只有 JSON 结果）。 */
    internal fun expressionToggleVisibleForTest(): Boolean = expressionToggle.isVisible

    /** 表达式图标是否位于数据类型文字左侧、同处元信息行最右侧。 */
    internal fun expressionToggleBesideKindForTest(): Boolean {
        val layout = metaPanel.layout as? BorderLayout ?: return false
        val area = layout.getLayoutComponent(BorderLayout.EAST) as? JPanel ?: return false
        return area.components.size == 2 &&
            area.components[0] === expressionToggle &&
            area.components[1] === kindLabel
    }

    internal fun expressionBarVisibleForTest(): Boolean = expressionBar.isVisible

    internal fun toggleExpressionBarForTest() = setExpressionBarVisible(!expressionBar.isVisible)

    internal fun appliedExpressionsForTest(): List<String> =
        appliedExpressions.map { it.expression }

    internal fun expressionInputForTest(): String = expressionBar.inputTextForTest()

    internal fun expressionSyntaxErrorForTest(): String? = expressionBar.syntaxErrorForTest()

    internal fun setExpressionInputForTest(text: String) = expressionBar.setInputForTest(text)

    internal fun submitExpressionForTest() = expressionBar.submitForTest()

    internal fun removeLastExpressionForTest() = removeLastExpression()

    internal fun expressionPillCountForTest(): Int = expressionBar.pillCountForTest()

    /** 点击 `+N` 时展示的被折叠表达式；只读列表。 */
    internal fun hiddenExpressionPillsForTest(): List<String> = expressionBar.hiddenPillsForTest()

    /** 双击第 [index] 个胶囊；只有最后一个挂了编辑监听。 */
    internal fun doubleClickExpressionPillForTest(index: Int) =
        expressionBar.doubleClickPillForTest(index)

    /** 当前表达式输入框的内部编辑器；编辑器可能因 setBusy/setText 被重建。 */
    internal fun expressionEditorForTest(): Editor? = expressionBar.currentEditorForTest()

    internal fun ensureExpressionEditorForTest(): Editor? = expressionBar.ensureEditorForTest()

    /** 当前高亮器挂载的编辑器；应与 [expressionEditorForTest] 是同一个实例。 */
    internal fun expressionHighlighterEditorForTest(): Editor? =
        expressionBar.highlighterEditorForTest()

    internal fun expressionHighlightCountForTest(): Int = expressionBar.highlightCountForTest()

    /** 胶囊与输入框是否同处一个输入框外框。 */
    internal fun expressionPillsInsideInputForTest(): Boolean {
        val pillsParent = expressionBar.pillsParentForTest()
        return pillsParent != null && pillsParent === expressionBar.inputParentForTest()
    }

    /** 输入框内残留的执行按钮数量；回车提交后应为 0。 */
    internal fun expressionExecuteButtonCountForTest(): Int =
        expressionBar.executeButtonCountForTest()

    /** 当前数据类型文字；用于验证 JSON/TXT/HTML/XML/图片的映射。 */
    internal fun kindTextForTest(): String = kindLabel.text

    /** 当前数据类型文字颜色；应与平台文件类型图标主色一致。 */
    internal fun kindColorForTest(): Color = kindLabel.foreground

    /** 三个胶囊的数据文本；胶囊里不带 Return type / Elapsed 之类的说明。 */
    internal fun metaPillTextsForTest(): List<String> = listOf(
        statusBadge.text,
        elapsedBadge.text,
        typePill.components.filterIsInstance<JBLabel>().joinToString("") { it.text }
    )

    /** 三个胶囊的字体；类型胶囊应与状态/耗时胶囊完全一致。 */
    internal fun metaPillFontsForTest(): List<Font> = listOf(
        statusBadge.font,
        elapsedBadge.font,
        typePill.components.firstOrNull()?.font ?: metaFont
    )

    /** 状态胶囊文本。 */
    internal fun statusPillTextForTest(): String = statusBadge.text

    /** 状态胶囊前景色：成功为绿、失败为红。 */
    internal fun statusPillForegroundForTest(): Color = statusBadge.foreground

    /** 耗时文本；无耗时时为空串。 */
    internal fun elapsedTextForTest(): String = elapsedBadge.text

    /** 耗时前景色；应为暖色强调色，不再用灰色。 */
    internal fun elapsedForegroundForTest(): Color = elapsedBadge.foreground

    /** 类型胶囊背景色；应为彩色底而不是中性灰。 */
    internal fun typePillBackgroundForTest(): Color = TYPE_PILL_PALETTE.background

    /** 返回类型的一个片段；qualifiedName 为空表示不可点击的分隔符或字面量。 */
    private data class TypeSegment(
        val text: String,
        val qualifiedName: String? = null,
        val color: Color? = null
    )

    /**
     * 类型名片段：表现得像超链接。
     *
     * 悬停时提示的是它自己的全路径，并画下划线；左键点击跳到该类源码。
     * 不用平台 HyperlinkLabel：它不支持同一行内多个链接使用不同颜色。
     */
    private inner class TypeNameLink(
        val plainText: String,
        private val qualifiedName: String,
        linkColor: Color
    ) : JBLabel(plainText) {
        private var hovered = false

        init {
            font = pillFont
            foreground = linkColor
            toolTipText = qualifiedName
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent) {
                    hovered = true
                    repaint()
                }

                override fun mouseExited(e: MouseEvent) {
                    hovered = false
                    repaint()
                }

                override fun mouseClicked(e: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(e)) {
                        openTypeSource(qualifiedName)
                    }
                }
            })
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (!hovered) {
                return
            }
            val g2 = g.create() as Graphics2D
            try {
                g2.color = foreground
                val y = insets.top + getFontMetrics(font).ascent + JBUI.scale(1)
                g2.drawLine(insets.left, y, width - insets.right - 1, y)
            } finally {
                g2.dispose()
            }
        }
    }

    /** 表达式入口图标：选中时用胶囊同款底色标出当前展开状态。 */
    private class ExpressionToggleLabel : JBLabel(AllIcons.Nodes.Function) {
        private var selected = false

        init {
            isOpaque = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            border = JBUI.Borders.empty(1, 3)
        }

        fun setSelected(value: Boolean) {
            if (selected == value) {
                return
            }
            selected = value
            repaint()
        }

        override fun paintComponent(g: Graphics) {
            if (selected) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    g2.color = EXPRESSION_TOGGLE_BACKGROUND
                    val arc = height
                    g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
                } finally {
                    g2.dispose()
                }
            }
            super.paintComponent(g)
        }
    }

    private class EllipsisLabel : JBLabel() {
        init {
            isOpaque = false
        }

        /** 长 Return type 不参与最小宽度计算，避免把面板撑宽。 */
        override fun getMinimumSize(): Dimension = Dimension(0, preferredSize.height)
    }

    /** 胶囊标签：圆角底色 + 传入字体的文字，只显示数据本身。 */
    private class PillBadge(font: Font) : JBLabel() {
        private var pillBackground: Color = NEUTRAL_PALETTE.background

        init {
            isOpaque = false
            this.font = font
            border = JBUI.Borders.empty(2, 8, 2, 8)
        }

        fun style(background: Color, foreground: Color) {
            pillBackground = background
            this.foreground = foreground
            repaint()
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = pillBackground
                val arc = height
                g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            } finally {
                g2.dispose()
            }
            super.paintComponent(g)
        }
    }

    /**
     * 圆角胶囊容器：整段一个胶囊背景，内部仍可保留多色片段。
     *
     * 返回值类型要在胶囊里继续区分容器类与泛型参数，因此不能直接用 [PillBadge]。
     */
    private class PillPanel(private val pillBackground: Color) :
        JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)) {

        init {
            isOpaque = false
            border = JBUI.Borders.empty(2, 8, 2, 8)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = pillBackground
                val arc = height
                g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            } finally {
                g2.dispose()
            }
            super.paintComponent(g)
        }
    }

    private data class BadgePalette(val background: Color, val foreground: Color)

    /** 结果正文语言：决定源码编辑器与折叠策略。 */
    private enum class ResultLanguage { JSON, XML, HTML, TEXT }

    /** 一条折叠区：起止偏移与折叠后的占位文本。 */
    private data class FoldRange(val start: Int, val end: Int, val placeholder: String)

    /** 数据类型文字与配色。 */
    private data class KindVisual(val text: String, val color: Color)

    /**
     * JCEF 桥：只在真正预览时才加载 JCEF 类。
     *
     * JCEF 在 2024.1 属于平台核心，2025.x 起拆成可选插件
     * `com.intellij.modules.jcef`。把类引用集中在这里，插件缺失时
     * 只在调用时抛错并被 [runCatching] 吞掉，不会拖垮结果面板的类加载。
     */
    private object HtmlPreviewBridge {
        fun create(): Any? = runCatching {
            if (JBCefApp.isSupported()) JBCefBrowser() else null
        }.getOrNull()

        fun component(browser: Any): JComponent? = (browser as? JBCefBrowser)?.component

        fun load(browser: Any, html: String, baseUrl: String): Boolean = runCatching {
            (browser as JBCefBrowser).loadHTML(html, baseUrl)
        }.isSuccess

        fun dispose(browser: Any) {
            runCatching { (browser as? JBCefBrowser)?.dispose() }
        }
    }

    private companion object {
        private const val CARD_JSON = "json"
        private const val CARD_XML = "xml"
        private const val CARD_HTML_SOURCE = "html-source"
        private const val CARD_PLAIN = "plain"
        private const val CARD_HTML = "html"
        private const val JSON_FILE_NAME = "lucky-result.json"
        private const val XML_FILE_NAME = "lucky-result.xml"
        private const val HTML_FILE_NAME = "lucky-result.html"
        private const val ERROR_BADGE_TEXT = "ERROR"
        private const val SUCCESS_BADGE_TEXT = "SUCCESS"
        private const val JSON_BADGE_TEXT = "JSON"
        private const val TXT_BADGE_TEXT = "TXT"
        private const val HTML_BADGE_TEXT = "HTML"
        private const val XML_BADGE_TEXT = "XML"
        private const val IMAGE_BADGE_TEXT = "IMAGE"

        /** 数据类型文字配色：与平台文件类型图标的主色一致（浅色/深色主题）。 */
        private val JSON_KIND_COLOR = JBColor(Color(0x834DF0), Color(0xB589EC))
        private val HTML_KIND_COLOR = JBColor(Color(0x369650), Color(0x57965C))
        private val XML_KIND_COLOR = JBColor(Color(0xE66D17), Color(0xC77D55))
        private val IMAGE_KIND_COLOR = JBColor(Color(0x3574F0), Color(0x548AF7))
        private val TEXT_KIND_COLOR = JBColor(Color(0x6C707E), Color(0xCED0D6))
        private val NEUTRAL_KIND_COLOR = TEXT_KIND_COLOR
        private val TEXT_KIND = KindVisual(TXT_BADGE_TEXT, TEXT_KIND_COLOR)

        /** 类型里的类名 token：同时支持带包名的全路径与简单类名。 */
        private val TYPE_NAME_TOKEN = Regex("""[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*""")

        /** 不能点击的类型字面量：基本类型与通配符关键字。 */
        private val TYPE_LITERALS = setOf(
            "boolean", "byte", "char", "short", "int", "long", "float", "double", "void",
            "extends", "super", "var"
        )

        /** 外层容器类链接色：与 JSON 徽章同一组蓝色。 */
        private val TYPE_LINK_COLOR = JBColor(Color(0x0B5CAD), Color(0x8AB4F8))

        /** 泛型参数链接色：紫色，和容器类明确区分。 */
        private val TYPE_ARGUMENT_LINK_COLOR = JBColor(Color(0x7B3FBF), Color(0xC9A0FF))

        /** 表达式入口选中底色：与表达式胶囊同色。 */
        private val EXPRESSION_TOGGLE_BACKGROUND = JBColor(Color(0xEAF1FE), Color(0x2B3A4F))

        /** 类型胶囊配色：淡紫底 + 深紫字，与蓝色容器类、紫色参数呼应。 */
        private val TYPE_PILL_PALETTE = BadgePalette(
            JBColor(Color(0xF3ECFF), Color(0x2E2440)),
            JBColor(Color(0x6A35B8), Color(0xC9A0FF))
        )

        /** 耗时胶囊配色：琥珀色，与绿色状态、蓝色数据类型区分开。 */
        private val TIMING_PALETTE = BadgePalette(
            JBColor(Color(0xFFF1E0), Color(0x3A2A18)),
            JBColor(Color(0xB25E00), Color(0xFFB74D))
        )

        /** 超过该字符数的结构化结果不建 PSI、不折叠、不格式化，避免 EDT 卡顿。 */
        private const val MAX_STRUCTURED_CHARS = 1_000_000

        /** 每行行尾的空白（不含换行）：软换行会把它们折成一条空续行。 */
        private val TRAILING_WHITESPACE = Regex("(?m)[ \\t]+$")

        /** Base64 头部魔数：PNG / JPEG / GIF / WEBP。 */
        private val IMAGE_BASE64_PREFIXES = listOf(
            "iVBORw0KGgo",
            "/9j/",
            "R0lGOD",
            "UklGR"
        )

        /** HTML 嗅探只看开头这么多字符，足够覆盖 doctype 与首个标签。 */
        private const val HTML_SNIFF_CHARS = 256

        /** 正文被 launcher 截断时数据类型文字的悬停提示。 */
        private const val TRUNCATED_HINT = "响应体过大，仅展示开头部分，HTML 预览可能不完整"

        private val SUCCESS_PALETTE = BadgePalette(
            JBColor(Color(0xE6F4EA), Color(0x1E3A24)),
            JBColor(Color(0x1E8E3E), Color(0x81C995))
        )
        private val ERROR_PALETTE = BadgePalette(
            JBColor(Color(0xFFE9E6), Color(0x4A2020)),
            JBColor(Color(0xC0392B), Color(0xF28B82))
        )
        private val NEUTRAL_PALETTE = BadgePalette(
            JBColor(Color(0xEDEDED), Color(0x3A3D41)),
            UIUtil.getLabelForeground()
        )
    }
}
