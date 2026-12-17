package com.luckyframework.idea.debug.ui

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * Markdown 正文渲染成内置预览宿主片段。
 *
 * 页面骨架、样式表与脚本都交给内置的 `MarkdownHtmlPanel`，这里守住 Result
 * 依赖的四件事：输出是不带 `<html>`/`<style>` 的片段、块级语法与 GFM 表格
 * 确实变成 HTML、围栏代码块走插件的生成器（带内置复制按钮结构且按语言着色）、
 * 普通文本仍被转义。标题锚点与 GitHub Alerts 由本模块补齐，类名照抄内置。
 */
class MarkdownPreviewTest : BasePlatformTestCase() {

    /**
     * 宿主的 ScrollSync.js 把 body 首个子节点当作文档根，要求它带覆盖全文的
     * 源码位置属性，否则报「First body child is expected to be the root of the
     * document!」；片段开头也不能是空白，否则首个节点是文本。
     */
    fun `test root element carries the document source range`() {
        val markdown = "# 标题\n\n正文段落。\n\n- 项目"
        val html = body(markdown)
        assertTrue("fragment must start with an element: $html", html.startsWith("<div "))
        assertTrue(
            "missing document range: $html",
            html.startsWith("<div md-src-pos=\"0..${markdown.length}\">")
        )
        assertTrue("body should stay inside the root: $html", html.contains("<p>正文段落。</p>"))
        assertTrue("root must be closed: $html", html.endsWith("</div>"))
    }

    /** 代码块自带位置属性时，根元素跟随同一个属性名。 */
    fun `test root reuses the position attribute from rendered nodes`() {
        val html = body("```java\nint a;\n```")
        assertTrue("root should use the builtin attribute name: $html", html.startsWith("<div md-src-pos="))
    }

    /** 宿主自己生成页面骨架，片段再带一套会打架，尤其不能有自己的 `<style>`。 */
    fun `test output is a bare fragment`() {
        val html = body("hello")
        assertFalse("fragment must not carry a document: $html", html.contains("<html"))
        assertFalse("fragment must not carry head: $html", html.contains("<head"))
        assertFalse("fragment must not ship its own style: $html", html.contains("<style"))
        assertTrue("text should survive: $html", html.contains("hello"))
    }

    /** 标题的 id 由本模块补（插件的 provider 跨版本构造不兼容）。 */
    fun `test block syntax becomes html`() {
        val html = body(
            """
            # 标题

            正文 **加粗** 与 [链接](https://example.com)。

            - 第一项
            - 第二项
            """.trimIndent()
        )
        assertTrue("missing heading: $html", html.contains(">标题</h1>"))
        assertTrue("missing heading id: $html", html.contains("id=\"标题\""))
        assertTrue("missing bold: $html", html.contains("<strong>加粗</strong>"))
        assertTrue("missing link: $html", html.contains("href=\"https://example.com\""))
        assertTrue("missing list: $html", html.contains("<li>第一项</li>"))
    }

    fun `test gfm tables are rendered`() {
        val html = body(
            """
            | 名称 | 数量 |
            | --- | ---: |
            | apple | 3 |
            """.trimIndent()
        )
        assertTrue("missing table: $html", html.contains("<table>"))
        assertTrue("missing header cell: $html", html.contains("<th>名称</th>"))
        assertTrue("missing body cell: $html", html.contains("<td>apple</td>"))
    }

    /**
     * 代码块走插件的生成器：结构、复制按钮与内容编码都由内置产出，
     * 着色来自语言的 SyntaxHighlighter，颜色值随配色方案变化，只断言形态。
     */
    fun `test fenced code uses the builtin code fence structure`() {
        val html = body("```java\npublic class A {\n}\n```")
        assertTrue("missing builtin fence class: $html", html.contains("code-fence"))
        assertTrue("missing language marker: $html", html.contains("language-java"))
        assertTrue("missing builtin copy button: $html", html.contains(COPY_BUTTON_CLASS))
        assertTrue("missing encoded fence content: $html", html.contains("data-fence-content="))
        assertTrue("code should carry inline colors: $html", COLOR_STYLE.containsMatchIn(html))
        assertTrue("keyword should be wrapped: $html", html.contains(">public<"))
    }

    /** 未安装对应语言插件时退回纯文本，正文与转义都不能丢。 */
    fun `test unrecognized fence keeps its content escaped`() {
        val html = body("```notalanguage\nint a = 1 < 2;\n```")
        assertTrue("missing code content: $html", html.contains("int a = 1 &lt; 2;"))
    }

    fun `test plain text is escaped`() {
        val html = body("比较 a < b 与 & 符号")
        assertTrue("plain text should stay escaped: $html", html.contains("比较 a &lt; b 与 &amp; 符号"))
    }

    /** `> [!NOTE]` 要换成内置的 Alert 结构，标记本身不再出现在正文里。 */
    fun `test alerts become builtin alert markup`() {
        val html = body("> [!NOTE]\n> 说明正文。\n\n> [!WARNING] 同行写法")
        assertTrue("missing alert block: $html", html.contains("markdown-alert markdown-alert-note"))
        assertTrue("missing warning block: $html", html.contains("markdown-alert markdown-alert-warning"))
        assertTrue("missing alert title: $html", html.contains("markdown-alert-title"))
        assertTrue("missing alert caption: $html", html.contains(">Note</p>") || html.contains("Note</p>"))
        assertTrue("marker should be stripped: $html", !html.contains("[!NOTE]"))
        assertTrue("note body should stay: $html", html.contains("说明正文。"))
        assertTrue("inline warning body should stay: $html", html.contains("同行写法"))
    }

    /** 标记独占一行时不能留下空段落。 */
    fun `test alert marker line does not leave an empty paragraph`() {
        val html = body("> [!TIP]\n> 只有一行正文。")
        assertTrue("missing tip block: $html", html.contains("markdown-alert-tip"))
        assertFalse("empty paragraph left behind: $html", html.contains("</p><p></p>"))
    }

    /** 普通引用不能被误判成 Alert。 */
    fun `test ordinary block quote stays untouched`() {
        val html = body("> 只是引用，没有标记。")
        assertTrue("missing block quote: $html", html.contains("<blockquote>"))
        assertFalse("should not become an alert: $html", html.contains("markdown-alert"))
    }

    /** 同名标题的锚点要能区分，否则跳转只会命中第一个。 */
    fun `test duplicate header ids get suffixed`() {
        val html = body("## 章节 A\n\n内容\n\n## 章节 A")
        assertTrue("missing first id: $html", html.contains("id=\"章节-a\""))
        assertTrue("missing suffixed id: $html", html.contains("id=\"章节-a-1\""))
    }

    /** 原始 HTML 里已有的 id 不被覆盖。 */
    fun `test explicit header id is kept`() {
        val html = body("<h2 id=\"mine\">标题</h2>\n\n正文")
        assertTrue("explicit id should survive: $html", html.contains("id=\"mine\""))
    }

    /**
     * 给了请求地址后，正文里的相对链接与图片要按内置规则展开成绝对地址，
     * 宿主才会把它们归为浏览器自管而原样保留。
     */
    fun `test relative resources are resolved against the base uri`() {
        val html = body(
            "![pic](img/b.png)\n\n[文档](./readme.html)",
            baseUri = "https://api.example.com/docs/readme.md"
        )
        assertTrue(
            "image src should be absolute: $html",
            html.contains("src=\"https://api.example.com/docs/img/b.png\"")
        )
        assertTrue(
            "link href should be absolute: $html",
            html.contains("href=\"https://api.example.com/docs/readme.html\"")
        )
    }

    /** 非法或空的基准地址不能拖垮渲染，退回内置默认行为即可。 */
    fun `test an unusable base uri keeps the fragment renderable`() {
        val html = body("![pic](img/b.png)", baseUri = "ht tp://not a uri")
        assertTrue("fence chain should still work: $html", html.contains("<img"))
        assertTrue("content should survive: $html", html.contains("img/b.png"))
    }

    /**
     * Alert 图标是插件自带资源，不是正文旁边的图片：输出时必须带内置的豁免标记，
     * 否则宿主有了文档基准后会重写它的地址。
     *
     * 2024.1 没有 `MarkdownAlertIcons`，此时根本不输出 `<img>`，无需校验。
     */
    fun `test alert icon is exempt from path rewriting`() {
        val html = body("> [!NOTE]\n> 说明正文。")
        val icon = ALERT_ICON.find(html)
        if (icon == null) {
            assertFalse("no icon means no rewriting risk: $html", html.contains("alertIcons/"))
            return
        }
        assertTrue(
            "builtin resource must skip path rewriting: ${icon.value}",
            icon.value.contains("md-do-not-process-path")
        )
    }

    /** 传了虚拟正文文件后，内置代码块结构仍要完整（文件只供资源解析）。 */
    fun `test a virtual document keeps the builtin fence structure`() {
        val file: VirtualFile = LightVirtualFile("lucky-result.md", "```java\nint a;\n```")
        val html = body("```java\npublic class A {\n}\n```", file)
        assertTrue("missing builtin fence class: $html", html.contains("code-fence"))
        assertTrue("missing builtin copy button: $html", html.contains(COPY_BUTTON_CLASS))
        assertTrue("code should carry inline colors: $html", COLOR_STYLE.containsMatchIn(html))
    }

    /** 结果面板会传虚拟正文与请求地址，这里默认两者都不带，只断言渲染本身。 */
    private fun body(markdown: String, file: VirtualFile? = null, baseUri: String? = null): String =
        MarkdownPreview.toPreviewBody(project, markdown, file, baseUri)

    private companion object {
        /** 内置生成器输出的是 `color: #000080`（冒号后带空格），不能写死无空格的形态。 */
        private val COLOR_STYLE = Regex("""color:\s*#[0-9a-fA-F]{6}""")

        /** 内置复制按钮的类名，出现即说明代码块走的是插件生成器。 */
        private const val COPY_BUTTON_CLASS = "code-fence-highlighter-copy-button"

        /** Alert 图标节点，用来单独校验它有没有被重写地址。 */
        private val ALERT_ICON = Regex("""<img class="markdown-alert-icon"[^>]*>""")
    }
}
