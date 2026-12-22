package com.luckyframework.idea.debug.history

import com.intellij.icons.AllIcons
import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.DiffRequestPanel
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.project.Project
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.DebugRenderLimits
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.ui.DebugTextFormat
import com.luckyframework.idea.debug.ui.DebugTextFormatDetector
import com.luckyframework.idea.debug.ui.ResultTabIcon
import com.luckyframework.idea.debug.ui.ScriptTabIcon
import com.luckyframework.idea.debug.ui.runInWriteSafeContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.GridLayout
import java.awt.Point
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.ScrollPaneConstants

/**
 * 选中多条调用时的对比视图：顶部对照表 + Args / Result / Script 代码对比。
 *
 * 选中两条时使用平台原生左右 diff：同屏对照、差异计数、布局切换与相同区域
 * 折叠都由平台视图提供；选中三到四条时使用并排代码页，每列内用琥珀色底
 * 标出差异片段（以第一列为基线）。同一批记录重复展示（服务刷新、主题切换）
 * 时复用已有编辑器，保留滚动位置。
 */
internal class DebugCallHistoryComparePanel(
    private val project: Project,
    private val parentDisposable: Disposable
) {

    /** 顶部对照表：HTML 富文本，内容超出固定高度时自身滚动。 */
    private val header = JEditorPane().apply {
        isEditable = false
        contentType = "text/html"
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
        font = UIUtil.getLabelFont()
        background = JBColor.PanelBackground
        border = JBUI.Borders.empty(6, 10)
    }

    private val headerScroll = JBScrollPane(header).apply {
        border = JBUI.Borders.empty()
        preferredSize = Dimension(0, JBUI.scale(158))
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
        viewport.background = JBColor.PanelBackground
    }

    /** 三条及以上时的并排代码页视图。 */
    private val columnsTabs = JTabbedPane()

    /** 两条时的平台原生左右 diff 视图。 */
    private val diffTabs = JTabbedPane()

    /** 非 Label 模式的整段 Args 页。 */
    private val wholeArgsTab = CompareTab { record ->
        record.argumentsText to argumentsLanguage(record)
    }

    private val wholeArgsDiff = DiffTab()

    private val resultTab = CompareTab { record ->
        record.resultText to resultLanguage(record)
    }

    private val scriptTab = CompareTab { record ->
        (record.scriptSource?.takeIf { it.isNotBlank() } ?: NO_SCRIPT) to DebugTextFormat.JAVA
    }

    private val resultDiff = DiffTab()

    private val scriptDiff = DiffTab()

    /** Label 模式按参数拆页：参数 index → 并排页/原生 diff 两套视图实例，重复展示时复用保留滚动状态。 */
    private val argumentTabs = LinkedHashMap<Int, ArgumentPair>()

    /** 最近一次展示的参数页列表（标题→index），供测试按标题定位页签。 */
    private var argumentSpecs: List<ArgumentTabSpec> = emptyList()

    /** 实际并排展示的记录（最多 [MAX_COMPARE_RECORDS] 条）。 */
    private var shownRecords: List<DebugCallRecord> = emptyList()

    /** 当前展示的对比方式；见 [COLUMNS_CARD] / [DIFF_CARD]。 */
    private var activeCard = COLUMNS_CARD

    private val cards = JPanel(CardLayout()).apply {
        add(columnsTabs, COLUMNS_CARD)
        add(diffTabs, DIFF_CARD)
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.customLine(JBColor.border(), 1, 0, 0, 0)
        add(headerScroll, BorderLayout.NORTH)
        add(cards, BorderLayout.CENTER)
    }

    /** 展示选中记录的对比；调用方保证至少两条。 */
    fun show(records: List<DebugCallRecord>) {
        if (records.isEmpty()) {
            return
        }
        val limited = records.take(MAX_COMPARE_RECORDS)
        shownRecords = limited
        header.text = DebugCallHistoryDetailRenderer.compareHeaderHtml(records, limited)
        header.caretPosition = 0
        headerScroll.viewport.viewPosition = Point(0, 0)
        // Label 模式每个参数独立一个标签页；其余模式仍是单页整段 Args
        val specs = buildArgumentSpecs(limited)
        argumentSpecs = specs
        if (records.size == 2) {
            showSideBySide(records[0], records[1], specs)
            showCard(DIFF_CARD)
        } else {
            showColumns(limited, specs)
            showCard(COLUMNS_CARD)
        }
    }

    /** 两条记录：平台原生左右 diff，自带差异计数、布局切换与折叠。 */
    private fun showSideBySide(
        first: DebugCallRecord,
        second: DebugCallRecord,
        specs: List<ArgumentTabSpec>
    ) {
        val desired = ArrayList<Triple<String, Icon, JComponent>>()
        if (specs.isEmpty()) {
            wholeArgsDiff.show(
                sideRequest(
                    first.argumentsText,
                    second.argumentsText,
                    argumentsLanguage(first),
                    argumentsLanguage(second),
                    first,
                    second
                )
            )
            desired += Triple("Args", formatIcon(argumentsLanguage(first)), wholeArgsDiff.component)
        } else {
            specs.forEach { spec ->
                val (firstText, firstLanguage) = argumentContent(first, spec.index)
                val (secondText, secondLanguage) = argumentContent(second, spec.index)
                val tab = argumentPairOf(spec.index).diff
                tab.show(sideRequest(firstText, secondText, firstLanguage, secondLanguage, first, second))
                desired += Triple(spec.title, formatIcon(spec.format), tab.component)
            }
        }
        resultDiff.show(
            sideRequest(
                first.resultText,
                second.resultText,
                resultLanguage(first),
                resultLanguage(second),
                first,
                second
            )
        )
        val firstScript = first.scriptSource?.takeIf { it.isNotBlank() }
        val secondScript = second.scriptSource?.takeIf { it.isNotBlank() }
        if (firstScript != null || secondScript != null) {
            scriptDiff.show(
                sideRequest(
                    firstScript ?: NO_SCRIPT,
                    secondScript ?: NO_SCRIPT,
                    DebugTextFormat.JAVA,
                    DebugTextFormat.JAVA,
                    first,
                    second
                )
            )
            desired += Triple("Script", ScriptTabIcon, scriptDiff.component)
        }
        desired += Triple("Result", ResultTabIcon, resultDiff.component)
        syncTabs(diffTabs, desired)
    }

    /** 三条及以上：并排代码页，每列内标出差异片段。 */
    private fun showColumns(records: List<DebugCallRecord>, specs: List<ArgumentTabSpec>) {
        val desired = ArrayList<Triple<String, Icon, JComponent>>()
        if (specs.isEmpty()) {
            wholeArgsTab.show(records, DebugCallHistoryDiff.ranges(records.map { it.argumentsText }))
            desired += Triple("Args", formatIcon(argumentsLanguage(records.first())), wholeArgsTab.component)
        } else {
            specs.forEach { spec ->
                val tab = argumentPairOf(spec.index).columns
                tab.show(
                    records,
                    DebugCallHistoryDiff.ranges(records.map { argumentContent(it, spec.index).first })
                )
                desired += Triple(spec.title, formatIcon(spec.format), tab.component)
            }
        }
        val hasScript = records.any { !it.scriptSource.isNullOrBlank() }
        if (hasScript) {
            // 部分记录没有 Script 时该列显示占位文本，比较只会把整段脚本涂满；
            // 因此只有全部记录都有脚本时才做差异高亮
            val scriptRanges = if (records.all { !it.scriptSource.isNullOrBlank() }) {
                DebugCallHistoryDiff.ranges(records.map { it.scriptSource.orEmpty() })
            } else {
                List(records.size) { emptyList() }
            }
            scriptTab.show(records, scriptRanges)
        }
        resultTab.show(records, DebugCallHistoryDiff.ranges(records.map { it.resultText }))
        if (hasScript) {
            desired += Triple("Script", ScriptTabIcon, scriptTab.component)
        }
        desired += Triple("Result", ResultTabIcon, resultTab.component)
        syncTabs(columnsTabs, desired)
    }

    /**
     * Label 模式的参数页列表：标题取首个含该参数的记录的参数名。
     *
     * 任一记录带 Label 参数快照就按参数拆页；非 Label 模式返回空列表。
     */
    private fun buildArgumentSpecs(records: List<DebugCallRecord>): List<ArgumentTabSpec> {
        val perRecord = records.map { DebugCallHistoryArguments.labelArgumentsOf(it) }
        if (perRecord.all { it.isEmpty() }) {
            return emptyList()
        }
        return perRecord.flatten().map { it.index }.distinct().sorted().map { index ->
            val argument = perRecord.flatten().firstOrNull { it.index == index }
            ArgumentTabSpec(
                index = index,
                title = argument?.name ?: "arg$index",
                format = argument?.let { languageOf(it.mode) } ?: DebugTextFormat.TEXT
            )
        }
    }

    /** 传参方式对应的编辑器语言。 */
    private fun languageOf(mode: DebugLabelMode): DebugTextFormat = when (mode) {
        DebugLabelMode.SIMPLE -> DebugTextFormat.TEXT
        DebugLabelMode.JSON -> DebugTextFormat.JSON
        DebugLabelMode.JAVA -> DebugTextFormat.JAVA
    }

    /** 单条记录在指定参数位的文本与编辑器语言；记录没有该参数时用占位文本。 */
    private fun argumentContent(record: DebugCallRecord, index: Int): Pair<String, DebugTextFormat> {
        val argument = DebugCallHistoryArguments.labelArgumentsOf(record)
            .firstOrNull { it.index == index }
            ?: return NO_ARGUMENT to DebugTextFormat.TEXT
        return argument.text to languageOf(argument.mode)
    }

    private fun argumentPairOf(index: Int): ArgumentPair = argumentTabs.getOrPut(index) {
        ArgumentPair(
            columns = CompareTab { record -> argumentContent(record, index) },
            diff = DiffTab()
        )
    }

    /**
     * 调整页签的标题、图标与顺序至与 desired 一致；组件实例复用，不重建编辑器。
     */
    private fun syncTabs(pane: JTabbedPane, desired: List<Triple<String, Icon, JComponent>>) {
        for (i in pane.tabCount - 1 downTo 0) {
            if (desired.none { it.third === pane.getComponentAt(i) }) {
                pane.removeTabAt(i)
            }
        }
        desired.forEachIndexed { position, entry ->
            val existing = (0 until pane.tabCount).firstOrNull { pane.getComponentAt(it) === entry.third }
            if (existing == null || existing != position || pane.getTitleAt(existing) != entry.first ||
                pane.getIconAt(existing) != entry.second
            ) {
                if (existing != null) {
                    pane.removeTabAt(existing)
                }
                pane.insertTab(entry.first, entry.second, entry.third, null, position)
            }
        }
    }

    /** Args/参数页签图标取内容格式对应的文件类型图标，与调试页参数胶囊一致；
     * Script/Result 页签直接复用调试页的自绘图标。 */
    private fun formatIcon(format: DebugTextFormat): Icon =
        DebugCallHistoryCodeEditor.fileTypeOf(format).icon ?: AllIcons.FileTypes.Text

    /** 构造一次左右 diff 请求；两侧按各自的格式单独决定语法高亮。 */
    private fun sideRequest(
        firstText: String,
        secondText: String,
        firstLanguage: DebugTextFormat,
        secondLanguage: DebugTextFormat,
        first: DebugCallRecord,
        second: DebugCallRecord
    ): SimpleDiffRequest {
        val factory = DiffContentFactory.getInstance()
        val firstContent = factory.create(
            project,
            firstText,
            DebugCallHistoryCodeEditor.fileTypeOf(firstLanguage)
        )
        val secondContent = factory.create(
            project,
            secondText,
            DebugCallHistoryCodeEditor.fileTypeOf(secondLanguage)
        )
        return SimpleDiffRequest(
            null,
            firstContent,
            secondContent,
            sideTitle(0, first),
            sideTitle(1, second)
        )
    }

    /** 原生 diff 的左右标题：#序号 · 时间 · 状态 · 耗时（准备阶段明显时带方法执行耗时）。 */
    private fun sideTitle(index: Int, record: DebugCallRecord): String =
        "#${index + 1} · ${DebugCallHistorySearch.formatTimeOfDay(record.timestampMillis)}" +
            " · ${record.status} · ${DebugCallHistorySearch.formatDuration(record)}"

    /** 切换对比方式；未变化时不重新布局，避免每次选择都闪烁。 */
    private fun showCard(card: String) {
        if (activeCard == card) {
            return
        }
        activeCard = card
        (cards.layout as CardLayout).show(cards, card)
        cards.revalidate()
        cards.repaint()
    }

    /** 当前对比的记录 id，按列顺序排列；供测试与父面板校验。 */
    internal fun recordIds(): List<Long> = shownRecords.map { it.id }

    /** 当前对比视图的页签标题（Args/参数名/Script/Result）。 */
    internal fun tabTitlesForTest(): List<String> {
        val pane = if (activeCard == DIFF_CARD) diffTabs else columnsTabs
        return (0 until pane.tabCount).map { pane.getTitleAt(it) }
    }

    /** 当前对比视图的页签图标；供测试验证格式图标已装配。 */
    internal fun tabIconsForTest(): List<Icon?> {
        val pane = if (activeCard == DIFF_CARD) diffTabs else columnsTabs
        return (0 until pane.tabCount).map { pane.getIconAt(it) }
    }

    /** 当前是否使用平台原生左右 diff（仅两条记录时）。 */
    internal fun usesNativeDiffForTest(): Boolean = activeCard == DIFF_CARD

    /** 原生 diff 两侧的文本；页面未装载过时返回 null。 */
    internal fun nativeDiffTextsForTest(tabTitle: String): Pair<String, String>? {
        val tab = diffTabForTest(tabTitle) ?: return null
        return tab.textsForTest()
    }

    /** 指定代码页的参数页列数（每条记录一列）。 */
    internal fun columnCountForTest(tabTitle: String): Int =
        compareTabForTest(tabTitle)?.columnCount() ?: when (tabTitle) {
            "Args" -> wholeArgsTab.columnCount()
            else -> 0
        }

    /** 指定代码页每列的差异区间，供测试验证高亮落点。 */
    internal fun diffRangesForTest(tabTitle: String): List<List<IntRange>> =
        compareTabForTest(tabTitle)?.diffRanges() ?: when (tabTitle) {
            "Args" -> wholeArgsTab.diffRanges()
            else -> emptyList()
        }

    /** 按标题定位并排页：固定页或 Label 参数页。 */
    private fun compareTabForTest(tabTitle: String): CompareTab? {
        val spec = argumentSpecs.firstOrNull { it.title == tabTitle } ?: return when (tabTitle) {
            "Result" -> resultTab
            "Script" -> scriptTab
            else -> null
        }
        return argumentTabs[spec.index]?.columns
    }

    /** 按标题定位原生 diff 页：固定页或 Label 参数页。 */
    private fun diffTabForTest(tabTitle: String): DiffTab? {
        val spec = argumentSpecs.firstOrNull { it.title == tabTitle } ?: return when (tabTitle) {
            "Args" -> wholeArgsDiff
            "Result" -> resultDiff
            "Script" -> scriptDiff
            else -> null
        }
        return argumentTabs[spec.index]?.diff
    }

    /** Args 列的语言：JSON 模式固定 JSON，其余按内容识别（Label 模式可能是混合片段）。 */
    private fun argumentsLanguage(record: DebugCallRecord): DebugTextFormat =
        when (record.argumentMode) {
            DebugCallArgumentMode.JSON -> DebugTextFormat.JSON
            else -> DebugTextFormatDetector.detect("", record.argumentsText)
        }

    private fun resultLanguage(record: DebugCallRecord): DebugTextFormat =
        DebugTextFormatDetector.detect(record.resultKind.orEmpty(), record.resultText)

    /**
     * 单个代码页：按记录横向并排。
     *
     * 记录集合变化时重建列；同一批记录重复展示时只刷新列头与文本，
     * 避免主题切换或服务刷新把滚动位置与折叠状态重置掉。
     */
    private inner class CompareTab(
        private val textOf: (DebugCallRecord) -> Pair<String, DebugTextFormat>
    ) {

        private val body = JPanel(GridLayout(1, 0))

        /** 记录 id → 列；顺序与展示顺序一致。 */
        private val columns = LinkedHashMap<Long, Column>()

        val component: JComponent = body

        fun show(records: List<DebugCallRecord>, ranges: List<List<IntRange>>) {
            val ids = records.map { it.id }
            if (ids != columns.keys.toList()) {
                body.removeAll()
                val retained = LinkedHashMap<Long, Column>()
                records.forEach { record ->
                    val column = columns[record.id] ?: Column()
                    retained[record.id] = column
                    body.add(column.component)
                }
                columns.clear()
                columns.putAll(retained)
                body.revalidate()
                body.repaint()
            }
            records.forEachIndexed { index, record ->
                columns[record.id]?.update(
                    record,
                    index,
                    textOf(record),
                    ranges.getOrElse(index) { emptyList() }
                )
            }
        }

        fun columnCount(): Int = columns.size

        fun diffRanges(): List<List<IntRange>> = columns.values.map { it.diffRanges() }
    }

    /**
     * 原生 diff 页签：一个代码页对应一个平台 diff 面板。
     *
     * 面板延迟到第一次展示两条记录时创建；同一面板重复设置新请求即可
     * 切换记录，主题与编辑器状态由平台自行管理。
     */
    private inner class DiffTab {

        private val host = JPanel(BorderLayout())

        private var panel: DiffRequestPanel? = null

        private var lastRequest: SimpleDiffRequest? = null

        val component: JComponent get() = host

        fun show(request: SimpleDiffRequest) {
            lastRequest = request
            val current = panel ?: createPanel()
            current.setRequest(request)
        }

        /** 最近一次请求两侧的文本，供测试验证原生 diff 的数据来源。 */
        fun textsForTest(): Pair<String, String>? {
            val contents = lastRequest?.contents ?: return null
            if (contents.size != 2) {
                return null
            }
            val first = contents[0] as? DocumentContent ?: return null
            val second = contents[1] as? DocumentContent ?: return null
            return first.document.text to second.document.text
        }

        private fun createPanel(): DiffRequestPanel {
            val created = DiffManager.getInstance()
                .createRequestPanel(project, parentDisposable, null)
            host.add(created.component, BorderLayout.CENTER)
            host.revalidate()
            host.repaint()
            panel = created
            return created
        }
    }

    /** 单条记录的对比列：列头 + 只读代码编辑器 + 差异高亮。 */
    private inner class Column {

        private val title = JBLabel().apply {
            border = JBUI.Borders.empty(4, 8, 4, 4)
        }

        private val editorHost = JPanel(BorderLayout())

        private var language: DebugTextFormat? = null

        /** 当前列是否使用虚拟 PSI 文档；超大正文退回普通文档。 */
        private var psiEnabled = true

        private var field: EditorTextField? = null

        /** 当前代码页的编辑器实例；由设置回调在创建/重建时捕获。 */
        private var editor: EditorEx? = null

        /** 已安装的差异高亮器，刷新时先移除再重装。 */
        private val highlighters = mutableListOf<RangeHighlighter>()

        /** 本次文本长度：与文档长度不一致说明文本还没写入，跳过高亮。 */
        private var textLength = -1

        private var ranges: List<IntRange> = emptyList()

        val component: JComponent = JPanel(BorderLayout()).apply {
            // 列之间用一条竖线分隔，列头与代码页共用同一条边界
            border = JBUI.Borders.customLine(JBColor.border(), 0, 0, 0, 1)
            add(title, BorderLayout.NORTH)
            add(editorHost, BorderLayout.CENTER)
        }

        fun diffRanges(): List<IntRange> = ranges

        fun update(
            current: DebugCallRecord,
            index: Int,
            content: Pair<String, DebugTextFormat>,
            diffRanges: List<IntRange>
        ) {
            title.text = DebugCallHistoryDetailRenderer.compareColumnTitleHtml(current, index)
            val (text, format) = content
            // 正文大小决定渲染载体；跨阈值时也要重建，避免大文本复用 PSI 文档
            val wantsPsi = text.length <= DebugRenderLimits.MAX_RENDERED_CHARS
            if (field == null || language != format || psiEnabled != wantsPsi) {
                // 重建后旧编辑器连同高亮器一起作废
                highlighters.clear()
                editor = null
                val created = DebugCallHistoryCodeEditor.create(
                    project,
                    format,
                    enablePsi = wantsPsi
                )
                // 编辑器由平台按需创建：创建时捕获实例并补装差异高亮
                created.addSettingsProvider { createdEditor ->
                    captureEditor(createdEditor as? EditorEx)
                    applyHighlights()
                }
                editorHost.removeAll()
                editorHost.add(created, BorderLayout.CENTER)
                editorHost.revalidate()
                editorHost.repaint()
                field = created
                language = format
                psiEnabled = wantsPsi
            }
            val currentField = field ?: return
            // 主题切换、服务通知等非用户活动路径刷新对比视图时不处于写安全上下文，
            // 写文本与安装差异高亮需要写安全调度；写安全时同步执行
            runInWriteSafeContext {
                val existing = currentField.getEditor(false)
                if (existing?.isDisposed == true) return@runInWriteSafeContext
                if (currentField.text != text) {
                    currentField.text = text
                }
                textLength = text.length
                ranges = diffRanges
                captureEditor(currentField.getEditor(false) as? EditorEx)
                applyHighlights()
            }
        }

        private fun captureEditor(candidate: EditorEx?) {
            if (candidate == null || editor === candidate) {
                return
            }
            highlighters.clear()
            editor = candidate
        }

        /** 用琥珀色底标出差异片段；编辑器尚未创建或文本未写入时跳过。 */
        private fun applyHighlights() {
            val currentEditor = editor ?: return
            val application = ApplicationManager.getApplication()
            if (!application.isDispatchThread) {
                application.invokeLater { applyHighlights() }
                return
            }
            val document = currentEditor.document
            if (document.textLength != textLength) {
                return
            }
            val markup = currentEditor.markupModel
            highlighters.forEach { highlighter ->
                runCatching { markup.removeHighlighter(highlighter) }
            }
            highlighters.clear()
            if (ranges.isEmpty()) {
                return
            }
            val attributes = DebugCallHistoryDetailRenderer.diffHighlightAttributes()
            ranges.forEach { range ->
                val start = range.first
                val end = range.last + 1
                if (start < 0 || start >= end || end > document.textLength) {
                    return@forEach
                }
                runCatching {
                    highlighters += markup.addRangeHighlighter(
                        start,
                        end,
                        HighlighterLayer.SELECTION - 1,
                        attributes,
                        HighlighterTargetArea.EXACT_RANGE
                    )
                }
            }
        }
    }

    private companion object {
        /** 并排展示的记录上限：再多列就窄到无法比较，超出部分在顶部说明。 */
        const val MAX_COMPARE_RECORDS = 4

        /** 对比卡片：并排代码页（三条及以上）。 */
        const val COLUMNS_CARD = "columns"

        /** 对比卡片：平台原生左右 diff（两条）。 */
        const val DIFF_CARD = "diff"

        /** 某条记录没有 Script 时该列的占位文本。 */
        const val NO_SCRIPT = "// This call has no result script."

        /** 某条记录没有该参数快照时（重载/参数数不同）的占位文本。 */
        const val NO_ARGUMENT = "<no argument snapshot>"
    }

    /** Label 模式参数页：参数下标、页签标题与传参方式（决定页签图标）。 */
    private data class ArgumentTabSpec(val index: Int, val title: String, val format: DebugTextFormat)

    /** 一个参数位对应的两套视图实例（并排页与原生 diff）。 */
    private class ArgumentPair(val columns: CompareTab, val diff: DiffTab)
}
