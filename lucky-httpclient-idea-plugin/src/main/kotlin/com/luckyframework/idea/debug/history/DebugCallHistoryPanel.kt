package com.luckyframework.idea.debug.history

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.render.RenderingUtil
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.ui.DividerGripSplitter
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.ToolTipManager
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.TableCellRenderer

/**
 * 方法调用记录页：列出最近的调试调用，选中行查看参数与结果。
 *
 * 数据来自项目级 [DebugCallHistoryService]：调用可能来自任意调试页，
 * 面板只读快照并在记录变化时刷新。双击一行等价于打开该方法对应的调试页，
 * 具体导航由 [onOpenRecord] 注入（避免面板直接依赖 PSI 与导航容器）。
 *
 * 列表支持多选：选中一条时下方展示单条详情，选中两条时切换为平台原生
 * 左右 diff，选中三到四条时切换为并排对比，方便比较同一接口多次调用的
 * 参数与结果。[showMethodHistory] 是调试标签右键菜单的入口，只保留指定
 * 方法的调用记录。
 */
class DebugCallHistoryPanel(
    private val project: Project,
    private val onOpenRecord: (DebugCallRecord) -> Unit
) : Disposable {

    private val service = DebugCallHistoryService.getInstance(project)

    /** 方法维度过滤：从调试标签右键「Show Call History」进入时设置。 */
    private var methodFilter: DebugCallMethodFilter? = null

    @Volatile
    private var disposed = false

    /** 当前过滤后的记录（不含分组行）；用于计数与查找最新记录。 */
    private val visibleRecords = ArrayList<DebugCallRecord>()

    /** 当前过滤并按模块分组后的行；表格行号与该列表一一对应。 */
    private val visibleRows = ArrayList<DebugCallHistoryRow>()

    /** 已手动折叠的分组 key（module:xxx / day:xxx:yyyy-MM-dd）；搜索期间强制展开。 */
    private val collapsedGroups = HashSet<String>()

    /** 是否跟随最新记录：用户手动选择一行后停止跟随，重新进入本页时恢复。 */
    private var followNewest = true

    /** 程序更新选择时抑制「用户选择」状态。 */
    private var updatingSelection = false

    /** 当前过滤词；渲染器据此高亮命中的单元格片段。 */
    private var activeQuery = ""

    /** 鼠标悬停的记录行；分组行与空白区域为 -1。 */
    private var hoveredRow = -1

    private val tableModel = object : AbstractTableModel() {
        override fun getRowCount(): Int = visibleRows.size

        override fun getColumnCount(): Int = DebugCallHistorySearch.COLUMNS.size

        override fun getColumnName(column: Int): String = DebugCallHistorySearch.COLUMNS[column]

        override fun getColumnClass(columnIndex: Int): Class<*> = String::class.java

        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = false

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any =
            when (val row = visibleRows.getOrNull(rowIndex)) {
                is DebugCallHistoryRow.Call ->
                    DebugCallHistorySearch.cellText(row.record, columnIndex)

                else -> ""
            }
    }

    /** 悬停行：分组行显示模块与记录数，记录行显示完整调用信息。 */
    private val table = object : JBTable(tableModel) {
        override fun getToolTipText(event: MouseEvent): String? {
            val row = rowAtPoint(event.point).takeIf { it >= 0 } ?: return null
            return when (val item = visibleRows.getOrNull(row)) {
                is DebugCallHistoryRow.Group -> buildString {
                    if (item.level == DebugCallHistoryRow.GroupLevel.MODULE) {
                        append("Module: ").append(item.moduleName)
                    } else {
                        append(item.day).append(" · ").append(item.moduleName)
                    }
                    append('\n')
                    append(item.count).append(if (item.count == 1) " call" else " calls")
                    append(" — click to ").append(if (item.expanded) "collapse" else "expand")
                    append("\nRight-click to delete")
                }

                is DebugCallHistoryRow.Call -> buildString {
                    append(item.record.displayName).append('\n')
                    append(DebugCallHistorySearch.formatTimestamp(item.record.timestampMillis))
                        .append(" · ")
                    append(item.record.status).append(" · ")
                    append(item.record.elapsedMs).append(" ms")
                    // tooltip 显示完整地址，列表列宽不足时也能确认请求目标
                    item.record.fullRequestUrl.takeIf { it.isNotBlank() }
                        ?.let { append('\n').append(it) }
                    item.record.tag?.takeIf { it.text.isNotBlank() }
                        ?.let { append("\nTag: ").append(it.text) }
                }

                null -> null
            }
        }
    }.apply {
        rowHeight = JBUI.scale(24)
        showHorizontalLines = false
        showVerticalLines = false
        intercellSpacing = Dimension(0, 0)
        fillsViewportHeight = true
        // 记录行统一使用表格底色，不用平台的隔行条纹
        isStriped = false
        // 多选用于对比：两条走原生左右 diff，三条及以上并排对比
        setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION)
        autoResizeMode = JTable.AUTO_RESIZE_ALL_COLUMNS
        tableHeader.reorderingAllowed = false
        // 平台悬停会一并覆盖分组标题底色；改由渲染器按记录行自行绘制
        putClientProperty(RenderingUtil.PAINT_HOVERED_BACKGROUND, false)
        ToolTipManager.sharedInstance().registerComponent(this)
        val hoverTracker = object : MouseAdapter() {
            override fun mouseMoved(event: MouseEvent) = updateHoveredRow(event)

            override fun mouseExited(event: MouseEvent) = setHoveredRow(-1)
        }
        addMouseMotionListener(hoverTracker)
        addMouseListener(hoverTracker)
        columnModel.getColumn(DebugCallHistorySearch.COLUMN_TIME).apply {
            // 列表只显示时分秒（日期已在天分组标题上），留出记录行的层级缩进
            preferredWidth = JBUI.scale(140)
            cellRenderer = DimRenderer()
        }
        columnModel.getColumn(DebugCallHistorySearch.COLUMN_METHOD).apply {
            preferredWidth = JBUI.scale(220)
            cellRenderer = MethodRenderer()
        }
        columnModel.getColumn(DebugCallHistorySearch.COLUMN_STATUS).apply {
            preferredWidth = JBUI.scale(96)
            cellRenderer = StatusRenderer()
        }
        columnModel.getColumn(DebugCallHistorySearch.COLUMN_DURATION).apply {
            preferredWidth = JBUI.scale(84)
            cellRenderer = DurationRenderer()
        }
        selectionModel.addListSelectionListener { event ->
            if (event.valueIsAdjusting || updatingSelection) {
                return@addListSelectionListener
            }
            followNewest = false
            updateDetail()
        }
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (SwingUtilities.isRightMouseButton(event)) {
                    showRowPopup(event)
                    return
                }
                if (!SwingUtilities.isLeftMouseButton(event) || event.clickCount != 1) {
                    return
                }
                val item = visibleRows.getOrNull(rowAtPoint(event.point))
                if (item is DebugCallHistoryRow.Group) {
                    // 单击分组标题切换展开/折叠；双击的第二下不再重复触发
                    toggleGroup(item.key)
                    return
                }
                followNewest = false
            }

            override fun mouseClicked(event: MouseEvent) {
                if (event.clickCount != 2 || !SwingUtilities.isLeftMouseButton(event)) {
                    return
                }
                val item = visibleRows.getOrNull(rowAtPoint(event.point))
                if (item is DebugCallHistoryRow.Call) {
                    onOpenRecord(item.record)
                }
            }
        })
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "lucky.history.delete")
        actionMap.put(
            "lucky.history.delete",
            object : AbstractAction() {
                override fun actionPerformed(event: java.awt.event.ActionEvent) = deleteSelectedRow()
            }
        )
    }

    private val tableScroll = JBScrollPane(table).apply {
        border = JBUI.Borders.empty()
    }

    /** 空列表占位：无记录与过滤无结果使用不同文案。 */
    private val emptyState = JBLabel("", SwingConstants.CENTER).apply {
        foreground = UIUtil.getLabelDisabledForeground()
    }

    private val listCards = JPanel(CardLayout()).apply {
        add(emptyState, EMPTY_CARD)
        add(tableScroll, TABLE_CARD)
    }

    private val countLabel = JBLabel("").apply {
        foreground = UIUtil.getLabelDisabledForeground()
    }

    private val clearButton = JButton(AllIcons.Actions.GC).apply {
        toolTipText = "Clear all call records"
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(22, 22)
        addActionListener { clearAllHistory() }
    }

    /** 方法过滤标签：从调试标签右键进入时显示当前方法的短名。 */
    private val methodFilterLabel = JBLabel().apply {
        icon = AllIcons.Nodes.Method
        foreground = UIUtil.getLabelForeground()
        border = JBUI.Borders.empty(2, 6, 2, 2)
    }

    /** 清除方法过滤：恢复为全部方法的调用记录。 */
    private val methodFilterClear = JButton(AllIcons.Actions.Close).apply {
        toolTipText = "Show calls of every method"
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(20, 20)
        addActionListener { clearMethodFilter() }
    }

    /** 方法过滤条：过滤生效时占据搜索框左侧，未过滤时整条隐藏。 */
    private val methodFilterBar = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(2), 0)).apply {
        isOpaque = false
        border = JBUI.Borders.compound(
            JBUI.Borders.empty(0, 2),
            JBUI.Borders.customLine(JBColor.border())
        )
        add(methodFilterLabel)
        add(methodFilterClear)
        isVisible = false
    }

    private val searchField = SearchTextField().apply {
        textEditor.emptyText.text = "Filter calls by time, method, status, duration, or arguments"
        toolTipText = "Filter recorded calls"
        addDocumentListener(object : DocumentListener {
            override fun insertUpdate(event: DocumentEvent) = onFilterChanged()

            override fun removeUpdate(event: DocumentEvent) = onFilterChanged()

            override fun changedUpdate(event: DocumentEvent) = Unit
        })
    }

    private val toolbar = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(4, 4, 2, 4)
        add(methodFilterBar, BorderLayout.WEST)
        add(searchField, BorderLayout.CENTER)
        add(
            JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(6), 0)).apply {
                isOpaque = false
                add(countLabel)
                add(clearButton)
            },
            BorderLayout.EAST
        )
    }

    /** 单条记录详情：顶部信息（含跳转按钮）+ Arguments/Result/Script 只读代码页。 */
    private val detailPanel = DebugCallHistoryDetailPanel(project, onOpenRecord)

    /** 多选对比：两条用平台原生 diff，三条及以上并排展示。 */
    private val comparePanel = DebugCallHistoryComparePanel(project, this)

    /** 详情卡片：单条记录用 [detailPanel]，多选切换为 [comparePanel]。 */
    private val detailCards = JPanel(CardLayout()).apply {
        add(detailPanel.component, DETAIL_CARD)
        add(comparePanel.component, COMPARE_CARD)
    }

    /** 当前展示的详情卡片；只在卡片真正切换时重新布局。 */
    private var currentDetailCard = DETAIL_CARD

    /** 上方记录列表、下方详情/对比，分隔条可拖动，交界处中央显示抓手。 */
    private val splitter = DividerGripSplitter(true, DEFAULT_LIST_PROPORTION).apply {
        firstComponent = listCards
        secondComponent = detailCards
        border = JBUI.Borders.empty()
    }

    /** 工具窗口内容组件。 */
    val component: JComponent = JPanel(BorderLayout()).apply {
        add(toolbar, BorderLayout.NORTH)
        add(splitter, BorderLayout.CENTER)
    }

    /** 记录变化的监听器实体，注销时使用同一引用。 */
    private val historyListener: () -> Unit = {
        if (!disposed) {
            if (SwingUtilities.isEventDispatchThread()) {
                refreshFromService()
            } else {
                ApplicationManager.getApplication().invokeLater {
                    if (!disposed) {
                        refreshFromService()
                    }
                }
            }
        }
    }

    init {
        service.addListener(historyListener)
        // 详情 HTML 的颜色在生成时固化：主题切换后按新主题重新渲染
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(LafManagerListener.TOPIC, LafManagerListener { updateDetail() })
        refreshFromService()
    }

    /** 切换到本页时恢复跟随最新记录，让用户直接看到最近一次调用。 */
    fun onShown() {
        followNewest = true
        val newest = visibleRecords.firstOrNull()
        if (newest != null) {
            selectRecord(newest)
        }
        // 最新记录所在分组被折叠时，退而选中当前可见的第一条记录
        if (selectedRecord() == null) {
            val firstCall = visibleRows.indexOfFirst { it is DebugCallHistoryRow.Call }
            if (firstCall >= 0) selectRow(firstCall) else clearSelection()
        }
        // 焦点交给列表，方向键可直接浏览记录；搜索框需要时再点击
        table.requestFocusInWindow()
    }

    /** 当前选中的记录（锚点行）；选中分组标题或没有选中时返回 null。 */
    fun selectedRecord(): DebugCallRecord? =
        (visibleRows.getOrNull(table.selectedRow) as? DebugCallHistoryRow.Call)?.record

    /**
     * 调试标签右键「Show Call History」入口：只看该方法的历史，并回到跟随最新记录。
     *
     * 方法过滤与搜索框的文本过滤叠加：进入时清空文本过滤，避免上一次搜索把
     * 本次目标隐藏；工具栏过滤条显示当前方法，可一键清除恢复全部记录。
     */
    fun showMethodHistory(target: DebugTarget) {
        if (disposed) {
            return
        }
        methodFilter = DebugCallMethodFilter.of(target)
        // 清空搜索词；文档监听自身会触发一次刷新，下面再显式刷新保证过滤条同步
        if (searchField.text.isNotEmpty()) {
            searchField.text = ""
        }
        followNewest = true
        refreshMethodFilterBar()
        refreshFromService()
    }

    /** 清除方法过滤：恢复展示全部方法的记录。 */
    private fun clearMethodFilter() {
        if (methodFilter == null) {
            return
        }
        methodFilter = null
        followNewest = true
        refreshMethodFilterBar()
        refreshFromService()
    }

    /** 同步方法过滤条的可见性与文案。 */
    private fun refreshMethodFilterBar() {
        val filter = methodFilter
        methodFilterBar.isVisible = filter != null
        if (filter != null) {
            methodFilterLabel.text = filter.label
            methodFilterLabel.toolTipText = filter.tooltip
        }
        toolbar.revalidate()
        toolbar.repaint()
    }

    /** 当前生效的方法过滤标签；未过滤时返回 null。 */
    internal fun methodFilterLabelForTest(): String? =
        if (methodFilterBar.isVisible) methodFilterLabel.text else null

    /** 模拟点击过滤条上的清除按钮。 */
    internal fun clearMethodFilterForTest() = methodFilterClear.doClick(0)

    /** 详情区当前是否处于多选对比模式。 */
    internal fun comparingForTest(): Boolean = currentDetailCard == COMPARE_CARD

    /** 对比视图中的记录 id，按列顺序排列。 */
    internal fun compareRecordIdsForTest(): List<Long> = comparePanel.recordIds()

    /** 对比视图的代码页标题（Args / Result / Script）。 */
    internal fun compareTabTitlesForTest(): List<String> = comparePanel.tabTitlesForTest()

    /** 对比视图各代码页每列的差异区间，供测试验证差异高亮的落点。 */
    internal fun compareDiffRangesForTest(tabTitle: String): List<List<IntRange>> =
        comparePanel.diffRangesForTest(tabTitle)

    /** 当前对比是否使用平台原生左右 diff（仅选中两条时）。 */
    internal fun compareUsesNativeDiffForTest(): Boolean = comparePanel.usesNativeDiffForTest()

    /** 原生 diff 两侧的文本，供测试验证对比数据来源。 */
    internal fun compareNativeDiffTextsForTest(tabTitle: String): Pair<String, String>? =
        comparePanel.nativeDiffTextsForTest(tabTitle)

    /** 模拟 Ctrl 点选多行，触发与真实点选一致的选中监听。 */
    internal fun selectRowsForTest(rows: List<Int>) {
        if (rows.isEmpty()) {
            return
        }
        table.setRowSelectionInterval(rows.first(), rows.first())
        rows.drop(1).forEach { table.addRowSelectionInterval(it, it) }
    }

    /** 设置过滤词；供测试与渲染预览验证过滤/高亮。 */
    internal fun setFilterTextForTest(text: String) {
        searchField.text = text
    }

    /** 当前列表行结构（模块分组、日期分组与记录），供测试验证分组与折叠。 */
    internal fun rowKindsForTest(): List<String> = visibleRows.map { row ->
        when (row) {
            is DebugCallHistoryRow.Group -> if (row.level == DebugCallHistoryRow.GroupLevel.MODULE) {
                "module:${row.moduleName}:${row.count}:${row.expanded}"
            } else {
                "day:${row.moduleName}:${row.day}:${row.count}:${row.expanded}"
            }

            is DebugCallHistoryRow.Call -> "call:${row.record.id}"
        }
    }

    /** 模拟点击分组标题（module:xxx / day:xxx:yyyy-MM-dd），切换展开/折叠。 */
    internal fun toggleGroupForTest(key: String) = toggleGroup(key)

    /** 模拟按 Delete 删除当前选中行；测试跳过分组确认弹窗。 */
    internal fun deleteSelectedRowForTest() = deleteSelectedRow(skipGroupConfirmation = true)

    /** 测试用表格实例；验证条纹、悬停与单选配置。 */
    internal fun tableForTest(): JBTable = table

    /** 模拟鼠标移动到指定行中心；供测试验证记录行的悬停高亮。 */
    internal fun hoverRowForTest(row: Int) {
        val rect = table.getCellRect(row, 0, true)
        updateHoveredRow(
            MouseEvent(
                table,
                MouseEvent.MOUSE_MOVED,
                0L,
                0,
                rect.x + 2,
                rect.y + rect.height / 2,
                0,
                false
            )
        )
    }

    /** 渲染指定记录的方法列单元格；测试据此验证标记胶囊、底色与选中态。 */
    internal fun methodCellForTest(recordId: Long, isSelected: Boolean = false): Component? {
        val row = visibleRows.indexOfFirst {
            it is DebugCallHistoryRow.Call && it.record.id == recordId
        }
        if (row < 0) {
            return null
        }
        val column = DebugCallHistorySearch.COLUMN_METHOD
        // 表格未显示时列宽还是默认值，先按首选宽度布局，模拟真实列表
        table.columnModel.getColumn(column).let { methodColumn ->
            if (methodColumn.width < methodColumn.preferredWidth) {
                methodColumn.width = methodColumn.preferredWidth
            }
        }
        return table.getCellRenderer(row, column).getTableCellRendererComponent(
            table,
            tableModel.getValueAt(row, column),
            isSelected,
            false,
            row,
            column
        )
    }

    /** 重建过滤结果、模块分组并同步表格、计数与详情。 */
    private fun refreshFromService() {
        if (disposed) {
            return
        }
        val previousId = selectedRecord()?.id
        val all = service.snapshot()
        // 方法过滤先收窄范围，再在范围内按搜索词过滤
        val scoped = methodFilter?.let { filter -> all.filter { filter.matches(it) } } ?: all
        val query = searchField.text.trim()
        // 渲染器读取同一过滤词高亮命中片段；先赋值再刷新模型
        activeQuery = query
        visibleRecords.clear()
        visibleRecords += if (query.isEmpty()) {
            scoped
        } else {
            scoped.filter { DebugCallHistorySearch.matches(it, query) }
        }
        // 行结构重建后旧的悬停行号可能指向别的记录，先清除
        hoveredRow = -1
        visibleRows.clear()
        visibleRows += DebugCallHistoryGrouping.rows(visibleRecords, query, collapsedGroups)
        // 重建模型可能让表格自行清除选择；该变化不是用户操作，
        // 必须抑制选中监听器对「跟随最新」标记的修改
        updatingSelection = true
        try {
            tableModel.fireTableDataChanged()
        } finally {
            updatingSelection = false
        }
        updateCount(scoped.size, all.size)
        updateEmptyState(all.isEmpty(), scoped.isEmpty())
        when {
            followNewest && visibleRecords.isNotEmpty() -> selectRecord(visibleRecords.first())
            previousId != null -> {
                val record = visibleRecords.firstOrNull { it.id == previousId }
                if (record != null) selectRecord(record) else clearSelection()
            }

            else -> clearSelection()
        }
    }

    /** 选中指定记录对应的行；记录因分组折叠不可见时清除选择。 */
    private fun selectRecord(record: DebugCallRecord) {
        val index = visibleRows.indexOfFirst {
            it is DebugCallHistoryRow.Call && it.record.id == record.id
        }
        if (index >= 0) selectRow(index) else clearSelection()
    }

    /** 鼠标移动时更新悬停行；只有记录行响应，分组标题保持分组底色。 */
    private fun updateHoveredRow(event: MouseEvent) {
        val row = table.rowAtPoint(event.point)
        setHoveredRow(if (visibleRows.getOrNull(row) is DebugCallHistoryRow.Call) row else -1)
    }

    /** 切换悬停行；整表重绘只覆盖可见区域，行数不影响开销。 */
    private fun setHoveredRow(row: Int) {
        if (hoveredRow == row) {
            return
        }
        hoveredRow = row
        table.repaint()
    }

    /** 记录行底色：选中优先，其次悬停行，否则使用表格默认背景。 */
    private fun rowBackground(table: JTable, isSelected: Boolean, row: Int): Color = when {
        isSelected -> table.selectionBackground
        row == hoveredRow -> JBUI.CurrentTheme.Table.Hover.background(true)
        else -> table.background
    }

    /** 展开/折叠分组；搜索期间分组强制展开，点击不改变折叠状态。 */
    private fun toggleGroup(key: String) {
        if (searchField.text.isNotBlank()) {
            return
        }
        if (!collapsedGroups.remove(key)) {
            collapsedGroups.add(key)
        }
        // 点击标题不是「选中某条调用」，阻止刷新后自动跳到最新记录
        followNewest = false
        refreshFromService()
    }

    /** 右键菜单：删除单条记录、选中多条记录、日期分组或模块分组。 */
    private fun showRowPopup(event: MouseEvent) {
        val row = table.rowAtPoint(event.point).takeIf { it >= 0 } ?: return
        val item = visibleRows.getOrNull(row) ?: return
        // 右键已选中的行时保留多选，便于对整组记录操作；否则改为只选当前行
        if (!table.isRowSelected(row)) {
            updatingSelection = true
            try {
                table.setRowSelectionInterval(row, row)
            } finally {
                updatingSelection = false
            }
        }
        updateDetail()
        followNewest = false
        val selectedCalls = selectedRecords()
        val menu = JPopupMenu()
        when (item) {
            is DebugCallHistoryRow.Call -> {
                // 已有标记时菜单变为编辑入口；标记的清除在对话框内完成
                val tagLabel = if (item.record.tag == null) "Add Tag..." else "Edit Tag..."
                menu.add(
                    JMenuItem(tagLabel, AllIcons.Nodes.Tag).apply {
                        addActionListener { editTag(item.record) }
                    }
                )
                menu.addSeparator()
                if (selectedCalls.size > 1) {
                    menu.add(
                        JMenuItem(
                            "Delete Selected Records (${selectedCalls.size})",
                            AllIcons.Actions.GC
                        ).apply {
                            addActionListener { deleteCalls(selectedCalls) }
                        }
                    )
                } else {
                    menu.add(
                        JMenuItem("Delete Record", AllIcons.Actions.GC).apply {
                            addActionListener { deleteCall(item.record) }
                        }
                    )
                }
            }

            is DebugCallHistoryRow.Group -> {
                val target = DebugCallHistoryGrouping.recordsIn(item, service.snapshot())
                val label = if (item.level == DebugCallHistoryRow.GroupLevel.MODULE) {
                    "Delete Module \"${item.moduleName}\""
                } else {
                    "Delete Day \"${item.day}\""
                }
                menu.add(
                    JMenuItem("$label (${target.size})", AllIcons.Actions.GC).apply {
                        addActionListener { deleteGroup(item) }
                    }
                )
            }
        }
        // 清空全部由工具栏按钮承担，行菜单只保留当前分组的删除入口
        menu.show(table, event.x, event.y)
    }

    /** 键盘 Delete：多选时删除选中的记录，否则按当前行类型删除。 */
    private fun deleteSelectedRow(skipGroupConfirmation: Boolean = false) {
        val selectedCalls = selectedRecords()
        if (selectedCalls.size > 1) {
            deleteCalls(selectedCalls, skipGroupConfirmation)
            return
        }
        when (val item = visibleRows.getOrNull(table.selectedRow)) {
            // 单条记录直接删除，不再弹确认
            is DebugCallHistoryRow.Call -> deleteCall(item.record)
            is DebugCallHistoryRow.Group -> deleteGroup(item, skipGroupConfirmation)
            null -> Unit
        }
    }

    /** 删除单条记录：调用历史可重新产生，直接删除不打断操作。 */
    private fun deleteCall(record: DebugCallRecord) {
        service.remove(setOf(record.id))
    }

    /** 删除一组选中的记录：多条删除不可撤销，先确认再执行。 */
    private fun deleteCalls(records: List<DebugCallRecord>, skipConfirmation: Boolean = false) {
        if (records.size <= 1) {
            records.firstOrNull()?.let(::deleteCall)
            return
        }
        if (!skipConfirmation &&
            !confirmDelete("Delete ${records.size} recorded call(s)?", "Delete Call History")
        ) {
            return
        }
        service.remove(records.map { it.id }.toSet())
    }

    /** 打开标记编辑对话框；确认后写回服务，列表与详情由服务通知刷新。 */
    private fun editTag(record: DebugCallRecord) {
        val dialog = DebugCallHistoryTagDialog(project, record.tag)
        if (!dialog.showAndGet()) {
            return
        }
        service.updateTag(record.id, if (dialog.removeRequested) null else dialog.resultTag)
    }

    /**
     * 删除模块/日期分组。
     *
     * 范围取全量记录（不受搜索过滤影响），菜单里的数量与实际删除一致。
     */
    private fun deleteGroup(
        group: DebugCallHistoryRow.Group,
        skipConfirmation: Boolean = false
    ) {
        val targets = DebugCallHistoryGrouping.recordsIn(group, service.snapshot())
        if (targets.isEmpty()) {
            return
        }
        val scope = if (group.level == DebugCallHistoryRow.GroupLevel.MODULE) {
            "module \"${group.moduleName}\""
        } else {
            "day ${group.day} of module \"${group.moduleName}\""
        }
        if (!skipConfirmation &&
            !confirmDelete("Delete ${targets.size} recorded call(s) in $scope?", "Delete Call History")
        ) {
            return
        }
        service.remove(targets.map { it.id }.toSet())
    }

    /** 工具栏清空按钮：先确认再清空全部记录。 */
    private fun clearAllHistory() {
        val count = service.snapshot().size
        if (count == 0) {
            return
        }
        if (confirmDelete("Delete all $count recorded call(s)?", "Clear Call History")) {
            service.clear()
        }
    }

    private fun confirmDelete(message: String, title: String): Boolean =
        Messages.showYesNoDialog(project, message, title, Messages.getQuestionIcon()) == Messages.YES

    /** 过滤条件变化后回到「跟随最新」：选中新结果的第一条并展示详情。 */
    private fun onFilterChanged() {
        followNewest = true
        refreshFromService()
    }

    private fun selectRow(index: Int) {
        updatingSelection = true
        try {
            table.setRowSelectionInterval(index, index)
            table.scrollRectToVisible(table.getCellRect(index, 0, true))
        } finally {
            updatingSelection = false
        }
        updateDetail()
    }

    private fun clearSelection() {
        updatingSelection = true
        try {
            table.clearSelection()
        } finally {
            updatingSelection = false
        }
        updateDetail()
    }

    /** 计数按当前方法范围展示；文本过滤生效时再带上「命中/范围内总数」。 */
    private fun updateCount(scopedTotal: Int, allTotal: Int) {
        val filtered = visibleRecords.size
        countLabel.text = when {
            filtered != scopedTotal -> "$filtered of $scopedTotal calls"
            scopedTotal == 1 -> "1 call"
            else -> "$scopedTotal calls"
        }
        clearButton.isEnabled = allTotal > 0
    }

    /** 空列表占位：全局无记录、方法范围内无记录与过滤无结果使用不同文案。 */
    private fun updateEmptyState(noRecords: Boolean, noScopedRecords: Boolean = false) {
        emptyState.text = when {
            noRecords ->
                "<html><div style='text-align:center;'>No calls recorded yet.<br>" +
                    "Run a method from the <b>Debug</b> tab to see it here.</div></html>"

            noScopedRecords ->
                "<html><div style='text-align:center;'>No calls recorded for this method yet.<br>" +
                    "Run it from the <b>Debug</b> tab to see it here.</div></html>"

            else ->
                "<html><div style='text-align:center;'>No calls match the current filter.</div></html>"
        }
        (listCards.layout as CardLayout).show(
            listCards,
            if (visibleRows.isEmpty()) EMPTY_CARD else TABLE_CARD
        )
        listCards.revalidate()
        listCards.repaint()
    }

    /** 选中一条展示单条详情，选中多条切换为对比；分组行不参与详情。 */
    private fun updateDetail() {
        val records = selectedRecords()
        if (records.size > 1) {
            comparePanel.show(records)
            showDetailCard(COMPARE_CARD)
        } else {
            detailPanel.show(records.firstOrNull())
            showDetailCard(DETAIL_CARD)
        }
    }

    /** 当前选中的记录，按列表顺序（最新在前）；分组标题行不计入。 */
    private fun selectedRecords(): List<DebugCallRecord> =
        // JTable.selectedRows 是 IntArray，转成 List 后才能用 mapNotNull 过滤分组行
        table.selectedRows.asList().mapNotNull { row ->
            (visibleRows.getOrNull(row) as? DebugCallHistoryRow.Call)?.record
        }

    /** 切换详情卡片；卡片未变化时不重新布局，避免每次选择都闪烁。 */
    private fun showDetailCard(card: String) {
        if (currentDetailCard == card) {
            return
        }
        currentDetailCard = card
        (detailCards.layout as CardLayout).show(detailCards, card)
        detailCards.revalidate()
        detailCards.repaint()
    }

    /**
     * 命中过滤词的单元格片段高亮。
     *
     * 高亮只包裹匹配文本，其余文本继承各列原本的前景色；无命中时返回纯文本，
     * 避免没必要的 HTML 解析。
     */
    private fun highlighted(value: Any?): String = DebugCallHistorySearch.highlight(
        value as? String ?: "",
        activeQuery,
        if (JBColor.isBright()) MATCH_BACKGROUND_LIGHT else MATCH_BACKGROUND_DARK,
        if (JBColor.isBright()) MATCH_FOREGROUND_LIGHT else MATCH_FOREGROUND_DARK
    )

    /**
     * 分组标题行渲染：第一列画展开/折叠箭头、模块名与记录数，其余列只保留
     * 分组底色。返回 true 表示已处理，调用方不再走普通记录的高亮逻辑。
     */
    private fun DefaultTableCellRenderer.renderGroupRow(
        table: JTable,
        row: Int,
        column: Int
    ): Boolean {
        val group = visibleRows.getOrNull(row) as? DebugCallHistoryRow.Group ?: return false
        val firstColumn = column == DebugCallHistorySearch.COLUMN_TIME
        val dayGroup = group.level == DebugCallHistoryRow.GroupLevel.DAY
        icon = null
        // 用文本箭头而不是图标：UI 字体自带字形，深浅主题下都清晰，
        // 也不会改变表格行高或与列宽计算冲突
        text = if (firstColumn) {
            buildString {
                append(if (group.expanded) "▾ " else "▸ ")
                append(if (dayGroup) group.day else group.moduleName)
                append(" (").append(group.count).append(')')
            }
        } else {
            ""
        }
        horizontalAlignment = SwingConstants.LEFT
        font = font.deriveFont(Font.BOLD)
        foreground = UIUtil.getLabelForeground()
        background = if (dayGroup) DAY_GROUP_BACKGROUND else GROUP_BACKGROUND
        // 模块标题贴左，日期标题缩进一级；记录行再缩进一级（见 DimRenderer）
        border = JBUI.Borders.empty(
            0,
            if (dayGroup) JBUI.scale(24) else JBUI.scale(8),
            0,
            JBUI.scale(8)
        )
        return true
    }

    /** 时间列：正常前景色；记录行再缩进一级，视觉上明确挂在日期分组下。 */
    private inner class DimRenderer : DefaultTableCellRenderer() {
        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
            if (renderGroupRow(table, row, column)) return this
            text = highlighted(value)
            foreground = if (isSelected) table.selectionForeground else UIUtil.getLabelForeground()
            background = rowBackground(table, isSelected, row)
            // 模块 8px → 日期 24px → 记录 40px，三级缩进形成清晰的树形层次
            border = JBUI.Borders.empty(0, JBUI.scale(40), 0, JBUI.scale(8))
            return this
        }
    }

    /**
     * 方法列：用户标记胶囊 + 方法名；分组行只填充分组底色。
     *
     * 胶囊需要圆角与固定高度，JLabel 的纯文本渲染无法表达，因此整列改用
     * 容器渲染器：胶囊与方法名是两个子组件，由 GridBagLayout 垂直居中。
     */
    private inner class MethodRenderer : JPanel(GridBagLayout()), TableCellRenderer {

        private val chip = DebugTagChip()

        private val nameLabel = JLabel().apply {
            verticalAlignment = SwingConstants.CENTER
        }

        private val chipConstraints = GridBagConstraints().apply {
            gridx = 0
            gridy = 0
            anchor = GridBagConstraints.WEST
            insets = JBUI.insets(0, 8, 0, 0)
        }

        private val nameConstraints = GridBagConstraints().apply {
            gridx = 1
            gridy = 0
            weightx = 1.0
            fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.WEST
            insets = JBUI.insets(0, 6, 0, 4)
        }

        init {
            isOpaque = true
            add(chip, chipConstraints)
            add(nameLabel, nameConstraints)
        }

        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            val item = visibleRows.getOrNull(row)
            if (item is DebugCallHistoryRow.Group) {
                chip.isVisible = false
                chip.preferredSize = ZERO_SIZE
                nameLabel.isVisible = false
                nameLabel.text = ""
                background = if (item.level == DebugCallHistoryRow.GroupLevel.DAY) {
                    DAY_GROUP_BACKGROUND
                } else {
                    GROUP_BACKGROUND
                }
                return this
            }
            nameLabel.isVisible = true
            font = table.font
            nameLabel.font = table.font
            nameLabel.text = highlighted(value)
            nameLabel.foreground =
                if (isSelected) table.selectionForeground else UIUtil.getLabelForeground()
            background = rowBackground(table, isSelected, row)

            val tag = (item as? DebugCallHistoryRow.Call)?.record?.tag
            if (tag == null) {
                // 隐藏的组件仍会被 GridBagLayout 计入宽度：置零保持纯文本布局
                chip.isVisible = false
                chip.preferredSize = ZERO_SIZE
                chipConstraints.insets = JBUI.insets(0)
                // 无胶囊时方法名与其它列一样从 8px 开始
                nameConstraints.insets = JBUI.insets(0, 8, 0, 4)
            } else {
                chip.isVisible = true
                chip.preferredSize = null
                chipConstraints.insets = JBUI.insets(0, 8, 0, 0)
                nameConstraints.insets = JBUI.insets(0, 6, 0, 4)
                // 给方法名留出最小宽度，过长的标记由胶囊内部省略
                val columnWidth = table.columnModel.getColumn(column).width
                val maxChipWidth = (columnWidth - JBUI.scale(8 + 6 + 64))
                    .coerceAtLeast(JBUI.scale(40))
                chip.update(tag, table.font, maxChipWidth)
            }
            return this
        }
    }

    /** 状态列：成功绿色、失败红色，与结果页的状态徽标同一套颜色。 */
    private inner class StatusRenderer : DefaultTableCellRenderer() {
        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
            if (renderGroupRow(table, row, column)) return this
            text = highlighted(value)
            foreground = if (isSelected) {
                table.selectionForeground
            } else if (value == "SUCCESS") {
                SUCCESS_COLOR
            } else {
                FAILURE_COLOR
            }
            font = font.deriveFont(Font.BOLD)
            background = rowBackground(table, isSelected, row)
            border = JBUI.Borders.empty(0, 8)
            return this
        }
    }

    /** 耗时列：右对齐，方便纵向比较。 */
    private inner class DurationRenderer : DefaultTableCellRenderer() {
        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
            if (renderGroupRow(table, row, column)) return this
            text = highlighted(value)
            horizontalAlignment = SwingConstants.RIGHT
            foreground = if (isSelected) table.selectionForeground else UIUtil.getLabelForeground()
            background = rowBackground(table, isSelected, row)
            border = JBUI.Borders.empty(0, 8)
            return this
        }
    }

    override fun dispose() {
        disposed = true
        service.removeListener(historyListener)
    }

    private companion object {
        private const val EMPTY_CARD = "empty"
        private const val TABLE_CARD = "table"

        /** 详情卡片：单条记录详情与多选对比。 */
        private const val DETAIL_CARD = "detail"
        private const val COMPARE_CARD = "compare"

        /** 列表与详情的默认分割比例：列表略大。 */
        private const val DEFAULT_LIST_PROPORTION = 0.58f

        /** 未标记时让胶囊不占布局宽度。 */
        private val ZERO_SIZE = Dimension(0, 0)

        private val SUCCESS_COLOR = JBColor(Color(0x2C8A46), Color(0x3FA85B))
        private val FAILURE_COLOR = JBColor(Color(0xB33B33), Color(0xCC4C43))

        /** 模块分组标题行底色：浅色主题淡灰、深色主题略亮的灰。 */
        private val GROUP_BACKGROUND = JBColor(Color(0xE9ECF1), Color(0x35383C))

        /** 日期分组标题行底色：比模块分组略浅，形成层级差异。 */
        private val DAY_GROUP_BACKGROUND = JBColor(Color(0xF1F3F6), Color(0x3B3E42))

        /** 搜索命中片段：浅色主题黄底深字，深色主题暗金底亮字。 */
        private const val MATCH_BACKGROUND_LIGHT = "#FFE58A"
        private const val MATCH_BACKGROUND_DARK = "#5C4A12"
        private const val MATCH_FOREGROUND_LIGHT = "#1F2328"
        private const val MATCH_FOREGROUND_DARK = "#FFE58A"
    }
}
