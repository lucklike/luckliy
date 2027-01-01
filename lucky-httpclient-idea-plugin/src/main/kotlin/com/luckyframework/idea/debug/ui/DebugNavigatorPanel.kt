package com.luckyframework.idea.debug.ui

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.intellij.icons.AllIcons
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.json.JsonFileType
import com.intellij.json.editor.folding.JsonFoldingBuilder
import com.intellij.json.psi.JsonFile
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ErrorBorderCapable
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.Alarm
import com.intellij.util.IconUtil
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.breakpoint.DebugCodeSourceRegistry
import com.luckyframework.idea.debug.container.DebugContainerService
import com.luckyframework.idea.debug.container.DebugWebServerStore
import com.luckyframework.idea.debug.history.DebugCallArgumentMode
import com.luckyframework.idea.debug.history.DebugCallHistoryService
import com.luckyframework.idea.debug.history.DebugCallRecord
import com.luckyframework.idea.debug.history.DebugCallRecordFactory
import com.luckyframework.idea.debug.invoke.DebugArgumentCodec
import com.luckyframework.idea.debug.invoke.DebugBundleItem
import com.luckyframework.idea.debug.invoke.DebugCallExecutor
import com.luckyframework.idea.debug.invoke.DebugCallOutcome
import com.luckyframework.idea.debug.invoke.DebugCodeArguments
import com.luckyframework.idea.debug.invoke.DebugCodeSkeletonBody
import com.luckyframework.idea.debug.invoke.DebugCodeSkeletonValidator
import com.luckyframework.idea.debug.invoke.DebugJsonDocumentation
import com.luckyframework.idea.debug.invoke.DebugJsonPsiCopySupport
import com.luckyframework.idea.debug.invoke.DebugJsonSyntax
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import com.luckyframework.idea.debug.invoke.DebugParameterValidator
import com.luckyframework.idea.debug.invoke.DebugResultScript
import com.luckyframework.idea.debug.invoke.DebugScriptResultTypeCheck
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.protocol.DebugErrorCode
import com.luckyframework.idea.navigator.LuckyDebugOpener
import com.luckyframework.idea.spel.LuckyIcons
import com.luckyframework.idea.spel.settings.LuckyHttpClientSettings
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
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
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.ItemEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.io.File
import java.nio.file.Files
import java.util.Base64
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.ListCellRenderer
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.ToolTipManager
import javax.swing.border.Border
import javax.swing.border.EmptyBorder
import javax.swing.event.DocumentEvent as SwingDocumentEvent
import javax.swing.event.PopupMenuEvent
import javax.swing.event.PopupMenuListener
import javax.swing.text.JTextComponent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 接口调试面板：参数表单 + 执行 + 结果/日志。
 *
 * 容器生命周期只使用 [DebugContainerService.start]，调用只使用
 * [DebugContainerService.invoke]；状态与日志通过只读 [DebugContainerService.snapshot]
 * 获取，用于展示进度与失败原因。
 *
 * `start` 会阻塞（编译 + ReadAction + 进程启动），因此按钮触发的所有服务调用都在
 * [AppExecutorUtil] 的后台线程执行，EDT 只负责渲染。[execute] 要求容器已就绪；
 * 未就绪时由 Result 页提示条上的图标先启动容器，再自动触发一次 [execute]。
 *
 * 面板不注册到 plugin.xml；由导航栏作为 Debug 页内的子标签按需创建，
 * 关闭时通过 [onClose] 收起，不弹出独立对话框。
 *
 * 顶部是两行头部：第一行标题行（左侧当前类名，右侧收起按钮），第二行是
 * 方法展示输入条——编辑器底色 + 中性 1px 描边（不做选中态填充），圆角与
 * Result/Logs 标签页一致（[SelectedTabStyle.arc]）；最左端是候选方法三角与
 * 方法图标（优先取其他插件画在方法行 gutter 上的 Spring / Mybatis 标记），
 * 中间展示当前维度内容，右端依次是执行与更多，签名等细节
 * 放在 tooltip。
 * 展示维度（由“更多”菜单切换、随设置持久化）：默认方法维度为方法图标 +
 * 全限定方法路径，URL 维度为 HTTP 方法徽标 + 完整地址。
 */
class DebugNavigatorPanel(
    private val project: Project,
    val target: DebugTarget,
    private val siblings: List<DebugTarget> = emptyList(),
    private val onSwitchTarget: ((DebugTarget) -> Unit)? = null,
    private val onClose: (() -> Unit)? = null,
    /** 嵌入标签页时由标签页头承担标题与关闭，面板内部不再重复一行。 */
    private val showTitleRow: Boolean = true,
    /** 会话恢复的布局快照（已开页 + 分屏树）；常规打开为 null。 */
    private val restoredLayout: DebugSessionStore.PersistedDebugTab? = null,
    /** 分屏布局变化回调；导航层据此去抖持久化会话。 */
    private val onLayoutChanged: (() -> Unit)? = null,
    /**
     * 方法行在编辑器 gutter 上的 Spring / Mybatis 标记图标。
     *
     * 导航层在 read action 里采集（见 LuckyGutterIcons），这里只在 EDT 取用；
     * 为 null 时地址栏保持原有回退。
     */
    private val methodGutterIcon: Icon? = null
) : Disposable {

    /** 标签页标题：只展示方法名，类名与完整签名放在 tooltip。 */
    val tabTitle: String = target.methodName

    /** 调试源码虚拟路径的稳定作用域：同一调试页的 Args/Script 共用，不同目标互不冲突。 */
    private val debugCodeScopeKey: String =
        "${target.moduleName}#${target.className}#${target.signature}"

    private val module: Module? =
        ModuleManager.getInstance(project).findModuleByName(target.moduleName)

    private val service: DebugContainerService = DebugContainerService.getInstance(project)

    /** 调用完成后写入项目级调用历史；History 页订阅该服务实时刷新。 */
    private val historyService: DebugCallHistoryService = DebugCallHistoryService.getInstance(project)

    private val settings: LuckyHttpClientSettings = LuckyHttpClientSettings.getInstance()

    private val executor = DebugCallExecutor { request, timeout ->
        val current = module ?: throw IllegalStateException("Module not found: ${target.moduleName}")
        // 记录正在等待的请求 id：取消按钮据此中断容器侧执行并放弃等待
        pendingInvokeId = request.id
        try {
            service.invoke(current, request, timeout)
        } finally {
            // 只清理自己那次请求；取消后用户可能已经开始新的调用
            if (pendingInvokeId == request.id) {
                pendingInvokeId = null
            }
        }
    }

    private val alarmDisposable = Disposer.newDisposable("lucky.debug.panel")

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, alarmDisposable)

    /** 下拉候选：调用方未提供同一组件的其它方法时退化为只展示当前目标。 */
    private val targets: List<DebugTarget> = if (siblings.isEmpty()) listOf(target) else siblings

    /** 收起按钮：由导航栏把该调试页从标签栏移除。 */
    private val closeButton = iconButton(AllIcons.Actions.Close, "Hide the debug panel").apply {
        isVisible = onClose != null
        addActionListener { onClose?.invoke() }
    }

    /** 「更多」按钮：原先独占一行的参数开关收进菜单，纯图案无按钮边框。 */
    private val moreButton = iconButton(AllIcons.Actions.More, "More options").apply {
        accessibleContext.accessibleName = "More options"
        addActionListener { showMorePopup() }
    }

    /** 标题行左侧：当前接口的类名；只显示简单类名，hover 显示全限定名。 */
    private val classNameLabel = JBLabel(target.className.substringAfterLast('.')).apply {
        font = font.deriveFont(font.size2D - 1f)
        foreground = UIUtil.getLabelDisabledForeground()
        toolTipText = target.className
        border = JBUI.Borders.emptyLeft(2)
    }

    /**
     * 地址栏上方的标题行：左侧类名，右侧收起按钮。
     *
     * 收起按钮从地址栏移出后，地址栏右侧只剩执行与更多两个操作。
     */
    private val titleRow = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.empty(0, 2, 2, 0)
        add(classNameLabel, BorderLayout.CENTER)
        add(closeButton, BorderLayout.EAST)
        isVisible = showTitleRow
    }

    /** 最近一次状态提示（启动中/失败/自动重启挂起）；只放进请求路径的 tooltip。 */
    private var panelHint: String? = null

    /** 头部 URL 维度的纯文本形式；tooltip 提示与测试直接读取。 */
    private var urlText: String = target.displayName

    /** 完整 URL 的两段：灰色 baseUrl 段与正常色的接口 path 段。 */
    private var urlBaseText: String = ""
    private var urlPathText: String = target.displayName

    /** 头部图标是否为 HTTP 方法徽标；方法维度与未识别方法时回退平台方法图标。 */
    private var headerShowsHttpMethodIcon = false

    /**
     * 胶囊中部：URL 维度为完整请求路径（baseUrl 灰显 + 接口 path 正常色），
     * 方法维度为方法全路径；没有路径信息时回退完整方法名。
     */
    private val urlLabel = RequestUrlLabel().apply {
        minimumSize = Dimension(0, 0)
        font = font.deriveFont(font.size2D + URL_FONT_DELTA)
        foreground = UIUtil.getLabelForeground()
        toolTipText = targetTooltip()
        border = JBUI.Borders.emptyLeft(6)
    }

    /**
     * 请求方法徽标：URL 维度按请求方法着色并放大到与行内按钮同高；
     * 方法维度优先用方法行的 Spring / Mybatis gutter 标记图标（与导航树、
     * 调试标签同一口径），没有时回退绿色组件图标。
     */
    private val methodIcon = JBLabel().apply {
        toolTipText = target.displayName
    }

    /** 执行中的转圈图标；尺寸与纸飞机一致，忙碌时临时替换图标。 */
    private val busySpinner = BusySpinnerIcon(LuckyIcons.Send.iconWidth)

    /** 执行按钮右键菜单项：先重启容器，成功后运行当前方法。 */
    private val restartAndRunItem = JMenuItem("Restart Run", LuckyIcons.RestartRun).apply {
        addActionListener { restartContainerAndRun() }
    }

    /** 执行按钮的右键菜单；弹出时按当前状态决定菜单项是否可用。 */
    private val executeMenu = JPopupMenu().apply {
        add(restartAndRunItem)
        addPopupMenuListener(object : PopupMenuListener {
            override fun popupMenuWillBecomeVisible(e: PopupMenuEvent) {
                restartAndRunItem.isEnabled = canRestartContainer()
            }

            override fun popupMenuWillBecomeInvisible(e: PopupMenuEvent) = Unit

            override fun popupMenuCanceled(e: PopupMenuEvent) = Unit
        })
    }

    /** 执行当前接口方法：容器未就绪时先自动启动容器，再运行方法。 */
    private val executeButton = iconButton(
        LuckyIcons.Send,
        "Invoke the selected method; the container starts automatically when not running"
    ).apply {
        accessibleContext.accessibleName = "Execute"
        addActionListener { execute() }
        componentPopupMenu = executeMenu
    }

    /** 候选方法下拉：三角常驻，单方法时也可以打开列表确认当前目标。 */
    private val targetMenuButton = iconButton(
        AllIcons.General.ChevronDown,
        "Select a method of this component"
    ).apply {
        accessibleContext.accessibleName = "Select method"
        addActionListener { showTargetPopup() }
    }

    /**
     * 纯图案按钮：去掉按钮边框与内边距，并锁定为图标尺寸。
     *
     * 平台默认按钮边框即使不绘制也会贡献 insets，把相邻图标之间的空隙撑大。
     * 鼠标移入时指针变手型，并在图标四周垫一层留白的圆角高亮（背景比图标大一圈，
     * 正好包住图标）；按下时高亮加深一档，禁用态不高亮、指针保持默认。
     */
    private fun iconButton(icon: Icon, tooltip: String): JButton = object : JButton(icon) {
        // 匿名对象外部由 apply 初始化监听；保持默认可见性，private 成员对包含作用域不可见
        var hovered = false

        init {
            updateCursor()
        }

        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            updateCursor()
        }

        /** 可点击时显示手型；禁用态回退默认箭头，避免误导可以点击。 */
        private fun updateCursor() {
            cursor = Cursor.getPredefinedCursor(
                if (isEnabled) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR
            )
        }

        override fun paintComponent(g: Graphics) {
            // 按下后把指针拖出按钮时仍保持按下的高亮，松开或禁用才恢复
            val background = when {
                !isEnabled -> null
                model.isPressed && model.isArmed -> ICON_BUTTON_PRESSED_BACKGROUND
                hovered -> ICON_BUTTON_HOVER_BACKGROUND
                else -> null
            }
            if (background != null) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(
                        RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON
                    )
                    g2.color = background
                    // 按按钮的首选尺寸绘制：布局把按钮拉伸时高亮仍保持紧凑的胶囊形
                    val highlightWidth = minOf(width, preferredSize.width)
                    val highlightHeight = minOf(height, preferredSize.height)
                    val arc = JBUI.scale(ICON_BUTTON_HOVER_ARC)
                    g2.fillRoundRect(
                        (width - highlightWidth) / 2, (height - highlightHeight) / 2,
                        highlightWidth - 1, highlightHeight - 1, arc, arc
                    )
                } finally {
                    g2.dispose()
                }
            }
            super.paintComponent(g)
        }
    }.apply {
        toolTipText = tooltip
        isOpaque = false
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusable = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        // 高亮背景需要包住图标：水平方向多留余量，垂直方向贴住图标
        val paddingX = JBUI.scale(ICON_BUTTON_HOVER_PADDING_X)
        val paddingY = JBUI.scale(ICON_BUTTON_HOVER_PADDING_Y)
        preferredSize = Dimension(
            icon.iconWidth + paddingX * 2,
            icon.iconHeight + paddingY * 2
        )
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(event: MouseEvent) {
                hovered = true
                repaint()
            }

            override fun mouseExited(event: MouseEvent) {
                hovered = false
                repaint()
            }
        })
    }

    /**
     * 顶部方法展示输入条：编辑器底色 + 中性 1px 描边，不套用选中态样式
     * （大块选中底色会连成一片“毛玻璃”）；圆角与 Result/Logs 标签页一致
     * （[SelectedTabStyle.arc]）；最左端是候选方法三角与组件/方法图标，
     * 中间方法路径，右端是执行与更多；点击输入条任意位置都弹出方法候选。
     *
     * 图标与按钮都放在输入条内部：WEST/EAST 用 [GridBagLayout] 承载，
     * 内容在拉伸后的行高里垂直居中（FlowLayout 会把单行内容顶到上沿）。
     */
    private val addressPanel = object : JPanel(BorderLayout()) {
        override fun paintComponent(g: Graphics) {
            if (width <= 0 || height <= 0) return
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                // 圆角与 Result/Logs 标签页一致，不再使用胶囊式半圆
                val arc = JBUI.scale(SelectedTabStyle.arc)
                g2.color = editorBackground()
                g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
                g2.color = JBColor.border()
                g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
            } finally {
                g2.dispose()
            }
        }
    }.apply {
        isOpaque = false
        // 按钮比图标高出一圈悬停留白，上下内边距相应收小，胶囊行高保持不变
        border = JBUI.Borders.empty(5, 8, 5, 8)
        add(
            JPanel(GridBagLayout()).apply {
                isOpaque = false
                // 候选三角贴在胶囊最左端，后面才是组件/方法图标
                add(targetMenuButton, actionSpacingConstraints(leftInset = 0))
                add(methodIcon, actionSpacingConstraints())
            },
            BorderLayout.WEST
        )
        add(urlLabel, BorderLayout.CENTER)
        add(
            JPanel(GridBagLayout()).apply {
                isOpaque = false
                add(executeButton, actionSpacingConstraints())
                add(moreButton, actionSpacingConstraints())
            },
            BorderLayout.EAST
        )
        if (targets.size > 1) {
            // 名称标签带 tooltip 会自己接收鼠标事件，打开候选列表的监听要同时挂在标签上
            val openPopup = object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(e)) {
                        showTargetPopup()
                    }
                }
            }
            val hand = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            cursor = hand
            urlLabel.cursor = hand
            methodIcon.cursor = hand
            addMouseListener(openPopup)
            urlLabel.addMouseListener(openPopup)
            methodIcon.addMouseListener(openPopup)
        }
    }

    /** 胶囊内图标与按钮的间距约束：垂直居中，与左侧相邻元素留 8px。 */
    private fun actionSpacingConstraints(leftInset: Int = 8): GridBagConstraints = GridBagConstraints().apply {
        anchor = GridBagConstraints.CENTER
        insets = JBUI.insets(0, leftInset, 0, 0)
    }

    /** 参数编辑模式：表单逐字段、整段 JSON、或每个参数一个标签页。 */
    private enum class ArgumentMode { FORM, JSON, LABEL }

    /** Args 行便签的身份键：Args 胶囊、参数胶囊或结果标签页。 */
    private sealed interface HeaderTabKey {
        object Args : HeaderTabKey
        data class Parameter(val index: Int) : HeaderTabKey
        data class ResultPage(val index: Int) : HeaderTabKey
    }

    /** 当前参数编辑模式；由 Args 行右侧的模式下拉框切换。 */
    private var argumentMode = ArgumentMode.FORM

    /** Web 开关已移到导航栏容器右键菜单，复选框仅从每模块存储初始化并承载状态。 */
    private val webServerCheckBox = JCheckBox(
        "Container Settings",
        DebugWebServerStore.getInstance(project).isEnabled(target.moduleName)
    ).apply {
        toolTipText = "Start the embedded web server for this container. " +
            "Disabled by default: the container runs as a non-web Spring application. " +
            "Takes effect on the next container start."
    }

    /**
     * 参数表单：背景跟随 IDE 主题的面板色。
     *
     * 不能用编辑器 scheme 背景：编辑器配色可以独立于 UI 主题（亮色 UI + 深色编辑器
     * 方案），面板会整块变黑；[JBColor.PanelBackground] 是动态色，主题切换后自动刷新。
     */
    private val parameterPanel = JPanel(GridBagLayout()).apply {
        isOpaque = true
        background = JBColor.PanelBackground
    }

    private val parameterScroll = JBScrollPane(parameterPanel).apply {
        viewport.isOpaque = true
        viewport.background = JBColor.PanelBackground
    }

    /** JSON 折叠构建器；无状态，整个面板复用一个实例。 */
    private val jsonFoldingBuilder = JsonFoldingBuilder()

    /** JSON 参数编辑器的初始模板；工具栏的重置动作恢复到这份内容。 */
    private val initialJsonTemplate = DebugArgumentCodec.sampleJson(target.parameters)

    /**
     * JSON 编辑器背后的虚拟 PSI 文件。
     *
     * 折叠区域由 JSON 语言的 folding builder 基于 PSI 构建；
     * 纯文本 document 没有 PsiFile，编辑器只会高亮、不会出现折叠箭头。
     * 字段文档索引也挂在这个文件上，悬停 key 时由平台文档链读取。
     * 虚拟 PSI 创建涉及 PSI 解析与语言初始化，不在 EDT 构造期同步执行：
     * 编辑器先挂普通文档展示模板，切到 JSON 模式或需要时再在后台准备，
     * 就绪后热切换文档并重建折叠/校验/注释（见 [ensureJsonPsiReady]）。
     * 测试环境保留同步准备，让文档/折叠断言可立即使用。
     */
    @Volatile
    private var jsonPsiFile: PsiFile? = null

    /** JSON 虚拟 PSI 是否已在后台排队创建，避免重复提交。 */
    private val jsonPsiPreparing = AtomicBoolean(false)

    /** 文档热切换期间抑制迁移触发的折叠/持久化监听，避免中间态写入。 */
    private var suppressJsonDocumentEvents = false

    /** JSON 参数编辑器软换行；与 Result/Logs 一致，默认单行横向滚动。 */
    private var jsonWrapLines = false

    /** JSON 字段注释开关；默认关闭，开启后在字段行尾显示 Javadoc 说明。 */
    private var jsonShowComments = false

    /** JSON 属性路径 → 单行字段说明；没有文档的字段不进入结果。 */
    private val jsonComments: Map<String, String> =
        DebugJsonDocumentation.commentsOf(target.parameters)

    /** Result JSON 的字段说明：来自返回类型的字段文档。 */
    private val resultFieldComments: Map<String, String> =
        DebugJsonDocumentation.fieldCommentsOf(target.returnType)

    /**
     * JSON 模式的参数编辑器。
     *
     * 用平台编辑器 + JSON 语言：语法高亮、括号匹配、注释着色与代码折叠
     * 都由 JSON 语言提供；EditorTextField 自带滚动，不再外包滚动面板。
     * 折叠区域由 [installJsonFoldRegions] 主动构建：EditorTextField 没有 daemon，
     * 平台不会替它跑折叠更新。
     */
    private val jsonEditor = object : DebugEditorTextField(
        initialJsonTemplate,
        project,
        JsonFileType.INSTANCE
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            // EditorTextField 可能在 Hierarchy/Component 事件里创建编辑器（非用户活动），
            // 折叠与校验会提交文档；写安全时同步执行，否则排到写安全事件
            runInWriteSafeContext {
                if (!editor.isDisposed) {
                    installJsonFoldRegions(editor)
                }
            }
        }
    }.apply {
        // 参数较多时至少留出几行，避免面板很矮时 JSON 区被压没
        minimumSize = Dimension(0, JBUI.scale(120))
        setOneLineMode(false)
        addSettingsProvider { editor ->
            // 与 Logs/Result 同一编辑器 scheme：字体、前景/背景色完全一致
            editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
            editor.settings.apply {
                isLineNumbersShown = true
                isFoldingOutlineShown = true
                // 折叠区域由 installJsonFoldRegions 主动构建，不依赖平台自动折叠
                isAutoCodeFoldingEnabled = false
                isUseSoftWraps = jsonWrapLines
                isCaretRowShown = false
                isWhitespacesShown = false
                additionalLinesCount = 0
                additionalColumnsCount = 0
            }
            // 折叠栏只在折叠模型开启时才绘制箭头
            editor.foldingModel.isFoldingEnabled = true
            // EditorTextField 默认隐藏滚动条；参数超出可视区后需要能滚动查看
            editor.setVerticalScrollbarVisible(true)
            // 默认单行显示，长行需要横向滚动条
            editor.setHorizontalScrollbarVisible(true)
            // 初始化时编辑器把光标放到末尾，视图随之滚到底部；回到首行才能看到模板开头
            editor.caretModel.moveToOffset(0)
            SwingUtilities.invokeLater {
                if (!editor.isDisposed) {
                    editor.scrollingModel.scrollToCaret(ScrollType.RELATIVE)
                }
            }
        }
        // 文档变化后重建折叠区域；新建的对象/数组才会出现新的折叠箭头
        addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (suppressJsonDocumentEvents) {
                    return
                }
                scheduleJsonFoldRegions(editor)
                // Json 输入实时写入项目存储，重启 IDE 后按方法恢复
                persistArguments()
            }
        })
    }

    /**
     * 按需准备参数 JSON 虚拟 PSI，就绪后热切换到编辑器。
     *
     * 创建 PSI 涉及文件解析与文档读取，放到后台读操作里执行；完成后在 EDT 上
     * 把编辑器从普通文档换成 PSI 文档，迁移当前文本并重建折叠/校验/注释。
     * 测试环境保留同步创建，让文档/折叠断言可立即使用。
     */
    private fun ensureJsonPsiReady() {
        if (jsonPsiFile != null || !jsonPsiPreparing.compareAndSet(false, true)) {
            return
        }
        val initialText = jsonEditor.document.text
        if (ApplicationManager.getApplication().isUnitTestMode) {
            val prepared = runCatching { createMainJsonPsi(initialText) }.getOrNull()
            jsonPsiPreparing.set(false)
            if (prepared != null) {
                jsonPsiFile = prepared.first
                applyMainJsonPsi(prepared)
            }
            return
        }
        AppExecutorUtil.getAppExecutorService().execute {
            if (disposed || project.isDisposed) {
                jsonPsiPreparing.set(false)
                return@execute
            }
            val prepared = runCatching { createMainJsonPsi(initialText) }.getOrNull()
            if (prepared == null) {
                // 创建失败（如项目已关闭）：释放标记，后续切到 JSON 模式时再试
                jsonPsiPreparing.set(false)
                return@execute
            }
            ApplicationManager.getApplication().invokeLater {
                jsonPsiPreparing.set(false)
                if (disposed || project.isDisposed || jsonPsiFile != null) {
                    return@invokeLater
                }
                jsonPsiFile = prepared.first
                applyMainJsonPsi(prepared)
            }
        }
    }

    /** 读操作里创建参数 JSON 虚拟 PSI 与文档；带字段文档与复制所需 original。 */
    private fun createMainJsonPsi(text: String): Pair<PsiFile, Document>? =
        ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = PsiFileFactory.getInstance(project)
                    .createFileFromText(
                        JSON_EDITOR_FILE_NAME,
                        JsonFileType.INSTANCE,
                        text,
                        System.currentTimeMillis(),
                        // 3 参重载关闭事件系统：2026.3 起这类 PSI 的 virtualFile 为 null，
                        // 第三方补全（如 swagger）会 NPE，文档也无法被 PsiDocumentManager 提交
                        true
                    )
                    .also {
                        DebugJsonDocumentation.attach(it, target.parameters)
                        // 平台补全复制虚拟文件时要求副本带 original，否则触发平台断言
                        DebugJsonPsiCopySupport.bindOriginalFile(it)
                    }
                psiFile.viewProvider.document?.let { psiFile to it }
            }
        )

    /** 编辑器从普通文档热切换到 PSI 文档，迁移当前正文并重建 JSON 能力。 */
    private fun applyMainJsonPsi(prepared: Pair<PsiFile, Document>) {
        if (disposed) {
            return
        }
        val text = jsonEditor.document.text
        suppressJsonDocumentEvents = true
        try {
            jsonEditor.setNewDocumentAndFileType(JsonFileType.INSTANCE, prepared.second)
            // 后台准备期间正文可能已被用户修改，以编辑器当前正文为准补一次迁移
            if (prepared.second.text != text) {
                jsonEditor.setText(text)
            }
        } finally {
            suppressJsonDocumentEvents = false
        }
        val editor = jsonEditor.getEditor(false)
        if (editor != null && !editor.isDisposed) {
            installJsonFoldRegions(editor)
        } else {
            jsonActions.refreshComments()
            jsonActions.update()
        }
    }

    /** 合并连续的折叠重建请求：一次编辑器事件只排队一次更新。 */
    private val foldingRebuildPending = AtomicBoolean(false)

    /** 当前挂上的 JSON 语法错误高亮；重建前先移除，避免旧范围残留。 */
    private val syntaxErrorHighlighters = ArrayList<RangeHighlighter>()

    /**
     * 构建并安装 JSON 折叠区域，同时刷新语法错误标记。
     *
     * EditorTextField 的编辑器没有文件编辑器上下文，CodeFoldingManager 与 daemon
     * 都不会为它工作；折叠用 JSON 语言的 folding builder 构建，语法错误则从 PSI 的
     * [PsiErrorElement] 收集后直接标记到编辑器标记模型，左侧箭头与红色波浪线才会出现。
     */
    private fun installJsonFoldRegions(editor: Editor) {
        val document = editor.document
        if (document.textLength == 0 || editor.isDisposed) {
            refreshJsonSyntaxErrors(editor)
            refreshMainJsonValidation(editor)
            JsonPropertyKeyHighlighter.clear(editor)
            jsonActions.refreshComments(editor)
            jsonActions.update()
            return
        }
        val psiManager = PsiDocumentManager.getInstance(project)
        if (!psiManager.isCommitted(document)) {
            // 文档改动后先提交 PSI，折叠范围和错误标记才能和最新文本对齐
            psiManager.commitDocument(document)
        }
        refreshJsonSyntaxErrors(editor)
        refreshMainJsonValidation(editor)
        // key 颜色直接按 PSI 立即绘制，不等 daemon 的语义高亮
        JsonPropertyKeyHighlighter.refresh(editor)
        val ranges = ApplicationManager.getApplication().runReadAction(
            Computable<List<Triple<Int, Int, String>>> {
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
                        Triple(range.startOffset, range.endOffset, placeholder)
                    }
            }
        )
        val foldingModel = editor.foldingModel
        // 折叠模型按只读约定提供区域读取/批量安装
        ApplicationManager.getApplication().runReadAction(
            Runnable {
                foldingModel.runBatchFoldingOperation {
                    for (region in foldingModel.allFoldRegions) {
                        foldingModel.removeFoldRegion(region)
                    }
                    for ((start, end, placeholder) in ranges) {
                        foldingModel.addFoldRegion(start, end, placeholder)
                    }
                }
            }
        )
        // 折叠区域装好后折叠/展开动作才可用
        jsonActions.refreshComments(editor)
        jsonActions.update()
    }

    /** 切换字段注释：立即重建所有 JSON 编辑器的 inlay，并刷新工具栏图标状态。 */
    private fun setJsonShowComments(value: Boolean) {
        if (jsonShowComments == value) {
            return
        }
        jsonShowComments = value
        jsonActions.refreshComments()
        jsonActions.update()
        labelPages.values.forEach { page ->
            page.refreshComments()
            page.updateToolbar()
        }
    }

    /** 文档变化后重建折叠区域；编辑器创建时直接调用 [installJsonFoldRegions]。 */
    private fun scheduleJsonFoldRegions(editor: Editor?) {
        if (editor == null || !foldingRebuildPending.compareAndSet(false, true)) {
            return
        }
        ApplicationManager.getApplication().invokeLater {
            foldingRebuildPending.set(false)
            if (!editor.isDisposed) {
                installJsonFoldRegions(editor)
            }
        }
    }

    /** 每个编辑器复用一个提示器；inlay 的生命周期跟随编辑器。 */
    private fun validationHintsFor(editor: Editor, psiFile: () -> PsiFile?): JsonValidationHints =
        jsonValidationHints.getOrPut(editor) { JsonValidationHints(editor, psiFile) }

    /**
     * 主 JSON 编辑器的类型/JSR-380 校验。
     *
     * 正文为空或 JSON 语法不合法时解析不出值，只清空旧提示；
     * 语法错误本身由红色波浪线提示，避免两套错误信息互相干扰。
     */
    private fun refreshMainJsonValidation(editor: Editor) {
        if (editor.isDisposed) {
            return
        }
        val hints = validationHintsFor(editor) { jsonPsiFile }
        val issues = if (editor.document.textLength == 0) {
            emptyList()
        } else {
            DebugParameterValidator.validateJson(editor.document.text, target.parameters)
        }
        hints.refresh(issues)
    }

    /**
     * 用平台标记模型画出 JSON 语法错误。
     *
     * EditorTextField 没有 daemon，平台的语法检查不会运行；结构错误从 PSI 的
     * [PsiErrorElement] 收集（缺值、未闭合括号等），平台解析器漏掉的尾逗号、
     * 未加引号的键、未闭合字符串由 [DebugJsonSyntax] 的严格校验兜底，文本修复后
     * 重建时自动移除。
     */
    private fun refreshJsonSyntaxErrors(editor: Editor) {
        val markupModel = editor.markupModel
        for (highlighter in syntaxErrorHighlighters) {
            markupModel.removeHighlighter(highlighter)
        }
        syntaxErrorHighlighters.clear()
        val document = editor.document
        if (editor.isDisposed || document.textLength == 0) {
            return
        }
        val psiManager = PsiDocumentManager.getInstance(project)
        if (!psiManager.isCommitted(document)) {
            // 错误范围按最新文本计算，未提交时先同步 PSI
            psiManager.commitDocument(document)
        }
        val structural = ApplicationManager.getApplication().runReadAction(
            Computable<List<Pair<IntRange, String>>> {
                val psiFile = psiManager.getPsiFile(document) as? JsonFile ?: return@Computable emptyList()
                PsiTreeUtil.collectElementsOfType(psiFile, PsiErrorElement::class.java)
                    .mapNotNull { error ->
                        val range = error.textRange
                        if (range.isEmpty) null else (range.startOffset until range.endOffset) to error.errorDescription
                    }
            }
        )
        val issues = structural.ifEmpty {
            listOfNotNull(
                DebugJsonSyntax.strictIssue(document.text)?.let { issue ->
                    (issue.offset until issue.offset + 1) to issue.message
                }
            )
        }
        if (issues.isEmpty()) {
            return
        }
        val attributes = editor.colorsScheme.getAttributes(CodeInsightColors.ERRORS_ATTRIBUTES)
        for ((range, message) in issues) {
            val highlighter = markupModel.addRangeHighlighter(
                range.first,
                range.last + 1,
                HighlighterLayer.ERROR,
                attributes,
                HighlighterTargetArea.EXACT_RANGE
            )
            highlighter.errorStripeTooltip = message
            syntaxErrorHighlighters.add(highlighter)
        }
    }

    // ===== JSON 工具栏动作：与 Result 的图标一致，另加两个插入文件动作 =====

    /**
     * JSON 编辑器的图标工具栏。
     *
     * 主 JSON 页与 Label 页的 JSON 模式共用同一套动作：字段注释、格式化、重置、
     * 复制、插入文件路径/Base64 与软换行。每个编辑器各持有一份动作与
     * 工具栏，动作状态只跟随绑定的编辑器，互不干扰。
     */
    private inner class JsonEditorActions(
        val editor: EditorTextField,
        private val psiFile: () -> PsiFile?,
        private val initialTemplate: () -> String,
        private val comments: Map<String, String>,
        toolbarId: String
    ) {

        private val formatAction = object : AnAction(
            "Format JSON",
            "Reformat the JSON with 2-space indentation; comments are kept",
            AllIcons.Actions.ReformatCode
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) = format()

            override fun update(e: AnActionEvent) {
                // 虚拟 PSI 就绪后才能走平台格式化；就绪后工具栏刷新自动启用
                val available = editor.document.textLength > 0 && psiFile() != null
                e.presentation.isEnabled = available
                e.presentation.isVisible = editor.document.textLength > 0
            }
        }

        /** 字段注释开关：工具栏第一个图标，默认关闭。 */
        private val commentAction = object : ToggleAction(
            "Show Field Comments",
            "Show Javadoc comments after JSON fields",
            JsonFieldComments.icon()
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun isSelected(e: AnActionEvent): Boolean = jsonShowComments

            override fun setSelected(e: AnActionEvent, state: Boolean) = setJsonShowComments(state)

            override fun update(e: AnActionEvent) {
                val available = editor.document.textLength > 0
                e.presentation.isEnabled = available
                e.presentation.isVisible = available
                e.presentation.icon = JsonFieldComments.icon()
            }
        }

        /** JSON 参数的单行/多行切换；与 Result/Logs 一致，默认单行。 */
        private val wrapAction = object : ToggleAction(
            "Wrap Lines",
            "Wrap long JSON lines; disabled keeps one line and scrolls horizontally",
            AllIcons.Actions.ToggleSoftWrap
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun isSelected(e: AnActionEvent): Boolean = jsonWrapLines

            override fun setSelected(e: AnActionEvent, state: Boolean) = setJsonWrapLines(state)
        }

        private val copyAction = object : AnAction(
            "Copy JSON",
            "Copy the JSON arguments to the clipboard",
            AllIcons.Actions.Copy
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) = copy()

            override fun update(e: AnActionEvent) {
                val available = editor.text.isNotEmpty()
                e.presentation.isEnabled = available
                e.presentation.isVisible = available
            }
        }

        /** 插入本地文件路径：把绝对路径作为 JSON 字符串插入光标处。 */
        private val insertPathAction = object : AnAction(
            "Insert File Path",
            "Choose a local file and insert its absolute path as a JSON string",
            AllIcons.Actions.MenuOpen
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) {
                chooseLocalFile("Select File")?.let { file ->
                    insertText(JsonPrimitive(file.absolutePath).toString())
                }
            }
        }

        /** 插入文件内容：把文件读成 Base64 后作为 JSON 字符串插入光标处。 */
        private val insertBase64Action = object : AnAction(
            "Insert File as Base64",
            "Choose a local file and insert its Base64 content as a JSON string",
            AllIcons.FileTypes.Archive
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) {
                val file = chooseLocalFile("Select File") ?: return
                readInBackground(file) { base64 -> insertText(JsonPrimitive(base64).toString()) }
            }
        }

        /** 重置参数：把编辑器恢复为按方法参数生成的初始模板。 */
        private val resetAction = object : AnAction(
            "Reset JSON",
            "Restore the arguments to the initial template",
            AllIcons.Actions.Rollback
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) = reset()

            override fun update(e: AnActionEvent) {
                // 内容已与初始模板一致时不需要重置
                e.presentation.isEnabled = editor.text != initialTemplate()
                e.presentation.isVisible = true
            }
        }

        /** 工具栏动作顺序：注释 → 格式化 → 重置 → 复制 → 插入文件 → 换行。 */
        val actions: List<AnAction> = listOf(
            commentAction,
            formatAction,
            resetAction,
            copyAction,
            insertPathAction,
            insertBase64Action,
            wrapAction
        )

        /** 与 Logs 一样竖排在编辑器右侧。 */
        val toolbar = ActionManager.getInstance()
            .createActionToolbar(
                toolbarId,
                DefaultActionGroup().apply { actions.forEach { add(it) } },
                false
            )
            .apply { setTargetComponent(editor) }

        fun update() = toolbar.updateActionsIfMounted()

        /** 按开关重建字段行尾注释；编辑器尚未创建时跳过。 */
        fun refreshComments(target: Editor? = editor.getEditor(false)) {
            if (target == null) {
                return
            }
            JsonFieldComments.refresh(target, comments, jsonShowComments)
        }

        /** 在编辑器的光标/选区处插入文本。 */
        fun insertText(text: String) {
            val document = editor.document
            val length = document.textLength
            val selection = editor.editor?.selectionModel
            val start = (selection?.selectionStart ?: length).coerceIn(0, length)
            val end = (selection?.selectionEnd ?: start).coerceIn(start, length)
            WriteCommandAction.runWriteCommandAction(project) {
                document.replaceString(start, end, text)
            }
            editor.editor?.caretModel?.moveToOffset(start + text.length)
            editor.requestFocusInWindow()
        }

        /** 整段替换文本；文档修改要包在写命令里，才能进入撤销栈。 */
        fun setText(text: String) {
            WriteCommandAction.runWriteCommandAction(project) {
                editor.document.setText(text)
            }
        }

        /** 重置为初始模板。 */
        fun reset() {
            val template = initialTemplate()
            if (editor.text == template) {
                return
            }
            setText(template)
            // 编辑器尚未创建时没有光标可移，直接跳过
            editor.editor?.caretModel?.moveToOffset(0)
            // 文档监听会排队重建折叠与语法错误，这里先刷新工具栏可用状态
            update()
        }

        /**
         * 格式化 JSON：交给平台格式化器，与编辑器里的 Reformat Code 同一套实现。
         *
         * 平台对带注释与不完整的 JSON 同样有效：已识别的对象/数组按标准缩进重排，
         * 未闭合的字符串、数组或对象保持原样，不抛异常打断编辑。
         */
        fun format() {
            val document = editor.document
            if (document.textLength == 0) {
                return
            }
            var file = psiFile()
            if (file == null) {
                ensureJsonPsiReady()
                file = psiFile()
            }
            if (file == null) {
                return
            }
            WriteCommandAction.runWriteCommandAction(project) {
                val psiManager = PsiDocumentManager.getInstance(project)
                psiManager.commitDocument(document)
                CodeStyleManager.getInstance(project).reformatText(file, 0, document.textLength)
                psiManager.commitDocument(document)
            }
            // 重排会改写偏移，光标回到开头，避免落在错位的位置
            editor.editor?.caretModel?.moveToOffset(0)
        }

        /** 复制编辑器文本；注释与缩进原样保留。 */
        fun copy() {
            val text = editor.text
            if (text.isEmpty()) {
                return
            }
            CopyPasteManager.getInstance().setContents(StringSelection(text))
        }

        /** 切换软换行；默认单行，长行横向滚动。 */
        fun setSoftWrap(value: Boolean) {
            editor.getEditor(false)?.settings?.isUseSoftWraps = value
        }
    }

    /** 主 JSON 编辑器的工具栏动作。 */
    private val jsonActions = JsonEditorActions(
        editor = jsonEditor,
        psiFile = { jsonPsiFile },
        initialTemplate = { initialJsonTemplate },
        comments = jsonComments,
        toolbarId = "LuckyHttpClient.DebugArgumentsJson"
    )

    /** JSON 参数工具栏：与 Logs 一样竖排在编辑器右侧。 */
    private val jsonToolbar = jsonActions.toolbar

    /** JSON 参数容器：编辑器居中，工具栏竖排在右侧（与 Logs 一致）。 */
    private val jsonPanel = JPanel(BorderLayout()).apply {
        add(jsonEditor, BorderLayout.CENTER)
        add(jsonToolbar.component, BorderLayout.EAST)
    }

    private val argumentCards = JPanel(CardLayout())

    /** 表单模式卡片：参数滚动区的宿主。 */
    private val formCard = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(parameterScroll, BorderLayout.CENTER)
    }

    /**
     * Label 模式的参数标签栏：每个方法参数一枚胶囊。
     *
     * 挂在 Args 行左侧；Form/Json 模式隐藏，此时由 Args 胶囊占据同一位置。
     */
    private val labelTabBar = ReorderableTabBar(JBUI.scale(6)).apply {
        isOpaque = false
        // FlowLayout 会在首个标签前也加一个 hgap；用负左内边距抵消，
        // 让 Args 胶囊/参数标签贴齐 Args 行左缩进
        border = JBUI.Borders.emptyLeft(-JBUI.scale(6))
    }

    /** 参数 index → 标签胶囊；选中态切换时只改属性，不重建控件。 */
    private val labelTabs = LinkedHashMap<Int, ParameterTab>()

    /** Args 行便签的当前顺序键：拖动换位后按此顺序重建/重排标签栏。 */
    private val headerTabOrder = ArrayList<HeaderTabKey>()

    /** Args 行便签的拖动排序控制器：拖动阈值、插入指示线与释放后的顺序回调。 */
    private val headerTabReorder = TabReorderController(labelTabBar) { newVisible, moved ->
        reorderHeaderTabs(newVisible, moved)
    }

    /** Label 模式当前选中的参数；null 表示尚未选择。 */
    private var selectedLabelIndex: Int? = null

    /** 多窗格分屏时承载各结果窗格便签栏的宿主，排在 Args 参数便签右侧。 */
    private val paneHeadersHost = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
        isOpaque = false
    }

    /** Args 行横向滚动内容：Args/参数便签条 + 多窗格结果便签组。 */
    private val argsTabsRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
        isOpaque = false
        add(labelTabBar)
        add(paneHeadersHost)
    }

    /** 标签栏单行展示，参数多时横向滚动，不换行把 Args 行撑高。 */
    private val labelTabScroll = JBScrollPane(argsTabsRow).apply {
        isOpaque = false
        border = JBUI.Borders.empty()
        viewport.isOpaque = false
        verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
    }

    /** Label 模式每个参数背后的虚拟 JSON 文件；字段悬停文档挂在它上面。 */
    private val labelPsiFiles = LinkedHashMap<Int, PsiFile>()

    /** Label 模式 CODE 参数背后的虚拟 Java 源码文件；面板销毁时随编辑器置为失效。 */
    private val labelCodeFiles = LinkedHashMap<Int, DebugCodeFile>()

    /**
     * Label 模式每个参数的编辑器；内容是该参数的 JSON 值或 Java 源码。
     *
     * JSON 参数用 [TextFieldLabelEditor]，虚拟 PSI 足够支撑 JSON 补全；
     * Java 代码参数用 [CodeLabelEditor]，背后是平台真实文件编辑器，
     * 语法高亮、inspection 与补全都按“编辑器 → 文件 → PSI”的平台链路取上下文。
     */
    private val labelEditors = LinkedHashMap<Int, LabelEditor>()

    /** Label 模式每个参数的完整编辑页：模式下拉 + 三模式编辑器 + JSON 工具栏。 */
    private val labelPages = LinkedHashMap<Int, LabelPage>()

    /** Label 模式编辑器卡片：切换参数标签时只切换显示的编辑器。 */
    private val labelEditorCards = JPanel(CardLayout())

    /** 当前显示在卡片上的参数 index；用于测试与焦点切换。 */
    private var shownLabelIndex: Int? = null

    /** Label 模式卡片：Args 行下方只剩当前参数的代码编辑器。 */
    private val labelCard = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(labelEditorCards, BorderLayout.CENTER)
    }

    /**
     * Label 模式单个参数的编辑页。
     *
     * 每个参数页有三种传参方式：Simple 直接输入字面量、Json 编辑该参数的
     * JSON 值、Java 写代码构造实例。模式入口是参数标签上的图标（点击弹出
     * 菜单），各模式的编辑器独立缓存，切回时保留用户此前的内容；Simple 与
     * Json 之间切换会互相转换文本（字符串补/去 JSON 引号），Java 代码不参与转换。
     */
    private inner class LabelPage(val parameter: DebugParameter) {

        /** 当前传参方式；默认由 [DebugParameter.defaultLabelMode] 决定。 */
        var mode: DebugLabelMode = parameter.defaultLabelMode
            private set

        /** 各模式已创建的编辑器；按需创建，切回时不重建。 */
        private val editors = LinkedHashMap<DebugLabelMode, LabelEditor>()

        /** 编辑器卡片：切换模式时只切换显示。 */
        private val cards = JPanel(CardLayout())

        /** 右侧图标槽位：JSON 显示完整工具栏，Java 只显示重置按钮，Simple 隐藏。 */
        private val toolbarSlot = JPanel(BorderLayout()).apply {
            isOpaque = false
            isVisible = false
        }

        /** JSON 模式的工具栏动作；只在创建过 JSON 编辑器后存在。 */
        private var jsonEditorActions: JsonEditorActions? = null

        /** 页底错误提示：Simple 模式红字；JSON 模式改用编辑器行尾 inlay。 */
        val errorLabel = JBLabel().apply {
            isOpaque = false
            isVisible = false
            foreground = VALIDATION_ERROR_RED
            font = VALIDATION_ERROR_FONT
            border = JBUI.Borders.empty(2, 4, 2, 4)
        }

        /** 当前 Simple 编辑器的错误描边；切换模式/错误消失时清理。 */
        private var editorHighlight: ErrorHighlight? = null

        /** 页主体：当前模式的编辑器 + 右侧图标槽位；模式入口在参数标签上。 */
        val component: JPanel = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(cards, BorderLayout.CENTER)
            add(toolbarSlot, BorderLayout.EAST)
            add(errorLabel, BorderLayout.SOUTH)
        }

        /** Java 代码的骨架提示：错误直接标在代码区域（波浪线 + 行尾红字）。 */
        private var javaSkeletonHints: SkeletonErrorHints? = null

        /** Java 模式的重置动作：丢弃修改，强制恢复按参数生成的原始模板。 */
        private val javaResetAction = object : AnAction(
            "Reset Code",
            "Restore the Java template generated for this parameter",
            AllIcons.Actions.Rollback
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) = restoreJavaTemplate()

            override fun update(e: AnActionEvent) {
                val editor = editors[DebugLabelMode.JAVA]
                if (editor == null) {
                    e.presentation.isEnabled = false
                    return
                }
                // 与原始模板一致时没有可重置的内容
                e.presentation.isEnabled = editor.text != DebugCodeArguments.skeleton(parameter)
            }
        }

        /** Java 模式的历史按钮：列出该参数 Java 代码的历史版本并与当前代码对比。 */
        private val javaHistoryAction = object : AnAction(
            "Code History",
            "Compare the current Java code with earlier versions",
            AllIcons.Vcs.History
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) {
                showCodeHistory(
                    anchor = e.inputEvent?.component ?: component,
                    title = "Java Code History — ${parameter.name}",
                    key = javaHistoryKey(parameter.index),
                    // Diff 右侧直接包装当前编辑器文档：对比窗口里改的就是这段代码
                    currentDocument = { editors[DebugLabelMode.JAVA]?.document }
                )
            }
        }

        /** Java 模式的帮助按钮：完整说明骨架约定与示例代码。 */
        private val javaHelpAction = object : AnAction(
            "Code Help",
            "Show how to write and extend the Java argument code",
            AllIcons.Actions.Help
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun actionPerformed(e: AnActionEvent) {
                DebugCodeHelp.show(
                    project,
                    e.inputEvent?.component ?: component,
                    "Java Argument Code Help"
                ) { DebugCodeHelp.argumentBody(parameter) }
            }
        }

        /** Java 模式「编辑区编辑」：在主编辑区打开该参数的虚拟源码文件。 */
        private val javaOpenInEditorAction = DebugCodeEditActions.openInEditorAction(
            project,
            { labelCodeFiles[parameter.index]?.virtualFile }
        )

        /** Java 模式「窗口编辑」：弹出较大窗口，复用同款真实文件编辑器编辑该参数代码。 */
        private val javaWindowEditAction = DebugCodeEditActions.windowEditAction(
            project,
            "Java Code — ${parameter.name}",
            { labelCodeFiles[parameter.index] }
        )

        /** Java 模式的重置/历史/帮助按钮：竖排在编辑器右侧，与 JSON/Logs 的图标栏一致。 */
        private val javaToolbar = ActionManager.getInstance()
            .createActionToolbar(
                "LuckyHttpClient.DebugArgumentJava${parameter.index}",
                DefaultActionGroup().apply {
                    add(javaOpenInEditorAction)
                    add(javaWindowEditAction)
                    add(javaResetAction)
                    add(javaHistoryAction)
                    add(javaHelpAction)
                },
                false
            )
            .apply { setTargetComponent(component) }

        /** 当前模式显示的编辑器。 */
        val currentEditor: LabelEditor get() = editors.getValue(mode)

        /** 当前模式的编辑器文本。 */
        val currentText: String get() = currentEditor.text

        init {
            ensureEditor(mode, initialLabelTextOf(parameter, mode))
            (cards.layout as CardLayout).show(cards, mode.name)
            // 默认模式可能是 JSON/Java，右侧图标随模式一起出现
            updateToolbarSlot()
        }

        /** 切换传参方式：保留各模式已编辑的内容，首次进入时按来源模式转换。 */
        fun selectMode(newMode: DebugLabelMode) {
            if (newMode == mode) {
                return
            }
            val previous = mode
            val previousText = editors[previous]?.text.orEmpty()
            mode = newMode
            if (previous == DebugLabelMode.JAVA && newMode != DebugLabelMode.JAVA) {
                // 切出 Java 后代码区不可见，骨架波浪线随编辑器一起移除
                javaSkeletonHints?.clear()
            }
            ensureEditor(newMode, migratedText(previous, previousText, newMode))
            (cards.layout as CardLayout).show(cards, newMode.name)
            updateToolbarSlot()
            // 模式入口在参数标签上：图标与提示跟随当前模式
            labelTabs[parameter.index]?.apply {
                modeIcon = labelModeIconOf(newMode)
                toolTipText = labelModeHint(newMode)
            }
            // 面板按当前模式传递值的读写与软换行等操作
            labelEditors[parameter.index] = currentEditor
            refreshComments()
            updateToolbar()
            refreshValidation()
            cards.revalidate()
            cards.repaint()
            toolbarSlot.revalidate()
            toolbarSlot.repaint()
        }

        /** 当前编辑器内容 → 表单值；JSON 模式解析失败时抛 [DebugArgumentCodec.CodecException]。 */
        fun formValue(): String = when (mode) {
            DebugLabelMode.SIMPLE -> currentText
            DebugLabelMode.JSON -> DebugArgumentCodec.formValueOfLabelText(parameter, currentText)
            DebugLabelMode.JAVA -> currentText
        }

        /** 把表单/整段 JSON 的值写回当前编辑器；Java 代码不接收值模式的输入。 */
        fun applyFormValue(value: String) {
            if (mode == DebugLabelMode.JAVA) {
                return
            }
            val text = when {
                value.isBlank() && mode == DebugLabelMode.SIMPLE ->
                    DebugArgumentCodec.simpleTemplateOf(parameter)
                value.isBlank() -> DebugArgumentCodec.labelTemplateOf(parameter)
                mode == DebugLabelMode.SIMPLE -> value
                // JSON 模式用完整模板补齐表单跳过的空字段，保证覆盖所有字段
                else -> DebugArgumentCodec.labelJsonTextOfFormValue(parameter, value)
            }
            WriteCommandAction.runWriteCommandAction(project) { currentEditor.document.setText(text) }
        }

        /**
         * 历史回填：切到记录中的传参方式并写入原始文本。
         *
         * 与 [applyFormValue] 不同，这里不做跨模式的值转换，直接写入历史原文，
         * 保证回填内容与当时提交的完全一致。
         */
        fun applyHistoryInput(targetMode: DebugLabelMode, text: String) {
            selectMode(targetMode)
            WriteCommandAction.runWriteCommandAction(project) {
                currentEditor.document.setText(text)
            }
            labelEditors[parameter.index] = currentEditor
            refreshComments()
            updateToolbar()
            refreshValidation()
        }

        /** 按全局开关重建 JSON 编辑器的字段注释；未创建的编辑器在首次显示时再建。 */
        fun refreshComments() {
            val actions = jsonEditorActions ?: return
            actions.refreshComments(editors[DebugLabelMode.JSON]?.currentEditor(true))
        }

        fun updateToolbar() {
            jsonEditorActions?.update()
            javaToolbar.updateActionsIfMounted()
        }

        /** 右侧图标随模式切换：JSON 工具栏 → Java 重置按钮 → Simple 隐藏。 */
        private fun updateToolbarSlot() {
            toolbarSlot.removeAll()
            val content = when (mode) {
                DebugLabelMode.JSON -> jsonEditorActions?.toolbar?.component
                DebugLabelMode.JAVA -> javaToolbar.component
                DebugLabelMode.SIMPLE -> null
            }
            if (content != null) {
                toolbarSlot.add(content, BorderLayout.CENTER)
            }
            toolbarSlot.isVisible = content != null
            toolbarSlot.revalidate()
            toolbarSlot.repaint()
        }

        /** 右侧重置按钮：丢弃所有修改，强制把 Java 代码恢复为原始模板。 */
        private fun restoreJavaTemplate() {
            val editor = editors[DebugLabelMode.JAVA] ?: return
            val template = DebugCodeArguments.skeleton(parameter)
            if (editor.text == template) {
                return
            }
            // 重置前的编辑先落库；模板版本作为独立快照保留，不参与后续编辑的合并
            val key = javaHistoryKey(parameter.index)
            flushCodeHistory()
            codeHistoryStore.record(key, template, pinned = true)
            pendingCodeHistory.remove(key)
            WriteCommandAction.runWriteCommandAction(project) {
                editor.document.setText(template)
            }
            editor.currentEditor(false)?.caretModel?.moveToOffset(0)
            updateToolbar()
            refreshValidation()
        }

        /**
         * 行尾提示的 Restore 链接：只修骨架结构。
         *
         * 类声明、@Component 与入口方法签名恢复为模板；方法体、import 区与
         * 用户添加的其它成员都保留，重置前的内容仍在撤销栈里。
         */
        private fun repairJavaSkeleton() {
            val editor = editors[DebugLabelMode.JAVA] ?: return
            val template = DebugCodeArguments.skeleton(parameter)
            val restored = DebugCodeSkeletonBody.merge(template, editor.text)
            if (editor.text == restored) {
                return
            }
            // 重置前的编辑先落库；骨架版本作为独立快照保留，不参与后续编辑的合并
            val key = javaHistoryKey(parameter.index)
            flushCodeHistory()
            codeHistoryStore.record(key, restored, pinned = true)
            pendingCodeHistory.remove(key)
            WriteCommandAction.runWriteCommandAction(project) {
                editor.document.setText(restored)
            }
            editor.currentEditor(false)?.caretModel?.moveToOffset(0)
            updateToolbar()
            refreshValidation()
        }

        fun setSoftWraps(value: Boolean) {
            editors.values.forEach { it.setSoftWraps(value) }
        }

        /**
         * 当前模式的实时校验。
         *
         * Simple 用输入框红边 + 下方红字；JSON 与 Java 都在编辑器内
         * 画错误（波浪线 + 行尾红字）。
         */
        fun refreshValidation() {
            // 校验会按 PSI 提交 JSON 文档（inlay 与 key 高亮）；文档变更等非用户
            // 活动事件下不在写安全上下文，写安全时同步执行，否则排到写安全事件
            runInWriteSafeContext {
                when (mode) {
                    DebugLabelMode.SIMPLE -> {
                        refreshJsonHints(emptyList())
                        showPageError(DebugParameterValidator.validateText(currentText, parameter))
                    }

                    DebugLabelMode.JSON -> {
                        showPageError(null)
                        refreshJsonHints(jsonIssues())
                        // 立即给 key 上色，避免 daemon 触发前的绿→紫闪烁
                        editors[DebugLabelMode.JSON]?.currentEditor(false)?.let {
                            JsonPropertyKeyHighlighter.refresh(it)
                        }
                    }

                    DebugLabelMode.JAVA -> {
                        // 骨架错误直接标在代码区域；执行前会再次拦截，避免编译错误进后台
                        showPageError(null)
                        refreshJsonHints(emptyList())
                        refreshJavaValidation()
                        // 骨架文本变化会改变重置按钮的可用状态
                        javaToolbar.updateActionsIfMounted()
                    }
                }
            }
        }

        /** 执行前收集本参数在当前模式下的错误，并把提示刷新到界面。 */
        fun validationErrors(): List<String> {
            refreshValidation()
            return when (mode) {
                DebugLabelMode.SIMPLE ->
                    listOfNotNull(DebugParameterValidator.validateText(currentText, parameter))
                        .map { "${parameter.name}：$it" }

                DebugLabelMode.JSON -> jsonIssues().map { issue ->
                    val relative = issue.jsonPath.drop(1).joinToString(".")
                    if (relative.isEmpty()) {
                        "${parameter.name}：${issue.message}"
                    } else {
                        "${parameter.name}.$relative：${issue.message}"
                    }
                }

                DebugLabelMode.JAVA ->
                    DebugCodeSkeletonValidator.validateArgument(parameter.index, currentText) +
                        listOfNotNull(
                            DebugScriptResultTypeCheck
                                .incompatibleArgumentIssue(project, currentText, parameter)
                                ?.message
                        )
                        .map { "${parameter.name}：$it" }
            }
        }

        /**
         * 执行阻断提示用：create() 返回类型与参数类型不匹配的问题（带定位范围）；
         * 非 Java 模式或类型兼容时为 null。
         */
        fun javaTypeMismatchIssue(): DebugCodeSkeletonValidator.Issue? =
            if (mode == DebugLabelMode.JAVA) {
                DebugScriptResultTypeCheck.incompatibleArgumentIssue(project, currentText, parameter)
            } else {
                null
            }

        /** 测试：Java 模式的底层 Editor；未创建时不新建。 */
        fun javaEditorForTest(): Editor? = editors[DebugLabelMode.JAVA]?.currentEditor(false)

        /** 测试：Simple 模式当前显示的错误文案。 */
        fun errorForTest(): String? =
            errorLabel.takeIf { it.isVisible }?.text

        /** 测试：JSON 编辑器当前渲染的校验提示文本。 */
        fun jsonValidationMessagesForTest(): List<String> {
            val editor = editors[DebugLabelMode.JSON]?.currentEditor(false) ?: return emptyList()
            return jsonValidationHints[editor]?.messages().orEmpty()
        }

        private fun jsonIssues(): List<DebugParameterValidator.Issue> =
            if (currentText.isBlank()) {
                emptyList()
            } else {
                DebugParameterValidator.validateJsonValueText(currentText, parameter)
            }

        /** 最近一次完成类型兼容性检查的 Java 源码及其结果。 */
        private var checkedTypeText: String? = null
        private var checkedTypeIssue: DebugCodeSkeletonValidator.Issue? = null

        /** 正在后台检查的 Java 源码；同一文本不会重复提交。 */
        private var pendingTypeText: String? = null
        private var typeValidationGeneration = 0

        /** 骨架文本校验（纯文本，极快）与类型兼容性检查（PSI/索引）分开刷新。 */
        private fun refreshJavaValidation() {
            val text = editors[DebugLabelMode.JAVA]?.text.orEmpty()
            val skeleton = if (text.isBlank()) {
                emptyList()
            } else {
                DebugCodeSkeletonValidator.argumentIssues(parameter.index, text)
            }
            val typeIssue = if (checkedTypeText == text) checkedTypeIssue else null
            refreshSkeletonHints(skeleton + listOfNotNull(typeIssue))
            scheduleJavaTypeCheck(text)
        }

        /** 默认模板必然与参数类型兼容，无需查询索引；用户改动后在后台检查。 */
        private fun needsJavaTypeCheck(text: String): Boolean =
            text.isNotBlank() &&
                text.trim() != DebugCodeArguments.skeleton(parameter).trim() &&
                parameter.typeName.isNotBlank() &&
                parameter.typeName != "void"

        private fun scheduleJavaTypeCheck(text: String) {
            if (!needsJavaTypeCheck(text)) {
                if (checkedTypeText != text || checkedTypeIssue != null || pendingTypeText != null) {
                    ++typeValidationGeneration
                    pendingTypeText = null
                    checkedTypeText = text
                    checkedTypeIssue = null
                }
                return
            }
            if (checkedTypeText == text || pendingTypeText == text) {
                return
            }
            val generation = ++typeValidationGeneration
            pendingTypeText = text
            if (ApplicationManager.getApplication().isUnitTestMode) {
                val issue = DebugScriptResultTypeCheck.incompatibleArgumentIssue(project, text, parameter)
                applyJavaTypeResult(generation, text, issue)
                return
            }
            // 索引查询不能跑在 EDT：先显示骨架问题，类型问题返回后在当前文本仍一致时补上
            ReadAction.nonBlocking<DebugCodeSkeletonValidator.Issue?> {
                DebugScriptResultTypeCheck.incompatibleArgumentIssue(project, text, parameter)
            }
                .expireWhen { disposed }
                .finishOnUiThread(ModalityState.nonModal()) { issue ->
                    if (!disposed) {
                        applyJavaTypeResult(generation, text, issue)
                    }
                }
                .submit(AppExecutorUtil.getAppExecutorService())
                .onError {
                    if (generation == typeValidationGeneration && pendingTypeText == text) {
                        pendingTypeText = null
                    }
                }
        }

        private fun applyJavaTypeResult(
            generation: Int,
            text: String,
            issue: DebugCodeSkeletonValidator.Issue?
        ) {
            if (generation != typeValidationGeneration || pendingTypeText != text) {
                return
            }
            pendingTypeText = null
            checkedTypeText = text
            checkedTypeIssue = issue
            if (disposed || mode != DebugLabelMode.JAVA) {
                return
            }
            val current = editors[DebugLabelMode.JAVA]?.text.orEmpty()
            if (current != text) {
                return
            }
            val skeleton = if (text.isBlank()) {
                emptyList()
            } else {
                DebugCodeSkeletonValidator.argumentIssues(parameter.index, text)
            }
            refreshSkeletonHints(skeleton + listOfNotNull(issue))
        }

        /**
         * Java 骨架错误直接标在代码区域：出错 token 红色波浪线，行尾红字。
         *
         * 编辑器未创建（回退纯文本）时跳过内嵌提示；外部镜像编辑器
         * （窗口编辑 / 主编辑区）共享同一文档，随最新问题一起刷新。
         */
        private fun refreshSkeletonHints(issues: List<DebugCodeSkeletonValidator.Issue>) {
            val editor = editors[DebugLabelMode.JAVA]?.currentEditor(false)
            if (editor == null || editor.isDisposed) {
                javaSkeletonHints?.clear()
                javaSkeletonHints = null
            } else {
                val hints = javaSkeletonHints?.takeIf { it.editor === editor }
                    ?: SkeletonErrorHints(editor) { repairJavaSkeleton() }.also { javaSkeletonHints = it }
                hints.refresh(issues)
            }
            labelCodeFiles[parameter.index]?.document?.let { refreshMirroredHints(it, issues) }
        }

        /**
         * 当前 Java 代码的骨架结构 + create() 返回类型兼容性问题；空文本返回空。
         * 内嵌与外部镜像编辑器共用，保证两处提示一致。
         */
        fun computeJavaIssues(): List<DebugCodeSkeletonValidator.Issue> {
            val text = editors[DebugLabelMode.JAVA]?.text.orEmpty()
            if (text.isBlank()) {
                return emptyList()
            }
            val skeleton = DebugCodeSkeletonValidator.argumentIssues(parameter.index, text)
            scheduleJavaTypeCheck(text)
            val typeIssue = if (checkedTypeText == text) checkedTypeIssue else null
            return skeleton + listOfNotNull(typeIssue)
        }

        /** 镜像用：该参数 Java 编辑器的共享文档。 */
        internal fun mirrorJavaDocument(): Document? = editors[DebugLabelMode.JAVA]?.document

        /** 镜像用：内嵌 Java 编辑器（用于区分外部 editor）；未创建时为空。 */
        internal fun mirrorJavaEditor(): Editor? = editors[DebugLabelMode.JAVA]?.currentEditor(false)

        /** 镜像用：行尾 Restore 链接在当前参数 Java 页的修复动作。 */
        internal fun mirrorRepair() = repairJavaSkeleton()

        /** JSON 页的 inlay 由页面对应的虚拟文件定位；编辑器未创建时直接跳过。 */
        private fun refreshJsonHints(issues: List<DebugParameterValidator.Issue>) {
            val editor = editors[DebugLabelMode.JSON]?.currentEditor(false) ?: return
            if (editor.isDisposed) {
                return
            }
            // Label 编辑器里根就是参数值本身，没有参数名那一层路径
            val relative = issues.map { issue -> issue.copy(jsonPath = issue.jsonPath.drop(1)) }
            validationHintsFor(editor) { labelPsiFiles[parameter.index] }.refresh(relative)
        }

        /**
         * 页底错误红字：仅 Simple 模式使用（输入框红框 + 下方红字）；
         * JSON 与 Java 的提示都画在编辑器内。
         */
        private fun showPageError(message: String?) {
            if (message == null || mode != DebugLabelMode.SIMPLE) {
                editorHighlight?.set(false)
                editorHighlight = null
                if (errorLabel.isVisible) {
                    errorLabel.isVisible = false
                    component.revalidate()
                    component.repaint()
                }
                return
            }
            if (mode == DebugLabelMode.SIMPLE) {
                if (editorHighlight == null) {
                    editorHighlight = ErrorHighlight(currentEditor.component)
                    editorHighlight?.set(true)
                }
            }
            if (errorLabel.text != message) {
                errorLabel.text = message
            }
            if (!errorLabel.isVisible) {
                errorLabel.isVisible = true
            }
            component.revalidate()
            component.repaint()
        }

        /** 测试：Java 编辑器内渲染的骨架错误消息。 */
        fun javaSkeletonMessagesForTest(): List<String> = javaSkeletonHints?.messages().orEmpty()

        /** 测试：Java 编辑器内画出的骨架错误波浪线数量。 */
        fun javaSkeletonHighlightCountForTest(): Int = javaSkeletonHints?.highlighterCount() ?: 0

        /** 测试：点击 Java 行尾提示里的 Restore 链接。 */
        fun clickJavaRestoreForTest(): Boolean = javaSkeletonHints?.clickRestoreForTest() == true

        /** 测试：Java 编辑器的文档；历史对比右侧直接包装它。 */
        fun javaDocumentForTest(): Document? = editors[DebugLabelMode.JAVA]?.document

        /** 测试：模拟在下拉里选择模式。 */
        fun selectModeForTest(newMode: DebugLabelMode) = selectMode(newMode)

        /** 测试：指定模式的编辑器文本。 */
        fun editorTextForTest(target: DebugLabelMode): String? = editors[target]?.text

        /** 测试：JSON 工具栏是否竖排在编辑器右侧。 */
        fun jsonToolbarOnRightForTest(): Boolean =
            (component.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === toolbarSlot &&
                toolbarSlot.componentCount > 0

        /** 测试：页头已移除，模式入口改到参数标签上的图标。 */
        fun hasModeHeaderForTest(): Boolean =
            (component.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.NORTH) != null

        /** 测试：JSON 模式工具栏是否可见。 */
        fun jsonToolbarVisibleForTest(): Boolean =
            mode == DebugLabelMode.JSON && toolbarSlot.isVisible && jsonEditorActions != null

        /** 测试：Java 模式的重置按钮是否竖排在编辑器右侧。 */
        fun javaToolbarOnRightForTest(): Boolean =
            mode == DebugLabelMode.JAVA &&
                (component.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === toolbarSlot &&
                toolbarSlot.componentCount > 0

        /** 测试：Java 模式重置按钮是否可见。 */
        fun javaToolbarVisibleForTest(): Boolean =
            mode == DebugLabelMode.JAVA && toolbarSlot.isVisible

        /** 测试：点击 Java 模式右侧的重置按钮。 */
        fun restoreJavaTemplateForTest() = restoreJavaTemplate()

        /** 测试：Java 工具栏上的帮助动作。 */
        fun javaHelpActionForTest(): AnAction = javaHelpAction

        /** 创建或复用指定模式的编辑器；首次创建时写入 [initialText]。 */
        private fun ensureEditor(target: DebugLabelMode, initialText: String): LabelEditor {
            editors[target]?.let { return it }
            val editor = when (target) {
                DebugLabelMode.SIMPLE -> createSimpleEditor(initialText)
                DebugLabelMode.JSON -> createJsonEditor(initialText)
                DebugLabelMode.JAVA -> createJavaEditor(initialText)
            }
            editors[target] = editor
            cards.add(editor.component, target.name)
            if (target == DebugLabelMode.JAVA) {
                // 初始骨架作为历史基线；之后的编辑合并进新版本，基线始终保留
                codeHistoryStore.record(javaHistoryKey(parameter.index), initialText, pinned = true)
                // 右键 Local History 菜单据此识别编辑器并反查历史
                DebugCodeHistoryLinks.getInstance(project).link(
                    editor.document,
                    javaHistoryKey(parameter.index),
                    "Java Code History — ${parameter.name}"
                )
            }
            // 三种编辑器共用实时校验：Simple 红框、JSON/Java 行尾提示
            editor.document.addDocumentListener(object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    // Label 输入实时写入项目存储，重启 IDE 后按方法恢复
                    persistArguments()
                    if (target == DebugLabelMode.JAVA) {
                        labelCodeFiles[parameter.index]?.let {
                            registerDebugCodeFile(it, editor.document.text)
                        }
                        scheduleCodeHistory(javaHistoryKey(parameter.index), editor.document.text)
                    }
                    if (target == DebugLabelMode.JSON || target == DebugLabelMode.JAVA) {
                        // 提示要等本次文档事件结束再重建 inlay/高亮
                        ApplicationManager.getApplication().invokeLater {
                            if (editors[target] === editor) {
                                refreshValidation()
                            }
                        }
                    } else if (editors[mode] === editor) {
                        refreshValidation()
                    }
                }
            })
            return editor
        }

        /** Simple 模式：纯文本编辑器，内容就是最终提交的字面量。 */
        private fun createSimpleEditor(initialText: String): LabelEditor {
            val fileType = PlainTextFileType.INSTANCE
            return TextFieldLabelEditor(newLabelEditor(null, initialText, fileType), fileType)
        }

        /** JSON 模式：虚拟 JSON 文件支撑高亮/补全，并挂上字段悬停文档。 */
        private fun createJsonEditor(initialText: String): LabelEditor {
            val fileType = JsonFileType.INSTANCE
            // 2026.3 起文档获取要求读访问：虚拟文件、字段索引与文档一起在读操作里准备
            val (psiFile, document) = ApplicationManager.getApplication().runReadAction(
                Computable<Pair<PsiFile, Document?>> {
                    val file = PsiFileFactory.getInstance(project).createFileFromText(
                        LABEL_EDITOR_FILE_PREFIX + parameter.index + ".json",
                        fileType,
                        initialText,
                        System.currentTimeMillis(),
                        // 与主 JSON 文件一致：3 参重载没有 virtualFile，必须显式开启事件系统
                        true
                    )
                    if (parameter.kind == DebugParameterKind.OBJECT && parameter.fields.isNotEmpty()) {
                        DebugJsonDocumentation.attachFields(file, parameter)
                    }
                    // 平台补全复制虚拟文件时要求副本带 original，否则触发平台断言
                    DebugJsonPsiCopySupport.bindOriginalFile(file)
                    file to file.viewProvider.document
                }
            )
            labelPsiFiles[parameter.index] = psiFile
            val field = newLabelEditor(document, initialText, fileType) { editor ->
                // 编辑器首次创建时立即上色，不等 daemon 的语义高亮
                JsonPropertyKeyHighlighter.refresh(editor)
            }
            val actions = JsonEditorActions(
                editor = field,
                psiFile = { psiFile },
                initialTemplate = { DebugArgumentCodec.labelTemplateOf(parameter) },
                comments = DebugJsonDocumentation.fieldCommentsOf(parameter),
                toolbarId = "LuckyHttpClient.DebugArgumentJson${parameter.index}"
            )
            jsonEditorActions = actions
            // 文档变化会挪动字段偏移，开启注释时按最新文本重建 inlay
            field.document.addDocumentListener(object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    if (jsonShowComments) {
                        ApplicationManager.getApplication().invokeLater {
                            // 编辑器已销毁时 getEditor(false) 返回 null，由 refreshComments 跳过
                            actions.refreshComments(field.getEditor(false))
                        }
                    }
                    actions.update()
                }
            })
            return TextFieldLabelEditor(field, fileType)
        }

        /** Java 模式：DebugCodeFile 真实文件编辑器，daemon 提供补全与检查。 */
        private fun createJavaEditor(initialText: String): LabelEditor {
            val fileType = JavaFileType.INSTANCE
            val codeFile = DebugCodeFile.create(
                project,
                DebugCodeArguments.classNameOf(parameter.index) + ".java",
                initialText,
                debugCodeScopeKey
            )
            val document = codeFile?.document
            if (codeFile == null || document == null) {
                // 虚拟文件创建失败时退回纯文本：仍能编辑与提交，只是没有补全
                codeFile?.release()
                return TextFieldLabelEditor(newLabelEditor(null, initialText, fileType), fileType)
            }
            labelCodeFiles[parameter.index] = codeFile
            registerDebugCodeFile(codeFile, initialText)
            val host = DebugCodeEditorHost.create(project, codeFile, jsonWrapLines)
            if (host == null) {
                // 编辑器创建失败时保留虚拟文档，至少还能编辑与提交
                return TextFieldLabelEditor(newLabelEditor(document, initialText, fileType), fileType)
            }
            // 真实文件编辑器随面板销毁；TextEditorImpl.dispose 会释放底层 Editor
            Disposer.register(alarmDisposable, host)
            host.component.toolTipText = parameter.displayTypeName +
                " — compiled by the debug launcher; keep the class name, @Component and create() method"
            return CodeLabelEditor(host, fileType)
        }

        /** 首次进入某个模式时的初始文本：Simple/Json 互相转换，Java 用代码骨架。 */
        private fun migratedText(from: DebugLabelMode, text: String, to: DebugLabelMode): String = when {
            from == to -> text
            from == DebugLabelMode.SIMPLE && to == DebugLabelMode.JSON ->
                DebugArgumentCodec.jsonTextOfSimpleText(parameter, text)
            from == DebugLabelMode.JSON && to == DebugLabelMode.SIMPLE ->
                DebugArgumentCodec.simpleTextOfJsonText(parameter, text)
            to == DebugLabelMode.JAVA -> DebugCodeArguments.skeleton(parameter)
            // 从 Java 切回值模式：取表单/整段 JSON 的当前值，没有时用模板
            to == DebugLabelMode.JSON -> initialJsonLabelText(parameter)
            else -> initialSimpleLabelText(parameter)
        }

    }

    /** Result 正文：只读编辑器（与 Logs 同字体），JSON 带行号、高亮与折叠。 */
    private val resultView = DebugResultView(
        project,
        moduleProvider = { module },
        targetProvider = { target },
        onCancelInvoke = { cancelInvoke() },
        onStopContainer = { stopContainerStartup() }
    )

    /** Result 页：只读结果视图；容器未启动时由执行按钮自动启动，不再单独提示。 */
    private val resultPage = JPanel(BorderLayout()).apply {
        add(resultView.component, BorderLayout.CENTER)
    }

    /** 脚本按接口方法持久化：类名 + 方法签名，重载方法各自独立。 */
    private val scriptKey: String = "${target.className}#${target.signature}"

    private val scriptStore: DebugScriptStore = DebugScriptStore.getInstance(project)

    /** Args 与 Script 使用同一个方法标识，重启 IDE 后按方法恢复输入。 */
    private val argumentsKey: String = scriptKey

    private val argumentsStore: DebugArgumentsStore = DebugArgumentsStore.getInstance(project)

    /** 调用超时同样按方法持久化，与 Args/Script 共用 [argumentsKey]。 */
    private val timeoutStore: DebugTimeoutStore = DebugTimeoutStore.getInstance(project)

    /** 代码编辑历史：Args 的 Java 代码与 Result Script 各自记录版本快照。 */
    private val codeHistoryStore: DebugCodeHistoryStore = DebugCodeHistoryStore.getInstance(project)

    /** 待写入历史的文本；同一编辑器连续输入只记录停止输入后的最后一个版本。 */
    private val pendingCodeHistory = LinkedHashMap<String, String>()

    /** 最近一次历史写入的排程时间；只有最后排程的回调真正落库。 */
    private var historyFlushScheduledAt = 0L

    /** Args Java 代码的历史 key：每个参数独立。 */
    private fun javaHistoryKey(index: Int): String = "$argumentsKey#java:$index"

    /** 当前方法的调用超时（秒）：方法级设置优先，其次全局默认值。 */
    fun timeoutSeconds(): Int =
        timeoutStore.timeoutSecondsOf(argumentsKey) ?: timeoutStore.globalTimeoutSeconds()

    /** 保存当前方法的调用超时（秒），下一次执行生效。 */
    fun setTimeoutSeconds(seconds: Int) {
        timeoutStore.putTimeoutSeconds(argumentsKey, seconds)
    }

    /** Result Script 的历史 key：每个方法独立。 */
    private fun scriptHistoryKey(): String = "$scriptKey#script"

    /** 记录一次编辑快照；停止输入后统一落库，避免每个字符都产生一个版本。 */
    private fun scheduleCodeHistory(key: String, text: String) {
        if (disposed || text.isBlank()) {
            return
        }
        pendingCodeHistory[key] = text
        val scheduledAt = System.currentTimeMillis()
        historyFlushScheduledAt = scheduledAt
        // 新的输入会重设时间戳，之前排程的回调检查后直接退出
        alarm.addRequest({
            if (!disposed && historyFlushScheduledAt == scheduledAt) {
                flushCodeHistory()
            }
        }, HISTORY_FLUSH_DELAY_MILLIS)
    }

    /** 把待写入的历史立即落库；打开历史列表与面板销毁前调用。 */
    private fun flushCodeHistory() {
        historyFlushScheduledAt = 0L
        if (pendingCodeHistory.isEmpty()) {
            return
        }
        val batch = LinkedHashMap(pendingCodeHistory)
        pendingCodeHistory.clear()
        batch.forEach { (key, text) ->
            // 与 IDEA Local History 一致：同一编辑会话只保留最终文本，不逐次追加版本
            codeHistoryStore.record(
                key,
                text,
                mergeWindowMillis = DebugCodeHistoryStore.MERGE_WINDOW_MILLIS
            )
        }
    }

    /**
     * 弹出历史版本列表；选中后在平台 Diff 窗口里对比历史版本与当前代码。
     *
     * 最新版本排在最前；与当前代码相同的版本也保留，用户可以直接看到
     * “当前版本”与某个历史版本的差异。列表与差异窗口的实现与右键
     * Local History 菜单共用 [DebugCodeHistoryUi]。
     */
    private fun showCodeHistory(
        anchor: Component,
        title: String,
        key: String,
        currentDocument: () -> Document?
    ) {
        // 先把防抖中的最新编辑落库，列表才能覆盖刚写完的版本
        flushCodeHistory()
        DebugCodeHistoryUi.showHistory(project, anchor, title, key, currentDocument())
    }

    /** 恢复参数期间抑制文档监听触发的保存，避免中间状态覆盖存储。 */
    private var restoringArguments = false

    /** Script 编辑器内的骨架提示：错误直接标在代码区域（波浪线 + 行尾红字）。 */
    private var scriptSkeletonHints: SkeletonErrorHints? = null

    /** Script 的类型兼容性检查结果与在途状态（按源码文本匹配）。 */
    private var scriptCheckedTypeText: String? = null
    private var scriptCheckedTypeIssue: DebugCodeSkeletonValidator.Issue? = null
    private var scriptPendingTypeText: String? = null
    private var scriptTypeValidationGeneration = 0

    /**
     * 外部编辑器（窗口编辑弹框 / 主编辑区）的骨架提示镜像。
     *
     * 这些编辑器与面板内嵌编辑器共享同一份 [Document]，但波浪线/inlay 是
     * editor 级的，不会自动同步；这里为每个外部 editor 单独挂一份
     * [SkeletonErrorHints]，文档变化时随内嵌编辑器一起刷新。
     */
    private val mirroredSkeletonHints = LinkedHashMap<Editor, MirroredSkeletonHints>()

    /** 一份外部编辑器的骨架提示：绑定的共享文档 + 重算当前问题的入口。 */
    private inner class MirroredSkeletonHints(
        val document: Document,
        val hints: SkeletonErrorHints,
        val issues: () -> List<DebugCodeSkeletonValidator.Issue>
    )

    /** Script 页：首次选中时创建编辑器，未打开时直接读取持久化内容或默认骨架。 */
    private val scriptPage = JPanel(BorderLayout()).apply {
        isOpaque = false
    }

    /** 当前面板的脚本编辑器；按需创建，未创建时读取持久化脚本或骨架。 */
    private var scriptEditorState: ScriptEditorState? = null

    /** Script 重置动作：丢弃修改，强制恢复方法对应的原始模板。 */
    private val scriptResetAction = object : AnAction(
        "Reset Script",
        "Restore the initial script template of this method",
        AllIcons.Actions.Rollback
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = restoreScriptTemplate()

        override fun update(e: AnActionEvent) {
            // 与原始模板一致时没有可重置的内容
            e.presentation.isEnabled = scriptText() != DebugResultScript.skeleton(target)
        }
    }

    /** Script 历史动作：列出该脚本的历史版本并与当前脚本对比。 */
    private val scriptHistoryAction = object : AnAction(
        "Code History",
        "Compare the current script with earlier versions",
        AllIcons.Vcs.History
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) {
            showCodeHistory(
                anchor = e.inputEvent?.component ?: scriptPage,
                title = "Script History — ${target.methodName}",
                key = scriptHistoryKey(),
                // Diff 右侧直接包装当前脚本文档：对比窗口里改的就是这段脚本
                currentDocument = { scriptEditorState?.document }
            )
        }
    }

    /** Script 帮助动作：完整说明脚本协议与示例代码。 */
    private val scriptHelpAction = object : AnAction(
        "Code Help",
        "Show how to write and extend the result script",
        AllIcons.Actions.Help
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) {
            DebugCodeHelp.show(
                project,
                e.inputEvent?.component ?: scriptPage,
                "Result Script Help"
            ) { DebugCodeHelp.scriptBody(target) }
        }
    }

    /** Script「编辑区编辑」：在主编辑区打开脚本的虚拟源码文件。 */
    private val scriptOpenInEditorAction = DebugCodeEditActions.openInEditorAction(
        project,
        { scriptEditorState?.codeFile?.virtualFile }
    )

    /** Script「窗口编辑」：弹出较大窗口，复用同款真实文件编辑器编辑当前脚本。 */
    private val scriptWindowEditAction = DebugCodeEditActions.windowEditAction(
        project,
        "Result Script — ${target.methodName}",
        { scriptEditorState?.codeFile }
    )

    /** Script 页右侧的重置/历史/帮助按钮：竖排在编辑器右上角，与 Args 的 Java 模式一致。 */
    private val scriptToolbar = ActionManager.getInstance()
        .createActionToolbar(
            "LuckyHttpClient.DebugResultScript",
            DefaultActionGroup().apply {
                add(scriptOpenInEditorAction)
                add(scriptWindowEditAction)
                add(scriptResetAction)
                add(scriptHistoryAction)
                add(scriptHelpAction)
            },
            false
        )
        .apply { setTargetComponent(scriptPage) }

    /**
     * 首次打开 Script 页面时创建编辑器。
     *
     * 不打开 Script 页的执行不会创建编辑器：此时脚本内容来自项目存储，
     * 没有存储时使用默认恒等骨架，省去每个面板都加载 Java PSI 的开销。
     */
    private fun ensureScriptEditor() {
        if (scriptEditorState != null) {
            return
        }
        val state = createScriptEditor()
        scriptEditorState = state
        scriptPage.add(state.component, BorderLayout.CENTER)
        scriptPage.add(scriptToolbar.component, BorderLayout.EAST)
        scriptPage.revalidate()
        scriptPage.repaint()
        // 恢复自持久化内容的脚本可能已经破坏骨架，打开即提示
        refreshScriptValidation()
    }

    /**
     * 创建 Script 编辑器，并挂上统一的文档监听：
     * 修改即写入项目级存储（切换调试页或重启 IDE 后恢复），同时实时校验骨架。
     */
    private fun createScriptEditor(): ScriptEditorState {
        val initial = scriptStore.scriptOf(scriptKey) ?: DebugResultScript.skeleton(target)
        val state = buildScriptEditor(initial)
        // 初始脚本作为历史基线；之后的编辑合并进新版本，基线始终保留
        codeHistoryStore.record(scriptHistoryKey(), initial, pinned = true)
        // 右键 Local History 菜单据此识别编辑器并反查历史
        DebugCodeHistoryLinks.getInstance(project).link(
            state.document,
            scriptHistoryKey(),
            "Script History — ${target.methodName}"
        )
        state.document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                scriptStore.putScript(scriptKey, state.document.text)
                state.codeFile?.let { registerDebugCodeFile(it, state.document.text) }
                scheduleCodeHistory(scriptHistoryKey(), state.document.text)
                // 骨架提示要等本次文档事件结束再重建 inlay/高亮
                ApplicationManager.getApplication().invokeLater {
                    if (scriptEditorState === state) {
                        refreshScriptValidation(state.document.text)
                    }
                }
            }
        })
        return state
    }

    /**
     * 按可用性创建脚本编辑器：DebugCodeFile + 真实文件编辑器 → 文档文本框 → 纯文本。
     *
     * 创建失败时退回纯文本编辑器，脚本仍可编辑与提交，只是没有补全/语法检查。
     */
    private fun buildScriptEditor(initial: String): ScriptEditorState {
        val codeFile = DebugCodeFile.create(
            project,
            DebugResultScript.CLASS_NAME + ".java",
            initial,
            debugCodeScopeKey
        )
        val document = codeFile?.document
        if (codeFile == null || document == null) {
            codeFile?.release()
            val field = DebugEditorTextField(initial, project, JavaFileType.INSTANCE).apply {
                setOneLineMode(false)
                minimumSize = Dimension(0, 0)
            }
            return ScriptEditorState(
                field,
                { field.text },
                { field.text = it },
                field.document,
                editor = { field.getEditor(false) }
            )
        }
        registerDebugCodeFile(codeFile, initial)
        val writeDocument: (String) -> Unit = { text ->
            WriteCommandAction.runWriteCommandAction(project) { document.setText(text) }
        }
        val host = DebugCodeEditorHost.create(project, codeFile, jsonWrapLines)
        if (host == null) {
            val field = DebugEditorTextField(document, project, JavaFileType.INSTANCE).apply {
                setOneLineMode(false)
                minimumSize = Dimension(0, 0)
            }
            return ScriptEditorState(
                field,
                { field.text },
                writeDocument,
                document,
                codeFile,
                editor = { field.getEditor(false) }
            )
        }
        Disposer.register(alarmDisposable, host)
        return ScriptEditorState(host.component, { document.text }, writeDocument, document, codeFile) {
            host.editor
        }
    }

    /**
     * 执行时读取当前脚本。
     *
     * 编辑器未创建时读取持久化内容；都没有时返回默认骨架（等价于 return result）。
     * 必须在 EDT 调用：编辑器文档只能在 UI 线程读取。
     */
    private fun scriptText(): String {
        val state = scriptEditorState
        return state?.readText()
            ?: scriptStore.scriptOf(scriptKey)
            ?: DebugResultScript.skeleton(target)
    }

    /**
     * 执行时提交的脚本：与默认骨架完全一致时视为没有自定义，不发送脚本。
     *
     * 这样默认调用不受骨架可编译性影响（例如泛型返回类型无法在脚本里表达），
     * 也保持 void 方法显示 void；用户改动过骨架（或持久化过脚本）才真正执行。
     */
    private fun scriptSourceForExecute(): String {
        val text = scriptText()
        if (text.trim() != DebugResultScript.skeleton(target).trim()) {
            return text
        }
        // 默认骨架通常不发送，避免泛型返回类型等无法表达的骨架影响普通调用；
        // 但用户在 Script 编辑器里设置了断点时仍需编译执行脚本类，断点才能命中
        val file = scriptEditorState?.codeFile?.virtualFile ?: return ""
        return if (hasLineBreakpointOn(file)) text else ""
    }

    /** 虚拟文件上是否存在启用的行断点；按 URL 匹配，兼容重开后复用同一虚拟路径。 */
    private fun hasLineBreakpointOn(file: VirtualFile): Boolean {
        val url = file.url
        return XDebuggerManager.getInstance(project).breakpointManager.allBreakpoints.any { breakpoint ->
            breakpoint.isEnabled &&
                breakpoint is XLineBreakpoint<*> &&
                breakpoint.fileUrl == url
        }
    }

    /** 登记 DebugCodeFile 虚拟源码，供断点与栈帧按运行时类名映射回源码文件。 */
    private fun registerDebugCodeFile(codeFile: DebugCodeFile, source: String) {
        DebugCodeSourceRegistry.getInstance(project).register(
            owner = this,
            virtualFile = codeFile.virtualFile,
            psiFile = codeFile.psiFile,
            className = DebugCodeArguments.binaryNameOf(source)
        )
    }

    /**
     * 标记即将执行的调用归属当前面板。
     *
     * 脚本与 Label Java 参数在容器进程内按类名内存编译，不同调试标签可能同时
     * 存在同名的骨架类（LuckyDebugResultScript / LuckyDebugArgN）；位置映射
     * 据此优先命中本次执行面板的虚拟源码文件。
     */
    private fun activateDebugCodeSources(scriptSource: String, labelInputs: List<DebugLabelInput>?) {
        val classNames = ArrayList<String>()
        if (scriptSource.isNotBlank()) {
            DebugCodeArguments.binaryNameOf(scriptSource)?.let(classNames::add)
        }
        labelInputs?.forEach { input ->
            if (input.mode == DebugLabelMode.JAVA) {
                DebugCodeArguments.binaryNameOf(input.text)?.let(classNames::add)
            }
        }
        DebugCodeSourceRegistry.getInstance(project).activate(this, classNames)
    }

    /**
     * Script 页的实时骨架校验：错误画在代码区域，并刷新重置按钮的可用状态。
     *
     * 与默认骨架一致（或为空）的文本视为没有脚本，不提示；骨架被改坏时
     * 编辑期先标红，执行入口会再次拦截，避免把编译错误带进后台。
     */
    private fun refreshScriptValidation(text: String? = null) {
        if (disposed) {
            return
        }
        val source = text ?: scriptEditorState?.readText()
            ?: scriptStore.scriptOf(scriptKey)
            ?: return
        val skeleton = scriptSkeletonIssuesOf(source)
        val cachedType = if (scriptCheckedTypeText == source) scriptCheckedTypeIssue else null
        refreshScriptHints(skeleton + listOfNotNull(cachedType))
        scheduleScriptTypeCheck(source)
        scriptToolbar.updateActionsIfMounted()
    }

    /**
     * 脚本骨架结构问题（纯文本，极快）；默认骨架（未改）或空文本返回空。
     */
    private fun scriptSkeletonIssuesOf(source: String): List<DebugCodeSkeletonValidator.Issue> {
        if (source.isBlank() || source.trim() == DebugResultScript.skeleton(target).trim()) {
            return emptyList()
        }
        return DebugCodeSkeletonValidator.scriptIssues(source)
    }

    /** 类型兼容性检查需要走 PSI/索引；默认骨架必然兼容，直接放行。 */
    private fun needsScriptTypeCheck(source: String): Boolean {
        if (source.isBlank() || source.trim() == DebugResultScript.skeleton(target).trim()) {
            return false
        }
        val returnType = target.returnType?.typeName?.takeIf { it.isNotBlank() && it != "void" }
            ?: return false
        return true
    }

    private fun scheduleScriptTypeCheck(source: String) {
        if (!needsScriptTypeCheck(source)) {
            if (scriptCheckedTypeText != source || scriptCheckedTypeIssue != null ||
                scriptPendingTypeText != null
            ) {
                ++scriptTypeValidationGeneration
                scriptPendingTypeText = null
                scriptCheckedTypeText = source
                scriptCheckedTypeIssue = null
            }
            return
        }
        if (scriptCheckedTypeText == source || scriptPendingTypeText == source) {
            return
        }
        val generation = ++scriptTypeValidationGeneration
        scriptPendingTypeText = source
        if (ApplicationManager.getApplication().isUnitTestMode) {
            val issue = DebugScriptResultTypeCheck.incompatibleIssue(project, source, target.returnType)
            applyScriptTypeResult(generation, source, issue)
            return
        }
        ReadAction.nonBlocking<DebugCodeSkeletonValidator.Issue?> {
            DebugScriptResultTypeCheck.incompatibleIssue(project, source, target.returnType)
        }
            .expireWhen { disposed }
            .finishOnUiThread(ModalityState.nonModal()) { issue ->
                if (!disposed) {
                    applyScriptTypeResult(generation, source, issue)
                }
            }
            .submit(AppExecutorUtil.getAppExecutorService())
            .onError {
                if (generation == scriptTypeValidationGeneration && scriptPendingTypeText == source) {
                    scriptPendingTypeText = null
                }
            }
    }

    private fun applyScriptTypeResult(
        generation: Int,
        source: String,
        issue: DebugCodeSkeletonValidator.Issue?
    ) {
        if (generation != scriptTypeValidationGeneration || scriptPendingTypeText != source) {
            return
        }
        scriptPendingTypeText = null
        scriptCheckedTypeText = source
        scriptCheckedTypeIssue = issue
        if (disposed) {
            return
        }
        val current = scriptEditorState?.readText() ?: scriptStore.scriptOf(scriptKey).orEmpty()
        if (current != source) {
            return
        }
        refreshScriptHints(scriptSkeletonIssuesOf(source) + listOfNotNull(issue))
        scriptToolbar.updateActionsIfMounted()
    }

    /**
     * 脚本源码的骨架结构 + 入口参数类型兼容性问题；默认骨架（未改）返回空。
     * 内嵌编辑器与外部镜像编辑器共用这一入口，保证两处提示一致。
     */
    private fun scriptIssuesOf(source: String): List<DebugCodeSkeletonValidator.Issue> {
        val skeleton = scriptSkeletonIssuesOf(source)
        if (skeleton.isEmpty() && (source.isBlank() ||
                source.trim() == DebugResultScript.skeleton(target).trim())
        ) {
            return emptyList()
        }
        scheduleScriptTypeCheck(source)
        val typeIssue = if (scriptCheckedTypeText == source) scriptCheckedTypeIssue else null
        return skeleton + listOfNotNull(typeIssue)
    }

    /** 当前脚本的问题集合；供外部编辑器创建时立即拉齐提示。 */
    private fun currentScriptIssues(): List<DebugCodeSkeletonValidator.Issue> {
        val source = scriptEditorState?.readText()
            ?: scriptStore.scriptOf(scriptKey)
            ?: return emptyList()
        return scriptIssuesOf(source)
    }

    /** 骨架错误直接标在编辑器内；编辑器未创建时只清理旧提示，外部镜像仍随最新问题刷新。 */
    private fun refreshScriptHints(issues: List<DebugCodeSkeletonValidator.Issue>) {
        val editor = scriptEditorState?.editor()
        if (editor == null || editor.isDisposed) {
            scriptSkeletonHints?.clear()
            scriptSkeletonHints = null
        } else {
            val hints = scriptSkeletonHints?.takeIf { it.editor === editor }
                ?: SkeletonErrorHints(editor) { repairScriptSkeleton() }.also { scriptSkeletonHints = it }
            hints.refresh(issues)
        }
        scriptEditorState?.document?.let { refreshMirroredHints(it, issues) }
    }

    /** 右侧重置按钮：丢弃所有修改，强制把脚本恢复为方法对应的原始模板。 */
    private fun restoreScriptTemplate() {
        val state = scriptEditorState ?: return
        val template = DebugResultScript.skeleton(target)
        if (state.readText() == template) {
            return
        }
        // 重置前的编辑先落库；模板版本作为独立快照保留，不参与后续编辑的合并
        flushCodeHistory()
        codeHistoryStore.record(scriptHistoryKey(), template, pinned = true)
        pendingCodeHistory.remove(scriptHistoryKey())
        state.writeText(template)
        refreshScriptValidation(template)
    }

    /** 行尾提示的 Restore 链接：只修脚本骨架结构，方法体、import 区与其它成员保留。 */
    private fun repairScriptSkeleton() {
        val state = scriptEditorState ?: return
        val template = DebugResultScript.skeleton(target)
        val restored = DebugCodeSkeletonBody.merge(template, state.readText())
        if (state.readText() == restored) {
            return
        }
        // 重置前的编辑先落库；骨架版本作为独立快照保留，不参与后续编辑的合并
        flushCodeHistory()
        codeHistoryStore.record(scriptHistoryKey(), restored, pinned = true)
        pendingCodeHistory.remove(scriptHistoryKey())
        state.writeText(restored)
        refreshScriptValidation(restored)
    }

    /**
     * 为一个外部编辑器（窗口编辑弹框 / 主编辑区）挂上骨架提示镜像。
     *
     * 外部编辑器与内嵌编辑器共享同一份文档，但波浪线是 editor 级的；这里
     * 延迟到当前事件末尾再判断：此时内嵌编辑器已登记，可据此区分外部 editor，
     * 避免给内嵌编辑器重复画一份。仅处理属于脚本/参数 Java 文档的编辑器。
     */
    private fun attachMirroredHints(editor: Editor) {
        if (disposed) {
            return
        }
        ApplicationManager.getApplication().invokeLater({
            if (disposed || editor.isDisposed || mirroredSkeletonHints.containsKey(editor)) {
                return@invokeLater
            }
            val document = editor.document
            val state = scriptEditorState
            if (state != null && document === state.document && editor !== state.editor()) {
                registerMirror(editor, document, { currentScriptIssues() }, { repairScriptSkeleton() })
                return@invokeLater
            }
            for (page in labelPages.values) {
                val javaDoc = page.mirrorJavaDocument() ?: continue
                if (document === javaDoc && editor !== page.mirrorJavaEditor()) {
                    registerMirror(editor, javaDoc, { page.computeJavaIssues() }, { page.mirrorRepair() })
                    break
                }
            }
        }, ModalityState.nonModal())
    }

    /** 建立一份镜像提示并立即按当前问题渲染一次。 */
    private fun registerMirror(
        editor: Editor,
        document: Document,
        issues: () -> List<DebugCodeSkeletonValidator.Issue>,
        restore: () -> Unit
    ) {
        val hints = SkeletonErrorHints(editor, restore)
        hints.refresh(issues())
        mirroredSkeletonHints[editor] = MirroredSkeletonHints(document, hints, issues)
    }

    /** 把最新问题同步到共享该文档的所有外部镜像编辑器。 */
    private fun refreshMirroredHints(
        document: Document,
        issues: List<DebugCodeSkeletonValidator.Issue>
    ) {
        if (mirroredSkeletonHints.isEmpty()) {
            return
        }
        for (entry in mirroredSkeletonHints.values) {
            if (entry.document === document) {
                entry.hints.refresh(issues)
            }
        }
    }

    /**
     * Script 编辑器的组件、文档与读写入口；[codeFile] 在面板销毁时释放。
     *
     * [writeText] 供历史回填与重置使用：编辑器的文本修改必须经过写命令；
     * [editor] 供骨架提示定位真实编辑器，纯文本回退时可能为空。
     */
    private class ScriptEditorState(
        val component: JComponent,
        val readText: () -> String,
        val writeText: (String) -> Unit,
        val document: Document,
        val codeFile: DebugCodeFile? = null,
        val editor: () -> Editor? = { null }
    )

    /** Logs 渲染直接复用平台控制台，字体、颜色与缩进和 Run 控制台一致。 */
    private val logView = ConsoleLogView(project)

    /** 复制/清空是否可用；日志非空时由 [updateLogActions] 打开。 */
    private var logActionsEnabled = false

    /** Logs 单行/多行切换；选中表示自动换行，默认单行横向滚动。 */
    private val wrapLogsAction = object : ToggleAction(
        "Wrap Lines",
        "Wrap long log lines; disabled keeps one line per entry and scrolls horizontally",
        AllIcons.Actions.ToggleSoftWrap
    ) {
        // 选中态读取 Swing 组件状态，更新必须在 EDT 执行
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = logView.wrapLines

        override fun setSelected(e: AnActionEvent, state: Boolean) {
            setLogWrap(state)
        }
    }

    /** 自动跟随最新日志；用户向上滚动查看历史时会暂停，回到底部后恢复。 */
    private var autoScroll = true

    private val autoScrollAction = object : ToggleAction(
        "Auto Scroll",
        "Follow the newest log line; scrolling up pauses following until you return to the bottom",
        AllIcons.RunConfigurations.Scroll_down
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = autoScroll

        override fun setSelected(e: AnActionEvent, state: Boolean) {
            setAutoScroll(state)
        }
    }

    private val copyLogsAction = object : AnAction(
        "Copy Logs",
        "Copy the displayed log lines without ANSI color escapes",
        AllIcons.Actions.Copy
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = copyLogs()

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = logActionsEnabled
            e.presentation.isVisible = logActionsEnabled
        }
    }

    private val clearLogsAction = object : AnAction(
        "Clear Logs",
        "Clear the log view only; the container log buffer is kept",
        AllIcons.Actions.GC
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(e: AnActionEvent) = clearLogs()

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = logActionsEnabled
            e.presentation.isVisible = logActionsEnabled
        }
    }

    /** Logs 区右侧的图标条：平台工具栏渲染为紧凑图标，无按钮边框。 */
    private val logToolbar = ActionManager.getInstance()
        .createActionToolbar(
            "LuckyHttpClient.DebugLogs",
            DefaultActionGroup().apply {
                add(wrapLogsAction)
                add(autoScrollAction)
                add(copyLogsAction)
                add(clearLogsAction)
            },
            false
        )
        .apply { setTargetComponent(logView.component) }

    /** 日志区：中部是平台控制台，右侧留给操作图标列。 */
    private val logsPanel = JPanel(BorderLayout()).apply {
        add(logView.component, BorderLayout.CENTER)
        add(logToolbar.component, BorderLayout.EAST)
    }

    /**
     * Result / Script / Logs 入口：左侧竖排标签点击后在 Args 行的参数标签列表
     * 末尾追加（或切到）同名标签页，下方内容区切换到对应页面。
     */
    private val tabs = DebugResultTabs(editorFont()) { onResultTabStateChanged() }.apply {
        // 拖分割条改比例不经 onStateChanged，单独接布局变化回调触发去抖落盘
        onPaneRatioChanged = { onLayoutChanged?.invoke() }
        addPage("Result", resultPage, "Show the invocation result", ResultTabIcon)
        addPage("Script", scriptPage, "Edit the result script", ScriptTabIcon)
        addPage("Logs", logsPanel, "View container logs", LogsTabIcon)
    }

    /** 参数区标题：与 Result/Logs 标签页一致的 Args 胶囊，点击切回参数编辑。 */
    private val argsTab = ArgsTab("Args", editorFont()) { onArgsTabClicked() }

    /** 参数编辑模式下拉项：Form 逐字段表单，Json 整段编辑，Label 每个参数一页。 */
    private val argumentModeOptions = listOf(
        ArgumentModeOption("Form", FORM_MODE_COLOR, FormModeIcon, ArgumentMode.FORM),
        ArgumentModeOption("Json", JSON_MODE_COLOR, FileTypeManager.getInstance()
            .getFileTypeByExtension("json").icon ?: AllIcons.FileTypes.Text, ArgumentMode.JSON),
        ArgumentModeOption("Label", LABEL_MODE_COLOR, LabelModeIcon, ArgumentMode.LABEL)
    )

    /** 程序化同步选中项时不回调模式切换，避免与下拉事件互相触发。 */
    private var updatingArgumentMode = false

    /** 参数模式图标是否处于鼠标悬停态：悬停时绘制与图标标签一致的底色。 */
    private var argumentModeHovered = false

    /**
     * 参数编辑模式下拉：位于左侧竖排入口条顶部、Result 图标上方，与图标之间
     * 由横线分隔；样式与 Result 的数据类型下拉一致（无胶囊底色、无焦点框），
     * 箭头已隐藏，折叠态只显示当前模式图标（不展示文案），点击图标弹出带文字的选项；
     * 图标、文字与颜色由 [ArgumentModeRenderer] 统一提供。
     */
    private val argumentModeCombo = object : ArrowlessComboBox<ArgumentModeOption>(argumentModeOptions.toTypedArray()) {
        /**
         * 折叠态自绘当前模式图标：平台 ComboBox 折叠绘制会按左内边距偏移，
         * 图标无法与下方 Result / Script / Logs 图标列对齐，这里直接居中绘制。
         */
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                // 悬停底色与左侧 Result / Script / Logs 图标标签一致
                if (argumentModeHovered) {
                    val arc = JBUI.scale(SelectedTabStyle.arc).toFloat()
                    val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
                    g2.color = SelectedTabStyle.hoverBackground
                    g2.fill(shape)
                }
                val option = argumentModeOptions.firstOrNull { it.mode == argumentMode } ?: return
                val modeIcon = option.icon ?: return
                modeIcon.paintIcon(
                    this,
                    g2,
                    (width - modeIcon.iconWidth) / 2,
                    (height - modeIcon.iconHeight) / 2
                )
            } finally {
                g2.dispose()
            }
        }
    }.apply {
        isFocusable = false
        isOpaque = false
        accessibleContext.accessibleName = "Argument format"
        // 与面板同底色：部分 LAF 会强制绘制 ComboBox 背景
        background = UIUtil.getPanelBackground()
        font = editorFont()
        border = JBUI.Borders.empty(2, 0, 0, 0)
        renderer = ArgumentModeRenderer()
        toolTipText = argumentModeHint(argumentMode)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                updateArgumentModeHovered(true)
            }

            override fun mouseExited(e: MouseEvent) {
                updateArgumentModeHovered(false)
            }
        })
        addItemListener { event ->
            if (event.stateChange != ItemEvent.SELECTED || updatingArgumentMode) {
                return@addItemListener
            }
            val option = event.item as? ArgumentModeOption ?: return@addItemListener
            if (argumentMode == option.mode) {
                return@addItemListener
            }
            // 先把旧模式里已输入的内容读出来，切换后再写回新模式
            val carried = captureArgumentValues()
            argumentMode = option.mode
            switchArgumentMode(carried)
        }
    }

    /** 模式下拉容器：在 Result 图标上方居中展示当前模式图标，不参与撑宽入口条。 */
    private val argumentModeArea = object : JPanel(BorderLayout()) {
        init {
            isOpaque = false
            add(argumentModeCombo, BorderLayout.CENTER)
            alignmentX = Component.LEFT_ALIGNMENT
        }

        // 下拉默认按最长选项文字算宽度，会把入口条撑宽；折叠态只放图标，宽度交给图标标签决定
        override fun getPreferredSize(): Dimension = Dimension(0, super.getPreferredSize().height)

        override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    init {
        // 参数模式下拉放到左侧竖排入口条顶部，与 Result/Script/Logs 图标之间用横线分隔
        tabs.setLeadingControl(argumentModeArea)
        // 结果区顶栏下移与左侧分隔线对齐；等布局完成后再取一次前置控件实际高度
        SwingUtilities.invokeLater { if (!disposed) syncResultHeaderTopGap() }
        // metaPanel 布局完成（首次可见/尺寸稳定）后重新对齐，此时才能读到真实高度
        resultView.onHeaderAlignRequested = { syncResultHeaderTopGap() }
        // Args 行里的 Args 胶囊与结果标签页接入拖动排序；参数标签在重建时逐个接入
        argsTab.dragHandler = headerTabReorder
        tabs.headerTabs.forEach { (it as? ParameterTab)?.dragHandler = headerTabReorder }
    }

    /**
     * Args 行左侧标签栏：Form/Json 显示 Args 胶囊，Label 显示参数标签，
     * 已打开的 Result / Script / Logs 标签页统一接在参数标签之后。
     */
    private val headerLeading = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(labelTabScroll, BorderLayout.CENTER)
    }

    /** 参数区标题行：Args/参数标签与已打开的结果标签页排在同一水平线上。 */
    private val argsHeader = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.empty(4, 6, 2, 0)
        add(headerLeading, BorderLayout.CENTER)
    }

    /** 头部两行容器：左缩进由导航栏按 Method 标签页对齐，见 [alignContentLeftTo]。 */
    private var headerPanel: JPanel? = null

    /** 最近一次应用的内容区左缩进（设备像素）；-1 表示尚未对齐。 */
    private var appliedLeftInset = -1

    /** 内容区卡片：Args 参数编辑与结果标签页共用 Args 行下方区域。 */
    private val bodyCards = JPanel(CardLayout())

    /** Args 参数卡片宿主；Args 独立窗格出现时参数卡片会临时迁到上方窗格。 */
    private val argumentsCardHost = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(argumentCards, BorderLayout.CENTER)
    }

    /** 结果页面卡片宿主；Args 独立窗格出现时结果内容会临时迁到下方窗格。 */
    private val resultPagesHost = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(tabs.content, BorderLayout.CENTER)
    }

    /** Args 独立窗格卡片：上方 Args 窗格与下方结果窗格的分割容器宿主。 */
    private val argsPaneHost = JPanel(BorderLayout()).apply {
        isOpaque = false
    }

    private var argsPaneSplitter: DividerGripSplitter? = null

    /** 当前是否显示 Args 独立窗格布局（单结果窗格组时保留上下分屏）。 */
    private var argsPaneSplitActive = false

    /** 是否已进入统一分屏分组模式：Args 页面与结果页同处一棵 IDEA 风格分组树。 */
    private var unifiedMode = false

    /** 统一分屏模式下 Args 编辑页（Form/Json）使用的便签头。 */
    private var argsEditorHeader: ParameterTab? = null

    /** 主体内容行：左侧竖排图标栏，右侧表单/JSON 编辑器或当前结果标签页。 */
    private val contentRow = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(tabs.tabStrip, BorderLayout.WEST)
        add(bodyCards, BorderLayout.CENTER)
    }

    /** 参数区：顶部 Args 标题行横跨整行，下方是竖排图标栏与内容区。 */
    private val argumentsPanel = JPanel(BorderLayout()).apply {
        add(argsHeader, BorderLayout.NORTH)
        add(contentRow, BorderLayout.CENTER)
        // CardLayout 会把 JSON 编辑器的 120px 最小高度传导成参数面板的最小高度，
        // 不放开的话窗口变矮时参数面板无法收缩
        minimumSize = Dimension(0, 0)
    }

    private val rootPanel = object : JPanel(BorderLayout()) {
        var dragGhost: TabDragGhost? = null
            private set

        /** 安装/移除悬浮拖动影子；替换时释放旧的动画定时器。 */
        fun installDragGhost(ghost: TabDragGhost?) {
            if (dragGhost === ghost) return
            dragGhost?.dispose()
            dragGhost = ghost
            repaint()
        }

        override fun paintChildren(g: Graphics) {
            super.paintChildren(g)
            // 先画分屏落点预览，再画悬浮影子：影子始终位于最上层
            splitPreviewAnimator.paint(g)
            dragGhost?.paint(g)
        }
    }

    /** 结果页分屏落点预览动画：平滑切换高亮半屏并处理淡入淡出。 */
    private val splitPreviewAnimator: SplitDropPreviewAnimator = SplitDropPreviewAnimator(
        repaintArea = { area ->
            rootPanel.repaint(area.x, area.y, area.width, area.height)
        }
    )

    /** 把拖动中的便签快照渲染为跟随指针的悬浮影子（覆盖整块面板）。 */
    private val dragGhostHost = object : TabDragGhostHost {
        private var grabOffset = Point()

        override fun startDragGhost(tab: JComponent, pointerInBar: Point, grabOffsetInTab: Point) {
            if (tab.width <= 0 || tab.height <= 0) return
            grabOffset = Point(grabOffsetInTab)
            val pointer = SwingUtilities.convertPoint(labelTabBar, pointerInBar, rootPanel)
            val initial = Point(pointer.x - grabOffset.x, pointer.y - grabOffset.y)
            val ghost = TabDragGhost(tab, initial) { area ->
                rootPanel.repaint(area.x, area.y, area.width, area.height)
            }
            rootPanel.installDragGhost(ghost)
            ghost.start()
        }

        override fun moveDragGhost(pointerInBar: Point) {
            val ghost = rootPanel.dragGhost ?: return
            val pointer = SwingUtilities.convertPoint(labelTabBar, pointerInBar, rootPanel)
            ghost.moveTo(pointer.x - grabOffset.x, pointer.y - grabOffset.y)
        }

        override fun endDragGhost() {
            rootPanel.installDragGhost(null)
        }
    }

    /**
     * 分屏窗格便签拖动落点：落入某个窗格的便签组（组成可切换的便签组），
     * 或落到某个窗格内容区边缘（按方向重新分屏）。
     */
    private sealed class ResultPaneDropTarget {
        class Header(
            val targetPage: Int,
            val groupPages: List<Int>,
            val insertIndex: Int,
            val sameGroup: Boolean
        ) : ResultPaneDropTarget()

        class Split(
            val pageIndex: Int,
            val side: ResultSplitSide,
            val previewBoundsInRoot: Rectangle
        ) : ResultPaneDropTarget()

        /** 单窗格便签组里的标签拖回顶部 Args 组，拆出新的顶部结果窗格。 */
        object NewTopPane : ResultPaneDropTarget()
    }

    /**
     * 分屏窗格顶部便签的拖动处理器：按住窗格便签拖动时显示与 Args 行相同的悬浮影子；
     * 拖到另一个窗格的便签栏时，目标便签栏会平滑腾出插入槽位并显示落点预览，
     * 释放后把便签并入该窗格形成可切换的便签组（同组则重排）；拖到窗格边缘时
     * 仍按分屏预览重新拆分目标窗格；与原窗格重叠或未命中有效落点时取消。
     */
    private val paneTabDragHandler = object : TabDragHandler {
        private var pressed: JComponent? = null
        private var pressPointInRoot = Point()
        private var grabOffset = Point()
        private var dragged: JComponent? = null
        private var cursorTab: JComponent? = null
        private var savedCursor: Cursor? = null

        override fun onTabPressed(tab: JComponent, e: MouseEvent) {
            cancelDrag()
            pressed = tab
            pressPointInRoot = SwingUtilities.convertPoint(tab, e.point, rootPanel)
            grabOffset = Point(e.x, e.y)
        }

        override fun onTabDragged(tab: JComponent, e: MouseEvent) {
            if (pressed !== tab) return
            val pointer = SwingUtilities.convertPoint(tab, e.point, rootPanel)
            if (dragged == null) {
                val threshold = JBUI.scale(4)
                if (abs(pointer.x - pressPointInRoot.x) < threshold &&
                    abs(pointer.y - pressPointInRoot.y) < threshold
                ) {
                    return
                }
                dragged = tab
                startPaneDragGhost(tab, pointer, grabOffset)
                (tab as? HeaderTabDragTarget)?.setDraggingVisual(true)
                cursorTab = tab
                savedCursor = tab.cursor
                tab.cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
            }
            movePaneDragGhost(pointer, grabOffset)
            updatePaneDropPreview(tab, pointer)
        }

        override fun onTabReleased(tab: JComponent, e: MouseEvent): Boolean {
            val wasPressed = pressed === tab
            if (!wasPressed) return false
            val moved = dragged
            val pointer = SwingUtilities.convertPoint(tab, e.point, rootPanel)
            if (moved === tab) {
                dropPaneTab(tab, pointer)
            }
            cancelDrag()
            return moved === tab
        }

        private fun cancelDrag() {
            if (dragged != null) {
                rootPanel.installDragGhost(null)
                tabs.clearPaneHeaderDropPlaceholder()
                splitPreviewAnimator.clearImmediately()
            }
            (dragged ?: pressed)?.let { (it as? HeaderTabDragTarget)?.setDraggingVisual(false) }
            cursorTab?.let { tab -> savedCursor?.let { tab.cursor = it } }
            cursorTab = null
            savedCursor = null
            dragged = null
            pressed = null
        }
    }

    private fun startPaneDragGhost(tab: JComponent, pointerInRoot: Point, grabOffset: Point) {
        if (tab.width <= 0 || tab.height <= 0) return
        val initial = Point(pointerInRoot.x - grabOffset.x, pointerInRoot.y - grabOffset.y)
        val ghost = TabDragGhost(tab, initial) { area ->
            rootPanel.repaint(area.x, area.y, area.width, area.height)
        }
        rootPanel.installDragGhost(ghost)
        ghost.start()
    }

    private fun movePaneDragGhost(pointerInRoot: Point, grabOffset: Point) {
        rootPanel.dragGhost?.moveTo(pointerInRoot.x - grabOffset.x, pointerInRoot.y - grabOffset.y)
    }

    private fun updatePaneDropPreview(tab: JComponent, pointerInRoot: Point) {
        val sourcePage = tabs.paneHeaderPageIndex(tab) ?: return
        val target = paneDropTargetAt(sourcePage, pointerInRoot)
        when (target) {
            null -> {
                tabs.clearPaneHeaderDropPlaceholder()
                splitPreviewAnimator.hide()
            }
            is ResultPaneDropTarget.Header -> showPaneHeaderDropPreview(sourcePage, target)
            is ResultPaneDropTarget.Split -> {
                tabs.clearPaneHeaderDropPlaceholder()
                splitPreviewAnimator.show(target.side, target.previewBoundsInRoot)
            }
            is ResultPaneDropTarget.NewTopPane -> {
                tabs.clearPaneHeaderDropPlaceholder()
                val rowBounds = argsRowBoundsInRoot()
                if (rowBounds != null) {
                    splitPreviewAnimator.show(rowBounds)
                } else {
                    splitPreviewAnimator.hide()
                }
            }
        }
    }

    private fun dropPaneTab(tab: JComponent, pointerInRoot: Point): Boolean {
        val sourcePage = tabs.paneHeaderPageIndex(tab) ?: return false
        val target = paneDropTargetAt(sourcePage, pointerInRoot) ?: return false
        tabs.clearPaneHeaderDropPlaceholder()
        return when (target) {
            is ResultPaneDropTarget.Header -> {
                val joined = tabs.joinPaneTab(sourcePage, target.targetPage, target.insertIndex)
                if (joined && !tabs.hasPaneLayout()) {
                    // 合组后收拢回 Args 行单页模式时，行内标签顺序沿用合并时的插入位置。
                    val mergedOrder = target.groupPages.toMutableList().apply {
                        add(target.insertIndex.coerceIn(0, size), sourcePage)
                    }
                    reorderResultHeaderTabs(mergedOrder)
                }
                joined
            }
            is ResultPaneDropTarget.Split -> tabs.splitPaneAt(sourcePage, target.pageIndex, target.side)
            is ResultPaneDropTarget.NewTopPane -> tabs.splitPaneToTop(sourcePage)
        }
    }

    /** 按指定顺序重排 Args 行中的结果标签键，其他非结果标签槽位保持不变。 */
    private fun reorderResultHeaderTabs(orderedPages: List<Int>) {
        if (orderedPages.isEmpty()) return
        val resultKeys = headerTabOrder.filterIsInstance<HeaderTabKey.ResultPage>()
        if (resultKeys.isEmpty()) return
        val replacements = orderedPages.map { HeaderTabKey.ResultPage(it) }
        val remaining = resultKeys.filter { it.index !in orderedPages }
        val merged = ArrayList<HeaderTabKey.ResultPage>(resultKeys.size)
        var replaceCursor = 0
        var remainCursor = 0
        for (key in resultKeys) {
            if (key.index in orderedPages && replaceCursor < replacements.size) {
                merged += replacements[replaceCursor++]
            } else if (key.index !in orderedPages && remainCursor < remaining.size) {
                merged += remaining[remainCursor++]
            }
        }
        while (replaceCursor < replacements.size) merged += replacements[replaceCursor++]
        while (remainCursor < remaining.size) merged += remaining[remainCursor++]
        var mergedCursor = 0
        for (i in headerTabOrder.indices) {
            if (headerTabOrder[i] is HeaderTabKey.ResultPage && mergedCursor < merged.size) {
                headerTabOrder[i] = merged[mergedCursor++]
            }
        }
        applyHeaderTabOrder()
    }

    /** Args 行在根面板中的边界；Args 行始终固定可见。 */
    private fun argsRowBoundsInRoot(): Rectangle? {
        if (!argsHeader.isVisible || argsHeader.width <= 0 || argsHeader.height <= 0) return null
        return SwingUtilities.convertRectangle(
            argsHeader,
            Rectangle(0, 0, argsHeader.width, argsHeader.height),
            rootPanel
        )
    }

    /**
     * 指针落在固定的 Args 行上时的“拖回原组”落点：
     * - 单窗格组（Args 独立窗格在下、结果组在下方）：拖到 Args 行拆出顶部结果窗格；
     * - 多窗格分屏：拖到 Args 行并入首个窗格组。
     */
    private fun argsGroupDropTargetAt(sourcePage: Int, pointerInRoot: Point): ResultPaneDropTarget? {
        if (!tabs.hasPaneLayout()) return null
        val rowBounds = argsRowBoundsInRoot() ?: return null
        if (!rowBounds.contains(pointerInRoot)) return null
        if (!tabs.isSplitActive()) {
            if (!tabs.isArgsStandalone()) return null
            val group = tabs.paneGroups().singleOrNull() ?: return null
            if (sourcePage !in group.pages) return null
            return ResultPaneDropTarget.NewTopPane
        }
        val firstGroup = tabs.paneGroups().firstOrNull() ?: return null
        if (sourcePage in firstGroup.pages) return null
        val targetPage = if (firstGroup.activePage != sourcePage) {
            firstGroup.activePage
        } else {
            firstGroup.pages.firstOrNull() ?: return null
        }
        return ResultPaneDropTarget.Header(
            targetPage = targetPage,
            groupPages = firstGroup.pages,
            insertIndex = firstGroup.pages.size,
            sameGroup = false
        )
    }

    /** 根据指针在内容区中的位置计算窗格拖放落点；指针压在原窗格或非落点区域时为 null。 */
    private fun paneDropTargetAt(sourcePage: Int, pointerInRoot: Point): ResultPaneDropTarget? {
        if (!tabs.hasSelection) return null
        val content = tabs.content
        if (!content.isVisible || content.width <= 0 || content.height <= 0) return null
        if (!tabs.hasPaneLayout()) return null
        val contentPoint = SwingUtilities.convertPoint(rootPanel, pointerInRoot, content)
        // 首个窗格便签可能托管在 Args 行（上下分屏），也可能在内容区窗格顶部（左右分屏），先判定便签栏落点
        paneHeaderDropTargetAt(sourcePage, contentPoint)?.let { return it }
        // 拖回固定的 Args 行/原组：左右分屏时 Args 行隐藏，该落点自动失效
        argsGroupDropTargetAt(sourcePage, pointerInRoot)?.let { return it }
        if (!content.contains(contentPoint)) return null
        for (group in tabs.paneGroups()) {
            val body = tabs.paneBodyBounds(group.activePage) ?: continue
            if (!body.contains(contentPoint)) continue
            // 同一窗格拖动时用同组其他便签代表目标窗格，单便签窗格拖到自身边缘不产生落点
            val targetPage = if (group.activePage != sourcePage) {
                group.activePage
            } else {
                group.pages.firstOrNull { it != sourcePage } ?: continue
            }
            val local = Point(contentPoint.x - body.x, contentPoint.y - body.y)
            val side = ResultSplitGeometry.sideAt(local, body.size) ?: return null
            val preview = ResultSplitGeometry.previewBounds(side, body)
            val inRoot = SwingUtilities.convertRectangle(content, preview, rootPanel)
            return ResultPaneDropTarget.Split(targetPage, side, inRoot)
        }
        return null
    }

    /** 指针落在某个窗格顶部便签栏上时，计算目标便签组与插入位置；未命中时为 null。 */
    private fun paneHeaderDropTargetAt(sourcePage: Int, contentPoint: Point): ResultPaneDropTarget.Header? {
        for (group in tabs.paneGroups()) {
            val barBounds = tabs.paneHeaderBarBounds(group.activePage) ?: continue
            if (!barBounds.contains(contentPoint)) continue
            val sameGroup = sourcePage in group.pages
            if (sameGroup && group.pages.size <= 1) return null
            val insertionTabs = if (sameGroup) group.pages.filter { it != sourcePage } else group.pages
            var insertIndex = insertionTabs.size
            for ((i, page) in insertionTabs.withIndex()) {
                val bounds = tabs.paneHeaderBounds(page) ?: continue
                if (contentPoint.x < bounds.x + bounds.width / 2) {
                    insertIndex = i
                    break
                }
            }
            val targetPage = if (group.activePage != sourcePage) {
                group.activePage
            } else {
                group.pages.firstOrNull { it != sourcePage } ?: group.activePage
            }
            return ResultPaneDropTarget.Header(targetPage, group.pages, insertIndex, sameGroup)
        }
        return null
    }

    /** 显示拖入窗格便签栏的落点预览：目标窗格腾出插入槽位并高亮该槽位，同组重排显示插入线。 */
    private fun showPaneHeaderDropPreview(
        sourcePage: Int,
        target: ResultPaneDropTarget.Header,
        fallbackWidth: Int = 0,
        fallbackHeight: Int = 0
    ) {
        val content = tabs.content
        if (target.sameGroup) {
            // 同一便签组内重排不额外插入占位条，只在目标缝隙绘制插入指示线
            tabs.clearPaneHeaderDropPlaceholder()
            val indicator = paneHeaderReorderIndicatorBounds(sourcePage, target)
            if (indicator != null) splitPreviewAnimator.show(indicator) else splitPreviewAnimator.hide()
            return
        }
        val sourceBounds = tabs.paneHeaderBounds(sourcePage)
        val width = sourceBounds?.width ?: fallbackWidth.takeIf { it > 0 } ?: JBUI.scale(96)
        val height = sourceBounds?.height ?: fallbackHeight.takeIf { it > 0 } ?: JBUI.scale(24)
        val slot = tabs.showPaneHeaderDropPlaceholder(
            target.targetPage,
            sourcePage,
            target.insertIndex,
            width,
            height
        )
        if (slot != null) {
            splitPreviewAnimator.show(SwingUtilities.convertRectangle(content, slot, rootPanel))
            return
        }
        val fallback = tabs.paneHeaderBounds(target.targetPage)
        if (fallback != null) {
            splitPreviewAnimator.show(SwingUtilities.convertRectangle(content, fallback, rootPanel))
        } else {
            splitPreviewAnimator.hide()
        }
    }

    /** 同一窗格便签组内重排时的插入指示线区域（根面板坐标）。 */
    private fun paneHeaderReorderIndicatorBounds(
        sourcePage: Int,
        target: ResultPaneDropTarget.Header
    ): Rectangle? {
        val content = tabs.content
        val others = target.groupPages.filter { it != sourcePage }
        if (others.isEmpty()) return null
        val sourceBounds = tabs.paneHeaderBounds(sourcePage) ?: return null
        val insert = target.insertIndex.coerceIn(0, others.size)
        val referencePage = others.getOrNull(insert) ?: others.last()
        val referenceBounds = tabs.paneHeaderBounds(referencePage) ?: return null
        val gap = JBUI.scale(6)
        val lineWidth = JBUI.scale(2)
        val x = if (insert < others.size) {
            referenceBounds.x - gap / 2
        } else {
            referenceBounds.x + referenceBounds.width + gap / 2
        }
        val inset = JBUI.scale(2)
        val height = (sourceBounds.height - inset * 2).coerceAtLeast(1)
        val indicator = Rectangle(x - lineWidth / 2, sourceBounds.y + inset, lineWidth, height)
        return SwingUtilities.convertRectangle(content, indicator, rootPanel)
    }

    /**
     * 处理结果标签拖到内容区的分屏投放。
     *
     * 只有已打开的结果标签页参与：指针进入内容区后就接管本次拖动，避免在内容区
     * 释放时仍按横坐标触发标签换位；[commit] 为 true 时在落点有效的情况下创建
     * 分屏，否则只刷新半透明落点预览。返回 true 表示本次拖动由内容区接管。
     */
    private fun handleResultSplitDrag(
        tab: JComponent,
        pointInBar: Point,
        commit: Boolean
    ): Boolean {
        // 传统单页 Args 行里的任意标签（Args/参数/结果）都可拖出首次分屏
        val sourceId = legacyPageIdOf(tab)
        if (sourceId == null) {
            if (!commit) splitPreviewAnimator.hide()
            return false
        }
        val legacyEntries = legacyVisiblePages()
        if (legacyEntries.size <= 1 || legacyEntries.none { it.second == sourceId }) {
            if (!commit) splitPreviewAnimator.hide()
            return false
        }
        val dropArea = bodyCards
        if (dropArea.width <= 0 || dropArea.height <= 0) {
            if (!commit) splitPreviewAnimator.hide()
            return false
        }
        val pointInRow = SwingUtilities.convertPoint(labelTabBar, pointInBar, contentRow)
        if (!contentRow.contains(pointInRow)) {
            if (!commit) splitPreviewAnimator.hide()
            return false
        }
        val pointInDropArea = SwingUtilities.convertPoint(labelTabBar, pointInBar, dropArea)
        // 左侧竖排图标栏属于分隔区，拖到图标栏左侧边缘时按内容区左边缘处理
        val contentPoint = Point(
            pointInDropArea.x.coerceIn(0, dropArea.width - 1),
            pointInDropArea.y.coerceIn(0, dropArea.height - 1)
        )
        val side = ResultSplitGeometry.sideAt(contentPoint, dropArea.size)
        if (commit) {
            if (side != null) {
                enterUnifiedSplit(sourceId, side, legacyEntries)
            }
            splitPreviewAnimator.clearImmediately()
        } else if (side != null) {
            val contentBounds = SwingUtilities.convertRectangle(
                dropArea,
                Rectangle(0, 0, dropArea.width, dropArea.height),
                rootPanel
            )
            splitPreviewAnimator.show(side, ResultSplitGeometry.previewBounds(side, contentBounds))
        } else {
            splitPreviewAnimator.hide()
        }
        return true
    }

    private val inputFields = LinkedHashMap<String, ValueInput>()

    /** 表单字段的错误展示：输入控件 + 下方红字说明。 */
    private val formErrorUis = LinkedHashMap<String, FormErrorUi>()

    /** 每个 JSON 编辑器上的校验 inlay；编辑器销毁时随之释放。 */
    private val jsonValidationHints = LinkedHashMap<Editor, JsonValidationHints>()

    /** 表单里带本地文件选择按钮的路径（FILE/BYTES/流参数）。 */
    private val filePickerPaths = LinkedHashSet<String>()

    /** 已渲染字段的说明；键为参数路径（嵌套字段用点分隔）。 */
    private val inputDescriptions = LinkedHashMap<String, String>()

    /** 已添加的顶层参数分组标题，顺序与参数列表一致。 */
    private val groupLabels = mutableListOf<String>()

    /** 参数分组内可折叠的字段行组件。 */
    private val groupRows = LinkedHashMap<Int, MutableList<Component>>()

    /** 每个顶层参数的完整行组件（分组标题 + 字段/叶子行）；Label 模式按页过滤可见性。 */
    private val parameterPageRows = LinkedHashMap<Int, MutableList<Component>>()

    /** 参数分组标题，用于切换折叠箭头。 */
    private val groupHeaders = LinkedHashMap<Int, JBLabel>()

    /** 已折叠的顶层参数下标；重建表单时保留。 */
    private val collapsedGroups = mutableSetOf<Int>()

    /** 上一次渲染到 Logs 的完整快照，用于增量追加新日志行。 */
    private var renderedLogs: List<String> = emptyList()

    /**
     * 本标签页自己的日志窗口：只收集本次执行产生的容器日志。
     *
     * 容器日志缓冲按模块共享，多个标签页直接读快照会显示同一份内容；
     * 每次执行只保留一个 [LogWindow]，Logs 只展示该窗口内的行，
     * 上一次请求的日志在开始新执行时丢弃。
     */
    private val logWindows = ArrayList<LogWindow>()

    /** 一次执行对应的日志序号区间；[end] 为负表示仍在写入。 */
    private class LogWindow(val start: Long) {
        var end: Long = -1L
    }

    /** 合并日志高频追加触发的刷新：EDT 队列里最多同时有一个待执行的刷新。 */
    private val refreshPending = AtomicBoolean(false)

    private var busy = false

    /** busy 期间的进度文案；失败时 [refreshSnapshot] 会优先展示失败提示。 */
    private var busyMessage = ""

    /**
     * 正在等待响应的调用 id；由后台请求线程写入，取消时读。
     *
     * 容器侧的执行线程与本地等待都按这个 id 中断，请求结束或取消后清空。
     */
    @Volatile
    private var pendingInvokeId: String? = null

    /**
     * 调用代次。
     *
     * 每次发起调用与手动取消都会递增，后台回调据此丢弃过期结果——
     * 取消后容器里迟到的响应不能再覆盖已经切到取消态的 Result 页。
     */
    private var invokeGeneration = 0

    /** 当前调用的日志窗口；取消时需要手动关闭，否则 Logs 会持续追加。 */
    private var invokeLogWindow: LogWindow? = null

    /**
     * 本次调用前刚完成（或正在等待）的容器启动耗时。
     *
     * 点击执行时容器未就绪会先启动，就绪后自动执行当前方法；这个值
     * 归属启动后的第一次真实调用，写入历史后清空。-1 表示容器已就绪。
     */
    private var pendingStartupMs = -1L

    @Volatile
    private var disposed = false

    private val hasUnsupported = target.parameters.any { it.kind == DebugParameterKind.UNSUPPORTED }

    /** 参数是否必须写 Java 代码：接口/抽象类，以及 Jackson 无法由 JSON 构造的实体。 */
    private val requiresJavaCode = target.parameters.any {
        it.kind == DebugParameterKind.CODE || !it.jsonCreatable
    }

    /**
     * 默认模式：Java 代码参数只有 Label 能编辑；无 Jackson 创建入口的实体同理，
     * 默认就进入 Label 避免执行时才报无参构造缺失；复杂参数（对象/列表/Map）走 JSON，
     * 简单类型保留逐字段表单。
     */
    private val defaultArgumentMode = when {
        requiresJavaCode -> ArgumentMode.LABEL
        target.parameters.any { isComplexArgument(it) } -> ArgumentMode.JSON
        else -> ArgumentMode.FORM
    }

    init {
        headerTabReorder.ghostHost = dragGhostHost
        headerTabReorder.outsideDropHandler = object : TabOutsideDropHandler {
            override fun onTabDragMoved(tab: JComponent, pointInBar: Point): Boolean =
                handleResultSplitDrag(tab, pointInBar, commit = false)

            override fun onTabDropped(tab: JComponent, pointInBar: Point): Boolean =
                handleResultSplitDrag(tab, pointInBar, commit = true)

            override fun onTabDragFinished() = splitPreviewAnimator.clearImmediately()
        }
        tabs.setPaneTabDragHandler(paneTabDragHandler)
        tabs.setExternalHeaderHost(paneHeadersHost)
        resultView.showMessage("Run the method to see the response.")
        buildParameterRows()
        argumentCards.add(formCard, CARD_FORM)
        argumentCards.add(jsonPanel, CARD_JSON)
        argumentCards.add(labelCard, CARD_LABEL)
        bodyCards.add(argumentsCardHost, CARD_ARGUMENTS)
        bodyCards.add(resultPagesHost, CARD_RESULT_PAGES)
        bodyCards.add(argsPaneHost, CARD_ARGS_PANE_SPLIT)
        refreshBodyContent()
        // 对象、列表与 Map 在表单里只能整段填 JSON，首次打开直接切到 JSON 模式；
        // 有项目级存储时优先恢复上次的输入模式与值
        restoreArguments()
        updateRequestUrl()
        buildLayout()
        // 首次同步图标条状态，日志为空时复制/清空保持禁用
        refreshLogToolbar()
        service.addListener({ changed ->
            if (changed.name == target.moduleName) {
                scheduleSnapshotRefresh()
            }
        }, alarmDisposable)
        setBusy(false, "")
        scheduleRefresh()
        // 会话恢复：在参数模式与标签页都就绪后重建已开页与统一分屏布局
        restoreDebugLayout(restoredLayout)
        // 外部编辑器（窗口编辑 / 主编辑区）与内嵌共享文档：创建时镜像骨架提示，释放时清理
        EditorFactory.getInstance().addEditorFactoryListener(
            object : EditorFactoryListener {
                override fun editorCreated(event: EditorFactoryEvent) = attachMirroredHints(event.editor)

                override fun editorReleased(event: EditorFactoryEvent) {
                    mirroredSkeletonHints.remove(event.editor)?.hints?.clear()
                }
            },
            alarmDisposable
        )
    }

    /** 标签页与测试使用的根组件。 */
    val component: JComponent get() = rootPanel

    internal fun inputRowCountForTest(): Int = inputFields.size

    /** 表单里的顶层参数分组标题；只显示参数名。 */
    internal fun groupLabelsForTest(): List<String> = groupLabels.toList()

    /** 参数分组是否处于折叠状态。 */
    internal fun groupCollapsedForTest(index: Int): Boolean = index in collapsedGroups

    /** 参数分组的字段行是否可见。 */
    internal fun groupFieldRowsVisibleForTest(index: Int): Boolean =
        groupRows[index]?.all { it.isVisible } ?: false

    /** 模拟点击分组标题切换折叠。 */
    internal fun setGroupCollapsedForTest(index: Int, collapsed: Boolean) {
        target.parameters.firstOrNull { it.index == index }?.let { setGroupCollapsed(it, collapsed) }
    }

    /** 表单输入路径：单对象参数时从字段名开始，否则以参数名为前缀（嵌套字段用 `.` 连接）。 */
    internal fun inputPathsForTest(): List<String> = inputFields.keys.toList()

    /** 带本地文件选择按钮的表单路径（FILE/BYTES/流）。 */
    internal fun filePickerPathsForTest(): List<String> = filePickerPaths.toList()

    /** 表单里展示的字段说明；没有文档的字段不出现。 */
    internal fun inputDescriptionsForTest(): Map<String, String> = inputDescriptions.toMap()

    /** 当前表单值：对象参数已从字段输入组装为 JSON 文本。 */
    internal fun formValuesForTest(): Map<String, String> = collectFormValues()

    /** JSON 模式的初始模板（纯 JSON 骨架，字段说明走悬停文档）。 */
    internal fun jsonTemplateForTest(): String = jsonEditor.text

    /** JSON 编辑器背后的虚拟 PSI 文件；用于验证悬停文档与折叠。 */
    internal fun jsonPsiFileForTest(): PsiFile {
        ensureJsonPsiReady()
        return requireNotNull(jsonPsiFile) { "JSON PSI is not ready" }
    }

    /** JSON 编辑器组件；用于验证折叠栏与滚动条设置。 */
    internal fun jsonEditorForTest(): EditorTextField {
        ensureJsonPsiReady()
        return jsonEditor
    }

    /** JSON 参数编辑器字体族：应与 Logs/Result 的编辑器字体一致。 */
    internal fun jsonEditorFontFamilyForTest(): String? =
        jsonEditor.getEditor(true)?.colorsScheme?.editorFontName

    /** JSON 参数编辑器软换行状态；默认应为 false（单行显示）。 */
    internal fun jsonSoftWrapEnabledForTest(): Boolean =
        jsonEditor.getEditor(false)?.settings?.isUseSoftWraps ?: jsonWrapLines

    /** 切换 JSON 参数的软换行，验证工具栏动作可用。 */
    internal fun setJsonSoftWrapForTest(value: Boolean) = setJsonWrapLines(value)

    /** JSON 工具栏动作；验证与 Result 一致的图标动作齐全。 */
    internal fun jsonToolbarActionsForTest(): List<AnAction> = jsonActions.actions

    /** JSON 字段注释开关的当前状态；默认关闭。 */
    internal fun jsonCommentsEnabledForTest(): Boolean = jsonShowComments

    /** 切换 JSON 字段注释开关，验证行尾注释数量。 */
    internal fun setJsonCommentsForTest(value: Boolean) = setJsonShowComments(value)

    /** JSON 编辑器中的字段注释 inlay 数量。 */
    internal fun jsonCommentInlayCountForTest(): Int =
        jsonEditor.getEditor(true)?.let { JsonFieldComments.count(it) } ?: 0

    /** JSON 工具栏是否竖排在 JSON 编辑器右侧。 */
    internal fun jsonToolbarOnRightForTest(): Boolean =
        (jsonPanel.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === jsonToolbar.component

    /** JSON 工具栏是否随参数模式显示/隐藏。 */
    internal fun jsonToolbarVisibleForTest(): Boolean = jsonToolbar.component.isVisible

    /** JSON 折叠区域数量；为 0 表示编辑器拿不到折叠区域。 */
    internal fun jsonFoldRegionCountForTest(): Int {
        ensureJsonPsiReady()
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val document = jsonEditor.document
                val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(document)
                if (psiFile is JsonFile) {
                    JsonFoldingBuilder().buildFoldRegions(psiFile.node, document).size
                } else {
                    0
                }
            }
        )
    }

    /** 编辑器折叠模型中的区域数量；为 0 说明左侧不会出现折叠箭头。 */
    internal fun jsonEditorFoldRegionCountForTest(): Int {
        ensureJsonPsiReady()
        return jsonEditor.getEditor(true)?.foldingModel?.allFoldRegions?.size ?: 0
    }

    /** 语法错误高亮数量；正常 JSON 为 0，未闭合引号/括号应为正数。 */
    internal fun jsonSyntaxErrorCountForTest(): Int {
        ensureJsonPsiReady()
        return jsonEditor.getEditor(true)?.markupModel?.allHighlighters
            ?.count { it.layer == HighlighterLayer.ERROR } ?: 0
    }

    /** 模拟在 JSON 编辑器里粘贴文本。 */
    internal fun setJsonTextForTest(text: String) {
        ensureJsonPsiReady()
        jsonActions.setText(text)
    }

    /** 模拟点击 JSON 工具栏的 Format。 */
    internal fun formatJsonForTest() = jsonActions.format()

    /** 模拟点击 JSON 工具栏的 Reset。 */
    internal fun resetJsonForTest() = jsonActions.reset()

    /** 执行按钮是否正在显示转圈动画。 */
    internal fun executeSpinningForTest(): Boolean =
        executeButton.icon === busySpinner && busySpinner.isRunning()

    /** 直接切换忙碌状态，验证转圈动画与按钮禁用。 */
    internal fun setBusyForTest(value: Boolean) {
        setBusy(value, if (value) "busy" else "")
    }

    internal fun setInputValueForTest(path: String, value: String) {
        inputFields[path]?.write?.invoke(value)
    }

    /** 表单字段当前显示的错误文案；没有错误时为 null。 */
    internal fun formErrorForTest(path: String): String? =
        formErrorUis[path]?.takeIf { it.showing }?.errorLabel?.text

    /** 表单字段是否处于红色描边状态。 */
    internal fun formErrorBorderShownForTest(path: String): Boolean =
        formErrorUis[path]?.highlight?.isError == true

    /** 主 JSON 编辑器当前渲染的校验提示文本。 */
    internal fun jsonValidationMessagesForTest(): List<String> {
        val editor = jsonEditor.getEditor(false) ?: return emptyList()
        return jsonValidationHints[editor]?.messages().orEmpty()
    }

    /** Label 页 Simple 模式的错误文案；没有错误时为 null。 */
    internal fun labelErrorForTest(index: Int): String? =
        labelPages[index]?.errorForTest()

    /** Label 页 JSON 编辑器当前渲染的校验提示文本。 */
    internal fun labelJsonValidationMessagesForTest(index: Int): List<String> =
        labelPages[index]?.jsonValidationMessagesForTest().orEmpty()

    /** 模拟选择了本地文件：FILE 填绝对路径，BYTES/流填 Base64。 */
    internal fun applyFileForTest(path: String, file: File, base64: Boolean) {
        val input = inputFields[path] ?: return
        input.write(if (base64) readBase64(file) else file.absolutePath)
    }

    /** 模拟 JSON 模式插入本地文件内容。 */
    internal fun insertJsonFileForTest(file: File, base64: Boolean) {
        jsonActions.setText("")
        val text = if (base64) readBase64(file) else file.absolutePath
        jsonActions.insertText(JsonPrimitive(text).toString())
    }

    internal fun executeEnabledForTest(): Boolean = executeButton.isEnabled

    internal fun targetMenuVisibleForTest(): Boolean = targetMenuButton.isVisible

    /** 候选三角是否位于胶囊最左端（WEST 容器的第一个组件）。 */
    internal fun targetMenuAtLeftEdgeForTest(): Boolean {
        val west = (addressPanel.layout as? BorderLayout)
            ?.getLayoutComponent(BorderLayout.WEST) as? JPanel ?: return false
        return west.components.firstOrNull() === targetMenuButton
    }

    internal fun targetLabelsForTest(): List<String> = targets.map(::menuLabelOf)

    /** 「更多」菜单里的开关项。 */
    internal fun moreOptionsForTest(): List<String> = MORE_OPTIONS

    /** 头部展示的完整路径；没有路径信息时为完整方法名（始终为 URL 维度的文本）。 */
    internal fun requestUrlForTest(): String = urlText

    /** 头部实际绘制的文本；随展示维度变化。 */
    internal fun headerTextForTest(): String = urlLabel.baseText + urlLabel.pathText

    /** 标题行展示的类名；只显示简单类名。 */
    internal fun headerClassNameForTest(): String = classNameLabel.text

    /** 标题行是否承载了收起按钮（地址栏内不再有）。 */
    internal fun closeButtonInTitleRowForTest(): Boolean =
        (titleRow.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === closeButton

    internal fun addressBarHasCloseButtonForTest(): Boolean =
        (addressPanel.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === closeButton

    /** 头部当前是否为方法维度（方法图标 + 方法全路径）。 */
    internal fun headerShowsMethodPathForTest(): Boolean = settings.isDebugHeaderShowsMethodPath

    /** 头部当前是否使用 HTTP 方法徽标；方法维度为 false。 */
    internal fun headerUsesHttpMethodIconForTest(): Boolean = headerShowsHttpMethodIcon

    /** 头部左侧当前显示的图标。 */
    internal fun headerIconForTest(): Icon? = methodIcon.icon

    internal fun switchHeaderMethodPathForTest(methodPath: Boolean) = setHeaderShowsMethodPath(methodPath)

    /** 头部方法徽标对应的请求方法。 */
    internal fun requestMethodForTest(): String? = target.httpMethod

    internal fun renderLogsForTest(logs: List<String>) = renderLogs(logs)

    /** 标签页标题：类名#方法名。 */
    internal fun tabTitleForTest(): String = tabTitle

    /** 嵌入标签页时内部标题行应隐藏，避免与标签页头重复。 */
    internal fun titleRowVisibleForTest(): Boolean = titleRow.isVisible

    /** 参数表单背景：应为动态主题色，亮色主题下不能是编辑器深色底。 */
    internal fun parameterBackgroundForTest(): Color = parameterPanel.background

    /** 参数区当前高度；需先手动布局组件树。 */
    internal fun argumentsHeightForTest(): Int = argumentsPanel.height

    /** 主体内容区高度；Args 始终占用竖排标签条右侧的主体区域，需先手动布局组件树。 */
    internal fun bodyContentHeightForTest(): Int = argumentsPanel.parent?.height ?: 0

    /** 参数区当前是否可见：Args 标题行常驻，内容区在参数编辑与结果页之间切换。 */
    internal fun argumentsVisibleForTest(): Boolean = argumentsPanel.isVisible

    /** 参数编辑内容是否显示在 Args 标签行下方。 */
    internal fun argumentsBodyVisibleForTest(): Boolean = argumentCards.isVisible

    /** Result / Script / Logs 结果页是否显示在 Args 标签行下方。 */
    internal fun resultPageVisibleForTest(): Boolean = tabs.content.isVisible

    /** Args 胶囊当前是否为选中态（Form/Json 模式）。 */
    internal fun argsTabSelectedForTest(): Boolean = argsTab.isSelected

    /** 测试：向 Args 胶囊派发鼠标移入/移出事件。 */
    internal fun hoverArgsTabForTest(hover: Boolean): Boolean =
        dispatchHoverEvent(argsTab, hover)

    /** Args 胶囊当前是否处于鼠标悬停态。 */
    internal fun argsTabHoveredForTest(): Boolean = argsTab.hoveredForTest

    /** 参数行字体族：输入值可能含中文，应为带中文回退的 UI 字体。 */
    internal fun parameterFontFamilyForTest(): String? =
        inputFields.values.firstOrNull()?.component?.font?.family

    /** 参数行输入控件字体对象；用于验证字号与中文字形。 */
    internal fun parameterInputFontForTest(): Font? =
        inputFields.values.firstOrNull()?.component?.font

    /** Args 标题字体族：与参数行同一编辑器字体。 */
    internal fun argsTabFontFamilyForTest(): String = argsTab.font.family

    /** Args 标题左侧图标。 */
    internal fun argsTabIconForTest(): Icon = argsTab.iconForTest

    /** Args 标题是否位于参数卡片上方。 */
    internal fun argsTabAboveArgumentsForTest(): Boolean =
        (argumentsPanel.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.NORTH) === argsHeader

    /** 直接开一个已结束的日志窗口，验证按标签页过滤。 */
    internal fun addLogWindowForTest(start: Long, end: Long) {
        logWindows.add(LogWindow(start).also { it.end = end })
    }

    /** 启动一次执行对应的日志窗口；上一轮窗口应被丢弃。 */
    internal fun startLogWindowForTest() {
        openLogWindow()
    }

    internal fun logWindowCountForTest(): Int = logWindows.size

    /** 用模拟快照验证本标签页的日志窗口过滤。 */
    internal fun visibleLogsForTest(logs: List<String>, startSequence: Long, nextSequence: Long): List<String> =
        visibleLogs(
            DebugContainerService.Snapshot(
                moduleName = target.moduleName,
                state = DebugContainerService.State.READY,
                mainClass = null,
                info = null,
                failure = null,
                logs = logs,
                autoRestartSuspended = false,
                logStartSequence = startSequence,
                logNextSequence = nextSequence
            )
        )

    internal fun logTextForTest(): String = logView.text().removeSuffix("\n")

    internal fun logWrapEnabledForTest(): Boolean = logView.wrapLines

    internal fun logWrapLinesForTest(): Boolean = logView.wrapLines

    /** 软换行开启时内容宽度跟随视口，关闭时按最长行横向滚动。 */
    internal fun logTracksViewportWidthForTest(): Boolean = logView.wrapLines

    internal fun toggleLogWrapForTest() {
        setLogWrap(!logView.wrapLines)
    }

    /** 平台控制台的滚动条留在右侧：滚动面板不做左右镜像。 */
    internal fun logScrollBarRightSideForTest(): Boolean {
        val flip = logView.scrollPane?.getClientProperty(JBScrollPane.Flip::class.java)
        return flip != JBScrollPane.Flip.HORIZONTAL && flip != JBScrollPane.Flip.BOTH
    }

    /** Logs 的背景与字体来自编辑器 scheme，与内置控制台一致。 */
    internal fun logBackgroundForTest(): Color? = logView.editorBackground

    internal fun logFontFamilyForTest(): String? = logView.editorFontFamily

    /** 日志操作图标条是否挂在 Logs 区右侧。 */
    internal fun logActionsOnRightForTest(): Boolean =
        (logsPanel.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === logToolbar.component

    /** 图标条各动作的更新线程；平台 2026.x 已弃用默认的 OLD_EDT。 */
    internal fun logActionUpdateThreadsForTest(): List<ActionUpdateThread> =
        listOf(wrapLogsAction, autoScrollAction, copyLogsAction, clearLogsAction).map { it.actionUpdateThread }

    internal fun autoScrollEnabledForTest(): Boolean = autoScroll

    internal fun toggleAutoScrollForTest() {
        setAutoScroll(!autoScroll)
    }

    internal fun copyableLogsForTest(): String = plainLogs()

    internal fun copyLogsEnabledForTest(): Boolean = logActionsEnabled

    internal fun clearLogsForTest() = clearLogs()

    internal fun isJsonModeForTest(): Boolean = argumentMode == ArgumentMode.JSON

    /** 当前是否为 Label 模式（每个参数一个标签页）。 */
    internal fun isLabelModeForTest(): Boolean = argumentMode == ArgumentMode.LABEL

    /** 直接渲染一次调用结果，验证 Result 视图的编辑器形态。 */
    internal fun renderOutcomeForTest(outcome: DebugCallOutcome) = renderOutcome(outcome)

    internal fun resultViewForTest(): DebugResultView = resultView

    /** 执行按钮右键菜单的菜单项文字；没有菜单时为空。 */
    internal fun executeMenuTextsForTest(): List<String> =
        (executeButton.componentPopupMenu?.components ?: emptyArray())
            .filterIsInstance<JMenuItem>()
            .map { it.text }

    /** 执行按钮右键菜单项的图标；用于验证「重启容器并运行方法」带组合图标。 */
    internal fun executeMenuItemIconForTest(): Icon? =
        (executeButton.componentPopupMenu?.components ?: emptyArray())
            .filterIsInstance<JMenuItem>()
            .firstOrNull()
            ?.icon

    internal fun resultFontFamilyForTest(): String? = resultView.fontFamilyForTest()

    internal fun resultLineNumbersShownForTest(): Boolean = resultView.lineNumbersShownForTest()

    internal fun resultJsonModeForTest(): Boolean = resultView.jsonModeForTest()

    internal fun resultTextForTest(): String = resultView.textForTest()

    /** 强制创建结果编辑器并重建折叠区域后返回折叠数量。 */
    internal fun resultFoldRegionCountForTest(): Int {
        resultView.ensureEditorForTest()
        return resultView.foldRegionCountForTest()
    }

    internal fun isWebServerEnabledForTest(): Boolean =
        DebugWebServerStore.getInstance(project).isEnabled(target.moduleName)

    internal fun switchJsonModeForTest(selected: Boolean) {
        val carried = captureArgumentValues()
        argumentMode = if (selected) ArgumentMode.JSON else ArgumentMode.FORM
        switchArgumentMode(carried)
    }

    /** 参数模式下拉选项（Form/Json/Label）对应图标：用于验证模式图标尺寸。 */
    internal fun argumentModeIconForTest(mode: String): Icon? =
        argumentModeOptions.firstOrNull { it.text == mode }?.icon

    /** Args 行右侧参数模式下拉的选项文字。 */
    internal fun argumentModeOptionsForTest(): List<String> = argumentModeOptions.map { it.text }

    /** 参数模式下拉当前选中的选项文字。 */
    internal fun argumentModeComboSelectedForTest(): String? =
        (argumentModeCombo.selectedItem as? ArgumentModeOption)?.text

    /** 参数模式下拉是否位于左侧竖排入口条顶部（分隔线上方、Result 图标上方）。 */
    internal fun argumentModeComboAboveResultForTest(): Boolean =
        tabs.isLeadingControlAboveTabsForTest(argumentModeArea)

    /** 模式下拉与 Result 图标之间的横向分隔线宽度，未布局时为 0。 */
    internal fun argumentModeSeparatorWidthForTest(): Int =
        tabs.leadingSeparatorWidthForTest()

    /** 模式下拉的箭头是否已隐藏：隐藏后点击当前模式文字展开下拉。 */
    internal fun argumentModeComboArrowHiddenForTest(): Boolean {
        val buttons = comboBoxArrowButtons(argumentModeCombo)
        return buttons.isNotEmpty() && buttons.all { !it.isVisible && it.preferredSize.width == 0 }
    }

    /** 折叠显示的模式文字对齐：居中才能与下方图标列对齐。 */
    internal fun argumentModeFoldedAlignmentForTest(): Int {
        val option = argumentModeOptions.first { it.mode == argumentMode }
        val rendered = ArgumentModeRenderer().getListCellRendererComponent(JList(), option, -1, false, false)
        return (rendered as? JLabel)?.horizontalAlignment ?: -1
    }

    /** 折叠显示的四周内边距：左右对称，图标才能在入口条中居中。 */
    internal fun argumentModeFoldedInsetsForTest(): Insets {
        val option = argumentModeOptions.first { it.mode == argumentMode }
        val rendered = ArgumentModeRenderer().getListCellRendererComponent(JList(), option, -1, false, false)
        // 校验带参版本：文本布局走的是这条路径
        return (rendered as? JComponent)?.getInsets(Insets(0, 0, 0, 0)) ?: Insets(0, 0, 0, 0)
    }

    /** 折叠显示的文案：入口条只放图标，折叠态不应带文字。 */
    internal fun argumentModeFoldedTextForTest(): String? {
        val option = argumentModeOptions.first { it.mode == argumentMode }
        val rendered = ArgumentModeRenderer().getListCellRendererComponent(JList(), option, -1, false, false)
        return (rendered as? JLabel)?.text
    }

    /** 折叠显示的图标：入口条只放当前模式图标。 */
    internal fun argumentModeFoldedIconForTest(): Icon? {
        val option = argumentModeOptions.first { it.mode == argumentMode }
        val rendered = ArgumentModeRenderer().getListCellRendererComponent(JList(), option, -1, false, false)
        return (rendered as? JLabel)?.icon
    }

    /** 模式下拉的悬停提示：图标不展示文案，提示里补充当前模式。 */
    internal fun argumentModeComboTooltipForTest(): String? = argumentModeCombo.toolTipText

    /** 测试：向参数模式图标派发鼠标移入/移出事件。 */
    internal fun hoverArgumentModeComboForTest(hover: Boolean): Boolean =
        dispatchHoverEvent(argumentModeCombo, hover)

    /** 参数模式图标是否处于鼠标悬停态。 */
    internal fun argumentModeComboHoveredForTest(): Boolean = argumentModeHovered

    /** 布局后箭头按钮实际占用的宽度；应为 0，当前值区域才能铺满下拉宽度。 */
    internal fun argumentModeComboArrowWidthAfterLayoutForTest(): Int {
        argumentModeArea.doLayout()
        argumentModeCombo.doLayout()
        return comboBoxArrowButtons(argumentModeCombo).sumOf { it.width }
    }

    /** 参数模式下拉是否可交互；执行期间应与参数开关一起禁用。 */
    internal fun argumentModeComboEnabledForTest(): Boolean = argumentModeCombo.isEnabled

    /** 模拟用户在下拉框里选择参数模式。 */
    internal fun selectArgumentModeForTest(index: Int) {
        argumentModeCombo.selectedIndex = index
    }

    /** Label 模式的参数标签文字。 */
    internal fun labelTabLabelsForTest(): List<String> = labelTabs.values.map { it.text }

    /** Label 模式当前选中的参数 index。 */
    internal fun selectedLabelIndexForTest(): Int? = selectedLabelIndex

    /** 模拟点击参数标签切换页。 */
    internal fun selectLabelTabForTest(index: Int) = selectParameterTab(index)

    /** 参数标签栏是否占据 Args 胶囊的位置（同一标题行左侧）。 */
    internal fun labelTabsOnArgsRowForTest(): Boolean =
        (headerLeading.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.CENTER) === labelTabScroll

    /** 测试：Args 行可见便签从左到右的标题顺序（Args / 参数 / 结果标签页）。 */
    internal fun headerTabOrderForTest(): List<String> =
        labelTabBar.components.filter { it.isVisible }.mapNotNull { component ->
            when (component) {
                argsTab -> "Args"
                is ParameterTab -> component.text
                else -> null
            }
        }

    /** 测试：Args 行中标题匹配的可见便签组件。 */
    internal fun headerTabComponentForTest(title: String): JComponent? {
        if (isUnifiedMode()) {
            labelTabs.values.firstOrNull { it.text == title }?.let { return it }
            argsEditorHeader?.takeIf { it.text == title }?.let { return it }
            tabs.paneHeaderForTestList().firstOrNull { it.text == title }?.let { return it }
            return null
        }
        return labelTabBar.components.firstOrNull { component ->
            component.isVisible && when (component) {
                argsTab -> title == "Args"
                is ParameterTab -> component.text == title
                else -> false
            }
        } as? JComponent
    }

    /** 测试：Args 行中指定标题的便签是否处于拖动高亮。 */
    internal fun headerTabDraggingForTest(title: String): Boolean =
        (headerTabComponentForTest(title) as? HeaderTabDragTarget)?.isDraggingVisualForTest() == true

    /** 测试：当前是否正在拖动 Args 行便签。 */
    internal fun headerTabDragActiveForTest(): Boolean = headerTabReorder.isDraggingForTest()

    /** 测试：拖动插入指示线当前的位置；未显示时为 null。 */
    internal fun headerTabDropIndicatorForTest(): Rectangle? = headerTabReorder.dropIndicatorForTest()

    /** 测试：悬浮拖动影子当前是否已显示在面板浮层上。 */
    internal fun headerTabDragGhostShownForTest(): Boolean = rootPanel.dragGhost != null

    /** 测试：拖动预览中指定便签的动画目标 x；未在拖动预览时为 null。 */
    internal fun headerTabPreviewTargetXForTest(title: String): Int? {
        val component = headerTabComponentForTest(title) ?: return null
        return labelTabBar.previewTargetBounds(component)?.x
    }

    /** 测试：Result / Script / Logs 内容容器（分屏页面与落点坐标的基准）。 */
    internal fun resultContentForTest(): JComponent = tabs.content

    /** 测试：结果页落点区域（Args 参数页激活时仍保持可见的卡片容器）。 */
    internal fun resultDropAreaForTest(): JComponent = bodyCards

    /** Args 胶囊组件；分屏结果页激活时随 Args 便签条一起挂到首个窗格便签栏上。 */
    internal fun argsTabComponentForTest(): JComponent = argsTab

    /** Args 行的便签条组件；分屏结果页激活时会借用到首个窗格便签栏。 */
    internal fun headerTabBarComponentForTest(): JComponent = labelTabBar

    /** Args 标题行当前是否可见。 */
    internal fun argsHeaderVisibleForTest(): Boolean = argsHeader.isVisible

    /** 当前是否处于 Args 独立窗格（上 Args、下结果）布局。 */
    internal fun argsPaneSplitActiveForTest(): Boolean = argsPaneSplitActive

    /** 参数编辑卡片当前是否真正显示在面板可见区域内。 */
    internal fun argumentCardsVisibleForTest(): Boolean {
        if (!argumentCards.isVisible) return false
        var current: java.awt.Component? = argumentCards
        while (current != null) {
            if (!current.isVisible) return false
            if (current === rootPanel) return true
            current = current.parent
        }
        return false
    }

    /** Args 独立窗格中上方参数编辑内容的边界；未处于该布局时为 null。 */
    internal fun argsPaneEditorBoundsForTest(): Rectangle? {
        if (!argsPaneSplitActive) return null
        val location = SwingUtilities.convertPoint(argumentCards, 0, 0, rootPanel)
        return Rectangle(location.x, location.y, argumentCards.width, argumentCards.height)
    }

    /** 测试：切回 Args 参数页。 */
    internal fun selectArgsPageForTest() = tabs.selectArgs()

    /** 测试：当前是否处于结果页分屏展示。 */
    internal fun resultSplitActiveForTest(): Boolean = tabs.isSplitActive()

    /** 测试：当前结果区分屏方向；单页时为 null。 */
    internal fun resultSplitOrientationForTest(): ResultSplitOrientation? = tabs.splitOrientation()

    /** 测试：当前内容区展示的结果页下标（按界面从左到右、从上到下顺序）。 */
    internal fun resultVisiblePagesForTest(): List<Int> =
        tabs.visiblePageIndices().filter { it in 0..2 }

    /** 测试：当前各窗格便签组包含的结果页下标（按界面顺序）。 */
    internal fun resultPaneGroupsForTest(): List<List<Int>> =
        tabs.paneGroups().map { group -> group.pages.filter { it in 0..2 } }.filter { it.isNotEmpty() }

    /** 测试：统一分屏分组（包含 Args 与结果页面 id）的全部窗格分组。 */
    internal fun unifiedPaneGroupsForTest(): List<List<Int>> =
        tabs.paneGroups().map { it.pages }

    /** 测试：统一分屏分组当前展示的全部页面 id（每个窗格取活动页）。 */
    internal fun unifiedVisiblePagesForTest(): List<Int> =
        tabs.visiblePageIndices()

    /** 测试：统一分屏分组当前全局选中页面 id（Args 页面为额外页面 id）。 */
    internal fun unifiedSelectedPageForTest(): Int = tabs.selectedIndex

    /** 测试：Label 参数对应的统一页面 id。 */
    internal fun argsParamPageIdForTest(index: Int): Int = argsParamPageId(index)

    /** 测试：Form/Json Args 编辑页对应的统一页面 id。 */
    internal fun argsEditorPageIdForTest(): Int = ARGS_EDITOR_PAGE_ID

    /** 测试：统一分屏时托管首个窗格便签栏的 Args 行容器。 */
    internal fun unifiedHeaderHostForTest(): JComponent = paneHeadersHost

    /** 测试：某结果页在内容容器中的边界；未展示时为 null。 */
    internal fun resultPageBoundsForTest(index: Int): Rectangle? = tabs.pageBoundsForTest(index)

    /** 测试：分屏窗格顶部该页的便签组件。 */
    internal fun resultPaneHeaderForTest(index: Int): ParameterTab? = tabs.paneHeaderForTest(index)

    /** 测试：分屏窗格顶部该页的便签边界；单页模式或未展示时为 null。 */
    internal fun resultPaneHeaderBoundsForTest(index: Int): Rectangle? =
        tabs.paneHeaderBoundsForTest(index)

    /** 测试：分屏窗格顶部该页的便签是否处于选中态。 */
    internal fun resultPaneHeaderSelectedForTest(index: Int): Boolean =
        resultPaneHeaderBoundsForTest(index) != null && tabs.paneHeaderForTest(index)?.isSelected == true

    /** 测试：分屏窗格顶部该页的便签是否处于拖动高亮状态。 */
    internal fun resultPaneHeaderDraggingForTest(index: Int): Boolean =
        tabs.paneHeaderForTest(index)?.isDraggingVisualForTest() == true

    /** 测试：点击分屏窗格顶部的便签，切换活动窗格。 */
    internal fun clickResultPaneHeaderForTest(index: Int): Boolean {
        val header = tabs.paneHeaderForTest(index) ?: return false
        if (resultPaneHeaderBoundsForTest(index) == null || header.width <= 0 || header.height <= 0) {
            return false
        }
        header.dispatchEvent(
            MouseEvent(
                header,
                MouseEvent.MOUSE_RELEASED,
                System.currentTimeMillis(),
                0,
                JBUI.scale(8),
                header.height / 2,
                1,
                false,
                MouseEvent.BUTTON1
            )
        )
        return true
    }

    /** 测试：点击分屏窗格顶部便签右侧的关闭按钮。 */
    internal fun clickResultPaneHeaderCloseForTest(index: Int): Boolean {
        val header = tabs.paneHeaderForTest(index) ?: return false
        val bounds = header.closeButtonBoundsForTest() ?: return false
        if (resultPaneHeaderBoundsForTest(index) == null || bounds.width <= 0 || header.width <= 0) {
            return false
        }
        header.dispatchEvent(
            MouseEvent(
                header,
                MouseEvent.MOUSE_RELEASED,
                System.currentTimeMillis(),
                0,
                bounds.centerX.toInt(),
                bounds.centerY.toInt(),
                1,
                false,
                MouseEvent.BUTTON1
            )
        )
        return true
    }

    /** 测试：拖动结果标签时当前分屏预览落点；未命中时为 null。 */
    internal fun resultSplitPreviewSideForTest(): ResultSplitSide? = splitPreviewAnimator.side

    /** 测试：拖动结果标签时当前分屏预览高亮区域目标（根面板坐标）。 */
    internal fun resultSplitPreviewBoundsForTest(): Rectangle? = splitPreviewAnimator.targetBoundsForTest()

    /** 测试：预览动画当前插值中的高亮区域；不可见时为 null。 */
    internal fun resultSplitPreviewCurrentBoundsForTest(): Rectangle? =
        splitPreviewAnimator.currentBoundsForTest()

    /** 测试：预览是否仍处于过渡动画中。 */
    internal fun resultSplitPreviewAnimatingForTest(): Boolean = splitPreviewAnimator.isAnimatingForTest()

    /** Label 模式下 Args 胶囊是否隐藏。 */
    internal fun argsTabHiddenInLabelModeForTest(): Boolean = !argsTab.isVisible

    /** 标签胶囊的选中态。 */
    internal fun labelTabSelectedForTest(index: Int): Boolean =
        labelTabs[index]?.isSelected ?: false

    /** 测试：向 Label 模式的参数标签派发鼠标移入/移出事件。 */
    internal fun hoverLabelTabForTest(index: Int, hover: Boolean): Boolean {
        val tab = labelTabs[index] ?: return false
        return dispatchHoverEvent(tab, hover)
    }

    /** Label 模式的参数标签当前是否处于鼠标悬停态。 */
    internal fun labelTabHoveredForTest(index: Int): Boolean =
        labelTabs[index]?.isHoveredForTest() == true

    /** 当前 Label 卡片展示的参数 index；未进入 Label 模式为 null。 */
    internal fun shownLabelEditorForTest(): Int? = shownLabelIndex

    /** 某个参数的 Label 编辑器文本。 */
    internal fun labelEditorTextForTest(index: Int): String? = labelEditors[index]?.text

    /** 某个参数的 Label 编辑器文件类型名；CODE 参数应为 Java。 */
    internal fun labelEditorFileTypeForTest(index: Int): String? = labelEditors[index]?.fileType?.name

    /** 某个参数的 Label 编辑器文档是否挂着 PSI 文件；两个分支都应挂。 */
    internal fun labelEditorHasPsiFileForTest(index: Int): Boolean =
        labelEditors[index]?.let { PsiDocumentManager.getInstance(project).getPsiFile(it.document) != null } ?: false

    /** 某个参数的 Label 编辑器是否满足 daemon 的检查条件：PSI 物理且文档可寻。 */
    internal fun labelEditorPhysicalForTest(index: Int): Boolean =
        labelEditors[index]?.let { editor ->
            val document = editor.document
            PsiDocumentManager.getInstance(project).getPsiFile(document)?.isPhysical == true &&
                FileDocumentManager.getInstance().getFile(document) != null
        } ?: false

    /** 某个参数背后的虚拟源码文件；用于核对文件名与面板销毁后的失效。 */
    internal fun labelEditorVirtualFileForTest(index: Int): VirtualFile? =
        labelCodeFiles[index]?.virtualFile

    /** 某个参数的 Label 编辑器 PSI 文件；用于验证物理性与 daemon 高亮通道。 */
    internal fun labelEditorPsiFileForTest(index: Int): PsiFile? =
        labelEditors[index]?.let { PsiDocumentManager.getInstance(project).getPsiFile(it.document) }

    /** 某个参数的 Label 编辑器是否显示行号。 */
    internal fun labelEditorLineNumbersForTest(index: Int): Boolean? =
        labelEditors[index]?.currentEditor(true)?.settings?.isLineNumbersShown

    /** 某个参数的 Label 编辑器底层 Editor；用于验证语法高亮与 daemon 通道。 */
    internal fun labelEditorForTest(index: Int): com.intellij.openapi.editor.Editor? =
        labelEditors[index]?.currentEditor(true)

    /** 某个参数的 Label 编辑器字体族；应与 Logs 窗口完全一致。 */
    internal fun labelEditorFontFamilyForTest(index: Int): String? =
        labelEditors[index]?.currentEditor(true)?.colorsScheme?.editorFontName

    /** 某个参数的 Label 编辑器背景；应与 Logs 窗口同一 scheme。 */
    internal fun labelEditorBackgroundForTest(index: Int): Color? =
        labelEditors[index]?.currentEditor(true)?.colorsScheme?.defaultBackground

    /** 模拟在某个参数的 Label 编辑器里输入文本。 */
    internal fun setLabelEditorTextForTest(index: Int, text: String) {
        val editor = labelEditors[index] ?: return
        WriteCommandAction.runWriteCommandAction(project) { editor.document.setText(text) }
    }

    /** 某个参数当前的传参模式；参数页尚未创建时为 null。 */
    internal fun labelArgumentModeForTest(index: Int): DebugLabelMode? = labelPages[index]?.mode

    /** 某个参数标签上的当前模式图标；模式入口已从页头移到标签上。 */
    internal fun labelTabModeIconForTest(index: Int): Icon? = labelTabs[index]?.modeIcon

    /** 参数页是否还有页头（类型 + 模式下拉）；已移除时应为 false。 */
    internal fun labelPageHasModeHeaderForTest(index: Int): Boolean =
        labelPages[index]?.hasModeHeaderForTest() ?: false

    /** 模拟在某个参数页的模式下拉里选择传参方式。 */
    internal fun selectLabelArgumentModeForTest(index: Int, mode: DebugLabelMode) {
        labelPages[index]?.selectModeForTest(mode)
    }

    /** 参数标签的模式列表项渲染；用于检查图标与文字颜色。 */
    internal fun labelModeListItemsForTest(): List<JLabel> {
        val list = JList(LABEL_MODE_OPTIONS.toTypedArray())
        return LABEL_MODE_OPTIONS.mapIndexed { index, option ->
            LabelModeRenderer().getListCellRendererComponent(list, option, index, false, false) as JLabel
        }
    }

    /** 某个参数页的 JSON 工具栏是否竖排在编辑器右侧。 */
    internal fun labelJsonToolbarOnRightForTest(index: Int): Boolean =
        labelPages[index]?.jsonToolbarOnRightForTest() ?: false

    /** 某个参数页的 JSON 工具栏是否可见（仅 JSON 模式）。 */
    internal fun labelJsonToolbarVisibleForTest(index: Int): Boolean =
        labelPages[index]?.jsonToolbarVisibleForTest() ?: false

    /** 某个参数页的 Java 重置按钮是否竖排在编辑器右侧（仅 Java 模式）。 */
    internal fun labelJavaToolbarOnRightForTest(index: Int): Boolean =
        labelPages[index]?.javaToolbarOnRightForTest() ?: false

    /** 点击某个参数页的 Java 重置按钮。 */
    internal fun resetLabelJavaCodeForTest(index: Int) {
        labelPages[index]?.restoreJavaTemplateForTest()
    }

    /** 某个参数 Java 编辑器内渲染的骨架错误消息。 */
    internal fun labelJavaSkeletonMessagesForTest(index: Int): List<String> =
        labelPages[index]?.javaSkeletonMessagesForTest().orEmpty()

    /** 某个参数 Java 编辑器内画出的骨架错误波浪线数量。 */
    internal fun labelJavaSkeletonHighlightCountForTest(index: Int): Int =
        labelPages[index]?.javaSkeletonHighlightCountForTest() ?: 0

    /** 点击某个参数 Java 行尾提示里的 Restore 链接。 */
    internal fun clickLabelJavaRestoreForTest(index: Int): Boolean =
        labelPages[index]?.clickJavaRestoreForTest() == true

    /** 某个参数 Java 编辑器的文档；历史对比右侧直接包装它。 */
    internal fun labelJavaDocumentForTest(index: Int): Document? =
        labelPages[index]?.javaDocumentForTest()

    /** 立即把防抖待写入的代码历史落库；测试不等待防抖定时器。 */
    internal fun flushCodeHistoryForTest() = flushCodeHistory()

    /** 某个参数 Java 代码的历史版本（旧的在前）。 */
    internal fun javaCodeHistoryForTest(index: Int): List<String> =
        codeHistoryStore.entriesOf(javaHistoryKey(index)).map { it.text }

    /** 当前方法 Script 的历史版本（旧的在前）。 */
    internal fun scriptCodeHistoryForTest(): List<String> =
        codeHistoryStore.entriesOf(scriptHistoryKey()).map { it.text }

    /** 某个参数 Java 代码的历史 key；用于验证不同参数的记录互不干扰。 */
    internal fun javaHistoryKeyForTest(index: Int): String = javaHistoryKey(index)

    /** 当前方法 Script 的历史 key。 */
    internal fun scriptHistoryKeyForTest(): String = scriptHistoryKey()

    /** 清空某个 key 的代码历史；项目级存储会在测试用例之间保留。 */
    internal fun clearCodeHistoryForTest(key: String) {
        codeHistoryStore.clear(key)
    }

    /** 某个参数指定模式编辑器里的文本；该模式编辑器尚未创建时为 null。 */
    internal fun labelEditorTextForTest(index: Int, mode: DebugLabelMode): String? =
        labelPages[index]?.editorTextForTest(mode)

    /** Label 模式提交给编码器的表单值。 */
    internal fun labelValuesForTest(): Map<String, String> = collectLabelValues()

    /** 测试：打开 Script 页并创建编辑器。 */
    internal fun openScriptTabForTest() {
        openResultPage(DebugResultTabs.SCRIPT)
        ensureScriptEditor()
    }

    /** 测试：切回 Result 标签页。 */
    internal fun openResultTabForTest() {
        openResultPage(DebugResultTabs.RESULT)
    }

    /** 测试：当前高亮的结果标签页是否为 Script。 */
    internal fun scriptTabSelectedForTest(): Boolean =
        tabs.selectedIndex == DebugResultTabs.SCRIPT

    /** 测试：Result / Script / Logs 左侧竖排标签条组件。 */
    internal fun resultTabsTabStripForTest(): JComponent = tabs.tabStrip

    /** 测试：点击左侧结果标签，在 Args 标签行打开对应标签页并展示。 */
    internal fun clickResultTabForTest(index: Int) = tabs.click(index)

    /** 测试：点击 Args 标签行里已打开的结果标签页。 */
    internal fun clickResultHeaderTabForTest(index: Int) = tabs.select(index)

    /** 测试：点击结果标签右侧的关闭按钮；按钮不存在或尚未布局时返回 false。 */
    internal fun clickResultTabCloseForTest(index: Int): Boolean {
        val tab = tabs.headerTabs.getOrNull(index) as? ParameterTab ?: return false
        val bounds = tab.closeButtonBoundsForTest() ?: return false
        if (bounds.width <= 0 || tab.width <= 0) {
            return false
        }
        val event = MouseEvent(
            tab,
            MouseEvent.MOUSE_RELEASED,
            System.currentTimeMillis(),
            0,
            bounds.centerX.toInt(),
            bounds.centerY.toInt(),
            1,
            false,
            MouseEvent.BUTTON1
        )
        tab.dispatchEvent(event)
        return true
    }

    /** 测试：Args 标签行中已打开的结果标签页文字，顺序与标签行一致。 */
    internal fun headerResultTabsForTest(): List<String> =
        tabs.headerTabs.filter { it.isVisible }.map { (it as ParameterTab).text }

    /** 测试：Args 行中按实际布局顺序排列的可见结果标签标题。 */
    internal fun headerVisibleResultTabTextsForTest(): List<String> =
        labelTabBar.components
            .filter { it.isVisible && tabs.headerTabs.any { tab -> tab === it } }
            .map { (it as ParameterTab).text }

    /** 测试：Args 标签行中某个结果标签页是否处于选中态。 */
    internal fun headerResultTabSelectedForTest(index: Int): Boolean =
        tabs.isOpened(index) && (tabs.headerTabs.getOrNull(index) as? ParameterTab)?.isSelected == true

    /** 测试：Args 标签行中某个结果标签页左侧的图标。 */
    internal fun resultHeaderTabIconForTest(index: Int): Icon? =
        (tabs.headerTabs.getOrNull(index) as? ParameterTab)?.modeIcon

    /** 测试：向 Args 标签行里的结果标签页派发鼠标移入/移出事件。 */
    internal fun hoverResultHeaderTabForTest(index: Int, hover: Boolean): Boolean {
        val tab = tabs.headerTabs.getOrNull(index) as? ParameterTab ?: return false
        return dispatchHoverEvent(tab, hover)
    }

    /** Args 标签行里的结果标签页是否处于鼠标悬停态。 */
    internal fun resultHeaderTabHoveredForTest(index: Int): Boolean =
        (tabs.headerTabs.getOrNull(index) as? ParameterTab)?.isHoveredForTest() == true

    /** 测试：向左侧竖排结果标签派发鼠标移入/移出事件。 */
    internal fun hoverLeftResultTabForTest(index: Int, hover: Boolean): Boolean =
        tabs.hoverLeftTabForTest(index, hover)

    /** 左侧竖排结果标签是否处于鼠标悬停态。 */
    internal fun leftResultTabHoveredForTest(index: Int): Boolean =
        tabs.leftTabHoveredForTest(index)

    /** 左侧竖排结果标签当前展示的图标。 */
    internal fun leftResultTabIconForTest(index: Int): Icon? =
        tabs.leftTabIconForTest(index)

    /** 测试：向组件派发鼠标移入/移出事件。 */
    private fun dispatchHoverEvent(component: JComponent, hover: Boolean): Boolean {
        val id = if (hover) MouseEvent.MOUSE_ENTERED else MouseEvent.MOUSE_EXITED
        component.dispatchEvent(
            MouseEvent(component, id, System.currentTimeMillis(), 0, 0, 0, 0, false)
        )
        return true
    }

    /** 测试：当前展示的结果页下标；展示 Args 参数编辑时为 -1。 */
    internal fun resultTabIndexForTest(): Int = tabs.selectedIndex.takeIf { it in 0..2 } ?: -1

    /** 测试：Script 编辑器内当前渲染的第一条骨架错误；没有错误时为 null。 */
    internal fun scriptErrorForTest(): String? = scriptSkeletonHints?.messages()?.firstOrNull()

    /** 测试：Script 编辑器内渲染的全部骨架错误消息。 */
    internal fun scriptSkeletonMessagesForTest(): List<String> =
        scriptSkeletonHints?.messages().orEmpty()

    /** 测试：Script 编辑器内画出的骨架错误波浪线数量。 */
    internal fun scriptSkeletonHighlightCountForTest(): Int =
        scriptSkeletonHints?.highlighterCount() ?: 0

    /** 测试：点击 Script 行尾提示里的 Restore 链接。 */
    internal fun clickScriptRestoreForTest(): Boolean =
        scriptSkeletonHints?.clickRestoreForTest() == true

    /** 测试：Script 编辑器文本；编辑器未创建时读取存储或默认骨架。 */
    internal fun scriptTextForTest(): String = scriptText()

    /** 测试：Script 编辑器的文档；右键 Local History 绑定也挂在它上面。 */
    internal fun scriptDocumentForTest(): Document? = scriptEditorState?.document

    /** 测试：Script 编辑器背后的虚拟源码文件；用于核对断点位置映射。 */
    internal fun scriptVirtualFileForTest(): VirtualFile? = scriptEditorState?.codeFile?.virtualFile

    /** 测试：Script 编辑器底层 Editor；编辑器未创建时为 null。 */
    internal fun scriptEditorForTest(): Editor? = scriptEditorState?.editor()

    /** 测试：Label 页 Java 模式的底层 Editor。 */
    internal fun labelJavaEditorForTest(index: Int): Editor? = labelPages[index]?.javaEditorForTest()

    /** 测试：模拟类型不匹配气泡的 Script 定位链接。 */
    internal fun revealScriptTypeMismatchForTest(issue: DebugCodeSkeletonValidator.Issue) =
        revealScriptTypeMismatch(issue)

    /** 测试：模拟类型不匹配气泡的 Label Java 定位链接。 */
    internal fun revealLabelTypeMismatchForTest(index: Int, issue: DebugCodeSkeletonValidator.Issue) =
        revealLabelTypeMismatch(index, issue)

    /** 测试：Script 编辑器背后的 PSI 文件；用于核对断点位置映射。 */
    internal fun scriptPsiFileForTest(): PsiFile? = scriptEditorState?.codeFile?.psiFile

    /** 测试：设置 Script 编辑器文本（需先打开 Script 页）。 */
    internal fun setScriptTextForTest(text: String) {
        scriptEditorState?.writeText(text)
    }

    /** 测试：按当前面板输入模拟执行前的断点源码映射激活。 */
    internal fun activateDebugCodeSourcesForTest() {
        val scriptSource = scriptSourceForExecute()
        val labelInputs = if (argumentMode == ArgumentMode.LABEL) collectLabelInputs() else null
        activateDebugCodeSources(scriptSource, labelInputs)
    }

    /** 测试：执行时实际提交的脚本源码快照（默认骨架未改且无断点为空）。 */
    internal fun scriptSourceForExecuteForTest(): String = scriptSourceForExecute()

    /**
     * 把调试源码位置切到 Lucky 面板里对应的内嵌编辑器。
     *
     * 用于断点命中强制定位和平台“跳转到源码”导航的兜底：
     *  - Script 源码切到 Script 标签页，Args Java 源码切到对应参数页的 Java 编辑器；
     *  - [line] 非空时把光标移到该行并滚动到可见区域；
     *  - [requestFocus] 为真时激活 Lucky 工具窗口并聚焦编辑器，不创建主编辑区标签。
     */
    internal fun revealDebugCodeSource(file: VirtualFile, requestFocus: Boolean, line: Int? = null) {
        if (disposed || project.isDisposed) {
            return
        }
        val reveal = reveal@{
            if (disposed || project.isDisposed) {
                return@reveal
            }
            LuckyDebugOpener.getInstance(project).reveal(this)
            val scriptState = scriptEditorState
            if (scriptState?.codeFile?.virtualFile === file) {
                openResultPage(DebugResultTabs.SCRIPT)
                ensureScriptEditor()
                val state = scriptEditorState ?: return@reveal
                focusDebugCodeEditor(state.editor(), state.component, state.document, line, requestFocus)
                if (requestFocus) {
                    scheduleDebugCodeEditorFocus(
                        { scriptEditorState?.editor() },
                        state.component,
                        state.document,
                        line
                    )
                }
                return@reveal
            }
            val index = labelCodeFiles.entries.firstOrNull { it.value.virtualFile === file }?.key
                ?: return@reveal
            if (argumentMode != ArgumentMode.LABEL) {
                val carried = captureArgumentValues()
                argumentMode = ArgumentMode.LABEL
                switchArgumentMode(carried)
            }
            labelPages[index]?.let { page ->
                if (page.mode != DebugLabelMode.JAVA) {
                    page.selectMode(DebugLabelMode.JAVA)
                }
            }
            selectParameterTab(index)
            val labelEditor = labelEditors[index]
            focusDebugCodeEditor(
                labelEditor?.currentEditor(true),
                labelEditor?.component,
                labelEditor?.document,
                line,
                requestFocus
            )
            if (requestFocus) {
                scheduleDebugCodeEditorFocus(
                    { labelEditors[index]?.currentEditor(false) },
                    labelEditor?.component,
                    labelEditor?.document,
                    line
                )
            }
        }
        if (ApplicationManager.getApplication().isDispatchThread) {
            reveal()
        } else {
            ApplicationManager.getApplication().invokeLater(reveal, ModalityState.nonModal())
        }
    }

    /** 把光标移到 [line] 并滚动到可见区域，需要时聚焦编辑器。 */
    private fun focusDebugCodeEditor(
        editor: Editor?,
        fallbackComponent: JComponent?,
        document: Document?,
        line: Int?,
        requestFocus: Boolean
    ) {
        if (editor == null || editor.isDisposed) {
            if (requestFocus) {
                fallbackComponent?.requestFocusInWindow()
            }
            return
        }
        if (line != null && document != null && line in 0 until document.lineCount) {
            editor.caretModel.moveToOffset(document.getLineStartOffset(line))
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        }
        if (requestFocus) {
            editor.contentComponent.requestFocusInWindow()
        }
    }

    /**
     * 类型不匹配气泡的链接动作：切到 Script 页，选中 handle 参数类型并滚动居中。
     */
    private fun revealScriptTypeMismatch(issue: DebugCodeSkeletonValidator.Issue) {
        openResultPage(DebugResultTabs.SCRIPT)
        ensureScriptEditor()
        applyMismatchSelection({ scriptEditorState?.editor() }, { scriptEditorState?.component }, issue)
        // 标签切换可能尚未完成布局：下一拍再选中一次，确保滚动可见
        ApplicationManager.getApplication().invokeLater({
            applyMismatchSelection({ scriptEditorState?.editor() }, { scriptEditorState?.component }, issue)
        }, ModalityState.nonModal())
    }

    /**
     * 类型不匹配气泡的链接动作：切到对应参数的 Label 页 Java 编辑器，
     * 选中 create() 返回类型并滚动居中；需要时先切回 Label 传参方式。
     */
    private fun revealLabelTypeMismatch(index: Int, issue: DebugCodeSkeletonValidator.Issue) {
        if (argumentMode != ArgumentMode.LABEL) {
            val carried = captureArgumentValues()
            argumentMode = ArgumentMode.LABEL
            switchArgumentMode(carried)
        }
        labelPages[index]?.let { page ->
            if (page.mode != DebugLabelMode.JAVA) {
                page.selectMode(DebugLabelMode.JAVA)
            }
        }
        selectParameterTab(index)
        applyMismatchSelection(
            { labelEditors[index]?.currentEditor(true) },
            { labelEditors[index]?.component },
            issue
        )
        ApplicationManager.getApplication().invokeLater({
            applyMismatchSelection(
                { labelEditors[index]?.currentEditor(false) },
                { labelEditors[index]?.component },
                issue
            )
        }, ModalityState.nonModal())
    }

    /** 在编辑器里选中不匹配的类型 token 并滚动到居中；编辑器未就绪时只聚焦容器组件。 */
    private fun applyMismatchSelection(
        editorProvider: () -> Editor?,
        fallbackProvider: () -> JComponent?,
        issue: DebugCodeSkeletonValidator.Issue
    ) {
        if (disposed || project.isDisposed) {
            return
        }
        val editor = editorProvider()
        if (editor == null || editor.isDisposed) {
            fallbackProvider()?.requestFocusInWindow()
            return
        }
        val length = editor.document.textLength
        val start = issue.startOffset.coerceIn(0, length)
        val end = issue.endOffset.coerceIn(start, length)
        if (end > start) {
            editor.selectionModel.setSelection(start, end)
            editor.caretModel.moveToOffset(end)
        } else {
            editor.caretModel.moveToOffset(start)
        }
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        editor.contentComponent.requestFocusInWindow()
    }

    /**
     * 工具窗口激活和组件显示可能稍后完成，下一拍再聚焦/滚动一次，
     * 避免被平台随后获得焦点的调试工具窗口抢走焦点。
     */
    private fun scheduleDebugCodeEditorFocus(
        editorProvider: () -> Editor?,
        fallbackComponent: JComponent?,
        document: Document?,
        line: Int?
    ) {
        ApplicationManager.getApplication().invokeLater({
            if (disposed || project.isDisposed) {
                return@invokeLater
            }
            focusDebugCodeEditor(editorProvider(), fallbackComponent, document, line, requestFocus = true)
        }, ModalityState.nonModal())
    }

    /** 测试：Script 重置按钮是否竖排在编辑器右上角。 */
    internal fun scriptToolbarOnRightForTest(): Boolean =
        (scriptPage.layout as? BorderLayout)?.getLayoutComponent(BorderLayout.EAST) === scriptToolbar.component &&
            scriptToolbar.component.isVisible

    /** 测试：点击 Script 重置按钮（右侧强制恢复模板）。 */
    internal fun resetScriptForTest() = restoreScriptTemplate()

    /** 测试：Script 工具栏上的帮助动作。 */
    internal fun scriptHelpActionForTest(): AnAction = scriptHelpAction

    /** 测试：某个参数 Java 工具栏上的帮助动作。 */
    internal fun labelJavaHelpActionForTest(index: Int): AnAction? =
        labelPages[index]?.javaHelpActionForTest()

    private fun buildLayout() {
        // 头部两行：上方标题行（类名 + 收起按钮），下方方法展示胶囊（执行/更多）
        val header = JPanel(BorderLayout()).apply {
            add(titleRow, BorderLayout.NORTH)
            add(addressPanel, BorderLayout.CENTER)
            border = contentLeftBorder(JBUI.scale(4), JBUI.scale(2), JBUI.scale(6))
        }
        headerPanel = header

        // 头部方法展示区独占顶部一整行；下方 Args 标签行横跨整行，使第一个
        // 参数标签贴在左侧缩进处；标签行下面左侧是竖排图标栏、右侧是内容区，
        // Result / Script / Logs 作为标签页追加在参数标签之后
        val bodyPanel = JPanel(BorderLayout()).apply {
            add(argumentsPanel, BorderLayout.CENTER)
        }
        rootPanel.add(header, BorderLayout.NORTH)
        rootPanel.add(bodyPanel, BorderLayout.CENTER)
    }

    /**
     * 打开结果页：在 Args 标签行追加（或切到）对应标签页并切换内容区；
     * 首次打开 Script 时创建脚本编辑器。
     */
    private fun openResultPage(index: Int) {
        if (disposed) {
            return
        }
        tabs.open(index)
        if (index == DebugResultTabs.SCRIPT) {
            ensureScriptEditor()
        }
        refreshBodyContent()
    }

    /** 结果标签页状态变化：创建 Script 编辑器并同步内容卡片与标签选中态。 */
    private fun onResultTabStateChanged() {
        if (disposed) {
            return
        }
        if (isUnifiedMode()) {
            syncSelectedArgsPageFromTabs()
        }
        if (tabs.selectedIndex == DebugResultTabs.SCRIPT) {
            ensureScriptEditor()
        }
        refreshBodyContent()
        refreshArgsTabSelection()
        syncResultHeaderTopGap()
        // 分屏结构 / 已开页 / 选中页变化都经过这里，通知导航层去抖持久化
        onLayoutChanged?.invoke()
    }

    /** 是否已进入统一分屏分组模式：Args 页面与结果页共享 IDEA 风格分组树。 */
    private fun isUnifiedMode(): Boolean = unifiedMode && tabs.hasPaneLayout()

    private fun argsParamPageId(index: Int): Int = ARGS_PARAM_PAGE_BASE + index

    private fun isArgsPageId(id: Int): Boolean =
        id == ARGS_EDITOR_PAGE_ID || id >= ARGS_PARAM_PAGE_BASE

    private fun ensureArgsEditorHeader(): ParameterTab {
        argsEditorHeader?.let { return it }
        val header = ParameterTab(
            label = "Args",
            font = editorFont(),
            onSelect = { onArgsEditorHeaderSelected() }
        ).apply {
            modeIcon = ArgsTabIcon
            toolTipText = "Edit arguments"
        }
        argsEditorHeader = header
        return header
    }

    private fun onArgsEditorHeaderSelected() {
        if (isUnifiedMode()) {
            tabs.selectPage(ARGS_EDITOR_PAGE_ID)
        } else {
            tabs.selectArgs()
        }
    }

    /** 传统单页布局 Args 行中可见标签对应的统一页面 id 与组件顺序。 */
    private fun legacyVisiblePages(): List<Pair<JComponent, Int>> {
        val entries = ArrayList<Pair<JComponent, Int>>()
        for (component in labelTabBar.components) {
            if (!component.isVisible || component !is JComponent) continue
            val id = legacyPageIdOf(component) ?: continue
            entries += component to id
        }
        return entries
    }

    private fun legacyPageIdOf(component: JComponent): Int? {
        if (component === argsTab) return ARGS_EDITOR_PAGE_ID
        val paramIndex = labelTabs.entries.firstOrNull { it.value === component }?.key
        if (paramIndex != null) return argsParamPageId(paramIndex)
        val resultIndex = tabs.headerTabs.indexOf(component)
        return resultIndex.takeIf { it >= 0 && tabs.isOpened(it) }
    }

    private fun legacyActivePageId(): Int {
        val selected = tabs.selectedIndex
        if (selected in 0..2) return selected
        if (argumentMode == ArgumentMode.LABEL) {
            selectedLabelIndex?.takeIf { labelTabs.containsKey(it) }?.let { return argsParamPageId(it) }
            labelTabs.keys.firstOrNull()?.let { return argsParamPageId(it) }
        }
        return ARGS_EDITOR_PAGE_ID
    }

    /** 把当前参数模式的 Args 页面注册进统一分屏树。 */
    private fun ensureUnifiedArgsPagesForMode() {
        if (argumentMode == ArgumentMode.LABEL) {
            for (parameter in target.parameters) {
                val header = labelTabs[parameter.index] ?: continue
                val page = ensureLabelPage(parameter)
                tabs.registerExtraPage(argsParamPageId(parameter.index), page.component, header)
            }
        } else {
            val header = ensureArgsEditorHeader()
            val card = when (argumentMode) {
                ArgumentMode.FORM -> CARD_FORM
                ArgumentMode.JSON -> CARD_JSON
                ArgumentMode.LABEL -> CARD_LABEL
            }
            (argumentCards.layout as CardLayout).show(argumentCards, card)
            argumentCards.isVisible = true
            tabs.registerExtraPage(ARGS_EDITOR_PAGE_ID, argumentCards, header)
        }
    }

    /**
     * 进入统一分屏模式的面板侧公共处理：切统一模式、隐藏传统 Args 标签行、
     * 把左侧竖排工具栏收进首个窗格，让下方/右侧窗格占满整行不留白。
     *
     * 拖出分屏（[enterUnifiedSplit]）与会话恢复重建分屏共用，保证两条路径
     * 进入的面板状态完全同构；窗格便签宿主（paneHeadersHost）的显隐交给
     * 树建立后的状态回调链里 syncArgsTabPlacement 统一决定。
     */
    private fun applyUnifiedChrome() {
        unifiedMode = true
        labelTabBar.isVisible = false
        contentRow.remove(tabs.tabStrip)
        tabs.setFirstPaneSidebar(tabs.tabStrip)
    }

    /** 首次从 Args 行任意标签拖出分屏：把所有当前页面收进统一分组树。 */
    private fun enterUnifiedSplit(
        sourcePage: Int,
        side: ResultSplitSide,
        legacyEntries: List<Pair<JComponent, Int>>
    ): Boolean {
        val orderedIds = legacyEntries.map { it.second }.distinct()
        if (sourcePage !in orderedIds) return false
        ensureUnifiedArgsPagesForMode()
        val activeId = legacyActivePageId()
        applyUnifiedChrome()
        val remainingIds = orderedIds.filter { it != sourcePage }
        val sourceIndex = orderedIds.indexOf(sourcePage)
        val neighbor = orderedIds.getOrNull(sourceIndex + 1) ?: orderedIds.getOrNull(sourceIndex - 1)
        val targetActive = if (activeId != sourcePage && activeId in remainingIds) {
            activeId
        } else {
            neighbor?.takeIf { it in remainingIds } ?: remainingIds.firstOrNull() ?: orderedIds.first()
        }
        return tabs.startUnifiedSplit(orderedIds, sourcePage, side, targetActive)
    }

    /**
     * 当前面板布局的持久化快照；导航层在会话写入时拉取。
     *
     * 定位字段与布局字段一起导出，分割比例由 [DebugResultTabs.serializeLayout]
     * 经 [ResultSplitNode.toPersistedPane] 读取分割器实时值。
     */
    internal fun debugLayoutSnapshot(): DebugSessionStore.PersistedDebugTab =
        DebugSessionStore.PersistedDebugTab().apply {
            moduleName = target.moduleName
            className = target.className
            methodName = target.methodName
            parameterTypes = target.parameterTypes.toMutableList()
            // bean 模式的目标恢复后仍按容器单例重建（P4）
            beanName = target.beanName
            unifiedMode = isUnifiedMode()
            selectedPage = tabs.selectedIndex
            openedPages = tabs.openedPageIds().toMutableList()
            layout = tabs.serializeLayout()
        }

    /**
     * 会话恢复：按快照重开结果页并重建统一分屏树。
     *
     * 必须在 init 末尾（restoreArguments 已确定 argumentMode）调用。
     * 页 id 白名单过滤掉失效项（删掉的参数、与当前模式不符的 Args 页）；
     * 净化后凑不出真正分屏（少于两块窗格）时放弃统一模式，只保留已开标签
     * 与选中页，与从未分屏的传统布局一致。
     */
    private fun restoreDebugLayout(snapshot: DebugSessionStore.PersistedDebugTab?) {
        if (disposed || snapshot == null) {
            return
        }
        val validPages = validPageIdsForRestore()
        tabs.restoreOpenedPages(snapshot.openedPages.filter { it in validPages })
        val root = snapshot.layout?.toSplitNodeOrNull(validPages)
            ?.takeIf { it.leaves().size >= 2 }
        if (root != null) {
            // 与 enterUnifiedSplit 同序：先注册 Args 额外页，再收工具栏，最后建树
            ensureUnifiedArgsPagesForMode()
            applyUnifiedChrome()
            tabs.restoreUnifiedLayout(root, snapshot.selectedPage.takeIf { it >= 0 })
            return
        }
        // 降级路径：选中原是某已打开的结果页时切到它，否则打开第一个已开页
        val restorePage = snapshot.selectedPage
            .takeIf { it in 0..2 && it in snapshot.openedPages }
            ?: snapshot.openedPages.firstOrNull { it in 0..2 }
        if (restorePage != null) {
            tabs.open(restorePage)
        }
    }

    /** 恢复时可用的页 id 白名单：三个结果页 + 当前参数模式的 Args 页。 */
    private fun validPageIdsForRestore(): Set<Int> = buildSet {
        add(DebugResultTabs.RESULT)
        add(DebugResultTabs.SCRIPT)
        add(DebugResultTabs.LOGS)
        when (argumentMode) {
            ArgumentMode.FORM, ArgumentMode.JSON -> add(ARGS_EDITOR_PAGE_ID)
            ArgumentMode.LABEL -> target.parameters.forEach { add(argsParamPageId(it.index)) }
        }
    }

    /** 参数模式切换后把统一分组树里的 Args 页面替换为新模式的页面集合。 */
    private fun reconfigureUnifiedArgsPages() {
        if (!isUnifiedMode()) return
        val oldIds = tabs.extraPageIds().toSet()
        val newIds: List<Int>
        if (argumentMode == ArgumentMode.LABEL) {
            val orderedParams = labelTabBar.components.mapNotNull { component ->
                labelTabs.entries.firstOrNull { it.value === component }?.key
            }.ifEmpty { target.parameters.map { it.index } }.distinct()
            newIds = orderedParams.map { argsParamPageId(it) }
            for (paramIndex in orderedParams) {
                val parameter = target.parameters.firstOrNull { it.index == paramIndex } ?: continue
                val header = labelTabs[paramIndex] ?: continue
                val page = ensureLabelPage(parameter)
                tabs.registerExtraPage(argsParamPageId(paramIndex), page.component, header)
            }
        } else {
            newIds = listOf(ARGS_EDITOR_PAGE_ID)
            val card = when (argumentMode) {
                ArgumentMode.FORM -> CARD_FORM
                ArgumentMode.JSON -> CARD_JSON
                ArgumentMode.LABEL -> CARD_LABEL
            }
            (argumentCards.layout as CardLayout).show(argumentCards, card)
            argumentCards.isVisible = true
            if (!tabs.isExtraPage(ARGS_EDITOR_PAGE_ID)) {
                val header = ensureArgsEditorHeader()
                tabs.registerExtraPage(ARGS_EDITOR_PAGE_ID, argumentCards, header)
            }
            argumentCards.revalidate()
            argumentCards.repaint()
        }
        val newSet = newIds.toSet()
        if (oldIds != newSet) {
            val selectedNew = when {
                isArgsPageId(tabs.selectedIndex) -> when {
                    argumentMode == ArgumentMode.LABEL -> {
                        selectedLabelIndex?.takeIf { labelTabs.containsKey(it) }
                            ?.let { argsParamPageId(it) }
                            ?: newIds.firstOrNull()
                    }
                    else -> ARGS_EDITOR_PAGE_ID
                }
                tabs.selectedIndex >= 0 -> tabs.selectedIndex
                else -> newIds.firstOrNull()
            }
            tabs.replaceExtraPages(oldIds, newIds, selectedNew)
            (oldIds - newSet).forEach { tabs.unregisterExtraPage(it) }
        }
        if (argumentMode == ArgumentMode.LABEL) {
            val current = selectedLabelIndex?.takeIf { labelTabs.containsKey(it) }
                ?: labelTabs.keys.firstOrNull()
            if (current != null) {
                selectedLabelIndex = current
                showLabelEditor(current)
            }
        } else {
            syncArgumentModeCombo()
        }
        syncArgsTabPlacement()
    }

    /** 统一模式下根据当前选中页面同步 Args 编辑内容/当前参数。 */
    private fun syncSelectedArgsPageFromTabs() {
        val selected = tabs.selectedIndex
        if (selected >= ARGS_PARAM_PAGE_BASE) {
            val index = selected - ARGS_PARAM_PAGE_BASE
            if (labelTabs.containsKey(index)) {
                selectedLabelIndex = index
                showLabelEditor(index)
            }
        } else if (selected == ARGS_EDITOR_PAGE_ID) {
            val card = when (argumentMode) {
                ArgumentMode.FORM -> CARD_FORM
                ArgumentMode.JSON -> CARD_JSON
                ArgumentMode.LABEL -> CARD_LABEL
            }
            (argumentCards.layout as CardLayout).show(argumentCards, card)
            argumentCards.isVisible = true
            syncArgumentModeCombo()
            argumentCards.revalidate()
            argumentCards.repaint()
        }
    }

    /** 内容区在 Args 参数编辑与 Result/Script/Logs 页之间切换。 */
    private fun refreshBodyContent() {
        if (isUnifiedMode()) {
            (bodyCards.layout as CardLayout).show(bodyCards, CARD_RESULT_PAGES)
            tabs.content.isVisible = true
            syncArgsTabPlacement()
            argsHeader.revalidate()
            tabs.content.revalidate()
            bodyCards.revalidate()
            bodyCards.repaint()
            return
        }
        val resultActive = tabs.hasSelection
        (bodyCards.layout as CardLayout).show(
            bodyCards,
            if (resultActive) CARD_RESULT_PAGES else CARD_ARGUMENTS
        )
        argumentCards.isVisible = !resultActive
        tabs.content.isVisible = resultActive
        paneHeadersHost.isVisible = false
        labelTabBar.isVisible = true
        syncArgsTabPlacement()
        bodyCards.revalidate()
        bodyCards.repaint()
    }

    /**
     * 同步 Args 行便签条状态：Args 行与左侧工具栏位置始终固定。
     * 统一上下分屏模式下 Args 行托管首个窗格便签栏（含 Args 参数页与结果页），
     * 左右分屏时改由每个窗格自绘便签栏（两个标签组才能同高），Args 行整行隐藏；
     * 传统单页模式仍使用原有 labelTabBar。
     */
    private fun syncArgsTabPlacement() {
        val hostedPaneHeaders = isUnifiedMode() && tabs.hostsFirstPaneHeaderExternally()
        argsHeader.isVisible = !isUnifiedMode() || hostedPaneHeaders
        if (isUnifiedMode()) {
            labelTabBar.isVisible = false
            paneHeadersHost.isVisible = hostedPaneHeaders
        } else {
            labelTabBar.isVisible = true
            paneHeadersHost.isVisible = false
            labelTabBar.border = JBUI.Borders.emptyLeft(-JBUI.scale(6))
        }
        labelTabBar.revalidate()
        paneHeadersHost.revalidate()
        argsTabsRow.revalidate()
        argsHeader.revalidate()
        argumentsPanel.revalidate()
        argumentsPanel.repaint()
    }

    /** 同步 Args 标签行选中态：统一分屏时由各窗格便签自行维护选中态。 */
    private fun refreshArgsTabSelection() {
        if (isUnifiedMode()) {
            tabs.refreshSelectionVisuals()
            return
        }
        val argsActive = !tabs.hasSelection
        if (argumentMode == ArgumentMode.LABEL) {
            labelTabs.forEach { (index, tab) ->
                tab.isSelected = argsActive && index == selectedLabelIndex
            }
            argsTab.isSelected = false
        } else {
            argsTab.isSelected = argsActive
        }
        tabs.refreshSelectionVisuals()
        labelTabBar.revalidate()
        labelTabBar.repaint()
    }

    /** 点击传统 Args 胶囊：切回 Args 参数页。 */
    private fun onArgsTabClicked() {
        tabs.selectArgs()
    }

    /**
     * 把方法展示胶囊、Args 标题与 Result/Logs 标签页的左边缘统一到 [inset]。
     *
     * [inset] 是导航栏按 Method 标签页实测的左缩进（设备像素）；重复传入相同值
     * 直接返回，面板尚未构建完成时只记录，构建时按记录的缩进初始化。
     */
    internal fun alignContentLeftTo(inset: Int) {
        if (inset == appliedLeftInset) {
            return
        }
        appliedLeftInset = inset
        headerPanel?.border = contentLeftBorder(JBUI.scale(4), JBUI.scale(2), JBUI.scale(6))
        // Args 行右侧不留白，仍占据整个内容区宽度
        argsHeader.border = contentLeftBorder(JBUI.scale(4), JBUI.scale(2), 0)
        tabs.setLeftInset(assignedLeftInset())
        // 左右分屏后首个窗格便签栏的左缩进同步对齐，分屏前后 Args 便签不跳位
        tabs.setPaneHeaderLeftInset(assignedLeftInset())
        syncResultHeaderTopGap()
        rootPanel.revalidate()
        rootPanel.repaint()
    }

    /**
     * 下移结果区顶栏，使元信息行（SUCCESS 徽章那一行）的底部边框与左侧竖排
     * 入口条里参数模式下拉与 Result 图标之间的分隔线处于同一水平线。
     *
     * 用布局完成后的真实坐标测量（两者都换算到面板 rootPanel 坐标系），
     * 避免依赖 preferredSize 在未布局时返回 0；metaPanel 尺寸稳定后会通过
     * [DebugResultView.onHeaderAlignRequested] 再次触发本方法。
     */
    private fun syncResultHeaderTopGap() {
        if (disposed) {
            return
        }
        val separator = tabs.leadingSeparatorComponent() ?: return
        val meta = resultView.metaPanelComponent()
        // 尚未布局完成（未显示或高度为 0）时跳过，等布局回调后再对齐
        if (!separator.isShowing || !meta.isShowing || separator.height == 0 || meta.height == 0) {
            return
        }
        // 分隔线画在组件垂直中心；换算到 rootPanel 坐标
        val sepY = SwingUtilities.convertPoint(separator, 0, separator.height / 2, rootPanel).y
        // metaPanel 底边当前位置（已含现有顶栏上边距）
        val metaTopY = SwingUtilities.convertPoint(meta, 0, 0, rootPanel).y
        val delta = sepY - (metaTopY + meta.height)
        if (delta == 0) {
            return
        }
        resultView.setHeaderTopGap((resultView.currentHeaderTopGap() + delta).coerceAtLeast(0))
    }

    /** 已对齐时取实测缩进，否则沿用原来的固定缩进（设备像素）。 */
    private fun assignedLeftInset(): Int =
        if (appliedLeftInset >= 0) appliedLeftInset else JBUI.scale(DEFAULT_CONTENT_LEFT_INSET)

    /** 内容区边框：上/下/右用给定的设备像素，左侧统一对齐到当前缩进。 */
    private fun contentLeftBorder(top: Int, bottom: Int, right: Int): EmptyBorder =
        EmptyBorder(Insets(top, assignedLeftInset(), bottom, right))

    /** 两行 tooltip：状态提示（可选）+ 路径与方法名 + 模块与签名；尖括号必须转义。 */
    private fun targetTooltip(): String {
        val name = StringUtil.escapeXmlEntities(target.displayName)
        val module = StringUtil.escapeXmlEntities(target.moduleName)
        val signature = StringUtil.escapeXmlEntities(target.signature)
        val hint = panelHint?.let { StringUtil.escapeXmlEntities(it) }
        // 路径可能被窄面板裁剪，tooltip 补全；未解析出路径时与方法名相同，不重复
        val url = StringUtil.escapeXmlEntities(urlText).takeIf { it != name }
        val head = if (url == null) "<b>$name</b>" else "<b>$url</b><br/>$name"
        return if (hint.isNullOrBlank()) {
            "<html>$head<br/>$module · $signature</html>"
        } else {
            "<html><b>$hint</b><br/>$head<br/>$module · $signature</html>"
        }
    }

    /** 下拉候选项文案：带上参数类型，区分同一方法名的重载。 */
    private fun menuLabelOf(option: DebugTarget): String {
        val parameters = option.parameters.joinToString(", ") { it.simpleTypeName }
        return "${option.className.substringAfterLast('.')}#${option.methodName}($parameters)"
    }

    /** 下拉选择同组件的其它接口方法：交给导航栏重建面板，容器状态保持不变。 */
    private fun showTargetPopup() {
        if (targets.isEmpty() || busy || !targetMenuButton.isEnabled) {
            return
        }
        val labels = targets.map(::menuLabelOf)
        // 选项字体与输入框里的方法路径完全一致；不设标题，列表直接从输入框下方展开
        val itemFont = urlLabel.font
        JBPopupFactory.getInstance()
            .createPopupChooserBuilder(labels)
            .setRenderer(object : DefaultListCellRenderer() {
                override fun getListCellRendererComponent(
                    list: JList<*>?,
                    value: Any?,
                    index: Int,
                    isSelected: Boolean,
                    cellHasFocus: Boolean
                ): Component {
                    val label = super.getListCellRendererComponent(
                        list, value, index, isSelected, cellHasFocus
                    ) as JLabel
                    label.font = itemFont
                    return label
                }
            })
            .setItemChosenCallback { chosen ->
                val index = labels.indexOf(chosen)
                if (index >= 0 && targets[index] != target) {
                    onSwitchTarget?.invoke(targets[index])
                }
            }
            .createPopup()
            .showUnderneathOf(addressPanel)
    }

    /**
     * 头部「更多」菜单。
     *
     * 用平台 ActionPopupMenu 渲染原生勾选项：菜单项的布局、勾选标记与
     * 悬停高亮都由平台绘制，自绘菜单项会和 IDE 其它菜单风格不一致。
     * 参数编辑模式已改到 Args 行右侧的下拉框，不再进入本菜单。
     */
    private fun showMorePopup() {
        val hints = mapOf(METHOD_PATH_OPTION to METHOD_PATH_OPTION_HINT)
        val group = DefaultActionGroup().apply {
            add(
                toggleAction(
                    text = METHOD_PATH_OPTION,
                    description = METHOD_PATH_OPTION_HINT,
                    selectedState = { settings.isDebugHeaderShowsMethodPath },
                    enabledState = { true }
                ) { selected ->
                    setHeaderShowsMethodPath(selected)
                }
            )
        }
        val menu = ActionManager.getInstance()
            .createActionPopupMenu("LuckyHttpClient.DebugPanel", group)
            .apply { setTargetComponent(moreButton) }
            .component
        menu.addPopupMenuListener(object : PopupMenuListener {
            override fun popupMenuWillBecomeVisible(e: PopupMenuEvent) = Unit

            override fun popupMenuWillBecomeInvisible(e: PopupMenuEvent) = detachMenuHints(menu)

            override fun popupMenuCanceled(e: PopupMenuEvent) = detachMenuHints(menu)
        })
        menu.show(moreButton, 0, moreButton.height)
        // 平台菜单项只把描述送到状态栏，而且要到显示时才创建；
        // 等当前事件处理完再补上气泡 tooltip。
        SwingUtilities.invokeLater { attachMenuHints(menu, hints) }
    }

    /** 按标题给菜单项配悬停提示；菜单项由平台按动作创建。 */
    private fun attachMenuHints(menu: JPopupMenu, hints: Map<String, String>) {
        menu.components.filterIsInstance<JMenuItem>().forEach { item ->
            val hint = hints[item.text] ?: return@forEach
            item.toolTipText = hint
            ToolTipManager.sharedInstance().registerComponent(item)
        }
    }

    /** 菜单关闭后注销，避免 ToolTipManager 持有已销毁的菜单项。 */
    private fun detachMenuHints(menu: JPopupMenu) {
        menu.components.filterIsInstance<JMenuItem>().forEach {
            ToolTipManager.sharedInstance().unregisterComponent(it)
        }
    }

    /** 菜单勾选项：选中态与可用性由调用方提供的读取器决定（隐藏复选框或持久化设置）。 */
    private fun toggleAction(
        text: String,
        description: String,
        selectedState: () -> Boolean,
        enabledState: () -> Boolean,
        applyState: (Boolean) -> Unit
    ): AnAction = object : ToggleAction(text, description, null) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(e: AnActionEvent): Boolean = selectedState()

        override fun setSelected(e: AnActionEvent, state: Boolean) = applyState(state)

        override fun update(e: AnActionEvent) {
            super.update(e)
            e.presentation.isEnabled = enabledState()
        }
    }

    /**
     * 参数表单。
     *
     * 每个顶层参数一行参数名标题（如 `request`，不再带 `$0` 索引），
     * 可解析对象在标题下缩进展开字段（字段名不带参数前缀），
     * 标量/容器参数直接把分组行当作输入行；字体与 Result/Logs 的编辑器一致。
     */
    private fun buildParameterRows() {
        parameterPanel.removeAll()
        inputFields.clear()
        formErrorUis.clear()
        inputDescriptions.clear()
        filePickerPaths.clear()
        groupLabels.clear()
        groupRows.clear()
        groupHeaders.clear()
        parameterPageRows.clear()
        if (target.parameters.isEmpty()) {
            parameterPanel.add(JBLabel("No arguments").apply { font = editorFont() })
            return
        }
        var row = 0
        for (parameter in target.parameters) {
            row = addParameterGroup(parameter, row)
        }
        parameterPanel.add(
            JPanel(),
            GridBagConstraints().apply {
                gridx = 0
                gridy = row
                gridwidth = 4
                weighty = 1.0
                fill = GridBagConstraints.BOTH
            }
        )
    }

    /** 顶层参数分组：对象展开为可折叠的缩进字段行，其它类型一行输入。 */
    private fun addParameterGroup(parameter: DebugParameter, row: Int): Int {
        val key = rootPathOf(parameter)
        val title = groupTitle(parameter)
        groupLabels.add(title)
        // 该参数在 Label 模式下的全部行：分组标题 + 字段行/叶子行
        val pageRows = mutableListOf<Component>()
        parameterPageRows[parameter.index] = pageRows
        if (parameter.kind == DebugParameterKind.OBJECT && parameter.fields.isNotEmpty()) {
            val header = groupHeader(parameter, title)
            groupHeaders[parameter.index] = header
            pageRows.add(header)
            parameterPanel.add(
                header,
                GridBagConstraints().apply {
                    gridx = 0
                    gridy = row
                    gridwidth = 4
                    weightx = 1.0
                    fill = GridBagConstraints.HORIZONTAL
                    anchor = GridBagConstraints.WEST
                    insets = Insets(6, 2, 2, 4)
                }
            )
            val rows = mutableListOf<Component>()
            var next = row + 1
            for (field in parameter.fields) {
                next = addFieldRow(field, joinPath(key, field.name), field.name, 1, next, rows)
            }
            groupRows[parameter.index] = rows
            pageRows.addAll(rows)
            // 重建表单（例如切换 JSON 再切回）时恢复上一次的折叠状态
            setGroupCollapsed(parameter, parameter.index in collapsedGroups)
            return next
        }
        // 标量、列表、Map、无法展开的对象：分组标题与输入行合并
        addLeafRow(parameter, key, title, 0, row, pageRows)
        return row + 1
    }

    /** 可折叠的分组标题；点击箭头或标题切换字段行。 */
    private fun groupHeader(parameter: DebugParameter, title: String): JBLabel =
        JBLabel(title).apply {
            icon = groupIcon(parameter.index in collapsedGroups)
            font = editorFont().deriveFont(Font.BOLD)
            toolTipText = fieldTooltip(parameter)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(e)) {
                        setGroupCollapsed(parameter, parameter.index !in collapsedGroups)
                    }
                }
            })
        }

    private fun groupIcon(collapsed: Boolean): Icon =
        if (collapsed) AllIcons.General.ArrowRight else AllIcons.General.ArrowDown

    /** 折叠只切换字段行可见性；已填的值保留，提交时仍会带上。 */
    private fun setGroupCollapsed(parameter: DebugParameter, collapsed: Boolean) {
        if (parameter.index !in groupRows) {
            return
        }
        if (collapsed) {
            collapsedGroups.add(parameter.index)
        } else {
            collapsedGroups.remove(parameter.index)
        }
        groupHeaders[parameter.index]?.icon = groupIcon(collapsed)
        applyParameterRowVisibility()
    }

    /**
     * 刷新表单参数行可见性。
     *
     * 表单只按对象分组的折叠状态隐藏字段行；Label 模式展示的是独立的
     * 代码编辑器，整张表单卡片不可见，无需再按参数过滤行。
     */
    private fun applyParameterRowVisibility() {
        if (parameterPageRows.isEmpty()) {
            return
        }
        for ((index, rows) in parameterPageRows) {
            val fieldRows = groupRows[index]
            val collapsed = index in collapsedGroups
            for (row in rows) {
                row.isVisible = !(collapsed && fieldRows != null && row in fieldRows)
            }
        }
        parameterPanel.revalidate()
        parameterPanel.repaint()
    }

    /** 对象字段行；嵌套对象继续展开，字段名只保留相对路径。 */
    private fun addFieldRow(
        parameter: DebugParameter,
        key: String,
        label: String,
        depth: Int,
        row: Int,
        rows: MutableList<Component>
    ): Int {
        if (parameter.kind == DebugParameterKind.OBJECT && parameter.fields.isNotEmpty()) {
            var next = row
            for (field in parameter.fields) {
                next = addFieldRow(
                    field,
                    joinPath(key, field.name),
                    joinPath(label, field.name),
                    depth + 1,
                    next,
                    rows
                )
            }
            return next
        }
        addLeafRow(parameter, key, label, depth, row, rows)
        return row + 1
    }

    /** 叶子输入行：名称、类型、输入控件、注释（截断，悬停看全文）。 */
    private fun addLeafRow(
        parameter: DebugParameter,
        key: String,
        label: String,
        depth: Int,
        row: Int,
        rows: MutableList<Component>?
    ) {
        val input = inputFor(parameter)
        applyInputFont(input.component)
        inputFields[key] = input
        if (parameter.kind == DebugParameterKind.FILE || parameter.kind == DebugParameterKind.BYTES) {
            filePickerPaths.add(key)
        }
        // 输入框下方留一条错误提示位；出错时只切换可见性，不重建表单
        val errorLabel = JBLabel().apply {
            isOpaque = false
            isVisible = false
            foreground = VALIDATION_ERROR_RED
            font = VALIDATION_ERROR_FONT
            border = JBUI.Borders.empty(1, 2, 2, 2)
        }
        val holder = JPanel(BorderLayout(0, JBUI.scale(1))).apply {
            isOpaque = false
            add(input.component, BorderLayout.CENTER)
            add(errorLabel, BorderLayout.SOUTH)
        }
        formErrorUis[key] = FormErrorUi(
            input.component,
            errorLabel,
            ErrorHighlight(errorTargetOf(input.component))
        )
        installInputValidation(key, input)
        val nameLabel = JBLabel(label).apply {
            font = editorFont()
            border = JBUI.Borders.emptyLeft(JBUI.scale(FIELD_INDENT) * depth)
            toolTipText = fieldTooltip(parameter)
        }
        val typeLabel = JBLabel(typeHint(parameter)).apply {
            font = editorFont().deriveFont((editorFont().size2D - 1f).coerceAtLeast(11f))
            foreground = UIUtil.getLabelDisabledForeground()
            toolTipText = parameter.displayTypeName
        }
        val description = descriptionLabel(parameter.description)
        description?.let { inputDescriptions[key] = it.toolTipText.orEmpty() }

        parameterPanel.add(nameLabel, labelConstraints(row))
        parameterPanel.add(
            typeLabel,
            GridBagConstraints().apply {
                gridx = 1
                gridy = row
                weightx = 0.0
                anchor = GridBagConstraints.WEST
                insets = Insets(3, 0, 3, 8)
            }
        )
        parameterPanel.add(
            holder,
            GridBagConstraints().apply {
                gridx = 2
                gridy = row
                weightx = 1.0
                fill = GridBagConstraints.HORIZONTAL
                insets = Insets(3, 0, 3, 8)
            }
        )
        rows?.add(nameLabel)
        rows?.add(typeLabel)
        rows?.add(holder)
        if (description != null) {
            parameterPanel.add(
                description,
                GridBagConstraints().apply {
                    gridx = 3
                    gridy = row
                    weightx = 0.0
                    anchor = GridBagConstraints.WEST
                    insets = Insets(3, 0, 3, 4)
                }
            )
            rows?.add(description)
        }
    }

    /** 参数标题：只显示参数名，不再带 `$0(...)` 索引。 */
    private fun groupTitle(parameter: DebugParameter): String = parameter.name

    /**
     * 表单根路径。
     *
     * 只有一个可展开对象参数时省略参数名前缀，表单直接以字段名（点路径）展示；
     * 多参数时保留参数名，避免不同对象的同名字段互相覆盖。
     */
    private fun rootPathOf(parameter: DebugParameter): String =
        if (target.parameters.size == 1 &&
            parameter.kind == DebugParameterKind.OBJECT &&
            parameter.fields.isNotEmpty()
        ) {
            ""
        } else {
            parameter.name
        }

    private fun joinPath(prefix: String, name: String): String =
        if (prefix.isEmpty()) name else "$prefix.$name"

    private fun labelConstraints(row: Int) = GridBagConstraints().apply {
        gridx = 0
        gridy = row
        weightx = 0.0
        anchor = GridBagConstraints.WEST
        insets = Insets(3, 4, 3, 8)
    }

    private fun descriptionLabel(description: String?): JBLabel? {
        val text = description
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        // 按代码点截断，避免把代理对（emoji 等）拆成半个字符
        val tooLong = text.codePointCount(0, text.length) > DESCRIPTION_PREVIEW_LENGTH
        val shown = if (tooLong) {
            text.substring(0, text.offsetByCodePoints(0, DESCRIPTION_PREVIEW_LENGTH)) + "…"
        } else {
            text
        }
        return JBLabel(shown).apply {
            font = font.deriveFont(font.size2D - 1f)
            foreground = UIUtil.getLabelDisabledForeground()
            toolTipText = text
        }
    }

    /**
     * 给表单控件挂实时校验：文本框按文档变化、下拉框按选择变化。
     *
     * 程序化写回（模式切换恢复表单值）同样会触发文档事件，
     * 因此切模式后也能立刻看到类型/约束错误。
     */
    private fun installInputValidation(key: String, input: ValueInput) {
        findTextComponent(input.component)?.document?.addDocumentListener(
            object : DocumentAdapter() {
                override fun textChanged(e: SwingDocumentEvent) {
                    validateFormField(key)
                    // Form 输入实时写入项目存储，重启 IDE 后按方法恢复
                    persistArguments()
                }
            }
        )
        findCombo(input.component)?.addItemListener {
            validateFormField(key)
            persistArguments()
        }
    }

    /** 深度查找控件里的文本组件：输入框可能被滚动面板/按钮面板包裹。 */
    private fun findTextComponent(component: Component): JTextComponent? = when (component) {
        is JTextComponent -> component
        is JScrollPane -> component.viewport?.view?.let(::findTextComponent)
        is Container -> component.components.firstNotNullOfOrNull(::findTextComponent)
        else -> null
    }

    /** 深度查找控件里的下拉框；没有时返回 null。 */
    private fun findCombo(component: Component): JComboBox<*>? = when (component) {
        is JComboBox<*> -> component
        is Container -> component.components.firstNotNullOfOrNull(::findCombo)
        else -> null
    }

    private fun validateFormField(key: String) {
        val input = inputFields[key] ?: return
        showFormError(key, DebugParameterValidator.validateText(input.read(), input.parameter))
    }

    /** 视觉上承载边框的输入控件：滚动面板优先，其次下拉框/文本框。 */
    private fun errorTargetOf(component: JComponent): JComponent {
        findScrollPane(component)?.let { return it }
        findCombo(component)?.let { return it }
        findTextComponent(component)?.let { return it }
        return component
    }

    /** 深度查找滚动面板：容器输入（List/Map/对象/字节）的可见边框在外层滚动面板上。 */
    private fun findScrollPane(component: Component): JScrollPane? = when (component) {
        is JScrollPane -> component
        is Container -> component.components.firstNotNullOfOrNull(::findScrollPane)
        else -> null
    }

    /** 显示/清除单个表单字段的错误：输入框描边变红，下方显示错误描述。 */
    private fun showFormError(key: String, message: String?) {
        val ui = formErrorUis[key] ?: return
        if (message.isNullOrEmpty()) {
            if (!ui.showing) {
                return
            }
            ui.showing = false
            ui.highlight.set(false)
            ui.errorLabel.isVisible = false
        } else {
            if (!ui.showing) {
                ui.showing = true
                ui.highlight.set(true)
            }
            if (ui.errorLabel.text != message) {
                ui.errorLabel.text = message
            }
            ui.errorLabel.isVisible = true
        }
        ui.component.parent?.let {
            it.revalidate()
            it.repaint()
        }
    }

    /** 执行前校验整张表单；返回带字段路径的错误列表，同时刷新每个字段的错误态。 */
    private fun validateFormInputs(): List<String> {
        val errors = ArrayList<String>()
        for ((path, input) in inputFields) {
            val message = DebugParameterValidator.validateText(input.read(), input.parameter)
            showFormError(path, message)
            if (message != null) {
                errors += "$path：$message"
            }
        }
        return errors
    }

    private fun inputFor(parameter: DebugParameter): ValueInput = when (parameter.kind) {
        DebugParameterKind.BOOLEAN -> {
            val combo = JComboBox(arrayOf("", "true", "false"))
            ValueInput(parameter, combo, { combo.selectedItem?.toString().orEmpty() }) {
                combo.selectedItem = it
            }
        }

        DebugParameterKind.ENUM -> {
            val items = arrayOf("") + parameter.enumConstants.toTypedArray()
            val combo = JComboBox(items)
            ValueInput(parameter, combo, { combo.selectedItem?.toString().orEmpty() }) {
                combo.selectedItem = it
            }
        }

        DebugParameterKind.FILE -> {
            val field = JBTextField().apply {
                toolTipText = "Local file path; type it or choose a file"
            }
            val browse = browseButton("Select a local file") {
                chooseLocalFile("Select File")?.let { file -> field.text = file.absolutePath }
            }
            ValueInput(parameter, inputWithButton(field, browse), { field.text }) {
                field.text = it
            }
        }

        DebugParameterKind.BYTES -> {
            val area = JBTextArea("", 3, 40).apply {
                lineWrap = true
                wrapStyleWord = false
                font = editorFont()
                toolTipText = "Base64 text; or choose a local file and read it as Base64"
            }
            val browse = browseButton("Select a local file and read its content as Base64") {
                chooseLocalFile("Select File")?.let { file ->
                    readInBackground(file) { base64 ->
                        if (!disposed) area.text = base64
                    }
                }
            }
            val scroll = JBScrollPane(area)
            ValueInput(parameter, inputWithButton(scroll, browse), { area.text }) {
                area.text = it
            }
        }

        DebugParameterKind.LIST,
        DebugParameterKind.MAP,
        DebugParameterKind.OBJECT -> {
            val area = JBTextArea(DebugArgumentCodec.formTemplateOf(parameter), 4, 40).apply {
                lineWrap = true
                wrapStyleWord = false
                font = editorFont()
            }
            ValueInput(parameter, JBScrollPane(area), { area.text }) {
                area.text = it
            }
        }

        DebugParameterKind.UNSUPPORTED -> {
            val field = JBTextField(parameter.unsupportedReason ?: "Unsupported").apply {
                isEnabled = false
            }
            ValueInput(parameter, field, { "" })
        }

        DebugParameterKind.CODE -> {
            // 接口/抽象类参数不能用表单表示，引导到 Label 模式的 Java 编辑器
            val field = JBTextField("Java code — edit in Label mode").apply {
                isEnabled = false
                toolTipText = "${parameter.displayTypeName} — write Java code in Label mode"
            }
            ValueInput(parameter, field, { "" })
        }

        else -> {
            val field = JBTextField().apply {
                toolTipText = "${parameter.displayTypeName} — ${DebugArgumentCodec.exampleOf(parameter)}"
            }
            ValueInput(parameter, field, { field.text }) {
                field.text = it
            }
        }
    }

    /** 输入框 + 右侧文件选择按钮；按钮不占输入框宽度。 */
    private fun inputWithButton(component: JComponent, button: JButton): JPanel =
        JPanel(BorderLayout(4, 0)).apply {
            isOpaque = false
            add(component, BorderLayout.CENTER)
            add(button, BorderLayout.EAST)
        }

    private fun browseButton(tooltip: String, action: () -> Unit): JButton =
        iconButton(AllIcons.Actions.MenuOpen, tooltip).apply {
            addActionListener { action() }
        }

    /** 选择本地文件；取消返回 null。 */
    private fun chooseLocalFile(title: String): File? {
        val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
            .withTitle(title)
        return FileChooser.chooseFile(descriptor, project, null)?.let { File(it.path) }
    }

    /** 读文件可能很大，放后台线程；完成后回 EDT 填空。 */
    private fun readInBackground(file: File, onDone: (String) -> Unit) {
        AppExecutorUtil.getAppExecutorService().execute {
            val result = runCatching { readBase64(file) }
            ui {
                result.onSuccess(onDone).onFailure { showMessage("Failed to read file\n\n${it.message}") }
            }
        }
    }

    private fun readBase64(file: File): String =
        Base64.getEncoder().encodeToString(Files.readAllBytes(file.toPath()))

    /** 切换 JSON 参数编辑器的软换行；Json 页与 Label 页的 JSON 编辑器跟随同一开关。 */
    private fun setJsonWrapLines(value: Boolean) {
        jsonWrapLines = value
        jsonActions.setSoftWrap(value)
        jsonActions.update()
        // Label 页与 Json 页保持同一种换行习惯
        labelPages.values.forEach { page ->
            page.setSoftWraps(value)
            page.updateToolbar()
        }
    }

    /** 类型提示带上列表元素类型，例如 List<WeatherDay>；字段可省略不标记。 */
    private fun typeHint(parameter: DebugParameter): String {
        val simple = parameter.simpleTypeName
        val element = parameter.element ?: return simple
        return "$simple<${element.simpleTypeName}>"
    }

    private fun fieldTooltip(parameter: DebugParameter): String = buildString {
        append(parameter.displayTypeName)
        parameter.description?.takeIf { it.isNotBlank() }?.let { append(" — ").append(it) }
        if (parameter.kind != DebugParameterKind.OBJECT &&
            parameter.kind != DebugParameterKind.LIST &&
            parameter.kind != DebugParameterKind.CODE
        ) {
            append(" — e.g. ").append(DebugArgumentCodec.exampleOf(parameter))
        }
    }

    /** 读取表单：对象参数用字段输入组装 JSON，其它类型直接读控件文本。 */
    private fun collectFormValues(): Map<String, String> =
        target.parameters.associate { parameter ->
            parameter.name to readParameter(parameter, rootPathOf(parameter))
        }

    /** 读取 Label 模式：每个参数页按当前模式转换回表单值，与 Form 共用编码器。 */
    private fun collectLabelValues(): Map<String, String> =
        target.parameters.associate { parameter ->
            val page = labelPages[parameter.index]
            parameter.name to (page?.formValue() ?: "")
        }

    /** Label 模式提交给编码器的输入：参数 index + 当前模式 + 编辑器文本。 */
    private fun collectLabelInputs(): List<DebugLabelInput> =
        target.parameters.map { parameter ->
            val page = labelPages[parameter.index]
            DebugLabelInput(
                index = parameter.index,
                mode = page?.mode ?: parameter.defaultLabelMode,
                text = page?.currentText.orEmpty()
            )
        }

    private fun readParameter(parameter: DebugParameter, path: String): String {
        if (parameter.kind == DebugParameterKind.OBJECT && parameter.fields.isNotEmpty()) {
            return readObject(parameter, path).toString()
        }
        return inputFields[path]?.read().orEmpty()
    }

    /** 递归读取对象字段；留空的字段不输出，交给目标类型使用默认值/null。 */
    private fun readObject(parameter: DebugParameter, path: String): JsonObject {
        val result = JsonObject()
        for (field in parameter.fields) {
            val fieldPath = joinPath(path, field.name)
            if (field.kind == DebugParameterKind.OBJECT && field.fields.isNotEmpty()) {
                val child = readObject(field, fieldPath)
                if (child.size() > 0) {
                    result.add(field.name, child)
                }
                continue
            }
            val text = inputFields[fieldPath]?.read().orEmpty()
            if (text.isBlank()) {
                continue
            }
            val element = try {
                DebugArgumentCodec.fieldElement(field, text)
            } catch (e: DebugArgumentCodec.CodecException) {
                throw DebugArgumentCodec.CodecException("字段 $fieldPath：${e.message}", e)
            }
            result.add(field.name, element)
        }
        return result
    }

    private fun execute() {
        if (busy) {
            return
        }
        val current = module
        if (current == null) {
            showMessage("Module not found: ${target.moduleName}")
            return
        }
        if (hasUnsupported) {
            showMessage("This method has unsupported parameters and cannot be invoked yet.")
            return
        }
        if (requiresJavaCode && argumentMode != ArgumentMode.LABEL) {
            showMessage("Some parameters can only be constructed by Java code; switch to Label mode.")
            return
        }
        val jsonMode = argumentMode == ArgumentMode.JSON
        val labelMode = argumentMode == ArgumentMode.LABEL
        // 对象参数在这里组装 JSON，字段格式错误需要直接提示，不能带到后台线程；
        // Label 模式按每参数模式提交，格式错误在执行前预校验并直接提示
        val values = if (jsonMode || labelMode) {
            emptyMap()
        } else {
            // 先跑类型与 JSR-380 校验：错误直接标到输入框，不再带到执行期
            val validationErrors = validateFormInputs()
            if (validationErrors.isNotEmpty()) {
                showMessage("参数校验未通过\n\n${validationErrors.joinToString("\n")}")
                return
            }
            try {
                collectFormValues()
            } catch (e: DebugArgumentCodec.CodecException) {
                showMessage("参数格式错误\n\n${e.message}")
                return
            }
        }
        val jsonText = if (jsonMode) jsonEditor.text else null
        if (jsonMode) {
            val issues = DebugParameterValidator.validateJson(jsonText.orEmpty(), target.parameters)
            jsonEditor.getEditor(false)?.let { refreshMainJsonValidation(it) }
            if (issues.isNotEmpty()) {
                showMessage(
                    "参数校验未通过\n\n" + issues.joinToString("\n") { issue ->
                        val path = issue.jsonPath.joinToString(".")
                        if (path.isEmpty()) issue.message else "$path：${issue.message}"
                    }
                )
                return
            }
        }
        val labelInputs = if (labelMode) collectLabelInputs() else null
        if (labelInputs != null) {
            // Label 页按当前传参方式刷新红框/行尾提示；Java 代码交给执行期编译
            val labelErrors = target.parameters.flatMap { parameter ->
                labelPages[parameter.index]?.validationErrors().orEmpty()
            }
            if (labelErrors.isNotEmpty()) {
                // Java create() 返回类型不匹配：英文阻断信息直接写进 Result 窗口，
                // 末尾带定位链接；其它校验失败保持原提示
                val mismatch = target.parameters.firstNotNullOfOrNull { parameter ->
                    labelPages[parameter.index]?.javaTypeMismatchIssue()?.let { parameter.index to it }
                }
                if (mismatch != null) {
                    val linkText = "Click here to locate the mismatched type"
                    showMessage(
                        "Debug execution blocked: the Java create() return type does not match the target parameter type.\n\n" +
                            (labelErrors + mismatch.second.message).distinct().joinToString("\n") +
                            "\n\n" + linkText,
                        linkText
                    ) { revealLabelTypeMismatch(mismatch.first, mismatch.second) }
                } else {
                    showMessage("参数校验未通过\n\n${labelErrors.joinToString("\n")}")
                }
                return
            }
            try {
                // 编码器会逐个校验字面量/JSON，错误在后台线程返回前先展示
                DebugArgumentCodec.encodeLabel(labelInputs, target.parameters)
            } catch (e: DebugArgumentCodec.CodecException) {
                showMessage("参数格式错误\n\n${e.message}")
                return
            }
        }
        // 文档只能在 EDT 读取：执行前取一次脚本快照，带到后台请求里
        val scriptSource = scriptSourceForExecute()
        if (scriptSource.isNotBlank()) {
            // 骨架被破坏时脚本无法通过编译：执行前直接拦下，并刷新 Script 页红字
            val typeIssue = DebugScriptResultTypeCheck.incompatibleIssue(project, scriptSource, target.returnType)
            val scriptErrors = DebugCodeSkeletonValidator.validateScript(scriptSource) +
                listOfNotNull(typeIssue?.message)
            if (scriptErrors.isNotEmpty()) {
                refreshScriptValidation(scriptSource)
                // 类型不匹配：英文阻断信息直接写进 Result 窗口，末尾带定位链接
                if (typeIssue != null) {
                    val linkText = "Click here to locate the mismatched type"
                    showMessage(
                        "Debug execution blocked: the script handle(result) parameter type does not match the method return type.\n\n" +
                            scriptErrors.joinToString("\n") +
                            "\n\n" + linkText,
                        linkText
                    ) { revealScriptTypeMismatch(typeIssue) }
                } else {
                    showMessage("Script 骨架校验未通过\n\n${scriptErrors.joinToString("\n")}")
                }
                return
            }
        }

        if (containerState() != DebugContainerService.State.READY) {
            // 容器未就绪：点击执行即先启动容器，启动成功后自动执行当前方法
            startContainerAndRun(current)
            return
        }

        // 断点调试：本次调用编译的脚本/参数代码按当前面板归属做源码位置映射
        activateDebugCodeSources(scriptSource, labelInputs)

        // 每次执行只展示本次请求的日志：先丢弃上一轮窗口与输出，再开本次窗口
        // 容器启动后自动执行的首次调用归属于启动耗时；取走后不影响后续调用
        val startupMs = pendingStartupMs
        pendingStartupMs = -1L
        clearLogs()
        val logWindow = openLogWindow()
        invokeLogWindow = logWindow
        // 取消后后台线程仍会回到这里，代次不一致就丢弃这次结果，不再覆盖取消态
        val generation = ++invokeGeneration
        setBusy(true, "Invoking…")
        // 点击执行即切到 Result 页展示加载动画，不等响应结束才打开
        openResultPage(DebugResultTabs.RESULT)
        // 执行期间清空上一次结果并展示加载动画，结果回来后覆盖；
        // 加载卡片带 Cancel 按钮，长耗时调用不用一直干等
        resultView.showLoading(
            "Invoking method…",
            target.displayName,
            cancel = LoadingCancel.CANCEL_INVOKE
        )
        AppExecutorUtil.getAppExecutorService().execute {
            try {
                val outcome = executor.invoke(
                    target,
                    values,
                    jsonText,
                    labelInputs,
                    timeoutMillis = timeoutSeconds() * 1000L,
                    scriptSource = scriptSource
                )
                ui {
                    if (generation != invokeGeneration) {
                        return@ui
                    }
                    invokeLogWindow = null
                    closeLogWindow(logWindow)
                    recordCallHistory(values, jsonText, labelInputs, scriptSource, outcome, startupMs)
                    renderOutcome(outcome)
                    refreshSnapshot()
                    setBusy(false, "")
                }
            } catch (e: Throwable) {
                val failure = DebugCallOutcome.Failure(
                    DebugErrorCode.UNKNOWN,
                    e.message ?: e.javaClass.name
                )
                ui {
                    if (generation != invokeGeneration) {
                        return@ui
                    }
                    invokeLogWindow = null
                    closeLogWindow(logWindow)
                    recordCallHistory(values, jsonText, labelInputs, scriptSource, failure, startupMs)
                    showMessage("Unexpected error: ${e.message ?: e.javaClass.name}")
                    setBusy(false, "")
                }
            }
        }
    }

    /**
     * 取消正在等待的调用。
     *
     * 让后台等待线程立即返回，同时请求容器中断目标方法的执行线程，界面直接切到取消态；
     * 之后到达的响应由 [invokeGeneration] 丢弃。中断只是设置标志，方法若忽略中断仍会跑完，
     * 因此这里只说明“停止等待”，不谎称已经终止。
     */
    private fun cancelInvoke() {
        if (!busy) {
            return
        }
        invokeGeneration++
        val current = module
        val requestId = pendingInvokeId
        if (current != null && requestId != null) {
            service.cancelInvoke(current, requestId)
        }
        pendingInvokeId = null
        invokeLogWindow?.let { closeLogWindow(it) }
        invokeLogWindow = null
        showMessage(
            "Invocation cancelled\n\n${target.displayName}\n" +
                "Waiting for the response stopped. The method may still be running inside the container."
        )
        setBusy(false, "")
    }

    /** 当前模块的轻量容器状态：只读 volatile 状态，不复制日志。 */
    private fun containerState(): DebugContainerService.State? =
        service.statuses().firstOrNull { it.moduleName == target.moduleName }?.state

    /**
     * 用户在 Result 页点击“停止”：终止正在进行的容器启动/重启。
     *
     * service.stop 末尾要等待 start() 释放 holder 锁，可能阻塞到编译/启动收尾，
     * 因此放到后台线程执行，不冻结 EDT（与导航树电源按钮的停止入口一致）。
     * 停止后正在阻塞的 service.start 返回 Stopped，由 startContainer 回调撤掉加载卡片。
     */
    private fun stopContainerStartup() {
        val current = module ?: return
        AppExecutorUtil.getAppExecutorService().execute {
            runCatching { service.stop(current) }
        }
    }

    /**
     * 容器未就绪时点击执行：先启动容器，启动成功后直接运行当前方法。
     */
    private fun startContainerAndRun(current: Module) {
        if (!canRestartContainer()) {
            return
        }
        // 点击后刚好就绪的竞态：直接执行，避免 service.start 先停后启
        if (containerState() == DebugContainerService.State.READY) {
            execute()
            return
        }
        startContainer(current, "Starting container…")
    }

    /** 右键菜单：不区分当前状态，先重启容器（重新编译并启动），成功后执行当前方法。 */
    private fun restartContainerAndRun() {
        if (!canRestartContainer()) {
            return
        }
        val current = module ?: return
        startContainer(current, "Restarting container…")
    }

    /** 忙碌或容器处于过渡态时不允许再次启动，避免并发 start 先停后启打断启动。 */
    private fun canRestartContainer(): Boolean {
        if (busy || module == null) {
            return false
        }
        val state = containerState()
        return state != DebugContainerService.State.STARTING &&
            state != DebugContainerService.State.RESTARTING &&
            state != DebugContainerService.State.STOPPING
    }

    /** 启动或重启容器，成功后自动执行当前方法；失败时在 Result 页展示原因。 */
    private fun startContainer(current: Module, message: String) {
        // 从项目级每模块存储读取容器配置（容器右键菜单设置）
        val store = DebugWebServerStore.getInstance(project)
        val webConfig = store.configOf(current.name)
        val webEnabled = webConfig?.enabled == true
        val webPort = webConfig?.port ?: 0
        val webContextPath = webConfig?.contextPath ?: ""
        openResultPage(DebugResultTabs.RESULT)
        setBusy(true, message)
        resultView.showLoading(message, current.name, cancel = LoadingCancel.STOP_CONTAINER)
        AppExecutorUtil.getAppExecutorService().execute {
            // 用户感知的“启动容器”包含停旧容器、编译与 Spring 启动，整段计时
            val startedNs = System.nanoTime()
            val result = try {
                service.start(
                    current,
                    programArgs = DebugContainerService.webProgramArgs(
                        enabled = webEnabled,
                        configuredPort = webPort,
                        contextPath = webContextPath
                    ),
                    extraJvmArgs = store.parseJvmArgs(webConfig),
                    extraEnvironment = store.parseEnvVars(webConfig)
                )
            } catch (e: Throwable) {
                DebugContainerService.StartResult.Failed(e.message ?: e.javaClass.name, emptyList())
            }
            val startupMs = (System.nanoTime() - startedNs) / 1_000_000L
            ui {
                setBusy(false, "")
                refreshSnapshot()
                openResultPage(DebugResultTabs.RESULT)
                when {
                    result is DebugContainerService.StartResult.Ready -> {
                        // 启动成功后直接运行当前方法；启动耗时随这次调用写入历史
                        pendingStartupMs = startupMs
                        execute()
                    }
                    // 用户在启动过程中主动停止：容器已回到停止态，不弹“启动失败”，
                    // 但必须用中性提示撤掉 showLoading 起的“启动中”转圈，否则 Result 页一直空转
                    result == DebugContainerService.StartResult.Stopped ->
                        resultView.showMessage("Container stopped.")

                    else -> resultView.showMessage(describeStartFailure(result))
                }
            }
        }
    }

    private fun describeStartFailure(result: DebugContainerService.StartResult): String = when (result) {
        is DebugContainerService.StartResult.Ready -> ""

        DebugContainerService.StartResult.Stopped -> ""

        is DebugContainerService.StartResult.Failed ->
            buildString {
                append("Container failed to start\n\n").append(result.message)
                if (result.logs.isNotEmpty()) {
                    append("\n\nLast log lines:")
                    result.logs.takeLast(20).forEach { append('\n').append(it) }
                }
            }

        is DebugContainerService.StartResult.ClasspathTooLong -> buildString {
            append("Classpath is too long: ").append(result.length)
            append(" characters (command line limit ").append(result.limit).append(").\n")
            append("Reduce dependencies in this module or split it into smaller modules.\n\n")
            append("Sample entries:")
            result.sample.forEach { append("\n  ").append(it) }
        }

        is DebugContainerService.StartResult.MainClassMissing -> buildString {
            append("No Spring Boot main class\n\n").append(result.message)
            if (result.candidates.isNotEmpty()) {
                append("\n\nCandidates:")
                result.candidates.forEach { append("\n  ").append(it) }
            }
        }

        is DebugContainerService.StartResult.IndexNotReady ->
            "Index is not ready\n\n${result.message}"
    }

    /**
     * 调用结束（成功或失败）后写入历史记录。
     *
     * 在 EDT 上调用，History 页的监听器会同步刷新；历史只保存文本快照，
     * 不依赖本面板后续的生命周期。
     */
    private fun recordCallHistory(
        formValues: Map<String, String>,
        jsonArguments: String?,
        labelArguments: List<DebugLabelInput>?,
        scriptSource: String?,
        outcome: DebugCallOutcome,
        startupMs: Long
    ) {
        if (disposed) {
            return
        }
        val historyResult = DebugCallRecordFactory.create(
            target = target,
            formValues = formValues,
            jsonArguments = jsonArguments,
            labelArguments = labelArguments,
            scriptSource = scriptSource,
            outcome = outcome,
            id = historyService.newRecordId(),
            startupMs = startupMs
        )
        historyService.record(historyResult.record, historyResult.payload)
    }

    /**
     * 恢复上次关闭时保存的参数输入。
     *
     * 没有存储时使用默认模式；有存储时先切到保存的模式，再把该模式的原始值
     * 写回。恢复期间抑制文档监听保存，避免写回过程把中间状态覆盖到存储。
     */
    private fun restoreArguments() {
        val saved = argumentsStore.argumentsOf(argumentsKey)
        if (saved == null) {
            // 首次打开：初始化模式切换不写入存储，避免把默认模板当成用户输入
            restoringArguments = true
            try {
                argumentMode = defaultArgumentMode
                switchArgumentMode()
            } finally {
                restoringArguments = false
            }
            return
        }
        restoringArguments = true
        try {
            argumentMode = runCatching {
                ArgumentMode.valueOf(saved.mode)
            }.getOrDefault(defaultArgumentMode)
            switchArgumentMode()
            when (argumentMode) {
                ArgumentMode.FORM -> target.parameters.forEach { parameter ->
                    saved.formValues[parameter.name]?.let { writeParameter(parameter, it) }
                }

                ArgumentMode.JSON -> saved.jsonArguments
                    .takeIf { it.isNotBlank() }
                    ?.let { jsonActions.setText(it) }

                ArgumentMode.LABEL -> saved.labelArguments.forEach { input ->
                    labelPages[input.index]?.applyHistoryInput(
                        runCatching {
                            DebugLabelMode.valueOf(input.mode)
                        }.getOrDefault(DebugLabelMode.SIMPLE),
                        input.text
                    )
                }
            }
        } finally {
            restoringArguments = false
        }
    }

    /**
     * 把当前参数输入写入项目存储，供切换调试标签或重启 IDE 后恢复。
     *
     * 输入控件与各模式编辑器的文档监听在每次变化后调用；没有用户输入时删除
     * 条目。Json 未修改模板、Form 空字段不写入，避免为每个方法留下空记录；
     * Label 保存用户当前看到的文本（包括从其它模式迁移来的值）。
     */
    private fun persistArguments() {
        if (disposed || restoringArguments) {
            return
        }
        val persisted = DebugArgumentsStore.PersistedArguments().apply {
            mode = argumentMode.name
            when (argumentMode) {
                ArgumentMode.FORM -> formValues = LinkedHashMap(captureArgumentValues())
                ArgumentMode.JSON -> if (jsonEditor.text != initialJsonTemplate) {
                    jsonArguments = jsonEditor.text
                }

                ArgumentMode.LABEL -> labelArguments = collectLabelInputs()
                    .filter { it.text.isNotBlank() }
                    .map { input ->
                        DebugArgumentsStore.PersistedLabelInput().apply {
                            index = input.index
                            mode = input.mode.name
                            text = input.text
                        }
                    }
                    .toMutableList()
            }
        }
        argumentsStore.putArguments(argumentsKey, persisted.takeIf { it.hasContent() })
    }

    /**
     * 用历史记录回填参数与 Result Script。
     *
     * 记录保存的是调用时的原始输入：Form 按参数名逐项写回，Json 覆盖整段
     * 文本，Label 恢复每个参数的输入方式与原文；脚本覆盖当前编辑器并同步到
     * 项目存储。调用方必须在 EDT 上调用。
     */
    fun applyHistoryRecord(record: DebugCallRecord) {
        if (disposed) {
            return
        }
        val mode = when (record.argumentMode) {
            DebugCallArgumentMode.FORM -> ArgumentMode.FORM
            DebugCallArgumentMode.JSON -> ArgumentMode.JSON
            DebugCallArgumentMode.LABEL -> ArgumentMode.LABEL
        }
        if (argumentMode != mode) {
            argumentMode = mode
            switchArgumentMode()
        }
        val payload = historyService.loadPayload(record)
        when (record.argumentMode) {
            DebugCallArgumentMode.FORM -> target.parameters.forEach { parameter ->
                payload.formValues[parameter.name]?.let { value ->
                    writeParameter(parameter, value)
                }
            }

            DebugCallArgumentMode.JSON -> payload.jsonArguments?.let { jsonActions.setText(it) }

            DebugCallArgumentMode.LABEL -> payload.labelArguments.forEach { input ->
                labelPages[input.index]?.applyHistoryInput(input.mode, input.text)
            }
        }
        payload.scriptSource?.takeIf { it.isNotBlank() }?.let(::applyHistoryScript)
    }

    /** 历史回填脚本：编辑器已创建时直接覆盖，否则写入项目存储供下次创建时读取。 */
    private fun applyHistoryScript(script: String) {
        val state = scriptEditorState
        if (state != null) {
            state.writeText(script)
            refreshScriptValidation(script)
        } else {
            scriptStore.putScript(scriptKey, script)
        }
    }

    /**
     * 为含可懒加载条目的 bundle 结果组装加载器。
     *
     * 闭包捕获发出该结果的模块与 resultId；历史回放、旧 launcher 或结果
     * 中已没有可加载条目时返回 null，视图不显示 Load 按钮。
     */
    private fun bundleLoaderFor(outcome: DebugCallOutcome.Success): DebugBundleItemLoader? {
        val bundle = outcome.bundle ?: return null
        if (bundle.items.none { it is DebugBundleItem.Skipped && it.loadable }) {
            return null
        }
        val resultId = outcome.resultId ?: return null
        return DebugBundleItemLoader { index ->
            val current = module
                ?: throw IllegalStateException("Module not found: ${target.moduleName}")
            val response = service.loadBundleItem(current, resultId, index)
            if (!response.ok) {
                throw IllegalStateException(
                    response.errorMessage?.takeIf { it.isNotBlank() }
                        ?: response.errorCode
                        ?: "Load failed"
                )
            }
            response.body ?: ByteArray(0)
        }
    }

    private fun renderOutcome(outcome: DebugCallOutcome) {
        // 方法执行结束（成功或失败）后统一打开（或切到）Result 标签页，
        // 用户即使停留在 Script/Logs 也不会错过本次结果
        openResultPage(DebugResultTabs.RESULT)
        when (outcome) {
            is DebugCallOutcome.Success -> resultView.showSuccess(
                // 普通调用的展示类型取组件视角（继承方法的声明视角是 E / Result<E>）；
                // 脚本结果与 API 声明无关，保留 launcher 回传的类型
                returnType = if (outcome.scripted) {
                    outcome.returnType
                } else {
                    target.returnType?.genericTypeName ?: outcome.returnType
                },
                kind = outcome.kind,
                body = outcome.body,
                elapsedMs = outcome.elapsedMs,
                comments = resultFieldComments,
                // 悬停字段 key 时的文档索引，与行尾注释同源
                fields = target.returnType,
                // HTML 预览用完整请求地址解析相对资源
                baseUrl = joinRequestUrl(target.baseUrl.orEmpty(), target.requestPath.orEmpty())
                    .first.takeIf { it.isNotBlank() },
                scripted = outcome.scripted,
                binary = outcome.binary,
                file = outcome.file,
                bundle = outcome.bundle,
                bundleLoader = bundleLoaderFor(outcome)
            )

            is DebugCallOutcome.Failure -> {
                resultView.showFailure(
                    title = "ERROR [${outcome.code.code}] ${outcome.code.displayName}",
                    body = buildString {
                        append(outcome.message)
                        outcome.detail?.takeIf { it.isNotBlank() }?.let {
                            append("\n\n").append(it)
                        }
                    },
                    elapsedMs = outcome.elapsedMs
                )
            }
        }
    }

    private fun showMessage(message: String) {
        resultView.showMessage(message)
        openResultPage(DebugResultTabs.RESULT)
    }

    /** 带定位链接的阻断提示：链接画在 Result 正文末尾，点击执行 [onLink]。 */
    private fun showMessage(message: String, linkText: String, onLink: () -> Unit) {
        resultView.showMessage(message, linkText, onLink)
        openResultPage(DebugResultTabs.RESULT)
    }

    /**
     * 头部固定展示请求路径；状态提示只写进路径的 tooltip。
     *
     * 三个点按钮只描述自身功能，避免悬停按钮时弹出无关文档。
     */
    private fun setStatusHint(text: String) {
        val hint = text.ifBlank { null }
        if (hint == panelHint) {
            return
        }
        panelHint = hint
        urlLabel.toolTipText = targetTooltip()
    }

    /**
     * 生成头部展示：URL 维度为 baseUrl 灰显 + 接口 path 正常色；
     * 方法维度为方法图标 + 方法全路径。
     */
    private fun updateRequestUrl() {
        val baseUrl = target.baseUrl.orEmpty()
        val path = target.requestPath.orEmpty()
        if (baseUrl.isEmpty() && path.isEmpty()) {
            urlText = target.displayName
            urlBaseText = ""
            urlPathText = urlText
        } else {
            val (fullUrl, pathStart) = joinRequestUrl(baseUrl, path)
            urlText = fullUrl
            // 两段文本分别着色：baseUrl 灰显、path 用正常前景色，由标签自绘，不依赖 HTML
            urlBaseText = fullUrl.substring(0, pathStart)
            urlPathText = fullUrl.substring(pathStart)
        }
        // 路径解析完成后同步 tooltip：窄面板裁剪时仍可悬停查看完整 URL
        urlLabel.toolTipText = targetTooltip()
        applyHeaderDimension()
    }

    /**
     * 按当前展示维度刷新头部：
     *
     * - URL 维度：HTTP 方法徽标 + baseUrl/path 两段着色的完整地址；
     * - 方法维度：gutter 标记图标（没有时绿色组件图标）+ 全限定方法路径
     *   （className.methodName(简单类型)）。
     *
     * 图标行高由右侧按钮撑开，HTTP 徽标、gutter 标记与组件图标之间切换不会跳行高。
     */
    private fun applyHeaderDimension() {
        val methodPath = settings.isDebugHeaderShowsMethodPath
        val httpIcon = if (methodPath) null else LuckyIcons.httpMethod(target.httpMethod)
        headerShowsHttpMethodIcon = httpIcon != null
        methodIcon.icon = httpIcon
            ?.let { IconUtil.scale(it, null, METHOD_BADGE_SCALE) }
            ?: methodGutterIcon
            ?: LuckyIcons.Component
        if (methodPath) {
            urlLabel.baseText = ""
            urlLabel.pathText = methodPathText()
        } else {
            urlLabel.baseText = urlBaseText
            urlLabel.pathText = urlPathText
        }
    }

    /** 输入框方法维度文本：全限定类名.方法名(简单参数类型)，与 IDE 输入框风格一致。 */
    private fun methodPathText(): String {
        val parameters = target.parameters.joinToString(", ") { simplifyTypeName(it.displayTypeName) }
        return "${target.className}.${target.methodName}($parameters)"
    }

    /** 去掉类型名中的包名前缀，保留泛型与数组写法。 */
    private fun simplifyTypeName(typeName: String): String =
        PACKAGE_PREFIX.replace(typeName, "$1")

    /** 切换头部展示维度并持久化；只刷新头部，不影响容器与调用目标。 */
    private fun setHeaderShowsMethodPath(methodPath: Boolean) {
        settings.isDebugHeaderShowsMethodPath = methodPath
        applyHeaderDimension()
    }

    /**
     * 拼接 baseUrl 与接口 path，并返回 path 在完整 URL 中的起点。
     *
     * 分隔规则与运行期一致：两侧都带 `/` 时只保留一个，任一侧带 `/` 时
     * 直接拼接，都没有时补一个 `/`；补出的分隔符归入灰色 baseUrl 段。
     */
    private fun joinRequestUrl(baseUrl: String, path: String): Pair<String, Int> = when {
        baseUrl.isEmpty() -> path to 0
        path.isEmpty() -> baseUrl to baseUrl.length
        baseUrl.endsWith("/") && path.startsWith("/") ->
            (baseUrl + path.substring(1)) to baseUrl.length
        baseUrl.endsWith("/") || path.startsWith("/") -> (baseUrl + path) to baseUrl.length
        else -> "$baseUrl/$path" to baseUrl.length + 1
    }

    private fun refreshSnapshot() {
        val current = module
        if (current == null) {
            setStatusHint("Module not found: ${target.moduleName}")
            syncControls(null)
            return
        }
        val snapshot = service.snapshot(current)
        if (snapshot == null) {
            // 容器状态归属导航树项目行，面板只展示进度与失败提示
            setStatusHint(if (busy) busyMessage else "")
            syncControls(null)
            return
        }
        syncControls(snapshot.state)
        // 启动失败可能发生在后台线程；即使 start() 尚未返回，也要先撤掉
        // “Starting container…”，让用户知道失败已经发生。
        setStatusHint(
            when {
                snapshot.state == DebugContainerService.State.FAILED ->
                    "Container failed to start — see Result / Logs"
                busy -> busyMessage
                snapshot.autoRestartSuspended ->
                    "Auto restart suspended after repeated failures. Use the project action to retry."
                else -> ""
            }
        )
        // 开始新一次启动时 logs 会被清空，这里同步清掉旧日志。
        renderLogs(visibleLogs(snapshot))
    }

    /**
     * 打开本次执行的日志窗口：起点为当前容器日志末尾。
     *
     * 窗口列表只保留这一个，上一次请求的日志窗口直接丢弃，
     * 保证 Logs 只展示当前请求产生的行。
     */
    private fun openLogWindow(): LogWindow {
        val start = module?.let { service.snapshot(it)?.logNextSequence } ?: 0L
        logWindows.clear()
        return LogWindow(start).also { logWindows.add(it) }
    }

    /**
     * 结束日志窗口：延迟到 stdout 落盘后再截断到当前末尾。
     *
     * 请求响应与日志经不同通道到达界面，立即截断可能漏掉最后几行；
     * 延迟后窗口固定，之后其它来源的日志不再进入本标签页。
     */
    private fun closeLogWindow(window: LogWindow) {
        alarm.addRequest({
            // 新一次执行可能已丢弃旧窗口，过时的回调不再刷新界面
            if (!disposed && logWindows.contains(window)) {
                val next = module?.let { service.snapshot(it)?.logNextSequence } ?: 0L
                window.end = next.coerceAtLeast(window.start)
                refreshSnapshot()
            }
        }, LOG_WINDOW_CLOSE_DELAY_MILLIS)
    }

    /** 本标签页的日志：只拼接自己窗口内的行，缓冲区被裁剪时跳过已滚出的旧行。 */
    private fun visibleLogs(snapshot: DebugContainerService.Snapshot): List<String> {
        if (logWindows.isEmpty()) {
            return emptyList()
        }
        val result = ArrayList<String>()
        for (window in logWindows) {
            val from = window.start.coerceAtLeast(snapshot.logStartSequence)
            val to = (if (window.end < 0L) snapshot.logNextSequence else window.end)
                .coerceAtMost(snapshot.logNextSequence)
            if (to <= from) {
                continue
            }
            val fromIndex = (from - snapshot.logStartSequence).toInt().coerceIn(0, snapshot.logs.size)
            val toIndex = (to - snapshot.logStartSequence).toInt().coerceIn(fromIndex, snapshot.logs.size)
            result.addAll(snapshot.logs.subList(fromIndex, toIndex))
        }
        return result
    }

    /**
     * 增量渲染日志：只往平台控制台追加新增行，ANSI 颜色由控制台解码。
     *
     * 日志被清空或缓冲被裁剪导致新旧内容不再有公共前缀时退回全量重设。
     * 是否跟随到底部在插入前判断：用户向上滚动查看历史时保持当前位置。
     */
    private fun renderLogs(logs: List<String>) {
        if (logs == renderedLogs) {
            updateLogActions()
            return
        }
        val follow = shouldFollowBottom()
        val previous = renderedLogs
        val common = commonPrefixLength(previous, logs)
        if (common < previous.size) {
            logView.clear()
        }
        logView.printLines(if (common < previous.size) logs else logs.subList(common, logs.size), follow)
        renderedLogs = logs
        updateLogActions()
    }

    /** 日志增删后同步复制/清空图标是否可用；图标条由平台工具栏绘制。 */
    private fun updateLogActions() {
        val enabled = renderedLogs.isNotEmpty()
        if (enabled == logActionsEnabled) {
            return
        }
        logActionsEnabled = enabled
        refreshLogToolbar()
    }

    /** 切换自动换行，并让图标条的选中态跟上当前状态。 */
    private fun setLogWrap(wrap: Boolean) {
        logView.wrapLines = wrap
        refreshLogToolbar()
    }

    /** 切换自动跟随；重新开启时立即滚到末尾。 */
    private fun setAutoScroll(enabled: Boolean) {
        autoScroll = enabled
        if (enabled) {
            logView.requestScrollingToEnd()
        }
        refreshLogToolbar()
    }

    /** 工具栏刷新限定在 EDT；测试线程直接渲染日志时推迟到 EDT 执行。 */
    private fun refreshLogToolbar() {
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) {
            logToolbar.updateActionsAsync()
        } else {
            application.invokeLater({ logToolbar.updateActionsAsync() }, ModalityState.nonModal())
        }
    }

    /**
     * 清空本标签页的日志：同时丢弃自己的日志窗口。
     *
     * 只清本标签页，容器缓冲区与其它标签页不受影响；下一次执行重新开窗口。
     */
    private fun clearLogs() {
        logWindows.clear()
        renderedLogs = emptyList()
        logView.clear()
        updateLogActions()
    }

    private fun copyLogs() {
        val text = plainLogs()
        if (text.isEmpty()) {
            return
        }
        CopyPasteManager.getInstance().setContents(StringSelection(text))
    }

    /** 界面当前日志的纯文本；复制时不带 ANSI 颜色转义。 */
    private fun plainLogs(): String = renderedLogs.joinToString("\n") { AnsiLogText.plainText(it) }

    /** 插入日志前判断视图是否在底部附近；用户向上滚动后自动暂停跟随。 */
    private fun shouldFollowBottom(): Boolean = autoScroll && logView.isAtBottom()

    private fun commonPrefixLength(left: List<String>, right: List<String>): Int {
        val limit = minOf(left.size, right.size)
        var index = 0
        while (index < limit && left[index] == right[index]) {
            index++
        }
        return index
    }

    private fun setBusy(value: Boolean, message: String) {
        busy = value
        busyMessage = message
        showExecuting(value)
        setStatusHint(message)
        // 执行按钮与参数开关的可用性由 refreshSnapshot 统一跟随容器状态更新
        refreshSnapshot()
    }

    /** 执行期间把纸飞机换成转圈图标；结束后恢复。 */
    private fun showExecuting(executing: Boolean) {
        if (executing) {
            busySpinner.start()
            executeButton.icon = busySpinner
            // 忙碌时按钮禁用，显式指定禁用态图标，否则会被 LaF 换成灰化的纸飞机
            executeButton.disabledIcon = busySpinner
        } else {
            busySpinner.stop()
            executeButton.disabledIcon = null
            executeButton.icon = LuckyIcons.Send
        }
    }

    /**
     * 让执行按钮与参数开关实时跟随容器状态。
     *
     * 容器状态由后台线程推进（STARTING → READY/FAILED），过渡期间禁止执行，
     * 避免在编译或停止过程中向不可用的容器发请求。
     */
    private fun syncControls(state: DebugContainerService.State?) {
        val transitioning = state == DebugContainerService.State.STARTING ||
            state == DebugContainerService.State.RESTARTING ||
            state == DebugContainerService.State.STOPPING
        executeButton.isEnabled = !busy && module != null && !hasUnsupported && !transitioning
        targetMenuButton.isEnabled = !busy && module != null
        argumentModeCombo.isEnabled = !busy
        webServerCheckBox.isEnabled = !busy
    }

    /** 复杂参数：对象/列表/Map 在表单里只能整段填 JSON，默认直接用 JSON 模式。 */
    private fun isComplexArgument(parameter: DebugParameter): Boolean = when (parameter.kind) {
        DebugParameterKind.OBJECT,
        DebugParameterKind.LIST,
        DebugParameterKind.MAP -> true
        else -> false
    }

    /**
     * 切换参数编辑模式。
     *
     * Form 显示整张表单，Json 显示整段编辑器，Label 在 Args 行展示参数标签、
     * 下方展示当前参数的代码编辑器。[carried] 是旧模式下用户已输入的值，
     * 切换后写回目标模式，用户不必重新输入。
     */
    private fun switchArgumentMode(carried: Map<String, String> = emptyMap()) {
        val mode = argumentMode
        // Args 行标签重建：Args 胶囊/参数标签后接已打开的 Result/Script/Logs 标签
        labelTabScroll.isVisible = true
        rebuildHeaderTabs()
        val card = when (mode) {
            ArgumentMode.FORM -> CARD_FORM
            ArgumentMode.JSON -> CARD_JSON
            ArgumentMode.LABEL -> CARD_LABEL
        }
        (argumentCards.layout as CardLayout).show(argumentCards, card)
        syncArgsTabPlacement()
        refreshArgsTabSelection()
        if (isUnifiedMode()) {
            reconfigureUnifiedArgsPages()
        }
        // Label 编辑器已在 rebuildHeaderTabs 中创建，此时才能把值写进去
        applyArgumentValues(carried)
        // 图标工具栏只服务 JSON 编辑，其它模式不显示
        jsonToolbar.component.isVisible = mode == ArgumentMode.JSON
        jsonPanel.revalidate()
        jsonPanel.repaint()
        // JSON 工具栏的可用状态跟随当前文本与折叠区域
        jsonActions.update()
        if (mode == ArgumentMode.JSON) {
            ensureJsonPsiReady()
            // 首次显示时编辑器可能还没创建；延后一拍再校验，
            // 保证模板默认值在每次切到 JSON 模式后都会被检查一遍
            ApplicationManager.getApplication().invokeLater {
                if (!disposed) {
                    jsonEditor.getEditor(false)?.let { refreshMainJsonValidation(it) }
                }
            }
        }
        // Args 行的模式下拉跟随内部状态（菜单已移除，它是唯一可见入口）
        syncArgumentModeCombo()
        argsHeader.revalidate()
        argsHeader.repaint()
        // 模式本身也属于要恢复的状态；切换后立即保存当前模式的值
        persistArguments()
    }

    /**
     * 读取当前模式下用户已输入的值：参数名 → 表单值。
     *
     * Form 里的空输入框视为“没填”，不参与携带，避免把 JSON 模板里
     * 已有的默认值冲掉；Json/Label 的内容是用户眼前的当前值，按原样写回。
     * Label 页解析失败或尚未创建的参数也跳过，切换不会被无效内容阻断。
     */
    private fun captureArgumentValues(): Map<String, String> = when (argumentMode) {
        ArgumentMode.FORM -> target.parameters.mapNotNull { parameter ->
            val value = runCatching { readParameter(parameter, rootPathOf(parameter)) }.getOrNull()
                ?: return@mapNotNull null
            if (value.isBlank()) {
                return@mapNotNull null
            }
            // 可展开对象一个字段都没填时组装结果只有 {}，同样视为没填
            val untouchedObject = parameter.kind == DebugParameterKind.OBJECT &&
                parameter.fields.isNotEmpty() && value.trim() == "{}"
            if (untouchedObject) {
                return@mapNotNull null
            }
            parameter.name to value
        }.toMap()

        ArgumentMode.JSON -> if (jsonEditor.text == initialJsonTemplate) {
            // 模板尚未编辑：没有用户输入可携带，避免模板默认值倒灌进表单
            emptyMap()
        } else {
            DebugArgumentCodec.formValuesOfJsonText(target.parameters, jsonEditor.text)
        }

        ArgumentMode.LABEL -> target.parameters.mapNotNull { parameter ->
            val page = labelPages[parameter.index] ?: return@mapNotNull null
            // Java 代码只在 Java 编辑器里维护，不作为值携带到其它模式
            if (page.mode == DebugLabelMode.JAVA) {
                return@mapNotNull null
            }
            runCatching { parameter.name to page.formValue() }.getOrNull()
        }.toMap()
    }

    /** 把携带过来的值写回当前模式；全部为空时不动目标内容（保留模板）。 */
    private fun applyArgumentValues(values: Map<String, String>) {
        if (values.isEmpty() || values.values.none { it.isNotBlank() }) {
            return
        }
        when (argumentMode) {
            ArgumentMode.FORM -> target.parameters.forEach { parameter ->
                values[parameter.name]?.let { writeParameter(parameter, it) }
            }

            ArgumentMode.JSON -> jsonActions.setText(
                DebugArgumentCodec.jsonTextWithFormValues(target.parameters, values, jsonEditor.text)
            )

            ArgumentMode.LABEL -> target.parameters.forEach { parameter ->
                // Java 代码只在 Java 编辑器里维护，不能被其它模式的值覆盖
                if (parameter.kind == DebugParameterKind.CODE) {
                    return@forEach
                }
                val text = values[parameter.name] ?: return@forEach
                labelPages[parameter.index]?.applyFormValue(text)
            }
        }
    }

    /** 把表单值写回控件；对象参数拆字段递归写入，值里没有的字段清空。 */
    private fun writeParameter(parameter: DebugParameter, value: String) {
        val path = rootPathOf(parameter)
        if (parameter.kind == DebugParameterKind.OBJECT && parameter.fields.isNotEmpty()) {
            val objectValue = runCatching { JsonParser.parseString(value) }.getOrNull()
                ?.takeIf { it.isJsonObject }?.asJsonObject
            writeObjectFields(parameter, objectValue, path)
            return
        }
        inputFields[path]?.write?.invoke(value)
    }

    /** 递归写回对象字段：值里缺少的字段清空，源模式是当前输入的准绳。 */
    private fun writeObjectFields(parameter: DebugParameter, value: JsonObject?, path: String) {
        for (field in parameter.fields) {
            val fieldPath = joinPath(path, field.name)
            val element = value?.get(field.name)
            if (field.kind == DebugParameterKind.OBJECT && field.fields.isNotEmpty()) {
                writeObjectFields(field, element?.takeIf { it.isJsonObject }?.asJsonObject, fieldPath)
                continue
            }
            val text = when {
                element == null || element.isJsonNull -> ""
                element.isJsonPrimitive -> element.asString
                else -> element.toString()
            }
            inputFields[fieldPath]?.write?.invoke(text)
        }
    }

    /** 同步 Args 行标签顺序：保留拖过后的相对顺序，新出现的标签按默认顺序补入。 */
    private fun syncHeaderTabOrder() {
        val canonical = ArrayList<HeaderTabKey>()
        canonical += HeaderTabKey.Args
        target.parameters.forEach { canonical += HeaderTabKey.Parameter(it.index) }
        for (index in tabs.headerTabs.indices) {
            canonical += HeaderTabKey.ResultPage(index)
        }
        val valid = canonical.toSet()
        headerTabOrder.retainAll(valid)
        for (key in canonical) {
            if (key !in headerTabOrder) {
                headerTabOrder.add(key)
            }
        }
    }

    /** 重建 Args 行标签：按 headerTabOrder 顺序添加 Args/参数标签与结果标签页。 */
    private fun rebuildHeaderTabs() {
        syncHeaderTabOrder()
        // 复用中的 Args/结果标签会从便签栏摘下再挂回；先清掉悬停态，
        // 否则鼠标已不在标签上时仍残留悬停底色
        argsTab.clearHoverState()
        tabs.headerTabs.forEach { (it as? ParameterTab)?.clearHoverState() }
        labelTabBar.removeAll()
        labelTabs.clear()
        val parametersByIndex = target.parameters.associateBy { it.index }
        if (argumentMode == ArgumentMode.LABEL) {
            argsTab.isVisible = false
            val hasParameters = parametersByIndex.isNotEmpty()
            var placeholderAdded = false
            for (key in headerTabOrder) {
                when (key) {
                    HeaderTabKey.Args -> Unit
                    is HeaderTabKey.Parameter -> {
                        val parameter = parametersByIndex[key.index] ?: continue
                        val page = ensureLabelPage(parameter)
                        val tab = ParameterTab(
                            label = parameter.name,
                            font = editorFont(),
                            onSelect = { selectParameterTab(parameter.index) },
                            onModeIconClick = { showLabelModePopup(parameter, it) }
                        ).apply {
                            // 模式入口：标签文字左侧的图标，不显示模式文字
                            modeIcon = labelModeIconOf(page.mode)
                            toolTipText = labelModeHint(page.mode)
                            dragHandler = headerTabReorder
                        }
                        labelTabs[parameter.index] = tab
                        labelTabBar.add(tab)
                    }

                    is HeaderTabKey.ResultPage -> {
                        if (!hasParameters && !placeholderAdded) {
                            labelTabBar.add(JBLabel("No arguments").apply { font = editorFont() })
                            placeholderAdded = true
                        }
                        labelTabBar.add(tabs.headerTabs[key.index])
                    }
                }
            }
            if (labelTabs.isEmpty() && !placeholderAdded) {
                labelTabBar.add(JBLabel("No arguments").apply { font = editorFont() })
            }
            val current = selectedLabelIndex
            if (current == null || !labelTabs.containsKey(current)) {
                selectedLabelIndex = labelTabs.keys.firstOrNull()
            }
            showLabelEditor(selectedLabelIndex)
        } else {
            argsTab.isVisible = true
            for (key in headerTabOrder) {
                when (key) {
                    HeaderTabKey.Args -> labelTabBar.add(argsTab)
                    is HeaderTabKey.Parameter -> Unit
                    is HeaderTabKey.ResultPage -> labelTabBar.add(tabs.headerTabs[key.index])
                }
            }
        }
        refreshArgsTabSelection()
    }

    /**
     * 拖动释放后的顺序回调：只移动被拖动的标签键，隐藏标签的槽位保持不变，
     * 避免关闭的结果标签页重新打开时位置漂移。
     */
    private fun reorderHeaderTabs(newVisible: List<JComponent>, moved: JComponent) {
        val movedKey = headerTabKeyOf(moved) ?: return
        val newKeys = newVisible.mapNotNull { headerTabKeyOf(it) }
        val movedPos = newKeys.indexOf(movedKey)
        if (movedPos < 0) {
            return
        }
        headerTabOrder.remove(movedKey)
        val nextKey = newKeys.drop(movedPos + 1).firstOrNull()
        if (nextKey != null) {
            val anchor = headerTabOrder.indexOf(nextKey).takeIf { it >= 0 } ?: headerTabOrder.size
            headerTabOrder.add(anchor, movedKey)
        } else {
            val prevKey = newKeys.take(movedPos).lastOrNull()
            val anchor = prevKey?.let { headerTabOrder.indexOf(it) + 1 }?.takeIf { it > 0 }
                ?: headerTabOrder.size
            headerTabOrder.add(anchor, movedKey)
        }
        applyHeaderTabOrder()
    }

    /** 按当前顺序模型重排标签栏组件；不重建控件、不影响选中态与编辑内容。 */
    private fun applyHeaderTabOrder() {
        syncLabelTabMapOrder()
        val keyedOrdered = headerTabOrder
            .mapNotNull { key -> headerTabComponentOf(key)?.takeIf { it.parent === labelTabBar } }
            .distinct()
        val current = labelTabBar.components.toList()
        val ordered = ArrayList<Component>(current.size)
        var keyedCursor = 0
        for (component in current) {
            val isKeyedSlot = keyedOrdered.any { it === component }
            if (isKeyedSlot && keyedCursor < keyedOrdered.size) {
                ordered += keyedOrdered[keyedCursor++]
            } else if (!isKeyedSlot) {
                // 非标签组件（如占位文字）留在原来的槽位
                ordered += component
            }
        }
        while (keyedCursor < keyedOrdered.size) {
            ordered += keyedOrdered[keyedCursor++]
        }
        for ((index, component) in ordered.withIndex()) {
            if (labelTabBar.getComponentZOrder(component) != index) {
                labelTabBar.setComponentZOrder(component, index)
            }
        }
        labelTabBar.revalidate()
        labelTabBar.repaint()
    }

    /** 参数标签映射也按可见顺序重排，默认选中与测试读取都跟随界面顺序。 */
    private fun syncLabelTabMapOrder() {
        if (labelTabs.size <= 1) {
            return
        }
        val reordered = LinkedHashMap<Int, ParameterTab>()
        for (key in headerTabOrder) {
            if (key is HeaderTabKey.Parameter) {
                labelTabs[key.index]?.let { reordered[key.index] = it }
            }
        }
        for ((index, tab) in labelTabs) {
            if (index !in reordered) {
                reordered[index] = tab
            }
        }
        labelTabs.clear()
        labelTabs.putAll(reordered)
    }

    private fun headerTabKeyOf(component: Component): HeaderTabKey? {
        if (component === argsTab) {
            return HeaderTabKey.Args
        }
        labelTabs.entries.firstOrNull { it.value === component }?.let { return HeaderTabKey.Parameter(it.key) }
        val resultIndex = tabs.headerTabs.indexOfFirst { it === component }
        return if (resultIndex >= 0) HeaderTabKey.ResultPage(resultIndex) else null
    }

    private fun headerTabComponentOf(key: HeaderTabKey): Component? = when (key) {
        HeaderTabKey.Args -> argsTab
        is HeaderTabKey.Parameter -> labelTabs[key.index]
        is HeaderTabKey.ResultPage -> tabs.headerTabs.getOrNull(key.index)
    }

    /** 选中某个参数页：切回 Args 内容并切换参数标签与编辑页卡片。 */
    private fun selectParameterTab(index: Int) {
        if (index !in labelTabs) {
            return
        }
        selectedLabelIndex = index
        if (isUnifiedMode()) {
            val pageId = argsParamPageId(index)
            if (tabs.selectedIndex == pageId) {
                showLabelEditor(index)
            } else {
                tabs.selectPage(pageId)
            }
            return
        }
        tabs.selectArgs()
        refreshArgsTabSelection()
        showLabelEditor(index)
    }

    /**
     * 参数标签上模式图标的弹出列表：与 Args 行模式下拉同款列表——左侧图标、
     * 模式色文字，选中行用平台列表高亮，不显示复选框。
     */
    private fun showLabelModePopup(parameter: DebugParameter, tab: ParameterTab) {
        val page = labelPages[parameter.index] ?: return
        JBPopupFactory.getInstance()
            .createPopupChooserBuilder(LABEL_MODE_OPTIONS)
            .setRenderer(LabelModeRenderer())
            .setItemChosenCallback { option -> page.selectMode(option.mode) }
            .createPopup()
            .showUnderneathOf(tab)
    }

    /** 切换 Label 卡片中显示的参数页；编辑页首次显示时才创建平台 Editor 实例。 */
    private fun showLabelEditor(index: Int?) {
        val parameter = target.parameters.firstOrNull { it.index == index } ?: return
        val page = ensureLabelPage(parameter)
        shownLabelIndex = parameter.index
        if (!isUnifiedMode()) {
            (labelEditorCards.layout as CardLayout).show(labelEditorCards, labelCardName(parameter.index))
        }
        page.refreshComments()
        page.updateToolbar()
        // 首次显示/切回参数页时重新检查当前值，包括模板默认值
        page.refreshValidation()
        // 编辑器可能在这一拍之后才真正创建；等创建完成再补一次
        ApplicationManager.getApplication().invokeLater {
            if (!disposed && shownLabelIndex == parameter.index) {
                page.refreshValidation()
            }
        }
        if (isUnifiedMode()) {
            page.component.revalidate()
            page.component.repaint()
        } else {
            labelEditorCards.revalidate()
            labelEditorCards.repaint()
        }
    }

    /**
     * 取得参数对应的编辑页；同一参数只创建一次，标签切换不重建。
     *
     * 编辑页内部的三种模式编辑器各自缓存：Simple 用纯文本、Json 用
     * [TextFieldLabelEditor] + 虚拟 PSI、Java 用 [CodeLabelEditor] +
     * [DebugCodeFile]（接口/抽象类默认进入该模式）。
     */
    private fun ensureLabelPage(parameter: DebugParameter): LabelPage {
        labelPages[parameter.index]?.let { return it }
        val page = LabelPage(parameter)
        labelPages[parameter.index] = page
        labelEditors[parameter.index] = page.currentEditor
        labelEditorCards.add(page.component, labelCardName(parameter.index))
        return page
    }

    /**
     * Label 编辑器外观：编辑器 scheme、行号、换行与滚动条与 Logs 一致，
     * 销毁跟随面板。
     *
     * [document] 为 null 时退化为纯文本文档（Simple 模式与临时文件创建
     * 失败的场景）；Java 代码参数走 [DebugCodeEditorHost] 的真实文件编辑器，
     * 不经过这里。
     */
    private fun newLabelEditor(
        document: Document?,
        text: String,
        fileType: FileType,
        onEditorAdded: ((Editor) -> Unit)? = null
    ): EditorTextField {
        val field = if (document == null) {
            object : DebugEditorTextField(text, project, fileType) {
                override fun onEditorAdded(editor: Editor) {
                    super.onEditorAdded(editor)
                    // onEditorAdded 可能由 Hierarchy/Component 事件触发（非用户活动），
                    // 回调里的 key 上色会提交文档；写安全时同步，否则排到写安全事件
                    onEditorAdded?.let { callback ->
                        runInWriteSafeContext {
                            if (!editor.isDisposed) callback(editor)
                        }
                    }
                }
            }
        } else {
            object : DebugEditorTextField(document, project, fileType) {
                override fun onEditorAdded(editor: Editor) {
                    super.onEditorAdded(editor)
                    onEditorAdded?.let { callback ->
                        runInWriteSafeContext {
                            if (!editor.isDisposed) callback(editor)
                        }
                    }
                }
            }
        }
        return field.apply {
            setOneLineMode(false)
            minimumSize = Dimension(0, 0)
            addSettingsProvider { editor ->
                // 与 Logs/Json 同一编辑器 scheme：字体、前景/背景色完全一致
                editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
                editor.settings.apply {
                    isLineNumbersShown = true
                    isFoldingOutlineShown = false
                    isAutoCodeFoldingEnabled = false
                    isUseSoftWraps = jsonWrapLines
                    isCaretRowShown = false
                    isWhitespacesShown = false
                    isRightMarginShown = false
                    additionalLinesCount = 0
                    additionalColumnsCount = 0
                }
                // EditorTextField 默认隐藏滚动条；参数值较长时需要能滚动
                editor.setVerticalScrollbarVisible(true)
                editor.setHorizontalScrollbarVisible(true)
            }
            setDisposedWith(alarmDisposable)
        }
    }

    /** Label 编辑器卡片名；按参数 index 唯一。 */
    private fun labelCardName(index: Int): String = "label.$index"

    /** Label 编辑器的初始文本：Java 给代码骨架，值模式按表单/整段 JSON/模板取。 */
    private fun initialLabelTextOf(parameter: DebugParameter, mode: DebugLabelMode): String = when (mode) {
        DebugLabelMode.JAVA -> DebugCodeArguments.skeleton(parameter)
        DebugLabelMode.JSON -> initialJsonLabelText(parameter)
        DebugLabelMode.SIMPLE -> initialSimpleLabelText(parameter)
    }

    /** JSON 模式的初始值：表单值 > 整段 JSON 的同名值 > 值模板。 */
    private fun initialJsonLabelText(parameter: DebugParameter): String {
        currentFormValue(parameter)?.let { return DebugArgumentCodec.labelJsonTextOfFormValue(parameter, it) }
        DebugArgumentCodec.labelTextOfJsonValue(parameter, jsonEditor.text)?.let { return it }
        return DebugArgumentCodec.labelTemplateOf(parameter)
    }

    /** Simple 模式的初始值：表单值 > 整段 JSON 的同名值（去引号）> 类型示例。 */
    private fun initialSimpleLabelText(parameter: DebugParameter): String {
        currentFormValue(parameter)?.let { return it }
        DebugArgumentCodec.labelTextOfJsonValue(parameter, jsonEditor.text)?.let {
            return DebugArgumentCodec.simpleTextOfJsonText(parameter, it)
        }
        return DebugArgumentCodec.simpleTemplateOf(parameter)
    }

    /** 表单里已填的当前值；空输入与字段全空的对象视为没填。 */
    private fun currentFormValue(parameter: DebugParameter): String? {
        val value = runCatching { readParameter(parameter, rootPathOf(parameter)) }.getOrNull()
        if (value.isNullOrBlank()) {
            return null
        }
        // 对象字段全部留空时表单只会给出 {}，此时初始值应以 JSON/模板为准
        val untouchedObject = parameter.kind == DebugParameterKind.OBJECT && value.trim() == "{}"
        return if (untouchedObject) null else value
    }

    /** 参数模式下拉跟随模式状态；程序化同步不触发切模式回调，避免互相重入。 */
    private fun syncArgumentModeCombo() {
        val option = argumentModeOptions.first { it.mode == argumentMode }
        // 折叠态只显示图标，悬停提示同步当前模式
        argumentModeCombo.toolTipText = argumentModeHint(argumentMode)
        if (argumentModeCombo.selectedItem == option) {
            return
        }
        updatingArgumentMode = true
        try {
            argumentModeCombo.selectedItem = option
        } finally {
            updatingArgumentMode = false
        }
        argumentModeCombo.revalidate()
        argumentModeCombo.repaint()
    }

    /** 参数模式图标悬停态变化时重绘悬停底色。 */
    private fun updateArgumentModeHovered(value: Boolean) {
        if (argumentModeHovered == value) {
            return
        }
        argumentModeHovered = value
        argumentModeCombo.repaint()
    }

    private fun scheduleRefresh() {
        alarm.addRequest({
            if (!disposed) {
                // 定时刷新只做兜底：日志追加会即时触发刷新，单次异常也不能终止轮询。
                scheduleSnapshotRefresh()
                scheduleRefresh()
            }
        }, REFRESH_INTERVAL_MILLIS)
    }

    /**
     * 请求一次界面刷新。
     *
     * 子进程每写一行日志都会走到这里；用 CAS 合并同一批通知，避免 EDT 队列被
     * 大量刷新任务淹没。面板嵌在工具窗口中，非模态刷新即可。
     */
    private fun scheduleSnapshotRefresh() {
        if (disposed || !refreshPending.compareAndSet(false, true)) {
            return
        }
        ApplicationManager.getApplication().invokeLater({
            refreshPending.set(false)
            if (!disposed) {
                runCatching { refreshSnapshot() }
            }
        }, ModalityState.nonModal())
    }

    private fun ui(block: () -> Unit) {
        if (disposed) {
            return
        }
        // 面板已改为工具窗口内嵌，不再被模态对话框包裹，使用非模态刷新。
        ApplicationManager.getApplication().invokeLater({
            if (!disposed) {
                block()
            }
        }, ModalityState.nonModal())
    }

    /**
     * 参数名/类型/标题字体：与 Result/Logs 的编辑器字体一致（等宽标识）。
     *
     * 只用于代码标识；输入值与说明文案可能包含中文，改用 [inputFont]。
     */
    private fun editorFont(): Font = runCatching {
        val scheme = EditorColorsManager.getInstance().globalScheme
        Font(scheme.editorFontName, Font.PLAIN, scheme.editorFontSize)
    }.getOrDefault(UIUtil.getLabelFont())

    /**
     * 表单输入控件字体：UI 字体 + 编辑器字号。
     *
     * 编辑器等宽字体（如 JetBrains Mono）通常不含中文字形，在输入框里输入中文
     * 会显示成方块；输入值允许中文，必须用带中文回退的 UI 字体，
     * 字号跟随编辑器，行高与参数名保持一致。
     */
    private fun inputFont(): Font = runCatching {
        val scheme = EditorColorsManager.getInstance().globalScheme
        UIUtil.getLabelFont().deriveFont(Font.PLAIN, scheme.editorFontSize.toFloat())
    }.getOrDefault(UIUtil.getLabelFont())

    /** 输入控件统一用中文安全的 UI 字体；容器向下递归，文件选择按钮等一并生效。 */
    private fun applyInputFont(component: Component) {
        component.font = inputFont()
        if (component is Container) {
            component.components.forEach { applyInputFont(it) }
        }
    }

    /** 顶部方法展示条底色：绘制时取当前编辑器 scheme，配色方案切换后无需重建组件。 */
    private fun editorBackground(): Color = runCatching {
        EditorColorsManager.getInstance().globalScheme.defaultBackground
    }.getOrDefault(UIUtil.getPanelBackground())

    override fun dispose() {
        // 关闭标签/退出 IDE 前再保存一次，确保最后一次编辑进入项目存储
        persistArguments()
        // 防抖中的最后一次编辑也要进历史
        flushCodeHistory()
        disposed = true
        busySpinner.stop()
        alarm.cancelAllRequests()
        Disposer.dispose(alarmDisposable)
        splitPreviewAnimator.dispose()
        resultView.dispose()
        logView.dispose()
        // 编辑器已随 alarmDisposable 销毁，虚拟参数文件最后置为失效
        if (!project.isDisposed) {
            DebugCodeSourceRegistry.getInstance(project).unregisterOwner(this)
        }
        scriptEditorState?.codeFile?.release()
        scriptEditorState = null
        scriptSkeletonHints = null
        mirroredSkeletonHints.values.forEach { it.hints.clear() }
        mirroredSkeletonHints.clear()
        labelCodeFiles.values.forEach { it.release() }
        labelCodeFiles.clear()
        labelPsiFiles.clear()
        labelEditors.clear()
        labelPages.clear()
    }

    private class ValueInput(
        val parameter: DebugParameter,
        val component: JComponent,
        val read: () -> String,
        val write: (String) -> Unit = {}
    )

    /**
     * 表单字段的错误状态：输入框换红色描边，下方显示错误描述。
     *
     * [originalBorder] 在第一次出错前保存，恢复时原样换回，避免破坏
     * 平台输入框自带的内边距与焦点边框。
     */
    private class FormErrorUi(
        val component: JComponent,
        val errorLabel: JBLabel,
        val highlight: ErrorHighlight
    ) {
        var showing: Boolean = false
    }

    /**
     * 输入控件的错误描边。
     *
     * 平台文本边框（DarculaTextBorder 等）会读取 `JComponent.outline`：
     * 有焦点时把蓝色描边直接换成红色，不会出现蓝红两层边框；
     * 对不支持 outline 的容器（如 JBScrollPane）退回替换边框。
     */
    private class ErrorHighlight(val target: JComponent) {

        private val supportsOutline = target.border is ErrorBorderCapable
        private var originalBorder: Border? = null

        var isError: Boolean = false
            private set

        fun set(error: Boolean) {
            if (isError == error) {
                return
            }
            isError = error
            if (supportsOutline) {
                target.putClientProperty(OUTLINE_PROPERTY, if (error) "error" else null)
            } else if (error) {
                originalBorder = target.border
                target.border = BorderFactory.createCompoundBorder(
                    JBUI.Borders.customLine(VALIDATION_ERROR_RED),
                    originalBorder ?: JBUI.Borders.empty()
                )
            } else {
                target.border = originalBorder
                originalBorder = null
            }
            target.revalidate()
            target.repaint()
        }
    }

    /** 参数编辑模式：Form 逐字段、JSON 整段、Label 每个参数一个标签页。 */
    private data class ArgumentModeOption(
        val text: String,
        val color: Color,
        val icon: Icon?,
        val mode: ArgumentMode
    )

    /**
     * 模式下拉项渲染：图标 + 模式色文字，折叠显示与弹出列表共用一个渲染器。
     *
     * 与 Result 的数据类型下拉一致：ComboBox 绘制当前值时会调用 setForeground，
     * 这里固定返回模式色；列表项用平台选中背景，折叠显示由 ComboBox 自己绘制。
     */
    private inner class ArgumentModeRenderer : ListCellRenderer<ArgumentModeOption> {
        override fun getListCellRendererComponent(
            list: JList<out ArgumentModeOption>?,
            value: ArgumentModeOption?,
            index: Int,
            selected: Boolean,
            cellHasFocus: Boolean
        ): Component {
            val option = value ?: return JBLabel()
            // 折叠显示只放图标，不放文案；弹出列表仍展示图标 + 模式文字
            return object : JBLabel(if (index < 0) "" else option.text) {
                // ComboBox 绘制当前值时会 setForeground 覆盖模式色，这里固定返回
                override fun getForeground(): Color = option.color

                // 平台绘制当前值时会清空 JLabel 的 border，内边距必须由 insets 提供；
                // BasicLabelUI 排文本只走带参 getInsets(Insets)，而 JComponent 无 border 时
                // 该实现会把 insets 归零，所以两个版本都要覆写，左右留白对称才能居中
                override fun getInsets(): Insets = JBUI.insets(0, 2, 0, 2)

                override fun getInsets(insets: Insets?): Insets =
                    (insets ?: Insets(0, 0, 0, 0)).apply { set(0, JBUI.scale(2), 0, JBUI.scale(2)) }
            }.apply {
                icon = option.icon
                font = editorFont()
                iconTextGap = JBUI.scale(3)
                if (index < 0) {
                    // 折叠显示铺满整个下拉宽度，居中与下方图标列对齐
                    horizontalAlignment = SwingConstants.CENTER
                } else if (list != null) {
                    // 弹出列表需要可见的选中背景；折叠显示由 ComboBox 自己绘制
                    isOpaque = true
                    background = if (selected) list.selectionBackground else list.background
                }
            }
        }
    }

    /** Label 页的传参方式选项：Simple 字面量、Json 参数 JSON、Java 构造代码。 */
    private data class LabelModeOption(
        val text: String,
        val color: Color,
        val icon: Icon?,
        val mode: DebugLabelMode
    )

    /** Label 页模式列表渲染：图标 + 模式色文字，选中行用平台列表高亮。 */
    private inner class LabelModeRenderer : ListCellRenderer<LabelModeOption> {
        override fun getListCellRendererComponent(
            list: JList<out LabelModeOption>?,
            value: LabelModeOption?,
            index: Int,
            selected: Boolean,
            cellHasFocus: Boolean
        ): Component {
            val option = value ?: return JBLabel()
            return object : JBLabel(option.text) {
                // 列表绘制项时会 setForeground，这里固定返回模式色
                override fun getForeground(): Color = option.color

                override fun getInsets(): Insets = JBUI.insets(3, 6, 3, 8)

                override fun getInsets(insets: Insets?): Insets =
                    (insets ?: Insets(0, 0, 0, 0)).apply {
                        set(JBUI.scale(3), JBUI.scale(6), JBUI.scale(3), JBUI.scale(8))
                    }
            }.apply {
                icon = option.icon
                font = editorFont()
                iconTextGap = JBUI.scale(6)
                if (list != null) {
                    // 弹出列表需要可见的选中背景
                    isOpaque = true
                    background = if (selected) list.selectionBackground else list.background
                }
            }
        }
    }

    /**
     * 地址栏路径标签：手绘 baseUrl 与 path 两段文本。
     *
     * 两段使用同一前景色（与 Method 维度一致），分段只为拼接 baseUrl 与 path；
     * 不用 HTML `<font color>`：部分 LaF 下会被忽略；自绘还能在超出可用宽度时
     * 裁剪到标签边界，不覆盖右侧的执行/更多按钮。
     */
    private class RequestUrlLabel : JBLabel() {

        /** baseUrl 段；为空时不绘制。 */
        var baseText: String = ""
            set(value) {
                field = value
                repaint()
            }

        /** 接口 path 段；为空时不绘制。 */
        var pathText: String = ""
            set(value) {
                field = value
                repaint()
            }

        init {
            isOpaque = false
        }

        override fun paintComponent(g: Graphics) {
            if (baseText.isEmpty() && pathText.isEmpty()) return
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g2.clipRect(0, 0, width, height)
                g2.font = font
                val metrics = g2.fontMetrics
                var x = insets.left
                val baseline = insets.top +
                    (height - insets.top - insets.bottom - metrics.height) / 2 + metrics.ascent
                // 整段 URL 与 Method 维度同色，不再把 baseUrl 灰显
                g2.color = foreground
                if (baseText.isNotEmpty()) {
                    g2.drawString(baseText, x, baseline)
                    x += metrics.stringWidth(baseText)
                }
                if (pathText.isNotEmpty()) {
                    g2.drawString(pathText, x, baseline)
                }
            } finally {
                g2.dispose()
            }
        }
    }

    companion object {

        private const val CARD_ARGUMENTS = "arguments"
        private const val CARD_RESULT_PAGES = "result-pages"
        private const val CARD_ARGS_PANE_SPLIT = "args-pane-split"

        /** 统一分屏分组里的 Args 编辑页（Form/Json）页面 id。 */
        private const val ARGS_EDITOR_PAGE_ID = 100

        /** Label 模式各参数页的页面 id 基址：ARGS_PARAM_PAGE_BASE + parameter.index。 */
        private const val ARGS_PARAM_PAGE_BASE = 1000
        private const val CARD_FORM = "form"
        private const val CARD_JSON = "json"
        private const val CARD_LABEL = "label"
        // 「更多」菜单项及其悬停提示；Web server 开关已移到导航栏容器右键菜单
        private const val METHOD_PATH_OPTION = "Show method path"
        private const val METHOD_PATH_OPTION_HINT =
            "Show the method icon and the fully qualified method path instead of the HTTP method and URL"
        private val MORE_OPTIONS = listOf(METHOD_PATH_OPTION)
        // 参数模式下拉：Json 沿用 Result 的类型色，Label 用蓝色区分，Form 用中性灰弱化
        private val FORM_MODE_COLOR = JBColor(Color(0x6C707E), Color(0xCED0D6))
        private val JSON_MODE_COLOR = JBColor(Color(0x834DF0), Color(0xB589EC))
        private val LABEL_MODE_COLOR = JBColor(Color(0x3574F0), Color(0x548AF7))
        private const val ARGUMENT_MODE_HINT =
            "Switch between the form, JSON and per-parameter tab editors"

        /** 参数模式入口的悬停提示：图标不展示文案，提示里补充当前模式。 */
        private fun argumentModeHint(mode: ArgumentMode): String {
            val current = when (mode) {
                ArgumentMode.FORM -> "Form"
                ArgumentMode.JSON -> "Json"
                ArgumentMode.LABEL -> "Label"
            }
            return "$ARGUMENT_MODE_HINT (current: $current)"
        }
        // Label 页单参数的传参方式：Simple 字面量、Json 参数 JSON、Java 构造代码
        private val LABEL_MODE_OPTIONS: List<LabelModeOption> = listOf(
            LabelModeOption("Simple", FORM_MODE_COLOR, FormModeIcon, DebugLabelMode.SIMPLE),
            LabelModeOption(
                "Json",
                JSON_MODE_COLOR,
                JsonFileType.INSTANCE.icon ?: AllIcons.FileTypes.Text,
                DebugLabelMode.JSON
            ),
            LabelModeOption(
                "Java",
                LABEL_MODE_COLOR,
                JavaFileType.INSTANCE.icon ?: AllIcons.FileTypes.Java,
                DebugLabelMode.JAVA
            )
        )

        /** 传参方式对应的图标；用于参数标签上的模式入口。 */
        private fun labelModeIconOf(mode: DebugLabelMode): Icon =
            LABEL_MODE_OPTIONS.first { it.mode == mode }.icon ?: AllIcons.FileTypes.Text

        /** 参数标签的模式提示：说明当前模式，并提示点击图标切换。 */
        private fun labelModeHint(mode: DebugLabelMode): String = when (mode) {
            DebugLabelMode.SIMPLE ->
                "Simple mode: type a literal value; click the icon to switch mode"
            DebugLabelMode.JSON ->
                "Json mode: edit the parameter JSON; click the icon to switch mode"
            DebugLabelMode.JAVA ->
                "Java mode: write constructor code; click the icon to switch mode"
        }
        // 尚未由导航栏对齐时的内容区左缩进（逻辑像素）
        private const val DEFAULT_CONTENT_LEFT_INSET = 6
        // 图标按钮悬停：高亮背景在图标外留余量，水平方向更宽；按下加深一档，深浅主题各自可见
        private val ICON_BUTTON_HOVER_BACKGROUND = JBColor(Color(0xE9EBEE), Color(0x3F4248))
        private val ICON_BUTTON_PRESSED_BACKGROUND = JBColor(Color(0xD8DCE2), Color(0x4C5058))
        private const val ICON_BUTTON_HOVER_ARC = 8
        private const val ICON_BUTTON_HOVER_PADDING_X = 6
        private const val ICON_BUTTON_HOVER_PADDING_Y = 3
        // 方法展示胶囊：全局字号增量与方法徽标缩放
        private const val URL_FONT_DELTA = 1f
        private const val METHOD_BADGE_SCALE = 1.3f
        // 去掉类型名的包名前缀：java.util.List<demo.User> -> List<User>
        private val PACKAGE_PREFIX = Regex("""(?:[a-zA-Z_$][\w$]*\.)+([A-Z_$][\w$]*)""")
        // 表单注释列的预览长度（完整内容在 tooltip）
        private const val DESCRIPTION_PREVIEW_LENGTH = 16
        // 对象字段相对分组标题的缩进像素
        private const val FIELD_INDENT = 18
        // JSON 编辑器的虚拟文件名：扩展名决定语言与折叠构建器
        private const val JSON_EDITOR_FILE_NAME = "lucky-arguments.json"
        // Label 模式单参数编辑器的虚拟文件名前缀，扩展名同样决定 JSON 语言
        private const val LABEL_EDITOR_FILE_PREFIX = "lucky-argument-"

        /** 参数校验错误色与字体：与 Result 失败态一致，深浅主题都可读。 */
        private val VALIDATION_ERROR_RED = JBColor(Color(0xC0392B), Color(0xF28B82))
        private val VALIDATION_ERROR_FONT: Font =
            UIUtil.getLabelFont().deriveFont(Font.PLAIN, 11f)

        /** IntelliJ 平台标准错误描边属性；值 `error` 会把焦点蓝边换成红色。 */
        private const val OUTLINE_PROPERTY = "JComponent.outline"

        // 日志由子进程持续写入；轮询间隔太长会让启动中的日志看起来卡住。
        private const val REFRESH_INTERVAL_MILLIS = 300L

        /** 请求结束后等待 stdout 落盘的时延，避免最后几行日志被截在窗口之外。 */
        private const val LOG_WINDOW_CLOSE_DELAY_MILLIS = 500L

        /** 代码历史防抖：停止输入这么久后记录一个版本。 */
        private const val HISTORY_FLUSH_DELAY_MILLIS = 800L
    }
}

/**
 * 参数区标题胶囊：与 Result/Logs 选中标签同款。
 *
 * 主题选中底色 + 1px 主题描边 + 平台圆角；字号取参数区的编辑器字体，
 * 与下方参数行保持同一排版。
 */
private class ArgsTab(
    text: String,
    font: Font,
    private val onClick: () -> Unit = {}
) : JComponent(), HeaderTabDragTarget {

    /** 拖动排序回调：Args 胶囊与参数/结果标签页在同一行拖动换位。 */
    override var dragHandler: TabDragHandler? = null

    private var draggingVisual = false

    override fun setDraggingVisual(dragging: Boolean) {
        if (draggingVisual == dragging) return
        draggingVisual = dragging
        repaint()
    }

    override fun isDraggingVisualForTest(): Boolean = draggingVisual

    private val label = text

    private val icon: Icon = ArgsTabIcon

    /** 图标与文字间距：与参数标签的模式图标保持一致。 */
    private val iconTextGap = JBUI.scale(4)

    var isSelected: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            repaint()
        }

    private var hovered = false

    /** 供测试读取鼠标是否悬停在标签上。 */
    val hoveredForTest: Boolean get() = hovered

    /** 供测试读取标题左侧图标。 */
    val iconForTest: Icon get() = icon

    init {
        this.font = font
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        // 同一个 MouseAdapter 同时注册到 MouseListener 与 MouseMotionListener：
        // 拖动事件（mouseDragged）只派发给 MouseMotionListener
        val interaction = object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                updateHovered(true)
            }

            override fun mouseExited(e: MouseEvent) {
                updateHovered(false)
            }

            override fun mousePressed(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e)) {
                    dragHandler?.onTabPressed(this@ArgsTab, e)
                }
            }

            override fun mouseDragged(e: MouseEvent) {
                dragHandler?.onTabDragged(this@ArgsTab, e)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (dragHandler?.onTabReleased(this@ArgsTab, e) == true) {
                    return
                }
                if (SwingUtilities.isLeftMouseButton(e) && contains(e.point)) {
                    onClick()
                }
            }
        }
        addMouseListener(interaction)
        addMouseMotionListener(interaction)
        addComponentListener(object : ComponentAdapter() {
            override fun componentHidden(e: ComponentEvent) {
                clearHoverState()
            }
        })
    }

    /** 清掉悬停态；标签被重建或重新挂载时避免残留悬停底色。 */
    internal fun clearHoverState() {
        updateHovered(false)
    }

    override fun addNotify() {
        super.addNotify()
        clearHoverState()
    }

    override fun removeNotify() {
        clearHoverState()
        super.removeNotify()
    }

    private fun updateHovered(value: Boolean) {
        if (hovered == value) return
        hovered = value
        repaint()
    }

    override fun getPreferredSize(): Dimension {
        val metrics = getFontMetrics(font)
        val insets = JBUI.insets(5, 12)
        return Dimension(
            insets.left + icon.iconWidth + iconTextGap + metrics.stringWidth(label) + insets.right,
            maxOf(metrics.height, icon.iconHeight) + insets.top + insets.bottom
        )
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            if (draggingVisual) {
                // 便签被“拎起”后，原位置只留半透明占位，悬浮影子在浮层跟随指针
                g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, TAB_DRAG_SOURCE_ALPHA)
            }
            val arc = JBUI.scale(SelectedTabStyle.arc).toFloat()
            // 半像素偏移让 1px 描边落在整像素上，圆角边缘不发虚
            val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
            if (isSelected || hovered || draggingVisual) {
                g2.color = if (isSelected) SelectedTabStyle.background else SelectedTabStyle.hoverBackground
                g2.fill(shape)
            }
            if (isSelected) {
                g2.color = SelectedTabStyle.border
                g2.stroke = BasicStroke(1f)
                g2.draw(shape)
            }
            // 图标 + 文字整体居中，图标垂直居中
            g2.font = font
            val metrics = g2.fontMetrics
            val contentWidth = icon.iconWidth + iconTextGap + metrics.stringWidth(label)
            val startX = (width - contentWidth) / 2
            icon.paintIcon(this, g2, startX, (height - icon.iconHeight) / 2)
            g2.color = UIUtil.getLabelForeground()
            g2.drawString(
                label,
                startX + icon.iconWidth + iconTextGap,
                (height - metrics.height) / 2 + metrics.ascent
            )
        } finally {
            g2.dispose()
        }
    }
}

/**
 * Args 便签图标：圆角方框内放一个向右箭头，表示方法调用的入参传递。
 *
 * 矢量绘制不依赖位图，HiDPI 下同样清晰；方框用中性灰、箭头用 Label 模式蓝，
 * 与左侧入口条的模式图标配色一致。历史详情与对比页签同样复用。
 */
internal object ArgsTabIcon : Icon {
    private val FRAME = JBColor(Color(0x6C707E), Color(0xCED0D6))
    private val ARROW = JBColor(Color(0x3574F0), Color(0x548AF7))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            // 在 16x16 逻辑网格里绘制，整体按图标尺寸缩放以适配 HiDPI
            g2.translate(x, y)
            val scale = getIconWidth() / 16.0
            g2.scale(scale, scale)
            // 圆角方框：与 Logs 图标终端外框保持完全一致的尺寸
            g2.color = FRAME
            g2.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(RoundRectangle2D.Float(1.5f, 3f, 13f, 10f, 2.2f, 2.2f))
            // 蓝色右箭头：适当放大以匹配更大的方框
            g2.color = ARROW
            g2.stroke = BasicStroke(1.75f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(Line2D.Float(4.8f, 8f, 10.7f, 8f))
            val head = Path2D.Float().apply {
                moveTo(8.9f, 6.0f)
                lineTo(11.2f, 8f)
                lineTo(8.9f, 10.0f)
            }
            g2.draw(head)
        } finally {
            g2.dispose()
        }
    }
}

/** 侧边栏与结果标签图标的中性灰主体：彩色方案 A 只给关键细节上色。 */
private val TAB_ICON_BODY = JBColor(Color(0x6C707E), Color(0xCED0D6))

/**
 * Result 图标：表格 + 眼睛徽标。
 *
 * 表格轮廓保持中性灰，表头线与眼睛徽标用蓝色点缀，
 * 与 Result 页的数据主色一致；矢量绘制适配 HiDPI。历史对比页签同样复用。
 */
internal object ResultTabIcon : Icon {
    private val ACCENT = JBColor(Color(0x3574F0), Color(0x548AF7))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            g2.translate(x, y)
            val scale = getIconWidth() / 16.0
            g2.scale(scale, scale)
            // 表格外框：右下角留给眼睛徽标，不闭合
            g2.color = TAB_ICON_BODY
            g2.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val frame = Path2D.Float().apply {
                moveTo(14.4, 8.4)
                lineTo(14.4, 4.2)
                quadTo(14.4, 2.6, 12.8, 2.6)
                lineTo(3.2, 2.6)
                quadTo(1.6, 2.6, 1.6, 4.2)
                lineTo(1.6, 11.8)
                quadTo(1.6, 13.4, 3.2, 13.4)
                lineTo(8.2, 13.4)
            }
            g2.draw(frame)
            // 表头线：蓝色点缀
            g2.color = ACCENT
            g2.draw(Line2D.Float(2.2f, 5.4f, 13.8f, 5.4f))
            // 列分隔线：中性灰
            g2.color = TAB_ICON_BODY
            g2.stroke = BasicStroke(1.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(Line2D.Float(5.6f, 5.4f, 5.6f, 13.4f))
            g2.draw(Line2D.Float(9.4f, 2.6f, 9.4f, 5.4f))
            // 眼睛徽标：蓝色点缀
            g2.color = ACCENT
            val eye = Path2D.Float().apply {
                moveTo(8.9, 12.4)
                quadTo(11.6, 9.4, 14.3, 12.4)
                quadTo(11.6, 15.4, 8.9, 12.4)
                closePath()
            }
            g2.stroke = BasicStroke(1.15f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(eye)
            g2.fill(Ellipse2D.Float(10.55f, 11.35f, 2.1f, 2.1f))
        } finally {
            g2.dispose()
        }
    }
}

/**
 * Script 图标：两个圆环与两个 "1"。
 *
 * 圆环保持中性灰，两个 "1" 用琥珀橙色点缀，
 * 与 Script 页的代码感呼应；矢量绘制适配 HiDPI。历史对比页签同样复用。
 */
internal object ScriptTabIcon : Icon {
    private val ACCENT = JBColor(Color(0xD97706), Color(0xE8A33D))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            g2.translate(x, y)
            val scale = getIconWidth() / 16.0
            g2.scale(scale, scale)
            // 两个圆环：中性灰
            g2.color = TAB_ICON_BODY
            g2.stroke = BasicStroke(1.25f)
            g2.draw(Ellipse2D.Float(11.0f - 1.825f, 4.1f - 1.825f, 3.65f, 3.65f))
            g2.draw(Ellipse2D.Float(5.0f - 1.825f, 11.9f - 1.825f, 3.65f, 3.65f))
            // 两个 "1"：琥珀色点缀
            g2.color = ACCENT
            val one1 = Path2D.Float().apply {
                moveTo(5.02, 1.35)
                lineTo(5.86, 1.35)
                lineTo(5.86, 6.99)
                lineTo(4.96, 6.99)
                lineTo(4.96, 2.75)
                lineTo(3.34, 3.30)
                lineTo(3.08, 2.42)
                closePath()
            }
            g2.fill(one1)
            val one2 = Path2D.Float().apply {
                moveTo(11.02, 9.05)
                lineTo(11.86, 9.05)
                lineTo(11.86, 14.64)
                lineTo(10.96, 14.64)
                lineTo(10.96, 10.45)
                lineTo(9.34, 11.00)
                lineTo(9.08, 10.12)
                closePath()
            }
            g2.fill(one2)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * Logs 图标：终端窗口 + 提示符 ">_"。
 *
 * 终端外框保持中性灰，提示符用青绿色点缀，
 * 与日志输出的语义呼应；矢量绘制适配 HiDPI。
 */
private object LogsTabIcon : Icon {
    private val ACCENT = JBColor(Color(0x0E9F8A), Color(0x3FC7B0))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            g2.translate(x, y)
            val scale = getIconWidth() / 16.0
            g2.scale(scale, scale)
            // 终端外框：中性灰
            g2.color = TAB_ICON_BODY
            g2.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(RoundRectangle2D.Float(1.5f, 3f, 13f, 10f, 2.2f, 2.2f))
            // 提示符 >_：青绿色点缀
            g2.color = ACCENT
            g2.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val chevron = Path2D.Float().apply {
                moveTo(4.7, 5.8)
                lineTo(6.9, 7.95)
                lineTo(4.7, 10.1)
            }
            g2.draw(chevron)
            g2.draw(Line2D.Float(8.3f, 10.1f, 10.9f, 10.1f))
        } finally {
            g2.dispose()
        }
    }
}

/**
 * 刷新工具栏动作；尚未挂到容器上的工具栏直接跳过。
 *
 * IDEA 2026.3 起，新建的工具栏会在 `addNotify` 时自动展开动作，此时手动更新
 * 会被平台忽略并记录 WARN；等它被加入容器后由平台完成首次更新。
 */
private fun ActionToolbar.updateActionsIfMounted() {
    if (component.parent != null) {
        updateActionsAsync()
    }
}

/**
 * Label 模式图标：三条参数滑杆与错位滑块，表示逐项调整参数值。
 *
 * 配色跟随 Label 模式文字（蓝色滑块 + 中性灰滑轨），
 * 矢量绘制在 HiDPI 下同样清晰。
 */
private object LabelModeIcon : Icon {
    private val TRACK = JBColor(Color(0x9AA0AE), Color(0x8B909B))
    private val KNOB = JBColor(Color(0x3574F0), Color(0x548AF7))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            // 在 16x16 逻辑网格里绘制，整体按图标尺寸缩放以适配 HiDPI
            g2.translate(x, y)
            val scale = getIconWidth() / 16.0
            g2.scale(scale, scale)
            // 三条滑轨
            g2.color = TRACK
            g2.stroke = BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            for (trackY in floatArrayOf(4f, 8f, 12f)) {
                g2.draw(Line2D.Float(2.2f, trackY, 13.8f, trackY))
            }
            // 错位滑块：蓝色圆点压在滑轨上
            g2.color = KNOB
            val knobs = arrayOf(
                floatArrayOf(10.2f, 4f),
                floatArrayOf(5.6f, 8f),
                floatArrayOf(11.2f, 12f)
            )
            for (knob in knobs) {
                g2.fill(Ellipse2D.Float(knob[0] - 1.9f, knob[1] - 1.9f, 3.8f, 3.8f))
            }
        } finally {
            g2.dispose()
        }
    }
}

/**
 * Form 模式图标：一张带表头与字段行的表单卡片。
 *
 * 与 Label 的双卡片区分：这里强调「同一张表单内逐字段填写」——
 * 圆角外框是表单，横线是表头，下方两行由竖线分成字段名列与输入值列。
 * 配色跟随 Form 模式文字（中性灰），矢量绘制在 HiDPI 下同样清晰。
 */
private object FormModeIcon : Icon {
    private val FRAME = JBColor(Color(0x6C707E), Color(0xCED0D6))
    private val FIELD = JBColor(Color(0x9AA0AE), Color(0x8B909B))

    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            // 表单外框：12x12 圆角矩形，四周留 2px 与其它模式图标对齐
            g2.color = FRAME
            g2.stroke = BasicStroke(JBUIScale.scale(1.3f))
            g2.draw(
                RoundRectangle2D.Float(
                    x + JBUIScale.scale(2f), y + JBUIScale.scale(2f),
                    JBUIScale.scale(12f), JBUIScale.scale(12f),
                    JBUIScale.scale(2.6f), JBUIScale.scale(2.6f)
                )
            )
            // 表头：整宽横线，把表单与普通字段列表区分开
            g2.stroke = BasicStroke(JBUIScale.scale(1.2f))
            g2.drawLine(
                x + JBUI.scale(4), y + JBUI.scale(5),
                x + JBUI.scale(12), y + JBUI.scale(5)
            )
            // 字段区：标签列与输入列之间一条竖分隔线
            g2.color = FIELD
            g2.stroke = BasicStroke(JBUIScale.scale(1f))
            g2.drawLine(
                x + JBUI.scale(7), y + JBUI.scale(7),
                x + JBUI.scale(7), y + JBUI.scale(13)
            )
            // 两行字段：每行左侧字段名短线、右侧输入值短线
            g2.stroke = BasicStroke(JBUIScale.scale(1.2f))
            for (row in intArrayOf(8, 11)) {
                g2.drawLine(
                    x + JBUI.scale(4), y + JBUI.scale(row),
                    x + JBUI.scale(6), y + JBUI.scale(row)
                )
                g2.drawLine(
                    x + JBUI.scale(8), y + JBUI.scale(row),
                    x + JBUI.scale(12), y + JBUI.scale(row)
                )
            }
        } finally {
            g2.dispose()
        }
    }
}
