package com.luckyframework.idea.debug.history

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.render.RenderingUtil
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.container.DebugContainerService
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.navigator.containerModuleIcon
import com.luckyframework.idea.ui.LoadingHintLabel
import com.luckyframework.idea.ui.TieredSearchField
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.ToolTipManager
import javax.swing.table.AbstractTableModel
import javax.swing.table.TableCellRenderer

/** 调用历史行右键菜单的动作位置；平台要求唯一，避免日志输出来源告警。 */
private const val HISTORY_ROW_POPUP_PLACE = "LuckyDebugHistoryRowPopup"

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

    /** 用户手动切换过的分组显式展开状态（key -> 是否展开）；未记录的分组用默认策略。 */
    private val groupOverrides = HashMap<String, Boolean>()

    /** 是否跟随最新记录：用户手动选择一行后停止跟随，重新进入本页时恢复。 */
    private var followNewest = true

    /** 程序更新选择时抑制「用户选择」状态。 */
    private var updatingSelection = false

    /** 当前生效的全部搜索条件；渲染器据此高亮命中的单元格片段。 */
    private var activeQueries: List<String> = emptyList()

    /** 鼠标悬停的记录行；分组行与空白区域为 -1。 */
    private var hoveredRow = -1

    /**
     * 表格字体：沿用编辑器等宽字形，字号限定为 UI 标签字体小一号。
     *
     * JTable 不会像编辑器文本层那样自动补 CJK 字形，这里用平台组合字体
     * 保住等宽 ASCII 字形同时让中文有可用字形；取不到时退回 UI 标签字体。
     * 编辑器字号由用户单独配置，常明显大于 UI 字体，直接跟随会让历史列表
     * 在较窄的工具窗口里被大量截断，因此字号以 UI 标签字体为准并收小一号。
     * 分组标题、单元格渲染器都读 `table.font`，这里统一设置即可全部生效。
     */
    private val cellFont: Font = run {
        val labelFont = UIUtil.getLabelFont()
        val compactSize = (labelFont.size2D - 1f).coerceAtLeast(9f)
        val mono = runCatching {
            val editor = EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
            UIUtil.getFontWithFallback(editor) ?: editor
        }.getOrNull() ?: labelFont
        if (mono.size2D > compactSize) mono.deriveFont(compactSize) else mono
    }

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
        /**
         * 分组标题整行绘制。
         *
         * JTable 按列裁剪单元格，标题若画在首列会受时间列宽度限制而被省略号截断；
         * 分组行其余列本身为空，因此在单元格绘制完成后按整行宽度补画标题。
         */
        override fun paintComponent(g: Graphics) {
            val clip = g.clipBounds
            super.paintComponent(g)
            paintGroupTitles(g, clip)
        }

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

                // 悬停只显示完整类名#方法名，其余信息在详情弹窗里看
                is DebugCallHistoryRow.Call -> item.record.displayName

                null -> null
            }
        }
    }.apply {
        font = cellFont
        // 行高按等宽字体实际高度兜底，避免中文回退字体被裁切
        rowHeight = maxOf(JBUI.scale(24), getFontMetrics(cellFont).height + JBUI.scale(2))
        showHorizontalLines = false
        showVerticalLines = false
        intercellSpacing = Dimension(0, 0)
        fillsViewportHeight = true
        // 记录行统一使用表格底色，不用平台的隔行条纹
        isStriped = false
        // 多选用于对比：两条走原生左右 diff，三条及以上并排对比
        setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION)
        autoResizeMode = JTable.AUTO_RESIZE_ALL_COLUMNS
        // 去掉列标题行（Time/Method/Status/Duration）：分组结构本身已表达层次
        tableHeader = null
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
            // 容器启动/准备阶段明显时括号补充耗时构成，列宽留出两段文本的常用宽度
            preferredWidth = JBUI.scale(190)
            cellRenderer = DurationRenderer()
        }
        selectionModel.addListSelectionListener { event ->
            if (event.valueIsAdjusting || updatingSelection) {
                return@addListSelectionListener
            }
            followNewest = false
            updateDetail()
        }
        // 滚动浏览即离开了最新记录：停止跟随，否则新记录到达时视图
        // 会被拉回顶部，表现为鼠标滚轮翻页失效
        addMouseWheelListener { followNewest = false }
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
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "lucky.history.detail")
        actionMap.put(
            "lucky.history.detail",
            object : AbstractAction() {
                override fun actionPerformed(event: java.awt.event.ActionEvent) = openDetailDialog()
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

    /** 命中计数胶囊：灰色圆角背景，贴在搜索框内右侧单行展示。 */
    private val countLabel = object : JBLabel("") {
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                g2.color = GROUP_PILL_BACKGROUND
                // 圆角半径取高度，与搜索框内其它胶囊同一形态
                g2.fillRoundRect(0, 0, width - 1, height - 1, height, height)
            } finally {
                g2.dispose()
            }
            super.paintComponent(g)
        }
    }.apply {
        isOpaque = false
        // 与日期分组文案同一字体与前景色（加粗、略小一号）
        font = table.font.deriveFont(Font.BOLD)
            .deriveFont((table.font.size2D - 1f).coerceAtLeast(6f))
        foreground = UIUtil.getLabelForeground()
        border = JBUI.Borders.empty(1, 8, 1, 8)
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

    /** 弹窗查看按钮：把选中记录的详情/对比在独立窗口打开（替代原页面下方预览区）。 */
    private val viewDetailButton = JButton(AllIcons.Actions.Preview).apply {
        toolTipText = "View the selected call(s) in a window"
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(22, 22)
        isEnabled = false
        addActionListener { openDetailDialog() }
    }

    /** 方法过滤胶囊：从调试标签右键进入时贴在搜索框内，作为前置组件展示。 */
    private val methodChip = MethodFilterChip(::clearMethodFilter)

    /** 过滤搜索框：圆角外框内嵌方法过滤胶囊、搜索条件胶囊与计数胶囊，回车固化当前搜索词。 */
    private val searchField = TieredSearchField().apply {
        textEditor.emptyText.text = "Filter calls by time, method, status, duration, or arguments"
        toolTipText = "Filter recorded calls"
        setLeadingComponent(methodChip)
        setTrailingComponent(countLabel)
        addSearchListener { onFilterChanged() }
    }

    private val toolbar = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(4, 4, 2, 4)
        add(searchField, BorderLayout.CENTER)
        add(
            JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(6), 0)).apply {
                isOpaque = false
                add(viewDetailButton)
                add(clearButton)
            },
            BorderLayout.EAST
        )
    }

    /** 单条记录详情：顶部信息（含跳转按钮）+ Arguments/Result/Script 只读代码页。 */
    private val detailPanel = DebugCallHistoryDetailPanel(project, onOpenRecord)

    /** 多选对比：两条用平台原生 diff，三条及以上并排展示。 */
    private val comparePanel = DebugCallHistoryComparePanel(project, this)

    /** 详情卡片：单条用 [detailPanel]、多选切 [comparePanel]；作为弹窗内容承载，不再常驻页面下方。 */
    private val detailCards = JPanel(CardLayout()).apply {
        add(detailPanel.component, DETAIL_CARD)
        add(comparePanel.component, COMPARE_CARD)
    }

    /** 当前展示的详情卡片；只在卡片真正切换时重新布局。 */
    private var currentDetailCard = DETAIL_CARD

    /** 详情/对比弹窗：非模态，同一时刻只保留一个，列表换选时窗口内容实时跟随。 */
    private var detailDialog: DialogWrapper? = null

    /** 加载提示条：打开调试页等后台解析期间显示在工具栏下方。 */
    private val loadingHint = LoadingHintLabel().apply {
        horizontalAlignment = SwingConstants.LEFT
        border = JBUI.Borders.empty(2, 8, 4, 8)
        isVisible = false
    }

    /** 工具窗口内容组件：列表占满整页，详情/对比改为点击按钮后弹窗展示。 */
    val component: JComponent = JPanel(BorderLayout()).apply {
        add(
            JPanel(BorderLayout()).apply {
                isOpaque = false
                add(toolbar, BorderLayout.NORTH)
                add(loadingHint, BorderLayout.SOUTH)
            },
            BorderLayout.NORTH
        )
        add(listCards, BorderLayout.CENTER)
    }

    /**
     * 设置加载提示文案；null 表示清除提示。
     *
     * 供导航面板在后台解析（例如双击记录打开调试页）期间展示进度，
     * 解析完成后传 null 恢复常规列表。
     */
    fun setLoadingHint(text: String?) {
        if (disposed) {
            return
        }
        val visible = !text.isNullOrBlank()
        loadingHint.text = if (visible) text else ""
        if (loadingHint.isVisible != visible) {
            loadingHint.isVisible = visible
            loadingHint.parent?.revalidate()
            loadingHint.parent?.repaint()
        }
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
     * 本次目标隐藏；搜索框内嵌的过滤胶囊显示当前方法，可一键清除恢复全部记录。
     */
    fun showMethodHistory(target: DebugTarget) {
        showMethodHistory(DebugCallMethodFilter.of(target))
    }

    /** 导航树右键入口：按方法标识过滤记录，参数类型为声明视角的擦除签名。 */
    fun showMethodHistory(className: String, methodName: String, parameterTypes: List<String>) {
        showMethodHistory(DebugCallMethodFilter(className, methodName, parameterTypes))
    }

    /** 按方法过滤记录：调试标签、导航树右键与记录行右键共用同一入口。 */
    private fun showMethodHistory(filter: DebugCallMethodFilter) {
        if (disposed) {
            return
        }
        methodFilter = filter
        // 清空搜索词与已固化的搜索条件；监听自身会触发一次刷新，下面再显式刷新保证过滤胶囊同步
        searchField.clearAll()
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

    /** 同步搜索框内方法过滤胶囊的可见性与文案。 */
    private fun refreshMethodFilterBar() {
        val filter = methodFilter
        methodChip.isVisible = filter != null
        if (filter != null) {
            methodChip.update(filter)
        }
        searchField.refreshLeading()
        toolbar.revalidate()
        toolbar.repaint()
    }

    /** 当前生效的方法过滤胶囊文案；未过滤时返回 null。 */
    internal fun methodFilterLabelForTest(): String? = methodChip.filterLabel

    /** 模拟点击过滤胶囊上的清除按钮。 */
    internal fun clearMethodFilterForTest() = methodChip.clickClear()

    /** 详情区当前是否处于多选对比模式。 */
    internal fun comparingForTest(): Boolean = currentDetailCard == COMPARE_CARD

    /** 对比视图中的记录 id，按列顺序排列。 */
    internal fun compareRecordIdsForTest(): List<Long> = comparePanel.recordIds()

    /** 对比视图的代码页标题（Args / Result / Script）。 */
    internal fun compareTabTitlesForTest(): List<String> = comparePanel.tabTitlesForTest()

    /** 对比视图各页签的图标；供测试验证格式图标已装配。 */
    internal fun compareTabIconsForTest(): List<Icon?> = comparePanel.tabIconsForTest()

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

    /** 输入框当前搜索词；回车固化后应为空。 */
    internal fun filterTextForTest(): String = searchField.text

    /** 模拟按回车，把当前输入词固化为搜索条件胶囊。 */
    internal fun commitFilterForTest() {
        searchField.commit()
    }

    /** 当前已固化的搜索条件。 */
    internal fun filterConditionsForTest(): List<String> = searchField.conditions

    /** 模拟点击第 index 个条件胶囊的关闭按钮。 */
    internal fun removeFilterConditionForTest(index: Int) = searchField.removeCondition(index)

    /** 输入框中直接展示的条件胶囊。 */
    internal fun visibleFilterConditionsForTest(): List<String> =
        searchField.visibleConditionsForTest()

    /** 折叠进 +N 的条件。 */
    internal fun hiddenFilterConditionsForTest(): List<String> =
        searchField.hiddenConditionsForTest()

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

    /** 分组标题文本；供测试验证模块名、日期与记录数完整展示。 */
    internal fun groupTitleForTest(row: Int): String? =
        (visibleRows.getOrNull(row) as? DebugCallHistoryRow.Group)?.let(::groupTitleText)

    /** 指定日期对应的星期胶囊底色；非法日期返回 null。 */
    internal fun weekdayChipColorForTest(day: String): Color? =
        DebugCallHistoryGrouping.weekdayIndex(day)?.let(::weekdayChipColor)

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

    /** 渲染指定行列的单元格；测试据此验证命中态下单元格仍是纯文本、绝不折行。 */
    internal fun cellForTest(row: Int, column: Int): Component? {
        if (row < 0 || row >= visibleRows.size) {
            return null
        }
        return table.columnModel.getColumn(column).cellRenderer?.getTableCellRendererComponent(
            table,
            tableModel.getValueAt(row, column),
            false,
            false,
            row,
            column
        )
    }

    /** 计数胶囊当前文案；供测试验证搜索框内右侧的命中计数。 */
    internal fun countLabelForTest(): String = countLabel.text

    /** 计数胶囊是否挂在搜索框内部（而非工具栏独立位置）。 */
    internal fun countLabelInsideSearchFieldForTest(): Boolean {
        var parent: Component? = countLabel.parent
        while (parent != null && parent !== searchField) {
            parent = parent.parent
        }
        return parent === searchField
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
        val queries = searchField.queries
        // 渲染器读取同一组过滤词高亮命中片段；先赋值再刷新模型
        activeQueries = queries
        visibleRecords.clear()
        visibleRecords += if (queries.isEmpty()) {
            scoped
        } else {
            scoped.filter { DebugCallHistorySearch.matches(it, queries) }
        }
        // 行结构重建后旧的悬停行号可能指向别的记录，先清除
        hoveredRow = -1
        visibleRows.clear()
        visibleRows += DebugCallHistoryGrouping.rows(
            visibleRecords,
            queries.joinToString(" "),
            groupOverrides
        )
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
                // 刷新后恢复选中不抢占滚动位置：用户可能已滚轮浏览到别处，
                // 每次刷新都拉回选中行会表现为滚轮翻页失效
                if (record != null) selectRecord(record, scrollIntoView = false) else clearSelection()
            }

            else -> clearSelection()
        }
    }

    /** 选中指定记录对应的行；记录因分组折叠不可见时清除选择。 */
    private fun selectRecord(record: DebugCallRecord, scrollIntoView: Boolean = true) {
        val index = visibleRows.indexOfFirst {
            it is DebugCallHistoryRow.Call && it.record.id == record.id
        }
        if (index >= 0) selectRow(index, scrollIntoView) else clearSelection()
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
        if (searchField.queries.isNotEmpty()) {
            return
        }
        // 以当前展开态为基准取反写入覆盖；默认策略（模块展开、日期只展开最近一天）
        // 不依赖集合成员，无法用增删来切换
        val currentExpanded = visibleRows.filterIsInstance<DebugCallHistoryRow.Group>()
            .firstOrNull { it.key == key }?.expanded ?: true
        groupOverrides[key] = !currentExpanded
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
        // 由平台 ActionPopupMenu 渲染：分组、图标列、悬停样式与 IDE 原生菜单一致
        ActionManager.getInstance()
            .createActionPopupMenu(HISTORY_ROW_POPUP_PLACE, buildRowActions(item))
            .component
            .show(table, event.x, event.y)
    }

    /** 行菜单动作组：记录行含标签、方法过滤与删除入口；分组行只有整组删除。 */
    private fun buildRowActions(item: DebugCallHistoryRow): DefaultActionGroup {
        val selectedCalls = selectedRecords()
        val group = DefaultActionGroup()
        when (item) {
            is DebugCallHistoryRow.Call -> {
                // 弹窗查看当前选中记录（多选则为对比）；与工具栏按钮、回车等价
                group.add(
                    historyAction(
                        if (selectedCalls.size > 1) "Compare Selected..." else "View Detail...",
                        AllIcons.Actions.Preview
                    ) { openDetailDialog() }
                )
                // 已有标记时菜单变为编辑入口；标记的清除在对话框内完成
                val tagLabel = if (item.record.tag == null) "Add Tag..." else "Edit Tag..."
                group.add(historyAction(tagLabel, AllIcons.Nodes.Tag) { editTag(item.record) })
                // 只看这条记录所属方法的历史：与调试标签右键的 Show Call History 一致
                group.add(
                    historyAction("Show Call History for This Method", AllIcons.Nodes.Method) {
                        showMethodHistory(
                            DebugCallMethodFilter(
                                item.record.className,
                                item.record.methodName,
                                item.record.parameterTypes
                            )
                        )
                    }
                )
                group.add(Separator.getInstance())
                if (selectedCalls.size > 1) {
                    group.add(
                        historyAction(
                            "Delete Selected Records (${selectedCalls.size})",
                            AllIcons.Actions.GC
                        ) { deleteCalls(selectedCalls) }
                    )
                } else {
                    group.add(
                        historyAction("Delete Record", AllIcons.Actions.GC) {
                            deleteCall(item.record)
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
                group.add(
                    historyAction("$label (${target.size})", AllIcons.Actions.GC) {
                        deleteGroup(item)
                    }
                )
            }
        }
        // 清空全部由工具栏按钮承担，行菜单只保留当前分组的删除入口
        return group
    }

    /** 构建指定行的菜单动作；供测试验证菜单项。 */
    internal fun rowActionsForTest(row: Int): List<AnAction>? =
        visibleRows.getOrNull(row)?.let { buildRowActions(it).getChildren(null).toList() }

    /** 行菜单动作：交给平台 ActionPopupMenu 渲染，图标列与文字边界由平台统一。 */
    private fun historyAction(
        text: String,
        icon: Icon?,
        action: () -> Unit
    ): AnAction = object : AnAction(text) {
        override fun actionPerformed(event: AnActionEvent) = action()
    }.apply {
        templatePresentation.icon = icon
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

    private fun selectRow(index: Int, scrollIntoView: Boolean = true) {
        updatingSelection = true
        try {
            table.setRowSelectionInterval(index, index)
            if (scrollIntoView) {
                table.scrollRectToVisible(table.getCellRect(index, 0, true))
            }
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
            filtered != scopedTotal -> "$filtered/$scopedTotal"
            else -> "$scopedTotal"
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
        viewDetailButton.isEnabled = records.isNotEmpty()
    }

    /**
     * 在独立窗口展示选中记录的详情（单条）或对比（多条）。
     *
     * 取代原先页面下方的预览区：详情/对比组件常驻本面板，弹窗只是临时承载体，
     * 关闭弹窗不销毁这些组件；非模态打开时，列表里换选一行，窗口内容实时跟随。
     */
    private fun openDetailDialog() {
        if (disposed) {
            return
        }
        val records = selectedRecords()
        if (records.isEmpty()) {
            return
        }
        // 先把内容准备好（含单条/对比卡片切换），再交给弹窗承载
        updateDetail()
        if (detailDialog != null) {
            // 已有窗口打开：内容已随 updateDetail 刷新，不重复弹
            return
        }
        val dialog = object : DialogWrapper(project, true) {
            init {
                title = if (records.size > 1) "Compare ${records.size} Calls" else "Call Detail"
                setOKButtonText("Close")
                isModal = false
                init()
            }

            override fun createCenterPanel(): JComponent {
                detailCards.preferredSize = Dimension(JBUI.scale(920), JBUI.scale(660))
                return detailCards
            }

            override fun getDimensionServiceKey(): String = "LuckyDebug.HistoryDetailDialog"

            override fun dispose() {
                detailDialog = null
                super.dispose()
            }
        }
        detailDialog = dialog
        dialog.show()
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
     * 分组标题行底色：标题文字由 [paintGroupTitles] 按整行宽度统一绘制，
     * 单元格只负责填充分组底色。返回 true 表示已处理，调用方不再走普通记录的高亮逻辑。
     */
    private fun JLabel.renderGroupRow(row: Int): Boolean {
        val group = visibleRows.getOrNull(row) as? DebugCallHistoryRow.Group ?: return false
        icon = null
        text = ""
        // 分组标题单元格只画底色，清除记录行遗留的胶囊配置
        (this as? HistoryCellLabel)?.setPill(null)
        font = font.deriveFont(Font.BOLD)
        foreground = UIUtil.getLabelForeground()
        background = if (group.level == DebugCallHistoryRow.GroupLevel.DAY) {
            DAY_GROUP_BACKGROUND
        } else {
            GROUP_BACKGROUND
        }
        return true
    }

    /** 分组标题文本：展开/折叠箭头、星期胶囊（仅日期行）、日期或模块名、记录数。 */
    private fun groupTitleText(group: DebugCallHistoryRow.Group): String = buildString {
        append(if (group.expanded) "▾ " else "▸ ")
        val day = group.day
        if (group.level == DebugCallHistoryRow.GroupLevel.DAY && day != null) {
            val weekdayIndex = DebugCallHistoryGrouping.weekdayIndex(day)
            if (weekdayIndex != null) {
                append(DebugCallHistoryGrouping.weekdayLabel(weekdayIndex)).append(' ')
            }
            append(day).append(' ').append(group.count)
        } else {
            append(group.moduleName).append(' ').append(group.count)
        }
    }

    /** 星期胶囊底色：周一至周日依次取不同颜色，保证按天可快速区分。 */
    private fun weekdayChipColor(index: Int): Color =
        WEEKDAY_CHIP_COLORS.getOrElse(index) { WEEKDAY_CHIP_COLORS.last() }

    /** 绘制胶囊背景与文字，返回胶囊宽度；不改变调用方后续绘制所需的字体与颜色。 */
    private fun drawGroupPill(
        g2: Graphics2D,
        text: String,
        x: Int,
        rowRect: Rectangle,
        font: Font,
        fm: FontMetrics,
        background: Color,
        foreground: Color
    ): Int {
        val horizontalPadding = JBUI.scale(5)
        val width = fm.stringWidth(text) + horizontalPadding * 2
        val height = fm.height + JBUI.scale(2)
        val y = rowRect.y + (rowRect.height - height) / 2
        g2.font = font
        g2.color = background
        g2.fillRoundRect(x, y, width, height, height, height)
        g2.color = foreground
        val baseline = y + (height - fm.height) / 2 + fm.ascent
        g2.drawString(text, x + horizontalPadding, baseline)
        return width
    }

    /**
     * 在整行宽度上绘制分组标题，文本不再被首列（时间列）宽度截断。
     * 日期行左侧依次为星期彩色胶囊（W1-W7）与灰色日期胶囊，记录数改为
     * 无括号的灰色小胶囊并右对齐到行尾；模块标题贴左、数量同样右对齐；
     * 记录行再缩进一级（见 [DimRenderer]）。
     */
    private fun paintGroupTitles(g: Graphics, clip: Rectangle?) {
        if (visibleRows.isEmpty()) return
        val visibleClip = clip ?: Rectangle(0, 0, table.width, table.height)
        if (visibleClip.isEmpty) return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON
            )
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON
            )
            val titleFont = table.font.deriveFont(Font.BOLD)
            val chipFont = titleFont.deriveFont((titleFont.size2D - 1f).coerceAtLeast(6f))
            val fm = g2.getFontMetrics(titleFont)
            val chipFm = g2.getFontMetrics(chipFont)
            // 模块名再大一号，与日期分组胶囊文字的视觉分量对齐
            val moduleFont = titleFont.deriveFont(titleFont.size2D + 1f)
            val moduleFm = g2.getFontMetrics(moduleFont)
            val pillGap = JBUI.scale(6)
            val countPadding = JBUI.scale(5)
            val rightPadding = JBUI.scale(8)
            for (row in visibleRows.indices) {
                val group = visibleRows[row] as? DebugCallHistoryRow.Group ?: continue
                val rect = table.getCellRect(row, 0, false)
                if (!rect.intersects(visibleClip)) continue
                val left = JBUI.scale(
                    if (group.level == DebugCallHistoryRow.GroupLevel.DAY) 24 else 8
                )
                val baseline = rect.y + (rect.height - fm.height) / 2 + fm.ascent
                val labelColor = UIUtil.getLabelForeground()
                var x = rect.x + left
                g2.font = titleFont
                g2.color = labelColor
                val prefix = if (group.expanded) "▾ " else "▸ "
                g2.drawString(prefix, x, baseline)
                x += fm.stringWidth(prefix)
                // 模块分组行复用导航树的项目图标，同样反映容器运行状态
                if (group.level == DebugCallHistoryRow.GroupLevel.MODULE) {
                    val moduleIcon = moduleGroupIcon(group.moduleName)
                    moduleIcon.paintIcon(
                        table,
                        g2,
                        x,
                        rect.y + (rect.height - moduleIcon.iconHeight) / 2
                    )
                    x += moduleIcon.iconWidth + JBUI.scale(5)
                }
                val day = group.day
                if (group.level == DebugCallHistoryRow.GroupLevel.DAY && day != null) {
                    val weekdayIndex = DebugCallHistoryGrouping.weekdayIndex(day)
                    if (weekdayIndex != null) {
                        val label = DebugCallHistoryGrouping.weekdayLabel(weekdayIndex)
                        val background = weekdayChipColor(weekdayIndex)
                        x += drawGroupPill(
                            g2,
                            label,
                            x,
                            rect,
                            chipFont,
                            chipFm,
                            background,
                            DebugCallTagColors.foregroundFor(background)
                        ) + pillGap
                    }
                    // 今天/昨天：紧跟星期胶囊之后的固定色胶囊，与日期、星期胶囊同尺寸
                    val relativeLabel = DebugCallHistoryGrouping.relativeDayLabel(day)
                    if (relativeLabel != null) {
                        val background = if (relativeLabel == "Today") TODAY_CHIP else YESTERDAY_CHIP
                        x += drawGroupPill(
                            g2,
                            relativeLabel,
                            x,
                            rect,
                            chipFont,
                            chipFm,
                            background,
                            DebugCallTagColors.foregroundFor(background)
                        ) + pillGap
                    }
                    // 已有 Today/Yesterday 胶囊时不再重复显示日期
                    if (relativeLabel == null) {
                        drawGroupPill(
                            g2,
                            day,
                            x,
                            rect,
                            chipFont,
                            chipFm,
                            GROUP_PILL_BACKGROUND,
                            labelColor
                        )
                    }
                } else {
                    g2.font = moduleFont
                    g2.color = labelColor
                    val moduleBaseline =
                        rect.y + (rect.height - moduleFm.height) / 2 + moduleFm.ascent
                    g2.drawString(group.moduleName, x, moduleBaseline)
                }
                // 数量不加括号，改为灰色小胶囊并固定贴右对齐
                val countText = group.count.toString()
                val countWidth = chipFm.stringWidth(countText) + countPadding * 2
                val countX = (table.width - rightPadding - countWidth).coerceAtLeast(rect.x)
                drawGroupPill(
                    g2,
                    countText,
                    countX,
                    rect,
                    chipFont,
                    chipFm,
                    GROUP_PILL_BACKGROUND,
                    labelColor
                )
            }
        } finally {
            g2.dispose()
        }
    }

    /** 模块分组行的项目图标：查询容器服务当前状态，与导航树同款角标表现。 */
    private fun moduleGroupIcon(moduleName: String): Icon {
        val status = runCatching { DebugContainerService.getInstance(project).statuses() }
            .getOrNull()
            ?.firstOrNull { it.moduleName == moduleName }
        return containerModuleIcon(status?.state, status?.debugActive == true)
    }

    /** 时间列：灰色胶囊包裹，比其它列小一号；记录行再缩进一级，视觉上挂在日期分组下。 */
    private inner class DimRenderer : HistoryCellLabel(), TableCellRenderer {

        init {
            // 填满整格矩形底色，滚动/局部重绘时清除分组胶囊残影
            isOpaque = true
        }

        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            if (renderGroupRow(row)) return this
            // 时间字号再收小一号，灰色胶囊保持紧凑，减少对列表空间的占用
            font = table.font.deriveFont((table.font.size2D - 1f).coerceAtLeast(9f))
            val text = value as? String ?: ""
            setCellText(text, DebugCallHistorySearch.matchRanges(text, activeQueries))
            foreground = if (isSelected) table.selectionForeground else UIUtil.getLabelForeground()
            background = rowBackground(table, isSelected, row)
            setPill(GROUP_PILL_BACKGROUND, JBUI.scale(4), JBUI.scale(1))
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

        private val nameLabel = HistoryCellLabel().apply {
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
            val text = value as? String ?: ""
            nameLabel.setCellText(text, DebugCallHistorySearch.matchRanges(text, activeQueries))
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
    private inner class StatusRenderer : HistoryCellLabel(), TableCellRenderer {

        init {
            // 填满整格矩形底色，滚动/局部重绘时清除分组胶囊残影
            isOpaque = true
        }

        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            if (renderGroupRow(row)) return this
            val text = value as? String ?: ""
            setCellText(text, DebugCallHistorySearch.matchRanges(text, activeQueries))
            foreground = if (isSelected) {
                table.selectionForeground
            } else if (value == "SUCCESS") {
                SUCCESS_COLOR
            } else {
                FAILURE_COLOR
            }
            font = table.font.deriveFont(Font.BOLD)
            background = rowBackground(table, isSelected, row)
            border = JBUI.Borders.empty(0, 8)
            return this
        }
    }

    /**
     * 耗时列：右对齐，方便纵向比较；调用前触发过容器启动或准备阶段
     * （首次容器/代理初始化）明显时，用次要色括号补充耗时构成（
     * startup / exec），总耗时保持原有展示语义。
     */
    private inner class DurationRenderer : HistoryCellLabel(), TableCellRenderer {

        init {
            horizontalAlignment = SwingConstants.RIGHT
            // 填满整格矩形底色，滚动/局部重绘时清除分组胶囊残影
            isOpaque = true
        }

        override fun getTableCellRendererComponent(
            table: JTable,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int
        ): Component {
            if (renderGroupRow(row)) return this
            font = table.font
            val record = (visibleRows.getOrNull(row) as? DebugCallHistoryRow.Call)?.record
            val text = value as? String ?: ""
            val matches = DebugCallHistorySearch.matchRanges(text, activeQueries)
            // 无过滤命中时把括号里的阶段构成画成次要色；命中时让高亮优先，
            // 避免两套前景色互相覆盖
            val suffix = record?.let { DebugCallHistorySearch.durationSuffix(it) }
            val secondary = if (matches.isEmpty() && suffix != null && text.endsWith(" ($suffix)")) {
                listOf(text.lastIndexOf(" (") until text.length)
            } else {
                emptyList()
            }
            setCellText(
                text,
                matches,
                secondary,
                if (isSelected) table.selectionForeground else UIUtil.getLabelDisabledForeground()
            )
            foreground = if (isSelected) table.selectionForeground else UIUtil.getLabelForeground()
            background = rowBackground(table, isSelected, row)
            border = JBUI.Borders.empty(0, 8)
            return this
        }
    }

    override fun dispose() {
        disposed = true
        service.removeListener(historyListener)
        // 详情面板的后台读盘回调需随本面板一同停止，避免渲染到已销毁编辑器
        detailPanel.dispose()
        // 对比面板同样有后台读盘回调与加载动效，一并释放
        comparePanel.dispose()
        // 面板销毁时只断开引用；已打开的弹窗由平台在项目/IDE 关闭时自行回收
        detailDialog = null
    }

    private companion object {
        private const val EMPTY_CARD = "empty"
        private const val TABLE_CARD = "table"

        /** 详情卡片：单条记录详情与多选对比。 */
        private const val DETAIL_CARD = "detail"
        private const val COMPARE_CARD = "compare"

        /** 未标记时让胶囊不占布局宽度。 */
        private val ZERO_SIZE = Dimension(0, 0)

        private val SUCCESS_COLOR = JBColor(Color(0x2C8A46), Color(0x3FA85B))
        private val FAILURE_COLOR = JBColor(Color(0xB33B33), Color(0xCC4C43))

        /** 模块分组标题行底色：浅色主题淡灰、深色主题略亮的灰。 */
        private val GROUP_BACKGROUND = JBColor(Color(0xE9ECF1), Color(0x35383C))

        /** 日期分组标题行底色：比模块分组略浅，形成层级差异。 */
        private val DAY_GROUP_BACKGROUND = JBColor(Color(0xF1F3F6), Color(0x3B3E42))

        /** 日期与记录数胶囊共用的灰色背景，深浅主题均可读。 */
        private val GROUP_PILL_BACKGROUND = JBColor(Color(0xD9DDE4), Color(0x4C5158))

        /** Today 胶囊固定色：与成功同系的绿色。 */
        private val TODAY_CHIP = JBColor(Color(0x2C8A46), Color(0x3FA85B))

        /** Yesterday 胶囊固定色：与 Sat 同系的蓝色。 */
        private val YESTERDAY_CHIP = JBColor(Color(0x2F6FBE), Color(0x4385D6))

        /** 周一至周日的星期胶囊底色：每天一个独立色相，深色底保证白字可读。 */
        private val WEEKDAY_CHIP_COLORS = arrayOf(
            Color(0xD1453B), // Mon 红
            Color(0xE07B00), // Tue 橙
            Color(0xB8860B), // Wed 金
            Color(0x2C8A46), // Thu 绿
            Color(0x0E8A8A), // Fri 青
            Color(0x2F6FBE), // Sat 蓝
            Color(0x7150A8)  // Sun 紫
        )
    }
}

/**
 * 方法过滤胶囊：方法图标 + 短名 + 关闭按钮，绘制为圆角药丸。
 *
 * chip 最大宽度固定，窄方法名自适应，超长时省略中间并优先保留方法名完整；
 * 完整签名放在 tooltip 里。背景与描边使用主题双色，深浅主题下与输入框都有
 * 足够对比度。
 */
private class MethodFilterChip(
    private val onClear: () -> Unit
) : JPanel(BorderLayout()) {

    private val label = JBLabel().apply {
        icon = AllIcons.Nodes.Method
        iconTextGap = JBUI.scale(4)
        border = JBUI.Borders.emptyLeft(6)
    }

    private val clearButton = JButton(AllIcons.Actions.Close).apply {
        toolTipText = "Show calls of every method"
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty(0, 3)
        preferredSize = JBUI.size(22, 18)
        addActionListener { onClear() }
    }

    init {
        isOpaque = false
        border = JBUI.Borders.empty(1, 0)
        add(label, BorderLayout.CENTER)
        add(clearButton, BorderLayout.EAST)
        isVisible = false
    }

    /** chip 当前展示的方法短名（可能已中间省略）；隐藏时为 null。 */
    val filterLabel: String?
        get() = label.text.takeIf { isVisible }

    fun update(filter: DebugCallMethodFilter) {
        label.text = fitLabel(filter.label, maxTextWidth())
        toolTipText = filter.tooltip
    }

    fun clickClear() = clearButton.doClick(0)

    /** 文字可用宽度：胶囊上限扣除图标、间距与关闭按钮。 */
    private fun maxTextWidth(): Int {
        val decorations = label.insets.left + label.insets.right +
            (label.icon?.iconWidth ?: 0) + label.iconTextGap +
            clearButton.preferredSize.width
        return maxOf(JBUI.scale(MAX_CHIP_WIDTH) - decorations, JBUI.scale(48))
    }

    /**
     * 按像素宽度缩略方法短名：优先保留 `#方法名`，只压缩类名并在中间省略；
     * 方法名自身放不下时才退化为整体中间省略。
     */
    private fun fitLabel(text: String, maxWidth: Int): String {
        val fm = label.getFontMetrics(label.font)
        if (fm.stringWidth(text) <= maxWidth) {
            return text
        }
        val ellipsis = ELLIPSIS
        val ellipsisWidth = fm.stringWidth(ellipsis)
        val hashIndex = text.lastIndexOf('#')
        if (hashIndex > 0) {
            val methodPart = text.substring(hashIndex)
            val methodWidth = fm.stringWidth(methodPart)
            val classBudget = maxWidth - methodWidth - ellipsisWidth
            if (classBudget >= 0) {
                val className = text.substring(0, hashIndex)
                return middleEllipsize(className, classBudget, fm) + methodPart
            }
        }
        return middleEllipsize(text, maxWidth - ellipsisWidth, fm)
    }

    /** 保留文本两端、中间用省略号占位，最多占用 [budget] 像素。 */
    private fun middleEllipsize(text: String, budget: Int, fm: FontMetrics): String {
        if (budget <= 0) {
            return ""
        }
        var left = 0
        var right = 0
        var used = 0
        while (left + right < text.length) {
            // 左右交替取字符，保证类名开头与结尾都可见
            val takeLeft = left <= right
            val index = if (takeLeft) left else text.length - 1 - right
            val width = fm.charWidth(text[index])
            if (used + width > budget) {
                break
            }
            used += width
            if (takeLeft) {
                left++
            } else {
                right++
            }
        }
        if (left + right == 0) {
            // 预算不足以放下任何字符时，至少保留省略号提示被截断
            return ELLIPSIS
        }
        return text.substring(0, left) + ELLIPSIS + text.substring(text.length - right)
    }

    /** 圆角药丸背景：圆角取高度，两端为半圆。 */
    override fun paintComponent(g: Graphics) {
        if (width <= 0 || height <= 0) return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = CHIP_BACKGROUND
            g2.fillRoundRect(0, 0, width - 1, height - 1, height, height)
            g2.color = CHIP_BORDER
            g2.drawRoundRect(0, 0, width - 1, height - 1, height, height)
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        /** 胶囊总宽上限（逻辑像素）；超出后方法名完整、类名中间省略。 */
        const val MAX_CHIP_WIDTH = 170

        /** 中间省略占位符：单字符，避免英文省略号在深色主题下过宽。 */
        const val ELLIPSIS = "…"

        val CHIP_BACKGROUND = JBColor(Color(0xE8EAED), Color(0x3E4145))
        val CHIP_BORDER = JBColor(Color(0xD4D7DC), Color(0x50545A))
    }
}
