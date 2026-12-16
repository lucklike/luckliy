package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.ScreenUtil
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.expr.ResultExpressionRegistry
import com.luckyframework.idea.debug.expr.ResultJsonModel
import com.luckyframework.idea.debug.invoke.DebugJsonPsiCopySupport
import java.awt.AlphaComposite
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.LinearGradientPaint
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.KeyStroke
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.Timer

/**
 * Result 页的 SpEL 表达式栏：已应用表达式的胶囊 + 单行输入框（回车提交）。
 *
 * 表达式全部以当前结果为 `#root`，求值失败时保留输入便于修改；胶囊只允许
 * 关闭最后一条（表达式按顺序叠加，取消也必须按顺序），最后一条还可以双击
 * 取回输入框继续编辑。输入框是纯文本编辑器，
 * SpEL 高亮由 [ResultExpressionHighlighter] 直接画在标记模型上，补全上下文
 * 按虚拟文件名登记到 [ResultExpressionRegistry]。
 *
 * 输入结构检查复用注解 SpEL 的 [com.luckyframework.idea.spel.lexer.SpelSyntaxParser]，
 * 错误直接显示在输入框下方；空表达式等提交校验仍通过 [onError] 上报，由视图统一弹窗提示。
 *
 * 胶囊行按可用宽度折叠：只显示放得下的尾部若干条，更早的表达式收进 `+N` 只读列表；
 * 单条本身超出可用宽度时在胶囊内按像素省略，保证最后一条（唯一可关闭/可编辑）始终可见。
 *
 * 求值与取消的动画都做在胶囊内部：提交后表达式先以尾部待定胶囊显示，
 * 内部循环扫光；成功后落定为正式胶囊并扫光一次；关闭时先把结果还原做完，
 * 再用同一道光带从右往左收回、胶囊随之淡出（重活排在动画前，不冻动画）。
 */
internal class ResultExpressionBar(
    private val project: Project,
    /** 提交一条表达式；返回 false 表示视图拒绝求值（不落待定胶囊）。 */
    private val onApply: (String) -> Boolean,
    private val onRemoveLast: () -> Unit,
    /** 双击最后一条胶囊：取回输入框编辑，调用方负责同时取消该条表达式。 */
    private val onEditLast: () -> Unit = {},
    private val onError: (String) -> Unit = {}
) : JPanel(BorderLayout(JBUI.scale(4), 0)), Disposable {

    /** 每个表达式栏独立的虚拟文件名：补全按文件名取 `#root` 的 JSON 结构。 */
    private val fileName = "${FILE_PREFIX}${COUNTER.incrementAndGet()}.txt"

    /**
     * 表达式输入框背后的虚拟 PSI 文件。
     *
     * EditorTextField 的编辑器会被 daemon 当作活跃编辑器收集，创建高亮 pass
     * 之前平台会断言文档已提交。默认创建的 LightVirtualFile 事件系统关闭，
     * 文档改动不会被 PsiDocumentManager 提交，会一直留在未提交集合里，
     * daemon 每轮检查都会在 `TextEditorBackgroundHighlighter.createPasses` 报
     * 文档未提交的错误。这里显式开启事件系统，让文档像普通文件一样异步提交。
     */
    private val psiFile: PsiFile = ApplicationManager.getApplication().runReadAction(
        Computable {
            PsiFileFactory.getInstance(project)
                .createFileFromText(
                    fileName,
                    PlainTextFileType.INSTANCE,
                    "",
                    System.currentTimeMillis(),
                    true,
                    false
                )
                .also { DebugJsonPsiCopySupport.bindOriginalFile(it) }
        }
    )

    /**
     * 输入框背后的文档。
     *
     * 2026.3 起 `FileDocumentManager.getDocument` 要求读访问（内部走
     * `InternalPsiVersioning.assertReadAccessOrVersionedEnvironment`）；
     * 表达式栏在 EDT 上构建时没有读锁，必须先在读操作里取出文档再交给编辑器。
     */
    private val document: Document? = ApplicationManager.getApplication().runReadAction(
        Computable { psiFile.viewProvider.document }
    )

    /** 当前编辑器上的高亮；编辑器重建时替换。 */
    private var highlighter: ResultExpressionHighlighter? = null

    private val pillsPanel = JPanel(FlowLayout(FlowLayout.LEFT, PILL_GAP, 0)).apply {
        isOpaque = false
        isVisible = false
    }

    private val applied = ArrayList<String>()

    /** 当前宽度下的折叠方案：显示尾部几条、折叠几条、最后一条的文本宽度上限。 */
    private var pillPlan = PillPlan(emptyList(), 0, null)

    /** 胶囊完整宽度缓存：宽度只与表达式、可关闭、待定状态相关，可反复复用。 */
    private val pillWidthCache = HashMap<PillKey, Int>()

    /** 输入结构检查的最新结果；null 表示没有错误。 */
    private var syntaxError: String? = null

    /** 输入框是否持有焦点：空输入时描边显示焦点蓝。 */
    private var inputFocused = false

    /** 求值进行中：忽略重复提交。 */
    private var busy = false

    /** 正在求值的表达式：显示为待定胶囊，结果返回前一直扫光。 */
    private var pendingExpression: String? = null

    /** 待定胶囊当前的扫光相位：胶囊行重建时从最新位置接着走。 */
    private var pendingPhase = 0f

    /** 下一次 [setApplied] 是否为求值成功：让新胶囊播一次落定扫光。 */
    private var settleOnApply = false

    /** 待执行的落定收尾（结果美化）：扫光播完后执行，可跨胶囊行重建。 */
    private var onSettled: (() -> Unit)? = null

    /** 关闭动画进行中：重复点击合并成一次。 */
    private var closing = false

    /**
     * 关闭动画期间视图已经还原的模型：动画结束后再重建胶囊行。
     *
     * 点 × 先同步还原结果，胶囊行再保持原样把退场动画播完，
     * 不会出现“动画结束了数据才变”或“数据没变动画先结束”。
     */
    private var deferredApplied: List<String>? = null

    /** 退场动画的代次：胶囊行被外部刷新后，旧动画的回调不再执行关闭。 */
    private var closeToken = 0

    /** 控件已释放：退场动画结束后不再回调视图。 */
    private var disposed = false

    private val metaFont: Font = runCatching {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val size = (scheme.editorFontSize - 1).coerceAtLeast(11).toFloat()
        UIUtil.getLabelFont().deriveFont(Font.PLAIN, size)
    }.getOrDefault(UIUtil.getLabelFont())

    private val pillFont: Font = metaFont.deriveFont(Font.BOLD)

    private val inputField = object : DebugEditorTextField(
        document,
        project,
        PlainTextFileType.INSTANCE
    ) {
        /**
         * 编辑器不画自己的边框：整个表达式行由 [inputShell] 画圆角背景，
         * 平台默认边框会在圆角里切出直角。
         */
        override fun shouldHaveBorder(): Boolean = false
    }.apply {
        setOneLineMode(true)
        // 不能把最小尺寸设为 (0,0)：表达式超宽时 GridBagLayout 会回退到最小尺寸布局，
        // 行高按最小高度 0 计算，输入框被整块置为 0x0，表达式完全不可见。
        // 宽度交给 GridBagLayout 压缩，最小高度保持平台默认（编辑器行高）。
        // 输入框边框由外层容器绘制，编辑器本身保持无边框
        border = JBUI.Borders.empty()
        // 编辑器生命周期随表达式栏：由平台的 Disposer 统一释放
        setDisposedWith(this@ResultExpressionBar)
        // 焦点事件由 EditorTextField 从内部的文字组件转发过来：
        // 聚焦且未输入时描边变蓝，离开后回落
        addFocusListener(object : FocusAdapter() {
            override fun focusGained(event: FocusEvent) = updateInputFocus(true)

            override fun focusLost(event: FocusEvent) = updateInputFocus(false)
        })
        addSettingsProvider { editor ->
            editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
            editor.settings.apply {
                isLineNumbersShown = false
                isFoldingOutlineShown = false
                isUseSoftWraps = false
                isCaretRowShown = false
                isWhitespacesShown = false
                isRightMarginShown = false
                additionalLinesCount = 0
                additionalColumnsCount = 0
            }
            editor.setVerticalScrollbarVisible(false)
            // 单行编辑器只有一行高度：AS_NEEDED 的水平滚动条一旦因表达式超宽而出现，
            // 就会把这一行挤出视口，导致整条表达式不可见。
            // 横向滚动交给编辑器跟随光标完成（平台单行输入框的默认行为）。
            editor.setHorizontalScrollbarVisible(false)
            // 编辑器自带的边框/焦点框会在圆角背景里切出直角，统一清掉
            (editor as? EditorEx)?.setBorder(null)
            editor.contentComponent.border = JBUI.Borders.empty()
            (editor.component as? JScrollPane)?.apply {
                border = JBUI.Borders.empty()
                viewportBorder = null
            }
            // 编辑器重建后旧组件的焦点丢失事件不会到达，状态以新组件的实际焦点为准
            updateInputFocus(editor.contentComponent.hasFocus())
            // 高亮必须挂在 settings provider 上：setEnabled/setViewer 触发的
            // resetEditor 会直接重建编辑器且不再回调 onEditorAdded，
            // 而 provider 在每次 createEditor 时都会执行（首次创建与每次重建）
            installHighlighter(editor)
            installEnterHandler(editor)
        }
    }

    /**
     * 输入框整体：胶囊与输入区共用一个圆角背景。
     *
     * 背景与描边由面板自己绘制：圆角取面板高度（两端半圆），与胶囊的圆角一致；
     * 编辑器不再画自己的边框与背景框，两者之间只靠留白分隔。
     * 点击空白区域时把焦点交回输入框。
     */
    private val inputShell = object : JPanel(GridBagLayout()) {

        /** 描边色：常态中性、语法错误红、语法正确绿、空输入聚焦蓝。 */
        var lineColor: Color = SHELL_LINE
            set(value) {
                if (field == value) {
                    return
                }
                field = value
                repaint()
            }

        init {
            isOpaque = false
            // 动态主题色：编辑器配色可能独立于 UI 主题，亮色下不能用编辑器背景
            background = JBColor.PanelBackground
            border = shellPadding
            addMouseListener(object : MouseAdapter() {
                override fun mousePressed(event: MouseEvent) = requestInputFocus()
            })
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = background
                val arc = height
                g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            } finally {
                g2.dispose()
            }
        }

        override fun paintBorder(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = lineColor
                val arc = height
                g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
            } finally {
                g2.dispose()
            }
        }

    }

    /** 输入结构错误提示：位于输入框下方，不挤占输入区。 */
    private val syntaxLabel = JBLabel().apply {
        isOpaque = false
        isVisible = false
        font = metaFont
        foreground = SYNTAX_ERROR_COLOR
        border = JBUI.Borders.emptyTop(2)
    }

    init {
        isOpaque = true
        background = JBColor.PanelBackground
        // 顶部留出与胶囊行的间距：胶囊行贴得太紧时会压住输入框的圆角上边框
        border = JBUI.Borders.empty(8, 8, 2, 6)
        isVisible = false
        inputShell.add(
            pillsPanel,
            GridBagConstraints().apply {
                gridx = 0
                gridy = 0
                anchor = GridBagConstraints.WEST
                insets = JBUI.insets(0, 0, 0, PILL_ROW_INSET)
            }
        )
        inputShell.add(
            inputField,
            GridBagConstraints().apply {
                gridx = 1
                gridy = 0
                weightx = 1.0
                fill = GridBagConstraints.HORIZONTAL
                anchor = GridBagConstraints.WEST
            }
        )
        add(inputShell, BorderLayout.CENTER)
        add(syntaxLabel, BorderLayout.SOUTH)
        // 可用宽度决定显示几条胶囊：尺寸变化后重新折叠，方案不变时内部直接返回
        inputShell.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) = rebuildPills()
        })
        inputField.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) = refreshSyntaxError()
        })
    }

    /**
     * 刷新已应用的表达式胶囊；只有最后一条带关闭按钮。
     *
     * [onSettled] 在最后一条胶囊的落定扫光播完后执行（未播动画时立即执行），
     * 供调用方把整篇格式化这类重活排到动画之后。
     */
    fun setApplied(expressions: List<String>, onSettled: (() -> Unit)? = null) {
        if (closing) {
            // 关闭动画期间：结果已经还原，胶囊行先保持原样把退场动画播完
            deferredApplied = expressions.toList()
            if (onSettled != null) {
                this.onSettled = onSettled
            }
            return
        }
        // 刚求值成功的待定胶囊落定为正式胶囊：扫光完成一次后收起
        val settle = settleOnApply && expressions.isNotEmpty()
        settleOnApply = false
        if (onSettled != null) {
            this.onSettled = onSettled
        }
        pendingExpression = null
        pendingPhase = 0f
        applied.clear()
        applied.addAll(expressions)
        rebuildPills(force = true, settleLast = settle)
    }

    /**
     * 切换求值状态：进入时只禁用输入，退出时按 [success] 处置待定胶囊。
     *
     * 成功时待定胶囊由随后的 [setApplied] 落定为正式胶囊，并扫光一次；
     * 失败时摘掉待定胶囊、把表达式还回输入框，方便修改后重新提交。
     */
    fun setBusy(value: Boolean, success: Boolean = true) {
        if (busy == value) {
            return
        }
        busy = value
        if (!value) {
            if (success) {
                settleOnApply = pendingExpression != null
            } else {
                discardPending()
            }
        }
        applyShellBorder()
        // isEnabled 切换会重建内部编辑器；高亮器由 settings provider 随之重装
        inputField.isEnabled = !value
    }

    /**
     * 进入求值：表达式从输入框挪进尾部待定胶囊，在胶囊内部循环扫光，
     * 输入框暂时清空；结果返回前不新增正式胶囊。
     */
    private fun beginPending(expression: String) {
        cancelPendingClose()
        pendingExpression = expression
        pendingPhase = 0f
        settleOnApply = false
        if (inputField.text.isNotEmpty()) {
            inputField.text = ""
        }
        rebuildPills(force = true)
    }

    /** 求值失败或被丢弃：摘掉待定胶囊，表达式回到输入框便于修改。 */
    private fun discardPending() {
        val expression = pendingExpression ?: return
        cancelPendingClose()
        pendingExpression = null
        pendingPhase = 0f
        if (inputField.text.isEmpty()) {
            inputField.text = expression
        }
        rebuildPills(force = true)
    }

    /** 胶囊行被外部刷新：退场动画作废，先落定视图已经还原的模型再继续。 */
    private fun cancelPendingClose() {
        closeToken++
        closing = false
        val expressions = deferredApplied ?: return
        deferredApplied = null
        applied.clear()
        applied.addAll(expressions)
    }

    /** 求值成功后清空输入，等待下一条表达式。 */
    fun clearInput() {
        if (inputField.text.isNotEmpty()) {
            inputField.text = ""
        }
    }

    /** 双击胶囊编辑：表达式回填到输入框，光标放到末尾等待修改。 */
    fun beginEdit(expression: String) {
        // 赋值会触发文档监听，语法错误提示随新内容即时刷新
        inputField.text = expression
        requestInputFocus()
    }

    fun requestInputFocus() {
        // 刚展开时布局尚未执行，推迟一拍再聚焦并强制创建编辑器
        ApplicationManager.getApplication().invokeLater {
            if (isShowing) {
                inputField.requestFocusInWindow()
            }
            inputField.getEditor(true)?.let { editor ->
                editor.caretModel.moveToOffset(editor.document.textLength)
            }
        }
    }

    /** 登记当前 `#root` 的结构；结果变化时更新，补全即时生效。 */
    fun registerModels(runtime: ResultJsonModel?, declared: ResultJsonModel?) {
        ResultExpressionRegistry.register(
            fileName,
            ResultExpressionRegistry.Context(runtime = runtime, declared = declared)
        )
    }

    fun updateModels(runtime: ResultJsonModel?, declared: ResultJsonModel?) {
        ResultExpressionRegistry.update(fileName, runtime, declared)
    }

    internal fun fileNameForTest(): String = fileName

    internal fun pillsParentForTest(): Any? = pillsPanel.parent

    internal fun inputParentForTest(): Any? = inputField.parent

    /** 输入框内不应再有执行按钮：提交只由回车触发。 */
    internal fun executeButtonCountForTest(): Int =
        inputShell.components.count { it is JBLabel && it.icon == AllIcons.Actions.Execute }

    internal fun appliedForTest(): List<String> = applied.toList()

    internal fun inputTextForTest(): String = inputField.text

    /** 强制创建当前编辑器，测试用来观察重建前后的高亮器归属。 */
    internal fun ensureEditorForTest(): Editor? = inputField.getEditor(true)

    internal fun currentEditorForTest(): Editor? = inputField.getEditor(false)

    internal fun highlighterEditorForTest(): Editor? = highlighter?.editorForTest()

    internal fun highlightCountForTest(): Int = highlighter?.highlightCountForTest() ?: 0

    internal fun syntaxErrorForTest(): String? = syntaxError

    internal fun shellLineColorForTest(): Color = inputShell.lineColor

    /** 待定胶囊实际显示的文本：null 表示没有正在求值的表达式。 */
    internal fun pendingPillTextForTest(): String? =
        pillsPanel.components.filterIsInstance<PendingExpressionPill>().firstOrNull()?.displayText

    /** 待定胶囊内部的扫光是否在走。 */
    internal fun pendingPillAnimatingForTest(): Boolean =
        pillsPanel.components.filterIsInstance<PendingExpressionPill>().firstOrNull()?.isAnimating == true

    /** 关闭动画是否已开始、正在等退场结束。 */
    internal fun closingForTest(): Boolean = closing

    /** 立即把胶囊退场动画推到终点：测试不依赖真实时钟。 */
    internal fun finishPillExitForTest() {
        pillsPanel.components.filterIsInstance<ExpressionPill>().forEach { it.finishExitForTest() }
    }

    /** 点击最后一条胶囊的关闭按钮：走完整的退场动画。 */
    internal fun closePillAnimatedForTest() = requestClose()

    /**
     * 模拟焦点进出：EditorTextField 收到内容组件的焦点事件后会转发给登记的监听器，
     * 测试直接走这个公开入口，避开 KeyboardFocusManager 的拦截。
     */
    internal fun focusInputForTest(focused: Boolean) {
        val event = FocusEvent(
            inputField,
            if (focused) FocusEvent.FOCUS_GAINED else FocusEvent.FOCUS_LOST
        )
        if (focused) inputField.focusGained(event) else inputField.focusLost(event)
    }

    internal fun setInputForTest(text: String) {
        inputField.text = text
    }

    internal fun submitForTest() = submit()

    internal fun closeLastForTest() = onRemoveLast()

    internal fun pillCountForTest(): Int = pillsPanel.componentCount

    /** 当前宽度下直接显示的表达式（不含 `+N` 折叠提示）。 */
    internal fun visiblePillsForTest(): List<String> = pillPlan.shown

    /** 胶囊行可用的像素宽度；首次布局前为 -1。 */
    internal fun pillsBudgetForTest(): Int = pillsBudget()

    /** 胶囊行向布局请求的宽度：超过可用宽度就会被圆角壳裁掉。 */
    internal fun pillsRowWidthForTest(): Int = pillsPanel.preferredSize.width

    /** 最后一条胶囊实际显示的文本：超宽时已按像素省略。 */
    internal fun lastPillTextForTest(): String? = lastPill()?.displayText

    internal fun lastPillWidthForTest(): Int? = lastPill()?.preferredSize?.width

    internal fun lastPillClosableForTest(): Boolean = lastPill()?.closable == true

    private fun lastPill(): ExpressionPill? =
        pillsPanel.components.lastOrNull() as? ExpressionPill

    /**
     * 关闭最后一条胶囊：先把结果还原做完，再启动退场动画。
     *
     * 结果渲染（文本切换、格式化）是 EDT 上的同步重活，排在动画前面做掉；
     * 动画播放时 EDT 已经空闲，不会被冻住，数据也不会落后于动画。
     * 视图给回的新模型先记进 [deferredApplied]，胶囊行保持原样把动画播完，
     * 退场结束再按新模型重建。
     *
     * 重复点击由 [closing] 合并；胶囊行在动画期间被外部刷新时，
     * 代次变化让旧回调失效，不会延迟误删新表达式。
     */
    private fun requestClose() {
        if (closing) {
            return
        }
        val pill = lastPill()
        if (pill == null) {
            onRemoveLast()
            return
        }
        closing = true
        deferredApplied = null
        val token = ++closeToken
        // 数据先还原：文本切换等重活先做掉，动画开始后不再被结果渲染挤占
        if (!disposed) {
            onRemoveLast()
        }
        pill.playExit {
            if (token != closeToken) {
                return@playExit
            }
            closing = false
            val expressions = deferredApplied
            deferredApplied = null
            if (expressions != null) {
                applied.clear()
                applied.addAll(expressions)
                rebuildPills(force = true)
            } else if (!disposed) {
                // 视图没有给出新模型（异常路径）：补一次回退，胶囊行与栈保持一致
                onRemoveLast()
            }
        }
    }

    /** 点击 `+N` 会弹出的表达式；与 [showHiddenPills] 使用同一份数据。 */
    internal fun hiddenPillsForTest(): List<String> = hiddenExpressions()

    /**
     * 模拟双击胶囊：向文字组件派发真实鼠标事件，连事件绑定一起覆盖。
     *
     * 文字组件盖在胶囊上层，Swing 不会把点击冒泡给父容器，
     * 因此监听必须挂在文字组件上；测试也直接打这个目标。
     */
    internal fun doubleClickPillForTest(index: Int) {
        val pill = pillsPanel.components.getOrNull(index) ?: return
        val target = (pill as? JPanel)?.components?.firstOrNull() ?: pill
        target.dispatchEvent(
            MouseEvent(
                target,
                MouseEvent.MOUSE_CLICKED,
                System.currentTimeMillis(),
                0,
                1,
                1,
                2,
                false,
                MouseEvent.BUTTON1
            )
        )
    }

    override fun dispose() {
        cancelPendingClose()
        disposed = true
        pendingExpression = null
        pendingPhase = 0f
        onSettled = null
        // 摘除胶囊会停掉扫光定时器；退场回调看到 disposed 或代次变化直接返回
        pillsPanel.removeAll()
        highlighter?.dispose()
        highlighter = null
        ResultExpressionRegistry.unregister(fileName)
    }

    private fun submit() {
        if (busy) {
            return
        }
        val text = inputField.text.trim()
        if (text.isEmpty()) {
            onError("Enter a SpEL expression")
            return
        }
        // 先让视图进入求值态（禁用输入会重建编辑器），再落胶囊启动扫光：
        // 编辑器重建这类重活排在扫光前面，动画首帧不会被卡住；
        // 视图拒绝求值时也不留下一条空转的待定胶囊
        if (!onApply(text)) {
            return
        }
        beginPending(text)
    }

    /** 输入变化后立即做结构检查；表达式很短，不需要额外调度。 */
    private fun refreshSyntaxError() {
        val text = inputField.text
        val error = if (text.isBlank()) {
            null
        } else {
            runCatching { ResultExpressionSyntaxCheck.check(text) }.getOrNull()
        }
        setSyntaxError(error)
        // 错误状态可能没变（空输入 ↔ 合法表达式），但“是否已输入”同样影响描边
        applyShellBorder()
    }

    private fun setSyntaxError(message: String?) {
        if (syntaxError == message) {
            return
        }
        syntaxError = message
        syntaxLabel.text = message
            ?.let { StringUtil.shortenTextWithEllipsis(it, MAX_SYNTAX_CHARS, 0) }
            .orEmpty()
        syntaxLabel.toolTipText = message
        syntaxLabel.isVisible = message != null
        applyShellBorder()
        revalidate()
        repaint()
    }

    private fun updateInputFocus(focused: Boolean) {
        if (inputFocused == focused) {
            return
        }
        inputFocused = focused
        applyShellBorder()
    }

    /**
     * 描边状态随输入与焦点实时切换：
     * 语法错误红、语法正确绿；空输入且聚焦时蓝；其余保持中性。
     */
    private fun applyShellBorder() {
        inputShell.lineColor = when {
            syntaxError != null -> SYNTAX_ERROR_LINE
            inputField.text.isNotBlank() -> SUCCESS_LINE
            inputFocused -> FOCUS_LINE
            else -> SHELL_LINE
        }
    }

    /**
     * 按当前宽度重新折叠胶囊。
     *
     * 方案不变时直接返回：拖动分隔条时宽度连续变化，不会反复重建组件，
     * 也避免 `revalidate` 与 `componentResized` 互相触发。[force] 用于
     * 待定胶囊的增删：同文本时折叠方案可能不变，但组件必须换新。
     */
    private fun rebuildPills(force: Boolean = false, settleLast: Boolean = false) {
        val plan = planPills(pillsBudget())
        val items = items()
        if (!force && plan == pillPlan && pillsPanel.componentCount > 0) {
            return
        }
        pillPlan = plan
        // 重建会摘掉正在播动画的胶囊：扫光在 removeNotify 里停表，
        // 退场动画仍走完回调（胶囊行按延迟模型重建在动画结束后执行）
        pillsPanel.removeAll()
        if (items.isEmpty()) {
            pillsPanel.isVisible = false
        } else {
            pillsPanel.isVisible = true
            if (plan.hidden > 0) {
                pillsPanel.add(summaryPill(plan.hidden))
            }
            plan.shown.forEachIndexed { index, expression ->
                val last = index == plan.shown.lastIndex
                val pending = last && pendingExpression != null
                val textLimit = if (last) plan.lastTextLimit else null
                if (pending) {
                    // 求值中的表达式：胶囊内部循环扫光，结果回来前占住胶囊行末尾；
                    // 相位从栏里接着走，折叠方案变化重建时不把扫光打回开头
                    val pendingPill = PendingExpressionPill(
                        expression = expression,
                        font = pillFont,
                        textWidthLimit = textLimit,
                        startPhase = pendingPhase
                    ) { pendingPhase = it }
                    pillsPanel.add(pendingPill.also { it.start() })
                } else {
                    // 只有最后一条能编辑/关闭：前面的结果被后续表达式依赖，单独取回会让栈错位
                    val pill = ExpressionPill(
                        expression = expression,
                        font = pillFont,
                        closable = last,
                        onClose = { requestClose() },
                        onEdit = if (last) onEditLast else null,
                        textWidthLimit = textLimit
                    )
                    if (settleLast && last) {
                        // 刚求值成功：在胶囊内部扫光一次。推迟到当前 EDT 事件之后，
                        // 结果格式化、编辑器重建先完成，扫光单独播放不会被它们卡住；
                        // 扫光播完再执行落定收尾（整篇格式化放到动画之后）
                        val settled = onSettled
                        onSettled = null
                        ApplicationManager.getApplication().invokeLater {
                            if (disposed) {
                                return@invokeLater
                            }
                            // 胶囊行不在屏上（窗口隐藏/测试环境）时不播动画，直接收尾
                            if (pill.parent != null && pill.isShowing) {
                                pill.settle(settled)
                            } else {
                                settled?.invoke()
                            }
                        }
                    }
                    pillsPanel.add(pill)
                }
            }
        }
        pillsPanel.revalidate()
        pillsPanel.repaint()
    }

    /** 胶囊行当前展示的条目：已应用表达式在前，待定表达式固定是最后一条。 */
    private fun items(): List<String> {
        val pending = pendingExpression ?: return applied
        return applied + pending
    }

    /** 当前宽度下的折叠方案。 */
    private data class PillPlan(
        /** 直接显示的尾部表达式，按应用顺序。 */
        val shown: List<String>,
        /** 折叠进 `+N` 的条数。 */
        val hidden: Int,
        /** 最后一条胶囊的文本宽度上限（像素）；null 表示不需要按像素截断。 */
        val lastTextLimit: Int?
    )

    /**
     * 计算折叠方案：从最后一条往前累计宽度，装不下时把更早的表达式折叠。
     *
     * [budget] 为胶囊行可用的像素宽度；负数表示首次布局前宽度未知，
     * 先按固定条数折叠，等 `componentResized` 再校正。
     */
    private fun planPills(budget: Int): PillPlan {
        val items = items()
        if (items.isEmpty()) {
            return PillPlan(emptyList(), 0, null)
        }
        if (budget < 0) {
            val shown = items.takeLast(MAX_PILLS)
            return PillPlan(shown, items.size - shown.size, null)
        }
        for (count in items.size downTo 1) {
            if (pillRowWidth(items, count) <= budget) {
                return PillPlan(items.takeLast(count), items.size - count, null)
            }
        }
        // 一条也放不下：保留最后一条，按剩余宽度对它做像素级省略
        val hidden = items.size - 1
        val summary = if (hidden > 0) summaryPillWidth(hidden) else 0
        val components = if (hidden > 0) 2 else 1
        val available = budget - summary - PILL_GAP * (components + 1)
        val last = items.lastIndex
        val measuring = measuringPill(
            expression = items[last],
            closable = !isPending(last),
            pending = isPending(last)
        )
        val overflow = measuring.preferredSize.width - available
        val textWidth = (measuring as? MeasuredPill)?.textWidth ?: measuring.preferredSize.width
        return PillPlan(
            shown = listOf(items[last]),
            hidden = hidden,
            lastTextLimit = (textWidth - overflow).coerceAtLeast(0)
        )
    }

    /** 显示最后 [count] 条时胶囊行的自然宽度；与 FlowLayout 的算法保持一致。 */
    private fun pillRowWidth(items: List<String>, count: Int): Int {
        val hidden = items.size - count
        val components = count + if (hidden > 0) 1 else 0
        var width = PILL_GAP * (components + 1)
        if (hidden > 0) {
            width += summaryPillWidth(hidden)
        }
        for (index in items.size - count until items.size) {
            val pending = isPending(index)
            width += pillWidth(
                expression = items[index],
                closable = index == items.lastIndex && !pending,
                pending = pending
            )
        }
        return width
    }

    /** 待定表达式永远排在末尾：按索引判断，避免与已应用表达式同文本时误判。 */
    private fun isPending(index: Int): Boolean =
        pendingExpression != null && index == applied.size

    /** 测量胶囊宽度时区分三种形态：已应用可关闭、已应用只读、待定扫光。 */
    private data class PillKey(val expression: String, val closable: Boolean, val pending: Boolean)

    private fun pillWidth(expression: String, closable: Boolean, pending: Boolean): Int =
        pillWidthCache.getOrPut(PillKey(expression, closable, pending)) {
            measuringPill(expression, closable, pending).preferredSize.width
        }

    /** 测量用胶囊：只算尺寸，不挂回调也不启动动画。 */
    private fun measuringPill(
        expression: String,
        closable: Boolean,
        pending: Boolean,
        widthLimit: Int? = null
    ): JPanel = if (pending) {
        PendingExpressionPill(expression, pillFont, widthLimit)
    } else {
        ExpressionPill(expression, pillFont, closable, onClose = {}, textWidthLimit = widthLimit)
    }

    private fun summaryPillWidth(hidden: Int): Int = summaryPill(hidden).preferredSize.width

    /**
     * 胶囊行可用的像素宽度：圆角壳内容宽度的一半。
     *
     * 胶囊总宽超过一半后，更早的表达式折叠进 `+N`，另一半留给输入框；
     * 输入框宽度变化时按同一规则重新计算能显示几条。
     *
     * 负数表示宽度未知（首次布局前），此时退回固定条数折叠。
     */
    private fun pillsBudget(): Int {
        val width = inputShell.width
        if (width <= 0) {
            return -1
        }
        val insets = inputShell.insets
        val content = width - insets.left - insets.right - PILL_ROW_INSET
        return (content / 2).coerceAtLeast(0)
    }

    /** 被 `+N` 折叠的表达式：按应用顺序排列，只用于回看。 */
    private fun hiddenExpressions(): List<String> {
        val items = items()
        val hidden = items.size - pillPlan.shown.size
        return if (hidden <= 0) emptyList() else items.take(hidden)
    }

    /**
     * 折叠提示胶囊：点击弹出被折叠的表达式列表。
     *
     * 这些表达式的结果已被后续表达式消费，不能单独关闭，
     * 也不能回填输入框（会让表达式栈错位），因此列表只读。
     */
    private fun summaryPill(hidden: Int): JBLabel {
        val pill = JBLabel("+$hidden").apply {
            isOpaque = false
            font = pillFont
            foreground = EXPRESSION_PILL_FOREGROUND
            border = JBUI.Borders.empty(2, 6)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = "Show $hidden earlier expressions"
        }
        pill.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (event.button == MouseEvent.BUTTON1) {
                    showHiddenPills(pill)
                }
            }
        })
        return pill
    }

    /**
     * 弹出折叠表达式的只读胶囊列表：点击条目只用于查看，不关闭弹窗；
     * 点击弹窗外部或按 Esc 关闭。
     */
    private fun showHiddenPills(anchor: JComponent) {
        val expressions = hiddenExpressions()
        if (expressions.isEmpty()) {
            return
        }
        val list = JBList(expressions).apply {
            cellRenderer = FoldedExpressionPillRenderer(pillFont)
            selectionMode = ListSelectionModel.SINGLE_SELECTION
        }
        val scrollPane = JBScrollPane(list).apply {
            border = JBUI.Borders.empty(4, 6)
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
        }
        fitScrollPaneToScreen(scrollPane, list, anchor)
        JBPopupFactory.getInstance()
            .createComponentPopupBuilder(scrollPane, list)
            .setRequestFocus(true)
            .setCancelOnClickOutside(true)
            .setResizable(false)
            .setMovable(false)
            .createPopup()
            .showUnderneathOf(anchor)
    }

    /** 按屏幕可用高度压缩滚动视口；宽度保持内容自适应。 */
    private fun fitScrollPaneToScreen(scrollPane: JScrollPane, list: JList<*>, anchor: Component) {
        val content = list.preferredSize
        val insets = scrollPane.insets
        val maxHeight = availablePopupHeight(anchor)
        val fullHeight = content.height + insets.top + insets.bottom
        val needsScroll = fullHeight > maxHeight
        // 压缩高度后会出现纵向滚动条，宽度补回滚动条占位，避免多出横向滚动条
        val extraWidth = insets.left + insets.right +
            if (needsScroll) scrollPane.verticalScrollBar.preferredSize.width else 0
        scrollPane.preferredSize = Dimension(
            content.width + extraWidth,
            fullHeight.coerceAtMost(maxHeight)
        )
    }

    /**
     * 弹窗最大高度：anchor 下方到屏幕底部的可用空间（扣除边距）。
     *
     * 按屏幕实际尺寸计算，小屏幕同样不会让弹窗越过屏幕底部。
     */
    private fun availablePopupHeight(anchor: Component): Int {
        val margin = JBUI.scale(16)
        val screen = runCatching { ScreenUtil.getScreenRectangle(anchor) }.getOrNull()
            ?: return JBUI.scale(480)
        val anchorBottom = runCatching { anchor.locationOnScreen.y + anchor.height }
            .getOrDefault(screen.y + screen.height / 2)
        val below = screen.y + screen.height - anchorBottom - margin
        return below.coerceAtLeast(JBUI.scale(80))
    }

    private fun installHighlighter(editor: Editor) {
        highlighter?.dispose()
        highlighter = ResultExpressionHighlighter(editor).also { it.install() }
    }

    /** Enter 直接应用；输入法组合期由编辑器自身处理，不会到达这里。 */
    private fun installEnterHandler(editor: Editor) {
        val component = editor.contentComponent
        if (component.getClientProperty(ENTER_INSTALLED) == true) {
            return
        }
        component.putClientProperty(ENTER_INSTALLED, true)
        component.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), ENTER_ACTION)
        component.actionMap.put(
            ENTER_ACTION,
            object : AbstractAction() {
                override fun actionPerformed(event: ActionEvent) = submit()
            }
        )
    }

    private companion object {
        const val FILE_PREFIX = "lucky-result-expression-"
        const val ENTER_ACTION = "lucky.result.expression.apply"
        const val ENTER_INSTALLED = "lucky.result.expression.enter.installed"
        /** 宽度未知（首次布局前）时的回退条数；正常布局后由可用宽度决定。 */
        const val MAX_PILLS = 3
        const val MAX_SYNTAX_CHARS = 120
        val COUNTER = AtomicInteger()
    }
}

/**
 * 胶囊宽度的测量口径：已应用胶囊与待定胶囊共用，
 * 单条超宽时折叠方案才能算出应截掉多少像素。
 */
private interface MeasuredPill {
    /** 文本自然宽度。 */
    val textWidth: Int
}

/**
 * 一条已应用的表达式胶囊：圆角底色 + 按 SpEL 词法着色的表达式，最后一条可关闭。
 *
 * [textWidthLimit] 不为 null 时按像素上限截断文本（单条胶囊超出可用宽度），
 * tooltip 始终保留完整表达式。
 *
 * 落定与关闭共用胶囊内部同一道扫光：落定时从左扫到右，关闭时从右往左
 * 收回并随胶囊一起淡出；关闭的回调在动画结束后才执行。
 */
private class ExpressionPill(
    private val expression: String,
    font: Font,
    /** 是否最后一条：只有最后一条能关闭、能双击编辑。 */
    val closable: Boolean,
    onClose: () -> Unit,
    onEdit: (() -> Unit)? = null,
    /** 文本可用的像素宽度；null 表示只按字符数截断。 */
    textWidthLimit: Int? = null
) : JPanel(FlowLayout(FlowLayout.LEFT, PILL_GAP, 0)), MeasuredPill {

    private val textLabel = SimpleColoredComponent()

    /** 胶囊里实际显示的文本；超宽时已按像素省略。 */
    val displayText: String

    /** 文本自然宽度：计算折叠方案时用来推算截断量。 */
    override val textWidth: Int get() = textLabel.preferredSize.width

    /** 胶囊内部的短动效：落定时扫光一次，关闭时整体淡出。 */
    private enum class Effect { NONE, SETTLE, EXIT }

    private var effect = Effect.NONE
    private var effectStart = 0L
    private var onExit: (() -> Unit)? = null

    /** 落定扫光结束后的收尾（结果美化）。 */
    private var onSettle: (() -> Unit)? = null

    private val effectTimer = Timer(FRAME_DELAY_MILLIS) {
        val elapsed = effectMillis()
        when (effect) {
            Effect.SETTLE -> if (elapsed >= SETTLE_MILLIS) endEffect()
            Effect.EXIT -> if (elapsed >= EXIT_MILLIS) finishExit()
            Effect.NONE -> endEffect()
        }
        repaint()
    }

    init {
        isOpaque = false
        border = JBUI.Borders.empty(3, 8, 3, 8)
        toolTipText = if (onEdit == null) expression else "Double-click to edit: $expression"
        textLabel.isOpaque = false
        displayText = updateHighlightedExpression(
            textLabel,
            expression,
            font,
            EXPRESSION_MAX_CHARS,
            maxWidth = textWidthLimit
        )
        textLabel.toolTipText = toolTipText
        add(textLabel)
        if (onEdit != null) {
            // 文字组件在胶囊上层，Swing 的鼠标事件不会冒泡到父容器，
            // 两处都挂监听才能保证双击整个胶囊都生效
            val listener = object : MouseAdapter() {
                override fun mouseClicked(event: MouseEvent) {
                    if (event.clickCount == 2 && event.button == MouseEvent.BUTTON1) {
                        onEdit()
                    }
                }
            }
            addMouseListener(listener)
            textLabel.addMouseListener(listener)
        }
        if (closable) {
            add(
                JBLabel(AllIcons.Actions.Close).apply {
                    isOpaque = false
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    toolTipText = "Remove the last expression"
                    addMouseListener(object : MouseAdapter() {
                        override fun mouseClicked(event: MouseEvent) {
                            onClose()
                        }
                    })
                }
            )
        }
    }

    override fun paintComponent(g: Graphics) {
        // 关闭动画里底色与文字一起淡出，胶囊在自己的位置上消失
        val alpha = exitAlpha()
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            if (alpha < 1f) {
                g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha)
            }
            g2.color = EXPRESSION_PILL_BACKGROUND
            val arc = height
            g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }

    override fun paintChildren(g: Graphics) {
        val alpha = exitAlpha()
        if (alpha >= 1f) {
            super.paintChildren(g)
        } else {
            val g2 = g.create() as Graphics2D
            try {
                g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha)
                super.paintChildren(g2)
            } finally {
                g2.dispose()
            }
        }
        if (effect != Effect.SETTLE && effect != Effect.EXIT) {
            return
        }
        // 扫光画在文字之上：落定是从左往右的流光，关闭是同一道光带从右往左收回
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val frame = sweepFrame()
            paintPillSweep(g2, width, height, frame.phase, frame.alpha)
        } finally {
            g2.dispose()
        }
    }

    /** 当前帧的扫光参数：落定扫一次后淡出，关闭时反向收回并随胶囊一起淡出。 */
    private fun sweepFrame(): SweepFrame = when (effect) {
        Effect.SETTLE -> {
            val progress = (effectMillis() / SETTLE_MILLIS).coerceIn(0f, 1f)
            // 前半程保持亮度，后半程随扫光尾部淡出
            val fade = if (progress < 0.5f) 1f else 1f - (progress - 0.5f) / 0.5f
            SweepFrame(progress, fade)
        }
        Effect.EXIT -> {
            val progress = (effectMillis() / EXIT_MILLIS).coerceIn(0f, 1f)
            SweepFrame(1f - progress, 1f - progress)
        }
        Effect.NONE -> SweepFrame(0f, 0f)
    }

    /** 一帧扫光：位置比例与透明度。 */
    private data class SweepFrame(val phase: Float, val alpha: Float)

    /** 落定：胶囊内部扫光从左走到右并淡出，提示这条表达式已生效；[onDone] 在动画结束后执行。 */
    fun settle(onDone: (() -> Unit)? = null) {
        if (effect == Effect.EXIT) {
            onDone?.let { callback -> runInWriteSafeContext { callback() } }
            return
        }
        onSettle = onDone
        beginEffect(Effect.SETTLE)
    }

    /** 关闭：胶囊内部的同一道光带从右往左收回并整体淡出，退场结束后回调。 */
    fun playExit(onDone: () -> Unit) {
        if (effect == Effect.EXIT) {
            return
        }
        onExit = onDone
        beginEffect(Effect.EXIT)
    }

    /** 测试用：把退场动画直接推到终点，回调立即执行。 */
    internal fun finishExitForTest() {
        if (effect == Effect.EXIT) {
            finishExit()
        }
    }

    private fun beginEffect(next: Effect) {
        effect = next
        effectStart = System.nanoTime()
        if (!effectTimer.isRunning) {
            effectTimer.start()
        }
        repaint()
    }

    private fun endEffect() {
        effectTimer.stop()
        // 落定扫光的收尾（结果美化）在动画结束时执行；中途被挤掉也同样收尾，
        // 保证正文最终会从紧凑 JSON 变成格式化文本。
        // 回调来自 Swing Timer 或 removeNotify（Component/Hierarchy 事件）等
        // 非用户活动路径，直接写文档会触发 Write-unsafe context，交给写安全调度
        val settled = onSettle
        onSettle = null
        effect = Effect.NONE
        effectStart = 0L
        repaint()
        settled?.let { callback -> runInWriteSafeContext { callback() } }
    }

    private fun finishExit() {
        endEffect()
        val callback = onExit
        onExit = null
        callback?.let { onDone -> runInWriteSafeContext { onDone() } }
    }

    private fun effectMillis(): Float =
        if (effectStart == 0L) 0f else (System.nanoTime() - effectStart) / 1_000_000f

    /** 关闭动画的透明度：其他状态完全不透明。 */
    private fun exitAlpha(): Float =
        if (effect != Effect.EXIT) 1f else (1f - effectMillis() / EXIT_MILLIS).coerceIn(0f, 1f)

    override fun removeNotify() {
        // 退场动画要走到回调（关闭动作在结束后才执行），落定扫光直接停掉
        if (effect == Effect.SETTLE) {
            endEffect()
        }
        super.removeNotify()
    }
}

/**
 * 正在求值的表达式胶囊：外观与已应用胶囊一致，内部循环扫过一条半透明
 * 进度光带，轮廓保持一圈浅蓝描边；结果返回后由正式胶囊接替。
 *
 * 扫光画在胶囊内部（文字之上）并裁到圆角里，不改变胶囊尺寸；
 * 折叠与输入框宽度计算仍按文本自然宽度，和正式胶囊同一套口径。
 *
 * 帧节奏为 30fps，每帧只重绘光带的旧位置与新位置（描边静态不参与），
 * 长时间求值时不和 EDT 抢节奏；相位按帧累进、单帧步长封顶，EDT 被长任务
 * 占住时扫光变慢而不是跳变；相位可由胶囊行重建时沿用，扫光不中断。
 */
private class PendingExpressionPill(
    private val expression: String,
    font: Font,
    textWidthLimit: Int? = null,
    /** 起播相位：胶囊行重建时沿用，扫光接着走而不是从头开始。 */
    startPhase: Float = 0f,
    /** 相位回写：重建胶囊行时从最新位置接着走。 */
    private val onPhase: (Float) -> Unit = {}
) : JPanel(FlowLayout(FlowLayout.LEFT, PILL_GAP, 0)), MeasuredPill {

    private val textLabel = SimpleColoredComponent()

    /** 胶囊里实际显示的文本；超宽时已按像素省略。 */
    val displayText: String

    override val textWidth: Int get() = textLabel.preferredSize.width

    /** 当前扫光相位（0..1）：按帧累进，掉帧时变慢而不是瞬移。 */
    private var phase = startPhase

    /** 扫光是否在走。 */
    private var running = false

    /** 上一帧时间戳（纳秒）：用来算单帧步长。 */
    private var lastTick = 0L

    /** 上一帧光带的位置：每帧只重绘旧带∪新带，胶囊其余部分不参与重绘。 */
    private var lastSweep: Rectangle? = null

    private val timer = Timer(PENDING_FRAME_DELAY_MILLIS) {
        if (!running || !isShowing) {
            return@Timer
        }
        val now = System.nanoTime()
        val elapsed = (now - lastTick) / 1_000_000.0
        lastTick = now
        // 单帧最多前进 80ms：EDT 被长任务占住时扫光变慢，而不是跳一大段
        val step = elapsed.coerceIn(0.0, MAX_SWEEP_STEP_MILLIS.toDouble()) / PILL_SWEEP_CYCLE_MILLIS
        phase = (phase + step.toFloat()) % 1f
        onPhase(phase)
        val previous = lastSweep
        val current = sweepBounds()
        lastSweep = current
        if (previous == null) {
            repaint()
        } else {
            val dirty = Rectangle(previous).apply { add(current) }
            repaint(dirty.x, dirty.y, dirty.width, dirty.height)
        }
    }

    /** 扫光是否在走：测试据此断言求值期间胶囊内部有动画。 */
    val isAnimating: Boolean get() = timer.isRunning

    init {
        isOpaque = false
        border = JBUI.Borders.empty(3, 8, 3, 8)
        toolTipText = "Evaluating: $expression"
        textLabel.isOpaque = false
        displayText = updateHighlightedExpression(
            textLabel,
            expression,
            font,
            EXPRESSION_MAX_CHARS,
            maxWidth = textWidthLimit
        )
        textLabel.toolTipText = toolTipText
        add(textLabel)
    }

    fun start() {
        running = true
        lastTick = System.nanoTime()
        if (!timer.isRunning) {
            timer.start()
        }
        lastSweep = null
        repaint()
    }

    override fun removeNotify() {
        running = false
        timer.stop()
        lastSweep = null
        super.removeNotify()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = EXPRESSION_PILL_BACKGROUND
            val arc = height
            g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }

    override fun paintChildren(g: Graphics) {
        super.paintChildren(g)
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            // 描边固定亮度：保持“进行中”的轮廓，又不让每帧重绘整颗胶囊
            g2.color = pillAlphaColor(PILL_OUTLINE_COLOR, PENDING_OUTLINE_ALPHA)
            g2.drawRoundRect(0, 0, width - 1, height - 1, height, height)
            paintPillSweep(g2, width, height, phase, 1f)
        } finally {
            g2.dispose()
        }
    }

    /** 当前帧光带占的位置（含抗锯齿余量）：每帧只重绘这一条。 */
    private fun sweepBounds(): Rectangle {
        val band = sweepBandWidth(width)
        val x = ((width + band) * phase - band).toInt()
        return Rectangle(x - 1, 0, band + 2, height)
    }
}

/** 光带宽度：胶囊宽度的固定比例，且不小于一个最小可见宽度。 */
private fun sweepBandWidth(width: Int): Int =
    (width * PILL_SWEEP_WIDTH).toInt().coerceAtLeast(JBUI.scale(PILL_SWEEP_MIN_WIDTH))

/**
 * 在胶囊内部画一条从左向右移动的扫光：裁到圆角里，两端渐变收边，
 * 只影响胶囊自己的绘制，不改变尺寸与布局。
 */
private fun paintPillSweep(g: Graphics2D, width: Int, height: Int, phase: Float, alpha: Float) {
    if (width <= 0 || height <= 0 || alpha <= 0f) {
        return
    }
    val band = sweepBandWidth(width).toFloat()
    val x = (width + band) * phase - band
    val highlight = pillAlphaColor(PILL_SWEEP_COLOR, alpha)
    val transparent = Color(highlight.red, highlight.green, highlight.blue, 0)
    g.clip(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), height.toFloat(), height.toFloat()))
    g.paint = LinearGradientPaint(
        x, 0f, x + band, 0f,
        floatArrayOf(0f, 0.5f, 1f),
        arrayOf(transparent, highlight, transparent)
    )
    g.fill(Rectangle2D.Float(x, 0f, band, height.toFloat()))
}

/** 主题色按比例保留自身透明度：扫光与描边共用。 */
private fun pillAlphaColor(color: Color, scale: Float): Color =
    Color(color.red, color.green, color.blue, (color.alpha * scale.coerceIn(0f, 1f)).toInt())

/**
 * 刷新表达式富文本：清空旧分段后按 token 重新着色，返回实际显示的文本。
 *
 * 先按 [maxChars] 限制字符数，再在 [maxWidth] 不为 null 时按像素截断。
 */
private fun updateHighlightedExpression(
    text: SimpleColoredComponent,
    expression: String,
    font: Font,
    maxChars: Int,
    maxWidth: Int? = null
): String {
    text.clear()
    text.font = font
    val shortened = StringUtil.shortenTextWithEllipsis(expression, maxChars, 0)
    val display = if (maxWidth == null) shortened else shortenToWidth(shortened, font, maxWidth)
    for (span in ResultExpressionTokens.spansOf(display)) {
        text.append(
            display.substring(span.range.startOffset, span.range.endOffset),
            expressionAttributes(span.key)
        )
    }
    return display
}

/**
 * 按像素宽度截断表达式：二分查找能放下的最长前缀，末尾用省略号。
 *
 * 只在单条胶囊本身就超出可用宽度时使用；完整表达式仍保留在 tooltip
 * 与 `+N` 折叠列表里。
 */
private fun shortenToWidth(expression: String, font: Font, maxWidth: Int): String {
    if (maxWidth <= 0) {
        return PIXEL_ELLIPSIS
    }
    if (measureExpressionWidth(expression, font) <= maxWidth) {
        return expression
    }
    var low = 1
    var high = expression.length - 1
    var best = PIXEL_ELLIPSIS
    while (low <= high) {
        val mid = (low + high) ushr 1
        val candidate = StringUtil.shortenTextWithEllipsis(expression, mid, 0)
        if (measureExpressionWidth(candidate, font) <= maxWidth) {
            best = candidate
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return best
}

/** 与胶囊渲染一致的宽度测量：按 token 着色后取自然宽度。 */
private fun measureExpressionWidth(expression: String, font: Font): Int {
    val component = SimpleColoredComponent()
    component.isOpaque = false
    component.font = font
    for (span in ResultExpressionTokens.spansOf(expression)) {
        component.append(
            expression.substring(span.range.startOffset, span.range.endOffset),
            expressionAttributes(span.key)
        )
    }
    return component.preferredSize.width
}

/**
 * 折叠列表里的可换行表达式：按 token 着色，超过弹窗宽度时自动折行。
 *
 * SimpleColoredComponent 只支持单行；这里按字符累计宽度自行断行，
 * 宽度取内容自然宽度与 [MAX_POPUP_TEXT_WIDTH] 的较小值，
 * 超长表达式在胶囊内换行，列表不会出现横向滚动条。
 */
internal class WrappedExpressionText(private val baseFont: Font) : JComponent() {

    private data class Piece(val text: String, val attributes: SimpleTextAttributes)

    private class Run(val font: Font, val color: Color) {
        val text = StringBuilder()
        var width = 0
    }

    private class Line(val runs: List<Run>)

    private var pieces: List<Piece> = emptyList()

    init {
        font = baseFont
        isOpaque = false
    }

    /** 更新表达式；[prefix] 是列表项的灰色序号。 */
    fun setExpression(expression: String, prefix: String? = null) {
        pieces = buildList {
            if (prefix != null) {
                add(Piece(prefix, SimpleTextAttributes.GRAYED_ATTRIBUTES))
            }
            for (span in ResultExpressionTokens.spansOf(expression)) {
                val text = expression.substring(span.range.startOffset, span.range.endOffset)
                if (text.isNotEmpty()) {
                    add(Piece(text, expressionAttributes(span.key)))
                }
            }
        }
        revalidate()
        repaint()
    }

    override fun getPreferredSize(): Dimension {
        val lineHeight = getFontMetrics(baseFont).height
        if (pieces.isEmpty()) {
            return Dimension(0, lineHeight)
        }
        val width = naturalWidth().coerceAtMost(MAX_POPUP_TEXT_WIDTH)
        return Dimension(width, layout(width).size * lineHeight)
    }

    override fun paintComponent(g: Graphics) {
        if (pieces.isEmpty() || width <= 0) {
            return
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val metrics = getFontMetrics(baseFont)
            var baseline = metrics.ascent
            for (line in layout(width)) {
                var x = 0
                for (run in line.runs) {
                    g2.font = run.font
                    g2.color = run.color
                    g2.drawString(run.text.toString(), x, baseline)
                    x += run.width
                }
                baseline += metrics.height
            }
        } finally {
            g2.dispose()
        }
    }

    /** 单行完整宽度；弹窗宽度以此为上限。 */
    private fun naturalWidth(): Int {
        var width = 0
        for (piece in pieces) {
            val metrics = getFontMetrics(fontFor(piece.attributes))
            for (char in piece.text) {
                width += metrics.charWidth(char)
            }
        }
        return width
    }

    /** 按 [availableWidth] 断行；同色同字体的连续字符合并成一个 run。 */
    private fun layout(availableWidth: Int): List<Line> {
        val lines = ArrayList<Line>()
        var runs = ArrayList<Run>()
        var lineWidth = 0

        fun flush() {
            lines += Line(runs)
            runs = ArrayList()
            lineWidth = 0
        }

        for (piece in pieces) {
            val runFont = fontFor(piece.attributes)
            val metrics = getFontMetrics(runFont)
            val color = piece.attributes.fgColor ?: EXPRESSION_PILL_FOREGROUND
            for (char in piece.text) {
                val charWidth = metrics.charWidth(char)
                if (lineWidth > 0 && lineWidth + charWidth > availableWidth) {
                    flush()
                }
                val last = runs.lastOrNull()
                val run = if (last != null && last.font == runFont && last.color == color) {
                    last
                } else {
                    Run(runFont, color).also { runs += it }
                }
                run.text.append(char)
                run.width += charWidth
                lineWidth += charWidth
            }
        }
        if (lineWidth > 0 || lines.isEmpty()) {
            flush()
        }
        return lines
    }

    /** 只保留字重与斜体：颜色在绘制时单独设置。 */
    private fun fontFor(attributes: SimpleTextAttributes): Font {
        val style = attributes.style
        if (style <= 0) {
            return baseFont
        }
        var fontStyle = Font.PLAIN
        if (style and SimpleTextAttributes.STYLE_BOLD != 0) {
            fontStyle = fontStyle or Font.BOLD
        }
        if (style and SimpleTextAttributes.STYLE_ITALIC != 0) {
            fontStyle = fontStyle or Font.ITALIC
        }
        return if (fontStyle == Font.PLAIN) baseFont else baseFont.deriveFont(fontStyle)
    }

    /** 测试用：着色片段数（包含灰色序号）。 */
    internal fun pieceCountForTest(): Int = pieces.size

    /** 测试用：给定宽度下的折行数。 */
    internal fun lineCountForTest(width: Int): Int = layout(width).size
}

/**
 * 折叠列表的列表项：与行内胶囊同样的圆角底色和 SpEL 着色。
 *
 * 列表只用于回看，不响应选中态：胶囊始终使用同一底色，弹窗背景保持透出。
 */
internal class FoldedExpressionPillRenderer(private val font: Font) : ListCellRenderer<String> {

    private val text = WrappedExpressionText(font)

    private val pill = object : JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)) {
        init {
            isOpaque = false
            border = JBUI.Borders.empty(3, 8, 3, 8)
            add(text)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = EXPRESSION_PILL_BACKGROUND
                // 单行时取整个高度得到药丸形；折行后固定圆角，避免文字越过弧形背景
                val arc = height.coerceAtMost(JBUI.scale(24))
                g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            } finally {
                g2.dispose()
            }
            super.paintComponent(g)
        }
    }

    private val cell = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.empty(1, 4, 1, 4)
        add(pill, BorderLayout.WEST)
    }

    override fun getListCellRendererComponent(
        list: JList<out String>,
        value: String,
        index: Int,
        isSelected: Boolean,
        cellHasFocus: Boolean
    ): Component {
        val prefix = if (index >= 0) "${index + 1}. " else null
        text.setExpression(value, prefix)
        return cell
    }
}

/** 词法属性 → 胶囊富文本属性：只取前景色与字体样式，不采样编辑器背景。 */
private fun expressionAttributes(key: com.intellij.openapi.editor.colors.TextAttributesKey?): SimpleTextAttributes {
    val attributes = key?.let {
        EditorColorsManager.getInstance().globalScheme.getAttributes(it)
    } ?: return SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, EXPRESSION_PILL_FOREGROUND)
    var style = SimpleTextAttributes.STYLE_PLAIN
    if (attributes.fontType and Font.BOLD != 0) {
        style = style or SimpleTextAttributes.STYLE_BOLD
    }
    if (attributes.fontType and Font.ITALIC != 0) {
        style = style or SimpleTextAttributes.STYLE_ITALIC
    }
    return SimpleTextAttributes(style, attributes.foregroundColor ?: EXPRESSION_PILL_FOREGROUND)
}

private const val EXPRESSION_MAX_CHARS = 40

/** 单条胶囊按像素截断时的省略号；与 StringUtil 的截断格式一致。 */
private const val PIXEL_ELLIPSIS = "..."

/** 胶囊之间的水平间距：胶囊行与胶囊内部的 FlowLayout 共用。 */
private val PILL_GAP = JBUI.scale(4)

/** 胶囊行右侧与输入框之间的间距。 */
private val PILL_ROW_INSET = JBUI.scale(4)

/** 弹窗内胶囊的宽度上限：超过后换行，不再出现横向滚动条。 */
private val MAX_POPUP_TEXT_WIDTH = JBUI.scale(360)

private val EXPRESSION_PILL_BACKGROUND = JBColor(Color(0xEAF1FE), Color(0x2B3A4F))
private val EXPRESSION_PILL_FOREGROUND = JBColor(Color(0x2C5FA8), Color(0x9CC3FF))

/** 圆角背景框的内边距：胶囊与文字都与描边留出呼吸空间。 */
private val shellPadding = JBUI.Borders.empty(3, 8, 3, 8)

/** 圆角背景框的描边色：常态中性、语法错误红、语法正确绿、空输入聚焦蓝。 */
internal val SHELL_LINE = JBColor.border()
internal val SYNTAX_ERROR_LINE = JBColor(Color(0xC94F46), Color(0xFF8A80))
internal val SUCCESS_LINE = JBColor(Color(0x3F9A52), Color(0x6FBF7B))
internal val FOCUS_LINE = JBColor(Color(0x3574F0), Color(0x548AF7))

/** 待定胶囊内部的扫光：半透明进度蓝，亮暗主题各取一档透明度。 */
private val PILL_SWEEP_COLOR = JBColor(Color(53, 116, 240, 46), Color(84, 138, 247, 80))

/** 待定胶囊的脉动描边：与扫光同一套进度蓝。 */
private val PILL_OUTLINE_COLOR = JBColor(Color(0x3574F0), Color(0x548AF7))

/** 扫光带占胶囊宽度的比例与最小宽度（逻辑像素）。 */
private const val PILL_SWEEP_WIDTH = 0.42f
private const val PILL_SWEEP_MIN_WIDTH = 26

/** 扫光扫过一次的时间；落定扫光与退场淡出的时长。 */
private const val PILL_SWEEP_CYCLE_MILLIS = 1100L
private const val SETTLE_MILLIS = 260f
private const val EXIT_MILLIS = 180f
/** 落定/退场的帧间隔：只播一次，保持细腻。 */
private const val FRAME_DELAY_MILLIS = 16
/** 待定胶囊的循环扫光帧间隔：30fps，长时间求值时不和 EDT 抢节奏。 */
private const val PENDING_FRAME_DELAY_MILLIS = 33
/** 待定胶囊描边的固定亮度：静态轮廓，把“进行中”留在胶囊轮廓上。 */
private const val PENDING_OUTLINE_ALPHA = 0.5f
/** 循环扫光单帧最多前进的时间：EDT 被占住后不瞬移，只变慢。 */
private const val MAX_SWEEP_STEP_MILLIS = 80

/** 输入结构错误的提示色。 */
private val SYNTAX_ERROR_COLOR = JBColor(Color(0xC94F46), Color(0xFF8A80))
