package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.ide.highlighter.JavaFileType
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
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.event.EditorMouseAdapter
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionAdapter
import com.intellij.openapi.editor.markup.EffectType
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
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
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.labels.LinkLabel
import com.intellij.ui.components.labels.LinkListener
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.network.CefRequest
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.lang.folding.FoldingBuilder
import com.intellij.util.ui.AsyncProcessIcon
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.DebugElapsedFormat
import com.luckyframework.idea.debug.DebugRenderLimits
import com.luckyframework.idea.debug.entity.EntityGenerateIcon
import com.luckyframework.idea.debug.entity.EntityGenerationService
import com.luckyframework.idea.debug.expr.ResultExpressionEvaluator
import com.luckyframework.idea.debug.expr.ResultExpressionOutcome
import com.luckyframework.idea.debug.expr.ResultExpressionRegistry
import com.luckyframework.idea.debug.expr.ResultJsonModel
import com.luckyframework.idea.debug.expr.SpringResultExpressionEvaluator
import com.luckyframework.idea.debug.invoke.DebugBinaryResult
import com.luckyframework.idea.debug.invoke.DebugBundleItem
import com.luckyframework.idea.debug.invoke.DebugFileResult
import com.luckyframework.idea.debug.invoke.DebugJsonDocumentation
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugResultBundle
import com.luckyframework.idea.debug.invoke.DebugTarget
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanel
import org.intellij.plugins.markdown.ui.preview.MarkdownHtmlPanelProvider
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.InputEvent
import java.awt.event.ItemEvent
import java.awt.event.MouseAdapter
import java.awt.Desktop
import java.awt.event.MouseEvent
import java.awt.font.GlyphVector
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.Popup
import javax.swing.PopupFactory
import javax.swing.Scrollable
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.roundToInt

private val LOG = Logger.getInstance(DebugResultView::class.java)

/**
 * Bundle 未加载条目的按需加载器。
 *
 * 由调试面板按当前结果会话（resultId）与模块组装；成功返回条目原始字节，
 * 失败抛出带可读信息的异常，由视图在条目预览中展示。
 */
fun interface DebugBundleItemLoader {
    fun load(index: Int): ByteArray
}

/**
 * 指针是否仍停留在 Bundle 条目弹出列表或触发它的下拉框内。
 *
 * 弹出列表点击条目不关闭；只有指针离开这两个区域后才自动收起。
 */
internal fun bundlePopupPointerInside(
    pointer: Point?,
    popupBounds: Rectangle?,
    comboBounds: Rectangle?
): Boolean {
    if (pointer == null || popupBounds == null) {
        return true
    }
    return popupBounds.contains(pointer) || comboBounds?.contains(pointer) == true
}

/**
 * 计算 Bundle 条目弹出列表可见行数：条目数、行数上限与屏幕可用高度三者取小。
 *
 * 列表高于屏幕时会被系统截断或超出可见区域，因此默认上限之外
 * 还要按屏幕可用高度收敛。
 */
internal fun bundlePopupVisibleRows(
    itemCount: Int,
    maxRows: Int,
    rowHeight: Int,
    availableHeight: Int?
): Int {
    if (itemCount <= 0 || maxRows <= 0) {
        return 0
    }
    val row = rowHeight.coerceAtLeast(1)
    val byScreen = if (availableHeight != null && availableHeight > 0) {
        (availableHeight / row).coerceAtLeast(1)
    } else {
        Int.MAX_VALUE
    }
    return itemCount.coerceAtMost(maxRows).coerceAtMost(byScreen)
}

/**
 * Result 页加载卡片上「取消/停止」按钮的模式。
 *
 * 方法调用与容器启动都展示加载动画，但可执行的操作语义不同：
 * 调用只停止等待（Cancel），容器启动要终止正在拉起的进程（Stop）。
 */
internal enum class LoadingCancel {
    /** 不显示按钮。 */
    NONE,

    /** 取消正在等待的方法调用。 */
    CANCEL_INVOKE,

    /** 停止正在进行的容器启动/重启。 */
    STOP_CONTAINER
}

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
    },
    /** 当前调试页对应的接口目标；由导航面板提供，用于生成实体类时定位接口与替换返回值。 */
    private val targetProvider: () -> DebugTarget? = { null },
    /** 加载卡片里取消按钮的动作；由导航面板取消正在等待的调用。 */
    private val onCancelInvoke: () -> Unit = {},
    /** 加载卡片里“停止”按钮的动作；由导航面板终止正在进行的容器启动/重启。 */
    private val onStopContainer: () -> Unit = {}
) : Disposable {

    private val disposable = Disposer.newDisposable("lucky.debug.result")

    /**
     * 各结果格式背后的虚拟 PSI 文件。
     *
     * 折叠区域与字段文档都要基于 PSI 构建；纯 document 没有 PsiFile，
     * 编辑器只会高亮、不会出现折叠箭头。虚拟文件创建涉及语言替换与 VFS 查询，
     * 不能在 EDT 构造期同步执行：编辑器先挂普通文档展示正文，结果展示时再按需
     * 在后台准备 PSI，就绪后热切换文档并重建折叠/注释（见 [ensureResultPsiReady]）。
     * 测试环境保留同步准备，让折叠/文档断言可立即使用。
     */
    @Volatile
    private var jsonPsiFile: PsiFile? = null
    @Volatile
    private var xmlPsiFile: PsiFile? = null
    @Volatile
    private var htmlPsiFile: PsiFile? = null
    @Volatile
    private var yamlPsiFile: PsiFile? = null
    @Volatile
    private var propertiesPsiFile: PsiFile? = null
    @Volatile
    private var javaPsiFile: PsiFile? = null
    @Volatile
    private var sqlPsiFile: PsiFile? = null
    @Volatile
    private var markdownPsiFile: PsiFile? = null

    private val jsonFoldingBuilder = JsonFoldingBuilder()

    /** XML/HTML 共用平台 [XmlFoldingBuilder]：平台也把它注册给 HTML 语言。 */
    private val xmlFoldingBuilder = XmlFoldingBuilder()

    /**
     * Java/YAML/SQL 折叠 builder 通过反射加载。
     *
     * Java 插件必有；YAML 插件可被禁用，SQL 依赖 Ultimate 数据库插件。
     * 主类直接引用它们的实现会在插件缺失时类加载失败。
     */
    private val javaFoldingBuilder = reflectiveFoldingBuilder(
        "com.intellij.codeInsight.folding.impl.JavaFoldingBuilder"
    )
    private val yamlFoldingBuilder = reflectiveFoldingBuilder(
        "org.jetbrains.yaml.folding.YAMLFoldingBuilder"
    )
    private val sqlFoldingBuilder = reflectiveFoldingBuilder(
        "com.intellij.sql.editor.SqlFoldingBuilder",
        "com.intellij.sql.folding.SqlFoldingBuilder",
        "com.intellij.database.sql.SqlFoldingBuilder"
    )

    /** Markdown 折叠来自可选的 Markdown 插件；插件缺失时为 null，正文仍有高亮。 */
    private val markdownFoldingBuilder = reflectiveFoldingBuilder(
        "org.intellij.plugins.markdown.folding.MarkdownFoldingBuilder",
        "org.intellij.plugins.markdown.lang.MarkdownFoldingBuilder"
    )

    /**
     * XML/HTML 编辑器文件类型。
     *
     * 按扩展名在运行时取而不是直接引用 `XmlFileType`/`HtmlFileType`：
     * 2024.1 中它们在平台 `app.jar`，2026.3 起移到 xml-plugin，
     * 直接引用会让插件在缺少 XML 支持的平台上类加载失败。
     */
    private val xmlFileType: FileType = FileTypeManager.getInstance().getFileTypeByExtension("xml")
    private val htmlFileType: FileType = FileTypeManager.getInstance().getFileTypeByExtension("html")

    /**
     * YAML/Properties/SQL 的文件类型在运行时按扩展名获取。
     *
     * YAML 依赖可能被禁用的 YAML 插件，SQL 依赖 Ultimate 的数据库插件；
     * 插件缺失时平台返回纯文本类型，编辑器退化为普通文本，但仍可复制/单行。
     */
    private val yamlFileType: FileType = resultFileType("yaml")
    private val propertiesFileType: FileType = resultFileType("properties")
    private val sqlFileType: FileType = resultFileType("sql")

    /** Markdown 文件类型：未安装 Markdown 插件时退化为纯文本，正文仍可读。 */
    private val markdownFileType: FileType = resultFileType("md")

    /** 插件缺失时扩展名可能映射到 UnknownFileType；退回纯文本保证编辑器可用。 */
    private fun resultFileType(extension: String): FileType {
        val type = FileTypeManager.getInstance().getFileTypeByExtension(extension)
        return if (type.name.equals("UNKNOWN", ignoreCase = true)) {
            PlainTextFileType.INSTANCE
        } else {
            type
        }
    }

    /** 正在后台或已排队准备 PSI 的语言集合，避免重复提交。 */
    private val preparingResultPsi: MutableSet<ResultLanguage> =
        Collections.synchronizedSet(HashSet())

    /** 编辑器先用普通文档承接正文，PSI 就绪后再热切换。 */
    private fun emptyResultDocument(): Document = EditorFactory.getInstance().createDocument("")

    /** 各语言虚拟 PSI 的文件名与文件类型；TEXT 没有虚拟文件。 */
    private fun resultPsiSpec(language: ResultLanguage): Pair<String, FileType>? = when (language) {
        ResultLanguage.JSON -> JSON_FILE_NAME to JsonFileType.INSTANCE
        ResultLanguage.XML -> XML_FILE_NAME to xmlFileType
        ResultLanguage.HTML -> HTML_FILE_NAME to htmlFileType
        ResultLanguage.YAML -> YAML_FILE_NAME to yamlFileType
        ResultLanguage.PROPERTIES -> PROPERTIES_FILE_NAME to propertiesFileType
        ResultLanguage.JAVA -> JAVA_FILE_NAME to JavaFileType.INSTANCE
        ResultLanguage.SQL -> SQL_FILE_NAME to sqlFileType
        ResultLanguage.MARKDOWN -> MARKDOWN_FILE_NAME to markdownFileType
        ResultLanguage.TEXT -> null
    }

    /**
     * 按需准备结果虚拟 PSI，就绪后热切换到对应编辑器。
     *
     * 创建虚拟 PSI 会触发语言替换（如 HTML 的 Web 框架上下文扫描）与 VFS 查询，
     * 属于慢操作，只能放到后台读操作里执行；完成后在 EDT 上把编辑器从普通文档
     * 换成 PSI 文档，正文随之迁移，折叠、注释与格式化重新生效。
     * 测试环境没有 UI 冻结风险，保留同步创建，让折叠/格式化断言可立即使用。
     */
    private fun ensureResultPsiReady(language: ResultLanguage) {
        if (language == ResultLanguage.TEXT || psiFileOf(language) != null) {
            return
        }
        if (!preparingResultPsi.add(language)) {
            return
        }
        // 在 EDT 上取当前正文快照：同步测试直接以该正文建 PSI；后台准备期间正文
        // 若被更新，热切换时再补一次迁移
        val textSnapshot = fieldOf(language)?.document?.text.orEmpty()
        if (ApplicationManager.getApplication().isUnitTestMode) {
            val prepared = runCatching { createResultPsi(language, textSnapshot) }.getOrNull()
            preparingResultPsi.remove(language)
            if (prepared != null) {
                storeResultPsi(language, prepared.first)
                applyResultPsi(language, prepared)
            }
            return
        }
        AppExecutorUtil.getAppExecutorService().execute {
            if (disposed || project.isDisposed) {
                preparingResultPsi.remove(language)
                return@execute
            }
            val prepared = runCatching { createResultPsi(language, textSnapshot) }.getOrNull()
            if (prepared == null) {
                // 创建失败（如项目已关闭）：释放标记，后续展示结果时再试
                preparingResultPsi.remove(language)
                return@execute
            }
            ApplicationManager.getApplication().invokeLater {
                preparingResultPsi.remove(language)
                if (disposed || project.isDisposed || psiFileOf(language) != null) {
                    return@invokeLater
                }
                storeResultPsi(language, prepared.first)
                applyResultPsi(language, prepared)
            }
        }
    }

    /** 读操作里创建虚拟 PSI 与它的文档；调用方负责决定放在哪个线程。 */
    private fun createResultPsi(language: ResultLanguage, text: String): Pair<PsiFile, Document>? {
        val (name, fileType) = resultPsiSpec(language) ?: return null
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = PsiFileFactory.getInstance(project).createFileFromText(
                    name,
                    fileType,
                    text,
                    System.currentTimeMillis(),
                    // 3 参重载关闭事件系统：2026.3 起这类 PSI 的 virtualFile 为 null，
                    // 第三方补全（如 swagger）会 NPE，文档也无法被 PsiDocumentManager 提交
                    true
                )
                psiFile.viewProvider.document?.let { psiFile to it }
            }
        )
    }

    /** 保存虚拟 PSI 并挂上 JSON 字段文档；挂载点始终读取最新字段结构。 */
    private fun storeResultPsi(language: ResultLanguage, psiFile: PsiFile) {
        when (language) {
            ResultLanguage.JSON -> {
                jsonPsiFile = psiFile
                DebugJsonDocumentation.attachFields(psiFile, jsonFieldsRoot)
            }
            ResultLanguage.XML -> xmlPsiFile = psiFile
            ResultLanguage.HTML -> htmlPsiFile = psiFile
            ResultLanguage.YAML -> yamlPsiFile = psiFile
            ResultLanguage.PROPERTIES -> propertiesPsiFile = psiFile
            ResultLanguage.JAVA -> javaPsiFile = psiFile
            ResultLanguage.SQL -> sqlPsiFile = psiFile
            ResultLanguage.MARKDOWN -> markdownPsiFile = psiFile
            ResultLanguage.TEXT -> Unit
        }
    }

    /** 编辑器从普通文档热切换到 PSI 文档，迁移当前正文并恢复折叠/注释。 */
    private fun applyResultPsi(language: ResultLanguage, prepared: Pair<PsiFile, Document>) {
        if (disposed) {
            return
        }
        val field = fieldOf(language) ?: return
        val fileType = resultPsiSpec(language)?.second ?: return
        // 切换前的最新正文迁移到 PSI 文档，避免后台准备期间写入/格式化的内容丢失
        val text = field.document.text
        field.setNewDocumentAndFileType(fileType, prepared.second)
        if (prepared.second.text != text) {
            field.setText(text)
        }
        if (languageOfCard(currentCard) == language) {
            scheduleFoldRegions(field.getEditor(false), language)
            refreshComments()
        }
        toolbar.updateActionsAsync()
    }

    /** 折叠重建是否已排队；连续请求只保留最后一个待处理项。 */
    private val foldingScheduled = AtomicBoolean(false)

    /** 待处理的折叠重建：编辑器与语言成对保存，避免新旧结果串用。 */
    private val pendingFolding = AtomicReference<Pair<Editor, ResultLanguage>?>(null)

    /** 正文软换行开关；与 Logs 一致，默认单行显示，长行横向滚动。 */
    private var wrapLines = false

    /**
     * 单行显示开关：开启后把正文里的换行压成空格，整段结果成为一行。
     *
     * 只影响展示，原始正文仍保存在 [lastShownBody] 里，关掉开关即可恢复换行。
     */
    private var singleLine = false

    /** 最近一次展示的原始正文；切换单行显示时据此重绘，避免换行丢失。 */
    private var lastShownBody: String? = null

    /** 字段注释开关；默认关闭，开启后在 JSON 字段行尾显示 Javadoc 说明。 */
    private var showComments = false

    /** 当前结果的字段路径 → 单行说明；没有文档的字段不进入结果。 */
    private var fieldComments: Map<String, String> = emptyMap()

    /** 当前展示的正文卡片，决定工具栏动作是否可用。 */
    private var currentCard = CARD_PLAIN

    /**
     * 当前结果是否超过展示阈值。
     *
     * 超过时正文落到纯文本编辑器，跳过 PSI、折叠、高亮与注释，
     * 但逻辑语言（[displayLanguage]）与工具栏能力保持不变。
     */
    private var rawDisplay = false

    /**
     * 用户主动点击 Format Result 后置为 true：同一结果不再受展示阈值限制，
     * 完整构建 PSI、折叠与语法高亮；新结果会重置。
     */
    private var fullRenderOverride = false

    /** 当前结果的逻辑语言：类型标签、格式化、表格与 SpEL 等能力都以它为准。 */
    private var displayLanguage: ResultLanguage = ResultLanguage.TEXT

    /** 当前展示的正文是否由数据格式转换生成（JSON ↔ YAML ↔ XML）。 */
    private var displayConverted = false

    /** 手动选择的目标格式无法从当前正文转换：源不是结构化数据或解析失败。 */
    private var conversionUnavailable = false

    /**
     * 表格展示偏好：用户在 JSON 结果里选过表格后，后续正文替换
     * （SpEL 求值/回退、重复执行的新结果）只要仍是 JSON 就继续用表格展示。
     *
     * 手动关闭表格开关时清除；非 JSON 结果只临时回退源码视图，偏好保留。
     */
    private var tableMode = false

    private val jsonField = object : DebugEditorTextField(
        emptyResultDocument(),
        project,
        JsonFileType.INSTANCE
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            // onEditorAdded 可能由 Hierarchy/Component 事件触发（非用户活动事件），
            // 折叠与注释都会提交文档；写安全时同步执行，否则排到写安全事件
            runInWriteSafeContext {
                if (editor.isDisposed) return@runInWriteSafeContext
                // 编辑器首次创建时文档可能已有内容（结果先于显示写入）
                installFoldRegions(editor, ResultLanguage.JSON)
                // 从 YAML/XML/Properties/表格切回 JSON 时编辑器往往在这一拍才创建；
                // 注释开关已开启时在这里补画行尾注释，否则 refreshComments 会因编辑器为空而跳过
                refreshComments(editor)
            }
        }
    }.apply { configureEditor() }

    private val xmlField = object : DebugEditorTextField(
        emptyResultDocument(),
        project,
        xmlFileType
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            runInWriteSafeContext {
                if (editor.isDisposed) return@runInWriteSafeContext
                installFoldRegions(editor, ResultLanguage.XML)
                // 编辑器首次创建时补画 XML 行尾注释
                refreshComments(editor)
            }
        }
    }.apply { configureEditor() }

    /**
     * HTML 源码编辑器：先挂普通文档，语法高亮按文件类型构建、不依赖 PSI。
     *
     * HTML 的虚拟 PSI 在结果展示时按需后台准备，就绪时编辑器热切换到 PSI 文档，
     * 折叠与格式化随之可用。
     */
    private val htmlField = object : DebugEditorTextField(
        emptyResultDocument(),
        project,
        htmlFileType
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            runInWriteSafeContext {
                if (editor.isDisposed) return@runInWriteSafeContext
                installFoldRegions(editor, ResultLanguage.HTML)
            }
        }
    }.apply { configureEditor() }

    private val yamlField = object : DebugEditorTextField(
        emptyResultDocument(),
        project,
        yamlFileType
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            runInWriteSafeContext {
                if (editor.isDisposed) return@runInWriteSafeContext
                installFoldRegions(editor, ResultLanguage.YAML)
                // 编辑器首次创建时补画 YAML 行尾注释
                refreshComments(editor)
            }
        }
    }.apply { configureEditor() }

    private val propertiesField = object : DebugEditorTextField(
        emptyResultDocument(),
        project,
        propertiesFileType
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            runInWriteSafeContext {
                if (editor.isDisposed) return@runInWriteSafeContext
                installFoldRegions(editor, ResultLanguage.PROPERTIES)
                // 编辑器首次创建时补画 Properties 行尾注释
                refreshComments(editor)
            }
        }
    }.apply { configureEditor() }

    private val javaField = object : DebugEditorTextField(
        emptyResultDocument(),
        project,
        JavaFileType.INSTANCE
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            runInWriteSafeContext {
                if (editor.isDisposed) return@runInWriteSafeContext
                installFoldRegions(editor, ResultLanguage.JAVA)
            }
        }
    }.apply { configureEditor() }

    private val sqlField = object : DebugEditorTextField(
        emptyResultDocument(),
        project,
        sqlFileType
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            runInWriteSafeContext {
                if (editor.isDisposed) return@runInWriteSafeContext
                installFoldRegions(editor, ResultLanguage.SQL)
            }
        }
    }.apply { configureEditor() }

    /**
     * Markdown 源码编辑器：语法高亮来自 Markdown 插件的文件类型，折叠走反射加载的
     * 平台 builder；插件缺失时文件类型退化为纯文本，正文照样可读可复制。
     */
    private val markdownField = object : DebugEditorTextField(
        emptyResultDocument(),
        project,
        markdownFileType
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            runInWriteSafeContext {
                if (editor.isDisposed) return@runInWriteSafeContext
                installFoldRegions(editor, ResultLanguage.MARKDOWN)
            }
        }
    }.apply { configureEditor() }

    private val plainField = object : DebugEditorTextField("", project, PlainTextFileType.INSTANCE) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            // 提示链接先于编辑器创建写入时，在这里补挂下划线与点击监听
            if (messageLinkAction != null) {
                installMessageLink(editor)
            }
        }
    }.apply { configureEditor() }

    /**
     * 提示消息末尾的可点击链接（如类型不匹配的定位入口）。
     *
     * showMessage 带链接时把正文里最后一处 [messageLinkText] 画成下划线
     * 链接：点击命中范围执行回调，悬停切手型；正文替换或视图销毁时
     * 高亮与监听一并摘除。plainField 的编辑器是延迟创建的，编辑器尚未
     * 创建时由 onEditorAdded 补挂。
     */
    private var messageLinkText: String? = null

    private var messageLinkAction: (() -> Unit)? = null

    private var messageLinkEditor: Editor? = null

    private var messageLinkHighlighter: RangeHighlighter? = null

    private var messageLinkStart = -1

    private var messageLinkEnd = -1

    private var messageLinkMouseListener: EditorMouseAdapter? = null

    private var messageLinkMotionListener: EditorMouseMotionAdapter? = null

    /** 与骨架行尾 Restore 链接同款的链接色，深浅主题下都可读。 */
    private val messageLinkColor = JBColor(Color(0x1A73E8), Color(0x6CB6FF))

    /** 摘除当前消息链接的高亮与鼠标监听；正文替换、重挂前调用。 */
    private fun clearMessageLink() {
        messageLinkText = null
        messageLinkAction = null
        val editor = messageLinkEditor
        val highlighter = messageLinkHighlighter
        messageLinkEditor = null
        messageLinkHighlighter = null
        messageLinkStart = -1
        messageLinkEnd = -1
        val clickListener = messageLinkMouseListener
        val motionListener = messageLinkMotionListener
        messageLinkMouseListener = null
        messageLinkMotionListener = null
        if (editor == null || editor.isDisposed) {
            return
        }
        clickListener?.let { runCatching { editor.removeEditorMouseListener(it) } }
        motionListener?.let { runCatching { editor.removeEditorMouseMotionListener(it) } }
        highlighter?.let { runCatching { editor.markupModel.removeHighlighter(it) } }
    }

    /** 把链接画到 [editor] 的正文里：正文最后一处链接文本命中范围加下划线与监听。 */
    private fun installMessageLink(editor: Editor) {
        val text = messageLinkText ?: return
        val action = messageLinkAction ?: return
        if (editor.isDisposed) {
            return
        }
        val document = editor.document
        val index = document.text.lastIndexOf(text)
        if (index < 0) {
            return
        }
        // 重挂前摘掉旧监听（同一 editor 多次 showMessage）
        messageLinkMouseListener?.let { old -> runCatching { editor.removeEditorMouseListener(old) } }
        messageLinkMotionListener?.let { old -> runCatching { editor.removeEditorMouseMotionListener(old) } }
        messageLinkHighlighter?.let { old ->
            if (!editor.isDisposed) runCatching { editor.markupModel.removeHighlighter(old) }
        }
        messageLinkEditor = editor
        messageLinkStart = index
        messageLinkEnd = index + text.length
        // 该版本 TextAttributes 只剩无参构造：颜色与下划线走属性设置
        val attributes = TextAttributes().apply {
            foregroundColor = messageLinkColor
            effectType = EffectType.LINE_UNDERSCORE
            effectColor = messageLinkColor
        }
        messageLinkHighlighter = editor.markupModel.addRangeHighlighter(
            messageLinkStart,
            messageLinkEnd,
            HighlighterLayer.ADDITIONAL_SYNTAX,
            attributes,
            HighlighterTargetArea.EXACT_RANGE
        )
        val clickListener = object : EditorMouseAdapter() {
            override fun mousePressed(event: EditorMouseEvent) {
                if (event.mouseEvent.button != MouseEvent.BUTTON1 ||
                    !SwingUtilities.isLeftMouseButton(event.mouseEvent)
                ) {
                    return
                }
                if (event.offset in messageLinkStart until messageLinkEnd) {
                    action()
                }
            }
        }
        val motionListener = object : EditorMouseMotionAdapter() {
            override fun mouseMoved(event: EditorMouseEvent) {
                if (editor.isDisposed) {
                    return
                }
                val inside = event.offset in messageLinkStart until messageLinkEnd
                editor.contentComponent.cursor = Cursor.getPredefinedCursor(
                    if (inside) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR
                )
            }
        }
        editor.addEditorMouseListener(clickListener)
        editor.addEditorMouseMotionListener(motionListener)
        messageLinkMouseListener = clickListener
        messageLinkMotionListener = motionListener
    }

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

    /**
     * 元信息行最右侧的数据类型下拉：无胶囊背景，颜色取自平台文件类型图标。
     *
     * 展示语言是按返回值类型与正文开头猜出来的，猜错时（如 String 返回 JSON）
     * 用户可以在这里手动切换；下拉框、箭头与弹出列表都由平台 [ComboBox] 提供，
     * 选项文字、图标与颜色与下方当前类型保持一致。
     */
    private val kindRenderer = KindOptionRenderer()

    private val kindCombo = object : ArrowlessComboBox<KindOption>() {
        override fun getPreferredSize(): Dimension {
            val base = super.getPreferredSize()
            // 折叠态高度与胶囊一致：ComboBox 自带首选高度远高于胶囊，
            // 会撑高元信息行，导致胶囊上下留白不对称、奇数留白取整后向上偏
            return Dimension(base.width, statusBadge.preferredSize.height)
        }
    }.apply {
        isFocusable = false
        // 自绘主题色背景：不透明填充可避免 ComboBox UI 在亮色主题下留下黑色底块
        isOpaque = true
        background = JBColor.PanelBackground
        font = pillFont
        border = JBUI.Borders.empty(0, 4, 0, 0)
        maximumRowCount = ResultLanguage.values().size + 1
        renderer = kindRenderer
        addItemListener { event ->
            if (event.stateChange == ItemEvent.SELECTED) {
                onKindOptionSelected(event.item as? KindOption)
            }
        }
    }

    /**
     * 手动指定的数据类型；null 表示按返回值类型与正文自动识别。
     *
     * 选择属于当前调试页（即当前接口）：重复执行沿用，避免每次都手动切。
     */
    private var kindOverride: ResultLanguage? = null

    /** 最近一次成功结果的正文与返回值类型：手动切换类型时据此重绘。 */
    private var lastBody: String? = null
    private var lastKind: String = KIND_TEXT

    /** 文件结果的扩展名提示；语言识别优先按扩展名，普通结果保持 null。 */
    private var fileExtensionHint: String? = null

    /** 自动识别出的类型视觉；Auto 项与悬停提示都以它为准，不受手动选择影响。 */
    private var autoKind: KindVisual = TEXT_KIND

    /** 当前展示的类型视觉（手动选择优先）；下拉框折叠显示的图标、文字与颜色取自它。 */
    private var currentKind: KindVisual = TEXT_KIND

    /** 重建下拉模型期间抑制选中回调，避免把程序化选中当成用户操作。 */
    private var updatingKindModel = false

    /** 元信息行右侧：数据类型下拉框。 */
    private val kindArea = JPanel(CenteredRowLayout(FlowLayout.RIGHT, 0)).apply {
        isOpaque = false
        add(kindCombo)
    }

    /** 已应用表达式的结果；按顺序叠加，取消只能从最后一条开始。 */
    private data class AppliedExpression(val expression: String, val json: String)

    private val appliedExpressions = ArrayList<AppliedExpression>()

    /** 当前结果的原始 JSON 正文，表达式全部取消后回到它。 */
    private var originalJsonBody: String? = null

    /**
     * 已格式化 JSON 的正文缓存（紧凑 JSON → 格式化文本）。
     *
     * 平台整篇格式化很贵（实测 20KB 约 100ms、100KB 约 460ms），
     * 关闭/双击编辑回退到上一条结果时复用当时的格式化结果，
     * 退场动画前不再重跑格式化。按访问顺序只保留最近几条。
     */
    private val formattedJsonCache = object : LinkedHashMap<String, String>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_FORMATTED_CACHE
    }

    /** 返回类型字段树：作为表达式补全的静态回退模型。 */
    private var originalReturnFields: DebugParameter? = null

    /** 当前挂在 JSON 虚拟文件上的字段文档结构；PSI 尚未就绪时先记住，就绪后补挂。 */
    @Volatile
    private var jsonFieldsRoot: DebugParameter? = null

    /** 更新字段文档结构；虚拟 PSI 就绪后由 [storeResultPsi] 补挂最新结构。 */
    private fun setJsonFieldsRoot(fields: DebugParameter?) {
        jsonFieldsRoot = fields
        jsonPsiFile?.let { DebugJsonDocumentation.attachFields(it, fields) }
    }

    private var expressionBusy = false

    /** 求值/结果切换的代次：异步返回时丢弃过期结果。 */
    private var expressionGeneration = 0

    /** 补全模型解析的代次：后台解析完成时只回填最新一次结果。 */
    @Volatile
    private var expressionModelGeneration = 0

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

    /**
     * 执行中的加载动画：居中的旋转圆弧，下方是动作与方法说明。
     *
     * 执行期间 Result 不保留上一次结果，只展示这一张卡片；
     * 结果回来后由 [showSuccess]/[showFailure]/[showMessage] 切回正文卡片。
     */
    private val loadingSpinner = LoadingSpinnerIcon(JBUI.scale(36))

    /** 加载主文案：正在执行的动作（调用方法 / 启动容器）。 */
    private val loadingTitleLabel = JLabel("").apply {
        font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size + 2f)
        foreground = UIUtil.getLabelForeground()
        alignmentX = Component.CENTER_ALIGNMENT
    }

    /** 加载副文案：方法全名或模块名；没有详情时整行隐藏。 */
    private val loadingDetailLabel = JLabel("").apply {
        font = metaFont
        foreground = SECONDARY_FOREGROUND
        alignmentX = Component.CENTER_ALIGNMENT
    }

    /**
     * 加载卡片底部的取消/停止按钮。
     *
     * 文案、悬停提示与点击动作由 [showLoading] 的 [LoadingCancel] 模式决定：
     * 方法调用显示 Cancel，容器启动显示 Stop，其它加载态隐藏。
     * 点击后立即禁用自己，避免到卡片切换之间重复触发。
     */
    /** 当前加载按钮绑定的动作；随 [showLoading] 的取消模式在“取消调用”与“停止容器”间切换。 */
    private var pendingCancelAction: (() -> Unit)? = null

    private val cancelInvokeButton = JButton("Cancel").apply {
        alignmentX = Component.CENTER_ALIGNMENT
        isVisible = false
        addActionListener {
            isEnabled = false
            pendingCancelAction?.invoke()
        }
    }

    /**
     * 取消按钮行。
     *
     * BoxLayout 会把直接子项拉伸到整个文本宽度，长方法名下按钮会变成一条横栏，
     * 因此套一层 FlowLayout 让按钮保持自身尺寸并居中；按钮隐藏时整行高度归零。
     */
    private val cancelInvokeRow = JPanel(FlowLayout(FlowLayout.CENTER, 0, JBUI.scale(14))).apply {
        isOpaque = false
        add(cancelInvokeButton)
    }

    /** 加载动画的竖排内容：圆弧、主文案、副文案、取消按钮依次居中。 */
    private val loadingBox = JPanel().apply {
        isOpaque = false
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        add(JLabel(loadingSpinner).apply { alignmentX = Component.CENTER_ALIGNMENT })
        add(Box.createVerticalStrut(JBUI.scale(12)))
        add(loadingTitleLabel)
        add(Box.createVerticalStrut(JBUI.scale(6)))
        add(loadingDetailLabel)
        add(cancelInvokeRow)
    }

    /** 加载卡片：内容整体居中，底色与主题面板一致。 */
    private val loadingPanel = JPanel(GridBagLayout()).apply {
        isOpaque = true
        background = JBColor.PanelBackground
        add(loadingBox)
    }

    /** 可预览结果的原始正文：HTML 卡片直接渲染它，Markdown 卡片先渲染成页面。 */
    private var htmlSource: String? = null

    /** [htmlSource] 属于哪种语言：决定预览时要不要先经过 Markdown 渲染。 */
    private var previewLanguage: ResultLanguage? = null

    /** Markdown 结果默认展示渲染页；用户在工具栏关掉后本条结果回到源码视图。 */
    private var markdownPreview = true

    /** 相对资源（CSS/JS/图片）的基准地址；取请求的 baseUrl。 */
    private var htmlBaseUrl: String? = null

    /** 预览关闭后回到的源码卡片；HTML 只可能来自文本正文。 */
    private var sourceCard = CARD_PLAIN

    /**
     * 预览卡片里的宿主容器。
     *
     * HTML 结果用自建的 JCEF 浏览器，Markdown 结果用内置的 `MarkdownHtmlPanel`，
     * 两者按当前数据类型切换，互不干扰：内置面板会注入自己的页面骨架、样式表与
     * 脚本，直接拿去渲染 HTML 结果会改写用户的页面。
     */
    private val previewHost = JPanel(CardLayout())

    /** 预览渲染动画：用平台标准加载图标，与 Logs/保存等处的加载动效一致。 */
    private val previewProcessIcon = AsyncProcessIcon("Rendering preview").apply {
        alignmentX = Component.CENTER_ALIGNMENT
    }

    /**
     * 渲染中遮罩：盖住宿主尚未绘制完的空白页，中央是加载动画与提示。
     *
     * 不透明底色与 Result 面板一致，渲染结束（成功或失败）即隐藏，
     * 既不遮挡浏览器交互，也让位给已绘制好的页面。
     */
    private val previewOverlay = JPanel(GridBagLayout()).apply {
        isOpaque = true
        background = JBColor.PanelBackground
        isVisible = false
        add(
            JPanel().apply {
                isOpaque = false
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                add(previewProcessIcon)
                add(Box.createVerticalStrut(JBUI.scale(10)))
                add(
                    JLabel("Rendering…").apply {
                        font = metaFont
                        foreground = SECONDARY_FOREGROUND
                        alignmentX = Component.CENTER_ALIGNMENT
                    }
                )
            }
        )
    }

    /** HTML 预览容器；浏览器首次预览时才创建。 */
    private val htmlPanel = object : JPanel() {
        // 空布局手动铺满：宿主与遮罩都占满整块，遮罩叠在最上层
        override fun doLayout() {
            val bounds = Rectangle(0, 0, width, height)
            previewHost.bounds = bounds
            previewOverlay.bounds = bounds
        }

        // 空布局不会自己算首选尺寸：委托给宿主，保持与原 BorderLayout 一致，
        // 避免首次预览时卡片塌陷为 0×0
        override fun getPreferredSize(): Dimension = previewHost.preferredSize
    }.apply {
        isOpaque = true
        background = JBColor.PanelBackground
        layout = null
        add(previewHost)
        add(previewOverlay)
        setComponentZOrder(previewOverlay, 0)
    }

    private var htmlBrowser: Any? = null

    /** 预览渲染状态：驱动遮罩动画与工具栏预览图标的状态角标。 */
    private var previewRenderState = PreviewRenderState.NOT_RENDERED

    /** 渲染兜底计时器：宿主未回调渲染完成时，超时后按成功收尾，避免动画卡住。 */
    private var previewRenderTimer: Timer? = null

    /** 内置 Markdown 预览面板；第一次预览 Markdown 结果时才创建。 */
    private var markdownPanel: Any? = null

    /**
     * Markdown 正文对应的虚拟文件。
     *
     * 内置预览宿主以它作相对资源的文档基准：宿主装载片段时据此解析图片与
     * 链接，代码块生成器也拿到同一个文件。面板创建时就把它固定了，所以
     * 复用同一个实例，正文变化只更新内容。
     *
     * `LightVirtualFile` 不落盘、不进 VFS 全局注册表，创建与写入都不需要写操作。
     */
    private var markdownFile: LightVirtualFile? = null
    private var markdownFileText: String? = null

    /** JSON 表格卡片：只在用户点开表格视图时展示，数据按当前正文重建。 */
    private val tablePanel = JsonTablePanel()

    /** 不可渲染/加载中提示卡片：Save 与路径等操作由附件条提供。 */
    private val binaryPanel = JPanel(BorderLayout()).apply {
        isOpaque = true
        background = JBColor.PanelBackground
    }

    /** 图片卡片：图片按 Result 视口宽度等比缩放。 */
    private val imagePanel = JPanel(BorderLayout()).apply {
        isOpaque = true
        background = JBColor.PanelBackground
    }

    /** Binary/File 附件信息：大小、Save、保存路径与文件打开操作；普通结果隐藏。 */
    private val attachmentPanel = JPanel(BorderLayout()).apply {
        isOpaque = false
        isVisible = false
    }

    /** 当前展示的二进制/文件结果；异步读取文件内容时用于丢弃过期回调。 */
    private var currentBinary: DebugBinaryResult? = null
    private var currentFile: DebugFileResult? = null

    /** 当前 bundle 结果与选中的条目；逐项动作与保存回调据此校验归属。 */
    private var currentBundle: DebugResultBundle? = null
    private var currentBundleItem: DebugBundleItem? = null

    /** 当前 Binary 结果或选中 Bundle 条目按内容探测出的类型；无法识别时为 null。 */
    private var detectedBinaryType: DebugContentType? = null

    /** 已探测过的 Bundle Binary 条目（按条目身份缓存）；null 值表示已探测但无法识别。 */
    private val bundleItemTypes = IdentityHashMap<DebugBundleItem.Binary, DebugContentType?>()

    /** Binary 结果附件条的摘要文本；用于测试断言并随附件清理。 */
    private var binarySummaryLabel: JLabel? = null

    /** Bundle 附件条组件：摘要、条目切换、逐项动作与保存路径链接。 */
    private var bundleSummaryLabel: JLabel? = null
    private var bundleItemCombo: ComboBox<BundleItemChoice>? = null
    /** 当前自定义条目弹出列表：点击条目不会自动关闭，鼠标移出后收起。 */
    private var bundlePopupList: JList<BundleItemChoice>? = null
    private var bundlePopup: JPopupMenu? = null
    /** 普通弹窗句柄：不走 JPopupMenu.show，避免菜单路径导致 IDEA 事件队列吞掉滚轮事件。 */
    private var bundlePopupWindow: Popup? = null
    private var bundlePopupScroll: JBScrollPane? = null
    private var bundlePopupExitTimer: Timer? = null
    private var bundleActionsPanel: JPanel? = null
    private var bundleSavedPathHost: JPanel? = null
    private var bundleSaveAllButton: JButton? = null
    private var updatingBundleSelection = false

    /** 当前 bundle 结果的按条目加载器；历史结果、普通结果或旧 launcher 时为 null。 */
    private var bundleItemLoader: DebugBundleItemLoader? = null

    /** 正在后台加载的条目编号：行首刷新图标显示禁用态并阻止重复点击。 */
    private val bundleLoadingIndexes = HashSet<Int>()

    /** 结果代际：结果被替换后丢弃旧的加载回调。 */
    private var bundleLoadGeneration = 0

    /** 当前文件预览的归属：普通 File 结果或 Bundle 文件条目，异步回调据此丢弃过期结果。 */
    private var filePreviewKey: Any? = null

    /** 文件内容异步读取的代次。 */
    private var fileLoadGeneration = 0

    private val cards = JPanel(CardLayout()).apply {
        add(jsonField, CARD_JSON)
        add(xmlField, CARD_XML)
        add(htmlField, CARD_HTML_SOURCE)
        add(yamlField, CARD_YAML)
        add(propertiesField, CARD_PROPERTIES)
        add(javaField, CARD_JAVA)
        add(sqlField, CARD_SQL)
        add(markdownField, CARD_MARKDOWN)
        add(plainField, CARD_PLAIN)
        add(htmlPanel, CARD_HTML)
        add(tablePanel, CARD_TABLE)
        add(binaryPanel, CARD_BINARY)
        add(imagePanel, CARD_IMAGE)
        add(loadingPanel, CARD_LOADING)
    }

    // ===== 工具栏 =====

    /**
     * SpEL 表达式入口：只在 JSON 结果时出现，选中后展开胶囊下方的表达式输入框。
     *
     * 固定排在正文右侧工具栏的第一个位置，与注释、格式化等结果动作同列。
     */
    private val expressionAction = object : ToggleAction(
        "SpEL Expression",
        "Expand SpEL expression bar",
        EXPRESSION_ICON_NORMAL
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = expressionBar.isVisible

        override fun setSelected(e: AnActionEvent, state: Boolean) = setExpressionBarVisible(state)

        override fun update(e: AnActionEvent) {
            val available = originalJsonBody != null
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
            e.presentation.icon =
                if (expressionBar.isVisible) EXPRESSION_ICON_SELECTED else EXPRESSION_ICON_NORMAL
            e.presentation.description =
                if (expressionBar.isVisible) "Collapse SpEL expression bar"
                else "Expand SpEL expression bar"
        }
    }

    /**
     * 表格视图开关：只要当前数据能表示为 JSON，就以表格展示。
     *
     * 数据模型始终是 JSON（[originalJsonBody]），与当前展示格式无关：
     * XML/YAML/Properties 视图也能打开表格；再次点击回到当前格式的源码编辑器。
     * 单元格里的嵌套结构显示为紧凑 JSON，长内容悬停可看全量。
     * 选中后作为展示偏好，SpEL 求值与回退、新结果都会沿用。
     */
    private val tableAction = object : ToggleAction(
        "Show as Table",
        "Show the result as a table",
        TableIcon
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = currentCard == CARD_TABLE

        override fun setSelected(e: AnActionEvent, state: Boolean) {
            if (state) showTable() else showJsonSource()
        }

        override fun update(e: AnActionEvent) {
            val available = tableAvailable()
            // 有 JSON 数据模型就保留表格入口；正文为空时置灰而不是隐藏
            e.presentation.isVisible =
                originalJsonBody != null || currentCard == CARD_TABLE
            e.presentation.isEnabled = available
            e.presentation.description = when {
                currentCard == CARD_TABLE -> "Show the source"
                !available -> "No JSON data to show as a table"
                else -> "Show the result as a table"
            }
        }
    }

    /**
     * 生成实体类入口：当前结果是 JSON/XML/YAML/Properties 结构化数据时出现。
     *
     * 点击后弹出配置弹窗，可把生成的 Java 实体类写入接口包下的 response 目录，
     * 并按选择替换当前接口方法的返回值。
     */
    private val generateEntityAction = object : AnAction(
        "Generate Entity Class",
        "Generate Java entity classes from the result and replace the method return type",
        EntityGenerateIcon
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = openEntityGenerateDialog()

        override fun update(e: AnActionEvent) {
            val language = entitySourceLanguage()
            val structured = dataFormatOf(language) != null
            val target = targetProvider.invoke()
            val available = entitySourceAvailable(language)
            val dumb = DumbService.isDumb(project)
            e.presentation.isVisible = structured && target != null
            e.presentation.isEnabled = available && !expressionBusy && !dumb
            e.presentation.icon = EntityGenerateIcon
            e.presentation.description = when {
                !structured || target == null ->
                    "Generate Java entity classes from structured results"

                !available -> "No structured data available for entity generation"
                expressionBusy -> "Wait for the expression evaluation to finish"
                dumb -> "Indexing is in progress"
                else -> "Generate Java entity classes from this ${language.label} result"
            }
        }
    }

    private val formatAction = object : AnAction(
        "Format Result",
        "Reformat the structured result using the IDE code style",
        AllIcons.Actions.ReformatCode
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = formatCurrent()

        override fun update(e: AnActionEvent) {
            val available = formatAvailable()
            val language = languageOfCard(currentCard)
            // 结构化正文始终保留格式化入口；插件缺失或正文为空时置灰而不是隐藏
            // Markdown 没有可用的平台格式化器（重排会改动正文），不提供该入口
            e.presentation.isVisible = isEditorCard() &&
                language != ResultLanguage.TEXT && language != ResultLanguage.MARKDOWN
            e.presentation.isEnabled = available
            e.presentation.description = when {
                available -> formatDescription()
                !supportsFormatting(language) -> "${formatDescription()} (no formatter available)"
                else -> "${formatDescription()} (nothing to format)"
            }
        }
    }

    /**
     * 预览开关：结果是 HTML 或 Markdown 时出现，点击在源码与渲染页之间切换。
     *
     * HTML 默认展示源码，Markdown 默认展示渲染页：Markdown 正文的目标形态就是
     * 排版后的页面，源码只作为兜底阅读方式。
     */
    private val previewAction = object : ToggleAction(
        "Preview HTML",
        "Render the HTML result as a page; without JCEF it opens in the system browser",
        AllIcons.General.Web
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = currentCard == CARD_HTML

        override fun setSelected(e: AnActionEvent, state: Boolean) = setPreviewShown(state)

        override fun update(e: AnActionEvent) {
            val markdown = displayLanguage == ResultLanguage.MARKDOWN
            val available = htmlSource != null
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
            val base = if (markdown) AllIcons.Actions.Preview else AllIcons.General.Web
            e.presentation.icon = PreviewStateIcon(base, previewRenderState)
            e.presentation.text = if (markdown) "Preview Markdown" else "Preview HTML"
            e.presentation.description = when {
                !available -> "No previewable result"
                previewRenderState == PreviewRenderState.RENDERING -> "Rendering the preview…"
                previewRenderState == PreviewRenderState.FAILURE ->
                    "The preview failed to render"

                previewRenderState == PreviewRenderState.SUCCESS && currentCard == CARD_HTML ->
                    if (markdown) "Preview rendered; click to show the Markdown source"
                    else "Preview rendered; click to show the HTML source"

                currentCard == CARD_HTML ->
                    if (markdown) "Show the Markdown source" else "Show the HTML source"

                markdown -> "Render the Markdown result as a page"
                else -> "Render the HTML result as a page; without JCEF it opens in the system browser"
            }
        }
    }

    /**
     * 字段注释开关：默认关闭。
     *
     * 注释按当前数据格式渲染成对应语法：JSON `//`、XML `<!-- -->`、
     * YAML/Properties `#`。表格视图没有文本行，点击会先退出表格回到当前
     * 格式的源码编辑器再绘制。
     */
    private val commentAction = object : ToggleAction(
        "Show Field Comments",
        "Show field documentation after structured result fields",
        JsonFieldComments.icon()
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = showComments

        override fun setSelected(e: AnActionEvent, state: Boolean) = applyCommentToggle(state)

        override fun update(e: AnActionEvent) {
            val json = originalJsonBody
            val jsonTooLarge = json != null && !fullRenderOverride &&
                json.length > DebugRenderLimits.MAX_RENDERED_CHARS
            val language = if (currentCard == CARD_TABLE) {
                displayLanguage
            } else {
                languageOfCard(currentCard)
            }
            val supportsComments = commentStyleOf(language) != null
            val available = json != null && supportsComments && !singleLine &&
                !expressionBusy && !jsonTooLarge &&
                (currentCard == CARD_TABLE || !rawDisplay)
            e.presentation.isEnabled = available
            e.presentation.isVisible = json != null || currentCard == CARD_JSON
            e.presentation.icon = JsonFieldComments.icon()
            e.presentation.description = when {
                !available -> "Field comments are not available for this result"
                currentCard == CARD_TABLE -> "Show field comments in the source view"
                else -> "Show field documentation after ${language.label} fields"
            }
        }
    }

    /**
     * 字段注释开关的统一入口。
     *
     * 表格视图没有可挂注释的文本行：点击时先退出表格回到当前格式的源码，
     * 再按该格式（JSON/XML/YAML/Properties）绘制行尾注释。
     */
    private fun applyCommentToggle(state: Boolean) {
        if (state && currentCard == CARD_TABLE) {
            showJsonSource()
        }
        setShowComments(state)
    }

    /**
     * 单行显示开关：把正文里的换行压成空格，整段结果成为一行。
     *
     * 复制的就是这个单行文本，可以直接粘贴进 URL、Header 等只接受单行的位置。
     */
    private val singleLineAction = object : ToggleAction(
        "Show as Single Line",
        "Merge line breaks into spaces so the result can be copied as one line",
        SingleLineIcon
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = singleLine

        override fun setSelected(e: AnActionEvent, state: Boolean) = setSingleLine(state)

        override fun update(e: AnActionEvent) {
            // 表格视图没有行可压：隐藏，避免点击直接把表格切回源码编辑器
            val available = !lastShownBody.isNullOrEmpty() && currentCard != CARD_TABLE
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
            e.presentation.icon = SingleLineIcon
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

        override fun update(e: AnActionEvent) {
            // 软换行只对文本编辑器有效，表格视图下隐藏
            val available = currentCard != CARD_TABLE
            e.presentation.isEnabled = available
            e.presentation.isVisible = available
        }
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
            e.presentation.description =
                if (currentCard == CARD_TABLE) "Copy the table as tab-separated values"
                else "Copy the result body to the clipboard"
        }
    }

    /** 结果工具栏的动作与顺序；SpEL 表达式入口固定排在最上面。 */
    private val toolbarActions = listOf(
        expressionAction,
        tableAction,
        generateEntityAction,
        previewAction,
        commentAction,
        formatAction,
        copyAction,
        singleLineAction,
        wrapAction
    )

    /** 结果工具栏：与 Logs 一样竖排在正文右侧。 */
    private val toolbar = ActionManager.getInstance()
        .createActionToolbar(
            "LuckyHttpClient.DebugResult",
            DefaultActionGroup().apply { toolbarActions.forEach { add(it) } },
            false
        )
        .apply { setTargetComponent(this@DebugResultView.cards) }

    /** 元信息单行：状态、执行时间、返回值类型；数据类型下拉框单独贴最右侧。 */
    private val metaRow = JPanel(CenteredRowLayout(FlowLayout.LEFT, 6)).apply {
        isOpaque = false
        add(statusBadge)
        add(elapsedBadge)
        add(typePill)
    }

    private val metaPanel = JPanel(BorderLayout()).apply {
        isOpaque = true
        // 动态主题色：亮色/暗色主题切换后自动跟随，窗口不会残留黑底
        background = JBColor.PanelBackground
        // 右侧不留白：数据类型文字是整行最右元素，直接贴到边框右缘
        // 外框 1px 描边，内侧保留原有上下左右内边距
        border = BorderFactory.createCompoundBorder(
            JBUI.Borders.customLine(JBColor.border()),
            JBUI.Borders.empty(2, 8, 2, 0)
        )
        // 三个胶囊左对齐，数据类型下拉框贴最右侧
        add(metaRow, BorderLayout.WEST)
        add(kindArea, BorderLayout.EAST)
        isVisible = false
    }

    /** 元信息行 + 表达式栏：输入框显示在胶囊行下方、正文上方。 */
    private val headerPanel = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(metaPanel, BorderLayout.NORTH)
        add(expressionBar, BorderLayout.CENTER)
        // Binary/File 附件条位于元信息/表达式栏下方、正文上方
        add(attachmentPanel, BorderLayout.SOUTH)
    }

    /** 当前顶栏上边距（设备像素）；用于与左侧竖排入口条的分隔线对齐。 */
    private var headerTopGap = 0

    /** 元信息行组件；导航面板用它实测布局后的位置，把分隔线对齐到其底边。 */
    internal fun metaPanelComponent(): JComponent = metaPanel

    /** 当前顶栏上边距；导航面板回推新偏移时用于增量对齐。 */
    internal fun currentHeaderTopGap(): Int = headerTopGap

    /**
     * 元信息行布局完成（首次可见、尺寸稳定）时的回调；导航面板在此
     * 重新同步顶栏上边距，确保分隔线对齐时能读到真实的 metaPanel 高度。
     */
    internal var onHeaderAlignRequested: (() -> Unit)? = null

    /**
     * 下移结果区顶栏 [gap] 设备像素，让元信息上边框与左侧竖排入口条里
     * 「参数模式下拉」与「Result 图标」之间的分隔线处于同一水平线。
     * 值未变化时直接返回，避免无谓的重排。
     */
    internal fun setHeaderTopGap(gap: Int) {
        if (headerTopGap == gap) {
            return
        }
        headerTopGap = gap
        headerPanel.border = if (gap > 0) JBUI.Borders.emptyTop(gap) else null
        rootPanel.revalidate()
        rootPanel.repaint()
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
        // 元信息行首次布局完成（高度从 0 变实值）后通知导航面板重新对齐分隔线
        metaPanel.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) {
                if (metaPanel.height > 0) {
                    onHeaderAlignRequested?.invoke()
                }
            }

            override fun componentShown(e: ComponentEvent) {
                if (metaPanel.height > 0) {
                    onHeaderAlignRequested?.invoke()
                }
            }
        })
        jsonField.setDisposedWith(disposable)
        xmlField.setDisposedWith(disposable)
        htmlField.setDisposedWith(disposable)
        yamlField.setDisposedWith(disposable)
        propertiesField.setDisposedWith(disposable)
        javaField.setDisposedWith(disposable)
        sqlField.setDisposedWith(disposable)
        markdownField.setDisposedWith(disposable)
        plainField.setDisposedWith(disposable)
        Disposer.register(disposable, expressionBar)
    }

    /**
     * 成功结果：JSON/XML/HTML 走对应文件类型的高亮与折叠，其余文本走普通编辑器。
     *
     * [comments] 为返回类型字段的路径 → 说明，字段注释开关开启时绘制到行尾。
     * [fields] 是返回类型的字段结构，挂到 JSON 虚拟文件上供悬停 key 展示文档。
     * [baseUrl] 是请求的基准地址，HTML 预览用它解析相对资源。
     *
     * 数据类型按 [kind] 与正文开头自动识别；识别不准时用户可以在数据类型
     * 下拉框里手动切换，手动选择属于当前接口页，重复执行沿用。
     */
    fun showSuccess(
        returnType: String?,
        kind: String,
        body: String,
        elapsedMs: Long,
        comments: Map<String, String> = emptyMap(),
        fields: DebugParameter? = null,
        baseUrl: String? = null,
        scripted: Boolean = false,
        binary: DebugBinaryResult? = null,
        file: DebugFileResult? = null,
        bundle: DebugResultBundle? = null,
        /** 按条目懒加载未传输条目的加载器；没有结果会话时为 null，不显示 Load 按钮。 */
        bundleLoader: DebugBundleItemLoader? = null
    ) {
        // 结果已到达：先停掉执行期的加载动画
        stopLoading()
        clearAttachment()
        bundleItemLoader = if (kind == "bundle") bundleLoader else null
        // 每个结果独立重置表达式栈，但手动选择的数据类型属于这个接口页
        lastBody = body
        lastKind = kind
        metaPanel.isVisible = true
        statusBadge.text = SUCCESS_BADGE_TEXT
        statusBadge.style(SUCCESS_PALETTE.background, SUCCESS_PALETTE.foreground)
        renderReturnType(returnType?.takeIf { it.isNotBlank() } ?: "?")
        updateElapsed(elapsedMs)
        fieldComments = comments
        htmlBaseUrl = baseUrl
        // 二进制、本地文件与集合结果：文本进入主编辑器、图片走缩放卡片、其余显示提示
        if (kind == "bundle" && bundle != null) {
            showBundlePayload(bundle)
            refreshMeta()
            return
        }
        if (kind == "binary" && binary != null) {
            showBinaryPayload(binary)
            refreshMeta()
            return
        }
        if (kind == "file" && file != null) {
            showFilePayload(file)
            refreshMeta()
            return
        }
        // 普通结果：清理上一次 Binary/File/Bundle 的状态与异步读取回调
        currentBinary = null
        currentFile = null
        currentBundle = null
        currentBundleItem = null
        filePreviewKey = null
        fileLoadGeneration++
        // 普通结果没有文件扩展名提示，语言按 kind 与正文内容识别
        fileExtensionHint = null
        // 手动选择的数据格式优先：结构化正文在这里完成 JSON ↔ YAML ↔ XML ↔ Properties 转换
        val resolution = resolveDisplay(body)
        val language = resolution.language
        // 新结果回到默认展示策略：超过阈值先纯文本，用户点格式化后再完整渲染
        fullRenderOverride = false
        displayLanguage = language
        rawDisplay = resolution.body.length > DebugRenderLimits.MAX_RENDERED_CHARS
        refreshKindControl()
        // HTML/Markdown 保留原文供预览；正文仍先按源码展示，Markdown 在 showBody 里默认切到预览
        updatePreviewSource(body, language, resetPreference = true)
        // 表格/表达式/字段注释以 JSON 数据模型为准，不随展示格式丢失
        originalJsonBody = resolution.dataJson
        originalReturnFields = fields
        resetExpressions()
        // 悬停字段 key 的文档与行尾注释共用同一份返回类型字段索引；
        // 纯文本渲染时没有 JSON 编辑器，不再挂字段文档
        setJsonFieldsRoot(if (!rawDisplay && language == ResultLanguage.JSON) fields else null)
        showBody(resolution.body, language)
        refreshMeta()
    }

    // ===== 二进制与本地文件结果 =====

    /**
     * 二进制结果：Save/大小放在附件条；文本内容进入主编辑器并自动识别格式，
     * 图片走自适应宽度卡片，PDF/Word 等无法渲染的内容显示提示。
     */
    private fun showBinaryPayload(result: DebugBinaryResult) {
        currentBinary = result
        currentFile = null
        currentBundle = null
        currentBundleItem = null
        filePreviewKey = null
        fileLoadGeneration++
        detectedBinaryType = DebugContentTypeDetector.detect(result.content)
        // 文本型 Binary 让编辑器的自动识别也使用同一个探测结果，避免大 XML/日志
        // 出现“摘要 Txt、胶囊 Xml”之类的口径不一致。
        fileExtensionHint = detectedBinaryType?.extension
        showBinaryAttachment(result)
        when (val content = classifyBytes(result.content)) {
            is ByteContent.Text -> showTextPreview(content.text, KIND_BINARY)
            is ByteContent.Image -> {
                prepareNonTextPreview(KIND_BINARY)
                showImageCard(content.image)
            }
            ByteContent.Unsupported -> {
                prepareNonTextPreview(KIND_BINARY)
                showMessageCard(
                    "No built-in preview for this binary content. Use Save… to save it locally."
                )
            }
            ByteContent.Empty -> {
                prepareNonTextPreview(KIND_BINARY)
                showMessageCard("The binary result is empty.")
            }
        }
        refreshKindControl()
    }

    /**
     * 本地文件结果：路径/打开操作放在附件条，内容由插件端同机读取。
     *
     * 文本进入主编辑器，图片按宽度缩放，其他类型提示用系统应用打开。
     */
    private fun showFilePayload(result: DebugFileResult) {
        currentFile = result
        currentBinary = null
        currentBundle = null
        currentBundleItem = null
        detectedBinaryType = null
        fileExtensionHint = result.path.substringAfterLast('.', "").takeIf { it.isNotBlank() }
        showFileAttachment(result)
        startFilePreview(File(result.path), result.exists, KIND_FILE, result, result.path)
    }

    /**
     * 本地文件内容预览：文本进入主编辑器，图片按宽度缩放，其他类型提示用系统应用打开。
     *
     * [previewKey] 标识预览归属（普通 File 结果或 Bundle 文件条目），
     * 异步回调发现归属已切换时直接丢弃结果。
     */
    private fun startFilePreview(
        file: File,
        exists: Boolean,
        kind: String,
        previewKey: Any,
        displayPath: String
    ) {
        lastShownBody = null
        filePreviewKey = previewKey
        val generation = ++fileLoadGeneration
        if (!exists || !file.isFile) {
            prepareNonTextPreview(kind)
            showMessageCard("File not found: $displayPath")
            refreshKindControl()
            return
        }
        prepareNonTextPreview(kind)
        showMessageCard("Loading file content…")
        refreshKindControl()
        AppExecutorUtil.getAppExecutorService().execute {
            val bytes = readFilePreview(file)
            // 图片解码与文本探测放在后台，避免大文件在 EDT 上卡顿
            val content = bytes?.let { classifyBytes(it) }
            ApplicationManager.getApplication().invokeLater {
                if (disposed || generation != fileLoadGeneration || filePreviewKey !== previewKey) {
                    return@invokeLater
                }
                if (content == null) {
                    prepareNonTextPreview(kind)
                    showMessageCard("Cannot read the file content. Use Open to inspect it.")
                    refreshKindControl()
                    refreshMeta()
                    return@invokeLater
                }
                when (content) {
                    is ByteContent.Text -> showTextPreview(content.text, kind)
                    is ByteContent.Image -> {
                        prepareNonTextPreview(kind)
                        showImageCard(content.image)
                    }
                    ByteContent.Unsupported -> {
                        prepareNonTextPreview(kind)
                        showMessageCard("No built-in preview. Use Open to view it in a system application.")
                    }
                    ByteContent.Empty -> {
                        prepareNonTextPreview(kind)
                        showMessageCard("The file is empty.")
                    }
                }
                refreshKindControl()
                refreshMeta()
            }
        }
    }

    /** 文本预览统一走主编辑器与工具栏：格式识别、高亮、折叠、格式化、单行、复制全部复用。 */
    private fun showTextPreview(text: String, kind: String) {
        lastBody = text
        lastKind = kind
        val resolution = resolveDisplay(text)
        val language = resolution.language
        fullRenderOverride = false
        displayLanguage = language
        rawDisplay = resolution.body.length > DebugRenderLimits.MAX_RENDERED_CHARS
        updatePreviewSource(text, language, resetPreference = true)
        originalJsonBody = resolution.dataJson
        originalReturnFields = null
        resetExpressions()
        setJsonFieldsRoot(null)
        showBody(resolution.body, language)
        refreshKindControl()
        refreshMeta()
    }

    /** 图片/不可渲染卡片的公共状态：没有文本正文，类型下拉禁用。 */
    private fun prepareNonTextPreview(kind: String) {
        lastBody = null
        lastShownBody = null
        lastKind = kind
        rawDisplay = false
        fullRenderOverride = false
        displayLanguage = ResultLanguage.TEXT
        htmlSource = null
        previewLanguage = null
        originalJsonBody = null
        originalReturnFields = null
        resetExpressions()
        setJsonFieldsRoot(null)
    }

    /** 图片卡片：图片宽度跟随 Result 视口，按比例缩放并在窗口变化时重绘。 */
    private fun showImageCard(image: BufferedImage) {
        imagePanel.removeAll()
        val view = ScaledImageComponent(image)
        val scroll = JBScrollPane(view).apply { border = JBUI.Borders.empty() }
        scroll.viewport.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) {
                view.revalidate()
                view.repaint()
            }
        })
        imagePanel.add(scroll, BorderLayout.CENTER)
        currentCard = CARD_IMAGE
        (cards.layout as CardLayout).show(cards, CARD_IMAGE)
        toolbar.updateActionsAsync()
    }

    /** 不可渲染/加载中的提示卡片。 */
    private fun showMessageCard(message: String) {
        binaryPanel.removeAll()
        binaryPanel.add(centeredHint(message), BorderLayout.CENTER)
        currentCard = CARD_BINARY
        (cards.layout as CardLayout).show(cards, CARD_BINARY)
        toolbar.updateActionsAsync()
    }

    /** Binary 附件条：大小、Save 与保存路径链接。 */
    private fun showBinaryAttachment(result: DebugBinaryResult) {
        attachmentPanel.removeAll()
        val type = detectedBinaryType
        val summaryText = if (type != null) {
            "Binary result · ${type.label} · ${formatSize(result.size)}"
        } else {
            "Binary result · ${formatSize(result.size)}"
        }
        val summary = JLabel(summaryText).apply {
            font = metaFont
            foreground = SECONDARY_FOREGROUND
        }
        binarySummaryLabel = summary
        val savedPathHost = JPanel(BorderLayout()).apply { isOpaque = false }
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            isOpaque = false
        }
        val save = JButton("Save…").apply {
            addActionListener { saveBinary(result, this, actions, savedPathHost) }
        }
        actions.add(save)
        val row = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(2, 8, 4, 8)
            add(summary, BorderLayout.CENTER)
            add(actions, BorderLayout.EAST)
        }
        attachmentPanel.add(row, BorderLayout.NORTH)
        attachmentPanel.add(savedPathHost, BorderLayout.SOUTH)
        attachmentPanel.isVisible = true
        attachmentPanel.revalidate()
        attachmentPanel.repaint()
        headerPanel.revalidate()
        headerPanel.repaint()
    }

    /** File 附件条：路径链接、大小、Open / Show in Folder。 */
    private fun showFileAttachment(result: DebugFileResult) {
        attachmentPanel.removeAll()
        val file = File(result.path)
        val pathLabel = LinkLabel<Unit>(
            result.path,
            null,
            LinkListener { _, _ -> openFile(file) }
        ).apply { toolTipText = "Open ${result.path}" }
        val sizeLabel = JLabel(formatSize(result.size)).apply {
            font = metaFont
            foreground = SECONDARY_FOREGROUND
        }
        val openButton = JButton("Open").apply { addActionListener { openFile(file) } }
        val folderButton = JButton("Show in Folder").apply {
            addActionListener { showInFolder(file) }
        }
        val heading = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(pathLabel, BorderLayout.NORTH)
            add(sizeLabel, BorderLayout.SOUTH)
        }
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            isOpaque = false
            add(openButton)
            add(folderButton)
        }
        val row = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(2, 8, 4, 8)
            add(heading, BorderLayout.CENTER)
            add(actions, BorderLayout.EAST)
        }
        attachmentPanel.add(row, BorderLayout.NORTH)
        attachmentPanel.isVisible = true
        attachmentPanel.revalidate()
        attachmentPanel.repaint()
        headerPanel.revalidate()
        headerPanel.repaint()
    }

    // ===== Bundle 结果 =====

    /** Bundle 条目下拉项：展示格式化后的标签，同时携带原始条目。 */
    private data class BundleItemChoice(
        val item: DebugBundleItem,
        val label: String
    ) {
        override fun toString(): String = label
    }

    /**
     * Bundle 条目下拉：使用视图自建弹出列表，避免平台弹层点击后立即关闭。
     *
     * 平台弹层由 BasicComboPopup 的鼠标监听直接打开，会绕过 [setPopupVisible]
     * 并显示平台原生列表；这里在 UI 安装后摘掉平台弹层的鼠标监听，改由本类
     * 在左键点击时切换自建弹层。折叠显示时点击行首刷新图标直接加载。
     */
    private inner class BundleItemCombo : ComboBox<BundleItemChoice>() {
        override fun updateUI() {
            super.updateUI()
            installBundlePopupMouseHandlers()
        }

        override fun addNotify() {
            super.addNotify()
            installBundlePopupMouseHandlers()
        }

        override fun setPopupVisible(v: Boolean) {
            if (v) {
                showBundlePopup()
            } else {
                hideBundlePopup()
            }
        }

        override fun isPopupVisible(): Boolean = bundlePopupWindow != null

        override fun processMouseEvent(e: MouseEvent) {
            when (e.id) {
                MouseEvent.MOUSE_ENTERED -> updateBundleLoadHoverCursor(this, e.x)
                MouseEvent.MOUSE_EXITED -> cursor = Cursor.getDefaultCursor()
                MouseEvent.MOUSE_PRESSED -> if (SwingUtilities.isLeftMouseButton(e)) {
                    if (isBundleLoadIconHit(this, e.x)) {
                        val choice = selectedItem as? BundleItemChoice
                        if (choice != null && triggerBundleItemLoad(choice.item)) {
                            return
                        }
                    }
                    if (isEnabled) {
                        toggleBundlePopup()
                        return
                    }
                }
            }
            super.processMouseEvent(e)
        }

        override fun processMouseMotionEvent(e: MouseEvent) {
            updateBundleLoadHoverCursor(this, e.x)
            super.processMouseMotionEvent(e)
        }

        /**
         * 摘掉平台 ComboPopup 注册在下拉框与箭头按钮上的鼠标监听，
         * 否则真实点击会直接打开平台原生弹层（点击即收起、无刷新加载监听）。
         * 箭头按钮改用自建监听切换自建弹层。
         */
        private fun installBundlePopupMouseHandlers() {
            val popup = getPopup() ?: return
            val buttons = comboBoxArrowButtons(this)
            popup.mouseListener?.let { listener ->
                removeMouseListener(listener)
                buttons.forEach { it.removeMouseListener(listener) }
            }
            popup.mouseMotionListener?.let { listener ->
                removeMouseMotionListener(listener)
                buttons.forEach { it.removeMouseMotionListener(listener) }
            }
            val arrowListener = bundleArrowPopupListener()
            buttons.forEach { button ->
                button.removeMouseListener(arrowListener)
                button.addMouseListener(arrowListener)
            }
        }

        /** 箭头按钮也切换自建弹层；监听存放在 client property，主题重建后不重复挂接。 */
        private fun bundleArrowPopupListener(): MouseAdapter {
            val existing = getClientProperty(BUNDLE_ARROW_POPUP_LISTENER_KEY) as? MouseAdapter
            if (existing != null) {
                return existing
            }
            val created = object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    if (!SwingUtilities.isLeftMouseButton(e) || !isEnabled) {
                        return
                    }
                    toggleBundlePopup()
                }
            }
            putClientProperty(BUNDLE_ARROW_POPUP_LISTENER_KEY, created)
            return created
        }
    }

    /**
     * Bundle 条目下拉渲染：普通条目只显示标签；可懒加载的 Skipped 条目在行首
     * 显示刷新图标（加载中半透明禁用），点击图标触发按需加载。
     *
     * 折叠显示（index < 0）与弹出列表共用同一渲染，行首命中区域与图标对齐。
     */
    private inner class BundleItemRenderer : ListCellRenderer<BundleItemChoice> {
        override fun getListCellRendererComponent(
            list: JList<out BundleItemChoice>?,
            value: BundleItemChoice?,
            index: Int,
            selected: Boolean,
            cellHasFocus: Boolean
        ): Component {
            val choice = value ?: return JBLabel()
            val item = choice.item
            val rowBackground = when {
                index < 0 -> bundleItemCombo?.background ?: JBColor.PanelBackground
                selected && list != null -> list.selectionBackground
                list != null -> list.background
                else -> JBColor.PanelBackground
            }
            val rowForeground = when {
                index < 0 -> UIUtil.getLabelForeground()
                selected && list != null -> list.selectionForeground
                list != null -> list.foreground
                else -> UIUtil.getLabelForeground()
            }
            val row = JPanel(BorderLayout(JBUI.scale(4), 0)).apply {
                isOpaque = true
                background = rowBackground
                // 弹出列表行保留上下留白，折叠显示贴合下拉框高度
                border = if (index < 0) {
                    JBUI.Borders.empty(0, 4, 0, 4)
                } else {
                    JBUI.Borders.empty(3, 4, 3, 4)
                }
            }
            row.add(
                JLabel(choice.label).apply {
                    font = metaFont
                    foreground = rowForeground
                },
                BorderLayout.CENTER
            )
            if (bundleItemLoadIconVisible(item)) {
                val loading = item is DebugBundleItem.Skipped &&
                    item.index in bundleLoadingIndexes
                row.add(
                    JLabel(if (loading) BUNDLE_LOADING_ICON else BUNDLE_LOAD_ICON).apply {
                        toolTipText = if (loading) {
                            "Loading…"
                        } else {
                            "Load this item from the running container"
                        }
                    },
                    BorderLayout.WEST
                )
            }
            return row
        }
    }

    /**
     * 集合型二进制/文件结果：附件条展示摘要、条目切换与逐项动作，
     * 正文按选中的条目复用单值 Binary/File 的预览。
     */
    private fun showBundlePayload(bundle: DebugResultBundle) {
        currentBundle = bundle
        currentBundleItem = null
        currentBinary = null
        currentFile = null
        filePreviewKey = null
        fileLoadGeneration++
        fileExtensionHint = null
        detectedBinaryType = null
        showBundleAttachment(bundle)
        if (bundle.items.isEmpty()) {
            prepareNonTextPreview(KIND_BUNDLE)
            showMessageCard("This bundle is empty.")
            refreshKindControl()
            return
        }
        selectBundleItem(0)
    }

    /** Bundle 附件条：摘要 + Save All、条目下拉 + 逐项动作、保存路径链接。 */
    private fun showBundleAttachment(bundle: DebugResultBundle) {
        attachmentPanel.removeAll()
        val summary = JLabel(bundleSummaryText(bundle)).apply {
            font = metaFont
            foreground = SECONDARY_FOREGROUND
            toolTipText = "Collection of binary and file items"
        }
        bundleSummaryLabel = summary
        val savedPathHost = JPanel(BorderLayout()).apply { isOpaque = false }
        bundleSavedPathHost = savedPathHost

        val hasBinary = bundle.items.any { it is DebugBundleItem.Binary }
        val saveAll = JButton("Save All…")
        saveAll.isEnabled = hasBinary
        saveAll.toolTipText = if (hasBinary) {
            "Save all binary items to a folder"
        } else {
            "No binary items to save"
        }
        saveAll.addActionListener {
            // 已懒加载的条目会替换 currentBundle，点击时以最新的条目清单为准
            saveAllBundleItems(currentBundle ?: bundle, saveAll, savedPathHost)
        }
        bundleSaveAllButton = saveAll
        val headerActions = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            isOpaque = false
            add(saveAll)
        }
        val headerRow = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(2, 8, 4, 8)
            add(summary, BorderLayout.CENTER)
            add(headerActions, BorderLayout.EAST)
        }

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 8, 0, 0)
        }
        bundleActionsPanel = actions

        val combo = BundleItemCombo().apply {
            isFocusable = false
            font = metaFont
            renderer = BundleItemRenderer()
            isEnabled = bundle.items.isNotEmpty()
            val current = preferredSize
            preferredSize = Dimension(JBUI.scale(320), current.height)
            addItemListener { event ->
                if (event.stateChange == ItemEvent.SELECTED && !updatingBundleSelection) {
                    (event.item as? BundleItemChoice)?.let { selectBundleItem(it.item.index) }
                }
            }
        }
        updatingBundleSelection = true
        val model = DefaultComboBoxModel<BundleItemChoice>()
        bundle.items.forEach { model.addElement(BundleItemChoice(it, bundleItemLabel(it))) }
        combo.model = model
        if (model.size > 0) {
            combo.selectedIndex = 0
        }
        updatingBundleSelection = false
        bundleItemCombo = combo
        installBundlePopup(model)

        val selectorRow = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 8, 4, 8)
            add(combo, BorderLayout.WEST)
            add(actions, BorderLayout.CENTER)
        }
        val content = JPanel().apply {
            isOpaque = false
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(headerRow)
            add(selectorRow)
        }
        attachmentPanel.add(content, BorderLayout.NORTH)
        attachmentPanel.add(savedPathHost, BorderLayout.SOUTH)
        attachmentPanel.isVisible = true
        attachmentPanel.revalidate()
        attachmentPanel.repaint()
        headerPanel.revalidate()
        headerPanel.repaint()
    }

    /** 摘要行：条目数、跳过数与帧体里传输的二进制总大小。 */
    private fun bundleSummaryText(bundle: DebugResultBundle): String {
        val skipped = bundle.items.count { it is DebugBundleItem.Skipped }
        return buildString {
            append("Bundle · ")
                .append(bundle.items.size)
                .append(if (bundle.items.size == 1) " item" else " items")
            if (skipped > 0) {
                append(" (").append(skipped).append(" skipped)")
            }
            if (bundle.items.any { it is DebugBundleItem.Binary }) {
                append(" · ").append(formatSize(bundle.totalBytes))
            }
        }
    }

    /** 条目下拉的展示文案：序号、名称、类型与大小/路径状态。 */
    private fun bundleItemLabel(item: DebugBundleItem): String = when (item) {
        is DebugBundleItem.Binary ->
            "#${item.index}  ${item.name} · ${bundleTypeLabel(item)} · ${readableSize(binaryItemSize(item))}"

        is DebugBundleItem.File ->
            "#${item.index}  ${item.name} · File · ${readableSize(item.size)}" +
                if (item.exists) "" else " · missing"

        is DebugBundleItem.Skipped ->
            "#${item.index}  ${item.name} · ${bundleSkippedPrefix(item.reason)} · ${item.reason}"
    }

    /**
     * Skipped 条目的原因分类：预算/条目数限制属于“未加载”，
     * 读取异常与空元素才是传输过程中的“跳过”。
     */
    private fun bundleSkippedPrefix(reason: String): String = when {
        reason.startsWith("read failed") -> "Skipped"
        // 流已读取超预算：内容不完整且不可懒加载，按跳过展示
        reason == "read exceeded budget" -> "Skipped"
        reason == "null element" || reason == "cannot open stream" -> "Skipped"
        else -> "Not loaded"
    }

    private fun bundleItemTooltip(item: DebugBundleItem): String = when (item) {
        is DebugBundleItem.Binary ->
            "${item.name} · ${bundleTypeLabel(item)} · ${readableSize(binaryItemSize(item))}"

        is DebugBundleItem.File -> "${item.name} · ${item.path}"
        is DebugBundleItem.Skipped -> "${item.name} · ${bundleSkippedPrefix(item.reason)} · ${item.reason}"
    }

    /** Binary 条目的类型标签：按内容前缀探测，无法识别时回退 Binary。 */
    private fun bundleTypeLabel(item: DebugBundleItem.Binary): String =
        bundleItemType(item)?.label ?: "Binary"

    /**
     * 探测 Binary 条目的内容类型。
     *
     * 只复制并嗅探前 [DebugContentTypeDetector.SNIFF_BYTES] 字节，结果按条目身份缓存
     * （含 null 结果），刷新下拉与切换条目时不重复读取整块切片。
     */
    private fun bundleItemType(item: DebugBundleItem.Binary): DebugContentType? {
        if (bundleItemTypes.containsKey(item)) {
            return bundleItemTypes[item]
        }
        val prefix = item.prefix(DebugContentTypeDetector.SNIFF_BYTES)
        val detected = DebugContentTypeDetector.detectPrefix(
            prefix,
            truncated = item.length > prefix.size
        )
        bundleItemTypes[item] = detected
        return detected
    }

    private fun binaryItemSize(item: DebugBundleItem.Binary): Long =
        if (item.size >= 0) item.size else item.length.toLong()

    private fun readableSize(size: Long): String = if (size >= 0) formatSize(size) else "unknown"

    /** 切换当前条目：同步下拉与动作按钮，刷新正文预览与数据类型。 */
    private fun selectBundleItem(index: Int) {
        val bundle = currentBundle ?: return
        val item = bundle.items.firstOrNull { it.index == index } ?: return
        currentBundleItem = item
        val combo = bundleItemCombo
        if (combo != null) {
            val position = (0 until combo.itemCount)
                .firstOrNull { combo.getItemAt(it).item === item }
            if (position != null && combo.selectedIndex != position) {
                updatingBundleSelection = true
                combo.selectedIndex = position
                updatingBundleSelection = false
            }
            combo.toolTipText = bundleItemTooltip(item)
            syncBundlePopupSelection()
        }
        bundleSavedPathHost?.let { clearSavedPath(it) }
        refreshBundleItemActions(bundle, item)
        when (item) {
            is DebugBundleItem.Binary -> showBundleBinaryPreview(item)
            is DebugBundleItem.File -> showBundleFilePreview(item)
            is DebugBundleItem.Skipped -> showBundleSkippedPreview(item)
        }
        refreshKindControl()
        refreshMeta()
    }

    /** 清理附件条上的保存链接行，切换条目后不再显示上一个条目的保存路径。 */
    private fun clearSavedPath(host: JPanel) {
        if (host.componentCount == 0) {
            return
        }
        host.removeAll()
        host.revalidate()
        host.repaint()
    }

    /**
     * 逐项动作：Binary 提供 Save…，File 提供 Open / Show in Folder；
     * 可懒加载的 Skipped 入口是条目行首的刷新图标，这里不显示动作按钮。
     */
    private fun refreshBundleItemActions(bundle: DebugResultBundle, item: DebugBundleItem) {
        val actions = bundleActionsPanel ?: return
        actions.removeAll()
        when (item) {
            is DebugBundleItem.Binary -> {
                val save = JButton("Save…")
                save.addActionListener {
                    bundleSavedPathHost?.let { host ->
                        saveBundleItem(bundle, item, save, actions, host)
                    }
                }
                actions.add(save)
            }
    
            is DebugBundleItem.File -> {
                val file = File(item.path)
                val open = JButton("Open")
                open.addActionListener { openFile(file) }
                val folder = JButton("Show in Folder")
                folder.addActionListener { showInFolder(file) }
                actions.add(open)
                actions.add(folder)
            }
    
            is DebugBundleItem.Skipped -> Unit
        }
        actions.revalidate()
        actions.repaint()
    }
    
    /** 条目行首是否显示刷新加载图标：可懒加载的 Skipped 且当前结果带结果会话。 */
    private fun bundleItemLoadIconVisible(item: DebugBundleItem): Boolean =
        item is DebugBundleItem.Skipped && item.loadable && bundleItemLoader != null
    
    /** 条目此刻是否允许点击刷新图标加载：可懒加载且不在加载中。 */
    private fun canTriggerBundleItemLoad(item: DebugBundleItem): Boolean {
        val skipped = item as? DebugBundleItem.Skipped ?: return false
        return bundleItemLoadIconVisible(skipped) && skipped.index !in bundleLoadingIndexes
    }
    
    /** 鼠标移入行首刷新图标时切换小手光标，离开后恢复默认。 */
    private fun updateBundleLoadHoverCursor(combo: JComboBox<*>, x: Int) {
        val choice = combo.selectedItem as? BundleItemChoice
        val hover = choice != null && isBundleLoadIconHit(combo, x) &&
            canTriggerBundleItemLoad(choice.item)
        combo.cursor = if (hover) BUNDLE_LOAD_HAND_CURSOR else Cursor.getDefaultCursor()
    }
    
    /** 行首刷新图标点击：仅可懒加载且未在加载中的条目会发起请求。 */
    private fun triggerBundleItemLoad(item: DebugBundleItem): Boolean {
        val bundle = currentBundle ?: return false
        val skipped = item as? DebugBundleItem.Skipped ?: return false
        if (!canTriggerBundleItemLoad(skipped)) {
            return false
        }
        requestBundleItemLoad(bundle, skipped)
        return true
    }
    
    /** 行首刷新图标的命中区：从当前值区域左缘起，宽度为固定值。 */
    private fun isBundleLoadIconHit(combo: JComboBox<*>, x: Int): Boolean {
        val contentLeft = combo.insets.left
        return x >= contentLeft && x < contentLeft + JBUI.scale(BUNDLE_LOAD_ICON_HIT_WIDTH)
    }
    
    /** 刷新条目行首的加载图标：折叠显示与弹出列表同步重绘。 */
    private fun refreshBundleLoadIcons() {
        bundleItemCombo?.repaint()
        bundlePopupList?.repaint()
    }
    
    /**
     * 条目弹出层的内容容器。
     *
     * 弹层不走 [JPopupMenu.show]（会注册 MenuSelectionManager 选中路径，
     * 导致 IDEA 事件队列吞掉鼠标滚轮事件），而是作为普通 Popup 的内容组件展示；
     * [JPopupMenu] 默认按内部弹窗句柄判断可见性，这里改为跟随外部 Popup 句柄。
     */
    private inner class BundlePopupMenu : JPopupMenu() {
        override fun isVisible(): Boolean = bundlePopupWindow != null || super.isVisible()
    }

    /**
     * 创建条目弹出列表与弹出容器。
     *
     * 不再使用 JComboBox 的平台弹层：平台弹层在点击条目后会立即收起，
     * 无法连续切换/加载；这里改为自定义 JPopupMenu 托管列表，点击条目只切换，
     * 指针离开弹出列表与触发下拉框后由 [bundlePopupExitTimer] 自动收起。
     * 弹出层通过普通 Popup 承载，避免菜单路径拦截鼠标滚轮事件。
     */
    private fun installBundlePopup(model: DefaultComboBoxModel<BundleItemChoice>) {
        hideBundlePopup()
        val popupList = JList<BundleItemChoice>(model).apply {
            cellRenderer = BundleItemRenderer()
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            isFocusable = false
            font = metaFont
        }
        popupList.fixedCellHeight = bundlePopupRowHeight(popupList, model)
        attachBundlePopupLoadListener(popupList)
        val scroll = JBScrollPane(popupList).apply {
            border = JBUI.Borders.empty()
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            viewport.background = popupList.background
        }
        val popup = BundlePopupMenu().apply {
            layout = BorderLayout()
            background = popupList.background
            add(scroll, BorderLayout.CENTER)
        }
        bundlePopupList = popupList
        bundlePopupScroll = scroll
        bundlePopup = popup
    }
    
    /** 弹出列表行高：取渲染行首选高度，保证滚动与可见行数计算一致。 */
    private fun bundlePopupRowHeight(
        list: JList<BundleItemChoice>,
        model: DefaultComboBoxModel<BundleItemChoice>
    ): Int {
        val fallback = JBUI.scale(24)
        if (model.size == 0) {
            return fallback
        }
        @Suppress("UNCHECKED_CAST")
        val renderer = list.cellRenderer as? ListCellRenderer<BundleItemChoice> ?: return fallback
        val sample = renderer.getListCellRendererComponent(list, model.getElementAt(0), 0, false, false)
        return sample.preferredSize.height.coerceAtLeast(JBUI.scale(18))
    }
    
    /** 弹出列表中坐标命中的行号：未命中任何行时返回 null。 */
    private fun bundlePopupRowAt(list: JList<*>, point: Point): Int? {
        val index = list.locationToIndex(point)
        if (index < 0) {
            return null
        }
        val bounds = list.getCellBounds(index, index) ?: return null
        return if (bounds.contains(point)) index else null
    }
    
    /** 弹出列表行内是否点在行首刷新图标的命中区。 */
    private fun isBundlePopupLoadIconHit(list: JList<*>, index: Int, point: Point): Boolean {
        val bounds = list.getCellBounds(index, index) ?: return false
        return point.x < bounds.x + JBUI.scale(BUNDLE_LOAD_ICON_HIT_WIDTH)
    }
    
    /** 给弹出列表安装点击与悬停监听：点击只切换条目/触发加载，不主动收起弹出层。 */
    private fun attachBundlePopupLoadListener(list: JList<BundleItemChoice>) {
        val listener = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(e)) {
                    return
                }
                val position = bundlePopupRowAt(list, e.point) ?: return
                val choice = list.model.getElementAt(position)
                val iconHit = isBundlePopupLoadIconHit(list, position, e.point)
                selectBundleChoice(position)
                if (iconHit) {
                    triggerBundleItemLoad(choice.item)
                }
            }
    
            override fun mouseMoved(e: MouseEvent) {
                val position = bundlePopupRowAt(list, e.point)
                val hover = position != null &&
                    isBundlePopupLoadIconHit(list, position, e.point) &&
                    canTriggerBundleItemLoad(list.model.getElementAt(position).item)
                list.cursor = if (hover) BUNDLE_LOAD_HAND_CURSOR else Cursor.getDefaultCursor()
            }
    
            override fun mouseExited(e: MouseEvent) {
                list.cursor = Cursor.getDefaultCursor()
            }
        }
        list.addMouseListener(listener)
        list.addMouseMotionListener(listener)
    }
    
    /** 弹出列表中选中一行：同步下拉框当前项并刷新预览，弹出层保持打开。 */
    private fun selectBundleChoice(position: Int) {
        val combo = bundleItemCombo ?: return
        if (position !in 0 until combo.itemCount) {
            return
        }
        val list = bundlePopupList
        if (list != null && list.selectedIndex != position) {
            list.selectedIndex = position
        }
        if (combo.selectedIndex != position) {
            combo.selectedIndex = position
        } else {
            syncBundlePopupSelection()
        }
    }
    
    /** 同步弹出列表的选中行与下拉框当前项。 */
    private fun syncBundlePopupSelection() {
        val combo = bundleItemCombo ?: return
        val list = bundlePopupList ?: return
        val position = combo.selectedIndex
        if (position in 0 until list.model.size && list.selectedIndex != position) {
            list.selectedIndex = position
        }
    }
    
    /** 切换自建条目弹出层：已展开时收起，未展开时显示。 */
    private fun toggleBundlePopup() {
        if (bundlePopupWindow != null) {
            hideBundlePopup()
        } else {
            showBundlePopup()
        }
    }

    /** 显示自定义条目弹出层：宽度对齐下拉框、默认最多 18 行，点击条目不会收起。 */
    private fun showBundlePopup() {
        val combo = bundleItemCombo ?: return
        val popup = bundlePopup ?: return
        val scroll = bundlePopupScroll ?: return
        val list = bundlePopupList ?: return
        if (!combo.isShowing || combo.itemCount == 0) {
            return
        }
        syncBundlePopupSelection()
        val rowHeight = list.fixedCellHeight.takeIf { it > 0 }
            ?: bundlePopupRowHeight(
                list,
                combo.model as? DefaultComboBoxModel<BundleItemChoice> ?: return
            )
        val rows = bundlePopupVisibleRows(
            combo.itemCount,
            BUNDLE_POPUP_MAX_ROWS,
            rowHeight,
            bundlePopupScreenAvailableHeight(combo)
        )
        val popupWidth = combo.width.takeIf { it > 0 } ?: combo.preferredSize.width
        val insets = popup.insets
        scroll.preferredSize = Dimension(
            (popupWidth - insets.left - insets.right).coerceAtLeast(1),
            rowHeight * rows
        )
        popup.revalidate()
        if (bundlePopupWindow == null) {
            val origin = runCatching { combo.locationOnScreen }.getOrNull() ?: return
            val offsetY = combo.height.takeIf { it > 0 } ?: combo.preferredSize.height
            val window = PopupFactory.getSharedInstance()
                .getPopup(combo, popup, origin.x, origin.y + offsetY)
            bundlePopupWindow = window
            window.show()
        }
        startBundlePopupExitWatcher()
    }

    /** 当前屏幕可用于弹出列表的高度（去掉上下留白）；读取不到时返回 null 不限制。 */
    private fun bundlePopupScreenAvailableHeight(combo: JComboBox<*>): Int? {
        val screen = runCatching { combo.graphicsConfiguration?.bounds }.getOrNull() ?: return null
        val margin = JBUI.scale(BUNDLE_POPUP_SCREEN_MARGIN)
        return (screen.height - margin * 2).coerceAtLeast(1)
    }
    
    /** 收起条目弹出层并停止鼠标移出监听。 */
    private fun hideBundlePopup() {
        stopBundlePopupExitWatcher()
        val window = bundlePopupWindow
        bundlePopupWindow = null
        if (window != null) {
            window.hide()
        }
        bundlePopupList?.cursor = Cursor.getDefaultCursor()
    }
    
    /** 监视指针是否离开弹出列表与触发下拉框：离开后自动收起弹出层。 */
    private fun startBundlePopupExitWatcher() {
        stopBundlePopupExitWatcher()
        val timer = Timer(BUNDLE_POPUP_EXIT_CHECK_MILLIS) { _ ->
            val popup = bundlePopup
            if (popup == null || bundlePopupWindow == null) {
                stopBundlePopupExitWatcher()
            } else if (!bundlePointerInsidePopupOrCombo(popup, bundleItemCombo)) {
                hideBundlePopup()
            }
        }
        timer.isRepeats = true
        bundlePopupExitTimer = timer
        timer.start()
    }
    
    private fun stopBundlePopupExitWatcher() {
        bundlePopupExitTimer?.stop()
        bundlePopupExitTimer = null
    }
    
    /** 指针仍在弹出列表或触发下拉框内时保持打开；读取不到指针信息时不主动收起。 */
    private fun bundlePointerInsidePopupOrCombo(popup: JPopupMenu, combo: Component?): Boolean {
        val pointer = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull() ?: return true
        val popupBounds = runCatching {
            Rectangle(popup.locationOnScreen, popup.size)
        }.getOrNull() ?: return true
        val comboBounds = combo?.let { component ->
            runCatching {
                component.takeIf { it.isShowing }?.let { Rectangle(it.locationOnScreen, it.size) }
            }.getOrNull()
        }
        return bundlePopupPointerInside(pointer, popupBounds, comboBounds)
    }
    
    /**
     * 在当前结果会话中按需加载指定条目。
     *
     * 加载在后台线程执行（网络请求 + 流读取），成功后用 Binary 条目替换原
     * Skipped 条目并刷新下拉、摘要与预览；结果被替换后旧回调直接丢弃。
     */
    private fun requestBundleItemLoad(bundle: DebugResultBundle, item: DebugBundleItem.Skipped) {
        val loader = bundleItemLoader ?: return
        if (!item.loadable || item.index in bundleLoadingIndexes) {
            return
        }
        bundleLoadingIndexes.add(item.index)
        refreshBundleLoadIcons()
        val generation = bundleLoadGeneration
        AppExecutorUtil.getAppExecutorService().execute {
            val result = runCatching { loader.load(item.index) }
            ApplicationManager.getApplication().invokeLater {
                if (disposed || generation != bundleLoadGeneration || currentBundle !== bundle) {
                    return@invokeLater
                }
                bundleLoadingIndexes.remove(item.index)
                refreshBundleLoadIcons()
                result.fold(
                    onSuccess = { bytes -> applyLoadedBundleItem(bundle, item, bytes) },
                    onFailure = { error -> handleBundleLoadFailure(bundle, item, error) }
                )
            }
        }
    }

    /**
     * 加载成功：把 Skipped 条目替换成 Binary，更新摘要与 Save All 状态，
     * 下拉项标签同步为 Binary 标签，并重新选中该条目展示加载后的内容。
     */
    private fun applyLoadedBundleItem(
        bundle: DebugResultBundle,
        item: DebugBundleItem.Skipped,
        bytes: ByteArray
    ) {
        val position = bundle.items.indexOfFirst { it.index == item.index }
        if (position < 0) {
            return
        }
        val loaded = DebugBundleItem.Binary(
            index = item.index,
            name = item.name,
            size = bytes.size.toLong(),
            body = bytes,
            offset = 0,
            length = bytes.size
        )
        val items = bundle.items.toMutableList()
        items[position] = loaded
        val updated = DebugResultBundle(
            items = items,
            totalBytes = bundle.totalBytes + bytes.size,
            omittedCount = (bundle.omittedCount - 1).coerceAtLeast(0)
        )
        currentBundle = updated
        replaceBundleChoice(loaded)
        bundleSummaryLabel?.text = bundleSummaryText(updated)
        val hasBinary = updated.items.any { it is DebugBundleItem.Binary }
        bundleSaveAllButton?.let { button ->
            button.isEnabled = hasBinary
            button.toolTipText = if (hasBinary) {
                "Save all binary items to a folder"
            } else {
                "No binary items to save"
            }
        }
        selectBundleItem(item.index)
    }

    /** 用替换后的条目更新下拉模型中的对应项，保持原选中位置不变。 */
    private fun replaceBundleChoice(item: DebugBundleItem) {
        val combo = bundleItemCombo ?: return
        val position = (0 until combo.itemCount)
            .firstOrNull { combo.getItemAt(it).item.index == item.index } ?: return
        val selected = combo.selectedIndex
        updatingBundleSelection = true
        try {
            combo.removeItemAt(position)
            combo.insertItemAt(BundleItemChoice(item, bundleItemLabel(item)), position)
            if (selected in 0 until combo.itemCount) {
                combo.selectedIndex = selected
            }
        } finally {
            updatingBundleSelection = false
        }
        syncBundlePopupSelection()
    }

    /** 加载失败：保留 Skipped 条目并恢复行首刷新图标，切到该条目展示失败原因。 */
    private fun handleBundleLoadFailure(
        bundle: DebugResultBundle,
        item: DebugBundleItem.Skipped,
        error: Throwable
    ) {
        if (currentBundle !== bundle) {
            return
        }
        selectBundleItem(item.index)
        prepareNonTextPreview(KIND_SKIPPED)
        showMessageCard("Cannot load item #${item.index}: ${errorMessageOf(error)}")
        refreshKindControl()
        refreshMeta()
    }

    /** Binary 条目预览：文本进入主编辑器并自动识别格式，图片走缩放卡片，其余提示保存查看。 */
    private fun showBundleBinaryPreview(item: DebugBundleItem.Binary) {
        currentBinary = null
        currentFile = null
        filePreviewKey = null
        fileLoadGeneration++
        val detected = bundleItemType(item)
        detectedBinaryType = detected
        // 内容能识别时以内容格式为准；无法识别时才回退到条目名后缀。
        fileExtensionHint = detected?.extension
            ?: item.name.substringAfterLast('.', "").takeIf { it.isNotBlank() }
        when (val content = classifyBytes(item.bytes())) {
            is ByteContent.Text -> showTextPreview(content.text, KIND_BINARY)
            is ByteContent.Image -> {
                prepareNonTextPreview(KIND_BINARY)
                showImageCard(content.image)
            }

            ByteContent.Unsupported -> {
                prepareNonTextPreview(KIND_BINARY)
                showMessageCard(
                    "No built-in preview for this binary content. Use Save… to save it locally."
                )
            }

            ByteContent.Empty -> {
                prepareNonTextPreview(KIND_BINARY)
                showMessageCard("The binary item is empty.")
            }
        }
    }

    /** File 条目预览：路径与单值 File 结果一致，由 IDE 端同机读取内容。 */
    private fun showBundleFilePreview(item: DebugBundleItem.File) {
        currentBinary = null
        currentFile = null
        detectedBinaryType = null
        fileExtensionHint = item.path.substringAfterLast('.', "").takeIf { it.isNotBlank() }
            ?: item.name.substringAfterLast('.', "").takeIf { it.isNotBlank() }
        startFilePreview(File(item.path), item.exists, KIND_FILE, item, item.path)
    }

    /** 未传输条目：预算/条目数限制说明未加载，读取异常说明被跳过。 */
    private fun showBundleSkippedPreview(item: DebugBundleItem.Skipped) {
        currentBinary = null
        currentFile = null
        filePreviewKey = null
        fileLoadGeneration++
        fileExtensionHint = null
        detectedBinaryType = null
        prepareNonTextPreview(KIND_SKIPPED)
        showMessageCard(
            if (bundleSkippedPrefix(item.reason) == "Not loaded") {
                "Item not loaded: ${item.reason}"
            } else {
                "Item skipped: ${item.reason}"
            }
        )
    }

    private fun clearAttachment() {
        hideBundlePopup()
        bundleSummaryLabel = null
        binarySummaryLabel = null
        detectedBinaryType = null
        bundleItemTypes.clear()
        bundleItemCombo = null
        bundlePopupList = null
        bundlePopup = null
        bundlePopupScroll = null
        bundleActionsPanel = null
        bundleSavedPathHost = null
        bundleSaveAllButton = null
        updatingBundleSelection = false
        // 新结果/清空时丢弃旧的加载器与后台回调
        bundleItemLoader = null
        bundleLoadingIndexes.clear()
        bundleLoadGeneration++
        if (!attachmentPanel.isVisible && attachmentPanel.componentCount == 0) {
            return
        }
        attachmentPanel.removeAll()
        attachmentPanel.isVisible = false
        attachmentPanel.revalidate()
        attachmentPanel.repaint()
        headerPanel.revalidate()
        headerPanel.repaint()
    }

    /** 字节内容分类：PDF/Office 等已知文档优先判定不可渲染，其次图片、UTF-8 文本。 */
    private fun classifyBytes(bytes: ByteArray): ByteContent {
        if (bytes.isEmpty()) {
            return ByteContent.Empty
        }
        if (isKnownBinaryDocument(bytes)) {
            return ByteContent.Unsupported
        }
        imageOf(bytes)?.let { return ByteContent.Image(it) }
        decodeText(bytes)?.let { return ByteContent.Text(it) }
        return ByteContent.Unsupported
    }

    /** PDF / ZIP(docx/xlsx/pptx) / OLE(doc/xls/ppt) 等无法内嵌渲染的文件格式。 */
    private fun isKnownBinaryDocument(bytes: ByteArray): Boolean {
        fun startsWith(vararg prefix: Int): Boolean {
            if (bytes.size < prefix.size) {
                return false
            }
            return prefix.indices.all { (bytes[it].toInt() and 0xFF) == prefix[it] }
        }
        return startsWith(0x25, 0x50, 0x44, 0x46) || // %PDF
            startsWith(0x50, 0x4B, 0x03, 0x04) || // ZIP: docx/xlsx/pptx
            startsWith(0xD0, 0xCF, 0x11, 0xE0) // OLE: doc/xls/ppt
    }

    private sealed interface ByteContent {
        object Empty : ByteContent
        data class Text(val text: String) : ByteContent
        data class Image(val image: BufferedImage) : ByteContent
        object Unsupported : ByteContent
    }

    /**
     * 保存二进制结果到本地：文件对话框确定路径后后台写入，按钮旁显示旋转动画；
     * 完成后把保存路径作为可点击链接显示在 Result 顶部。
     */
    private fun saveBinary(
        result: DebugBinaryResult,
        saveButton: JButton,
        actions: JPanel,
        savedPathHost: JPanel
    ) {
        val bytes = result.content
        saveBytesWithDialog(
            bytes = bytes,
            suggestedName = saveFileName(null, bytes),
            dialogTitle = "Save Binary Result",
            dialogDescription = "Save the binary result to a local file",
            errorPrefix = "Cannot save the result",
            saveButton = saveButton,
            actions = actions,
            savedPathHost = savedPathHost,
            isCurrent = { currentBinary === result }
        )
    }

    /** 保存当前选中的 Bundle 二进制条目：与单值 Binary 相同的对话框、写盘与路径反馈。 */
    private fun saveBundleItem(
        bundle: DebugResultBundle,
        item: DebugBundleItem.Binary,
        saveButton: JButton,
        actions: JPanel,
        savedPathHost: JPanel
    ) {
        val bytes = item.bytes()
        saveBytesWithDialog(
            bytes = bytes,
            suggestedName = saveFileName(item.name, bytes),
            dialogTitle = "Save Bundle Item",
            dialogDescription = "Save the bundle item to a local file",
            errorPrefix = "Cannot save the bundle item",
            saveButton = saveButton,
            actions = actions,
            savedPathHost = savedPathHost,
            isCurrent = { currentBundle === bundle && currentBundleItem === item }
        )
    }

    /**
     * Save All：选择目标文件夹后把全部 Binary 条目写到该目录。
     *
     * File 条目本身已在本机，由 Open / Show in Folder 处理，不参与保存。
     */
    private fun saveAllBundleItems(
        bundle: DebugResultBundle,
        saveAllButton: JButton,
        savedPathHost: JPanel
    ) {
        val binaries = bundle.items.filterIsInstance<DebugBundleItem.Binary>()
        if (binaries.isEmpty()) {
            return
        }
        val descriptor = FileChooserDescriptor(false, true, false, false, false, false)
            .withTitle("Save All Bundle Items")
            .withDescription("Choose a folder for the binary items")
        val selected = FileChooserFactory.getInstance()
            .createFileChooser(descriptor, project, null)
            .choose(project)
            .firstOrNull() ?: return
        saveAllBundleItemsToDirectory(bundle, binaries, File(selected.path), saveAllButton, savedPathHost)
    }

    /** Save All 的异步执行：写盘后恢复按钮状态，展示保存链接与失败明细。 */
    private fun saveAllBundleItemsToDirectory(
        bundle: DebugResultBundle,
        binaries: List<DebugBundleItem.Binary>,
        directory: File,
        saveAllButton: JButton,
        savedPathHost: JPanel
    ) {
        saveAllButton.isEnabled = false
        saveAllButton.text = "Saving…"
        val actions = saveAllButton.parent as? JPanel
        val spinner = AsyncProcessIcon("Saving bundle items")
        actions?.add(spinner, 0)
        actions?.revalidate()
        actions?.repaint()
        spinner.resume()

        AppExecutorUtil.getAppExecutorService().execute {
            val startedAt = System.currentTimeMillis()
            val result = runCatching { writeBundleItems(binaries, directory) }
                .getOrElse { error ->
                    BundleWriteResult(
                        emptyList(),
                        listOf(error.message ?: error.javaClass.name)
                    )
                }
            // 与单项保存一致：保留最短反馈时间，避免状态一闪而过
            val remaining = MIN_SAVE_FEEDBACK_MS - (System.currentTimeMillis() - startedAt)
            if (remaining > 0) {
                try {
                    Thread.sleep(remaining)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            ApplicationManager.getApplication().invokeLater {
                spinner.suspend()
                actions?.remove(spinner)
                spinner.dispose()
                saveAllButton.text = "Save All…"
                saveAllButton.isEnabled = currentBundle === bundle &&
                    bundle.items.any { it is DebugBundleItem.Binary }
                actions?.revalidate()
                actions?.repaint()
                if (disposed) {
                    return@invokeLater
                }
                if (result.failures.isNotEmpty()) {
                    Messages.showErrorDialog(
                        project,
                        "Some bundle items could not be saved:\n" +
                            result.failures.joinToString("\n"),
                        "Save All Bundle Items"
                    )
                }
                if (currentBundle !== bundle) {
                    return@invokeLater
                }
                if (result.files.isNotEmpty()) {
                    val count = result.files.size
                    showSavedLink(
                        savedPathHost,
                        "Saved $count ${if (count == 1) "item" else "items"} to: ${directory.absolutePath}",
                        directory
                    )
                }
            }
        }
    }

    /**
     * 保存二进制内容：文件对话框确定路径后后台写入，按钮旁显示旋转动画；
     * 完成后把保存路径作为可点击链接显示在 Result 顶部。
     */
    private fun saveBytesWithDialog(
        bytes: ByteArray,
        suggestedName: String,
        dialogTitle: String,
        dialogDescription: String,
        errorPrefix: String,
        saveButton: JButton,
        actions: JPanel,
        savedPathHost: JPanel,
        isCurrent: () -> Boolean
    ) {
        val descriptor = FileSaverDescriptor(dialogTitle, dialogDescription)
        val dialog = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
        val wrapper = dialog.save(suggestedName) ?: return
        val target = wrapper.file

        saveButton.isEnabled = false
        saveButton.text = "Saving…"
        val spinner = AsyncProcessIcon("Saving result")
        actions.add(spinner, 0)
        actions.revalidate()
        actions.repaint()
        spinner.resume()

        AppExecutorUtil.getAppExecutorService().execute {
            val startedAt = System.currentTimeMillis()
            val error = writeBytes(target, bytes)
            // 小文件写入几乎瞬间完成；保留最短反馈时间，让动画和完成状态可见
            val remaining = MIN_SAVE_FEEDBACK_MS - (System.currentTimeMillis() - startedAt)
            if (remaining > 0) {
                try {
                    Thread.sleep(remaining)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            ApplicationManager.getApplication().invokeLater {
                spinner.suspend()
                actions.remove(spinner)
                spinner.dispose()
                saveButton.text = "Save…"
                saveButton.isEnabled = true
                actions.revalidate()
                actions.repaint()
                if (disposed) {
                    return@invokeLater
                }
                if (error != null) {
                    Messages.showErrorDialog(
                        project,
                        "$errorPrefix: ${error.message}",
                        dialogTitle
                    )
                    return@invokeLater
                }
                // 结果已被新的结果替换时，不再往旧卡片上追加路径
                if (!isCurrent()) {
                    return@invokeLater
                }
                showSavedPath(savedPathHost, target)
            }
        }
    }

    /** 写盘失败时返回异常，由调用方统一弹窗。 */
    private fun writeBytes(target: File, bytes: ByteArray): Throwable? =
        runCatching { Files.write(target.toPath(), bytes) }.exceptionOrNull()

    /** Save All 的执行结果：[files] 是成功写出的文件，[failures] 是逐项失败说明。 */
    private data class BundleWriteResult(
        val files: List<File>,
        val failures: List<String>
    )

    /** 逐项写出 Binary 条目；目录与条目重名都自动追加 -1 / -2 后缀，不覆盖已有文件。 */
    private fun writeBundleItems(
        items: List<DebugBundleItem.Binary>,
        directory: File
    ): BundleWriteResult {
        if (!directory.exists() && !directory.mkdirs()) {
            return BundleWriteResult(emptyList(), listOf("Cannot create folder ${directory.absolutePath}"))
        }
        if (!directory.isDirectory) {
            return BundleWriteResult(emptyList(), listOf("Not a folder: ${directory.absolutePath}"))
        }
        val usedNames = HashSet<String>()
        directory.listFiles()?.forEach { usedNames.add(it.name.lowercase(Locale.ROOT)) }
        val files = ArrayList<File>()
        val failures = ArrayList<String>()
        for (item in items) {
            val bytes = item.bytes()
            val name = uniqueBundleFileName(saveFileName(item.name, bytes), usedNames)
            val target = File(directory, name)
            val error = writeBytes(target, bytes)
            if (error == null) {
                files.add(target)
            } else {
                failures.add("${item.name}: ${error.message ?: error.javaClass.name}")
            }
        }
        return BundleWriteResult(files, failures)
    }

    /**
     * Binary 与 Bundle 保存的统一命名入口。
     *
     * 有可用名称时以内容类型为准：已有扩展名与探测结果冲突就换成探测出的扩展名
     * （如 `photo.jpg` 实为 PNG 时保存为 `photo.png`）。同族后缀（`jpeg`/`jpg`、
     * `docx` 与 zip、带 XML 声明的 `xhtml`）不算冲突；`txt` 是文本探测的兜底结果，
     * 名称声明的是自定义文本后缀（如 `.md`、`.log`、`.conf`、`.props`）时保留原名，
     * 声明的是结构化文本格式（`.json`、`.html`、`.yaml`、`.properties` 等）或明确
     * 二进制格式时仍改成 `.txt`；但内容符合声明格式的 YAML / Properties（单行或多行
     * 映射、列表项、流式序列、`a=1`/`a: 1`/`a 1` entry、续行以及纯注释/空白）
     * 会被文本探测降级为普通文本，此时保留声明的格式后缀；`.properties` 的多行
     * `key: value` 被 YAML 探测抢先时同样按声明格式保留。规范 `.properties` 与别名
     * `.props`/`.ini`/`.cfg`/`.conf` 策略不同：后者按自定义文本后缀处理，普通文本内容
     * 仍保留原名。像 `report.2026`
     * 这种版本号后缀不算扩展名，会补上探测出的 `.json` 等后缀；内容无法识别时保留
     * 原名；只有前导点、没有扩展名的隐藏文件（如 `.env`）始终保留原名。识别出内容
     * 类型时会剥离 `.bak`/`.tmp`/`.crdownload` 等临时后缀，避免产生 `page.html.html`；
     * 剥离后会变成隐藏点文件（如 `.env.bak` → `.env`、`.config.json.bak` →
     * `.config.json`）时保留原备份名。
     *
     * 没有名称（单值 Binary）或名称是 `[index]` 占位名时，回退
     * `debug-result.<探测扩展名|bin>`；单值保存与 Bundle 保存必须走同一规则。
     */
    private fun saveFileName(name: String?, bytes: ByteArray): String {
        val type = DebugContentTypeDetector.detect(bytes)
        val sanitized = name?.let { sanitizeFileName(it) }
            ?: return defaultBinaryFileName(type)
        if (isHiddenFileName(sanitized)) {
            return sanitized
        }
        if (type == null) {
            return sanitized
        }
        // 先剥离备份/下载临时后缀，后续冲突判定与改写都基于真实名称；
        // 剥离后会变成隐藏点文件（如 `.env.bak`、`.config.json.bak`）时保留原备份名
        val candidate = stripTransientSuffixes(sanitized) ?: return sanitized
        if (!hasExtension(candidate)) {
            return truncateFileName("$candidate.${type.extension}", MAX_BUNDLE_FILE_NAME)
        }
        val current = candidate.substringAfterLast('.')
        val extension = current.lowercase(Locale.ROOT)
        if (isCompatibleExtension(current, type.extension)) {
            return candidate
        }
        // 普通文本只覆盖结构化文本或明确二进制格式的名称：`.md`、`.log`、`.conf`
        // 这类自定义文本后缀不算与内容冲突。
        if (type.extension == "txt" &&
            extension !in BINARY_FILE_EXTENSIONS &&
            extension !in STRUCTURED_TEXT_FILE_EXTENSIONS
        ) {
            return candidate
        }
        // 声明为规范结构化文本后缀且内容符合该格式时保留名称：单行/多行 YAML 与
        // Properties 会被文本探测降级为 txt，`.properties` 的多行 `key: value`
        // 也可能被 YAML 探测抢先。
        if (extension in DECLARED_STRUCTURED_TEXT_EXTENSIONS &&
            (type.extension == "txt" ||
                (extension == "properties" && type.extension == "yaml"))
        ) {
            val text = DebugContentTypeDetector.textPrefixOf(bytes)
            if (text != null &&
                DebugTextFormatDetector.looksLikeDeclaredStructuredText(extension, text)
            ) {
                return candidate
            }
        }
        val stem = candidate.substringBeforeLast('.')
        return truncateFileName("$stem.${type.extension}", MAX_BUNDLE_FILE_NAME)
    }

    /**
     * 循环剥离末尾的备份/下载临时后缀；整体只有临时后缀时保持原样。
     * 剥离后会变成隐藏点文件（如 `.env.bak` → `.env`、`.config.json.bak` →
     * `.config.json`）时返回 null，由调用方保留原备份名，避免把配置备份直接保存成
     * 隐藏原文件。
     */
    private fun stripTransientSuffixes(name: String): String? {
        var current = name
        while (true) {
            val dot = current.lastIndexOf('.')
            if (dot <= 0) {
                return current
            }
            val suffix = current.substring(dot + 1).lowercase(Locale.ROOT)
            if (suffix !in TRANSIENT_FILE_SUFFIXES) {
                return current
            }
            val base = current.substring(0, dot)
            if (base.isEmpty() || base == "." || base == "..") {
                return current
            }
            if (base.startsWith(".")) {
                return null
            }
            current = base
        }
    }

    /**
     * 已有扩展名与探测类型是否同族：别名后缀，或探测结果本身是更粗的容器格式。
     * 双向检查同族，避免探测器以后改用别名输出时把 `photo.jpg` 反向改成 `photo.jpeg`。
     */
    private fun isCompatibleExtension(current: String, detected: String): Boolean {
        val name = current.lowercase(Locale.ROOT)
        val type = detected.lowercase(Locale.ROOT)
        return name == type ||
            name in EXTENSION_FAMILIES[type].orEmpty() ||
            type in EXTENSION_FAMILIES[name].orEmpty()
    }

    /**
     * `.env` 这类只有前导点的隐藏文件没有扩展名，用 content-first 命名时不应强行补 `.txt`。
     * 带内部点的点文件（如 `.config.json`）仍按带扩展名的名称参与内容冲突判定；
     * 备份名剥离时会保护所有前导点名称（见 [stripTransientSuffixes]）。
     */
    private fun isHiddenFileName(name: String): Boolean =
        name.startsWith(".") && name.indexOf('.', 1) < 0

    /**
     * 文件名是否已带可信扩展名：已知扩展名，或以字母开头的普通短后缀。
     * 这样 `report.2026`、`v1.2` 不会被误认为已有扩展名。
     */
    private fun hasExtension(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) {
            return false
        }
        val extension = name.substring(dot + 1)
        return extension.lowercase(Locale.ROOT) in KNOWN_FILE_EXTENSIONS ||
            PLAUSIBLE_FILE_EXTENSION.matches(extension)
    }

    /**
     * 清洗单个文件名片段：只保留最后一段路径，替换 Windows 非法字符并去掉尾部点号；
     * 空名、`.`、`..` 与 `[index]` 占位名返回 null。
     */
    private fun sanitizeFileName(raw: String): String? {
        val base = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        if (base.isEmpty() || base == "." || base == ".." || BARE_INDEX_NAME.matches(base)) {
            return null
        }
        var cleaned = buildString {
            for (ch in base) {
                append(
                    if (ch in INVALID_FILE_NAME_CHARS || ch.code < 0x20 || ch.code == 0x7F) '_' else ch
                )
            }
        }.trimEnd('.')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") {
            return null
        }
        val stem = cleaned.substringBefore('.').trim().uppercase(Locale.ROOT)
        if (stem in WINDOWS_RESERVED_FILE_NAMES) {
            cleaned = "_$cleaned"
        }
        return truncateFileName(cleaned, MAX_BUNDLE_FILE_NAME)
    }

    /** 超长文件名截断：同时限制字符数与 UTF-8 字节数，并保留扩展名。 */
    private fun truncateFileName(name: String, maxLength: Int): String {
        if (name.length <= maxLength &&
            name.toByteArray(StandardCharsets.UTF_8).size <= MAX_BUNDLE_FILE_NAME_BYTES
        ) {
            return name
        }
        val dot = name.lastIndexOf('.')
        val extension = if (dot > 0) name.substring(dot).takeIf { it.length <= 16 } else null
        val ext = extension ?: ""
        val base = if (extension != null) name.substring(0, dot) else name
        val maxBaseChars = (maxLength - ext.length).coerceAtLeast(1)
        val maxBaseBytes = (MAX_BUNDLE_FILE_NAME_BYTES -
            ext.toByteArray(StandardCharsets.UTF_8).size).coerceAtLeast(1)
        return truncateUtf8(base, maxBaseChars, maxBaseBytes) + ext
    }

    /** 按 UTF-16 字符数与 UTF-8 字节数截断，避免拆开代理对或多字节字符。 */
    private fun truncateUtf8(value: String, maxChars: Int, maxBytes: Int): String {
        var chars = 0
        var bytes = 0
        var index = 0
        while (index < value.length && chars < maxChars) {
            val codePoint = value.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            if (chars + charCount > maxChars) {
                break
            }
            val byteCount = String(Character.toChars(codePoint))
                .toByteArray(StandardCharsets.UTF_8).size
            if (bytes + byteCount > maxBytes) {
                break
            }
            chars += charCount
            bytes += byteCount
            index += charCount
        }
        return value.substring(0, index)
    }

    /** 目录内文件名去重：冲突时在扩展名前追加 -1、-2 …；[used] 用小写名适配大小写不敏感文件系统。 */
    private fun uniqueBundleFileName(desired: String, used: MutableSet<String>): String {
        val dot = desired.lastIndexOf('.')
        val base = if (dot > 0) desired.substring(0, dot) else desired
        val extension = if (dot > 0) desired.substring(dot) else ""
        var suffix = 0
        while (true) {
            val suffixText = if (suffix == 0) "" else "-$suffix"
            val candidate = fitBundleFileName(base, suffixText, extension)
            if (used.add(candidate.lowercase(Locale.ROOT))) {
                return candidate
            }
            suffix++
        }
    }

    /** 先为 -N 后缀预留空间再截断，避免追加后缀后重新超过长度上限。 */
    private fun fitBundleFileName(base: String, suffix: String, extension: String): String {
        val maxChars = (MAX_BUNDLE_FILE_NAME - extension.length - suffix.length).coerceAtLeast(1)
        val maxBytes = (MAX_BUNDLE_FILE_NAME_BYTES -
            extension.toByteArray(StandardCharsets.UTF_8).size -
            suffix.toByteArray(StandardCharsets.UTF_8).size).coerceAtLeast(1)
        return truncateUtf8(base, maxChars, maxBytes) + suffix + extension
    }

    /** 保存完成后的路径链接：点击直接打开保存的文件。 */
    private fun showSavedPath(host: JPanel, file: File) {
        showSavedLink(host, "Saved to: ${file.absolutePath}", file)
    }

    /** 保存完成后的提示链接：点击打开保存的文件或目录。 */
    private fun showSavedLink(host: JPanel, text: String, target: File) {
        host.removeAll()
        val link = LinkLabel<Unit>(
            text,
            null,
            LinkListener { _, _ -> openFile(target) }
        ).apply {
            toolTipText = target.absolutePath
            border = JBUI.Borders.empty(0, 16, 8, 16)
        }
        host.add(link, BorderLayout.WEST)
        host.revalidate()
        host.repaint()
    }

    private fun centeredHint(text: String): JComponent = JLabel(text).apply {
        horizontalAlignment = SwingConstants.CENTER
        foreground = SECONDARY_FOREGROUND
        border = JBUI.Borders.empty(16)
    }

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

    private fun imageOf(bytes: ByteArray): BufferedImage? = runCatching {
        if (bytes.isEmpty()) null else ImageIO.read(ByteArrayInputStream(bytes))
    }.getOrNull()

    /**
     * UTF-8 文本探测：严格解码失败或含控制字符时视为二进制。
     *
     * 只用于预览选择，不改变保存的原始字节。
     */
    private fun decodeText(bytes: ByteArray): String? {
        if (bytes.isEmpty()) {
            return ""
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = runCatching {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        }.getOrNull() ?: return null
        return text.takeIf { value ->
            value.all { it == '\n' || it == '\r' || it == '\t' || it >= ' ' }
        }
    }

    /** 读取本地文件预览的字节；读取失败时返回 null，由卡片提示用系统应用打开。 */
    private fun readFilePreview(file: File): ByteArray? =
        runCatching { Files.readAllBytes(file.toPath()) }.getOrNull()

    /** 无名结果的默认保存名：按内容探测结果给出扩展名，无法识别时回退 `.bin`。 */
    private fun defaultBinaryFileName(type: DebugContentType?): String =
        "debug-result.${type?.extension ?: "bin"}"

    private fun formatSize(size: Long): String = when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", size / 1024.0)
        else -> String.format(Locale.ROOT, "%.1f MB", size / (1024.0 * 1024.0))
    }

    private fun resultEditorFont(): Font = runCatching {
        EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
    }.getOrDefault(UIUtil.getLabelFont())

    /** 失败结果：状态胶囊变红，第三个胶囊展示错误标题，正文是消息与堆栈。 */
    fun showFailure(title: String, body: String, elapsedMs: Long) {
        stopLoading()
        // 失败正文固定是纯文本：没有可切换的数据类型（手动选择留给下次成功结果）
        resetResultState()
        metaPanel.isVisible = true
        statusBadge.text = ERROR_BADGE_TEXT
        statusBadge.style(ERROR_PALETTE.background, ERROR_PALETTE.foreground)
        // 失败正文是纯文本：数据类型固定显示 Txt，下拉框不可展开
        refreshKindControl()
        showErrorTitle(title)
        updateElapsed(elapsedMs)
        showBody(body, ResultLanguage.TEXT)
        refreshMeta()
    }

    /**
     * 普通提示（容器未启动、启动失败等）：不展示元信息行。
     *
     * [linkText] 与 [onLink] 同时给出时，正文里最后一处 [linkText] 渲染成
     * 可点击链接（类型不匹配阻断时的定位入口）；不用气泡，直接写在 Result 窗口。
     */
    fun showMessage(text: String, linkText: String? = null, onLink: (() -> Unit)? = null) {
        stopLoading()
        resetResultState()
        metaPanel.isVisible = false
        refreshKindControl()
        showBody(text, ResultLanguage.TEXT)
        if (linkText != null && onLink != null) {
            messageLinkText = linkText
            messageLinkAction = onLink
            // 编辑器已创建时直接挂上；否则由 onEditorAdded 补挂
            plainField.getEditor(false)?.let { installMessageLink(it) }
        }
        refreshMeta()
    }

    /**
     * 执行中：清空上一次结果，正文区展示居中的加载动画。
     *
     * [title] 是正在执行的动作，[detail] 是方法全名或模块名，
     * [cancel] 决定副文案下方是否给出按钮及其语义（取消调用 / 停止容器）。
     * 旧的正文、状态胶囊、类型下拉与表达式栈一起清掉，
     * 结果回来后再由 [showSuccess]/[showFailure]/[showMessage] 覆盖。
     */
    fun showLoading(
        title: String,
        detail: String? = null,
        cancel: LoadingCancel = LoadingCancel.NONE
    ) {
        resetResultState()
        clearEditors()
        metaPanel.isVisible = false
        loadingTitleLabel.text = title
        val detailText = detail?.trim().orEmpty()
        loadingDetailLabel.text = fitLoadingDetail(detailText)
        loadingDetailLabel.toolTipText = detailText.takeIf { it.length > LOADING_DETAIL_MAX_CHARS }
        loadingDetailLabel.isVisible = detailText.isNotEmpty()
        when (cancel) {
            LoadingCancel.NONE -> {
                pendingCancelAction = null
                cancelInvokeButton.isVisible = false
                cancelInvokeRow.isVisible = false
            }
            LoadingCancel.CANCEL_INVOKE -> {
                cancelInvokeButton.text = "Cancel"
                cancelInvokeButton.toolTipText =
                    "Stop waiting for this invocation; the running method gets interrupted"
                pendingCancelAction = onCancelInvoke
                cancelInvokeButton.isVisible = true
                cancelInvokeRow.isVisible = true
            }
            LoadingCancel.STOP_CONTAINER -> {
                cancelInvokeButton.text = "Stop"
                cancelInvokeButton.toolTipText =
                    "Stop starting the container; the launching process gets terminated"
                pendingCancelAction = onStopContainer
                cancelInvokeButton.isVisible = true
                cancelInvokeRow.isVisible = true
            }
        }
        cancelInvokeButton.isEnabled = true
        loadingBox.revalidate()
        loadingBox.repaint()
        loadingSpinner.start()
        currentCard = CARD_LOADING
        (cards.layout as CardLayout).show(cards, CARD_LOADING)
        refreshKindControl()
        refreshMeta()
        toolbar.updateActionsAsync()
    }

    /** 结果替换加载卡片：停止转圈并收起取消按钮，避免不可见的定时器继续刷新。 */
    private fun stopLoading() {
        loadingSpinner.stop()
        cancelInvokeButton.isVisible = false
        cancelInvokeRow.isVisible = false
    }

    /** 清空结果正文卡片：执行期间不保留上一次正文。 */
    private fun clearEditors() {
        lastShownBody = null
        jsonField.setText("")
        xmlField.setText("")
        htmlField.setText("")
        yamlField.setText("")
        javaField.setText("")
        sqlField.setText("")
        plainField.setText("")
        binaryPanel.removeAll()
        imagePanel.removeAll()
        clearAttachment()
        currentBinary = null
        currentFile = null
        currentBundle = null
        currentBundleItem = null
        filePreviewKey = null
        fileExtensionHint = null
        fileLoadGeneration++
    }

    /**
     * 副文案按字符数截断：工具窗口较窄，长类名会把卡片撑宽；
     * 方法名在末尾，保留尾部更能说明执行目标，完整文本放进悬停提示。
     */
    private fun fitLoadingDetail(text: String): String =
        if (text.length <= LOADING_DETAIL_MAX_CHARS) text
        else "…" + text.takeLast(LOADING_DETAIL_MAX_CHARS - 1)

    /**
     * 结果状态归零：清空上一次正文的类型、字段文档与表达式栈。
     *
     * 失败、提示与加载三种状态展示前都先调用它；手动选择的数据类型
     * （[kindOverride]）跟随接口页保留，其余都回到初始值。
     */
    private fun resetResultState() {
        lastBody = null
        lastKind = KIND_TEXT
        rawDisplay = false
        fullRenderOverride = false
        displayLanguage = ResultLanguage.TEXT
        fieldComments = emptyMap()
        htmlSource = null
        previewLanguage = null
        htmlBaseUrl = null
        originalJsonBody = null
        originalReturnFields = null
        currentBinary = null
        currentFile = null
        currentBundle = null
        currentBundleItem = null
        filePreviewKey = null
        fileExtensionHint = null
        fileLoadGeneration++
        clearAttachment()
        resetExpressions()
        setJsonFieldsRoot(null)
    }

    fun clear() = showMessage("")

    // ===== SpEL 表达式 =====

    /** 图标切换表达式栏；展开时把焦点交给输入框。 */
    private fun setExpressionBarVisible(visible: Boolean) {
        if (expressionBar.isVisible == visible) {
            return
        }
        expressionBar.isVisible = visible
        headerPanel.revalidate()
        headerPanel.repaint()
        // 工具栏图标同步选中态与悬停提示
        toolbar.updateActionsAsync()
        if (visible) {
            // 纯文本渲染与格式化升级后的模型可能尚未构建，展开时兜底解析一次
            updateExpressionModels()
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
        // 可见性跟着结果语言变化：收起时提前返回，这里补一次刷新
        toolbar.updateActionsAsync()
        updateExpressionModels()
    }

    /**
     * 应用一条表达式：`#root` 是原始结果或上一条表达式的结果。
     *
     * 求值交给注入的执行器；返回时用代次校验丢弃过期结果，
     * 失败保留输入并弹窗提示错误。
     *
     * 返回值表示视图是否受理了这次求值：false 时不落待定胶囊，
     * 调用方（表达式栏）据此决定是否切换成扫光中的胶囊。
     *
     * 求值与序列化可能抛出 Error（例如 Gson 反射访问 JDK 内部结构失败）：
     * 必须在进入异步执行前转成失败结果，否则回调不会到达，
     * 输入框会一直停在 busy 的禁用态（文本变灰且无法编辑）。
     */
    private fun applyExpression(expression: String): Boolean {
        val original = originalJsonBody ?: return false
        if (expressionBusy) {
            return false
        }
        val rootJson = appliedExpressions.lastOrNull()?.json ?: original
        expressionBusy = true
        expressionBar.setBusy(true)
        val generation = ++expressionGeneration
        val module = moduleProvider()
        val task = Runnable {
            val outcome = runCatching {
                expressionEvaluator.evaluate(expression, rootJson, module)
            }.getOrElse { error ->
                ResultExpressionOutcome.failure(errorMessageOf(error))
            }
            // 大结果先在后台线程美化好再上屏：紧凑 JSON 上屏、动画结束后再整篇
            // 替换会明显跳一下；平台格式化只能在 EDT 的写命令里做（百毫秒到秒级），
            // 这里改用与 Format Result 相同的纯文本美化，EDT 上不再二次替换正文
            val preformatted = if (outcome.isSuccess && outcome.json != null) {
                preformatLargeResult(outcome.json)
            } else {
                null
            }
            ApplicationManager.getApplication().invokeLater {
                if (disposed || project.isDisposed || generation != expressionGeneration) {
                    return@invokeLater
                }
                expressionBusy = false
                val json = outcome.json
                if (!outcome.isSuccess || json == null) {
                    // 失败：待定胶囊直接摘除，表达式还回输入框，不能落定成正式胶囊
                    expressionBar.setBusy(false, success = false)
                    expressionErrorReporter(outcome.error ?: "表达式求值失败")
                    // 弹窗关闭后回到输入框，方便直接修改失败表达式
                    expressionBar.requestInputFocus()
                    return@invokeLater
                }
                expressionBar.setBusy(false)
                appliedExpressions += AppliedExpression(expression, json)
                expressionBar.clearInput()
                // 先排队交回焦点（必要时重建编辑器），落定扫光排在其后播放，
                // 否则扫光会被编辑器重建、结果格式化这些 EDT 重活卡住
                expressionBar.requestInputFocus()
                // 先只做胶囊落定（260ms 扫光），结果正文的文档替换、折叠/注释
                // 与补全模型都推迟到扫光结束后：这些工作必须在 EDT 上执行，
                // 与动画同帧进行时会把扫光和面板内其它 Swing 动画一起冻住。
                // 正文美化用纯文本格式化器：大结果已在后台算好，小结果上屏时
                // 现算；不再走平台格式化，避免 JSON Schema 注入扫描冻住 EDT。
                expressionBar.setApplied(
                    appliedExpressions.map { it.expression },
                    onSettled = {
                        if (!disposed && !project.isDisposed && generation == expressionGeneration) {
                            showExpressionResult(json, preformattedJson = preformatted)
                        }
                    }
                )
            }
        }
        try {
            expressionExecutor(task)
        } catch (t: Throwable) {
            // 执行器本身拒绝任务（如应用关闭）时同样要复位 busy
            expressionBusy = false
            expressionBar.setBusy(false, success = false)
            expressionErrorReporter(errorMessageOf(t))
            expressionBar.requestInputFocus()
            return false
        }
        return true
    }

    /** 异常转提示：取第一个带消息的异常，没有消息时退化为类名。 */
    private fun errorMessageOf(error: Throwable): String {
        var current: Throwable? = error
        while (current != null) {
            val message = current.message
            if (!message.isNullOrBlank()) {
                return message
            }
            val cause = current.cause
            current = if (cause === current) null else cause
        }
        return error.javaClass.simpleName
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
        // success = false：如果还有待定胶囊（求值中被取消），一并摘掉并把表达式还回输入框
        expressionBar.setBusy(false, success = false)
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

    /**
     * 大结果的纯文本美化：不建 PSI，直接输出带缩进的 JSON。
     *
     * 只处理超过 [SYNC_FORMAT_CHARS] 且仍走编辑器渲染的正文：更大的正文
     * 本来就用纯文本渲染，由用户主动点 Format Result。纯计算，
     * 求值路径在后台线程调用，上屏时正文已经是最终形态。
     */
    private fun preformatLargeResult(json: String): String? {
        if (json.length <= SYNC_FORMAT_CHARS || json.length > DebugRenderLimits.MAX_RENDERED_CHARS) {
            return null
        }
        return prettyJson(json)
    }

    /** 纯文本 JSON 美化：不建 PSI、不触发平台格式化；非法 JSON 返回 null。 */
    private fun prettyJson(json: String): String? =
        runCatching { PRETTY_JSON.toJson(JsonParser.parseString(json)) }.getOrNull()

    /**
     * 展示表达式结果：JSON 数据模型 + 折叠/注释/补全与当前展示格式保持同步。
     *
     * 表达式结果始终是 JSON；当前用户选择 YAML/XML/Properties 时先转换成
     * 对应格式再写回编辑器，避免数据类型下拉与正文不一致。无法转换时退回
     * JSON 视图并同步下拉选择。
     *
     * 正文美化只走纯文本 [PRETTY_JSON]：平台 JSON 格式化会枚举注入语言
     * （JSON Schema 正则注入器逐个元素查询 Schema 服务）并构建整篇格式模型，
     * MB 级正文在 EDT 上实测能占用数十秒；回退/编辑胶囊时同步执行会直接
     * 触发 IDE 的 freeze 检测。
     *
     * [preformattedJson] 是求值路径在后台线程提前算好的正文：命中时直接
     * 上屏；回退路径先查 [formattedJsonCache]，未命中再按需纯文本美化。
     */
    private fun showExpressionResult(
        json: String,
        preformattedJson: String? = null
    ) {
        val renderStartNs = System.nanoTime()
        val targetLanguage = displayLanguage
        val targetFormat = dataFormatOf(targetLanguage)
        val display = if (targetFormat == null || targetFormat == DebugDataFormat.JSON) {
            null
        } else {
            DebugResultFormatConverter.convert(json, DebugDataFormat.JSON, targetFormat)
        }
        // 回到已经展示过的结果：复用格式化文本；缓存未命中时，大结果用提前算好的
        // 美化正文（求值路径已传入，回退路径现算）。超过展示阈值的正文保持原样，
        // 不为了缩进把整段大 JSON 再解析一遍。
        val cached = if (display == null) formattedJsonCache[json] else null
        val pretty = if (display == null && cached == null &&
            json.length <= DebugRenderLimits.MAX_RENDERED_CHARS
        ) {
            preformattedJson ?: prettyJson(json)
        } else {
            null
        }
        val formattedAhead = cached ?: pretty
        if (display == null) {
            // 当前格式没有可用的转换结果（或本来就是 JSON）：以 JSON 展示并同步下拉
            if (targetFormat != DebugDataFormat.JSON) {
                kindOverride = ResultLanguage.JSON
                refreshKindControl()
            }
            showBody(formattedAhead ?: json, ResultLanguage.JSON)
            if (pretty != null && pretty != json) {
                formattedJsonCache[json] = pretty
            }
        } else {
            showBody(display, targetLanguage)
        }
        updateJsonDocumentation()
        refreshComments()
        updateExpressionModels()
        refreshMeta()
        // 超过 200ms 说明 EDT 上仍有与结果规模相关的重活；记录规模便于定位
        val elapsedMs = (System.nanoTime() - renderStartNs) / 1_000_000
        if (elapsedMs > 200) {
            LOG.info("Lucky result render: chars=${json.length}, elapsed=${elapsedMs}ms")
        }
    }


    /** 表达式结果与返回类型字段不对应：应用期间移除 key 的悬停文档。 */
    private fun updateJsonDocumentation() {
        setJsonFieldsRoot(
            if (!rawDisplay && displayLanguage == ResultLanguage.JSON && appliedExpressions.isEmpty()) {
                originalReturnFields
            } else {
                null
            }
        )
    }

    /** 当前 `#root` 的补全结构：运行时 JSON 优先，返回类型字段树兜底。 */
    private fun updateExpressionModels() {
        val original = originalJsonBody
        if (original == null) {
            expressionModelGeneration++
            expressionBar.updateModels(null, null)
            return
        }
        // 纯文本渲染的大正文默认不解析 JSON 模型；展开表达式栏时再构建
        if (rawDisplay && !expressionBar.isVisible) {
            expressionModelGeneration++
            expressionBar.updateModels(null, null)
            return
        }
        val current = appliedExpressions.lastOrNull()?.json ?: original
        val declared = ResultExpressionRegistry.declaredModel(originalReturnFields)
        val generation = ++expressionModelGeneration
        if (current.length <= MODEL_PARSE_ON_EDT_MAX_CHARS) {
            expressionBar.updateModels(ResultJsonModel.parse(current), declared)
            return
        }
        // 大结果不在 EDT 上解析补全模型：解析耗时从数百毫秒到数秒，
        // 会冻住表达式胶囊扫光与其它 Swing 动画。先清空运行时模型
        // （补全回退到返回值静态结构），后台解析完成后按代次回填。
        expressionBar.updateModels(null, declared)
        AppExecutorUtil.getAppExecutorService().execute {
            val runtime = if (current.length <= MODEL_PARSE_MAX_CHARS) {
                ResultJsonModel.parse(current)
            } else {
                null
            }
            ApplicationManager.getApplication().invokeLater {
                if (!disposed && !project.isDisposed && generation == expressionModelGeneration) {
                    expressionBar.updateModels(runtime, declared)
                }
            }
        }
    }

    /**
     * 结果状态变化后刷新数据类型下拉：选项、选中项、提示与可用性一起更新。
     *
     * Auto 项标注自动识别的结果，其后是各语言；失败与提示正文没有可切换的
     * 类型（[lastBody] 为空），下拉框禁用。
     */
    private fun refreshKindControl() {
        autoKind = autoKindVisual()
        // 文本预览（含 Binary/File 的文本内容）允许手动切换格式；
        // 图片/不可渲染卡片的 lastBody 为 null，下拉自动禁用。
        val override = kindOverride
        currentKind = override?.let { visualOf(it) } ?: autoKind
        val options = ArrayList<KindOption>(ResultLanguage.values().size + 1)
        options += KindOption(null)
        ResultLanguage.values().forEach { options += KindOption(it) }
        updatingKindModel = true
        kindCombo.model = DefaultComboBoxModel(options.toTypedArray())
        kindCombo.selectedItem = options.first { it.language == override }
        updatingKindModel = false
        kindCombo.isEnabled = lastBody != null
        kindCombo.toolTipText = kindHint()
        // 下拉箭头已隐藏：类型文字贴整行最右侧，点击文字弹出选项
        kindCombo.revalidate()
        kindCombo.repaint()
    }

    /** 收集 ComboBox 里的箭头按钮：与无箭头下拉框共用同一套递归查找。 */
    private fun kindArrowButtons(): List<JButton> = comboBoxArrowButtons(kindCombo)

    /** 下拉项文字：Auto 项标注自动识别的结果，其余项就是类型本身。 */
    private fun optionLabel(option: KindOption): String {
        val language = option.language ?: return "Auto (${autoKind.text})"
        return visualOf(language).text
    }

    /**
     * 自动识别出的数据类型视觉：文案、图标与颜色都按返回值类型与正文推断。
     *
     * JSON / HTML / XML 由 kind 与正文开头识别；二进制结果优先使用内容探测出的
     * 类型（如 PNG / PDF），无法识别时回退到 kind 本身（如 Binary）。
     */
    private fun autoKindVisual(): KindVisual {
        val body = lastBody
        if (body == null) {
            if (lastKind.equals(KIND_BINARY, ignoreCase = true)) {
                detectedBinaryType?.let { return detectedVisual(it) }
            }
            return if (lastKind.equals(KIND_TEXT, ignoreCase = true)) {
                TEXT_KIND
            } else {
                KindVisual(kindDisplayName(lastKind), NEUTRAL_KIND_COLOR, kindIcon(lastKind))
            }
        }
        if (lastKind.equals(KIND_BINARY, ignoreCase = true)) {
            // Binary 的类型胶囊、摘要和保存命名都以内容探测为唯一来源；
            // 只有探测失败时才继续走正文格式回退。
            detectedBinaryType?.let { return detectedVisual(it) }
        }
        return when (resultLanguage(lastKind, body)) {
            ResultLanguage.JSON -> JSON_KIND
            ResultLanguage.HTML -> HTML_KIND
            ResultLanguage.MARKDOWN -> MARKDOWN_KIND
            ResultLanguage.XML -> XML_KIND
            ResultLanguage.YAML -> YAML_KIND
            ResultLanguage.PROPERTIES -> PROPERTIES_KIND
            ResultLanguage.JAVA -> JAVA_KIND
            ResultLanguage.SQL -> SQL_KIND
            ResultLanguage.TEXT -> when {
                lastKind.equals(KIND_BINARY, ignoreCase = true) -> TEXT_KIND
                lastKind.equals(KIND_TEXT, ignoreCase = true) -> TEXT_KIND
                else -> KindVisual(kindDisplayName(lastKind), NEUTRAL_KIND_COLOR, kindIcon(lastKind))
            }
        }
    }

    /** 探测出的类型对应的类型胶囊视觉：文本格式复用现有配色，其余使用平台文件图标。 */
    private fun detectedVisual(type: DebugContentType): KindVisual = when (type.extension) {
        "json" -> JSON_KIND
        "xml" -> XML_KIND
        "html" -> HTML_KIND
        "md" -> MARKDOWN_KIND
        "yaml" -> YAML_KIND
        "properties" -> PROPERTIES_KIND
        "java" -> JAVA_KIND
        "sql" -> SQL_KIND
        "txt" -> TEXT_KIND
        else -> KindVisual(type.label, NEUTRAL_KIND_COLOR, kindIcon(type.extension))
    }

    /** 数据类型下拉的悬停说明：当前类型来源、是否经过格式转换以及转换是否可用。 */
    private fun kindHint(): String? {
        lastBody ?: return null
        val source = if (kindOverride == null) "auto" else "manual"
        val type = kindOverride?.label ?: autoKind.text
        return buildString {
            append("Data type: ").append(type).append(" (").append(source).append(')')
            if (displayConverted) {
                append(" — body converted for display")
            }
            if (conversionUnavailable) {
                append(" — conversion unavailable for this body")
            }
            append(" — choose how the body is rendered")
        }
    }

    /** 下拉框选中变化：切到对应语言。 */
    private fun onKindOptionSelected(option: KindOption?) {
        if (updatingKindModel || option == null) {
            return
        }
        applyKindOverride(option.language)
    }

    /**
     * 手动切换数据类型：按选择的语言重新渲染当前结果。
     *
     * JSON / YAML / XML 之间会把原始正文转换成目标格式后再展示；
     * [language] 为 null 时回到自动识别与原正文。切换会重置表达式栈并回到
     * 原始正文：SpEL 变换只对 JSON 有意义，换了展示语言后旧表达式与正文
     * 不再对应。
     */
    private fun applyKindOverride(language: ResultLanguage?) {
        val body = lastBody ?: return
        if (kindOverride == language) {
            return
        }
        kindOverride = language
        val resolution = resolveDisplay(body)
        val effective = resolution.language
        displayLanguage = effective
        rawDisplay = !fullRenderOverride && resolution.body.length > DebugRenderLimits.MAX_RENDERED_CHARS
        updatePreviewSource(body, effective)
        originalJsonBody = resolution.dataJson
        resetExpressions()
        // 悬停 key 的字段文档只对 JSON 正文有效；纯文本渲染没有 JSON 编辑器
        setJsonFieldsRoot(
            originalReturnFields.takeIf { !rawDisplay && effective == ResultLanguage.JSON }
        )
        refreshKindControl()
        showBody(resolution.body, effective)
        refreshMeta()
    }

    /**
     * [resolveDisplay] 的结果。
     *
     * [body]/[language] 是实际写入编辑器的正文与语言；[dataJson] 是当前数据
     * 对应的 JSON 表示，表格、SpEL 表达式与字段注释都以它为数据模型
     * （源是 YAML/Properties 等无法解析的格式时为 null）。
     */
    private data class DisplayResolution(
        val body: String,
        val language: ResultLanguage,
        val dataJson: String?
    )

    /**
     * 根据手动格式选择解析要展示的正文与实际语言。
     *
     * - 自动模式：原正文 + 自动识别语言；
     * - 手动选择 JSON/YAML/XML/Properties：源是结构化数据时转换到目标格式；
     *   源不可转换或转换失败时保持原正文并按目标语言展示（与改造前的行为一致）；
     * - 其他语言（Html/Java/Sql/Txt）：不参与数据转换。
     *
     * 同时更新 [displayConverted] 与 [conversionUnavailable]，供数据类型
     * 下拉的悬停提示说明当前状态。
     */
    private fun resolveDisplay(body: String): DisplayResolution {
        val sourceLanguage = resultLanguage(lastKind, body)
        val sourceFormat = dataFormatOf(sourceLanguage)
        // 表达式、表格与表格里的字段注释都以 JSON 为数据模型：
        // 源是 JSON 直接复用；源是 XML 时先转成 JSON；YAML/Properties 暂不支持解析
        val dataJson = when (sourceFormat) {
            DebugDataFormat.JSON -> body
            DebugDataFormat.XML ->
                DebugResultFormatConverter.convert(body, DebugDataFormat.XML, DebugDataFormat.JSON)

            else -> null
        }
        val override = kindOverride
        if (override == null) {
            displayConverted = false
            conversionUnavailable = false
            return resolution(body, sourceLanguage, dataJson)
        }
        val targetFormat = dataFormatOf(override)
        if (sourceFormat == null || targetFormat == null) {
            // 源不是 JSON/XML/YAML/Properties，或目标格式本身不支持转换
            displayConverted = false
            conversionUnavailable = targetFormat != null
            return resolution(body, override, dataJson)
        }
        if (sourceFormat == targetFormat) {
            displayConverted = false
            conversionUnavailable = false
            return resolution(body, override, dataJson)
        }
        val converted = DebugResultFormatConverter.convert(body, sourceFormat, targetFormat)
        displayConverted = converted != null
        conversionUnavailable = converted == null
        return resolution(converted ?: body, override, dataJson)
    }

    /**
     * 组装展示结果：只有 JSON/YAML/XML/Properties 使用 JSON 数据模型
     * （表格、表达式、字段注释）；Txt/Html/Java/Sql 不暴露这些 JSON 专属能力。
     */
    private fun resolution(
        body: String,
        language: ResultLanguage,
        dataJson: String?
    ): DisplayResolution = DisplayResolution(
        body,
        language,
        dataJson.takeIf { language.supportsJsonDataModel() }
    )

    private fun ResultLanguage.supportsJsonDataModel(): Boolean =
        this == ResultLanguage.JSON ||
            this == ResultLanguage.YAML ||
            this == ResultLanguage.XML ||
            this == ResultLanguage.PROPERTIES

    /** 展示语言对应的可转换数据格式；Html/Java/Sql/Txt 不参与转换。 */
    private fun dataFormatOf(language: ResultLanguage): DebugDataFormat? = when (language) {
        ResultLanguage.JSON -> DebugDataFormat.JSON
        ResultLanguage.YAML -> DebugDataFormat.YAML
        ResultLanguage.XML -> DebugDataFormat.XML
        ResultLanguage.PROPERTIES -> DebugDataFormat.PROPERTIES
        else -> null
    }

    var wrapLinesEnabled: Boolean
        get() = wrapLines
        set(value) = setWrapLines(value)

    /**
     * 正文替换。
     *
     * 按结果语言选编辑器：JSON/XML/HTML 都带语法高亮与折叠，
     * 其余文本走 [plainField]；四者字体与行号行为一致，
     * 卡片切换不影响工具栏状态。正文超过展示阈值时只写纯文本编辑器，
     * 逻辑语言与工具栏能力仍按 [language] 保留。
     */
    private fun showBody(text: String, language: ResultLanguage) {
        // 正文即将替换：旧消息里的定位链接先摘除，避免残留可点击区
        clearMessageLink()
        // 记住原始正文：切换单行显示时按原样重绘，换行不会永久丢失
        lastShownBody = text
        displayLanguage = language
        rawDisplay = !fullRenderOverride && text.length > DebugRenderLimits.MAX_RENDERED_CHARS
        val body = normalizeForEditor(if (singleLine) toSingleLine(text) else text)
        if (rawDisplay) {
            // 超过展示阈值：只做纯文本渲染，不建 PSI、不折叠、不高亮
            sourceCard = CARD_PLAIN
            currentCard = CARD_PLAIN
            plainField.setText(body)
            refreshComments()
            (cards.layout as CardLayout).show(cards, currentCard)
            val editor = cardField(currentCard)?.getEditor(false)
            runCatching { editor?.scrollingModel?.scrollVertically(0) }
            toolbar.updateActionsAsync()
            return
        }
        // 新正文先落到源码卡片；表格展示由 [tableMode] 决定，HTML 预览由工具栏按钮主动切换
        sourceCard = cardOf(language)
        currentCard = sourceCard
        when (language) {
            ResultLanguage.JSON -> {
                jsonField.setText(body)
                scheduleFoldRegions(jsonField.getEditor(false), language)
                // 切换格式/表达式回退后重建行尾注释；编辑器尚未创建时由 onEditorAdded 补画
                refreshComments()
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
            ResultLanguage.YAML -> {
                yamlField.setText(body)
                scheduleFoldRegions(yamlField.getEditor(false), language)
                refreshComments()
            }
            ResultLanguage.PROPERTIES -> {
                propertiesField.setText(body)
                refreshComments()
            }
            ResultLanguage.JAVA -> {
                javaField.setText(body)
                scheduleFoldRegions(javaField.getEditor(false), language)
                refreshComments()
            }
            ResultLanguage.SQL -> {
                sqlField.setText(body)
                scheduleFoldRegions(sqlField.getEditor(false), language)
                refreshComments()
            }
            ResultLanguage.MARKDOWN -> {
                markdownField.setText(body)
                scheduleFoldRegions(markdownField.getEditor(false), language)
            }
            ResultLanguage.TEXT -> {
                plainField.setText(body)
                // 文本结果没有 JSON 字段，移除残留的行尾注释
                refreshComments()
            }
        }
        // 正文落到编辑器后再按需准备虚拟 PSI：创建时携带当前正文，后台就绪后
        // 热切换文档并重建折叠/注释；纯文本与超阈值降级渲染不需要 PSI
        ensureResultPsiReady(language)
        (cards.layout as CardLayout).show(cards, currentCard)
        // 新结果从第一行开始阅读；编辑器延迟创建时由 onEditorAdded 负责定位
        val editor = cardField(currentCard)?.getEditor(false)
        runCatching { editor?.scrollingModel?.scrollVertically(0) }
        // Markdown 默认展示渲染页；纯文本降级渲染不做预览
        if (language == ResultLanguage.MARKDOWN && markdownPreview && !rawDisplay) {
            showPreviewSilently()
        }
        // 用户选过表格且当前数据有 JSON 模型：直接恢复表格，表达式求值/回退与新结果都沿用；
        // 用户主动格式化升级到完整渲染时停留在源码，方便查看折叠与高亮
        if (tableMode && !fullRenderOverride && originalJsonBody != null) {
            showTable(interactive = false)
        }
        toolbar.updateActionsAsync()
    }

    /** 语言对应的源码卡片。 */
    private fun cardOf(language: ResultLanguage): String = when (language) {
        ResultLanguage.JSON -> CARD_JSON
        ResultLanguage.XML -> CARD_XML
        ResultLanguage.HTML -> CARD_HTML_SOURCE
        ResultLanguage.MARKDOWN -> CARD_MARKDOWN
        ResultLanguage.YAML -> CARD_YAML
        ResultLanguage.PROPERTIES -> CARD_PROPERTIES
        ResultLanguage.JAVA -> CARD_JAVA
        ResultLanguage.SQL -> CARD_SQL
        ResultLanguage.TEXT -> CARD_PLAIN
    }

    /** 卡片对应的编辑器；HTML 预览、图片和不可渲染卡片不是编辑器。 */
    private fun cardField(card: String): EditorTextField? = when (card) {
        CARD_JSON -> jsonField
        CARD_XML -> xmlField
        CARD_HTML_SOURCE -> htmlField
        CARD_MARKDOWN -> markdownField
        CARD_YAML -> yamlField
        CARD_PROPERTIES -> propertiesField
        CARD_JAVA -> javaField
        CARD_SQL -> sqlField
        CARD_PLAIN -> plainField
        else -> null
    }

    /**
     * 卡片对应的结果语言；预览/图片/二进制卡片按纯文本处理。
     *
     * 超过展示阈值时正文落在 [CARD_PLAIN]，但逻辑语言仍按 [displayLanguage]，
     * 保证格式化、表格与 SpEL 等工具栏能力不受影响。
     */
    private fun languageOfCard(card: String): ResultLanguage = when (card) {
        CARD_JSON -> ResultLanguage.JSON
        CARD_XML -> ResultLanguage.XML
        CARD_HTML_SOURCE -> ResultLanguage.HTML
        CARD_MARKDOWN -> ResultLanguage.MARKDOWN
        CARD_YAML -> ResultLanguage.YAML
        CARD_PROPERTIES -> ResultLanguage.PROPERTIES
        CARD_JAVA -> ResultLanguage.JAVA
        CARD_SQL -> ResultLanguage.SQL
        CARD_PLAIN -> if (rawDisplay) displayLanguage else ResultLanguage.TEXT
        else -> ResultLanguage.TEXT
    }

    /** 编辑器对应的结果语言；表格卡片下格式化 JSON 文档时不能依赖 [currentCard]。 */
    private fun languageOfField(field: EditorTextField): ResultLanguage = when (field) {
        jsonField -> ResultLanguage.JSON
        xmlField -> ResultLanguage.XML
        htmlField -> ResultLanguage.HTML
        markdownField -> ResultLanguage.MARKDOWN
        yamlField -> ResultLanguage.YAML
        propertiesField -> ResultLanguage.PROPERTIES
        javaField -> ResultLanguage.JAVA
        sqlField -> ResultLanguage.SQL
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

    /**
     * 单行显示：逐行去掉缩进与行尾空白，空行丢弃，再用单个空格把各行连接起来。
     *
     * 行内连续的空格与制表符折叠为一个；双引号内的内容保持原样，
     * JSON/XML 的字符串值不会被改写，压缩后没有多余空白，复制出来就是一整行。
     */
    private fun toSingleLine(text: String): String =
        normalizeForEditor(text)
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { collapseInlineWhitespace(it) }
            .joinToString(" ")

    /**
     * 折叠字符串外的连续空格与制表符。
     *
     * 只跟踪双引号：JSON 字符串、XML/HTML 属性值内的空白原样保留；
     * 引号不配平只会让后续空白不再折叠，不会破坏内容。
     */
    private fun collapseInlineWhitespace(text: String): String {
        val out = StringBuilder(text.length)
        var inString = false
        var escaped = false
        var pendingSpace = false
        for (ch in text) {
            if (inString) {
                out.append(ch)
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when {
                ch == '"' -> {
                    if (pendingSpace) {
                        out.append(' ')
                        pendingSpace = false
                    }
                    out.append(ch)
                    inString = true
                }

                ch == ' ' || ch == '\t' -> pendingSpace = true

                else -> {
                    if (pendingSpace) {
                        out.append(' ')
                        pendingSpace = false
                    }
                    out.append(ch)
                }
            }
        }
        return out.toString()
    }

    // ===== HTML 预览 =====

    /**
     * 结果语言：文件结果优先按扩展名，其余按 kind 与正文内容识别。
     *
     * 识别结果只是默认展示，用户可以在数据类型下拉框手动切换。
     */
    private fun resultLanguage(kind: String, body: String): ResultLanguage =
        when (DebugTextFormatDetector.detect(kind, body, fileExtensionHint)) {
            DebugTextFormat.JSON -> ResultLanguage.JSON
            DebugTextFormat.XML -> ResultLanguage.XML
            DebugTextFormat.HTML -> ResultLanguage.HTML
            DebugTextFormat.MARKDOWN -> ResultLanguage.MARKDOWN
            DebugTextFormat.YAML -> ResultLanguage.YAML
            DebugTextFormat.PROPERTIES -> ResultLanguage.PROPERTIES
            DebugTextFormat.JAVA -> ResultLanguage.JAVA
            DebugTextFormat.SQL -> ResultLanguage.SQL
            DebugTextFormat.TEXT -> ResultLanguage.TEXT
        }

    /**
     * 记住可预览结果的原始正文（HTML/Markdown）与它的语言。
     *
     * [resetPreference] 表示新结果到达：Markdown 的展示偏好回到默认「预览」；
     * 手动切换数据类型时传 false，保留用户刚做的选择。
     */
    private fun updatePreviewSource(
        body: String,
        language: ResultLanguage,
        resetPreference: Boolean = false
    ) {
        val previewable = language == ResultLanguage.HTML || language == ResultLanguage.MARKDOWN
        previewLanguage = if (previewable) language else null
        htmlSource = body.takeIf { previewable }
        if (resetPreference) {
            markdownPreview = true
        }
        // 正文已变（新结果/切换语言）：上一份渲染结果作废，回到未渲染
        setPreviewRenderState(PreviewRenderState.NOT_RENDERED)
    }

    /** 预览卡片要加载的页面：HTML 正文直接使用，Markdown 正文渲染成内置面板的片段。 */
    private fun previewHtmlOf(source: String): String? = when (previewLanguage) {
        ResultLanguage.HTML -> source
        ResultLanguage.MARKDOWN ->
            MarkdownPreview.toPreviewBody(project, source, markdownPreviewFile(source), htmlBaseUrl)
        else -> null
    }

    /**
     * 取（并按需刷新）Markdown 正文的虚拟文件。
     *
     * 宿主面板创建时就把文档基准固定了，正文替换只能更新同一个文件的内容；
     * 换新实例会让宿主继续按旧文件解析，相对资源就对不上。
     */
    private fun markdownPreviewFile(source: String): LightVirtualFile {
        val file = markdownFile ?: LightVirtualFile(MARKDOWN_FILE_NAME, source).also {
            markdownFile = it
            markdownFileText = source
        }
        if (markdownFileText != source) {
            // 写入失败不影响基准，最多是内容滞后，仍返回同一个文件
            runCatching { file.setContent(file, source, true) }
                .onSuccess { markdownFileText = source }
        }
        return file
    }

    /** 当前预览语言需要的宿主。 */
    private fun ensurePreviewHost(): Any? =
        if (previewLanguage == ResultLanguage.MARKDOWN) ensureMarkdownPanel() else ensureHtmlBrowser()

    /** 把页面交给当前宿主：Markdown 交给内置面板，HTML 交给 JCEF 并带上请求基准地址。 */
    private fun loadPreview(host: Any, html: String): Boolean = when (host) {
        markdownPanel -> MarkdownPreviewPanelBridge.load(host, html, markdownFile)
        else -> HtmlPreviewBridge.load(
            host,
            html,
            htmlBaseUrl?.takeIf { it.isNotBlank() } ?: "about:blank"
        )
    }

    /**
     * 结果上屏时静默切到预览卡片（Markdown 的默认展示）。
     *
     * 与工具栏按钮不同，这里不退回系统浏览器：自动切换发生在结果到达时，
     * JCEF 不可用时留在源码视图比拉起外部浏览器更合适。
     */
    private fun showPreviewSilently(): Boolean {
        val source = htmlSource ?: return false
        val html = previewHtmlOf(source) ?: return false
        val host = ensurePreviewHost()
        if (host == null) {
            setPreviewRenderState(PreviewRenderState.FAILURE)
            return false
        }
        if (!loadPreview(host, html)) {
            setPreviewRenderState(PreviewRenderState.FAILURE)
            return false
        }
        currentCard = CARD_HTML
        (cards.layout as CardLayout).show(cards, CARD_HTML)
        beginPreviewRender()
        return true
    }

    /**
     * 切到预览卡片。
     *
     * HTML 在 JCEF 不可用或加载失败时退回系统浏览器；Markdown 不退回：
     * 渲染产出的是交给内置面板的片段，脱离内置样式表后没有可读版式，
     * 留在源码视图更合适。两种情况下预览卡片都不切换。
     */
    private fun showHtmlPreview() {
        val source = htmlSource ?: return
        val html = previewHtmlOf(source) ?: return
        val fallbackToBrowser = previewLanguage != ResultLanguage.MARKDOWN
        val host = ensurePreviewHost()
        if (host == null) {
            // Markdown 无兜底：内置面板不可用即渲染失败；HTML 退回系统浏览器，不算失败
            if (fallbackToBrowser) {
                openInBrowser(html)
            } else {
                setPreviewRenderState(PreviewRenderState.FAILURE)
            }
            toolbar.updateActionsAsync()
            return
        }
        if (!loadPreview(host, html)) {
            setPreviewRenderState(PreviewRenderState.FAILURE)
            if (fallbackToBrowser) {
                openInBrowser(html)
            }
            toolbar.updateActionsAsync()
            return
        }
        currentCard = CARD_HTML
        (cards.layout as CardLayout).show(cards, CARD_HTML)
        beginPreviewRender()
        toolbar.updateActionsAsync()
    }

    /** 回到源码卡片；预览开关取消时使用。 */
    private fun showSource() {
        currentCard = sourceCard
        (cards.layout as CardLayout).show(cards, sourceCard)
        setPreviewRenderState(PreviewRenderState.NOT_RENDERED)
    }

    /**
     * 预览开关的实际动作。
     *
     * Markdown 下还要记住展示偏好：后续的正文替换（单行、表格回退）沿用它。
     */
    private fun setPreviewShown(state: Boolean) {
        if (displayLanguage == ResultLanguage.MARKDOWN) {
            markdownPreview = state
        }
        if (state) {
            showHtmlPreview()
        } else {
            showSource()
        }
    }

    /**
     * 切到表格视图：按当前正文（含 SpEL 变换结果）重新投影成行/列。
     *
     * [interactive] 为用户点击开关，解析失败时弹提示并保持按钮未按下；
     * 正文刷新时的自动恢复传 false，失败就静默留在源码视图，不打断表达式操作。
     */
    private fun showTable(interactive: Boolean = true) {
        val json = currentJsonText()
        val data = if (json.isEmpty()) {
            null
        } else {
            JsonTableBuilder.build(json)
        }
        if (data == null) {
            if (interactive) {
                Messages.showWarningDialog(
                    project,
                    "The result is not valid JSON and cannot be shown as a table.",
                    "Show as Table"
                )
                toolbar.updateActionsAsync()
            }
            return
        }
        tableMode = true
        // 表格自带主题面板底色，不跟随编辑器配色方案
        // 结果经过表达式变换后列与返回类型字段不再对应，此时不展示字段注释
        tablePanel.showData(data, if (appliedExpressions.isEmpty()) fieldComments else emptyMap())
        currentCard = CARD_TABLE
        (cards.layout as CardLayout).show(cards, CARD_TABLE)
        toolbar.updateActionsAsync()
    }

    /** 从表格视图回到当前格式的源码；纯文本渲染时回到纯文本卡片。 */
    private fun showJsonSource() {
        tableMode = false
        currentCard = sourceCard
        (cards.layout as CardLayout).show(cards, sourceCard)
        toolbar.updateActionsAsync()
    }

    /**
     * 表格入口可用：当前数据有非空 JSON 表示。
     *
     * XML/YAML/Properties 视图与表达式结果都共享同一份 JSON 数据模型。
     */
    private fun tableAvailable(): Boolean = currentJsonText().isNotEmpty()

    /** 当前数据的 JSON 表示：优先表达式结果，其次原始数据。 */
    private fun currentJsonText(): String =
        appliedExpressions.lastOrNull()?.json ?: originalJsonBody.orEmpty()

    /** 实体类生成使用的逻辑语言：表格视图沿用数据语言，其余按当前卡片判断。 */
    private fun entitySourceLanguage(): ResultLanguage =
        if (currentCard == CARD_TABLE) displayLanguage else languageOfCard(currentCard)

    /** 当前结果是否有可解析的结构化正文，用于控制生成实体类按钮是否可用。 */
    private fun entitySourceAvailable(language: ResultLanguage): Boolean {
        if (dataFormatOf(language) == null) {
            return false
        }
        if (!appliedExpressions.lastOrNull()?.json.isNullOrBlank()) {
            return true
        }
        if (!originalJsonBody.isNullOrBlank()) {
            return true
        }
        return !(lastShownBody ?: lastBody).isNullOrBlank()
    }

    /**
     * 实体类生成的源文本与格式。
     *
     * 表达式结果始终是 JSON；否则 JSON 优先使用原始数据模型，XML/YAML/Properties
     * 使用当前展示的正文（已按手动选择的格式转换），避免把 JSON 模型误当源格式。
     */
    private fun entitySourceData(): Pair<String, DebugDataFormat>? {
        val language = entitySourceLanguage()
        val format = dataFormatOf(language) ?: return null
        appliedExpressions.lastOrNull()?.json?.takeIf { it.isNotBlank() }?.let { json ->
            return json to DebugDataFormat.JSON
        }
        val text = if (format == DebugDataFormat.JSON) {
            originalJsonBody?.takeIf { it.isNotBlank() }
                ?: lastShownBody?.takeIf { it.isNotBlank() }
                ?: lastBody
        } else {
            lastShownBody?.takeIf { it.isNotBlank() }
                ?: lastBody?.takeIf { it.isNotBlank() }
                ?: originalJsonBody
        }
        if (text.isNullOrBlank()) {
            return null
        }
        return text to format
    }

    /** 点击生成实体类按钮：校验目标与数据后打开配置弹窗。 */
    private fun openEntityGenerateDialog() {
        val target = targetProvider.invoke()
        if (target == null) {
            Messages.showWarningDialog(
                project,
                "The current result is not bound to a debug method.",
                "Generate Entity Class"
            )
            return
        }
        val source = entitySourceData()
        if (source == null) {
            Messages.showWarningDialog(
                project,
                "No structured result data is available for entity generation.",
                "Generate Entity Class"
            )
            return
        }
        EntityGenerationService.openDialog(project, moduleProvider(), target, source.first, source.second)
    }

    /** 首次预览时才创建 JCEF；环境不支持时返回 null。 */
    private fun ensureHtmlBrowser(): Any? {
        htmlBrowser?.let { return it }
        val browser = HtmlPreviewBridge.create() ?: return null
        val component = HtmlPreviewBridge.component(browser) ?: return null
        htmlBrowser = browser
        HtmlPreviewBridge.attachLoadListener(
            browser,
            onLoading = {
                runOnEdt {
                    if (currentCard == CARD_HTML) {
                        setPreviewRenderState(PreviewRenderState.RENDERING, PREVIEW_RENDER_BACKSTOP_MS)
                    }
                }
            },
            onLoaded = {
                runOnEdt {
                    if (currentCard == CARD_HTML && previewRenderState == PreviewRenderState.RENDERING) {
                        setPreviewRenderState(PreviewRenderState.SUCCESS)
                    }
                }
            },
            onError = {
                runOnEdt {
                    if (currentCard == CARD_HTML) {
                        setPreviewRenderState(PreviewRenderState.FAILURE)
                    }
                }
            }
        )
        previewHost.add(component, HOST_JCEF)
        showPreviewHost(HOST_JCEF)
        return browser
    }

    /**
     * 首次预览 Markdown 时才创建内置面板。
     *
     * 该面板就是 IDE 自带 Markdown 预览用的宿主，样式表、脚本与剪贴板桥
     * 都由插件提供；正文的虚拟文件先由 [previewHtmlOf] 建好，作为宿主的文档基准。
     * 插件被禁用或 JCEF 不可用时返回 null。
     */
    private fun ensureMarkdownPanel(): Any? {
        markdownPanel?.let { return it }
        val file = markdownFile ?: return null
        val panel = MarkdownPreviewPanelBridge.create(project, file) ?: return null
        val component = MarkdownPreviewPanelBridge.component(panel) ?: return null
        markdownPanel = panel
        previewHost.add(component, HOST_MARKDOWN)
        showPreviewHost(HOST_MARKDOWN)
        return panel
    }

    /** 切到指定预览宿主并重新布局，两个宿主只创建一个可见。 */
    private fun showPreviewHost(name: String) {
        (previewHost.layout as CardLayout).show(previewHost, name)
        previewHost.revalidate()
        previewHost.repaint()
    }

    /**
     * 预览内容已交给宿主：进入渲染中，遮罩盖住空白页直到渲染完成。
     *
     * HTML 由 JCEF 加载回调精确收尾，兜底计时器只是防卡；Markdown 内置面板
     * 没有渲染回调，只能靠较短的兜底计时器在页面大致绘制后收起遮罩。
     */
    private fun beginPreviewRender() {
        val backstop = if (previewLanguage == ResultLanguage.MARKDOWN) {
            MARKDOWN_RENDER_SETTLE_MS
        } else {
            PREVIEW_RENDER_BACKSTOP_MS
        }
        setPreviewRenderState(PreviewRenderState.RENDERING, backstop)
    }

    /**
     * 更新预览渲染状态：切换遮罩动画、启停兜底计时器，并刷新工具栏图标。
     *
     * 进入 RENDERING 时显示遮罩并旋转动画；其余状态隐藏遮罩、停表。
     * [backstopMillis] 仅在进入 RENDERING 时生效：宿主未在时限内回调渲染完成，
     * 就按成功收尾，避免动画卡在空白上。
     */
    private fun setPreviewRenderState(state: PreviewRenderState, backstopMillis: Int = 0) {
        cancelPreviewRenderTimer()
        previewRenderState = state
        when (state) {
            PreviewRenderState.RENDERING -> {
                previewProcessIcon.resume()
                previewOverlay.isVisible = true
                if (backstopMillis > 0) {
                    previewRenderTimer = Timer(backstopMillis) {
                        previewRenderTimer = null
                        if (!disposed && previewRenderState == PreviewRenderState.RENDERING) {
                            setPreviewRenderState(PreviewRenderState.SUCCESS)
                        }
                    }.apply {
                        isRepeats = false
                        start()
                    }
                }
            }
            else -> {
                previewProcessIcon.suspend()
                previewOverlay.isVisible = false
            }
        }
        toolbar.updateActionsAsync()
    }

    /** 停掉并清空渲染兜底计时器。 */
    private fun cancelPreviewRenderTimer() {
        previewRenderTimer?.stop()
        previewRenderTimer = null
    }

    /** 把 JCEF 线程回调切回 EDT 执行；视图已释放时丢弃。 */
    private fun runOnEdt(action: () -> Unit) {
        val app = ApplicationManager.getApplication()
        if (app.isDispatchThread) {
            if (!disposed) {
                action()
            }
        } else {
            app.invokeLater {
                if (!disposed && !project.isDisposed) {
                    action()
                }
            }
        }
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
        // 按量级切换单位，与历史记录保持一致（3.4 s / 938 ms）
        elapsedBadge.text = if (elapsedMs > 0) DebugElapsedFormat.format(elapsedMs) else ""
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
            // 库类解析 source mirror 会读取 sources.jar；VFS 记录损坏时
            // 描述符创建会抛异常并冒泡成 IDE 内部错误。失败时退回打开类文件。
            runCatching {
                PsiNavigationSupport.getInstance().getDescriptor(psiClass.navigationElement)
            }.onFailure {
                if (it is ProcessCanceledException) throw it
                LOG.warn("Cannot resolve source navigation for $qualifiedName", it)
            }.getOrNull()
                ?: psiClass.containingFile?.virtualFile?.let { OpenFileDescriptor(project, it) }
        }.finishOnUiThread(ModalityState.nonModal()) { descriptor ->
            if (!project.isDisposed) {
                runCatching { descriptor?.navigate(true) }
                    .onFailure { LOG.warn("Cannot navigate to the type source $qualifiedName", it) }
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

    /** 语言对应的数据类型视觉：文字、平台文件类型图标与配色。 */
    private fun visualOf(language: ResultLanguage): KindVisual = when (language) {
        ResultLanguage.JSON -> JSON_KIND
        ResultLanguage.XML -> XML_KIND
        ResultLanguage.HTML -> HTML_KIND
        ResultLanguage.MARKDOWN -> MARKDOWN_KIND
        ResultLanguage.YAML -> YAML_KIND
        ResultLanguage.PROPERTIES -> PROPERTIES_KIND
        ResultLanguage.JAVA -> JAVA_KIND
        ResultLanguage.SQL -> SQL_KIND
        ResultLanguage.TEXT -> TEXT_KIND
    }

    /** 类型名转展示文案：JSON -> Json、BYTES -> Bytes。 */
    private fun kindDisplayName(kind: String): String =
        kind.lowercase(Locale.ROOT).replaceFirstChar { it.uppercaseChar() }

    private fun errorForeground(): Color = runCatching {
        EditorColorsManager.getInstance().globalScheme
            .getAttributes(CodeInsightColors.ERRORS_ATTRIBUTES)?.foregroundColor
    }.getOrNull() ?: JBColor.RED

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
                JsonPropertyKeyHighlighter.clear(editor)
                refreshComments(editor)
            }
            return
        }
        // 折叠、属性名高亮与行尾注释都要在 EDT 上提交 PSI 并遍历整篇 JSON。
        // 大正文上这一步会冻结所有 Swing 动画（扫光、加载圈），只保留语法高亮；
        // 用户主动点 Format Result 时 fullRenderOverride 为 true，仍允许完整后处理。
        if (!fullRenderOverride && document.textLength > PSI_FEATURES_MAX_CHARS) {
            if (language == ResultLanguage.JSON) {
                JsonPropertyKeyHighlighter.clear(editor)
            }
            commentStyleOf(language)?.let { style ->
                JsonFieldComments.refresh(editor, emptyMap(), show = false, style = style)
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
            JsonPropertyKeyHighlighter.refresh(editor)
            refreshComments(editor)
        }
        toolbar.updateActionsAsync()
    }

    /** 按语言计算折叠区：全部交给平台 folding builder，且都基于 PSI。 */
    private fun foldRanges(document: Document, language: ResultLanguage): List<FoldRange> = when (language) {
        ResultLanguage.JSON -> jsonFoldRanges(document)
        ResultLanguage.XML, ResultLanguage.HTML -> xmlFoldRanges(document)
        ResultLanguage.JAVA -> genericFoldRanges(document, javaFoldingBuilder)
        ResultLanguage.YAML -> genericFoldRanges(document, yamlFoldingBuilder)
        ResultLanguage.MARKDOWN -> genericFoldRanges(document, markdownFoldingBuilder)
        ResultLanguage.PROPERTIES -> emptyList()
        ResultLanguage.SQL -> genericFoldRanges(document, sqlFoldingBuilder)
        ResultLanguage.TEXT -> emptyList()
    }

    /**
     * Java/YAML/SQL 的通用折叠计算。
     *
     * builder 缺失（插件未安装/被禁用）时返回空列表，
     * 编辑器仍保留语法高亮与滚动能力。
     */
    private fun genericFoldRanges(document: Document, builder: FoldingBuilder?): List<FoldRange> {
        if (builder == null) {
            return emptyList()
        }
        val psiManager = PsiDocumentManager.getInstance(project)
        if (!psiManager.isCommitted(document)) {
            psiManager.commitDocument(document)
        }
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = psiManager.getPsiFile(document) ?: return@Computable emptyList()
                val descriptors = runCatching { builder.buildFoldRegions(psiFile.node, document) }
                    .getOrNull() ?: return@Computable emptyList()
                descriptors.mapNotNull { descriptor ->
                    val range = descriptor.range
                    if (range.isEmpty || range.endOffset > document.textLength) {
                        return@mapNotNull null
                    }
                    val placeholder = descriptor.placeholderText
                        ?: builder.getPlaceholderText(descriptor.element)
                        ?: "..."
                    FoldRange(range.startOffset, range.endOffset, placeholder)
                }
            }
        )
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

    /**
     * 按开关重建当前编辑器的字段行尾注释；编辑器尚未创建时跳过。
     *
     * 注释语法跟随编辑器对应的数据格式：JSON `//`、XML `<!-- -->`、
     * YAML/Properties `#`。
     */
    private fun refreshComments(editor: Editor? = currentEditor()) {
        val current = editor ?: return
        val field = fieldOfEditor(current) ?: return
        val style = commentStyleOf(languageOfField(field)) ?: return
        // 注释刷新要遍历 PSI 定位字段：大正文上会长时间占用 EDT，
        // 与折叠一致按尺寸跳过（保留已有内容时不闪动，清掉旧注释避免错位）
        if (!fullRenderOverride && current.document.textLength > PSI_FEATURES_MAX_CHARS) {
            JsonFieldComments.refresh(current, emptyMap(), show = false, style = style)
            return
        }
        // 表达式结果与返回类型字段不再对应：应用期间不画原字段注释
        val comments = if (appliedExpressions.isEmpty()) fieldComments else emptyMap()
        JsonFieldComments.refresh(current, comments, showComments && !singleLine, style)
    }

    /** 编辑器所属的源码字段；HTML 预览等非编辑器卡片返回 null。 */
    private fun fieldOfEditor(editor: Editor): EditorTextField? =
        listOf(
            jsonField, xmlField, htmlField, markdownField, yamlField,
            propertiesField, javaField, sqlField, plainField
        )
            .firstOrNull { it.getEditor(false) === editor }

    /** 数据格式对应的行尾注释语法；纯文本/代码类语言不提供注释。 */
    private fun commentStyleOf(language: ResultLanguage): FieldCommentStyle? = when (language) {
        ResultLanguage.JSON -> FieldCommentStyle.JSON
        ResultLanguage.XML -> FieldCommentStyle.XML
        ResultLanguage.YAML -> FieldCommentStyle.YAML
        ResultLanguage.PROPERTIES -> FieldCommentStyle.PROPERTIES
        else -> null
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

    // ===== 工具栏动作 =====

    private fun currentText(): String = when (currentCard) {
        // 预览卡片没有编辑器：复制/工具栏按原始 HTML 源码处理
        CARD_HTML -> htmlSource.orEmpty()
        // 表格视图没有文本编辑器：复制仍给原始 JSON 正文
        CARD_TABLE -> currentJsonText()
        else -> cardField(currentCard)?.text.orEmpty()
    }

    /** 只判断文档长度，避免 action 每次更新都复制整段正文。 */
    private fun hasText(): Boolean = when (currentCard) {
        CARD_HTML -> !htmlSource.isNullOrEmpty()
        CARD_TABLE -> currentJsonText().isNotEmpty()
        else -> (cardField(currentCard)?.document?.textLength ?: 0) > 0
    }

    /** 当前卡片能否格式化：只限结构化源码卡片，且正文非空。 */
    private fun formatAvailable(): Boolean {
        val language = languageOfCard(currentCard)
        if (!isEditorCard() || !supportsFormatting(language)) {
            return false
        }
        if ((cardField(currentCard)?.document?.textLength ?: 0) <= 0) {
            return false
        }
        // 超过展示阈值的纯文本降级渲染不构建 PSI：JSON 走纯文本美化，
        // 其余语言点击后升级为完整渲染；入口保持可用，与完整渲染前一致
        if (rawDisplay) {
            return true
        }
        // 虚拟 PSI 还在后台按需准备：就绪前置灰，就绪后工具栏刷新自动启用
        return psiFileOf(language) != null
    }

    /**
     * 当前语言是否有平台格式化器。
     *
     * YAML 依赖 YAML 插件、SQL 依赖 Ultimate 数据库插件；插件缺失时文件类型
     * 退化为纯文本，格式化入口置灰而不是点击无反应。
     */
    private fun supportsFormatting(language: ResultLanguage): Boolean = when (language) {
        ResultLanguage.JSON,
        ResultLanguage.XML,
        ResultLanguage.HTML,
        ResultLanguage.JAVA -> true
        ResultLanguage.YAML -> !isPlainTextFileType(yamlFileType)
        ResultLanguage.PROPERTIES -> !isPlainTextFileType(propertiesFileType)
        ResultLanguage.SQL -> !isPlainTextFileType(sqlFileType)
        // Markdown 重排会改动正文语义，不提供格式化
        ResultLanguage.MARKDOWN -> false
        ResultLanguage.TEXT -> false
    }

    private fun isPlainTextFileType(fileType: FileType): Boolean =
        fileType is PlainTextFileType ||
            fileType.name.equals("PLAIN_TEXT", ignoreCase = true) ||
            fileType.name.equals("UNKNOWN", ignoreCase = true)

    /** 格式化动作的悬停说明：结构化正文都遵循 IDE 代码风格。 */
    private fun formatDescription(): String = when (languageOfCard(currentCard)) {
        ResultLanguage.JSON -> "Reformat the JSON result using the IDE code style"
        ResultLanguage.XML -> "Reformat the XML result using the IDE code style"
        ResultLanguage.HTML -> "Reformat the HTML result using the IDE code style"
        ResultLanguage.YAML -> "Reformat the YAML result using the IDE code style"
        ResultLanguage.PROPERTIES -> "Reformat the Properties result using the IDE code style"
        ResultLanguage.JAVA -> "Reformat the Java result using the IDE code style"
        ResultLanguage.SQL -> "Reformat the SQL result using the IDE code style"
        ResultLanguage.MARKDOWN -> "Markdown keeps the body as written"
        ResultLanguage.TEXT -> "Reformat the result"
    }

    /** 按当前卡片语言分派格式化；纯文本/缺少格式化器的语言直接忽略。 */
    private fun formatCurrent() {
        if (rawDisplay) {
            formatAndRenderRaw(displayLanguage)
            return
        }
        val language = languageOfCard(currentCard)
        if (language == ResultLanguage.JSON) {
            formatJsonResult(cardField(currentCard))
            return
        }
        if (language == ResultLanguage.MARKDOWN || language == ResultLanguage.TEXT) {
            return
        }
        val psiFile = psiFileOf(language)
        if (psiFile == null) {
            // 虚拟 PSI 尚未就绪（入口此时置灰）：触发准备，就绪后工具栏自动启用
            ensureResultPsiReady(language)
            return
        }
        formatWithPlatform(psiFile)
    }

    /**
     * JSON 结果格式化：小正文交给平台格式化器，保留注释与不完整 JSON 的
     * 排版能力；超过 [SYNC_FORMAT_CHARS] 的大正文改用纯文本美化。
     *
     * 平台 JSON 格式化会枚举注入语言（JSON Schema 正则注入器逐个元素查询
     * Schema 服务）并构建整篇格式模型，MB 级正文在 EDT 上实测能占用数十秒。
     */
    private fun formatJsonResult(field: EditorTextField?) {
        val target = field ?: return
        val text = target.document.text
        if (text.isEmpty()) {
            return
        }
        if (text.length <= SYNC_FORMAT_CHARS) {
            val psiFile = jsonPsiFile
            if (psiFile == null) {
                ensureResultPsiReady(ResultLanguage.JSON)
                return
            }
            formatWithPlatform(psiFile, target)
            return
        }
        val pretty = prettyJson(text) ?: return
        target.setText(if (singleLine) toSingleLine(pretty) else pretty)
        scheduleFoldRegions(target.getEditor(false), ResultLanguage.JSON)
    }

    /**
     * 纯文本渲染下点击 Format Result：先格式化，再升级为完整渲染。
     *
     * 格式化后的正文可能仍然超过展示阈值，但这是用户主动选择：
     * 本次结果不再降级，直接构建 PSI、折叠、语法高亮与字段注释。
     */
    private fun formatAndRenderRaw(language: ResultLanguage) {
        val raw = lastShownBody ?: return
        val formatted = when (language) {
            ResultLanguage.JSON -> prettyJson(raw)
            // 超大正文的平台格式化会冻住 EDT：保留原文，直接升级为完整渲染
            else -> if (raw.length <= SYNC_FORMAT_CHARS) {
                formatWithTemporaryEditor(raw, language)
            } else {
                null
            }
        } ?: raw
        // 用户主动格式化后升级为完整渲染；同一结果后续切换单行等仍保持完整渲染
        fullRenderOverride = true
        rawDisplay = false
        when (language) {
            ResultLanguage.JSON -> originalJsonBody = formatted
            ResultLanguage.HTML, ResultLanguage.MARKDOWN -> htmlSource = formatted
            else -> Unit
        }
        updateJsonDocumentation()
        showBody(formatted, language)
        refreshMeta()
        toolbar.updateActionsAsync()
    }

    /** 用对应语言的编辑器做一次平台格式化，读回结果后清空临时内容。 */
    private fun formatWithTemporaryEditor(raw: String, language: ResultLanguage): String? {
        val field = fieldOf(language) ?: return null
        val psiFile = psiFileOf(language) ?: return null
        field.setText(normalizeForEditor(raw))
        formatWithPlatform(psiFile, field, rebuildFolding = false)
        val formatted = field.document.text
        field.setText("")
        return formatted.takeIf { it.isNotBlank() }
    }

    /** 逻辑语言对应的源码编辑器。 */
    private fun fieldOf(language: ResultLanguage): EditorTextField? = when (language) {
        ResultLanguage.JSON -> jsonField
        ResultLanguage.XML -> xmlField
        ResultLanguage.HTML -> htmlField
        ResultLanguage.MARKDOWN -> markdownField
        ResultLanguage.YAML -> yamlField
        ResultLanguage.PROPERTIES -> propertiesField
        ResultLanguage.JAVA -> javaField
        ResultLanguage.SQL -> sqlField
        ResultLanguage.TEXT -> null
    }

    /** 逻辑语言对应的虚拟 PSI 文件。 */
    private fun psiFileOf(language: ResultLanguage): PsiFile? = when (language) {
        ResultLanguage.JSON -> jsonPsiFile
        ResultLanguage.XML -> xmlPsiFile
        ResultLanguage.HTML -> htmlPsiFile
        ResultLanguage.MARKDOWN -> markdownPsiFile
        ResultLanguage.YAML -> yamlPsiFile
        ResultLanguage.PROPERTIES -> propertiesPsiFile
        ResultLanguage.JAVA -> javaPsiFile
        ResultLanguage.SQL -> sqlPsiFile
        ResultLanguage.TEXT -> null
    }

    /**
     * 结构化正文美化：JSON/XML/HTML 统一交给平台格式化器，与编辑器里的
     * Reformat Code 同一套实现；缩进、换行、注释排版都遵循 IDE 代码风格。
     * 平台对带注释与不完整 JSON 同样有效，格式化后重建折叠区。
     */
    private fun formatWithPlatform(
        psiFile: PsiFile,
        field: EditorTextField? = cardField(currentCard),
        rebuildFolding: Boolean = true
    ) {
        val target = field ?: return
        val document = target.document
        if (document.textLength == 0) {
            return
        }
        // 大正文的平台格式化要枚举注入语言并构建整篇格式模型，在 EDT 上
        // 能占用数十秒；JSON 已在小正文以外的场景改走纯文本美化，其余语言
        // 的大正文不再同步格式化，避免再次触发 IDE 的 freeze 检测。
        if (document.textLength > SYNC_FORMAT_CHARS) {
            LOG.info(
                "Skip platform formatting: chars=${document.textLength}, " +
                    "language=${languageOfField(target)}"
            )
            return
        }
        val before = document.text
        val formatted = runCatching {
            // 事件系统开启后虚拟文件是“物理文件”：格式化会改写文档，
            // 平台要求这类修改必须位于命令内，否则断言拒绝修改；
            // 文本在命令结束后读取，确保延迟格式化已经写回文档。
            WriteCommandAction.runWriteCommandAction(project) {
                val psiManager = PsiDocumentManager.getInstance(project)
                psiManager.commitDocument(document)
                CodeStyleManager.getInstance(project).reformatText(psiFile, 0, document.textLength)
                psiManager.commitDocument(document)
            }
            document.text
        }.getOrNull() ?: return
        if (formatted == before) {
            return
        }
        // 单行显示下格式化恢复的多行立即压回一行，工具栏开关与正文保持一致
        if (singleLine) {
            target.setText(toSingleLine(formatted))
        }
        if (rebuildFolding) {
            scheduleFoldRegions(target.getEditor(false), languageOfField(target))
        }
    }

    /**
     * 复制内容随当前卡片：表格模式复制表格（表头 + 当前可见行，制表符分隔），
     * 其余模式复制正文。工具栏复制与手动复制保持同一套模式语义。
     */
    private fun copyText(): String =
        if (currentCard == CARD_TABLE) tablePanel.tableText() else currentText()

    private fun copyResult() {
        val text = copyText()
        if (text.isEmpty()) {
            return
        }
        CopyPasteManager.getInstance().setContents(StringSelection(text))
    }

    private fun setWrapLines(value: Boolean) {
        wrapLines = value
        for (field in listOf(jsonField, xmlField, htmlField, markdownField, propertiesField, plainField)) {
            field.getEditor(false)?.settings?.isUseSoftWraps = value
        }
        toolbar.updateActionsAsync()
    }

    /**
     * 切换单行显示：按记住的原始正文重绘，换行压成空格或恢复原样。
     *
     * 语言取源码卡片而不是当前卡片：HTML 预览时切单行仍回到 HTML 源码编辑器。
     */
    private fun setSingleLine(value: Boolean) {
        if (singleLine == value) {
            return
        }
        singleLine = value
        lastShownBody?.let { showBody(it, languageOfCard(sourceCard)) }
        toolbar.updateActionsAsync()
    }

    override fun dispose() {
        disposed = true
        hideBundlePopup()
        loadingSpinner.stop()
        cancelPreviewRenderTimer()
        previewProcessIcon.suspend()
        previewProcessIcon.dispose()
        jsonField.getEditor(false)?.let(JsonPropertyKeyHighlighter::clear)
        htmlBrowser?.let { HtmlPreviewBridge.dispose(it) }
        htmlBrowser = null
        markdownPanel?.let { MarkdownPreviewPanelBridge.dispose(it) }
        markdownPanel = null
        markdownFile = null
        markdownFileText = null
        Disposer.dispose(disposable)
    }

    // ===== 测试钩子 =====

    internal fun ensureEditorForTest(): Editor? {
        val field = cardField(currentCard) ?: return null
        val editor = field.getEditor(true) ?: return null
        installFoldRegions(editor, languageOfCard(currentCard))
        return editor
    }

    /** 消息链接是否已挂到正文编辑器；测试用于断言阻断提示的可点击区。 */
    internal fun messageLinkActiveForTest(): Boolean =
        messageLinkHighlighter?.isValid == true

    /** 在链接文字中部模拟一次左键按下；返回是否命中并派发了事件。 */
    internal fun clickMessageLinkForTest(): Boolean {
        val editor = messageLinkEditor ?: return false
        if (editor.isDisposed || messageLinkHighlighter?.isValid != true || messageLinkStart < 0) {
            return false
        }
        val position = editor.offsetToVisualPosition(messageLinkStart + 1)
        val point = editor.visualPositionToXY(position)
        val component = editor.contentComponent
        component.dispatchEvent(
            MouseEvent(
                component,
                MouseEvent.MOUSE_PRESSED,
                System.currentTimeMillis(),
                0,
                point.x,
                point.y + editor.lineHeight / 2,
                1,
                false,
                MouseEvent.BUTTON1
            )
        )
        return true
    }

    internal fun foldRegionCountForTest(): Int = foldRegionCount()

    /** 结果 JSON 属性名语义高亮的数量。 */
    internal fun jsonKeyHighlighterCountForTest(): Int =
        jsonField.getEditor(false)?.let(JsonPropertyKeyHighlighter::count) ?: 0

    /** 第一条属性名高亮使用的前景色；应与全局 scheme 的 JSON_PROPERTY_KEY 一致。 */
    internal fun jsonKeyForegroundForTest(): Color? =
        jsonField.getEditor(false)?.let(JsonPropertyKeyHighlighter::foreground)

    internal fun jsonModeForTest(): Boolean = currentCard == CARD_JSON

    internal fun yamlModeForTest(): Boolean = currentCard == CARD_YAML

    internal fun javaModeForTest(): Boolean = currentCard == CARD_JAVA

    internal fun sqlModeForTest(): Boolean = currentCard == CARD_SQL

    internal fun imageModeForTest(): Boolean = currentCard == CARD_IMAGE

    internal fun messageModeForTest(): Boolean = currentCard == CARD_BINARY

    /** 消息卡片当前展示的提示文本；非消息卡片时返回 null。 */
    internal fun messageTextForTest(): String? {
        if (currentCard != CARD_BINARY) {
            return null
        }
        return binaryPanel.components.filterIsInstance<JLabel>().firstOrNull()?.text
    }

    internal fun attachmentVisibleForTest(): Boolean = attachmentPanel.isVisible

    /** Binary 结果附件条摘要文本；非 Binary 结果时为 null。 */
    internal fun binarySummaryForTest(): String? = binarySummaryLabel?.text

    /** Bundle 附件条摘要文本；非 bundle 结果时为 null。 */
    internal fun bundleSummaryForTest(): String? = bundleSummaryLabel?.text

    /** Bundle 条目下拉的全部标签。 */
    internal fun bundleItemLabelsForTest(): List<String> {
        val combo = bundleItemCombo ?: return emptyList()
        return (0 until combo.itemCount).map { combo.getItemAt(it).label }
    }

    /** 当前选中的 Bundle 条目编号；未选中返回 -1。 */
    internal fun selectedBundleItemIndexForTest(): Int {
        val combo = bundleItemCombo ?: return -1
        val position = combo.selectedIndex
        if (position < 0 || position >= combo.itemCount) {
            return -1
        }
        return combo.getItemAt(position).item.index
    }

    /** 模拟在条目下拉里选中指定编号的条目。 */
    internal fun selectBundleItemForTest(index: Int) {
        val combo = bundleItemCombo ?: return
        val position = (0 until combo.itemCount)
            .firstOrNull { combo.getItemAt(it).item.index == index } ?: return
        combo.selectedIndex = position
    }

    /** 当前条目的动作按钮文字。 */
    internal fun bundleItemActionTextsForTest(): List<String> =
        bundleActionsPanel?.components?.filterIsInstance<JButton>()?.map { it.text } ?: emptyList()

    /** 模拟点击当前条目的指定动作按钮（如 Load）；找不到时返回 false。 */
    internal fun clickBundleItemActionForTest(text: String): Boolean {
        val button = bundleActionsPanel?.components?.filterIsInstance<JButton>()
            ?.firstOrNull { it.text == text } ?: return false
        button.doClick(0)
        return true
    }

    /** 正在后台加载的 Bundle 条目编号。 */
    internal fun loadingBundleItemIndexesForTest(): Set<Int> = bundleLoadingIndexes.toSet()

    /** 显示行首刷新加载图标的条目编号。 */
    internal fun bundleLoadableItemIndexesForTest(): List<Int> {
        val combo = bundleItemCombo ?: return emptyList()
        return (0 until combo.itemCount)
            .map { combo.getItemAt(it) }
            .filter { bundleItemLoadIconVisible(it.item) }
            .map { it.item.index }
    }

    /** 渲染指定条目后，行首是否真的存在刷新图标（折叠显示与弹出列表都校验）。 */
    internal fun bundleItemShowsLoadIconForTest(index: Int): Boolean {
        val combo = bundleItemCombo ?: return false
        val choice = (0 until combo.itemCount)
            .map { combo.getItemAt(it) }
            .firstOrNull { it.item.index == index } ?: return false
        val list = JList<BundleItemChoice>()
        list.model = DefaultComboBoxModel<BundleItemChoice>().apply { addElement(choice) }
        val popupList = bundlePopupList ?: return false
        @Suppress("UNCHECKED_CAST")
        val popupRenderer = popupList.cellRenderer as? ListCellRenderer<BundleItemChoice>
        val popupRendered = popupRenderer
            ?.getListCellRendererComponent(list, choice, 0, false, false) as? JPanel
        if (!bundleRenderedRowHasLeadingLoadIcon(popupRendered)) {
            return false
        }
        @Suppress("UNCHECKED_CAST")
        val renderer = combo.renderer as? ListCellRenderer<BundleItemChoice> ?: return false
        val rendered = renderer.getListCellRendererComponent(list, choice, 0, false, false)
        return bundleRenderedRowHasLeadingLoadIcon(rendered as? JPanel)
    }

    /** 渲染行必须在行首（WEST）放置带图标的标签。 */
    private fun bundleRenderedRowHasLeadingLoadIcon(row: JPanel?): Boolean {
        val layout = row?.layout as? BorderLayout ?: return false
        val leading = layout.getLayoutComponent(BorderLayout.WEST) as? JLabel ?: return false
        return leading.icon != null
    }

    /** 模拟点击条目行首的刷新图标；不可加载或正在加载时返回 false。 */
    internal fun clickBundleItemLoadIconForTest(index: Int): Boolean {
        val item = currentBundle?.items?.firstOrNull { it.index == index }
            as? DebugBundleItem.Skipped ?: return false
        return triggerBundleItemLoad(item)
    }

    /** 弹出列表由视图自定义托管：点击条目不会触发平台弹层的自动收起。 */
    internal fun bundlePopupUsesCustomListForTest(): Boolean {
        val combo = bundleItemCombo ?: return false
        val list = bundlePopupList ?: return false
        return bundlePopup != null && list.model === combo.model
    }

    /** 弹出列表当前选中的条目编号；没有弹出列表或未选中时返回 -1。 */
    internal fun selectedBundlePopupItemIndexForTest(): Int {
        val list = bundlePopupList ?: return -1
        val position = list.selectedIndex
        if (position < 0 || position >= list.model.size) {
            return -1
        }
        return list.model.getElementAt(position).item.index
    }

    /** 模拟点击弹出列表中的某一行：与真实点击一样切换选中，并可选触发行首刷新图标加载。 */
    internal fun clickBundlePopupItemForTest(index: Int, onLoadIcon: Boolean = false): Boolean {
        val combo = bundleItemCombo ?: return false
        val list = bundlePopupList ?: return false
        val position = (0 until list.model.size)
            .firstOrNull { list.model.getElementAt(it).item.index == index } ?: return false
        val choice = list.model.getElementAt(position)
        selectBundleChoice(position)
        if (!onLoadIcon) {
            return combo.selectedIndex == position
        }
        return triggerBundleItemLoad(choice.item)
    }

    /** 下拉框与箭头按钮上不应残留平台 ComboPopup 的鼠标监听，否则点击会打开平台原生弹层。 */
    internal fun bundleComboDetachedFromPlatformPopupForTest(): Boolean {
        val combo = bundleItemCombo ?: return false
        val popup = combo.getPopup() ?: return false
        val mouseListener = popup.mouseListener
        val motionListener = popup.mouseMotionListener
        val components = listOf<Component>(combo) + comboBoxArrowButtons(combo)
        return components.all { component ->
            (mouseListener == null || component.mouseListeners.none { it === mouseListener }) &&
                (motionListener == null ||
                    component.mouseMotionListeners.none { it === motionListener })
        }
    }

    /** 条目弹出列表最多显示的配置行数，用于校验比平台默认（8 行）更长。 */
    internal fun bundlePopupMaxRowsForTest(): Int = BUNDLE_POPUP_MAX_ROWS

    /** 在自建弹出列表上按真实坐标派发一次左键按下，覆盖列表点击与行首刷新图标监听。 */
    internal fun dispatchBundlePopupMousePressForTest(index: Int, onLoadIcon: Boolean): Boolean {
        val list = bundlePopupList ?: return false
        val position = (0 until list.model.size)
            .firstOrNull { list.model.getElementAt(it).item.index == index } ?: return false
        val rowHeight = list.fixedCellHeight.takeIf { it > 0 } ?: JBUI.scale(24)
        if (list.width <= 0 || list.height <= 0) {
            list.setSize(JBUI.scale(320), rowHeight * list.model.size)
        }
        val x = if (onLoadIcon) JBUI.scale(4) else JBUI.scale(120)
        val y = position * rowHeight + rowHeight / 2
        val event = MouseEvent(
            list,
            MouseEvent.MOUSE_PRESSED,
            System.currentTimeMillis(),
            InputEvent.BUTTON1_DOWN_MASK,
            x,
            y,
            1,
            false,
            MouseEvent.BUTTON1
        )
        list.dispatchEvent(event)
        return true
    }

    /** Save All 按钮当前是否可用。 */
    internal fun bundleSaveAllEnabledForTest(): Boolean = bundleSaveAllButton?.isEnabled == true

    /** 当前单值 Binary 结果的保存建议文件名；非 Binary 结果时为 null。 */
    internal fun suggestedBinaryFileNameForTest(): String? {
        val binary = currentBinary ?: return null
        return saveFileName(null, binary.content)
    }

    /** 直接调用保存命名入口；用于表驱动覆盖同族后缀与冲突边界。 */
    internal fun saveFileNameForTest(name: String?, bytes: ByteArray): String =
        saveFileName(name, bytes)

    /** 保存命名的同族映射 key；用于回归校验它们都是探测器实际输出的规范扩展名。 */
    internal fun extensionFamilyKeysForTest(): Set<String> = EXTENSION_FAMILIES.keys

    /** 当前条目对应的保存建议文件名；非 Binary 条目返回 null。 */
    internal fun suggestedBundleFileNameForTest(): String? {
        val item = currentBundleItem as? DebugBundleItem.Binary ?: return null
        return saveFileName(item.name, item.bytes())
    }

    /** 直接把当前选中的 Binary 条目写到指定文件；用于绕过文件对话框验证保存逻辑。 */
    internal fun saveSelectedBundleItemToForTest(target: File): Boolean {
        val item = currentBundleItem as? DebugBundleItem.Binary ?: return false
        return writeBytes(target, item.bytes()) == null
    }

    /** 直接把 Bundle 里全部 Binary 条目写到指定目录；用于绕过目录选择验证 Save All。 */
    internal fun saveAllBundleItemsToForTest(directory: File): List<File> {
        val bundle = currentBundle ?: return emptyList()
        return writeBundleItems(bundle.items.filterIsInstance<DebugBundleItem.Binary>(), directory).files
    }

    /** 当前结果是否停留在 JSON 表格视图。 */
    internal fun tableModeForTest(): Boolean = currentCard == CARD_TABLE

    /** JSON 表格入口是否可用（只有 JSON 结果）。 */
    internal fun tableAvailableForTest(): Boolean = tableAvailable()

    /** 模拟点击工具栏的表格开关。 */
    internal fun toggleTableForTest() {
        if (currentCard == CARD_TABLE) showJsonSource() else showTable()
    }

    /** 表格卡片；表头/行数据与只读属性都从它断言。 */
    internal fun tablePanelForTest(): JsonTablePanel = tablePanel

    /** 元信息行边框内边距：四周应至少有 1px 描边。 */
    internal fun metaBorderInsetsForTest(): Insets = metaPanel.insets

    /** 状态胶囊在元信息边框内的上下留白；两者相等说明胶囊在框内竖直居中。 */
    internal fun metaPillVerticalMarginsForTest(): Pair<Int, Int> {
        val top = SwingUtilities.convertPoint(statusBadge, 0, 0, metaPanel).y
        val bottom = metaPanel.height - top - statusBadge.height
        return top to bottom
    }

    /** 元信息行背景：应为动态主题色，亮色主题下不能是编辑器深色底。 */
    internal fun metaBackgroundForTest(): Color = metaPanel.background

    /** 当前结果是否使用 XML 源码编辑器。 */
    internal fun xmlModeForTest(): Boolean = currentCard == CARD_XML

    /** 当前结果是否使用 HTML 源码编辑器（不是 JCEF 预览卡片）。 */
    internal fun htmlSourceModeForTest(): Boolean = currentCard == CARD_HTML_SOURCE

    /** 当前源码编辑器的文件类型；XML/HTML 结果应为对应平台文件类型。 */
    internal fun currentFileTypeForTest(): FileType? = cardField(currentCard)?.fileType

    /** 当前结果是否识别为 HTML：决定预览按钮是否可用。 */
    internal fun htmlPreviewAvailableForTest(): Boolean = htmlSource != null

    /** 当前正文是否处于预览卡片（HTML 源码或 Markdown 渲染页）。 */
    internal fun htmlPreviewShownForTest(): Boolean = currentCard == CARD_HTML

    /** 当前结果是否被识别为 Markdown。 */
    internal fun markdownModeForTest(): Boolean = displayLanguage == ResultLanguage.MARKDOWN

    /** 当前是否停在 Markdown 源码编辑器（而不是预览卡片）。 */
    internal fun markdownSourceModeForTest(): Boolean = currentCard == CARD_MARKDOWN

    /** Markdown 的默认预览偏好是否开启。 */
    internal fun markdownPreviewEnabledForTest(): Boolean = markdownPreview

    /** 模拟点击工具栏的预览开关。 */
    internal fun togglePreviewForTest(state: Boolean) = setPreviewShown(state)

    /** 当前预览渲染状态；驱动遮罩动画与工具栏图标角标。 */
    internal fun previewRenderStateForTest(): PreviewRenderState = previewRenderState

    /** 渲染中遮罩是否可见。 */
    internal fun previewOverlayVisibleForTest(): Boolean = previewOverlay.isVisible

    /** 直接切换预览渲染状态：不依赖 JCEF，验证遮罩显隐与状态联动。 */
    internal fun forcePreviewRenderStateForTest(state: PreviewRenderState) =
        setPreviewRenderState(state, if (state == PreviewRenderState.RENDERING) 60_000 else 0)

    internal fun lineNumbersShownForTest(): Boolean =
        cardField(currentCard)?.getEditor(true)?.settings?.isLineNumbersShown ?: false

    internal fun fontFamilyForTest(): String? =
        cardField(currentCard)?.getEditor(true)?.colorsScheme?.editorFontName

    internal fun textForTest(): String = currentText()

    /** 工具栏复制按钮实际写入剪贴板的文本。 */
    internal fun copyTextForTest(): String = copyText()

    /** 当前是否停在执行中的加载卡片。 */
    internal fun loadingShownForTest(): Boolean = currentCard == CARD_LOADING

    /** 加载卡片的主/副文案；副文案为空表示未传详情。 */
    internal fun loadingTextsForTest(): Pair<String, String> =
        loadingTitleLabel.text to loadingDetailLabel.text

    /** 加载动画是否在运行。 */
    internal fun loadingAnimationRunningForTest(): Boolean = loadingSpinner.isRunning()

    /** 加载卡片是否给出取消/停止按钮。 */
    internal fun loadingCancellableForTest(): Boolean = cancelInvokeButton.isVisible

    /** 加载卡片上按钮的当前文案（Cancel / Stop）。 */
    internal fun loadingCancelLabelForTest(): String = cancelInvokeButton.text

    /** 取消按钮是否可点击；点击后立刻禁用，避免重复取消。 */
    internal fun cancelInvokeEnabledForTest(): Boolean = cancelInvokeButton.isEnabled

    /** 模拟点击取消按钮。 */
    internal fun cancelInvokeClickForTest() {
        cancelInvokeButton.doClick()
    }

    /** 模拟点击结果工具栏的 Format；按当前卡片语言分派。 */
    internal fun formatForTest() = formatCurrent()

    /** 当前卡片是否可用格式化动作。 */
    internal fun formatAvailableForTest(): Boolean = formatAvailable()

    /** 单行显示开关的当前状态。 */
    internal fun singleLineForTest(): Boolean = singleLine

    /** 切换单行显示：正文换行压成空格，便于断言复制内容。 */
    internal fun setSingleLineForTest(value: Boolean) = setSingleLine(value)

    /** 结果工具栏的动作文案；用于确认折叠/展开动作已移除、单行动作已加入。 */
    internal fun toolbarActionTextsForTest(): List<String> =
        toolbarActions.map { it.templatePresentation.text }

    /** 字段注释开关的当前状态；默认关闭。 */
    internal fun commentsEnabledForTest(): Boolean = showComments

    /** 切换字段注释开关，验证行尾注释数量。 */
    internal fun setCommentsForTest(value: Boolean) = setShowComments(value)

    /** 模拟工具栏点击字段注释开关：非 JSON 视图会自动切回 JSON 并开启。 */
    internal fun toggleCommentsForTest(value: Boolean) = applyCommentToggle(value)

    /** 当前源码编辑器中的字段注释 inlay 数量（JSON/XML/YAML/Properties）。 */
    internal fun commentInlayCountForTest(): Int =
        cardField(currentCard)?.getEditor(true)?.let { JsonFieldComments.count(it) } ?: 0

    /** 结果 JSON 背后的虚拟 PSI 文件；用于验证悬停 key 的字段文档。 */
    internal fun jsonPsiFileForTest(): PsiFile {
        ensureResultPsiReady(ResultLanguage.JSON)
        return requireNotNull(jsonPsiFile) { "JSON PSI is not ready" }
    }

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

    /** 数据类型下拉框是否贴在元信息行最右侧，且不在胶囊行里。 */
    internal fun kindLabelOnRightForTest(): Boolean {
        val layout = metaPanel.layout as? BorderLayout ?: return false
        val area = layout.getLayoutComponent(BorderLayout.EAST) as? JPanel ?: return false
        return area.components.lastOrNull() === kindCombo
    }

    /** 当前结果是否提供 SpEL 表达式入口（只有 JSON 结果）。 */
    internal fun expressionToggleVisibleForTest(): Boolean = originalJsonBody != null

    /** 当前正文是否走纯文本渲染（超过展示阈值）。 */
    internal fun rawDisplayForTest(): Boolean = rawDisplay

    /** 模拟点击工具栏 Format Result。 */
    internal fun formatResultForTest() = formatCurrent()

    /** 当前是否使用 Properties 源码编辑器。 */
    internal fun propertiesModeForTest(): Boolean = currentCard == CARD_PROPERTIES

    /** 表达式图标是否位于正文右侧工具栏的第一个位置。 */
    internal fun expressionToggleFirstOnToolbarForTest(): Boolean =
        toolbarActions.firstOrNull() === expressionAction

    internal fun expressionBarVisibleForTest(): Boolean = expressionBar.isVisible

    /** 表达式栏顶部与胶囊行的间距：必须留白，否则输入框上边框会被胶囊行压住。 */
    internal fun expressionBarTopInsetForTest(): Int = expressionBar.insets.top

    internal fun toggleExpressionBarForTest() = setExpressionBarVisible(!expressionBar.isVisible)

    internal fun appliedExpressionsForTest(): List<String> =
        appliedExpressions.map { it.expression }

    internal fun expressionInputForTest(): String = expressionBar.inputTextForTest()

    internal fun expressionSyntaxErrorForTest(): String? = expressionBar.syntaxErrorForTest()

    /** 表达式输入框当前描边色：空输入聚焦蓝、语法正确绿、语法错误红。 */
    internal fun expressionBorderColorForTest(): Color = expressionBar.shellLineColorForTest()

    /** 求值中尾部待定胶囊的文本；null 表示没有待定胶囊。 */
    internal fun pendingExpressionPillTextForTest(): String? = expressionBar.pendingPillTextForTest()

    /** 待定胶囊内部的扫光是否在走。 */
    internal fun pendingExpressionPillAnimatingForTest(): Boolean =
        expressionBar.pendingPillAnimatingForTest()

    /** 关闭动画是否已开始（胶囊正在淡出，结果尚未回退）。 */
    internal fun expressionPillClosingForTest(): Boolean = expressionBar.closingForTest()

    /** 点击最后一条胶囊的关闭按钮：走完整退场动画。 */
    internal fun closeLastExpressionAnimatedForTest() = expressionBar.closePillAnimatedForTest()

    /** 把退场动画直接推到终点：测试不依赖真实时钟。 */
    internal fun finishExpressionPillExitForTest() = expressionBar.finishPillExitForTest()

    internal fun focusExpressionInputForTest(focused: Boolean) =
        expressionBar.focusInputForTest(focused)

    internal fun setExpressionInputForTest(text: String) = expressionBar.setInputForTest(text)

    internal fun submitExpressionForTest() = expressionBar.submitForTest()

    internal fun removeLastExpressionForTest() = removeLastExpression()

    internal fun expressionPillCountForTest(): Int = expressionBar.pillCountForTest()

    /** 点击 `+N` 时展示的被折叠表达式；只读列表。 */
    internal fun hiddenExpressionPillsForTest(): List<String> = expressionBar.hiddenPillsForTest()

    /** 当前宽度下直接显示的胶囊表达式；不含 `+N`。 */
    internal fun visibleExpressionPillsForTest(): List<String> = expressionBar.visiblePillsForTest()

    /** 胶囊行可用的像素宽度：圆角壳内容宽度的一半。 */
    internal fun expressionPillsBudgetForTest(): Int = expressionBar.pillsBudgetForTest()

    /** 胶囊行请求的宽度：超过可用宽度就会被裁掉。 */
    internal fun expressionPillsRowWidthForTest(): Int = expressionBar.pillsRowWidthForTest()

    /** 最后一条胶囊实际显示的文本；超宽时已按像素省略。 */
    internal fun lastExpressionPillTextForTest(): String? = expressionBar.lastPillTextForTest()

    internal fun lastExpressionPillWidthForTest(): Int? = expressionBar.lastPillWidthForTest()

    internal fun lastExpressionPillClosableForTest(): Boolean =
        expressionBar.lastPillClosableForTest()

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

    /** 当前数据类型文字；用于验证 Json/Txt/Html/Xml/Image 的映射。 */
    internal fun kindTextForTest(): String = currentKind.text

    /** 当前数据类型文字颜色；应与平台文件类型图标主色一致。 */
    internal fun kindColorForTest(): Color = currentKind.color

    /** 当前数据类型图标；应为平台文件类型图标。 */
    internal fun kindIconForTest(): Icon? = currentKind.icon

    /** 数据类型文字字体；应与元信息胶囊使用同一个字体。 */
    internal fun kindFontForTest(): Font = pillFont

    /** 元信息行右侧留白；数据类型文字应贴近面板右边缘。 */
    internal fun kindAreaRightGapForTest(): Int = metaPanel.insets.right

    /** 折叠显示的类型文字对齐：右对齐才能贴住元信息行最右侧。 */
    internal fun kindFoldedAlignmentForTest(): Int {
        val option = kindCombo.selectedItem as? KindOption ?: KindOption(null)
        val rendered = kindRenderer.getListCellRendererComponent(JList(), option, -1, false, false)
        return (rendered as? JLabel)?.horizontalAlignment ?: -1
    }

    /** 折叠显示的右侧内边距：贴右但不能贴死，否则最后一个字符会被组件边缘裁掉。 */
    internal fun kindFoldedRightInsetForTest(): Int {
        val option = kindCombo.selectedItem as? KindOption ?: KindOption(null)
        val rendered = kindRenderer.getListCellRendererComponent(JList(), option, -1, false, false)
        // 校验带参版本：文本布局走的是这条路径
        return (rendered as? JComponent)?.getInsets(Insets(0, 0, 0, 0))?.right ?: -1
    }

    /** 折叠显示（当前类型文字）的背景：应为主题动态色，不能是编辑器背景或旧主题缓存色。 */
    internal fun kindFoldedBackgroundForTest(): Color? {
        val option = kindCombo.selectedItem as? KindOption ?: KindOption(null)
        val rendered = kindRenderer.getListCellRendererComponent(JList(), option, -1, false, false)
        return (rendered as? JComponent)?.background
    }

    /** 数据类型下拉自身的背景色；用于校验它不跟随编辑器配色方案。 */
    internal fun kindComboBackgroundForTest(): Color = kindCombo.background

    /** 当前实际展示的正文；格式转换后返回转换结果。 */
    internal fun shownBodyForTest(): String? = lastShownBody

    /** 当前展示正文是否由 JSON ↔ YAML ↔ XML 转换生成。 */
    internal fun displayConvertedForTest(): Boolean = displayConverted

    /** 布局后数据类型下拉是否贴住元信息行右缘（箭头不再占位）。 */
    internal fun kindComboFlushRightForTest(): Boolean {
        val area = (metaPanel.layout as? BorderLayout)
            ?.getLayoutComponent(BorderLayout.EAST) as? JPanel ?: return false
        area.doLayout()
        return kindCombo.x + kindCombo.width == area.width
    }

    /** 下拉箭头按钮数量；平台 ComboBox 的箭头是组件里的 JButton。 */
    internal fun kindArrowButtonCountForTest(): Int = kindArrowButtons().size

    /** 箭头的可见性；箭头已隐藏，类型文字成为最右侧元素。 */
    internal fun kindArrowButtonVisibleForTest(): Boolean =
        kindArrowButtons().firstOrNull()?.isVisible ?: false

    /** 箭头按钮宽度；隐藏后应不占宽度。 */
    internal fun kindArrowButtonWidthForTest(): Int =
        kindArrowButtons().firstOrNull()?.preferredSize?.width ?: 0

    /**
     * 模拟平台绘制当前值时覆盖前景色，返回折叠显示组件实际使用的颜色。
     *
     * DarculaComboBoxUI.paintCurrentValue 会 setForeground 覆盖渲染组件颜色，
     * 这里用与折叠显示相同的 index=-1 渲染，验证类型色不会被冲掉。
     */
    internal fun kindValueForegroundAfterRepaintForTest(): Color? {
        val selected = kindCombo.selectedItem as? KindOption ?: return null
        val rendered = kindRenderer.getListCellRendererComponent(JList(), selected, -1, false, false)
        val label = rendered as? JBLabel ?: return null
        label.foreground = Color.BLACK
        return label.foreground
    }

    /** 下拉项文字；第一项是 Auto，其后是各语言。 */
    internal fun kindOptionsForTest(): List<String> {
        val model = kindCombo.model
        return (0 until model.size).map { optionLabel(model.getElementAt(it)) }
    }

    /** 下拉项渲染出的文字、字体与颜色；用于校验与右上角类型文字一致。 */
    internal fun kindOptionVisualForTest(label: String?): Triple<String, Font, Color>? {
        val model = kindCombo.model
        val option = (0 until model.size)
            .map { model.getElementAt(it) }
            .firstOrNull { if (label == null) it.language == null else it.language?.label == label }
            ?: return null
        val rendered = kindRenderer.getListCellRendererComponent(JList(), option, 0, false, false)
        val visualLabel = rendered as? JBLabel ?: return null
        return Triple(visualLabel.text, visualLabel.font, visualLabel.foreground)
    }

    /** 模拟在下拉框里选一项：null 表示 Auto。 */
    internal fun selectKindForTest(label: String?) {
        val model = kindCombo.model
        val index = (0 until model.size).firstOrNull { index ->
            val option = model.getElementAt(index)
            if (label == null) option.language == null else option.language?.label == label
        } ?: return
        kindCombo.selectedIndex = index
    }

    /** 当前结果是否提供数据类型切换入口；失败与提示正文不提供。 */
    internal fun kindSwitchableForTest(): Boolean = kindCombo.isEnabled

    /** 数据类型下拉的悬停说明：写明自动识别还是手动选择。 */
    internal fun kindHintForTest(): String? = kindCombo.toolTipText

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

    /**
     * 数据类型下拉项渲染：与右上角当前类型同字体、同图标、同颜色。
     *
     * 折叠显示（index < 0）的 Auto 项直接展示自动识别的结果，弹出列表里
     * 才写成 `Auto (Txt)`；列表项沿用平台背景，文字保持类型色。
     */
    private inner class KindOptionRenderer : ListCellRenderer<KindOption> {
        override fun getListCellRendererComponent(
            list: JList<out KindOption>?,
            value: KindOption?,
            index: Int,
            selected: Boolean,
            cellHasFocus: Boolean
        ): Component {
            val option = value ?: return JBLabel()
            val visual = option.language?.let { visualOf(it) } ?: autoKind
            val autoLabel = option.language == null && index >= 0
            val text = if (autoLabel) "Auto (${visual.text})" else visual.text
            return object : JBLabel(text) {
                // ComboBox 绘制当前值时会调用 setForeground 覆盖类型色，
                // 这里固定返回类型色，保证切换数据类型后颜色不丢
                override fun getForeground(): Color = visual.color

                // 平台绘制当前值时会清空 JLabel 的 border，内边距必须由 insets 提供；
                // BasicLabelUI 排文本只走带参 getInsets(Insets)，而 JComponent 无 border 时
                // 该实现会把 insets 归零，所以两个版本都要覆写，右侧留白才真正生效
                override fun getInsets(): Insets = JBUI.insets(0, 4, 0, 6)

                override fun getInsets(insets: Insets?): Insets =
                    (insets ?: Insets(0, 0, 0, 0)).apply { set(0, JBUI.scale(4), 0, JBUI.scale(6)) }
            }.apply {
                icon = visual.icon
                font = pillFont
                iconTextGap = JBUI.scale(3)
                if (index < 0) {
                    // 折叠显示铺满整个下拉宽度，右对齐才能让文字贴住元信息行右缘
                    horizontalAlignment = SwingConstants.RIGHT
                    // 不透明主题底色：避免 ComboBox UI 用旧主题色填充出黑块
                    isOpaque = true
                    background = JBColor.PanelBackground
                } else if (list != null) {
                    // 弹出列表需要可见的选中背景；折叠显示由 ComboBox 自己绘制
                    isOpaque = true
                    background = if (selected) list.selectionBackground else list.background
                }
            }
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

    /** 结果正文语言：决定源码编辑器、折叠策略与数据类型选项文字。 */
    private enum class ResultLanguage(val label: String) {
        JSON("Json"),
        XML("Xml"),
        HTML("Html"),
        MARKDOWN("Markdown"),
        YAML("Yaml"),
        PROPERTIES("Properties"),
        JAVA("Java"),
        SQL("Sql"),
        TEXT("Txt")
    }

    /** 一条折叠区：起止偏移与折叠后的占位文本。 */
    private data class FoldRange(val start: Int, val end: Int, val placeholder: String)

    /** 数据类型视觉：文字、平台文件类型图标与配色。 */
    private data class KindVisual(val text: String, val color: Color, val icon: Icon?)

    /** 数据类型下拉项：[language] 为 null 表示自动识别。 */
    private data class KindOption(val language: ResultLanguage?)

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

        /**
         * 给 JCEF 浏览器挂主框架渲染回调：开始 / 结束 / 出错时通知视图。
         *
         * 回调在 JCEF 线程触发，由调用方切回 EDT。只在浏览器首次创建后挂一次；
         * `loadHTML` 内部走真实导航（loadURL），因此能收到完整的加载事件。
         */
        fun attachLoadListener(
            browser: Any,
            onLoading: () -> Unit,
            onLoaded: () -> Unit,
            onError: () -> Unit
        ) {
            runCatching {
                val jb = browser as? JBCefBrowser ?: return
                val handler = object : CefLoadHandlerAdapter() {
                    override fun onLoadStart(
                        cefBrowser: CefBrowser,
                        frame: CefFrame,
                        transitionType: CefRequest.TransitionType
                    ) {
                        if (frame.isMain) onLoading()
                    }

                    override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame, statusCode: Int) {
                        if (frame.isMain) onLoaded()
                    }

                    override fun onLoadError(
                        cefBrowser: CefBrowser,
                        frame: CefFrame,
                        errorCode: CefLoadHandler.ErrorCode,
                        errorText: String,
                        errorURL: String
                    ) {
                        if (frame.isMain && errorCode != CefLoadHandler.ErrorCode.ERR_ABORTED) onError()
                    }
                }
                jb.getJBCefClient().addLoadHandler(handler, jb.getCefBrowser())
            }
        }

        fun dispose(browser: Any) {
            runCatching { (browser as? JBCefBrowser)?.dispose() }
        }
    }

    /**
     * 内置 Markdown 预览宿主桥：只在真正预览时才加载 Markdown 插件的类。
     *
     * 预览宿主就是 IDE 自带 Markdown 预览用的那个面板：页面骨架、内置样式表、
     * `copy-button.js` 与 BrowserPipe 剪贴板桥都由它提供，插件侧不需要再写一套。
     * 类引用集中在本对象里，插件被禁用时只在调用时抛错并被 [runCatching] 吞掉，
     * 不会拖垮结果面板的类加载。
     */
    private object MarkdownPreviewPanelBridge {
        /** 取插件注册的宿主（JCEF 可用时即 JCEF 面板）。 */
        fun create(project: Project, file: VirtualFile): Any? {
            val provider = runCatching {
                MarkdownHtmlPanelProvider.getAvailableProviders().firstOrNull()
            }.getOrNull() ?: return null
            // 带正文的重载要求两个参数非空，JCEF 不可用时抛异常；
            // 退到无参重载至少还能拿到一个能解析绝对资源的宿主
            return runCatching { provider.createHtmlPanel(project, file) }.getOrNull()
                ?: runCatching { provider.createHtmlPanel() }.getOrNull()
        }

        fun component(panel: Any): JComponent? = (panel as? MarkdownHtmlPanel)?.component

        /**
         * 第二个参数是源码光标偏移（结果面板没有对应的编辑器，固定传 0），
         * 第三个是文档基准，与创建宿主时传的是同一个虚拟文件。
         */
        fun load(panel: Any, html: String, file: VirtualFile?): Boolean = runCatching {
            val markdown = panel as MarkdownHtmlPanel
            if (file != null) markdown.setHtml(html, 0, file) else markdown.setHtml(html, 0)
            true
        }.isSuccess

        fun dispose(panel: Any) {
            runCatching { (panel as? MarkdownHtmlPanel)?.dispose() }
        }
    }

    private companion object {
        private const val CARD_JSON = "json"
        private const val CARD_XML = "xml"
        private const val CARD_HTML_SOURCE = "html-source"
        private const val CARD_YAML = "yaml"
        private const val CARD_PROPERTIES = "properties"
        private const val CARD_JAVA = "java"
        private const val CARD_SQL = "sql"
        private const val CARD_MARKDOWN = "markdown"
        private const val CARD_PLAIN = "plain"
        private const val CARD_HTML = "html"
        private const val CARD_TABLE = "table"
        private const val CARD_BINARY = "binary"
        private const val CARD_IMAGE = "image"
        private const val CARD_LOADING = "loading"

        /** 预览卡片里的两个宿主：自建 JCEF 与内置 Markdown 面板。 */
        private const val HOST_JCEF = "jcef"
        private const val HOST_MARKDOWN = "markdown"

        /** HTML 渲染兜底时长：JCEF 未回调渲染完成时按成功收尾（毫秒）。 */
        private const val PREVIEW_RENDER_BACKSTOP_MS = 4000

        /** Markdown 内置面板无渲染回调，遮罩停留该时长后按成功收尾（毫秒）。 */
        private const val MARKDOWN_RENDER_SETTLE_MS = 900
        private const val JSON_FILE_NAME = "lucky-result.json"
        private const val XML_FILE_NAME = "lucky-result.xml"
        private const val HTML_FILE_NAME = "lucky-result.html"
        private const val YAML_FILE_NAME = "lucky-result.yaml"
        private const val PROPERTIES_FILE_NAME = "lucky-result.properties"
        private const val JAVA_FILE_NAME = "lucky-result.java"
        private const val SQL_FILE_NAME = "lucky-result.sql"
        private const val MARKDOWN_FILE_NAME = "lucky-result.md"
        private const val ERROR_BADGE_TEXT = "ERROR"
        private const val SUCCESS_BADGE_TEXT = "SUCCESS"
        private const val JSON_BADGE_TEXT = "Json"
        private const val TXT_BADGE_TEXT = "Txt"
        private const val HTML_BADGE_TEXT = "Html"
        private const val XML_BADGE_TEXT = "Xml"
        private const val YAML_BADGE_TEXT = "Yaml"
        private const val PROPERTIES_BADGE_TEXT = "Properties"
        private const val JAVA_BADGE_TEXT = "Java"
        private const val SQL_BADGE_TEXT = "Sql"
        private const val MARKDOWN_BADGE_TEXT = "Markdown"

        /** 自动识别中纯文本的 kind 名。 */
        private const val KIND_TEXT = "text"

        /** 二进制与本地文件的 kind 名：没有可切换的文本语言。 */
        private const val KIND_BINARY = "binary"
        private const val KIND_FILE = "file"

        /** 集合结果的 kind 名：条目清单与未传输占位。 */
        private const val KIND_BUNDLE = "bundle"
        private const val KIND_SKIPPED = "skipped"

        /** Bundle 保存文件名清洗：非法字符、占位名与长度上限。 */
        private const val INVALID_FILE_NAME_CHARS = "<>:\"/\\|?*"
        private val BARE_INDEX_NAME = Regex("""\[\d+]""")
        private const val MAX_BUNDLE_FILE_NAME = 120

        /** 常见文件系统的单名称字节上限更低，字符上限之外再按 UTF-8 字节兜底。 */
        private const val MAX_BUNDLE_FILE_NAME_BYTES = 200

        /** 扩展名以字母开头且不超过 16 个字符；数字后缀（如 2026）不算扩展名。 */
        private val PLAUSIBLE_FILE_EXTENSION = Regex("[A-Za-z][A-Za-z0-9]{0,15}")

        /** 含数字开头、短后缀等无法用普通规则覆盖的已知扩展名。 */
        private val KNOWN_FILE_EXTENSIONS = setOf(
            "7z", "apk", "avi", "avif", "bmp", "bz2", "class", "csv", "doc", "docx",
            "epub", "exe", "gif", "gz", "heic", "htm", "html", "ico", "jar", "java",
            "jpeg", "jpg", "json", "mov", "mp3", "mp4", "msg", "odp", "ods", "odt",
            "ole", "pdf", "plist", "png", "ppt", "pptx", "properties", "props", "ps",
            "rar", "rss", "rtf", "sql", "sqlite", "svg", "tar", "text", "tif", "tiff",
            "txt", "war", "wav", "webp", "xhtml", "xls", "xlsx", "xml", "xsd", "xsl",
            "xslt", "xz", "yaml", "yml", "zip"
        )

        /**
         * 同族扩展名：探测结果只是别名，或比名称更粗的容器格式。
         *
         * 映射的 key 必须是探测器输出的规范扩展名，匹配时双向检查；新增常见派生后缀时
         * 需同步补充并补表驱动用例。ZIP 头无法区分 docx/xlsx/ear/whl/xpi 等 zip 包，
         * XML 头无法区分 xsd/svg/带 XML 声明的 xhtml，OLE 头无法区分 doc/xls/ppt，
         * GZIP 头无法区分 tgz/svgz；这些情况保留名称，避免把真实文档改成
         * `.zip`/`.xml`/`.gz`。
         */
        private val EXTENSION_FAMILIES = mapOf(
            "jpg" to setOf("jpeg"),
            "tiff" to setOf("tif"),
            "html" to setOf("htm", "xhtml"),
            "yaml" to setOf("yml"),
            "md" to setOf("markdown", "mkd", "mdown"),
            "properties" to setOf("props", "ini", "cfg", "conf"),
            "xml" to setOf("xsd", "xsl", "xslt", "rss", "plist", "svg", "xhtml"),
            "gz" to setOf("tgz", "svgz"),
            "zip" to setOf(
                "docx", "docm", "xlsx", "xlsm", "pptx", "pptm", "odt", "ods", "odp",
                "epub", "jar", "war", "ear", "apk", "aar", "kmz", "ipa",
                "egg", "nupkg", "vsix", "whl", "xpi"
            ),
            "ole" to setOf("doc", "xls", "ppt", "msg")
        )

        /** 名称声明了明确的二进制/文档格式：内容实为普通文本时仍按内容改成 `.txt`。 */
        private val BINARY_FILE_EXTENSIONS = setOf(
            "7z", "aar", "apk", "avi", "avif", "bin", "bmp", "bz2", "class", "dll",
            "dmg", "doc", "docm", "docx", "dylib", "ear", "egg", "elf", "epub", "exe",
            "flac", "gif", "gz", "heic", "ico", "ipa", "iso", "jar", "jpeg", "jpg",
            "kmz", "mov", "mp3", "mp4", "msg", "msi", "nupkg", "odp", "ods", "odt",
            "ogg", "ole", "otf", "pdf", "png", "ppt", "pptm", "pptx", "ps", "psd",
            "rar", "rtf", "so", "sqlite", "svgz", "tar", "tgz", "tif", "tiff", "ttf",
            "vsix", "war", "wav", "webm", "webp", "whl", "wmv", "woff", "woff2",
            "xls", "xlsm", "xlsx", "xpi", "xz", "zip"
        )

        /**
         * 已知的结构化文本格式后缀：内容实为普通文本时仍按冲突改成 `.txt`。
         * 规范后缀 `properties` 仍视为结构化文本：普通文本（如 `hello`）会改成 `.txt`，
         * 符合声明格式的 entry（`a=1`、`a: 1`、`a 1`、续行）与纯注释内容由声明格式校验保留原名。
         * properties 的常见别名（`props`/`ini`/`cfg`/`conf`）按自定义配置文本后缀处理，
         * 与 `.md`、`.log` 一样在内容为普通文本时保留原名。
         */
        private val STRUCTURED_TEXT_FILE_EXTENSIONS = setOf(
            "htm", "html", "java", "json", "plist", "properties", "rss",
            "sql", "svg", "xhtml", "xml", "xsd", "xsl", "xslt", "yaml", "yml"
        )

        /** 声明为这些规范格式后缀且内容符合该格式时保留名称（不含 properties 别名）。 */
        private val DECLARED_STRUCTURED_TEXT_EXTENSIONS = setOf("properties", "yaml", "yml")

        /** 下载/备份临时后缀：识别出内容类型且剥离后不是隐藏点文件时剥离，避免 `page.html.bak` 重写成重复后缀。 */
        private val TRANSIENT_FILE_SUFFIXES = setOf(
            "bak", "crdownload", "download", "old", "orig", "part", "partial", "temp", "tmp"
        )

        /** Windows 设备名不能作为文件名主干，统一加下划线前缀。 */
        private val WINDOWS_RESERVED_FILE_NAMES = setOf(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
        )

        /** 保存反馈的最短显示时间：避免小文件写入时动画一闪而过。 */
        private const val MIN_SAVE_FEEDBACK_MS = 300L

        /** 格式化正文缓存的最大条数：够覆盖表达式栈回退，又不让大结果长期占内存。 */
        private const val MAX_FORMATTED_CACHE = 6

        /**
         * 平台格式化允许在 EDT 同步执行的正文上限（字符）。
         * 实测平台格式化 5KB 约 44ms、20KB 约 100ms；再大改走后台/纯文本
         * 美化（[PRETTY_JSON]）或跳过平台格式化，避免 JSON Schema 注入扫描
         * 与整篇格式模型在 EDT 上占用数十秒。
         */
        private const val SYNC_FORMAT_CHARS = 20_000

        /**
         * 补全模型允许在 EDT 同步解析的正文上限（字符）。
         * 超过后改为后台解析，避免结果上屏时冻住表达式胶囊动画。
         */
        private const val MODEL_PARSE_ON_EDT_MAX_CHARS = 200_000

        /** 补全模型的最大解析正文；更大的结果只保留返回值静态结构。 */
        private const val MODEL_PARSE_MAX_CHARS = DebugRenderLimits.MAX_RENDERED_CHARS

        /**
         * 基于 PSI 的 EDT 后处理（折叠、属性名高亮、行尾注释）的正文上限。
         * 超过后跳过这些装饰，避免大结果上屏时冻结界面；正文仍可滚动、复制与搜索。
         */
        private const val PSI_FEATURES_MAX_CHARS = 500_000

        /** 纯文本渲染下 JSON 格式化：不建 PSI，直接输出带缩进的 JSON。 */
        private val PRETTY_JSON = GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create()

        /** 数据类型文字配色：与平台文件类型图标的主色一致（浅色/深色主题）。 */
        private val JSON_KIND_COLOR = JBColor(Color(0x834DF0), Color(0xB589EC))
        private val HTML_KIND_COLOR = JBColor(Color(0x369650), Color(0x57965C))
        private val XML_KIND_COLOR = JBColor(Color(0xE66D17), Color(0xC77D55))
        private val YAML_KIND_COLOR = JBColor(Color(0xC26B0A), Color(0xD99A4A))
        private val PROPERTIES_KIND_COLOR = JBColor(Color(0x5E7A4A), Color(0x9DBB8A))
        private val JAVA_KIND_COLOR = JBColor(Color(0xB0701C), Color(0xD0A15E))
        private val SQL_KIND_COLOR = JBColor(Color(0x2A7E3B), Color(0x5FA36D))
        private val MARKDOWN_KIND_COLOR = JBColor(Color(0x2B7FD4), Color(0x7FB4F0))
        private val TEXT_KIND_COLOR = JBColor(Color(0x6C707E), Color(0xCED0D6))
        private val NEUTRAL_KIND_COLOR = TEXT_KIND_COLOR
        private val TEXT_KIND = KindVisual(TXT_BADGE_TEXT, TEXT_KIND_COLOR, kindIcon("txt"))
        private val JSON_KIND = KindVisual(JSON_BADGE_TEXT, JSON_KIND_COLOR, kindIcon("json"))
        private val XML_KIND = KindVisual(XML_BADGE_TEXT, XML_KIND_COLOR, kindIcon("xml"))
        private val HTML_KIND = KindVisual(HTML_BADGE_TEXT, HTML_KIND_COLOR, kindIcon("html"))
        private val YAML_KIND = KindVisual(YAML_BADGE_TEXT, YAML_KIND_COLOR, kindIcon("yaml"))
        private val PROPERTIES_KIND =
            KindVisual(PROPERTIES_BADGE_TEXT, PROPERTIES_KIND_COLOR, kindIcon("properties"))
        private val JAVA_KIND = KindVisual(JAVA_BADGE_TEXT, JAVA_KIND_COLOR, kindIcon("java"))
        private val SQL_KIND = KindVisual(SQL_BADGE_TEXT, SQL_KIND_COLOR, kindIcon("sql"))
        private val MARKDOWN_KIND =
            KindVisual(MARKDOWN_BADGE_TEXT, MARKDOWN_KIND_COLOR, kindIcon("md"))

        /** 类型的平台文件类型图标：按扩展名取，缺失时回退纯文本图标。 */
        private fun kindIcon(extension: String): Icon =
            FileTypeManager.getInstance().getFileTypeByExtension(extension.lowercase(Locale.ROOT)).icon
                ?: AllIcons.FileTypes.Text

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

        /** 收起态：与工具栏其他图标一致的中性灰，`#` 与括号不再分色。 */
        private val EXPRESSION_ICON_NORMAL = SpelExpressionIcon(
            bracket = JBColor(Color(0x6C707E), Color(0xA8A8A8)),
            hash = JBColor(Color(0x6C707E), Color(0xA8A8A8))
        )

        /** 展开态：括号用 SpEL 紫，`#` 用提亮的定界符橙，呼应编辑器里的表达式配色。 */
        private val EXPRESSION_ICON_SELECTED = SpelExpressionIcon(
            bracket = JBColor(Color(0x7B3FBF), Color(0xC9A0FF)),
            hash = JBColor(Color(0xB35C00), Color(0xFF9F45))
        )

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

        /** 加载副文案最多显示的字符数；超出保留尾部，完整文本放进悬停提示。 */
        private const val LOADING_DETAIL_MAX_CHARS = 64

        /** 条目行首的刷新图标：点击后从结果会话按需加载该条目。 */
        private val BUNDLE_LOAD_ICON: Icon = AllIcons.Actions.Refresh
        private val BUNDLE_LOADING_ICON: Icon = DisabledIcon(AllIcons.Actions.Refresh)

        /** 行首刷新图标的点击命中宽度（含内边距），折叠显示与弹出列表共用。 */
        private val BUNDLE_LOAD_ICON_HIT_WIDTH = JBUI.scale(24)

        /** 条目弹出列表最多显示的条目行数，超出时出现垂直滚动条。 */
        private const val BUNDLE_POPUP_MAX_ROWS = 18

        /** 弹出列表与屏幕上下边缘保留的留白（DIP），用于按屏幕高度限制可见行数。 */
        private const val BUNDLE_POPUP_SCREEN_MARGIN = 48

        /** 箭头按钮切换自建弹层的监听标记，存在 client property 中避免主题重建后重复挂接。 */
        private const val BUNDLE_ARROW_POPUP_LISTENER_KEY = "lucky.bundlePopup.arrowListener"

        /** 条目弹出列表的鼠标移出检查间隔（毫秒）。 */
        private const val BUNDLE_POPUP_EXIT_CHECK_MILLIS = 120

        /** 鼠标悬停在行首刷新图标上时显示小手光标。 */
        private val BUNDLE_LOAD_HAND_CURSOR: Cursor =
            Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

        /** 次要文字色：加载副文案使用，比正文弱一档。 */
        private val SECONDARY_FOREGROUND = JBColor(Color(0x6C707E), Color(0xA9ADB5))

        /** 每行行尾的空白（不含换行）：软换行会把它们折成一条空续行。 */
        private val TRAILING_WHITESPACE = Regex("(?m)[ \\t]+$")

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

/**
 * 单行水平排列并竖直居中。
 *
 * BorderLayout 的 WEST/EAST 会把子项拉满整行高度，默认 FlowLayout 只把内容贴顶；
 * 元信息行两侧的胶囊行比整行矮，这里按自身高度在行内竖直居中。
 */
private class CenteredRowLayout(
    private val alignment: Int,
    private val horizontalGap: Int
) : FlowLayout(alignment, horizontalGap, 0) {

    override fun layoutContainer(target: Container) {
        val insets = target.insets
        val visible = (0 until target.componentCount)
            .map { target.getComponent(it) }
            .filter { it.isVisible }
        if (visible.isEmpty()) {
            return
        }
        val sizes = visible.map { it.preferredSize }
        val rowHeight = sizes.maxOf { it.height }
        val contentWidth = sizes.sumOf { it.width } + horizontalGap * (sizes.size - 1)
        val innerWidth = target.width - insets.left - insets.right
        var x = when (alignment) {
            RIGHT -> target.width - insets.right - contentWidth
            CENTER -> insets.left + (innerWidth - contentWidth) / 2
            else -> insets.left
        }
        val y = insets.top + maxOf(0, (target.height - insets.top - insets.bottom - rowHeight) / 2)
        for (index in visible.indices) {
            val component = visible[index]
            val size = sizes[index]
            // 子项高度保持首选高度，在单行高度内竖直居中
            component.setBounds(x, y + (rowHeight - size.height) / 2, size.width, size.height)
            x += size.width + horizontalGap
        }
    }
}

/**
 * 半透明图标：加载中的刷新入口保持可辨但显示为禁用态。
 */
private class DisabledIcon(private val delegate: Icon) : Icon {
    override fun getIconWidth(): Int = delegate.iconWidth

    override fun getIconHeight(): Int = delegate.iconHeight

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f)
            delegate.paintIcon(c, g2, x, y)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * 预览渲染状态：驱动预览卡片的渲染遮罩动画与工具栏预览图标的状态角标。
 *
 * 未渲染是默认值；交给宿主后进入渲染中；宿主回调渲染完成或超时后成功；
 * JCEF 报加载错误或宿主不可用时失败。
 */
internal enum class PreviewRenderState {
    NOT_RENDERED,
    RENDERING,
    SUCCESS,
    FAILURE
}

/**
 * 预览开关图标：在平台基础图标右下角叠加渲染状态角标。
 *
 * 未渲染时保持原图标；渲染中用琥珀色、成功用绿色、失败用红色小圆点区分，
 * 与导航栏项目图标的状态方块约定一致。角标外圈用主题底色描边，
 * 深浅主题与图标自身配色上都能看清。
 */
private class PreviewStateIcon(
    private val base: Icon,
    private val state: PreviewRenderState
) : Icon {
    override fun getIconWidth(): Int = base.iconWidth

    override fun getIconHeight(): Int = base.iconHeight

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        base.paintIcon(c, g, x, y)
        val dot = dotColor() ?: return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val d = JBUI.scale(DOT_SIZE)
            val ring = JBUI.scale(1)
            val dx = x + base.iconWidth - d - ring
            val dy = y + base.iconHeight - d - ring
            g2.color = JBColor.PanelBackground
            g2.fillOval(dx - ring, dy - ring, d + ring * 2, d + ring * 2)
            g2.color = dot
            g2.fillOval(dx, dy, d, d)
        } finally {
            g2.dispose()
        }
    }

    private fun dotColor(): Color? = when (state) {
        PreviewRenderState.NOT_RENDERED -> null
        PreviewRenderState.RENDERING -> RENDERING_COLOR
        PreviewRenderState.SUCCESS -> SUCCESS_COLOR
        PreviewRenderState.FAILURE -> FAILURE_COLOR
    }

    private companion object {
        private const val DOT_SIZE = 7
        private val RENDERING_COLOR = JBColor(Color(0xB25E00), Color(0xFFB74D))
        private val SUCCESS_COLOR = JBColor(Color(0x1E8E3E), Color(0x81C995))
        private val FAILURE_COLOR = JBColor(Color(0xC0392B), Color(0xF28B82))
    }
}

/**
 * 单行显示图标：左侧三条短线代表多行，中间向右箭头，右侧一条长线代表压成的一行。
 */
private object SingleLineIcon : Icon {
    private val FOREGROUND = JBColor(Color(0x6C707E), Color(0xA8A8A8))
    private val MULTI_LINE = JBColor(Color(0x9AA0AE), Color(0x7A7E87))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.stroke = BasicStroke(JBUI.scale(1.4f))
            val lineLeft = x + JBUI.scale(1)
            val lineRight = x + JBUI.scale(5)
            val centerY = y + JBUI.scale(8)
            // 左侧三条短线：待合并的多行正文
            g2.color = MULTI_LINE
            g2.drawLine(lineLeft, y + JBUI.scale(3), lineRight, y + JBUI.scale(3))
            g2.drawLine(lineLeft, centerY, lineRight, centerY)
            g2.drawLine(lineLeft, y + JBUI.scale(13), lineRight, y + JBUI.scale(13))
            // 中间向右的箭头：合并动作
            g2.color = FOREGROUND
            val arrowEnd = x + JBUI.scale(9)
            g2.drawLine(x + JBUI.scale(6), centerY, arrowEnd, centerY)
            g2.drawLine(arrowEnd - JBUI.scale(2), centerY - JBUI.scale(2), arrowEnd, centerY)
            g2.drawLine(arrowEnd - JBUI.scale(2), centerY + JBUI.scale(2), arrowEnd, centerY)
            // 右侧一条长线：合并后的一行
            g2.drawLine(x + JBUI.scale(10), centerY, x + JBUI.scale(15), centerY)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * 表格视图图标：外框、表头分隔线与网格线组成 16x16 的表格。
 */
private object TableIcon : Icon {
    private val FOREGROUND = JBColor(Color(0x6C707E), Color(0xA8A8A8))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = FOREGROUND
            g2.stroke = BasicStroke(JBUI.scale(1.2f))
            val left = x + JBUI.scale(2)
            val right = x + JBUI.scale(14)
            val top = y + JBUI.scale(3)
            val bottom = y + JBUI.scale(13)
            // 外框
            g2.drawRoundRect(left, top, right - left, bottom - top, JBUI.scale(2), JBUI.scale(2))
            // 表头分隔线
            val headerY = top + JBUI.scale(3)
            g2.drawLine(left, headerY, right, headerY)
            // 列分隔线：从表头一直落到下边框
            val midX = (left + right) / 2
            g2.drawLine(midX, headerY, midX, bottom)
            // 数据行分隔线
            val rowY = headerY + (bottom - headerY) / 2
            g2.drawLine(left, rowY, right, rowY)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * SpEL 表达式图标：`#{}` 语法符号。
 *
 * 平台 `AllIcons.Nodes.Function` 是个带圆圈的 f(x)，与「展开表达式输入栏」
 * 的动作关联弱。这里按 SpEL 自身的书写顺序写 `#{}`：`#` 在左，一对花括号
 * 在右，一眼能读出是可编辑的 SpEL 表达式。
 *
 * 与工具栏 `[#]` 字段注释图标同款：18px 画布 + SansSerif Bold 10px 文本。
 * 按字形墨水边界排版：字符 advance 自带左右留白，直接 drawString 会让
 * `#` 看起来偏离花括号中心；`#` 与 `{}` 的墨水垂直中心都对齐画布中线。
 * 墨水边界取 [GlyphVector.getVisualBounds]（用户空间），不能用
 * [GlyphVector.getPixelBounds]：后者返回设备像素，在 Retina/HiDPI 的 2x
 * 缩放下数值翻倍，再拿去排用户空间坐标会让图标溢出画布、间距与重心错位。
 * 两类颜色由调用方传入：收起用中性灰，展开后换成 SpEL 紫与定界符橙。
 */
private class SpelExpressionIcon(
    private val bracket: Color,
    private val hash: Color
) : Icon {

    override fun getIconWidth(): Int = JBUI.scale(18)

    override fun getIconHeight(): Int = JBUI.scale(18)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON
            )
            g2.font = Font(Font.SANS_SERIF, Font.BOLD, JBUI.scale(10))
            val frc = g2.fontRenderContext
            val hashGlyph = g2.font.createGlyphVector(frc, HASH)
            val braceGlyph = g2.font.createGlyphVector(frc, BRACES)
            // 视觉边界是用户空间坐标；像素边界是设备像素，HiDPI 下会翻倍
            val hashBounds = hashGlyph.visualBounds
            val braceBounds = braceGlyph.visualBounds
            val hashWidth = hashBounds.width.toFloat()
            val hashHeight = hashBounds.height.toFloat()
            val braceWidth = braceBounds.width.toFloat()
            val braceHeight = braceBounds.height.toFloat()
            // 以墨水宽度排版，两端不留白；`#` 比花括号矮，垂直中心也要对齐
            val gap = JBUI.scale(1.5f)
            val total = hashWidth + gap + braceWidth
            val left = (iconWidth - total) / 2f
            val centerY = iconHeight / 2f
            g2.color = hash
            g2.drawGlyphVector(
                hashGlyph,
                x + left - hashBounds.x.toFloat(),
                y + centerY - hashHeight / 2f - hashBounds.y.toFloat()
            )
            g2.color = bracket
            g2.drawGlyphVector(
                braceGlyph,
                x + left + hashWidth + gap - braceBounds.x.toFloat(),
                y + centerY - braceHeight / 2f - braceBounds.y.toFloat()
            )
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        /** 井号与花括号分开绘制，才能分别着色。 */
        const val HASH = "#"
        const val BRACES = "{}"
    }
}


/**
 * 按语言反射加载折叠 builder。
 *
 * Java 插件必有，YAML 插件可被禁用，SQL 依赖 Ultimate 数据库插件；
 * 缺失时返回 null，由通用折叠计算退化为空列表。
 */
private fun reflectiveFoldingBuilder(vararg classNames: String): FoldingBuilder? =
    classNames.firstNotNullOfOrNull { className ->
        runCatching {
            Class.forName(className).getDeclaredConstructor().newInstance() as FoldingBuilder
        }.getOrNull()
    }

/**
 * 自适应宽度的只读图片组件。
 *
 * 作为 [Scrollable] 放进结果滚动面板：宽度始终跟踪视口宽度，
 * 高度按原始宽高比计算；窗口尺寸变化时重新计算并重绘。
 */
internal class ScaledImageComponent(private val image: BufferedImage) : JComponent(), Scrollable {

    override fun getPreferredSize(): Dimension {
        val width = width.takeIf { it > 0 } ?: image.width
        val height = (image.height.toDouble() * width / image.width)
            .roundToInt()
            .coerceAtLeast(1)
        return Dimension(width, height)
    }

    /** 允许视口把宽度压到窗口宽度，避免出现过宽的最小尺寸导致横向滚动。 */
    override fun getMinimumSize(): Dimension = Dimension(0, 0)

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        if (width <= 0 || height <= 0) {
            return
        }
        val drawWidth = width
        val drawHeight = (image.height.toDouble() * drawWidth / image.width)
            .roundToInt()
            .coerceAtLeast(1)
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR
            )
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g2.drawImage(image, 0, 0, drawWidth, drawHeight, null)
        } finally {
            g2.dispose()
        }
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

    override fun getScrollableUnitIncrement(
        visibleRect: Rectangle,
        orientation: Int,
        direction: Int
    ): Int = JBUI.scale(16)

    override fun getScrollableBlockIncrement(
        visibleRect: Rectangle,
        orientation: Int,
        direction: Int
    ): Int = if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width

    override fun getScrollableTracksViewportWidth(): Boolean = true

    override fun getScrollableTracksViewportHeight(): Boolean = false
}
