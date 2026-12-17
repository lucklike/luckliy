package com.luckyframework.idea.debug.ui

import com.intellij.markdown.utils.CodeFenceSyntaxHighlighterGeneratingProvider
import com.intellij.markdown.utils.MarkdownToHtmlConverter
import com.intellij.markdown.utils.lang.CodeBlockHtmlSyntaxHighlighter
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.GeneratingProvider
import org.intellij.markdown.parser.LinkMap
import org.intellij.plugins.markdown.extensions.CodeFenceGeneratingProvider
import java.net.URI
import java.text.NumberFormat
import java.util.Locale

/**
 * Markdown 正文的预览渲染。
 *
 * 输出的是可以直接交给内置预览宿主（`MarkdownHtmlPanel`）的 HTML 片段：页面骨架、
 * 样式表、脚本、剪贴板桥全部由 Markdown 插件负责，这里不再自带 `<style>`，
 * 因此版式与内置 Markdown 预览同源，深浅色也跟随内置的主题样式表。
 *
 * 解析与生成走 IDEA 自己的组件：平台内置的 markdown4j 解析器
 * （`org.intellij.markdown`）+ `MarkdownToHtmlConverter`，GFM flavour 只替换
 * 围栏代码块的生成器，换成 Markdown 插件的 `DefaultCodeFenceGeneratingProvider`。
 * 于是代码块的 DOM 与内置预览逐字节一致：`pre.code-fence` 里带
 * `.code-fence-highlighter-copy-button` 与 `data-fence-content`，点击由插件的
 * copy-button.js 经 BrowserPipe 回 IDE 写剪贴板，图标、悬停显隐、提示气泡
 * 都用插件自己的 copy-button.css，本文件不参与。
 *
 * 剩下两项内置能力受编译基线限制只能在这里等价产出，但类名与结构照抄内置：
 *
 *  - GitHub Alerts（`> [!NOTE]`）：内置由 `MarkdownAlertGeneratingProvider` 生成，
 *    该类 2024.1 尚不存在，因此这里自己拼 `blockquote.markdown-alert.markdown-alert-{type}`
 *    + `p.markdown-alert-title` + `img.markdown-alert-icon`；图标地址用插件
 *    `MarkdownAlertIcons` 的资源名，并带内置的 `md-do-not-process-path` 豁免标记，
 *    避免宿主把它当成正文旁边的相对图片重写，旧平台没有该资源时只留标题文字。
 *  - 标题锚点：内置 `HeaderGeneratingProvider` 的构造在 2024.1 与 2026.3 之间不兼容
 *    （2026.3 多了一个 `HeaderAnchorCache` 参数），硬引用会在旧平台抛
 *    `NoSuchMethodError`，因此 id 在这里按 GitHub 的 slug 规则计算。
 *
 * Markdown 正文里内嵌的原始 HTML 按 CommonMark/GFM 规则直接交给浏览器，与 HTML
 * 结果的预览行为一致：展示的是本机接口返回的内容，不做沙箱级清洗。
 */
internal object MarkdownPreview {

    /** 单次渲染的正文上限：渲染在 EDT 上跑，超大正文只渲染前缀。 */
    private const val MAX_RENDER_CHARS = 512 * 1024

    /**
     * 内置 Alert 图标资源所在目录，与插件 `MarkdownAlertIcons.RESOURCE_DIRECTORY` 一致。
     *
     * 预览宿主会把插件注册的 browser 资源挂到该相对路径下，所以片段里只写相对地址。
     */
    private const val ALERT_ICON_DIR = "alertIcons"

    /** 旧平台（2024.1）没有 Alert 图标资源，此时只输出标题文字，避免裂图。 */
    private val supportsAlertIcons: Boolean = runCatching {
        Class.forName("org.intellij.plugins.markdown.ui.preview.html.MarkdownAlertIcons")
        true
    }.getOrDefault(false)

    private val extensions = listOf(TablesExtension.create())

    private val parser = Parser.builder().extensions(extensions).build()

    private val renderer = HtmlRenderer.builder().extensions(extensions).build()

    /** Alert 起始标记：`> [!NOTE]`，GFM 会把它留在 blockquote 的首个段落里。 */
    private val ALERT_HEAD = Regex("""(?i)<blockquote>\s*<p>\s*\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\]\s*""")

    /** 内置渲染给标题不带 id，锚点由这里补；已有 id 的原始 HTML 不覆盖。 */
    private val HEADER = Regex("""(?is)<h([1-6])(\s[^>]*)?>(.*?)</h\1\s*>""")

    private val HTML_TAG = Regex("""(?is)<[^>]+>""")

    private val SLUG_NOISE = Regex("""[^\p{L}\p{N}\s_-]+""")

    /** 内置预览宿主的源码位置属性默认名（与 ScrollSync.js 读的同一个）。 */
    private const val DEFAULT_POSITION_ATTRIBUTE = "md-src-pos"

    /** 从已渲染的节点上探属性名：插件生成的代码块自带 `xxx="0..12"`。 */
    private val POSITION_PROBE = Regex("""\s([\w-]+)="0\.\.\d+" """)

    /**
     * 内置的「不要重写这个图片地址」标记。
     *
     * 宿主装载片段时会给一切 `<img>` 按文档基准重写地址
     * （`IncrementalDOMBuilder.preprocessNode`），除非节点带这个属性；
     * 属性值就是插件 `IntelliJImageGeneratingProvider` 里的同名常量。
     */
    private const val IGNORE_PATH_ATTRIBUTE = "md-do-not-process-path"

    /**
     * 渲染成内置预览宿主可直接装载的 HTML 片段。
     *
     * [file] 是正文对应的虚拟文件，[baseUri] 是请求地址：前者让宿主按内置规则
     * 解析本地相对资源（`MarkdownImageResourceProvider` 以它为文档基准），后者
     * 交给 markdown4j 把正文里的相对链接与图片展开成绝对地址——绝对 http 地址
     * 会被宿主判为浏览器自管而原样保留，浏览器才能加载。
     *
     * 超过 [MAX_RENDER_CHARS] 的正文只渲染开头部分，并在片段顶部说明被截断，
     * 避免大结果把 EDT 卡在解析上。
     */
    fun toPreviewBody(
        project: Project,
        markdown: String,
        file: VirtualFile?,
        baseUri: String?
    ): String {
        val truncated = markdown.length > MAX_RENDER_CHARS
        val source = if (truncated) markdown.substring(0, MAX_RENDER_CHARS) else markdown
        val body = platformBody(project, source, file, baseUri) ?: commonMarkBody(source)
        val notice = if (!truncated) {
            ""
        } else {
            "<p>Preview shows the first " + grouped(MAX_RENDER_CHARS) + " of " +
                grouped(markdown.length) + " characters.</p>"
        }
        return wrapRoot(notice + (body?.let { enhance(it) } ?: escaped(markdown)), markdown.length)
    }

    /**
     * 包一层带源码位置属性的根元素。
     *
     * 预览宿主的 ScrollSync.js 把 `document.body` 的第一个子节点当作文档根，
     * 读它的位置属性求文档总偏移，读不到就抛
     * 「First body child is expected to be the root of the document!」。
     * 内置预览的生成链会给每个节点标位置，而平台渲染链只给插件生成的
     * 代码块标，标题与段落都没有，所以这里补一个覆盖全文的根。
     *
     * 属性名从片段里已有的值探测（跟随插件），探不到才用内置默认名。
     */
    private fun wrapRoot(body: String, documentLength: Int): String {
        val attribute = POSITION_PROBE.find(body)?.groupValues?.get(1) ?: DEFAULT_POSITION_ATTRIBUTE
        return "<div $attribute=\"0..$documentLength\">" + body.trim() + "</div>"
    }

    /** IDEA 内置渲染链：GFM flavour + 插件的代码块生成器，相对链接按 [baseUri] 展开。 */
    private fun platformBody(
        project: Project,
        markdown: String,
        file: VirtualFile?,
        baseUri: String?
    ): String? = runCatching {
        MarkdownToHtmlConverter(previewFlavour(project, file))
            .convertMarkdownToHtml(markdown, resolvedBaseUri(baseUri))
    }.getOrNull()?.takeIf { it.isNotBlank() }?.let { stripBodyWrapper(it) }

    /**
     * 基准地址只在能解析为绝对 URI 时才传给渲染链。
     *
     * markdown4j 拿到非法 URI 会抛异常，连累整次渲染退回兼容路径（丢了内置
     * 代码块结构），所以宁可不用基准也不能丢渲染。
     */
    private fun resolvedBaseUri(baseUri: String?): String {
        val candidate = baseUri?.takeIf { it.isNotBlank() } ?: return ""
        return runCatching { URI(candidate) }.getOrNull()
            ?.takeIf { it.isAbsolute }
            ?.toString()
            ?: ""
    }

    /**
     * 与内置预览同源的 GFM flavour，只替换围栏代码块的生成器。
     *
     * 默认的 `CodeFenceGeneratingProvider` 只输出纯文本代码块；换成插件的代码块
     * 生成器后，代码块连同复制按钮一起按内置预览的结构生成。插件注册的
     * [CodeFenceGeneratingProvider] 扩展（如 Mermaid）原样传给它，行为才和内置一致。
     */
    private fun previewFlavour(project: Project, file: VirtualFile?) = object : GFMFlavourDescriptor() {
        override fun createHtmlGeneratingProviders(
            linkMap: LinkMap,
            baseURI: URI?
        ): Map<IElementType, GeneratingProvider> =
            super.createHtmlGeneratingProviders(linkMap, baseURI) + mapOf(
                MarkdownElementTypes.CODE_FENCE to (builtinFenceProvider(project, file)
                    // 插件不可用时仍有语法着色，只是没有内置的复制按钮
                    ?: CodeFenceSyntaxHighlighterGeneratingProvider(
                        CodeBlockHtmlSyntaxHighlighter(project)
                    ))
            )
    }

    /**
     * 反射构造插件的 `DefaultCodeFenceGeneratingProvider`。
     *
     * 该类在插件源码里是 `internal`（字节码上是 public），跳模块没有公开入口，
     * 只能按类型反射。构造签名 2024.1 与 2026.3 完全一致，且只校验第一个参数，
     * `file` 可以为空。失败时返回 null，由调用方退回平台的着色 provider。
     *
     * `file` 在插件侧只喂给 `CommandRunnerExtension.getRunnerByFile`（代码块的运行
     * 按钮），与取语法着色器无关；结果面板的虚拟正文不是可运行源文件，
     * 因此不会多出运行入口。
     */
    private fun builtinFenceProvider(project: Project, file: VirtualFile?): GeneratingProvider? = runCatching {
        Class.forName("org.intellij.plugins.markdown.ui.preview.html.DefaultCodeFenceGeneratingProvider")
            .getConstructor(
                Array<CodeFenceGeneratingProvider>::class.java,
                Project::class.java,
                VirtualFile::class.java
            )
            .newInstance(
                CodeFenceGeneratingProvider.collectProviders().toTypedArray(),
                project,
                file
            ) as? GeneratingProvider
    }.getOrNull()

    /** 内置渲染产出的是带 `<body>` 的片段，宿主只要正文，这里先剥掉。 */
    private fun stripBodyWrapper(html: String): String {
        val opened = html.replaceFirst(Regex("""(?i)^\s*<body[^>]*>"""), "")
        val end = opened.lastIndexOf("</body>", ignoreCase = true)
        return if (end < 0) opened else opened.substring(0, end).trimEnd()
    }

    /** 补齐内置有、而平台渲染链不产的两项：标题锚点 id 与 GitHub Alerts。 */
    private fun enhance(html: String): String = convertAlerts(addHeaderIds(html))

    /**
     * 给标题补 id，规则与内置一致：小写、丢弃标点、空白转 `-`，同名追加序号。
     *
     * 内置的 `HeaderGeneratingProvider` 只加 id，不产可见的链接图标，这里保持一致。
     */
    private fun addHeaderIds(html: String): String {
        val used = HashMap<String, Int>()
        return HEADER.replace(html) { match ->
            val tag = match.groupValues[1]
            val attrs = match.groupValues[2]
            val inner = match.groupValues[3]
            if (attrs.contains("id=", ignoreCase = true)) {
                return@replace match.value
            }
            val id = uniqueSlug(plainText(inner), used)
            "<h$tag id=\"$id\"$attrs>$inner</h$tag>"
        }
    }

    /** 同名标题按内置的 `id-1`、`id-2` 递增，避免锚点互相覆盖。 */
    private fun uniqueSlug(text: String, used: MutableMap<String, Int>): String {
        val base = text.lowercase(Locale.ROOT)
            .replace(SLUG_NOISE, "")
            .trim()
            .replace(Regex("""\s+"""), "-")
            .ifEmpty { "section" }
        val seen = used.merge(base, 1) { old, _ -> old + 1 } ?: 1
        return if (seen == 1) base else "$base-${seen - 1}"
    }

    /** 取标题的可读文本：去掉内嵌标签并还原常用实体。 */
    private fun plainText(html: String): String = html
        .replace(HTML_TAG, "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
        .trim()

    /**
     * 把 `> [!NOTE]` 形式的引用块换成内置的 Alert 结构。
     *
     * 内置由插件自己的 PSI 识别 Alert，平台渲染链只会留下一个普通 blockquote，
     * 这里按同样的类名与标签改写，样式表才能命中。Alert 标记后的正文原样保留；
     * 标记独占一行时不留下空段落。
     */
    private fun convertAlerts(html: String): String = ALERT_HEAD.replace(html) { match ->
        val type = match.groupValues[1].lowercase(Locale.ROOT)
        val rest = html.substring(match.range.last + 1)
        val head = "<blockquote class=\"markdown-alert markdown-alert-$type\">" +
            "<p class=\"markdown-alert-title\">" + alertIcon(type) + alertTitle(type) + "</p>"
        // 标记自己占一段时后面的 <p> 会空掉，直接让正文段落接上
        if (rest.startsWith("</p>")) head else head + "<p>"
    }

    /**
     * Alert 图标是插件自带的静态资源，不是正文里的相对图片。
     *
     * 宿主现在拿到了真实文档基准，会给所有不带豁免标记的 `<img>` 重写地址，
     * 而虚拟正文没有所在目录，`alertIcons/note.png` 会被当成正文旁边的图片解坏。
     * 内置自己也是靠这个属性豁免自带资源的，这里跟它一致。
     */
    private fun alertIcon(type: String): String = if (supportsAlertIcons) {
        "<img class=\"markdown-alert-icon\" src=\"$ALERT_ICON_DIR/$type.png\" alt=\"\" " +
            "$IGNORE_PATH_ATTRIBUTE=\"true\">"
    } else {
        ""
    }

    /** 标题文案与内置 MarkdownBundle 的 `markdown.preview.alert.title.*` 默认值一致。 */
    private fun alertTitle(type: String): String = when (type) {
        "note" -> "Note"
        "tip" -> "Tip"
        "important" -> "Important"
        "warning" -> "Warning"
        else -> "Caution"
    }

    /** 兜底渲染：平台组件不可用时仍给出结构化片段（代码块无着色）。 */
    private fun commonMarkBody(markdown: String): String? = runCatching {
        renderer.render(parser.parse(markdown))
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** 渲染失败或超限时兜底：按纯文本展示，不丢正文。 */
    private fun escaped(text: String): String = buildString {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '\n' -> append("<br>")
                else -> append(ch)
            }
        }
    }

    private fun grouped(value: Int): String =
        NumberFormat.getIntegerInstance(Locale.ROOT).format(value)
}
