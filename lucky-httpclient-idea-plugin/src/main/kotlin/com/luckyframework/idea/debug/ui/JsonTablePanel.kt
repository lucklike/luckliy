package com.luckyframework.idea.debug.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.CheckBoxList
import com.intellij.ui.CheckBoxListListener
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.TableView
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.ListTableModel
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Path2D
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent
import javax.swing.event.ListSelectionListener
import javax.swing.table.DefaultTableCellRenderer

/**
 * JSON 结果的表格卡片。
 *
 * 表格与数据模型直接复用平台的 [TableView] + [ListTableModel]；
 * 左侧行号放在滚动面板的 row header 里，横向滚动时始终吸在最左边。
 * 表头与数据区都用主题面板色（[JBColor.PanelBackground]），不跟随编辑器配色：
 * 编辑器 scheme 可能独立于 UI 主题，用 scheme 背景会在亮色主题下留下深色块。
 */
internal class JsonTablePanel : JPanel(BorderLayout()) {

    /**
     * 表格字体：与 JSON 源码编辑器相同的编辑器正文字体。
     *
     * 表格只是 JSON 结果的另一种展示方式，切到表格时字体的外观与字号
     * 都不该跳变，因此不用 UI 标签字体，也不用可能被单独配置的控制台字体。
     */
    private val editorFont: Font = resolveEditorFont()

    /**
     * 实际渲染字体：编辑器字体 + 缺字回退。
     *
     * JTable 不会像编辑器文本层那样自动补 CJK 字形，这里用平台提供的
     * 组合字体保住编辑器字形（ASCII 部分不变），同时让中文也有可用字形。
     */
    private val baseFont: Font = runCatching { UIUtil.getFontWithFallback(editorFont) }
        .getOrDefault(editorFont)

    /** 中文回退字体：组合字体仍不含 CJK 时整表切换到等宽回退字体。 */
    private val cjkFont: Font = Font(Font.MONOSPACED, Font.PLAIN, baseFont.size)

    /** 基础字体本身能否显示中文（组合字体带回退时直接用）。 */
    private val baseFontSupportsCjk = baseFont.canDisplayUpTo(CJK_PROBE) < 0

    /** 表格底色：动态主题色，亮色/暗色主题切换后自动跟随。 */
    private val surface: Color = JBColor.PanelBackground

    /** 表头条带背景：与数据区同色。 */
    private val headerBackground: Color = surface

    /**
     * 整表字体：所有列共用同一种字体。
     *
     * 不能按单元格逐一切换：同一行里有的单元格是编辑器字体、有的（含中文）
     * 是回退字体，嵌套 JSON 字符串就会显得与整体不一致。
     * 只要数据里出现中文且基础字体不含 CJK，整表统一切到等宽回退字体。
     */
    private var tableFont: Font = baseFont

    private val table = TableView<List<String>>().apply {
        font = baseFont
        foreground = JBColor.foreground()
        rowHeight = maxOf(getFontMetrics(baseFont).height, getFontMetrics(cjkFont).height) + JBUI.scale(6)
        isOpaque = true
        background = surface
        autoResizeMode = JTable.AUTO_RESIZE_OFF
        // 同时开启行/列选择：数据区选单元格，行号列选整行，表头选整列
        setCellSelectionEnabled(true)
        setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION)
        // 结果表格只有列间竖线，不画行间横线
        setShowGrid(false)
        setShowVerticalLines(true)
        gridColor = JBColor.border()
        // 空数组/空列表时给出占位提示，而不是一片空白
        emptyText.text = "No rows"
        tableHeader.apply {
            font = baseFont
            foreground = JBColor.foreground()
            background = headerBackground
            preferredSize = Dimension(preferredSize.width, getFontMetrics(baseFont).height + JBUI.scale(14))
            reorderingAllowed = false
            // 表头与数据区之间的分隔线
            border = JBUI.Borders.customLineBottom(JBColor.border())
        }
    }

    /**
     * 行号表：作为滚动面板的 row header，横向滚动时固定在左侧。
     *
     * 使用独立的选择模型：行号只跟随「整行选中」高亮，
     * 单元格选择不会把它带亮；行高与主表保持一致，垂直滚动自动同步。
     */
    private val rowNumbers = TableView<Int>().apply {
        font = baseFont
        rowHeight = table.rowHeight
        isOpaque = true
        background = surface
        autoResizeMode = JTable.AUTO_RESIZE_OFF
        setShowGrid(false)
        // 行号表头留空，表头区域由左上角的 corner 面板补齐
        tableHeader = null
        isFocusable = false
    }

    /** 右上角空位：与表头同色的色块，延续表头底部的分隔线。 */
    private val corner = object : JPanel() {
        init {
            isOpaque = false
        }

        override fun paintComponent(g: Graphics) {
            g.color = headerBackground
            g.fillRect(0, 0, width, height)
            g.color = JBColor.border()
            g.drawLine(0, height - 1, width, height - 1)
        }
    }

    private val scrollPane = JBScrollPane(table).apply {
        setRowHeaderView(rowNumbers)
        rowHeader?.background = surface
        setCorner(JScrollPane.UPPER_LEFT_CORNER, corner)
        viewport.background = surface
    }

    /** 多列排序键：按加入顺序依次比较，空列表表示按结果原始顺序展示。 */
    private val sortKeys = mutableListOf<SortKey>()

    /** 每列的筛选条件：列索引 -> 允许展示的值；不在 map 中表示该列不过滤。 */
    private val columnFilters = mutableMapOf<Int, Set<String>>()

    /** 结果原始行顺序：每次筛选/排序都从它出发。 */
    private var originalItems: List<List<String>> = emptyList()

    /** 当前打开的筛选弹窗：再次点击漏斗时先关掉旧弹窗。 */
    private var filterPopup: JBPopup? = null

    init {
        isOpaque = true
        background = surface
        val renderer = RecordRenderer()
        table.setDefaultRenderer(Any::class.java, renderer)
        table.setDefaultRenderer(String::class.java, renderer)
        table.tableHeader.defaultRenderer = HeaderRenderer()
        val rowRenderer = RowNumberRenderer()
        rowNumbers.setDefaultRenderer(Any::class.java, rowRenderer)
        rowNumbers.setDefaultRenderer(String::class.java, rowRenderer)
        add(scrollPane, BorderLayout.CENTER)
        installSelectionTracking()
        installMouseHandling()
        installCopyShortcut()
    }

    /**
     * 用新的转换结果刷新表格：列结构、行数据、行号与列宽一起重建。
     *
     * 行号只用于展示，不进入 [JsonTableData] 的转换结果。
     */
    fun showData(data: JsonTableData) {
        tableFont = selectTableFont(data)
        applyTableFont()
        // 旧表头的筛选弹窗对应旧列/旧值，先关掉
        filterPopup?.cancel()
        filterPopup = null
        val columns = data.columns.mapIndexed { index, name -> valueColumn(name, index) }
        val model = ListTableModel<List<String>>(*columns.toTypedArray())
        model.items = data.rows
        table.setModelAndUpdateColumns(model)
        resizeColumns(data.rows)
        showRowNumbers(data.rows.size)
        // 新结果的列结构可能变化：记录原始行序并清空筛选/排序
        originalItems = data.rows.toList()
        sortKeys.clear()
        columnFilters.clear()
        // 新结果没有选中内容：清空选择来源，行号与表头回到普通状态
        clearSelection()
    }

    /** 数据列的表头（不含行号列）。 */
    internal fun headersForTest(): List<String> =
        (0 until table.columnCount).map { table.getColumnName(it) }

    /** 数据行（不含行号）。 */
    internal fun rowsForTest(): List<List<String>> = table.items

    /** 行号文本，用于验证左侧行号列。 */
    internal fun rowNumbersForTest(): List<String> = rowNumbers.items.map { it.toString() }

    /** 行号表本身；用于验证它作为 row header 固定在左侧。 */
    internal fun rowHeaderTableForTest(): TableView<Int> = rowNumbers

    /** 表格外层的滚动面板；行号通过它的 row header 吸边。 */
    internal fun scrollPaneForTest(): JBScrollPane = scrollPane

    /** 主表组件本身；用于验证只读、字体与悬停提示。 */
    internal fun tableForTest(): TableView<List<String>> = table

    /** 模拟选中单元格。 */
    internal fun selectCellForTest(row: Int, column: Int) {
        selectionKind = SelectionKind.CELL
        table.changeSelection(row, column, false, false)
    }

    /** 模拟点击行号列：整行选中；再次点击已选中的唯一行则取消。 */
    internal fun selectRowForTest(row: Int) = selectRow(row)

    /** 模拟 Ctrl+点击行号：追加/取消某一行。 */
    internal fun toggleRowForTest(row: Int) = toggleRow(row)

    /** 模拟点击表头：整列选中；再次点击已选中的唯一列则取消。 */
    internal fun selectColumnForTest(column: Int) = selectColumn(column)

    /** 模拟 Ctrl+点击表头：追加/取消某一列。 */
    internal fun toggleColumnForTest(column: Int) = toggleColumn(column)

    /** 模拟点击空白区域：取消所有选择。 */
    internal fun clearSelectionForTest() = clearSelection()

    /** 模拟数据区右键：落在未选中单元格时先改为单格选择。 */
    internal fun cellPopupForTest(row: Int, column: Int): JPopupMenu {
        prepareCellSelection(row, column)
        return cellPopup()
    }

    /** 模拟在数据区右键：整行/整列选中时沿用当前类型，否则改为单元格。 */
    internal fun dataPopupForTest(row: Int, column: Int): JPopupMenu = popupAt(row, column)

    /** 模拟行号右键：落在未选中的行时先选中它。 */
    internal fun rowPopupForTest(row: Int): JPopupMenu {
        if (selectionKind != SelectionKind.ROW || !table.isRowSelected(row)) {
            selectRow(row)
        }
        return rowPopup()
    }

    /** 模拟表头右键：落在未选中的列时先选中它。 */
    internal fun headerPopupForTest(column: Int): JPopupMenu {
        if (selectionKind != SelectionKind.COLUMN ||
            !table.columnModel.selectionModel.isSelectedIndex(column)
        ) {
            selectColumn(column)
        }
        return columnPopup()
    }

    /** 最近一次复制的内容：无头测试读不到系统剪贴板，用它断言复制结果。 */
    internal fun lastCopiedTextForTest(): String? = lastCopiedText

    /** 模拟点击表头排序图标：点击上三角 ascending=true，下三角 false。 */
    internal fun sortByForTest(column: Int, ascending: Boolean) = sortBy(column, ascending)

    /** 当前排序键：按优先级排列的「列 + 是否升序」。 */
    internal fun sortKeysForTest(): List<Pair<Int, Boolean>> =
        sortKeys.map { it.column to it.ascending }

    /** 模拟勾选某列的筛选值；null 表示取消该列筛选。 */
    internal fun applyColumnFilterForTest(column: Int, values: Set<String>?) {
        if (column !in 0 until table.columnCount) {
            return
        }
        if (values == null) {
            columnFilters.remove(column)
        } else {
            columnFilters[column] = values.toSet()
        }
        applyView()
    }

    /** 模拟 Ctrl/Cmd+C：按当前选择复制。 */
    internal fun copySelectionForTest() = copySelection()

    /** 数据列：按索引从行文本里取值；结果表格不可编辑。 */
    private fun valueColumn(name: String, index: Int): ColumnInfo<List<String>, String> =
        object : ColumnInfo<List<String>, String>(name) {
            override fun valueOf(item: List<String>): String = item.getOrElse(index) { "" }

            override fun isCellEditable(item: List<String>): Boolean = false
        }

    /** 行号表重建：每次结果变化时同步行数与行号列宽。 */
    private fun showRowNumbers(rowCount: Int) {
        val column = object : ColumnInfo<Int, String>("") {
            override fun valueOf(item: Int): String = item.toString()

            override fun isCellEditable(item: Int): Boolean = false
        }
        val model = ListTableModel<Int>(column)
        model.items = (1..rowCount).toList()
        rowNumbers.setModelAndUpdateColumns(model)
        updateRowHeaderWidth(rowCount)
    }

    /** 行号列宽度按最大行号的位数估算，保持与数据行右对齐贴合。 */
    private fun updateRowHeaderWidth(rowCount: Int) {
        if (rowNumbers.columnCount == 0) {
            return
        }
        val digits = rowCount.toString().length.coerceAtLeast(1)
        val width = (rowNumbers.getFontMetrics(rowNumbers.font).charWidth('0') * digits + JBUI.scale(24))
            .coerceIn(JBUI.scale(40), JBUI.scale(80))
        rowNumbers.columnModel.getColumn(0).apply {
            preferredWidth = width
            minWidth = width
            maxWidth = width
        }
    }

    /** 单元格字体统一：整表使用同一种字体，中文单元格不再单独切换字体。 */
    private fun selectTableFont(data: JsonTableData): Font {
        if (baseFontSupportsCjk) {
            return baseFont
        }
        val hasCjk = data.columns.any(::containsCjk) ||
            data.rows.any { row -> row.any(::containsCjk) }
        return if (hasCjk) cjkFont else baseFont
    }

    private fun containsCjk(text: String): Boolean = text.any { isCjk(it) }

    /** 整表字体变更后同步行高、表头高度与详情栏，避免各区域错位。 */
    private fun applyTableFont() {
        table.font = tableFont
        table.rowHeight =
            maxOf(table.getFontMetrics(tableFont).height, table.getFontMetrics(cjkFont).height) + JBUI.scale(6)
        rowNumbers.font = tableFont
        rowNumbers.rowHeight = table.rowHeight
        table.tableHeader.font = tableFont
        table.tableHeader.preferredSize = Dimension(
            table.tableHeader.preferredSize.width,
            table.getFontMetrics(tableFont).height + JBUI.scale(14)
        )
    }

    /**
     * 列宽按表头与内容估算：表头右侧要留出排序/筛选图标区，
     * 排版只采样前 [COLUMN_SAMPLE_ROWS] 行，避免大列表在 EDT 上逐单元格计算字体宽度；
     * 超长内容横向滚动查看。
     */
    private fun resizeColumns(rows: List<List<String>>) {
        for (index in 0 until table.columnCount) {
            val headerText = table.columnModel.getColumn(index).headerValue?.toString().orEmpty()
            var width = table.getFontMetrics(tableFont).stringWidth(headerText)
            for (row in rows.take(COLUMN_SAMPLE_ROWS)) {
                val text = row.getOrElse(index) { "" }
                width = maxOf(width, table.getFontMetrics(tableFont).stringWidth(text))
            }
            table.columnModel.getColumn(index).apply {
                preferredWidth = (width + HEADER_BORDER_WIDTH).coerceIn(JBUI.scale(60), JBUI.scale(480))
                // 不把列拖窄到图标区以下，否则表头只剩图标
                minWidth = JBUI.scale(60)
            }
        }
        table.revalidate()
        table.repaint()
    }

    // ===== 选择与右键菜单 =====

    /**
     * 当前高亮的来源：单元格选择会同时设置行/列选择模型，
     * 但行号只应在整行选中时高亮，表头只应在整列选中时高亮。
     */
    private var selectionKind = SelectionKind.NONE

    /** Shift 多选的行/列锚点：最后一次非 Shift 点击的位置。 */
    private var rowAnchor = -1
    private var columnAnchor = -1

    /** 选中变化时刷新表头/行号高亮（列选择模型不在 JTable 默认重绘范围内）。 */
    private fun installSelectionTracking() {
        val listener = ListSelectionListener {
            // 键盘选择等未经过鼠标的路径：只要有选中内容就按单元格处理
            if (selectionKind == SelectionKind.NONE && table.selectedRowCount > 0) {
                selectionKind = SelectionKind.CELL
            }
            if (selectionKind == SelectionKind.ROW) {
                syncRowNumbers()
            }
            table.tableHeader.repaint()
            rowNumbers.repaint()
        }
        table.selectionModel.addListSelectionListener(listener)
        table.columnModel.selectionModel.addListSelectionListener(listener)
    }

    /** 切换高亮来源；行号/表头只在对应的选择来源下才显示选中效果。 */
    private fun setSelectionKind(kind: SelectionKind) {
        if (selectionKind == kind) {
            return
        }
        selectionKind = kind
        table.tableHeader.repaint()
        rowNumbers.repaint()
    }

    /**
     * 鼠标交互：
     * - 数据区：单元格选择，Ctrl/Shift 多选，右键只复制单元格；
     * - 行号列：左键整行选择，Ctrl/Shift 多选，右键只复制整行；
     * - 表头：左键整列选择，Ctrl/Shift 多选，右键只复制整列。
     * 点击已选中的唯一行/列再次取消，点击空白区域清空选择。
     */
    private fun installMouseHandling() {
        table.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                handleTableMouse(e)
                // 左键落在数据区：只高亮单元格，行号与表头保持普通状态
                if (!e.isPopupTrigger && e.button == MouseEvent.BUTTON1 &&
                    table.rowAtPoint(e.point) >= 0 && table.columnAtPoint(e.point) >= 0
                ) {
                    setSelectionKind(SelectionKind.CELL)
                }
            }

            override fun mouseReleased(e: MouseEvent) = handleTableMouse(e)
        })
        rowNumbers.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = handleRowHeaderMouse(e)

            // 左键单击只在按下时处理一次，释放只补右键菜单
            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) {
                    handleRowHeaderMouse(e)
                }
            }
        })
        table.tableHeader.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = handleHeaderMouse(e)

            // 左键单击只在按下时处理一次，释放只补右键菜单；
            // 两处都处理会让一次单击触发两次排序切换（排序刚建立就被取消）
            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) {
                    handleHeaderMouse(e)
                }
            }
        })
    }

    private fun handleTableMouse(e: MouseEvent) {
        val row = table.rowAtPoint(e.point)
        val column = table.columnAtPoint(e.point)
        if (!e.isPopupTrigger) {
            // 点击数据区空白处：取消当前选择
            if (e.button == MouseEvent.BUTTON1 && (row < 0 || column < 0)) {
                clearSelection()
            }
            return
        }
        if (row < 0 || column < 0) {
            return
        }
        popupAt(row, column).show(table, e.x, e.y)
    }

    /**
     * 数据区右键菜单：整行/整列选中时只提供对应类型的复制，
     * 其余情况落到单元格（未选中时先改成单格选择）。
     */
    private fun popupAt(row: Int, column: Int): JPopupMenu = when {
        selectionKind == SelectionKind.ROW && table.isRowSelected(row) -> rowPopup()
        selectionKind == SelectionKind.COLUMN &&
            table.columnModel.selectionModel.isSelectedIndex(column) -> columnPopup()

        else -> {
            prepareCellSelection(row, column)
            cellPopup()
        }
    }

    /** 右键未选中的单元格：改成单格选择，菜单只提供单元格复制。 */
    private fun prepareCellSelection(row: Int, column: Int) {
        if (row !in 0 until table.rowCount || column !in 0 until table.columnCount) {
            return
        }
        if (!table.isCellSelected(row, column)) {
            table.changeSelection(row, column, false, false)
            setSelectionKind(SelectionKind.CELL)
        }
    }

    private fun handleRowHeaderMouse(e: MouseEvent) {
        val row = rowNumbers.rowAtPoint(e.point)
        if (row < 0) {
            if (e.button == MouseEvent.BUTTON1 && !e.isPopupTrigger) {
                clearSelection()
            }
            return
        }
        if (e.isPopupTrigger) {
            if (selectionKind != SelectionKind.ROW || !table.isRowSelected(row)) {
                selectRow(row)
            }
            rowPopup().show(rowNumbers, e.x, e.y)
            return
        }
        if (e.button != MouseEvent.BUTTON1) {
            return
        }
        when {
            e.isControlDown || e.isMetaDown -> toggleRow(row)
            e.isShiftDown && rowAnchor in 0 until table.rowCount -> selectRowRange(rowAnchor, row)
            else -> selectRow(row)
        }
    }

    private fun handleHeaderMouse(e: MouseEvent) {
        val column = table.tableHeader.columnAtPoint(e.point)
        if (column < 0) {
            return
        }
        if (e.isPopupTrigger) {
            if (selectionKind != SelectionKind.COLUMN ||
                !table.columnModel.selectionModel.isSelectedIndex(column)
            ) {
                selectColumn(column)
            }
            columnPopup().show(table.tableHeader, e.x, e.y)
            return
        }
        if (e.button != MouseEvent.BUTTON1) {
            return
        }
        // 表头右端图标区：排序三角与筛选漏斗，点击不改变列的选中状态
        when (headerHitAt(e.point, column)) {
            HeaderHit.SORT_ASC -> {
                sortBy(column, true)
                return
            }

            HeaderHit.SORT_DESC -> {
                sortBy(column, false)
                return
            }

            HeaderHit.FILTER -> {
                showFilterPopup(column)
                return
            }

            HeaderHit.NONE -> Unit
        }
        when {
            e.isControlDown || e.isMetaDown -> toggleColumn(column)
            e.isShiftDown && columnAnchor in 0 until table.columnCount -> selectColumnRange(columnAnchor, column)
            else -> selectColumn(column)
        }
    }

    /** 表头右端图标的命中判断：排序三角按上下半区分升/降序，漏斗在三角左侧。 */
    private fun headerHitAt(point: Point, column: Int): HeaderHit {
        var right = 0
        for (index in 0..column) {
            right += table.columnModel.getColumn(index).width
        }
        // 列宽被拖到图标区以下时不响应图标点击
        if (table.columnModel.getColumn(column).width < HEADER_ICON_AREA_WIDTH + JBUI.scale(8)) {
            return HeaderHit.NONE
        }
        if (point.x >= right - SORT_ICON_HIT_WIDTH) {
            return if (point.y < table.tableHeader.height / 2) HeaderHit.SORT_ASC else HeaderHit.SORT_DESC
        }
        if (point.x >= right - HEADER_ICON_AREA_WIDTH) {
            return HeaderHit.FILTER
        }
        return HeaderHit.NONE
    }

    /**
     * 点击排序图标：点上三角按升序、点下三角按降序。
     *
     * 多列依次排序：新列追加为次级键；已排序列换方向则更新，
     * 以相同方向再次点击则移除该列；全部移除后恢复原始行序。
     */
    private fun sortBy(column: Int, ascending: Boolean) {
        if (column !in 0 until table.columnCount) {
            return
        }
        val index = sortKeys.indexOfFirst { it.column == column }
        when {
            index < 0 -> sortKeys.add(SortKey(column, ascending))
            sortKeys[index].ascending == ascending -> sortKeys.removeAt(index)
            else -> sortKeys[index] = SortKey(column, ascending)
        }
        applyView()
    }

    /** 按当前筛选与排序重建视图：先过滤原始行，再按排序键排序。 */
    private fun applyView() {
        var items: List<List<String>> = originalItems.ifEmpty { table.listTableModel.items }
        if (columnFilters.isNotEmpty()) {
            items = items.filter { row ->
                columnFilters.all { (column, allowed) ->
                    row.getOrElse(column) { "" } in allowed
                }
            }
        }
        if (sortKeys.isNotEmpty()) {
            val comparator = Comparator<List<String>> { left, right ->
                for (key in sortKeys) {
                    val result = compareCellValues(
                        left.getOrElse(key.column) { "" },
                        right.getOrElse(key.column) { "" }
                    )
                    if (result != 0) {
                        return@Comparator if (key.ascending) result else -result
                    }
                }
                0
            }
            items = items.sortedWith(comparator)
        }
        table.listTableModel.items = items.toMutableList()
        // 行数与顺序都可能变化：行号重建，旧的选中位置不再对应原数据
        showRowNumbers(items.size)
        clearSelection()
    }

    /** 比较单元格：两边都是数字时按数值，否则按忽略大小写的文本；空值排最后。 */
    private fun compareCellValues(left: String, right: String): Int {
        val leftNumber = left.toBigDecimalOrNull()
        val rightNumber = right.toBigDecimalOrNull()
        if (leftNumber != null && rightNumber != null) {
            return leftNumber.compareTo(rightNumber)
        }
        if (left.isEmpty() != right.isEmpty()) {
            return if (left.isEmpty()) 1 else -1
        }
        return left.compareTo(right, ignoreCase = true)
    }

    /** 某列的取值分布：按首次出现顺序去重并计数。 */
    private fun columnValueCounts(column: Int): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (row in originalItems) {
            val value = row.getOrElse(column) { "" }
            counts[value] = (counts[value] ?: 0) + 1
        }
        return counts
    }

    /**
     * 弹出某列的本地筛选：平台 [SearchTextField] + [CheckBoxList]。
     * 勾选变化立即过滤表格；搜索框只缩小候选值，不改变勾选状态。
     */
    private fun showFilterPopup(column: Int) {
        val counts = columnValueCounts(column)
        if (counts.isEmpty()) {
            return
        }
        val allValues = counts.keys.toList()
        val checked = columnFilters[column]?.toMutableSet() ?: allValues.toMutableSet()
        val search = SearchTextField()
        val valueList = CheckBoxList<String>()
        // 列上没有任何筛选时全部值勾选，All 也应显示为选中
        val selectAllBox = JBCheckBox("All").apply { isSelected = checked.containsAll(allValues) }

        fun refreshValues() {
            val keyword = search.text.trim()
            val visible = if (keyword.isEmpty()) {
                allValues
            } else {
                allValues.filter { it.contains(keyword, ignoreCase = true) }
            }
            valueList.setItems(visible) { value -> "$value    ${counts[value]}" }
            for (value in visible) {
                valueList.setItemSelected(value, value in checked)
            }
        }

        fun setAllChecked(selected: Boolean) {
            checked.clear()
            if (selected) {
                checked.addAll(allValues)
                columnFilters.remove(column)
            } else {
                columnFilters[column] = emptySet()
            }
            refreshValues()
            applyView()
        }

        valueList.setCheckBoxListListener(object : CheckBoxListListener {
            override fun checkBoxSelectionChanged(itemIndex: Int, selected: Boolean) {
                val value = valueList.getItemAt(itemIndex) ?: return
                if (selected) {
                    checked.add(value)
                } else {
                    checked.remove(value)
                }
                if (checked.containsAll(allValues)) {
                    columnFilters.remove(column)
                } else {
                    columnFilters[column] = checked.toSet()
                }
                selectAllBox.isSelected = checked.containsAll(allValues)
                applyView()
            }
        })
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                refreshValues()
            }
        })
        refreshValues()

        val title = JLabel("Filter for '${table.getColumnName(column)}'").apply {
            font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
        }
        val listHeader = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 4, JBUI.scale(4), JBUI.scale(6))
            selectAllBox.isOpaque = false
            selectAllBox.addActionListener { setAllChecked(selectAllBox.isSelected) }
            add(selectAllBox, BorderLayout.WEST)
            add(JLabel("Count").apply {
                foreground = UIUtil.getLabelDisabledForeground()
            }, BorderLayout.EAST)
        }
        val top = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
            isOpaque = false
            add(title, BorderLayout.NORTH)
            add(JPanel(BorderLayout(0, JBUI.scale(4))).apply {
                isOpaque = false
                add(search, BorderLayout.NORTH)
                add(listHeader, BorderLayout.SOUTH)
            }, BorderLayout.CENTER)
        }
        val scroll = JBScrollPane(valueList).apply {
            border = JBUI.Borders.customLine(JBColor.border())
            preferredSize = Dimension(JBUI.scale(280), JBUI.scale(240))
        }
        val hint = JLabel("Select a checkbox to filter rows").apply {
            foreground = UIUtil.getLabelDisabledForeground()
        }
        val content = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            border = JBUI.Borders.empty(10)
            add(top, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            add(hint, BorderLayout.SOUTH)
        }
        filterPopup?.cancel()
        filterPopup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(content, search.textEditor)
            .setRequestFocus(true)
            .setFocusable(true)
            .setResizable(false)
            .setMovable(false)
            .setCancelOnClickOutside(true)
            .createPopup()
        filterPopup?.showUnderneathOf(table.tableHeader)
    }

    /** 选中整行：行选择 + 全部列，单元格区域整体高亮；再次点击已选中的唯一行则取消。 */
    private fun selectRow(row: Int) {
        if (row !in 0 until table.rowCount) {
            return
        }
        if (selectionKind == SelectionKind.ROW && table.selectedRowCount == 1 && table.isRowSelected(row)) {
            clearSelection()
            return
        }
        table.setRowSelectionInterval(row, row)
        applyRowColumns()
        rowAnchor = row
        // 行号列不可获得焦点；把焦点交还主表，Ctrl+C 才能复制整行
        table.requestFocusInWindow()
        setSelectionKind(SelectionKind.ROW)
    }

    /** Ctrl+点击行号：追加或取消一行，多行可分别复制。 */
    private fun toggleRow(row: Int) {
        if (row !in 0 until table.rowCount) {
            return
        }
        if (table.isRowSelected(row)) {
            table.removeRowSelectionInterval(row, row)
        } else {
            table.addRowSelectionInterval(row, row)
        }
        if (table.selectedRowCount == 0) {
            clearSelection()
            return
        }
        applyRowColumns()
        rowAnchor = row
        table.requestFocusInWindow()
        setSelectionKind(SelectionKind.ROW)
    }

    /** Shift+点击行号：选中从锚点到当前行的连续区间。 */
    private fun selectRowRange(from: Int, to: Int) {
        val start = minOf(from, to).coerceIn(0, table.rowCount - 1)
        val end = maxOf(from, to).coerceIn(0, table.rowCount - 1)
        table.setRowSelectionInterval(start, end)
        applyRowColumns()
        table.requestFocusInWindow()
        setSelectionKind(SelectionKind.ROW)
    }

    /** 整行选择时把列选择拉到全部列，并同步行号高亮。 */
    private fun applyRowColumns() {
        if (table.columnCount > 0) {
            table.setColumnSelectionInterval(0, table.columnCount - 1)
        }
        syncRowNumbers()
    }

    /** 行号表使用独立选择模型，这里把主表选中的行同步过去。 */
    private fun syncRowNumbers() {
        rowNumbers.clearSelection()
        for (row in table.selectedRows) {
            rowNumbers.selectionModel.addSelectionInterval(row, row)
        }
    }

    /** 选中整列：表头高亮；再次点击已选中的唯一列则取消。 */
    private fun selectColumn(column: Int) {
        if (column !in 0 until table.columnCount) {
            return
        }
        val model = table.columnModel.selectionModel
        if (selectionKind == SelectionKind.COLUMN && table.selectedColumnCount == 1 && model.isSelectedIndex(column)) {
            clearSelection()
            return
        }
        table.clearSelection()
        syncRowNumbers()
        model.setSelectionInterval(column, column)
        columnAnchor = column
        table.requestFocusInWindow()
        setSelectionKind(SelectionKind.COLUMN)
    }

    /** Ctrl+点击表头：追加或取消一列。 */
    private fun toggleColumn(column: Int) {
        if (column !in 0 until table.columnCount) {
            return
        }
        val model = table.columnModel.selectionModel
        if (model.isSelectedIndex(column)) {
            model.removeSelectionInterval(column, column)
        } else {
            model.addSelectionInterval(column, column)
        }
        if (table.selectedColumnCount == 0) {
            clearSelection()
            return
        }
        columnAnchor = column
        table.requestFocusInWindow()
        setSelectionKind(SelectionKind.COLUMN)
    }

    /** Shift+点击表头：选中从锚点到当前列的连续区间。 */
    private fun selectColumnRange(from: Int, to: Int) {
        table.clearSelection()
        syncRowNumbers()
        val start = minOf(from, to).coerceIn(0, table.columnCount - 1)
        val end = maxOf(from, to).coerceIn(0, table.columnCount - 1)
        table.columnModel.selectionModel.setSelectionInterval(start, end)
        table.requestFocusInWindow()
        setSelectionKind(SelectionKind.COLUMN)
    }

    /** 清空所有选择，行号/表头回到普通状态。 */
    private fun clearSelection() {
        table.clearSelection()
        rowNumbers.clearSelection()
        rowAnchor = -1
        columnAnchor = -1
        selectionKind = SelectionKind.NONE
        table.tableHeader.repaint()
        rowNumbers.repaint()
    }

    private fun cellValue(row: Int, column: Int): String =
        table.getValueAt(row, column)?.toString().orEmpty()

    /** 整行复制文本：按制表符拼接各列，可直接粘贴进电子表格。 */
    private fun rowText(row: Int): String =
        (0 until table.columnCount).joinToString("\t") { cellValue(row, it) }

    /** 多列复制文本：每行按列顺序拼接，与表格里的块选区一致。 */
    private fun columnBlockText(columns: IntArray): String =
        (0 until table.rowCount).joinToString("\n") { row ->
            columns.joinToString("\t") { cellValue(row, it) }
        }

    /** 最近一次复制的文本：无头测试无法读系统剪贴板，用它断言复制内容。 */
    private var lastCopiedText: String? = null

    private fun copyToClipboard(text: String) {
        if (text.isEmpty()) {
            return
        }
        lastCopiedText = text
        // 某些运行环境没有系统剪贴板；复制失败不应影响表格交互
        runCatching { CopyPasteManager.getInstance().setContents(StringSelection(text)) }
    }

    /**
     * 复制当前选择：行选择复制所有选中行，列选择复制所有选中列，
     * 单元格/单元格块按制表符与换行拼接。Ctrl/Cmd+C 与右键菜单共用。
     */
    internal fun copySelection() {
        val rows = table.selectedRows
        val columns = table.selectedColumns
        when {
            selectionKind == SelectionKind.ROW && rows.isNotEmpty() ->
                copyToClipboard(rows.joinToString("\n") { rowText(it) })

            selectionKind == SelectionKind.COLUMN && columns.isNotEmpty() ->
                copyToClipboard(columnBlockText(columns))

            rows.isNotEmpty() && columns.isNotEmpty() -> copyToClipboard(
                rows.joinToString("\n") { row -> columns.joinToString("\t") { cellValue(row, it) } }
            )
        }
    }

    private fun installCopyShortcut() {
        table.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if ((e.isControlDown || e.isMetaDown) && e.keyCode == KeyEvent.VK_C) {
                    copySelection()
                    e.consume()
                }
            }
        })
    }

    private fun menuItem(text: String, action: () -> Unit): JMenuItem =
        JMenuItem(text).apply { addActionListener { action() } }

    /** 单元格菜单只复制单元格（多选时为整块）；行/列菜单同理，互不混用。 */
    private fun cellPopup(): JPopupMenu {
        val multiple = table.selectedRowCount > 1 || table.selectedColumnCount > 1
        return JPopupMenu().apply {
            add(menuItem(if (multiple) "Copy Cells" else "Copy Cell") { copySelection() })
        }
    }

    private fun rowPopup(): JPopupMenu {
        val multiple = table.selectedRowCount > 1
        return JPopupMenu().apply {
            add(menuItem(if (multiple) "Copy Rows" else "Copy Row") { copySelection() })
        }
    }

    private fun columnPopup(): JPopupMenu {
        val multiple = table.selectedColumnCount > 1
        return JPopupMenu().apply {
            add(menuItem(if (multiple) "Copy Columns" else "Copy Column") { copySelection() })
        }
    }

    /**
     * 内容单元格渲染：数据行用正常前景色，只有行号列用弱化的灰色。
     *
     * 超长内容设置悬停提示，完整文本无需切回 JSON 源码即可查看。
     */
    private inner class RecordRenderer : DefaultTableCellRenderer() {
        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
            border = CELL_BORDER
            horizontalAlignment = SwingConstants.LEFT
            if (!isSelected) {
                foreground = JBColor.foreground()
            }
            val text = value?.toString().orEmpty()
            font = tableFont
            toolTipText = text.takeIf { it.length > TOOLTIP_CHARS }
            return this
        }
    }

    /** 行号渲染：只有「整行选中」时高亮；单元格选择时保持普通灰色。 */
    private inner class RowNumberRenderer : DefaultTableCellRenderer() {
        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            // 行号表使用独立选择模型；这里再按选择来源抑制一次，避免单元格选择带亮行号
            val highlighted = isSelected && selectionKind == SelectionKind.ROW
            super.getTableCellRendererComponent(table, value, highlighted, hasFocus, row, column)
            font = tableFont
            border = ROW_NUMBER_BORDER
            horizontalAlignment = SwingConstants.RIGHT
            if (!highlighted) {
                foreground = UIUtil.getLabelDisabledForeground()
            }
            toolTipText = null
            return this
        }
    }

    /**
     * 表头渲染：整条表头是一块纯色条带（与 IDE 结果表格同色）。
     *
     * 右侧为排序图标：上下两个小三角，未排序时两个都是灰色；
     * 升序时上三角高亮，降序时下三角高亮。点击图标区域只排序，
     * 点击表头其余区域仍选中整列。
     */
    private inner class HeaderRenderer : DefaultTableCellRenderer() {
        private var sortState = SortState.NONE
        private var filterActive = false

        override fun getTableCellRendererComponent(
            table: JTable?,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            if (table != null) {
                super.getTableCellRendererComponent(table, value, false, false, row, column)
            } else {
                text = value?.toString().orEmpty()
            }
            val selected = table != null && selectionKind == SelectionKind.COLUMN &&
                table.columnModel.selectionModel.isSelectedIndex(column)
            font = tableFont
            if (table != null && selected) {
                foreground = table.selectionForeground
                background = table.selectionBackground
            } else {
                foreground = JBColor.foreground()
                background = headerBackground
            }
            sortState = when (sortKeys.firstOrNull { it.column == column }?.ascending) {
                null -> SortState.NONE
                true -> SortState.ASC
                false -> SortState.DESC
            }
            filterActive = columnFilters.containsKey(column)
            border = HEADER_BORDER
            horizontalAlignment = SwingConstants.LEFT
            toolTipText = null
            return this
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            // 列宽太窄时不画图标，避免图标叠到标题文字上
            if (width < HEADER_ICON_AREA_WIDTH + JBUI.scale(8)) {
                return
            }
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val active = foreground
                val inactive = UIUtil.getLabelDisabledForeground()
                val triangleWidth = JBUI.scale(10).toFloat()
                val triangleHeight = JBUI.scale(5).toFloat()
                val gap = JBUI.scale(2).toFloat()
                val right = (width - JBUI.scale(6)).toFloat()
                val left = right - triangleWidth
                val centerX = (left + right) / 2f
                val middleY = height / 2f

                // 上下三角由同一个形状函数生成：底边宽、高严格一致，只翻转方向
                fun triangle(vertexY: Float, baseY: Float): Path2D.Float =
                    Path2D.Float().apply {
                        moveTo(left, baseY)
                        lineTo(right, baseY)
                        lineTo(centerX, vertexY)
                        closePath()
                    }

                // 上三角：升序
                g2.color = if (sortState == SortState.ASC) active else inactive
                g2.fill(triangle(middleY - gap - triangleHeight, middleY - gap))
                // 下三角：降序，与上三角等大
                g2.color = if (sortState == SortState.DESC) active else inactive
                g2.fill(triangle(middleY + gap + triangleHeight, middleY + gap))

                // 漏斗：位于排序三角左侧，筛选生效时在右下角加一个小圆点
                val iconSize = JBUI.scale(16)
                val filterX = (left - JBUI.scale(4) - iconSize).toInt()
                val filterY = (height - iconSize) / 2
                AllIcons.General.Filter.paintIcon(this, g2, filterX, filterY)
                if (filterActive) {
                    g2.color = JBColor.foreground()
                    g2.fillOval(
                        filterX + JBUI.scale(11),
                        filterY + JBUI.scale(11),
                        JBUI.scale(4),
                        JBUI.scale(4)
                    )
                }
            } finally {
                g2.dispose()
            }
        }
    }

    /** 表头排序状态：未排序、升序、降序。 */
    private enum class SortState { NONE, ASC, DESC }

    /** 表头右端图标的点击命中区域。 */
    private enum class HeaderHit { SORT_ASC, SORT_DESC, FILTER, NONE }

    /** 单个排序键：列索引 + 方向。 */
    private data class SortKey(val column: Int, val ascending: Boolean)

    /** 选择来源：单元格、整行或整列；行号与表头的高亮只跟随对应来源。 */
    private enum class SelectionKind { NONE, CELL, ROW, COLUMN }

    private companion object {
        /** 估算列宽时采样的行数：列表很长时只看开头一部分。 */
        const val COLUMN_SAMPLE_ROWS = 100

        /** 超过该长度的单元格内容才提供完整文本的悬停提示。 */
        const val TOOLTIP_CHARS = 48

        /** 数据单元格的左右内边距。 */
        val CELL_BORDER = JBUI.Borders.empty(0, 8)

        /** 表头单元格：左内边距 + 右侧给排序/筛选图标留位，不画列间竖线。 */
        val HEADER_BORDER = JBUI.Borders.empty(0, 8, 0, 42)

        /** 列宽估算的左右留白：左侧文字内边距 + 右侧图标区。 */
        val HEADER_BORDER_WIDTH = JBUI.scale(50)

        /** 表头右端排序图标的点击命中宽度。 */
        val SORT_ICON_HIT_WIDTH = JBUI.scale(20)

        /** 表头右端图标区总宽度：筛选漏斗 + 排序三角。 */
        val HEADER_ICON_AREA_WIDTH = JBUI.scale(40)

        /** 行号单元格：左右内边距 + 右侧分隔线。 */
        val ROW_NUMBER_BORDER = JBUI.Borders.compound(
            JBUI.Borders.empty(0, 6),
            JBUI.Borders.customLineRight(JBColor.border())
        )

        /** 用于判断字体是否自带 CJK 字形的探测文本。 */
        const val CJK_PROBE = "中文"

        /**
         * 解析表格字体：取编辑器正文（JSON 源码视图）的字体；
         * 取不到时退回 UI 标签字体，保证始终有字可用。
         */
        fun resolveEditorFont(): Font = runCatching {
            EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
        }.getOrNull() ?: UIUtil.getLabelFont()

        /** 判断字符是否属于需要中文字体的范围（CJK、全角标点）。 */
        fun isCjk(ch: Char): Boolean =
            ch.code in 0x2E80..0x9FFF || ch.code in 0xF900..0xFAFF || ch.code in 0xFF00..0xFFEF
    }
}
