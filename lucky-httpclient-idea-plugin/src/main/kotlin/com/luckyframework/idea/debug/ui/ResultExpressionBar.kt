package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFileFactory
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.expr.ResultExpressionRegistry
import com.luckyframework.idea.debug.expr.ResultJsonModel
import com.luckyframework.idea.debug.invoke.DebugJsonPsiCopySupport
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.AbstractAction
import javax.swing.JPanel
import javax.swing.KeyStroke

/**
 * Result 页的 SpEL 表达式栏：已应用表达式的胶囊 + 单行输入框（回车提交）。
 *
 * 表达式全部以当前结果为 `#root`，求值失败时保留输入便于修改；胶囊只允许
 * 关闭最后一条（表达式按顺序叠加，取消也必须按顺序）。输入框是纯文本编辑器，
 * SpEL 高亮由 [ResultExpressionHighlighter] 直接画在标记模型上，补全上下文
 * 按虚拟文件名登记到 [ResultExpressionRegistry]。
 *
 * 输入结构检查复用注解 SpEL 的 [com.luckyframework.idea.spel.lexer.SpelSyntaxParser]，
 * 错误直接显示在输入框下方；空表达式等提交校验仍通过 [onError] 上报，由视图统一弹窗提示。
 */
internal class ResultExpressionBar(
    private val project: Project,
    private val onApply: (String) -> Unit,
    private val onRemoveLast: () -> Unit,
    private val onError: (String) -> Unit = {}
) : JPanel(BorderLayout(JBUI.scale(4), 0)), Disposable {

    /** 每个表达式栏独立的虚拟文件名：补全按文件名取 `#root` 的 JSON 结构。 */
    private val fileName = "${FILE_PREFIX}${COUNTER.incrementAndGet()}.txt"

    private val psiFile = PsiFileFactory.getInstance(project)
        .createFileFromText(fileName, PlainTextFileType.INSTANCE, "")
        .also { DebugJsonPsiCopySupport.bindOriginalFile(it) }

    /** 当前编辑器上的高亮；编辑器重建时替换。 */
    private var highlighter: ResultExpressionHighlighter? = null

    private val pillsPanel = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0)).apply {
        isOpaque = false
        isVisible = false
    }

    private val applied = ArrayList<String>()

    /** 输入结构检查的最新结果；null 表示没有错误。 */
    private var syntaxError: String? = null

    /** 输入框当前是否持有焦点，用于切换容器边框。 */
    private var shellFocused = false

    /** 求值进行中：忽略重复提交。 */
    private var busy = false

    private val metaFont: Font = runCatching {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val size = (scheme.editorFontSize - 1).coerceAtLeast(11).toFloat()
        UIUtil.getLabelFont().deriveFont(Font.PLAIN, size)
    }.getOrDefault(UIUtil.getLabelFont())

    private val pillFont: Font = metaFont.deriveFont(Font.BOLD)

    private val inputField = object : EditorTextField(
        psiFile.viewProvider.document,
        project,
        PlainTextFileType.INSTANCE
    ) {
        override fun onEditorAdded(editor: Editor) {
            super.onEditorAdded(editor)
            installHighlighter(editor)
        }

        /**
         * 输入框与外层容器共用一个边框：平台默认会把聚焦蓝框画在编辑器上，
         * 导致胶囊看起来在输入框外，这里交给 [inputShell] 统一绘制。
         */
        override fun shouldHaveBorder(): Boolean = false
    }.apply {
        setOneLineMode(true)
        minimumSize = Dimension(0, 0)
        // 输入框边框由外层容器绘制，编辑器本身保持无边框
        border = JBUI.Borders.empty()
        // 编辑器生命周期随表达式栏：由平台的 Disposer 统一释放
        setDisposedWith(this@ResultExpressionBar)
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
            editor.setHorizontalScrollbarVisible(true)
            installEnterHandler(editor)
            editor.contentComponent.addFocusListener(object : FocusAdapter() {
                override fun focusGained(event: FocusEvent) = updateShellBorder(true)

                override fun focusLost(event: FocusEvent) = updateShellBorder(false)
            })
        }
    }

    /**
     * 输入框整体：胶囊与输入区共用一个边框。
     *
     * 胶囊放在边框内部左侧，视觉上与输入文字同属一个输入框；
     * 点击胶囊区域时把焦点交回输入框。
     */
    private val inputShell = object : JPanel(BorderLayout(JBUI.scale(4), 0)) {
        init {
            isOpaque = true
            background = editorBackground()
            border = defaultShellBorder
            addMouseListener(object : MouseAdapter() {
                override fun mousePressed(event: MouseEvent) = requestInputFocus()
            })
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
        background = editorBackground()
        border = JBUI.Borders.empty(2, 8, 2, 6)
        isVisible = false
        inputShell.add(pillsPanel, BorderLayout.WEST)
        inputShell.add(inputField, BorderLayout.CENTER)
        add(inputShell, BorderLayout.CENTER)
        add(syntaxLabel, BorderLayout.SOUTH)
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
        inputField.isEnabled = !value
    }

    /** 求值成功后清空输入，等待下一条表达式。 */
    fun clearInput() {
        if (inputField.text.isNotEmpty()) {
            inputField.text = ""
        }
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

    internal fun syntaxErrorForTest(): String? = syntaxError

    internal fun setInputForTest(text: String) {
        inputField.text = text
    }

    internal fun submitForTest() = submit()

    internal fun closeLastForTest() = onRemoveLast()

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
            onError("请输入 SpEL 表达式")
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

    /** 聚焦时由外层容器画蓝框，让胶囊与输入区看起来是同一个输入框；语法错误优先显示红框。 */
    private fun updateShellBorder(focused: Boolean) {
        shellFocused = focused
        applyShellBorder()
    }

    private fun applyShellBorder() {
        inputShell.border = when {
            syntaxError != null -> syntaxErrorBorder
            shellFocused -> focusedShellBorder
            else -> defaultShellBorder
        }
        inputShell.repaint()
    }

    private fun rebuildPills() {
        pillsPanel.removeAll()
        if (applied.isEmpty()) {
            pillsPanel.isVisible = false
        } else {
            pillsPanel.isVisible = true
            val hidden = applied.size - MAX_PILLS
            if (hidden > 0) {
                pillsPanel.add(summaryPill(hidden))
            }
            val shown = if (hidden > 0) applied.takeLast(MAX_PILLS) else applied
            shown.forEachIndexed { index, expression ->
                pillsPanel.add(
                    ExpressionPill(
                        expression = expression,
                        font = pillFont,
                        closable = index == shown.lastIndex,
                        onClose = onRemoveLast
                    )
                )
            }
        }
        pillsPanel.revalidate()
        pillsPanel.repaint()
    }

    private fun summaryPill(hidden: Int): JBLabel = JBLabel("+$hidden").apply {
        isOpaque = false
        font = pillFont
        foreground = EXPRESSION_PILL_FOREGROUND
        border = JBUI.Borders.empty(2, 6)
        toolTipText = "还有 $hidden 条更早的表达式"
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

    private fun editorBackground(): Color = runCatching {
        EditorColorsManager.getInstance().globalScheme.defaultBackground
    }.getOrDefault(UIUtil.getPanelBackground())

    private companion object {
        const val FILE_PREFIX = "lucky-result-expression-"
        const val ENTER_ACTION = "lucky.result.expression.apply"
        const val ENTER_INSTALLED = "lucky.result.expression.enter.installed"
        const val MAX_PILLS = 3
        const val MAX_SYNTAX_CHARS = 120
        val COUNTER = AtomicInteger()
    }
}

/**
 * 一条已应用的表达式胶囊：圆角底色 + 按 SpEL 词法着色的表达式，最后一条可关闭。
 */
private class ExpressionPill(
    expression: String,
    font: Font,
    closable: Boolean,
    onClose: () -> Unit
) : JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0)) {

    init {
        isOpaque = false
        border = JBUI.Borders.empty(2, 8, 2, 8)
        toolTipText = expression
        add(highlightedExpression(expression, font))
        if (closable) {
            add(
                JBLabel(AllIcons.Actions.Close).apply {
                    isOpaque = false
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    toolTipText = "取消最后一条表达式"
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

/** 胶囊内表达式：截断后按 token 着色，颜色取自 SpEL 高亮键。 */
private fun highlightedExpression(expression: String, font: Font): SimpleColoredComponent =
    SimpleColoredComponent().apply {
        isOpaque = false
        this.font = font
        val display = StringUtil.shortenTextWithEllipsis(expression, EXPRESSION_MAX_CHARS, 0)
        for (span in ResultExpressionTokens.spansOf(display)) {
            append(
                display.substring(span.range.startOffset, span.range.endOffset),
                expressionAttributes(span.key)
            )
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

private val EXPRESSION_PILL_BACKGROUND = JBColor(Color(0xEAF1FE), Color(0x2B3A4F))
private val EXPRESSION_PILL_FOREGROUND = JBColor(Color(0x2C5FA8), Color(0x9CC3FF))

/** 输入框容器的默认/聚焦/语法错误边框。 */
private val defaultShellBorder = JBUI.Borders.customLine(JBColor.border(), 1, 1, 1, 1)
private val focusedShellBorder = JBUI.Borders.customLine(JBColor(Color(0x4B6EAF), Color(0x6A8FD8)), 1, 1, 1, 1)
private val syntaxErrorBorder = JBUI.Borders.customLine(JBColor(Color(0xC94F46), Color(0xFF8A80)), 1, 1, 1, 1)

/** 输入结构错误的提示色。 */
private val SYNTAX_ERROR_COLOR = JBColor(Color(0xC94F46), Color(0xFF8A80))
