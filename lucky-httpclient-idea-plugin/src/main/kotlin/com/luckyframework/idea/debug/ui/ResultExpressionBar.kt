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
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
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
 */
internal class ResultExpressionBar(
    private val project: Project,
    private val onApply: (String) -> Unit,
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

    /** 胶囊完整宽度缓存：key 为（表达式，是否可关闭）；宽度只与字体相关，可反复复用。 */
    private val pillWidthCache = HashMap<Pair<String, Boolean>, Int>()

    /** 输入结构检查的最新结果；null 表示没有错误。 */
    private var syntaxError: String? = null

    /** 输入框是否持有焦点：空输入时描边显示焦点蓝。 */
    private var inputFocused = false

    /** 求值进行中：忽略重复提交。 */
    private var busy = false

    private val metaFont: Font = runCatching {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val size = (scheme.editorFontSize - 1).coerceAtLeast(11).toFloat()
        UIUtil.getLabelFont().deriveFont(Font.PLAIN, size)
    }.getOrDefault(UIUtil.getLabelFont())

    private val pillFont: Font = metaFont.deriveFont(Font.BOLD)

    private val inputField = object : EditorTextField(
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

    /** 刷新已应用的表达式胶囊；只有最后一条带关闭按钮。 */
    fun setApplied(expressions: List<String>) {
        applied.clear()
        applied.addAll(expressions)
        rebuildPills()
    }

    fun setBusy(value: Boolean) {
        busy = value
        // isEnabled 切换会重建内部编辑器；高亮器由 settings provider 随之重装
        inputField.isEnabled = !value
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
        onApply(text)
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
     * 也避免 `revalidate` 与 `componentResized` 互相触发。
     */
    private fun rebuildPills() {
        val plan = planPills(pillsBudget())
        if (plan == pillPlan && pillsPanel.componentCount > 0) {
            return
        }
        pillPlan = plan
        pillsPanel.removeAll()
        if (applied.isEmpty()) {
            pillsPanel.isVisible = false
        } else {
            pillsPanel.isVisible = true
            if (plan.hidden > 0) {
                pillsPanel.add(summaryPill(plan.hidden))
            }
            plan.shown.forEachIndexed { index, expression ->
                // 只有最后一条能编辑/关闭：前面的结果被后续表达式依赖，单独取回会让栈错位
                val last = index == plan.shown.lastIndex
                pillsPanel.add(
                    ExpressionPill(
                        expression = expression,
                        font = pillFont,
                        closable = last,
                        onClose = onRemoveLast,
                        onEdit = if (last) onEditLast else null,
                        textWidthLimit = if (last) plan.lastTextLimit else null
                    )
                )
            }
        }
        pillsPanel.revalidate()
        pillsPanel.repaint()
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
        if (applied.isEmpty()) {
            return PillPlan(emptyList(), 0, null)
        }
        if (budget < 0) {
            val shown = applied.takeLast(MAX_PILLS)
            return PillPlan(shown, applied.size - shown.size, null)
        }
        for (count in applied.size downTo 1) {
            if (pillRowWidth(count) <= budget) {
                return PillPlan(applied.takeLast(count), applied.size - count, null)
            }
        }
        // 一条也放不下：保留最后一条，按剩余宽度对它做像素级省略
        val hidden = applied.size - 1
        val summary = if (hidden > 0) summaryPillWidth(hidden) else 0
        val components = if (hidden > 0) 2 else 1
        val available = budget - summary - PILL_GAP * (components + 1)
        val measuring = ExpressionPill(
            expression = applied.last(),
            font = pillFont,
            closable = true,
            onClose = {}
        )
        val overflow = measuring.preferredSize.width - available
        return PillPlan(
            shown = listOf(applied.last()),
            hidden = hidden,
            lastTextLimit = (measuring.textWidth - overflow).coerceAtLeast(0)
        )
    }

    /** 显示最后 [count] 条时胶囊行的自然宽度；与 FlowLayout 的算法保持一致。 */
    private fun pillRowWidth(count: Int): Int {
        val hidden = applied.size - count
        val components = count + if (hidden > 0) 1 else 0
        var width = PILL_GAP * (components + 1)
        if (hidden > 0) {
            width += summaryPillWidth(hidden)
        }
        for (index in applied.size - count until applied.size) {
            width += pillWidth(applied[index], closable = index == applied.lastIndex)
        }
        return width
    }

    private fun pillWidth(expression: String, closable: Boolean): Int =
        pillWidthCache.getOrPut(expression to closable) {
            ExpressionPill(
                expression = expression,
                font = pillFont,
                closable = closable,
                onClose = {}
            ).preferredSize.width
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
        val hidden = applied.size - pillPlan.shown.size
        return if (hidden <= 0) emptyList() else applied.take(hidden)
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
 * 一条已应用的表达式胶囊：圆角底色 + 按 SpEL 词法着色的表达式，最后一条可关闭。
 *
 * [textWidthLimit] 不为 null 时按像素上限截断文本（单条胶囊超出可用宽度），
 * tooltip 始终保留完整表达式。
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
) : JPanel(FlowLayout(FlowLayout.LEFT, PILL_GAP, 0)) {

    private val textLabel = SimpleColoredComponent()

    /** 胶囊里实际显示的文本；超宽时已按像素省略。 */
    val displayText: String

    /** 文本自然宽度：计算折叠方案时用来推算截断量。 */
    val textWidth: Int get() = textLabel.preferredSize.width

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
}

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

/** 输入结构错误的提示色。 */
private val SYNTAX_ERROR_COLOR = JBColor(Color(0xC94F46), Color(0xFF8A80))
