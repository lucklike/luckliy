package com.luckyframework.idea.debug.ui

import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.ui.ColorUtil
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.invoke.DebugCodeArguments
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugResultScript
import com.luckyframework.idea.debug.invoke.DebugTarget
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Node
import org.commonmark.parser.Parser
import org.commonmark.renderer.NodeRenderer
import org.commonmark.renderer.html.HtmlNodeRendererContext
import org.commonmark.renderer.html.HtmlRenderer
import java.awt.Component
import java.awt.Dimension
import javax.swing.JEditorPane
import javax.swing.SwingUtilities

/**
 * Label 代码模式的帮助文档。
 *
 * 参数 Java 代码与 Result 脚本右侧工具栏的帮助按钮共用这里：参数页说明
 * 如何实现 `create()`，脚本页说明 `handle()` 的返回值协议。正文用 Markdown
 * 编写（`resources/help` 下的 Markdown 文件），由 CommonMark 引擎渲染成 HTML 后放进
 * 可滚动、可调整大小的弹窗；弹窗打开期间监听配色方案与外观变化，切换主题后立即重新渲染。
 */
internal object DebugCodeHelp {

    /** 帮助页的 Markdown 引擎：解析与渲染分离；代码块交给 Java 高亮器输出内联颜色。 */
    private val markdownParser = Parser.builder().build()
    private val markdownRenderer = HtmlRenderer.builder()
        .nodeRendererFactory { context -> CodeBlockRenderer(context) }
        .build()

    /** 参数 Java 代码的帮助内容；示例使用当前参数对应的类名。 */
    fun argumentBody(parameter: DebugParameter): String = markdownBody(
        "java-argument-code.md",
        "parameterName" to parameter.name,
        "parameterType" to parameter.genericTypeName,
        "className" to DebugCodeArguments.classNameOf(parameter.index)
    )

    /** Result 脚本的帮助内容；展示当前方法声明的真实返回类型。 */
    fun scriptBody(target: DebugTarget): String {
        val resultType = target.returnType?.genericTypeName?.takeIf { it.isNotBlank() } ?: "java.lang.Object"
        return markdownBody(
            "result-script.md",
            "resultType" to resultType,
            "scriptClass" to DebugResultScript.CLASS_NAME
        )
    }

    /** 加载 Markdown 模板、填充占位符并渲染成 HTML。 */
    private fun markdownBody(templateName: String, vararg values: Pair<String, String>): String {
        val markdown = values.fold(template(templateName)) { text, (key, value) ->
            text.replace("{{" + key + "}}", value)
        }
        return markdownRenderer.render(markdownParser.parse(markdown))
    }

    /** 帮助正文与插件一起打包，缺失时说明构建产物不完整。 */
    private fun template(name: String): String =
        DebugCodeHelp::class.java.getResourceAsStream("/help/" + name)?.use { stream ->
            stream.readBytes().toString(Charsets.UTF_8)
        } ?: error("Missing help template: help/$name")

    /**
     * 在 [anchor] 下方弹出帮助窗口；窗口大小可调整并被平台记住。
     *
     * [body] 每次调用都重新生成正文：主题切换后需要按新配色重新渲染。
     */
    fun show(project: Project, anchor: Component, title: String, body: () -> String) {
        val pane = JEditorPane("text/html", page(body())).apply {
            isEditable = false
            isOpaque = false
            font = UIUtil.getLabelFont()
            putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
            caretPosition = 0
            border = JBUI.Borders.empty(10, 12)
        }
        val scroll = JBScrollPane(pane).apply {
            border = JBUI.Borders.empty()
            preferredSize = Dimension(JBUI.scale(640), JBUI.scale(520))
            viewport.isOpaque = false
        }
        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(scroll, pane)
            .setTitle(title)
            .setResizable(true)
            .setMovable(true)
            .setRequestFocus(true)
            .setCancelOnClickOutside(true)
            .setDimensionServiceKey(project, "LuckyDebug.CodeHelp", false)
            .createPopup()
        followTheme(pane, scroll, popup, body)
        popup.showUnderneathOf(anchor)
    }

    /**
     * 弹窗打开期间跟随主题：切换配色方案或 IDE 外观后重新渲染正文。
     *
     * 高亮颜色是 Markdown 渲染阶段写进 HTML 的内联颜色，换主题必须重建文档；
     * 重建会复位滚动位置，刷新前后保存并恢复。监听器挂在弹窗自己的 `Disposable`
     * 上，弹窗关闭即注销；同一轮事件里的多次通知合并成一次刷新。
     */
    private fun followTheme(pane: JEditorPane, scroll: JBScrollPane, popup: JBPopup, body: () -> String) {
        // 弹窗本身是 Disposable：关闭被销毁时一并注销消息总线连接
        Disposer.register(popup, bindThemeRefresh(pane, scroll, { popup.isVisible }, body))
    }

    /**
     * 订阅主题事件并在 [isVisible] 为真时重建正文；返回的连接由调用方负责注销。
     *
     * 单独抽出便于在没有真实弹窗的测试里验证“切换方案 → 正文更新”。
     */
    internal fun bindThemeRefresh(
        pane: JEditorPane,
        scroll: JBScrollPane,
        isVisible: () -> Boolean,
        body: () -> String
    ): Disposable {
        val disposable = Disposer.newDisposable("LuckyDebug.CodeHelp")
        var pending = false
        fun refresh() {
            pending = false
            if (!isVisible()) {
                return
            }
            val vertical = scroll.verticalScrollBar.value
            val horizontal = scroll.horizontalScrollBar.value
            pane.font = UIUtil.getLabelFont()
            pane.text = page(body())
            pane.caretPosition = 0
            SwingUtilities.invokeLater {
                scroll.verticalScrollBar.value = vertical
                scroll.horizontalScrollBar.value = horizontal
            }
        }
        fun scheduleRefresh() {
            if (pending) {
                return
            }
            pending = true
            SwingUtilities.invokeLater { refresh() }
        }
        val bus = ApplicationManager.getApplication().messageBus
        bus.connect(disposable).subscribe(EditorColorsManager.TOPIC, EditorColorsListener { scheduleRefresh() })
        bus.connect(disposable).subscribe(LafManagerListener.TOPIC, LafManagerListener { scheduleRefresh() })
        return disposable
    }

    /**
     * 帮助页面的 HTML 包装：正文颜色、标题字号与代码字体随当前主题。
     *
     * Markdown 引擎只负责生成正文片段，页面级的字号与配色集中在这里，
     * 弹窗在浅色/深色主题下保持同一套版式。
     */
    private fun page(body: String): String {
        val labelFont = UIUtil.getLabelFont()
        val baseSize = labelFont.size
        val textColor = "#" + ColorUtil.toHex(UIUtil.getLabelForeground())
        val background = "#" + ColorUtil.toHex(UIUtil.getPanelBackground())
        val codeBackground = "#" + ColorUtil.toHex(UIUtil.getPanelBackground().darker())
        // 代码块与语法高亮共用当前配色方案的前景/背景，深浅主题都能保持对比度
        val codeForeground = CodePalette.current().foreground
        val codeFont = DebugCodeHighlighter.monoFontFamily()
        return """
            <html><head><style>
            body { font-family: "${labelFont.family}"; color: $textColor; background: $background; margin: 0; }
            h1 { font-size: ${baseSize + 5}px; margin: 0 0 10px 0; }
            h2 { font-size: ${baseSize + 1}px; margin: 14px 0 6px 0; }
            p { margin: 6px 0; }
            ul { margin: 4px 0 4px 20px; padding: 0; }
            li { margin: 3px 0; }
            pre { font-family: "$codeFont"; color: $codeForeground; background-color: $codeBackground; margin: 6px 0; }
            code { font-family: "$codeFont"; }
            blockquote { margin: 6px 0 6px 14px; }
            hr { margin: 10px 0; }
            </style></head><body>$body</body></html>
        """.trimIndent()
    }
}

/**
 * 围栏/缩进代码块的渲染器：把代码交给 [DebugCodeHighlighter] 着色。
 *
 * 默认渲染器只输出 `<pre><code>` 纯文本，JEditorPane 拿不到颜色；
 * 这里用内联 `<font color>` 输出，弹窗监听主题变化后重新渲染即可换色。
 */
private class CodeBlockRenderer(
    private val context: HtmlNodeRendererContext
) : NodeRenderer {

    override fun getNodeTypes(): Set<Class<out Node>> =
        setOf(FencedCodeBlock::class.java, IndentedCodeBlock::class.java)

    override fun render(node: Node) {
        val literal = when (node) {
            is FencedCodeBlock -> node.literal
            is IndentedCodeBlock -> node.literal
            else -> return
        }
        val language = (node as? FencedCodeBlock)?.info?.trim()?.substringBefore(' ').orEmpty()
        val writer = context.writer
        writer.raw("<pre><code")
        if (language.isNotEmpty()) {
            writer.raw(" class=\"language-")
            writer.raw(language)
            writer.raw("\"")
        }
        writer.raw(">")
        writer.raw(DebugCodeHighlighter.highlight(literal.trimEnd('\n')))
        writer.raw("</code></pre>\n")
    }
}
