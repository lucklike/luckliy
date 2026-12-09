package com.luckyframework.idea.debug.ui

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ColorUtil
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.invoke.DebugCodeArguments
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugResultScript
import com.luckyframework.idea.debug.invoke.DebugTarget
import java.awt.Component
import java.awt.Dimension
import javax.swing.JEditorPane

/**
 * Label 代码模式的帮助文档。
 *
 * 参数 Java 代码与 Result 脚本右侧工具栏的帮助按钮共用这里：参数页说明
 * 如何实现 `create()`，脚本页说明 `handle()` 的返回值协议。文档内容较长，
 * 放在可滚动、可调整大小的弹窗里，颜色与字体跟随当前主题。
 */
internal object DebugCodeHelp {

    /** 参数 Java 代码的帮助内容；示例使用当前参数对应的类名。 */
    fun argumentBody(parameter: DebugParameter): String {
        val typeName = parameter.genericTypeName
        val example = """
            import com.fasterxml.jackson.databind.ObjectMapper;
            import org.springframework.stereotype.Component;

            @Component
            public class ${DebugCodeArguments.classNameOf(parameter.index)} {
                @Autowired
                private ObjectMapper objectMapper; // injected from the running Spring context

                public EventListener create() throws Throwable {
                    return new EventListener() {
                        @Override
                        public void onEvent(Object event) {
                            System.out.println(objectMapper.writeValueAsString(event));
                        }
                    };
                }
            }
        """.trimIndent()
        return buildString {
            append("<h3>Java argument code</h3>")
            append("<p>Build the value of parameter <b>").append(escape(parameter.name))
            append("</b> ").append(code(typeName)).append(". Use this mode when JSON cannot express it: ")
            append("an interface, an abstract class, a generic type or a class without a no-arg constructor.</p>")
            append("<h4>How it works</h4>")
            append("<ul>")
            append("<li>The launcher compiles this class with your project classpath and creates it as a Spring bean, ")
            append("so it can use any class from the module.</li>")
            append("<li>Keep <code>@Component</code>, the class name and the <code>create()</code> signature. ")
            append("<code>@Autowired</code> / <code>@Value</code> fields are injected from the running Spring context.</li>")
            append("<li>Return the argument value from <code>create()</code>. Fields, imports, ")
            append("helper methods and nested types are allowed.</li>")
            append("<li><b>Reset</b> restores this template and discards every change. ")
            append("The <b>Restore</b> link in the error hint only repairs the skeleton and keeps your code.</li>")
            append("</ul>")
            append("<h4>Example</h4>")
            append(codeBlock(example))
            append("<p>The example assumes an interface parameter and a type imported by the code. ")
            append("Replace the types and the body with your own logic.</p>")
        }
    }

    /** Result 脚本的帮助内容；展示当前方法声明的真实返回类型。 */
    fun scriptBody(target: DebugTarget): String {
        val resultType = target.returnType?.genericTypeName?.takeIf { it.isNotBlank() } ?: "java.lang.Object"
        val example = """
            import org.springframework.stereotype.Component;

            import java.util.List;

            @Component
            public class ${DebugResultScript.CLASS_NAME} {
                public Object handle(List<String> result) throws Throwable {
                    return result.stream().limit(10).toList();
                }
            }
        """.trimIndent()
        return buildString {
            append("<h3>Result script</h3>")
            append("<p>Runs in the launcher after the method returns. The value returned from ")
            append("<code>handle()</code> is what the Result tab displays.</p>")
            append("<p>Declared result type: ").append(code(resultType)).append("</p>")
            append("<h4>How it works</h4>")
            append("<ul>")
            append("<li><code>result</code> is the raw method return value with the declared type; ")
            append("void methods receive <code>null</code>.</li>")
            append("<li>Keep <code>@Component</code>, the class name and the <code>handle(...)</code> signature. ")
            append("<code>@Autowired</code> / <code>@Value</code> fields are injected from the running Spring context.</li>")
            append("<li>Blocking work needs its own timeout: the invoke RPC fails after 60 seconds. ")
            append("Files written here are local to the launcher process.</li>")
            append("<li><b>Reset</b> restores this template and discards every change. ")
            append("The <b>Restore</b> link in the error hint only repairs the skeleton and keeps your code.</li>")
            append("</ul>")
            append("<h4>Example: keep only part of the result</h4>")
            append(codeBlock(example))
            append("<p>The example assumes a <code>List&lt;String&gt;</code> result; ")
            append("adapt it to the declared type above.</p>")
        }
    }

    /** 在 [anchor] 下方弹出帮助窗口；窗口大小可调整并被平台记住。 */
    fun show(project: Project, anchor: Component, title: String, body: String) {
        val pane = JEditorPane("text/html", page(body)).apply {
            isEditable = false
            isOpaque = false
            font = UIUtil.getLabelFont()
            caretPosition = 0
            border = JBUI.Borders.empty(10, 12)
        }
        val scroll = JBScrollPane(pane).apply {
            border = JBUI.Borders.empty()
            preferredSize = Dimension(JBUI.scale(640), JBUI.scale(520))
            viewport.isOpaque = false
        }
        JBPopupFactory.getInstance()
            .createComponentPopupBuilder(scroll, pane)
            .setTitle(title)
            .setResizable(true)
            .setMovable(true)
            .setRequestFocus(true)
            .setCancelOnClickOutside(true)
            .setDimensionServiceKey(project, "LuckyDebug.CodeHelp", false)
            .createPopup()
            .showUnderneathOf(anchor)
    }

    /** 帮助页面的 HTML 包装：正文颜色与字体随当前主题。 */
    private fun page(body: String): String {
        val labelFont = UIUtil.getLabelFont()
        val textColor = ColorUtil.toHex(UIUtil.getLabelForeground())
        val background = ColorUtil.toHex(UIUtil.getPanelBackground())
        val codeFont = EditorColorsManager.getInstance().globalScheme.editorFontName
        return """
            <html><head><style>
            body { font-family: "${labelFont.family}"; color: $textColor; background: $background; margin: 0; }
            h3 { margin: 0 0 8px 0; }
            h4 { margin: 12px 0 4px 0; }
            ul { margin: 4px 0 4px 18px; padding: 0; }
            li { margin: 3px 0; }
            pre { font-family: "$codeFont"; margin: 4px 0; }
            code { font-family: "$codeFont"; }
            </style></head><body>$body</body></html>
        """.trimIndent()
    }

    /** HTML 转义：参数类型与示例代码里可能出现 `<`、`>`、`&`。 */
    private fun escape(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun code(text: String): String = "<code>" + escape(text) + "</code>"

    private fun codeBlock(text: String): String = "<pre>" + escape(text) + "</pre>"
}
