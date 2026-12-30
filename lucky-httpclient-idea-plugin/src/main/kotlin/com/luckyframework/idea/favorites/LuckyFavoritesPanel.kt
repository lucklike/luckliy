package com.luckyframework.idea.favorites

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.psi.PsiMethod
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.history.DebugCallHistoryTagDialog
import com.luckyframework.idea.debug.history.DebugCallTag
import com.luckyframework.idea.debug.history.DebugCallTagColors
import com.luckyframework.idea.navigator.LuckyComment
import com.luckyframework.idea.navigator.LuckyComponentNode
import com.luckyframework.idea.navigator.LuckyItemNode
import com.luckyframework.idea.navigator.LuckyNavigatorModelBuilder
import com.luckyframework.idea.navigator.LuckyNavigatorPath
import com.luckyframework.idea.navigator.LuckyRichLineRenderer
import com.luckyframework.idea.navigator.visibleCommentText
import com.luckyframework.idea.spel.LuckyIcons
import com.luckyframework.idea.spel.component.ComponentIconResolver
import com.luckyframework.idea.ui.FilterSummaryChip
import com.luckyframework.idea.ui.LoadingHintLabel
import com.luckyframework.idea.ui.TieredSearchField
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.FontMetrics
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Point
import java.awt.RenderingHints
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.DropMode
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.ListCellRenderer
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.TransferHandler
import javax.swing.TransferHandler.TransferSupport
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeExpansionListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

/** 收藏树右键菜单的动作位置；平台要求唯一，避免日志输出来源告警。 */
private const val FAVORITES_POPUP_PLACE = "LuckyFavoritesTreePopup"

/** 过滤按钮未激活时的悬停提示。 */
private const val FILTER_INACTIVE_TOOLTIP = "Filter Folders by Color and Icon"

/** 过滤按钮激活时的悬停提示。 */
private const val FILTER_ACTIVE_TOOLTIP = "Filter Folders (Active)"

/** 过滤激活时漏斗图标右下角的小圆点颜色：深色主题浅灰、浅色主题深灰。 */
private val FILTER_ACTIVE_DOT_COLOR = JBColor(0x6C707E, 0xD1D3D9)

/**
 * 树内拖动使用本地对象 flavor，避免把外部拖入的文本当成收藏项。
 *
 * 必须用 `DataFlavor(Class, String)`：字符串构造器会在 DataFlavor 自己的
 * 类加载器里按类名加载，看不到插件类，启动时抛 ClassNotFoundException 并
 * 污染整个文件门面的类初始化，导致收藏页渲染和页签切换全部失败。
 */
private val FAVORITE_DRAG_FLAVOR = DataFlavor(
    FavoriteDragPayload::class.java,
    "Lucky favorite drag"
)

/** 一次收藏树内拖动的来源；收藏夹与接口二选一，多选时携带全部选中项。 */
private data class FavoriteDragPayload(
    val folderIds: List<String> = emptyList(),
    val items: List<FavoriteItemRef> = emptyList()
) {
    val isEmpty: Boolean get() = folderIds.isEmpty() && items.isEmpty()
}

/**
 * 收藏页：把常用接口按自定义收藏夹分组。
 *
 * 收藏夹可以嵌套，支持新建、重命名、删除、颜色/图标/字体标记；接口可以
 * 加入任意收藏夹，支持标签、拖动移动与移除。双击接口打开调试页，右键可
 * 跳转源码。收藏数据来自项目级 [LuckyFavoritesService]，面板只读快照并订阅变化。
 */
internal class LuckyFavoritesPanel(
    private val project: Project,
    private val onOpenItem: (LuckyFavoriteItem) -> Unit,
    private val onJumpToSource: (LuckyFavoriteItem) -> Unit
) : Disposable {

    private val service = LuckyFavoritesService.getInstance(project)

    private val root = DefaultMutableTreeNode()

    private val model = DefaultTreeModel(root)

    /**
     * 收藏树。
     *
     * 平台/基础 L&F 只为插入模式绘制落点线，ON 模式没有视觉反馈；
     * 这里在拖动悬停的目标行外圈画主题色描边，明确“会放到这个收藏夹/接口”。
     */
    private val tree = object : Tree(model) {
        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val target = dropHighlightNode ?: return
            val bounds = getPathBounds(TreePath(target.path)) ?: return
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                g2.color = UIUtil.getTreeSelectionBackground(hasFocus())
                g2.stroke = BasicStroke(JBUI.scale(2f))
                g2.drawRoundRect(
                    bounds.x + 1,
                    bounds.y + 1,
                    bounds.width - 3,
                    bounds.height - 3,
                    JBUI.scale(6),
                    JBUI.scale(6)
                )
            } finally {
                g2.dispose()
            }
        }
    }

    /** 行渲染器；点击命中 path/注释热区时复用同一实例。 */
    private val renderer = Renderer()

    /** 重建树期间抑制展开状态回写，避免恢复展开时覆盖持久化值。 */
    private var rebuilding = false

    private var disposed = false

    /** 当前拖动的收藏夹/接口；只在同一棵树内使用。 */
    private var dragPayload: FavoriteDragPayload? = null

    /** 拖动悬停的目标行；用于自绘落点描边。 */
    private var dropHighlightNode: DefaultMutableTreeNode? = null

    /** 已展开的组件收藏（folderId:itemKey）；重建树后恢复展开并重新加载方法。 */
    private val expandedComponents = HashSet<String>()

    /** 已展开的 `${...}` 折叠组；与导航栏同一套交互，点击地址中的配置片段切换。 */
    private val expandedFolds = HashSet<String>()

    /** 已折叠的注释 key；重建树或订阅刷新后保持折叠状态。 */
    private val collapsedComments = HashSet<String>()

    /** 后台解析出的组件类（className → 导航详情）；组件行与接口行共用。 */
    private val resolvedClasses = HashMap<String, FavoriteComponentDetails?>()

    /** 正在后台解析的类；同一类只读取一次索引。 */
    private val loadingClasses = HashSet<String>()

    /** 接口行图标槽宽缓存；收藏数据变化时置空重算。 */
    private var itemRowSlotsCache: ItemRowSlots? = null

    private var itemRowSlotsFont: Font? = null

    /**
     * 带标签接口行的行首槽宽：[chipWidth] 是最长标记胶囊的宽度（含左右内边距），
     * [iconWidth] 是带标签收藏项的最宽图标；两者共同决定标签行的文字起点，
     * 无标签行不参与。
     */
    private data class ItemRowSlots(val chipWidth: Int, val iconWidth: Int)

    /** 顶部搜索框：默认收起，点击放大镜图标后才展开并参与过滤；支持多级搜索条件胶囊。 */
    private val searchField = TieredSearchField().apply { isVisible = false }

    /** 当前输入框中的搜索词（已去首尾空白）；空串表示输入框没有待固化文本。 */
    private var query = ""

    /** 当前生效的多级搜索条件：已固化胶囊条件在前，输入框中的搜索词在后。 */
    private var activeQueries: List<String> = emptyList()

    /** 当前生效的文件夹过滤条件（颜色/图标多选）；与搜索条件为 AND 关系。 */
    private var folderFilter: FavoriteFolderFilter = FavoriteFolderFilter.EMPTY

    /** 文件夹过滤弹窗是否正在展示；弹窗持有焦点时搜索框不因失焦收起。 */
    private var filterPopupOpen = false

    /**
     * 服务可能在平台加载状态时从后台线程通知；重建树统一回到 EDT。
     *
     * 同一轮事件里的多次修改只排一次刷新，避免新建收藏项时连续重建。
     */
    private val serviceListener: () -> Unit = { reloadFromService() }

    // 只显示图标：名称改由 tooltip 说明；不绘制按钮边框与背景，按钮宽度收紧到图标本身
    // 加号落在当前选中的收藏夹内，没有选中收藏夹时建在根级
    private val newFolderButton = JButton(AllIcons.General.Add).apply {
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(16, 16)
        toolTipText = "New Folder"
        addActionListener { createFolder(parent = selectedFolder()) }
    }

    /** 删除选中的收藏夹/移除收藏项；没有可删除的选中行时保持禁用。 */
    private val deleteButton = JButton(AllIcons.General.Remove).apply {
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(16, 16)
        isEnabled = false
        toolTipText = "Delete Folder or Remove Favorite"
        addActionListener { deleteSelection() }
    }

    /**
     * 过滤图标：位于搜索输入框最右侧，点击后按文件夹颜色与图标筛选收藏树。
     *
     * 图标自绘并上下居中放置：激活时不绘制底色，只在漏斗图标右下角叠加一个
     * 浅灰小圆点，提示当前已有过滤条件。
     */
    private val filterButton = object : JButton() {
        init {
            isBorderPainted = false
            isContentAreaFilled = false
            isFocusPainted = false
            isOpaque = false
            margin = JBUI.insets(0)
            border = JBUI.Borders.empty()
            // 宽度略大于 16px 图标，为右下角小圆点留出溢出空间
            preferredSize = JBUI.size(18, 20)
            toolTipText = FILTER_INACTIVE_TOOLTIP
            addActionListener { showFilterPopup() }
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON
                )
                val icon = AllIcons.General.Filter
                val iconX = (width - icon.iconWidth) / 2
                val iconY = (height - icon.iconHeight) / 2
                icon.paintIcon(this, g2, iconX, iconY)
                if (folderFilter.isActive) {
                    val dot = JBUI.scale(5)
                    val overlap = JBUI.scale(1)
                    g2.color = FILTER_ACTIVE_DOT_COLOR
                    g2.fillOval(
                        iconX + icon.iconWidth - dot + overlap,
                        iconY + icon.iconHeight - dot + overlap,
                        dot,
                        dot
                    )
                }
            } finally {
                g2.dispose()
            }
        }
    }

    /** 放大镜：点击后才展开搜索框，默认不占用工具栏宽度。 */
    private val searchButton = JButton(AllIcons.Actions.Search).apply {
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(16, 16)
        toolTipText = "Search Favorites"
        addActionListener { expandSearch() }
    }

    /**
     * 工具栏图标组：+、-、搜索。
     *
     * 用 GridBagLayout 让按钮在工具栏高度内垂直居中：搜索框展开后工具栏
     * 会被输入框撑高，FlowLayout 会把图标留在顶部，导致与输入框错位。
     * 按钮间距保持平台工具窗的图标间隙。
     */
    private val iconBar = JPanel(GridBagLayout()).apply {
        isOpaque = false
        // 与平台工具栏一致：左侧留出 8px 边距，加号不再贴边
        border = JBUI.Borders.emptyLeft(JBUI.scale(8))
        val constraints = GridBagConstraints().apply {
            gridx = GridBagConstraints.RELATIVE
            gridy = 0
            anchor = GridBagConstraints.WEST
            weighty = 1.0
            insets = JBUI.insets(0, 0, 0, JBUI.scale(6))
        }
        add(newFolderButton, constraints)
        add(deleteButton, constraints)
        add(searchButton, constraints)
    }

    /** 搜索框容器：展开后占满图标组右侧的剩余宽度。 */
    private val searchArea = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.emptyRight(4)
        add(searchField, BorderLayout.CENTER)
    }

    private val toolbar = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.emptyBottom(2)
        add(iconBar, BorderLayout.WEST)
        add(searchArea, BorderLayout.CENTER)
    }

    /** 加载提示条：后台解析组件详情或索引重建期间显示在工具栏下方。 */
    private val loadingHint = LoadingHintLabel().apply {
        horizontalAlignment = SwingConstants.LEFT
        border = JBUI.Borders.empty(2, 8, 4, 8)
        isVisible = false
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        add(
            JPanel(BorderLayout()).apply {
                isOpaque = false
                add(toolbar, BorderLayout.NORTH)
                add(loadingHint, BorderLayout.SOUTH)
            },
            BorderLayout.NORTH
        )
        add(JBScrollPane(tree), BorderLayout.CENTER)
    }

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        // 双击语义由面板自己处理：接口打开调试页，收藏夹展开/折叠
        tree.toggleClickCount = 0
        tree.cellRenderer = renderer
        tree.background = UIUtil.getPanelBackground()
        searchField.textEditor.emptyText.text =
            "Search favorites by name, comment, tag, or folder color/icon"
        searchField.toolTipText =
            "Filter favorites by API/component/folder name, comment, tag, folder color, or icon"
        // 过滤按钮固定在搜索输入框最右侧；搜索框收起时随之隐藏
        searchField.setTrailingComponent(filterButton)
        // Esc 直接收回放大镜图标并清空过滤
        searchField.textEditor.addKeyListener(
            object : KeyAdapter() {
                override fun keyPressed(event: KeyEvent) {
                    if (event.keyCode == KeyEvent.VK_ESCAPE) {
                        collapseSearch()
                    }
                }
            }
        )
        // 空搜索框失焦时收回成图标；输入了搜索词、已有搜索条件、已有文件夹过滤
        // 或正在操作过滤弹窗/输入框内控件时保持展开，过滤结果继续可见
        searchField.textEditor.addFocusListener(
            object : FocusAdapter() {
                override fun focusLost(event: FocusEvent) {
                    val next = event.oppositeComponent
                    val insideSearch = next != null &&
                        SwingUtilities.isDescendingFrom(next, searchField)
                    if (searchField.queries.isEmpty() && !folderFilter.isActive &&
                        !filterPopupOpen && !insideSearch
                    ) {
                        collapseSearch()
                    }
                }
            }
        )
        searchField.addSearchListener { updateQuery() }
        refreshFilterChips()
        // 拖动只做移动：收藏夹可拖入其它收藏夹，接口可拖入收藏夹/调整位置
        // 支持 Ctrl/Shift 多选，选中多项后一次拖动整组移动
        tree.selectionModel.selectionMode = TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
        // 选中行变化时同步工具栏按钮的可用状态与提示
        tree.addTreeSelectionListener { syncToolbarState() }
        tree.dragEnabled = true
        tree.dropMode = DropMode.ON
        tree.transferHandler = FavoriteTransferHandler()
        installMouseHandler()
        installKeyboardHandler()
        tree.addTreeExpansionListener(
            object : TreeExpansionListener {
                override fun treeExpanded(event: TreeExpansionEvent) {
                    persistExpanded(event, true)
                    trackComponentExpanded(event, true)
                    loadComponentMethods(event.path)
                }

                override fun treeCollapsed(event: TreeExpansionEvent) {
                    persistExpanded(event, false)
                    trackComponentExpanded(event, false)
                }
            }
        )
        service.addListener(serviceListener)
        // 索引期间不发起 PSI 解析（导航建模会直接返回 null），索引就绪后再补解析
        project.messageBus.connect(this).subscribe(
            DumbService.DUMB_MODE,
            object : DumbService.DumbModeListener {
                override fun enteredDumbMode() {
                    updateLoadingUi()
                }

                override fun exitDumbMode() {
                    if (disposed) {
                        return
                    }
                    val action = {
                        if (!disposed) {
                            // 丢弃索引期间缓存的解析失败结果，重新解析后回填
                            resolvedClasses.entries.removeAll { it.value == null }
                            refreshTree()
                        }
                    }
                    val application = ApplicationManager.getApplication()
                    if (application.isDispatchThread) {
                        action()
                    } else {
                        application.invokeLater(action)
                    }
                }
            }
        )
        reload()
    }

    /** 页签切换到收藏页时调用：订阅已保证实时刷新，这里再兜底一次选中态。 */
    fun onShown() {
        reload()
        tree.requestFocusInWindow()
    }

    /** 当前选中的接口；选中的是收藏夹或空提示时返回 null。 */
    fun selectedFavorite(): LuckyFavoriteItem? = when (val data = selectedData()) {
        is ItemNode -> data.item
        // 组件展开后的方法行同样响应标题栏 Jump to Source
        is ComponentMethodNode -> data.favorite
        else -> null
    }

    /** 标题栏 Jump to Source：跳转到当前选中接口的源码。 */
    fun jumpToSourceSelected() {
        selectedFavorite()?.let(onJumpToSource)
    }

    /** 新增收藏后定位到对应收藏夹/接口，给用户明确的落点。 */
    fun revealItem(folderId: String, itemKey: String?) {
        // 先清搜索词、已固化条件与文件夹过滤再整体刷新：新增/移动的目标行不能被隐藏
        if (searchField.queries.isNotEmpty() || searchField.text.isNotEmpty()) {
            query = ""
            activeQueries = emptyList()
            searchField.clearAll()
        }
        if (folderFilter.isActive) {
            folderFilter = FavoriteFolderFilter.EMPTY
            refreshFilterButton()
            refreshFilterChips()
        }
        reload()
        val folderNode = allFolderNodes().firstOrNull {
            (it.userObject as? FolderNode)?.folder?.id == folderId
        } ?: return
        tree.expandPath(TreePath(folderNode.path))
        if (itemKey == null) {
            tree.selectionPath = TreePath(folderNode.path)
            tree.scrollPathToVisible(TreePath(folderNode.path))
            return
        }
        for (index in 0 until folderNode.childCount) {
            val child = folderNode.getChildAt(index) as? DefaultMutableTreeNode ?: continue
            val data = child.userObject as? ItemNode ?: continue
            if (data.item.key == itemKey) {
                tree.selectionPath = TreePath(child.path)
                tree.scrollPathToVisible(TreePath(child.path))
                return
            }
        }
        tree.selectionPath = TreePath(folderNode.path)
    }

    override fun dispose() {
        if (disposed) {
            return
        }
        disposed = true
        service.removeListener(serviceListener)
    }

    // ---------------------------------------------------------------------------------------------
    // 树构建
    // ---------------------------------------------------------------------------------------------

    private fun reloadFromService() {
        if (disposed) {
            return
        }
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) {
            reload()
        } else {
            application.invokeLater { if (!disposed) reload() }
        }
    }

    private fun reload() {
        if (disposed) {
            return
        }
        // 收藏数据变化会影响行首槽宽（最长标签、最宽方法图标），需要重算
        itemRowSlotsCache = null
        // 类声明可能已变化（重命名、注解修改）：重建后重新解析导航详情
        resolvedClasses.clear()
        refreshTree()
    }

    /** 搜索词或已固化条件变化：按当前查询重建树；已解析的组件详情直接复用。 */
    private fun updateQuery() {
        if (disposed) {
            return
        }
        val next = searchField.text.trim()
        val nextQueries = searchField.queries
        if (next == query && nextQueries == activeQueries) {
            return
        }
        query = next
        activeQueries = nextQueries
        refreshTree()
    }

    /**
     * 重建收藏树并补齐导航详情。
     *
     * 数据变化（[reload]）会先清空解析结果；搜索词或过滤变化保留已解析结果，
     * 只对尚未解析的类发起解析：搜索态解析整个收藏夹（注释匹配需要），
     * 无搜索时解析当前可见行。
     */
    private fun refreshTree() {
        rebuildTree()
        applyResolvedRows()
        restoreComponentExpansion()
        resolveFavoriteRows()
        // 重建会恢复选中态，工具栏按钮跟随恢复后的选中行
        syncToolbarState()
    }

    /**
     * 按当前搜索词与文件夹过滤条件重建树。
     *
     * 文件夹自身命中（名称、颜色、图标）时展示整个文件夹；接口命中（名称、
     * 组件名、路径、签名、标签或注释预览）时只保留命中的接口，并保留其祖先
     * 收藏夹。多级搜索时祖先收藏夹消费命中的条件，剩余条件继续向下传递；
     * 搜索态展开全部收藏夹，仍有剩余条件需要由组件方法满足时只展示命中的
     * 方法并自动展开组件行，与导航栏一致。文件夹过滤条件与搜索为 AND 关系：
     * 只有命中过滤的文件夹展示收藏项，未命中但有可见后代的文件夹仅作为路径
     * 节点保留；过滤激活时展开全部收藏夹。
     */
    private fun rebuildTree() {
        val selected = selectedKey()
        rebuilding = true
        try {
            root.removeAllChildren()
            val folders = service.folders()
            if (folders.isEmpty()) {
                root.add(DefaultMutableTreeNode(EmptyNode))
            } else {
                var matched = false
                folders.forEach { folder ->
                    if (addFilteredFolderNode(root, folder)) {
                        matched = true
                    }
                }
                if (!matched) {
                    root.add(DefaultMutableTreeNode(MessageNode(noMatchMessage())))
                }
            }
            model.reload()
            allFolderNodes().forEach { node ->
                val folder = (node.userObject as? FolderNode)?.folder ?: return@forEach
                // 搜索或过滤时展开全部收藏夹；重建期间的展开不写回持久化状态
                if ((activeQueries.isNotEmpty() || folderFilter.isActive || folder.expanded) &&
                    node.childCount > 0
                ) {
                    tree.expandPath(TreePath(node.path))
                }
            }
            // 组件内部方法命中时自动展开组件行；命中原因（方法名/注释）因此可见。
            // 展开发生在重建期间，不会记录为用户手动展开状态
            forEachItemNode { node, data ->
                if (!data.item.isComponent || data.searchQueries.isEmpty()) {
                    return@forEachItemNode
                }
                val details = resolvedClasses[data.item.className] ?: return@forEachItemNode
                if (FavoriteSearch.shouldExpandComponent(data.item, details, data.searchQueries)) {
                    tree.expandPath(TreePath(node.path))
                }
            }
            restoreSelection(selected)
        } finally {
            rebuilding = false
        }
    }

    /** 没有任何可见收藏夹时的提示文案：区分搜索、过滤与组合条件。 */
    private fun noMatchMessage(): String = when {
        activeQueries.isNotEmpty() && folderFilter.isActive ->
            "No favorites match the current search and filter"
        activeQueries.isNotEmpty() ->
            "No favorites match \"${activeQueries.joinToString(" ")}\""
        else -> "No folders match the filter"
    }

    /**
     * 添加一个收藏夹节点，返回该收藏夹是否有可见内容。
     *
     * [remaining] 是还需要在子树中满足的搜索条件：收藏夹自身命中的条件先被
     * 消费，剩余条件继续交给子收藏夹或收藏项；没有剩余条件时整棵子树原样展示。
     * 过滤条件与搜索为 AND 关系：仅当收藏夹自身命中过滤时才展示其收藏项，
     * 未命中过滤的收藏夹只有在后代可见时作为路径节点保留。
     */
    private fun addFilteredFolderNode(
        parent: DefaultMutableTreeNode,
        folder: LuckyFavoriteFolder,
        remaining: List<String> = activeQueries
    ): Boolean {
        val rest = FavoriteSearch.remainingConditions(remaining, FavoriteSearch.folderTexts(folder))
        val folderNode = DefaultMutableTreeNode(FolderNode(folder))
        folder.folders.forEach { child ->
            addFilteredFolderNode(folderNode, child, rest)
        }
        val selfMatches = folderFilter.matches(folder)
        if (selfMatches) {
            folder.items.forEach { item ->
                if (FavoriteSearch.matchesItem(item, resolvedClasses[item.className], rest)) {
                    folderNode.add(newItemNode(folder.id, item, rest))
                }
            }
        }
        // 自身命中过滤且条件已全部满足时即使为空也保留，便于直接看到并编辑该收藏夹；
        // 自身未命中过滤的收藏夹仅在有可见后代时作为路径节点保留
        val visible = if (selfMatches) {
            rest.isEmpty() || folderNode.childCount > 0
        } else {
            folderNode.childCount > 0
        }
        if (visible) {
            parent.add(folderNode)
            return true
        }
        return false
    }

    /** 收藏项节点；组件收藏先放方法加载占位，展开时再填充。 */
    private fun newItemNode(
        folderId: String,
        item: LuckyFavoriteItem,
        searchQueries: List<String>
    ): DefaultMutableTreeNode {
        val itemNode = DefaultMutableTreeNode(ItemNode(folderId, item, searchQueries))
        if (item.isComponent) {
            itemNode.add(DefaultMutableTreeNode(MethodsLoadingNode))
        }
        return itemNode
    }

    /** 根级收藏夹节点；测试与“没有收藏夹”判断使用。 */
    private fun folderNodes(): List<DefaultMutableTreeNode> =
        (0 until root.childCount).mapNotNull { root.getChildAt(it) as? DefaultMutableTreeNode }

    /** 递归收集全部收藏夹节点（含子收藏夹）。 */
    private fun allFolderNodes(): List<DefaultMutableTreeNode> {
        val result = ArrayList<DefaultMutableTreeNode>()
        fun collect(parent: DefaultMutableTreeNode) {
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                if (child.userObject is FolderNode) {
                    result += child
                    collect(child)
                }
            }
        }
        collect(root)
        return result
    }

    private fun selectedNode(): DefaultMutableTreeNode? =
        tree.selectionPath?.lastPathComponent as? DefaultMutableTreeNode

    private fun selectedData(): FavoriteNode? = selectedNode()?.userObject as? FavoriteNode

    /** 当前选中的收藏夹；选中接口或提示行时返回 null（新建落回根级）。 */
    private fun selectedFolder(): LuckyFavoriteFolder? = (selectedData() as? FolderNode)?.folder

    private fun selectedKey(): String? = selectedNode()?.let(::keyOf)

    private fun keyOf(node: DefaultMutableTreeNode): String? = when (val data = node.userObject) {
        is FolderNode -> "folder:${data.folder.id}"
        is ItemNode -> "item:${data.folderId}:${data.item.key}"
        else -> null
    }

    /** 收藏项行首图标：组件用组件图标，接口用 HTTP 方法图标。 */
    private fun itemIconOf(item: LuckyFavoriteItem): Icon =
        if (item.isComponent) {
            ComponentIconResolver.icon() ?: AllIcons.Nodes.Class
        } else {
            LuckyIcons.httpMethod(item.httpMethod) ?: AllIcons.Nodes.Method
        }

    /** 方法行图标：非 HTTP 方法用平台方法图标，HTTP 方法用请求方法图标（与导航栏一致）。 */
    private fun methodIconOf(api: LuckyItemNode.Api): Icon =
        if (api.signature != null) {
            AllIcons.Nodes.Method
        } else {
            LuckyIcons.httpMethod(api.httpMethod) ?: AllIcons.Nodes.Method
        }

    private fun restoreSelection(key: String?) {
        if (key == null) {
            return
        }
        val node = findNode(key) ?: return
        tree.selectionPath = TreePath(node.path)
        tree.scrollPathToVisible(TreePath(node.path))
    }

    private fun findNode(key: String): DefaultMutableTreeNode? {
        for (folderNode in allFolderNodes()) {
            if (keyOf(folderNode) == key) {
                return folderNode
            }
            for (index in 0 until folderNode.childCount) {
                val child = folderNode.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                if (keyOf(child) == key) {
                    return child
                }
            }
        }
        return null
    }

    private fun persistExpanded(event: TreeExpansionEvent, expanded: Boolean) {
        if (rebuilding || disposed) {
            return
        }
        val data = (event.path.lastPathComponent as? DefaultMutableTreeNode)?.userObject
        if (data is FolderNode) {
            service.setFolderExpanded(data.folder.id, expanded)
        }
    }

    /**
     * 组件收藏展开：把后台解析出的接口方法填充为子行。
     *
     * 导航节点来自 [resolveFavoriteRows] 的统一后台解析，这里只做 EDT 上的
     * 节点填充；解析尚未完成时直接返回，完成后 [applyResolvedRows] 会回填
     * 已展开的行。
     */
    private fun loadComponentMethods(path: TreePath) {
        if (disposed || rebuilding) {
            return
        }
        val node = path.lastPathComponent as? DefaultMutableTreeNode ?: return
        val data = node.userObject as? ItemNode ?: return
        if (!data.item.isComponent) {
            return
        }
        // 只有占位行需要填充；已加载的方法列表在折叠后保留，再次展开不再读取 PSI
        val placeholder = node.getChildAt(0) as? DefaultMutableTreeNode ?: return
        if (placeholder.userObject !== MethodsLoadingNode) {
            return
        }
        if (!resolvedClasses.containsKey(data.item.className)) {
            return
        }
        populateComponentMethods(node, data)
    }

    /** 用解析结果填充组件收藏的方法子行；类无法解析时显示提示行。 */
    private fun populateComponentMethods(node: DefaultMutableTreeNode, data: ItemNode) {
        val component = data.component
        if (component == null) {
            val expanded = tree.isExpanded(TreePath(node.path))
            node.removeAllChildren()
            node.add(DefaultMutableTreeNode(MessageNode("Cannot load this component.")))
            model.nodeStructureChanged(node)
            if (expanded) {
                tree.expandPath(TreePath(node.path))
            }
            return
        }
        val details = resolvedClasses[data.item.className]
        val allMethods = details?.methods.orEmpty()
        // 搜索态下只保留同时覆盖剩余条件的方法；条件已全部被祖先或组件行
        // 消费时展示完整方法清单
        val methods = if (data.searchQueries.isEmpty()) {
            allMethods
        } else {
            FavoriteSearch.matchedComponentMethods(data.item, details, data.searchQueries)
        }
        val expanded = tree.isExpanded(TreePath(node.path))
        node.removeAllChildren()
        when {
            methods.isNotEmpty() -> methods.forEach { method ->
                node.add(
                    DefaultMutableTreeNode(
                        ComponentMethodNode(method.api, methodFavorite(method, data.item))
                    )
                )
            }

            allMethods.isEmpty() -> node.add(DefaultMutableTreeNode(MessageNode("No APIs found")))
            else -> node.add(DefaultMutableTreeNode(MessageNode("No matching APIs")))
        }
        model.nodeStructureChanged(node)
        // 填充期间用户折叠了行时不强行重新展开
        if (expanded) {
            tree.expandPath(TreePath(node.path))
        }
    }

    /**
     * 重建树后统一解析收藏项对应的导航详情。
     *
     * 组件收藏需要 baseUrl 与类注释、接口收藏需要富文本 path 与方法注释，
     * 这些信息只能从导航建模取；解析在后台 ReadAction 中按类去重执行，
     * 结果回到 EDT 后按 className 回填当前树中的行。
     */
    private fun resolveFavoriteRows() {
        if (disposed) {
            return
        }
        if (DumbService.isDumb(project)) {
            updateLoadingUi()
            return
        }
        val pending = LinkedHashSet<String>()
        // 搜索需要匹配注释：解析收藏夹里的全部类，而不只是过滤后可见的行；
        // 无搜索时按当前树解析，被隐藏的类等真正展示时再解析
        val items = if (activeQueries.isEmpty()) {
            val visible = ArrayList<LuckyFavoriteItem>()
            forEachItemNode { _, data -> visible += data.item }
            visible
        } else {
            allFavoriteItems(service.folders())
        }
        items.forEach { item ->
            val className = item.className
            if (className.isNotBlank() &&
                !resolvedClasses.containsKey(className) &&
                loadingClasses.add(className)
            ) {
                pending += className
            }
        }
        updateLoadingUi()
        if (pending.isEmpty()) {
            applyResolvedRows()
            return
        }
        ReadAction.nonBlocking<Map<String, FavoriteComponentDetails?>> {
            pending.associateWith { className ->
                runCatching { resolveFavoriteComponent(project, className) }
                    .onFailure {
                        // 取消信号必须继续向上传播，不能当成解析失败吞掉
                        if (it is ProcessCanceledException) {
                            throw it
                        }
                    }
                    .getOrNull()
            }
        }.finishOnUiThread(ModalityState.nonModal()) { details ->
            loadingClasses.removeAll(pending)
            details.forEach { (className, detail) -> resolvedClasses[className] = detail }
            // 注释只能从导航详情里读到：搜索态下解析完成要重新过滤一次，
            // 只有注释命中的收藏项才会出现（此时候选集已全部解析过，不会循环）
            if (activeQueries.isNotEmpty() && !disposed) {
                refreshTree()
            } else {
                applyResolvedRows()
            }
            updateLoadingUi()
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 刷新顶部加载提示条：索引重建优先，其次展示组件详情的后台解析进度。 */
    private fun updateLoadingUi() {
        if (disposed) {
            return
        }
        val text = when {
            DumbService.isDumb(project) ->
                "Indexing in progress. The view will refresh automatically…"

            loadingClasses.isNotEmpty() -> "Loading favorite details…"
            else -> null
        }
        loadingHint.text = text.orEmpty()
        val visible = text != null
        if (loadingHint.isVisible != visible) {
            loadingHint.isVisible = visible
            loadingHint.parent?.revalidate()
            loadingHint.parent?.repaint()
        }
    }

    /** 把解析结果回填到当前树中的组件行、接口行与展开中的方法子行。 */
    private fun applyResolvedRows() {
        if (disposed) {
            return
        }
        forEachItemNode { node, data ->
            val details = resolvedClasses[data.item.className]
            if (data.item.isComponent) {
                if (details == null) {
                    return@forEachItemNode
                }
                data.component = details.component
                model.nodeChanged(node)
                // 已展开的行直接填充方法；未展开的行保留占位，展开时再填充
                val path = TreePath(node.path)
                if (tree.isExpanded(path)) {
                    val placeholder = node.getChildAt(0) as? DefaultMutableTreeNode
                    if (placeholder?.userObject === MethodsLoadingNode) {
                        populateComponentMethods(node, data)
                    }
                }
            } else {
                val method = details?.methodOf(data.item)
                if (method != null && data.method !== method) {
                    data.method = method
                    model.nodeChanged(node)
                }
            }
        }
    }

    /** 遍历所有收藏项节点（含子收藏夹下的收藏项）。 */
    private fun forEachItemNode(action: (DefaultMutableTreeNode, ItemNode) -> Unit) {
        fun collect(parent: DefaultMutableTreeNode) {
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                val data = child.userObject
                if (data is ItemNode) {
                    action(child, data)
                } else {
                    collect(child)
                }
            }
        }
        collect(root)
    }

    /** 方法子行的收藏项：与普通接口收藏完全同构，双击与跳转复用同一套反查。 */
    private fun methodFavorite(
        method: FavoriteComponentMethod,
        component: LuckyFavoriteItem
    ): LuckyFavoriteItem = LuckyFavoriteItem(
        className = component.className,
        methodName = method.api.name,
        parameterTypes = method.parameterTypes,
        moduleName = component.moduleName,
        componentTitle = component.componentTitle,
        httpMethod = method.api.httpMethod,
        path = method.api.subtitle,
        signature = method.api.signature,
        addedAt = component.addedAt,
        // Bean 组件展开的方法子行继承单例名，打开调试不丢 bean 模式
        beanName = component.beanName
    )

    /** 方法子行：HTTP 方法打开调试页，非 HTTP 方法直接跳转源码。 */
    private fun openMethodNode(node: ComponentMethodNode) {
        if (node.favorite.httpMethod != null) {
            onOpenItem(node.favorite)
        } else {
            onJumpToSource(node.favorite)
        }
    }

    /** 记录组件收藏行的展开状态；重建树期间的事件不代表用户操作，忽略。 */
    private fun trackComponentExpanded(event: TreeExpansionEvent, expanded: Boolean) {
        if (rebuilding || disposed) {
            return
        }
        val data = (event.path.lastPathComponent as? DefaultMutableTreeNode)?.userObject
        val item = (data as? ItemNode)?.takeIf { it.item.isComponent } ?: return
        val key = "${item.folderId}:${item.item.key}"
        if (expanded) {
            expandedComponents += key
        } else {
            expandedComponents -= key
        }
    }

    /** 重建后恢复组件收藏的展开状态；不存在的收藏夹/收藏项自动丢弃。 */
    private fun restoreComponentExpansion() {
        if (disposed || expandedComponents.isEmpty()) {
            return
        }
        val keys = expandedComponents.toList()
        for (key in keys) {
            val node = findNode("item:$key")
            if (node == null) {
                expandedComponents -= key
                continue
            }
            tree.expandPath(TreePath(node.path))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 交互
    // ---------------------------------------------------------------------------------------------

    private fun installMouseHandler() {
        tree.addMouseListener(
            object : MouseAdapter() {
                override fun mousePressed(event: MouseEvent) = maybeShowPopup(event)

                override fun mouseReleased(event: MouseEvent) = maybeShowPopup(event)

                override fun mouseClicked(event: MouseEvent) {
                    if (!SwingUtilities.isLeftMouseButton(event)) {
                        return
                    }
                    val node = nodeAt(event.point) ?: return
                    // 行内富文本热区优先：注释预览与 `${...}` 折叠片段单击切换
                    if (handleRichTextClick(node, event)) {
                        return
                    }
                    if (event.clickCount != 2) {
                        return
                    }
                    when (val data = node.userObject) {
                        // 组件收藏没有调试页，双击直接跳转组件源码
                        is ItemNode -> if (data.item.isComponent) {
                            onJumpToSource(data.item)
                        } else {
                            onOpenItem(data.item)
                        }

                        is ComponentMethodNode -> openMethodNode(data)
                        is FolderNode -> toggleExpanded(node)
                        else -> Unit
                    }
                }
            }
        )
    }

    private fun installKeyboardHandler() {
        tree.addKeyListener(
            object : KeyAdapter() {
                override fun keyPressed(event: KeyEvent) {
                    when (event.keyCode) {
                        KeyEvent.VK_ENTER -> activateSelection()
                        KeyEvent.VK_DELETE, KeyEvent.VK_BACK_SPACE -> deleteSelection()
                        KeyEvent.VK_F2 -> (selectedData() as? FolderNode)?.let { renameFolder(it.folder) }
                        else -> Unit
                    }
                }
            }
        )
    }

    /**
     * 工具栏按钮跟随选区：
     *
     * - 加号：选中收藏夹时在该文件夹内新建子收藏夹，否则建在根级；
     * - 减号：选区里有收藏夹或收藏项时可用（多选时批量删除/移除），其它行不可用。
     */
    private fun syncToolbarState() {
        val data = selectedData()
        newFolderButton.toolTipText = if (data is FolderNode) {
            "New Subfolder in \"${data.folder.name}\""
        } else {
            "New Folder"
        }
        val removals = selectedRemovals()
        deleteButton.isEnabled = !removals.isEmpty
        deleteButton.toolTipText = deleteTooltip(removals)
    }

    /** - 按钮悬停说明：单选沿用具体文案，多选汇总收藏夹与收藏项数量。 */
    private fun deleteTooltip(removals: RemovalSelection): String {
        val folders = removals.folders
        val items = removals.items
        if (folders.isEmpty() && items.isEmpty()) {
            return "Delete Folder or Remove Favorite"
        }
        if (folders.size + items.size == 1) {
            if (folders.size == 1) {
                return "Delete Folder"
            }
            return if (items.single().item.isComponent) "Remove Component" else "Remove API"
        }
        val parts = ArrayList<String>(2)
        if (folders.isNotEmpty()) {
            parts += "Delete ${folders.size} Folder${pluralSuffix(folders.size)}"
        }
        if (items.isNotEmpty()) {
            parts += "Remove ${items.size} Favorite${pluralSuffix(items.size)}"
        }
        return parts.joinToString(" and ")
    }

    private fun pluralSuffix(count: Int): String = if (count == 1) "" else "s"

    /** 文件夹过滤条件变化：同步按钮、输入框过滤胶囊并按当前搜索与过滤重建树。 */
    private fun updateFolderFilter(next: FavoriteFolderFilter) {
        if (disposed || next == folderFilter) {
            return
        }
        folderFilter = next
        refreshFilterButton()
        refreshFilterChips()
        refreshTree()
    }

    /** 过滤按钮的悬停提示与激活高亮跟随当前过滤条件。 */
    private fun refreshFilterButton() {
        filterButton.toolTipText =
            if (folderFilter.isActive) FILTER_ACTIVE_TOOLTIP else FILTER_INACTIVE_TOOLTIP
        filterButton.repaint()
    }

    /**
     * 在搜索输入框内显示过滤条件摘要胶囊。
     *
     * 颜色与图标各自成囊：颜色胶囊按选择顺序绘制小色点，图标胶囊绘制文件夹
     * 图标摘要；胶囊右侧的关闭按钮只清空对应维度。两个维度都未选时不显示胶囊。
     */
    private fun refreshFilterChips() {
        val colors = folderFilter.selectedColors
        val icons = folderFilter.selectedIcons
        val chips = ArrayList<JComponent>(2)
        if (colors.isNotEmpty()) {
            val labels = FavoriteFolderFilterOptions.colors(service.folders())
                .associate { it.key to it.label }
            val tooltip = "Colors: " + colors.joinToString(", ") { key ->
                labels[key] ?: if (key == FavoriteFolderFilter.DEFAULT_COLOR) "Default" else key
            }
            chips += FilterSummaryChip(
                icon = favoriteFilterColorSummaryIcon(colors),
                tooltip = tooltip,
                removeTooltip = "Clear Color Filter",
                onRemove = { updateFolderFilter(folderFilter.clearColors()) },
                onEdit = { showFilterPopup() }
            )
        }
        if (icons.isNotEmpty()) {
            val labels = FavoriteFolderIcons.options.toMap()
            val tooltip = "Icons: " + icons.joinToString(", ") { key -> labels[key] ?: key }
            chips += FilterSummaryChip(
                icon = favoriteFilterIconSummaryIcon(icons),
                tooltip = tooltip,
                removeTooltip = "Clear Icon Filter",
                onRemove = { updateFolderFilter(folderFilter.clearIcons()) },
                onEdit = { showFilterPopup() }
            )
        }
        searchField.setFilterChips(chips)
    }

    /** 点击过滤图标：弹出按文件夹颜色与图标多选的过滤面板。 */
    private fun showFilterPopup() {
        if (disposed) {
            return
        }
        filterPopupOpen = true
        val content = FavoriteFolderFilterContent(
            folders = service.folders(),
            initial = folderFilter,
            onChange = { next -> updateFolderFilter(next) }
        )
        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(content.component, content.component)
            .setTitle("Filter Folders")
            .setRequestFocus(true)
            .setCancelOnClickOutside(true)
            .setResizable(false)
            .setMovable(false)
            .addListener(object : JBPopupListener {
                override fun onClosed(event: LightweightWindowEvent) {
                    filterPopupOpen = false
                }
            })
            .createPopup()
        popup.showUnderneathOf(searchField)
    }

    /** 点击放大镜：隐藏图标、展开输入框并聚焦。 */
    private fun expandSearch() {
        if (searchField.isVisible) {
            return
        }
        searchButton.isVisible = false
        searchField.isVisible = true
        iconBar.revalidate()
        searchArea.revalidate()
        searchArea.repaint()
        // 展开发生在按钮点击中，等布局完成后再聚焦输入框
        SwingUtilities.invokeLater { if (!disposed) searchField.requestFocusInWindow() }
    }

    /** 收起搜索：清空搜索词与文件夹过滤条件，并恢复成放大镜图标。 */
    private fun collapseSearch() {
        if (!searchField.isVisible) {
            return
        }
        searchField.clearAll()
        if (folderFilter.isActive) {
            folderFilter = FavoriteFolderFilter.EMPTY
            refreshFilterButton()
            refreshFilterChips()
            refreshTree()
        }
        searchField.isVisible = false
        searchButton.isVisible = true
        iconBar.revalidate()
        searchArea.revalidate()
        searchArea.repaint()
    }

    // ---------------------------------------------------------------------------------------------
    // 拖动移动
    // ---------------------------------------------------------------------------------------------

    /**
     * 树内拖动：按住收藏夹/接口拖到目标行，支持 Ctrl/Shift 多选后整组移动。
     *
     * - 收藏夹 → 收藏夹内容（成为子收藏夹）；拖到空白处移回根级；
     * - 接口 → 收藏夹内容；拖到接口上时插入到该接口的位置，可跨收藏夹或排序。
     *
     * 拖动的目标与来源都用节点快照判断；移动写回服务后由监听器统一重建。
     */
    private inner class FavoriteTransferHandler : TransferHandler() {

        override fun getSourceActions(component: JComponent?): Int = MOVE

        override fun createTransferable(component: JComponent?): Transferable? {
            val payload = buildDragPayload() ?: return null
            dragPayload = payload
            return object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> =
                    arrayOf(FAVORITE_DRAG_FLAVOR)

                override fun isDataFlavorSupported(flavor: DataFlavor): Boolean =
                    flavor == FAVORITE_DRAG_FLAVOR

                override fun getTransferData(flavor: DataFlavor): Any = payload
            }
        }

        override fun canImport(support: TransferSupport): Boolean {
            if (!support.isDrop || support.component !== tree) {
                return false
            }
            val payload = dragPayload ?: return false
            val target = dropTarget(support)
            val valid = when {
                // 收藏夹不能拖进自身或后代；多选时只要有一个可移动就允许；
                // 拖到空白处视为移回根级，组件展开出的方法行不能作为落点
                payload.folderIds.isNotEmpty() ->
                    (target == null || target.userObject is FolderNode || target.userObject is ItemNode) &&
                        payload.folderIds.any { folderId ->
                            target == null || !isSameOrDescendant(target, folderId)
                        }

                payload.items.isNotEmpty() ->
                    target?.userObject is FolderNode || target?.userObject is ItemNode

                else -> false
            }
            updateDropHighlight(if (valid) target else null)
            return valid
        }

        override fun importData(support: TransferSupport): Boolean {
            val payload = dragPayload ?: return false
            val target = dropTarget(support)
            val moved = if (payload.folderIds.isNotEmpty()) {
                dropFolders(payload.folderIds, target)
            } else {
                dropItems(payload.items, target)
            }
            dragPayload = null
            updateDropHighlight(null)
            return moved
        }

        override fun exportDone(source: JComponent?, data: Transferable?, action: Int) {
            dragPayload = null
            updateDropHighlight(null)
        }
    }

    /** 从当前选中项构建拖动载荷；以主选中项的类型为准，只移动同类型节点。 */
    private fun buildDragPayload(): FavoriteDragPayload? {
        val lead = selectedNode() ?: return null
        val nodes = tree.selectionPaths.orEmpty()
            .mapNotNull { it.lastPathComponent as? DefaultMutableTreeNode }
        val payload = when (lead.userObject) {
            is FolderNode -> FavoriteDragPayload(folderIds = outerFolderIds(nodes))
            is ItemNode -> FavoriteDragPayload(
                items = nodes.mapNotNull { node ->
                    (node.userObject as? ItemNode)?.let {
                        FavoriteItemRef(it.folderId, it.item.key)
                    }
                }.distinctBy { it.folderId to it.itemKey }
            )

            else -> return null
        }
        return payload.takeUnless { it.isEmpty }
    }

    /** 多选收藏夹时去掉被另一个选中收藏夹包含的后代，父收藏夹移动时会带着它们。 */
    private fun outerFolderIds(nodes: List<DefaultMutableTreeNode>): List<String> {
        val folderNodes = nodes.filter { it.userObject is FolderNode }
        val selectedIds = folderNodes
            .mapNotNull { (it.userObject as? FolderNode)?.folder?.id }
            .toSet()
        return folderNodes.mapNotNull { node ->
            var parent = node.parent as? DefaultMutableTreeNode
            while (parent != null) {
                val data = parent.userObject
                if (data is FolderNode && data.folder.id in selectedIds) {
                    return@mapNotNull null
                }
                parent = parent.parent as? DefaultMutableTreeNode
            }
            (node.userObject as? FolderNode)?.folder?.id
        }
    }

    private fun dropTarget(support: TransferSupport): DefaultMutableTreeNode? =
        (support.dropLocation as? JTree.DropLocation)
            ?.path?.lastPathComponent as? DefaultMutableTreeNode

    private fun updateDropHighlight(target: DefaultMutableTreeNode?) {
        if (dropHighlightNode === target) {
            return
        }
        dropHighlightNode = target
        tree.repaint()
    }

    /** 批量移动收藏夹；拖进自身/后代的无效项跳过。 */
    private fun dropFolders(folderIds: List<String>, target: DefaultMutableTreeNode?): Boolean {
        val parentId = when (val data = target?.userObject) {
            null -> null
            is FolderNode -> data.folder.id
            is ItemNode -> data.folderId
            else -> return false
        }
        val movable = folderIds.filter { folderId ->
            target == null || !isSameOrDescendant(target, folderId)
        }
        if (movable.isEmpty()) {
            return false
        }
        if (parentId != null) {
            service.setFolderExpanded(parentId, true)
        }
        val moved = service.moveFolders(movable, parentId)
        if (moved) {
            revealItem(movable.last(), null)
        }
        return moved
    }

    /** 批量移动接口；拖到收藏夹追加到末尾，拖到接口则插入到该接口位置。 */
    private fun dropItems(items: List<FavoriteItemRef>, target: DefaultMutableTreeNode?): Boolean {
        if (items.isEmpty()) {
            return false
        }
        val node = target ?: return false
        val (folderId, index) = when (val data = node.userObject) {
            is FolderNode -> data.folder.id to null
            is ItemNode -> data.folderId to itemIndexInFolder(node)
            else -> return false
        }
        service.setFolderExpanded(folderId, true)
        val moved = service.moveItems(items, folderId, index)
        if (moved) {
            revealItem(folderId, items.last().itemKey)
        }
        return moved
    }

    /** 节点在所属收藏夹 items 中的下标（子收藏夹排在前面）。 */
    private fun itemIndexInFolder(node: DefaultMutableTreeNode): Int? {
        val parent = node.parent as? DefaultMutableTreeNode ?: return null
        val index = parent.getIndex(node)
        var folderCount = 0
        for (childIndex in 0 until parent.childCount) {
            val child = parent.getChildAt(childIndex) as? DefaultMutableTreeNode ?: continue
            if (child.userObject is FolderNode) {
                folderCount++
            }
        }
        return (index - folderCount).coerceAtLeast(0)
    }

    /** [node] 是否为 [folderId] 对应收藏夹本身或其后代。 */
    private fun isSameOrDescendant(node: DefaultMutableTreeNode, folderId: String): Boolean {
        var current: DefaultMutableTreeNode? = node
        while (current != null) {
            val data = current.userObject
            if (data is FolderNode && data.folder.id == folderId) {
                return true
            }
            current = current.parent as? DefaultMutableTreeNode
        }
        return false
    }

    private fun nodeAt(point: Point): DefaultMutableTreeNode? =
        tree.getPathForLocation(point.x, point.y)?.lastPathComponent as? DefaultMutableTreeNode

    private fun toggleExpanded(node: DefaultMutableTreeNode) {
        val path = TreePath(node.path)
        if (tree.isExpanded(path)) {
            tree.collapsePath(path)
        } else {
            tree.expandPath(path)
        }
    }

    /**
     * 行内富文本的单击处理：注释预览/`#` 与 `${...}` 折叠片段的切换。
     *
     * 渲染器不公开片段坐标，这里按被点击行配置一次渲染器，再用片段 tag
     * 命中判断；返回 true 表示点击已被行内元素消费。
     */
    private fun handleRichTextClick(node: DefaultMutableTreeNode, event: MouseEvent): Boolean {
        val path = TreePath(node.path)
        val bounds = tree.getPathBounds(path) ?: return false
        if (event.y < bounds.y || event.y >= bounds.y + bounds.height) {
            return false
        }
        val row = tree.getRowForPath(path)
        if (row < 0) {
            return false
        }
        renderer.getTreeCellRendererComponent(
            tree,
            node,
            tree.isRowSelected(row),
            tree.isExpanded(path),
            node.isLeaf,
            row,
            true
        )
        val xInRow = event.x - bounds.x
        if (renderer.isCommentAt(xInRow)) {
            // 注释热区没有其它点击语义：每次点击都切换
            toggleComment(node)
            return true
        }
        val fold = renderer.segmentAt(xInRow)?.fold ?: return false
        if (event.clickCount == 1) {
            if (!expandedFolds.remove(fold.id)) {
                expandedFolds += fold.id
            }
            model.nodeChanged(node)
        }
        return true
    }

    /** 行关联的注释；组件行用类注释，方法行用方法注释。 */
    private fun commentOf(node: DefaultMutableTreeNode): LuckyComment? =
        when (val data = node.userObject) {
            is ItemNode -> data.component?.comment ?: data.method?.api?.comment
            is ComponentMethodNode -> data.api.comment
            else -> null
        }

    /** 单击注释开关：默认展开显示定长预览，折叠后只显示 `#`。 */
    private fun toggleComment(node: DefaultMutableTreeNode) {
        val comment = commentOf(node) ?: return
        if (!collapsedComments.remove(comment.key)) {
            collapsedComments += comment.key
        }
        model.nodeChanged(node)
    }

    private fun activateSelection() {
        when (val data = selectedData()) {
            is ItemNode -> if (data.item.isComponent) {
                onJumpToSource(data.item)
            } else {
                onOpenItem(data.item)
            }

            is ComponentMethodNode -> openMethodNode(data)
            is FolderNode -> selectedNode()?.let(::toggleExpanded)
            else -> Unit
        }
    }

    /** 当前选区内所有节点（多选时包含全部选中的行）。 */
    private fun selectedNodes(): List<DefaultMutableTreeNode> =
        tree.selectionPaths.orEmpty()
            .mapNotNull { it.lastPathComponent as? DefaultMutableTreeNode }

    /**
     * 收集当前选区里可移除的目标。
     *
     * 收藏夹只保留外层（同时选中父收藏夹与子收藏夹时，子收藏夹随父一起删除）；
     * 位于选中收藏夹内的收藏项随收藏夹一起删除，不重复计入。组件展开出的方法行
     * 与提示行不参与移除。
     */
    private fun selectedRemovals(): RemovalSelection {
        val nodes = selectedNodes()
        if (nodes.isEmpty()) {
            return RemovalSelection(emptyList(), emptyList())
        }
        val folderNodes = nodes.filter { it.userObject is FolderNode }
        val outerIds = outerFolderIds(nodes).toSet()
        val folders = folderNodes
            .mapNotNull { (it.userObject as? FolderNode)?.folder }
            .filter { it.id in outerIds }
        val items = nodes.mapNotNull { node ->
            val data = node.userObject as? ItemNode ?: return@mapNotNull null
            if (isInsideAnyFolder(node, folderNodes)) null else data
        }.distinctBy { it.folderId to it.item.key }
        return RemovalSelection(folders, items)
    }

    /** [node] 的祖先里是否有当前选中的收藏夹行。 */
    private fun isInsideAnyFolder(
        node: DefaultMutableTreeNode,
        folderNodes: List<DefaultMutableTreeNode>
    ): Boolean {
        var parent = node.parent as? DefaultMutableTreeNode
        while (parent != null) {
            if (folderNodes.any { it === parent }) {
                return true
            }
            parent = parent.parent as? DefaultMutableTreeNode
        }
        return false
    }

    private fun deleteSelection() {
        deleteSelection(::confirmDeletion)
    }

    /**
     * 移除选区内的可移除目标。
     *
     * 收藏夹连同其中的子收藏夹/收藏项一起删除，需要确认；收藏项直接移除。
     * 多选时批量处理：收藏夹与收藏项分别一次写回，不逐条重建收藏树。
     */
    private fun deleteSelection(confirm: (String, String) -> Boolean) {
        val selection = selectedRemovals()
        if (selection.isEmpty) {
            return
        }
        if (selection.folders.isNotEmpty()) {
            val title = if (selection.folders.size == 1 && selection.items.isEmpty()) {
                "Delete Favorite Folder"
            } else {
                "Delete Favorites"
            }
            if (!confirm(deletionMessage(selection), title)) {
                return
            }
        }
        if (selection.folders.isNotEmpty()) {
            service.deleteFolders(selection.folders.map { it.id })
        }
        if (selection.items.isNotEmpty()) {
            service.removeItems(
                selection.items.map { FavoriteItemRef(it.folderId, it.item.key) }
            )
        }
    }

    private fun confirmDeletion(message: String, title: String): Boolean =
        Messages.showYesNoDialog(project, message, title, Messages.getWarningIcon()) == Messages.YES

    /** 删除确认框正文：汇总选中收藏夹及其内容，以及另外移除的收藏项。 */
    private fun deletionMessage(selection: RemovalSelection): String = buildString {
        val folders = selection.folders
        if (folders.size == 1) {
            append("Delete folder \"${folders.single().name}\"")
            appendContentDetails(folders, "its")
        } else {
            append("Delete ${folders.size} folders")
            appendContentDetails(folders, "their")
        }
        if (selection.items.isNotEmpty()) {
            append(" and remove ${selection.items.size} favorite(s) from other folders")
        }
        append("?")
    }

    /** 追加收藏夹包含的收藏项/子收藏夹数量；没有内容时不追加。 */
    private fun StringBuilder.appendContentDetails(
        folders: List<LuckyFavoriteFolder>,
        possessive: String
    ) {
        val items = folders.sumOf { totalItems(it) }
        val subfolders = folders.sumOf { totalFolders(it) }
        val details = ArrayList<String>()
        if (items > 0) {
            details += "$items favorite(s)"
        }
        if (subfolders > 0) {
            details += "$subfolders subfolder(s)"
        }
        if (details.isNotEmpty()) {
            append(" and ").append(possessive).append(" ").append(details.joinToString(" and "))
        }
    }

    /** 右键菜单移除入口文案：单选沿用原有文案，多选汇总选区类型与数量。 */
    private fun removalMenuLabel(removals: RemovalSelection): String {
        val folders = removals.folders
        val items = removals.items
        if (folders.isEmpty() && items.isEmpty()) {
            return "Delete Folder or Remove Favorite"
        }
        return when {
            folders.size == 1 && items.isEmpty() -> "Delete Folder"
            folders.isEmpty() && items.size == 1 -> "Remove from Favorites"
            items.isEmpty() -> "Delete ${folders.size} Folders"
            folders.isEmpty() -> "Remove ${items.size} Favorites"
            else -> "Delete ${folders.size} Folder${pluralSuffix(folders.size)} " +
                "and Remove ${items.size} Favorite${pluralSuffix(items.size)}"
        }
    }

    private fun maybeShowPopup(event: MouseEvent) {
        if (!event.isPopupTrigger) {
            return
        }
        val node = nodeAt(event.point)
        if (node == null) {
            // 空白处的右键也能新建根级收藏夹
            tree.selectionPath = null
            showEmptyMenu(event.x, event.y)
            return
        }
        // 右键点在已选中的行上时保留多选，移除/删除作用于整个选区；
        // 点在未选中的行上则回到单选该行
        val path = TreePath(node.path)
        if (!tree.selectionModel.isPathSelected(path)) {
            tree.selectionPath = path
        }
        when (val data = node.userObject) {
            is FolderNode -> showFolderMenu(data.folder, event.x, event.y)
            is ItemNode -> showItemMenu(data, event.x, event.y)
            is ComponentMethodNode -> showComponentMethodMenu(data, event.x, event.y)
            EmptyNode -> showEmptyMenu(event.x, event.y)
            else -> Unit
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 右键菜单：统一交给平台 ActionPopupMenu 渲染
    // ---------------------------------------------------------------------------------------------

    private fun showFolderMenu(folder: LuckyFavoriteFolder, x: Int, y: Int) {
        val group = DefaultActionGroup()
        // 收藏夹内的新建入口创建子收藏夹；根级收藏夹由工具栏按钮创建
        group.add(
            platformAction("New Folder...", AllIcons.General.Add) {
                createFolder(parent = folder)
            }
        )
        group.add(
            platformAction("Edit Folder...", AllIcons.Actions.Edit) { editFolder(folder) }
        )
        group.add(Separator.getInstance())
        group.add(folderMoveGroup(folder))
        group.add(Separator.getInstance())
        val removals = selectedRemovals()
        group.add(
            platformAction(removalMenuLabel(removals), AllIcons.Actions.GC) { deleteSelection() }
        )
        showPopup(group, x, y)
    }

    private fun showItemMenu(node: ItemNode, x: Int, y: Int) {
        val group = DefaultActionGroup()
        val tagLabel = if (node.item.tag == null) "Add Tag..." else "Edit Tag..."
        group.add(platformAction(tagLabel, AllIcons.Nodes.Tag) { editItemTag(node) })
        group.add(Separator.getInstance())
        // 组件收藏没有调试页，只提供跳转组件源码
        if (!node.item.isComponent) {
            group.add(platformAction("Open Debug", LuckyIcons.Send) { onOpenItem(node.item) })
        }
        group.add(platformAction("Jump to Source", AllIcons.General.Locate) { onJumpToSource(node.item) })
        group.add(Separator.getInstance())
        group.add(moveGroup(node))
        val removals = selectedRemovals()
        group.add(
            platformAction(removalMenuLabel(removals), AllIcons.Actions.GC) {
                deleteSelection()
            }
        )
        showPopup(group, x, y)
    }

    private fun showEmptyMenu(x: Int, y: Int) {
        val group = DefaultActionGroup()
        group.add(platformAction("New Folder...", AllIcons.General.Add) { createFolder() })
        showPopup(group, x, y)
    }

    /** 组件展开后的方法行菜单：打开调试页与跳转源码，不提供移动/移除。 */
    private fun showComponentMethodMenu(node: ComponentMethodNode, x: Int, y: Int) {
        val group = DefaultActionGroup()
        if (node.api.httpMethod != null) {
            group.add(platformAction("Open Debug", LuckyIcons.Send) { onOpenItem(node.favorite) })
        }
        group.add(
            platformAction("Jump to Source", AllIcons.General.Locate) { onJumpToSource(node.favorite) }
        )
        showPopup(group, x, y)
    }

    private fun showPopup(group: DefaultActionGroup, x: Int, y: Int) {
        ActionManager.getInstance()
            .createActionPopupMenu(FAVORITES_POPUP_PLACE, group)
            .component
            .show(tree, x, y)
    }

    /** 收藏项移动菜单：当前收藏夹置灰，其余收藏夹按真实层级级联。 */
    private fun moveGroup(node: ItemNode): DefaultActionGroup {
        val group = DefaultActionGroup("Move to Folder", true)
        val choices = addFolderChooser(
            parent = group,
            folders = service.folders(),
            selectable = { target -> target.id != node.folderId }
        ) { target ->
            service.setFolderExpanded(target.id, true)
            if (service.moveItem(node.folderId, target.id, node.item.key)) {
                revealItem(target.id, node.item.key)
            }
        }
        if (choices == 0) {
            group.add(platformAction("No Other Folders", enabled = false) {})
        }
        return group
    }

    /** 收藏夹移动菜单：排除自身、当前父级与后代，嵌套时可移回根级。 */
    private fun folderMoveGroup(folder: LuckyFavoriteFolder): DefaultActionGroup {
        val group = DefaultActionGroup("Move to Folder", true)
        val currentParent = service.parentIdOf(folder.id)
        var added = false
        if (currentParent != null) {
            group.add(
                platformAction("Root", AllIcons.Nodes.Folder) {
                    if (service.moveFolder(folder.id, null)) {
                        revealItem(folder.id, null)
                    }
                }
            )
            added = true
        }
        val choices = addFolderChooser(
            parent = group,
            folders = service.folders(),
            selectable = { true },
            excluded = { candidate ->
                candidate.id == currentParent || folder.findFolder(candidate.id) != null
            }
        ) { target ->
            service.setFolderExpanded(target.id, true)
            if (service.moveFolder(folder.id, target.id)) {
                revealItem(folder.id, null)
            }
        }
        if (!added && choices == 0) {
            group.add(platformAction("No Other Folders", enabled = false) {})
        }
        return group
    }

    /** 标记编辑复用历史记录的标签对话框，颜色与渐变规则完全一致。 */
    private fun editItemTag(node: ItemNode) {
        val dialog = DebugCallHistoryTagDialog(project, node.item.tag)
        if (!dialog.showAndGet()) {
            return
        }
        service.updateItemTag(
            node.folderId,
            node.item.key,
            if (dialog.removeRequested) null else dialog.resultTag
        )
    }

    /** 编辑收藏夹：名称、图标、颜色与字体在同一个弹窗里修改，一次写回。 */
    private fun editFolder(folder: LuckyFavoriteFolder) {
        val dialog = FavoriteFolderDialog(project, folder)
        if (!dialog.showAndGet()) {
            return
        }
        service.updateFolderDetails(
            id = folder.id,
            name = dialog.folderName,
            color = dialog.iconColorValue,
            icon = dialog.iconValue,
            fontStyle = dialog.fontStyleValue,
            fontColor = dialog.fontColorValue
        )
    }

    /** 平台动作：状态在 update 中设置，避免直接修改 templatePresentation。 */
    private fun platformAction(
        text: String,
        icon: Icon? = null,
        enabled: Boolean = true,
        action: () -> Unit
    ): AnAction = object : AnAction(text, null, icon) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(event: AnActionEvent) {
            event.presentation.isEnabled = enabled
            event.presentation.isVisible = true
        }

        override fun actionPerformed(event: AnActionEvent) = action()
    }

    // ---------------------------------------------------------------------------------------------
    // 收藏夹增删改
    // ---------------------------------------------------------------------------------------------

    /** 新建收藏夹；[parent] 为空时建在根级。名称、颜色、图标与字体在弹窗里一次选好。 */
    private fun createFolder(parent: LuckyFavoriteFolder? = null) {
        val dialog = FavoriteFolderDialog(project)
        if (!dialog.showAndGet()) {
            return
        }
        // 先展开父收藏夹，服务通知触发的重建就能直接看到新子收藏夹
        if (parent != null) {
            service.setFolderExpanded(parent.id, true)
        }
        service.createFolder(
            name = dialog.folderName,
            color = dialog.iconColorValue,
            parentId = parent?.id,
            icon = dialog.iconValue,
            fontStyle = dialog.fontStyleValue,
            fontColor = dialog.fontColorValue
        )
    }

    private fun renameFolder(folder: LuckyFavoriteFolder) {
        val name = promptFolderName("Rename Favorite Folder", folder.name) ?: return
        service.renameFolder(folder.id, name)
    }

    private fun promptFolderName(title: String, initial: String?): String? {
        val value = Messages.showInputDialog(
            project,
            "Folder name:",
            title,
            Messages.getQuestionIcon(),
            initial.orEmpty(),
            null
        ) ?: return null
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            Messages.showWarningDialog(project, "Folder name cannot be empty.", title)
            return null
        }
        return trimmed
    }

    private fun totalItems(folder: LuckyFavoriteFolder): Int =
        folder.items.size + folder.folders.sumOf { totalItems(it) }

    private fun totalFolders(folder: LuckyFavoriteFolder): Int =
        folder.folders.size + folder.folders.sumOf { totalFolders(it) }

    // ---------------------------------------------------------------------------------------------
    // 渲染与测试辅助
    // ---------------------------------------------------------------------------------------------

    private inner class Renderer : LuckyRichLineRenderer() {

        override val expandedFolds: Set<String> get() = this@LuckyFavoritesPanel.expandedFolds

        override val collapsedComments: Set<String> get() = this@LuckyFavoritesPanel.collapsedComments

        // 搜索态下名称、路径与注释中的命中片段统一高亮，与导航栏一致
        override val searchTerms: List<String> get() = activeQueries

        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ) {
            resetRichLine()
            val node = value as? DefaultMutableTreeNode ?: return
            when (val data = node.userObject) {
                is FolderNode -> {
                    icon = FavoriteIcons.folder(data.folder.color, data.folder.icon)
                    // 字体颜色单独设置时优先（"default" 表示显式使用主题前景色，
                    // 不与图标颜色联动）；否则跟随收藏夹颜色（最后回退主题色）。
                    // 深色主题下统一提亮，保证彩色文字可读。
                    val fontColor = data.folder.fontColor
                    val color = if (fontColor == FONT_COLOR_DEFAULT) {
                        null
                    } else {
                        FavoriteColors.parse(fontColor) ?: FavoriteColors.parse(data.folder.color)
                    }
                    val displayColor = color?.let {
                        if (JBColor.isBright()) it else brightenForDarkTheme(it)
                    }
                    val styles = FavoriteFontStyles.parse(data.folder.fontStyle)
                    appendHighlighted(
                        data.folder.name,
                        SimpleTextAttributes(
                            FavoriteFontStyles.styleMask(styles),
                            displayColor ?: UIUtil.getLabelForeground()
                        )
                    )
                    if (data.folder.itemCount > 0) {
                        append("  ${data.folder.itemCount}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    }
                }

                is ItemNode -> {
                    // 图标与文字均按导航栏展示：接口行解析后改用方法图标
                    val itemIcon = data.method?.api?.let(::methodIconOf) ?: itemIconOf(data.item)
                    val tag = data.item.tag
                    if (tag == null) {
                        // 没有标签的行不预留胶囊槽：加标签只影响标签行自身
                        icon = itemIcon
                    } else {
                        // 标签胶囊占最左槽位，槽宽按所有标签行的最长文本计算；
                        // 无标签行保持原图标位置，不被别的行的标签挤动
                        val slots = itemRowSlots(tree)
                        val baseFont = tree.font ?: UIUtil.getLabelFont()
                        val pillFont = chipFont(baseFont)
                        icon = FavoriteItemIcon(
                            tag,
                            itemIcon,
                            slots.chipWidth,
                            maxOf(slots.iconWidth, itemIcon.iconWidth),
                            pillFont,
                            getFontMetrics(pillFont)
                        )
                    }
                    when {
                        data.item.isComponent -> appendComponentRow(data)
                        data.method != null -> appendMethodRow(data.method!!.api)
                        else -> appendStoredApiRow(data.item)
                    }
                }

                EmptyNode -> {
                    icon = null
                    append(
                        "No favorite folders yet. Create one, then right-click an API or component in Navigator.",
                        SimpleTextAttributes.GRAYED_ATTRIBUTES
                    )
                }

                // 组件展开出的方法行：与导航栏方法行完全同源
                is ComponentMethodNode -> {
                    icon = methodIconOf(data.api)
                    appendMethodRow(data.api)
                }

                // 组件方法仍在后台解析时的占位行
                MethodsLoadingNode -> {
                    icon = null
                    append("Loading methods…", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }

                // 方法加载失败/无接口的提示行
                is MessageNode -> {
                    icon = null
                    append(data.text, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }

                else -> Unit
            }
        }

        /** 组件行与导航栏一致：加粗名称 + 富文本 baseUrl（缺省时包名）+ 注释预览。 */
        private fun appendComponentRow(data: ItemNode) {
            val component = data.component
            val title = component?.title?.takeIf { it.isNotBlank() }
                ?: data.item.componentTitle?.takeIf { it.isNotBlank() }
                ?: data.item.className.substringAfterLast('.')
            appendHighlighted(title, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
            val baseUrl = component?.baseUrl
                ?: data.item.path?.takeIf { it.isNotBlank() }?.let(LuckyNavigatorPath::plainOf)
            if (baseUrl != null) {
                append("  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                appendRichPath(baseUrl)
            } else {
                val subtitle = component?.subtitle ?: packageNameOf(data.item.className)
                if (!subtitle.isNullOrBlank()) {
                    append("  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    appendHighlighted(subtitle, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
            }
            toolTipText = component?.qualifiedName ?: data.item.className
            appendRichComment(component?.comment)
        }

        /**
         * 方法行与导航栏一致：非 HTTP 方法整行显示签名；HTTP 方法显示名称
         * 与富文本 path，继承方法再标注声明类与行尾注释。
         */
        private fun appendMethodRow(api: LuckyItemNode.Api) {
            val signature = api.signature
            if (signature != null) {
                appendHighlighted(signature, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                toolTipText = signature
            } else {
                appendHighlighted(api.name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                val path = api.path
                if (path != null) {
                    append("  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    appendRichPath(path)
                } else {
                    api.subtitle?.let {
                        append("  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                        appendHighlighted(it, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    }
                }
                toolTipText = listOfNotNull(api.httpMethod, api.subtitle).joinToString(" ")
            }
            // 继承方法标注声明类，与自身声明的方法区分
            val declaredIn = api.declaredIn
            if (declaredIn != null) {
                append("  ← ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                appendHighlighted(declaredIn, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                toolTipText = listOfNotNull(
                    toolTipText?.takeIf { it.isNotEmpty() },
                    "Inherited from $declaredIn"
                ).joinToString("\n")
            }
            appendRichComment(api.comment)
        }

        /** 解析完成前的接口行：沿用持久化数据做纯文本展示。 */
        private fun appendStoredApiRow(item: LuckyFavoriteItem) {
            appendHighlighted(item.methodName, SimpleTextAttributes.REGULAR_ATTRIBUTES)
            val detail = item.path ?: item.signature
            if (!detail.isNullOrBlank()) {
                append("  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                appendHighlighted(detail, SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
            item.componentTitle?.takeIf { it.isNotBlank() }?.let {
                append("  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                appendHighlighted(it, SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
            }
        }

        /**
         * 计算并缓存标签胶囊槽宽；字体或收藏数据变化时重算。
         *
         * 只有带标签的接口行才使用胶囊槽，统计范围也只包含这些行：
         * 给一个接口加标签不会挤动没有标签的接口。
         */
        private fun itemRowSlots(tree: JTree): ItemRowSlots {
            val font = tree.font ?: UIUtil.getLabelFont()
            itemRowSlotsCache?.let { if (itemRowSlotsFont == font) return it }
            val metrics = tree.getFontMetrics(chipFont(font))
            var chipWidth = 0
            var iconWidth = 0
            fun collect(parent: DefaultMutableTreeNode) {
                for (index in 0 until parent.childCount) {
                    val child = parent.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                    val item = (child.userObject as? ItemNode)?.item
                    if (item == null) {
                        collect(child)
                        continue
                    }
                    val text = item.tag?.text
                    if (text == null) {
                        // 无标签行不参与槽宽，也不含嵌套收藏项
                        continue
                    }
                    iconWidth = maxOf(iconWidth, itemIconOf(item).iconWidth)
                    chipWidth = maxOf(
                        chipWidth,
                        metrics.stringWidth(text) + 2 * chipPadding()
                    )
                }
            }
            collect(root)
            return ItemRowSlots(chipWidth, iconWidth).also {
                itemRowSlotsCache = it
                itemRowSlotsFont = font
            }
        }
    }

    internal fun folderNamesForTest(): List<String> =
        folderNodes().mapNotNull { (it.userObject as? FolderNode)?.folder?.name }

    /** 测试用：展开搜索框并模拟输入，走与用户输入相同的过滤与高亮流程。 */
    internal fun searchForTest(text: String) {
        expandSearch()
        searchField.text = text
    }

    /** 测试用：模拟回车，把输入框当前搜索词固化为筛选胶囊。 */
    internal fun commitSearchForTest() {
        searchField.commit()
    }

    /** 测试用：当前已固化的筛选胶囊条件。 */
    internal fun searchConditionsForTest(): List<String> = searchField.conditions

    /** 测试用：输入框中直接展示的条件胶囊。 */
    internal fun visibleSearchConditionsForTest(): List<String> = searchField.visibleConditionsForTest()

    /** 测试用：折叠进 +N 的条件。 */
    internal fun hiddenSearchConditionsForTest(): List<String> = searchField.hiddenConditionsForTest()

    /** 测试用：模拟点击第 index 个条件胶囊的关闭按钮。 */
    internal fun removeSearchConditionForTest(index: Int) = searchField.removeCondition(index)

    /** 测试用：模拟双击第 index 个条件胶囊进入编辑态。 */
    internal fun beginSearchConditionEditForTest(index: Int): Boolean =
        searchField.doubleClickConditionChipForTest(index)

    /** 测试用：修改正在编辑的条件胶囊文本。 */
    internal fun setSearchConditionEditorTextForTest(text: String): Boolean =
        searchField.setConditionEditorTextForTest(text)

    /** 测试用：提交正在编辑的条件胶囊（等价回车/失焦）。 */
    internal fun commitSearchConditionEditForTest(): Boolean =
        searchField.commitConditionEditForTest()

    /** 测试用：当前是否展示搜索输入框（false 表示工具栏上是放大镜图标）。 */
    internal fun searchExpandedForTest(): Boolean = searchField.isVisible

    /** 测试用：模拟点击放大镜展开搜索框。 */
    internal fun expandSearchForTest() = expandSearch()

    /** 测试用：过滤按钮是否位于搜索输入框内部（最右侧）。 */
    internal fun filterButtonInsideSearchFieldForTest(): Boolean =
        SwingUtilities.isDescendingFrom(filterButton, searchField)

    /** 测试用：过滤按钮是否仍位于左侧工具栏图标组。 */
    internal fun filterButtonInToolbarForTest(): Boolean =
        SwingUtilities.isDescendingFrom(filterButton, iconBar)

    /** 测试用：过滤按钮当前是否实际可见（搜索框收起时隐藏）。 */
    internal fun filterButtonShownForTest(): Boolean {
        var current: Component? = filterButton
        while (current != null) {
            if (!current.isVisible) {
                return false
            }
            current = current.parent
        }
        return true
    }

    /** 测试用：输入框内过滤条件胶囊的悬停提示（颜色胶囊在前，图标胶囊在后）。 */
    internal fun folderFilterChipTooltipsForTest(): List<String?> =
        searchField.filterChipTooltipsForTest()

    /** 测试用：输入框内过滤条件胶囊的关闭按钮。 */
    internal fun folderFilterChipClearButtonsForTest(): List<JButton> =
        searchField.filterChipRemoveButtonsForTest()

    /** 测试用：切换一个颜色过滤项；null 表示默认色。 */
    internal fun toggleFolderFilterColorForTest(color: String?) {
        updateFolderFilter(folderFilter.toggleColor(color ?: FavoriteFolderFilter.DEFAULT_COLOR))
    }

    /** 测试用：切换一个图标过滤项；null 表示默认文件夹图标。 */
    internal fun toggleFolderFilterIconForTest(icon: String?) {
        updateFolderFilter(folderFilter.toggleIcon(icon))
    }

    /** 测试用：清空文件夹过滤条件。 */
    internal fun clearFolderFilterForTest() {
        updateFolderFilter(FavoriteFolderFilter.EMPTY)
    }

    /** 测试用：当前文件夹过滤条件。 */
    internal fun folderFilterForTest(): FavoriteFolderFilter = folderFilter

    /** 测试用：过滤按钮当前是否被激活。 */
    internal fun folderFilterActiveForTest(): Boolean = folderFilter.isActive

    /** 测试用：过滤按钮的悬停提示文案。 */
    internal fun folderFilterTooltipForTest(): String? = filterButton.toolTipText

    /** 测试用：构建过滤弹窗内容（与点击过滤图标弹出的内容一致）。 */
    internal fun filterPopupContentForTest(): FavoriteFolderFilterContent =
        FavoriteFolderFilterContent(service.folders(), folderFilter, ::updateFolderFilter)

    /** 测试用：- 按钮当前是否可用。 */
    internal fun deleteEnabledForTest(): Boolean = deleteButton.isEnabled

    /** 测试用：- 按钮的悬停提示文案。 */
    internal fun deleteTooltipForTest(): String? = deleteButton.toolTipText

    /** 测试用：按节点 key 设置多选（与 Ctrl/Shift 点击后的选区一致）。 */
    internal fun selectByKeysForTest(keys: List<String>): Boolean {
        val paths = ArrayList<TreePath>(keys.size)
        for (key in keys) {
            val node = findNode(key) ?: return false
            paths += TreePath(node.path)
        }
        tree.selectionPaths = paths.toTypedArray()
        return true
    }

    /** 测试用：当前选区中可移除的收藏夹与收藏项总数（嵌套收藏夹只计外层）。 */
    internal fun removableCountForTest(): Int {
        val removals = selectedRemovals()
        return removals.folders.size + removals.items.size
    }

    /** 测试用：执行移除；[confirm] 控制删除收藏夹的确认结果，默认确认。 */
    internal fun deleteSelectionForTest(
        confirm: Boolean = true,
        prompt: ((String, String) -> Unit)? = null
    ) {
        deleteSelection { message, title ->
            prompt?.invoke(message, title)
            confirm
        }
    }

    /** 测试用：+ 按钮将要创建子收藏夹的父收藏夹名；null 表示落回根级。 */
    internal fun newFolderParentNameForTest(): String? = selectedFolder()?.name

    /** 测试用：当前搜索词；空串表示未搜索。 */
    internal fun queryForTest(): String = query

    internal fun itemNamesForTest(folderName: String): List<String> {
        val folderNode = allFolderNodes().firstOrNull {
            (it.userObject as? FolderNode)?.folder?.name == folderName
        } ?: return emptyList()
        return (0 until folderNode.childCount).mapNotNull { index ->
            ((folderNode.getChildAt(index) as? DefaultMutableTreeNode)?.userObject as? ItemNode)
                ?.item?.let { item ->
                    if (item.isComponent) {
                        item.componentTitle ?: item.className
                    } else {
                        item.methodName
                    }
                }
        }
    }

    internal fun subfolderNamesForTest(folderName: String): List<String> {
        val folderNode = allFolderNodes().firstOrNull {
            (it.userObject as? FolderNode)?.folder?.name == folderName
        } ?: return emptyList()
        return (0 until folderNode.childCount).mapNotNull { index ->
            ((folderNode.getChildAt(index) as? DefaultMutableTreeNode)?.userObject as? FolderNode)
                ?.folder?.name
        }
    }

    /** 组件收藏行是否可展开（存在方法加载占位子节点）。 */
    internal fun componentRowIsExpandableForTest(folderName: String): Boolean {
        val folderNode = allFolderNodes().firstOrNull {
            (it.userObject as? FolderNode)?.folder?.name == folderName
        } ?: return false
        for (index in 0 until folderNode.childCount) {
            val child = folderNode.getChildAt(index) as? DefaultMutableTreeNode ?: continue
            if ((child.userObject as? ItemNode)?.item?.isComponent != true) {
                continue
            }
            val placeholder = child.getChildAt(0) as? DefaultMutableTreeNode ?: return false
            return placeholder.userObject === MethodsLoadingNode
        }
        return false
    }

    /** 组件收藏行下已填充的方法名（占位/提示行不计）。 */
    internal fun componentMethodNamesForTest(folderName: String, itemName: String): List<String> {
        val itemNode = componentItemNode(folderName, itemName) ?: return emptyList()
        return (0 until itemNode.childCount).mapNotNull { index ->
            ((itemNode.getChildAt(index) as? DefaultMutableTreeNode)?.userObject
                as? ComponentMethodNode)?.api?.name
        }
    }

    private fun componentItemNode(folderName: String, itemName: String): DefaultMutableTreeNode? {
        val folderNode = allFolderNodes().firstOrNull {
            (it.userObject as? FolderNode)?.folder?.name == folderName
        } ?: return null
        for (index in 0 until folderNode.childCount) {
            val child = folderNode.getChildAt(index) as? DefaultMutableTreeNode ?: continue
            val data = child.userObject as? ItemNode ?: continue
            if (!data.item.isComponent) {
                continue
            }
            val name = data.item.componentTitle ?: data.item.className
            if (name == itemName) {
                return child
            }
        }
        return null
    }

    private sealed interface FavoriteNode

    private class FolderNode(val folder: LuckyFavoriteFolder) : FavoriteNode

    private class ItemNode(
        val folderId: String,
        val item: LuckyFavoriteItem,
        /** 祖先收藏夹消费条件后仍需在组件行自身/方法行满足的搜索条件。 */
        val searchQueries: List<String> = emptyList()
    ) : FavoriteNode {

        /** 组件收藏解析出的导航节点；解析完成前行内回退到持久化文本。 */
        var component: LuckyComponentNode? = null

        /** 接口收藏匹配到的导航方法节点；决定富文本 path、注释与继承标注。 */
        var method: FavoriteComponentMethod? = null
    }

    /** 当前选区内的可移除目标：收藏夹（嵌套多选只取外层）与收藏项。 */
    private data class RemovalSelection(
        val folders: List<LuckyFavoriteFolder>,
        val items: List<ItemNode>
    ) {
        val isEmpty: Boolean get() = folders.isEmpty() && items.isEmpty()
    }

    /** 组件收藏展开出的接口方法行；与导航节点同源，[favorite] 用于打开与跳转。 */
    private class ComponentMethodNode(
        val api: LuckyItemNode.Api,
        val favorite: LuckyFavoriteItem
    ) : FavoriteNode

    /** 组件方法加载中的占位行；存在子节点才能让组件收藏行出现展开箭头。 */
    private object MethodsLoadingNode : FavoriteNode

    /** 组件方法加载失败或为空时的提示行。 */
    private class MessageNode(val text: String) : FavoriteNode

    private object EmptyNode : FavoriteNode
}

/**
 * 一个 Lucky 组件在后台解析出的导航详情。
 *
 * [component] 与导航栏是同一次建模产物：组件行的 baseUrl、类注释与展开后
 * 的方法行都直接复用它，保证收藏页与导航栏展示一致。
 */
internal class FavoriteComponentDetails(
    val component: LuckyComponentNode,
    val methods: List<FavoriteComponentMethod>
) {

    /**
     * 收藏项对应的导航方法：先按参数规范类型精确匹配，再退化为唯一同名
     * 方法或参数个数一致，与导航栏收藏反查的规则保持一致。
     */
    fun methodOf(favorite: LuckyFavoriteItem): FavoriteComponentMethod? {
        if (favorite.isComponent) {
            return null
        }
        val candidates = methods.filter { it.api.name == favorite.methodName }
        val exact = candidates.firstOrNull { it.parameterTypes == favorite.parameterTypes }
        return exact
            ?: candidates.singleOrNull()
            ?: candidates.firstOrNull { it.parameterTypes.size == favorite.parameterTypes.size }
    }
}

/** 组件下的一个接口方法：导航节点 + 声明视角的参数类型（收藏项 key 与反查共用）。 */
internal class FavoriteComponentMethod(
    val api: LuckyItemNode.Api,
    val parameterTypes: List<String>
)

/**
 * 解析收藏项对应的组件导航详情；必须在 read action 中调用。
 *
 * 复用导航树的单组件建模（方法收集、HTTP 方法与路径解析），组件行与
 * 方法行都使用同一份节点；类无法解析时返回 null，收藏页回退到持久化
 * 的纯文本展示。
 */
internal fun resolveFavoriteComponent(
    project: Project,
    className: String
): FavoriteComponentDetails? {
    val component = LuckyNavigatorModelBuilder().buildComponent(project, className)
        ?: return null
    val methods = component.items.filterIsInstance<LuckyItemNode.Api>().mapNotNull { api ->
        val method = api.element as? PsiMethod ?: return@mapNotNull null
        FavoriteComponentMethod(
            api = api,
            parameterTypes = method.parameterList.parameters.map { it.type.canonicalText }
        )
    }
    return FavoriteComponentDetails(component, methods)
}

/** 递归收集收藏夹中的全部收藏项（含子收藏夹）；搜索时后台解析整个收藏夹。 */
private fun allFavoriteItems(folders: List<LuckyFavoriteFolder>): List<LuckyFavoriteItem> {
    val result = ArrayList<LuckyFavoriteItem>()
    fun collect(folder: LuckyFavoriteFolder) {
        result += folder.items
        folder.folders.forEach(::collect)
    }
    folders.forEach(::collect)
    return result
}

/**
 * 收藏夹搜索的匹配规则。
 *
 * 大小写不敏感的包含匹配：收藏夹匹配名称、颜色名/色值、图标名/标识；收藏项
 * 匹配接口名、组件名（标题/全限定名/包名）、请求路径、签名、HTTP 方法、
 * 标签，以及导航详情中的组件注释预览、方法注释预览与方法路径。
 *
 * 多级搜索为 AND 语义：祖先收藏夹消费的条件不再向下传递；组件收藏行与
 * 内部单个方法的行内可见文本合起来覆盖剩余条件时保留该组件，并且只展示
 * 命中的方法。注释只匹配行内 50 字预览范围内的文本。
 *
 * 注释只能从导航详情里读到；解析完成前注释不参与命中，解析完成后
 * 收藏页会重新过滤一次。
 */
internal object FavoriteSearch {

    /** 收藏夹自身参与匹配的文本：名称、颜色名/色值、图标名/标识。 */
    fun folderTexts(folder: LuckyFavoriteFolder): List<String> {
        val texts = ArrayList<String>()
        texts += folder.name
        folder.color?.let { color ->
            texts += color
            FavoriteColors.palette.firstOrNull { it.second.equals(color, ignoreCase = true) }
                ?.let { texts += it.first }
        }
        if (!folder.icon.isNullOrBlank()) {
            val icon = FavoriteFolderIcons.normalize(folder.icon)
            texts += icon
            FavoriteFolderIcons.options.firstOrNull { it.first == icon }?.let { texts += it.second }
        }
        return texts
    }

    /** 收藏项行自身参与匹配的文本：接口/组件、路径、签名、标签与导航详情里的可见信息。 */
    fun itemTexts(item: LuckyFavoriteItem, details: FavoriteComponentDetails?): List<String> {
        val texts = ArrayList<String>()
        texts += item.methodName
        texts += item.className
        packageNameOf(item.className)?.let(texts::add)
        item.componentTitle?.let(texts::add)
        item.httpMethod?.let(texts::add)
        item.path?.let(texts::add)
        item.signature?.let(texts::add)
        item.tag?.text?.let(texts::add)
        details?.component?.let { component ->
            texts += component.title
            texts += component.qualifiedName
            component.subtitle?.let(texts::add)
            component.baseUrl?.text?.let(texts::add)
            component.comment?.text?.let { texts += visibleCommentText(it) }
        }
        if (!item.isComponent) {
            details?.methodOf(item)?.let { texts += apiTexts(it.api) }
        }
        return texts
    }

    fun matchesFolder(folder: LuckyFavoriteFolder, query: String): Boolean {
        val needle = query.trim()
        if (needle.isEmpty()) {
            return true
        }
        return folderTexts(folder).any { it.contains(needle, ignoreCase = true) }
    }

    /** 多级搜索：收藏夹需同时命中全部条件。 */
    fun matchesFolder(folder: LuckyFavoriteFolder, queries: Collection<String>): Boolean =
        queries.all { matchesFolder(folder, it) }

    fun matchesItem(
        item: LuckyFavoriteItem,
        details: FavoriteComponentDetails?,
        query: String
    ): Boolean = matchesItem(item, details, listOf(query))

    /** 多级搜索：收藏项需同时命中全部条件；组件收藏要求条件落在行自身或同一个方法上。 */
    fun matchesItem(
        item: LuckyFavoriteItem,
        details: FavoriteComponentDetails?,
        queries: Collection<String>
    ): Boolean {
        val needles = needlesOf(queries)
        if (needles.isEmpty()) {
            return true
        }
        val ownTexts = itemTexts(item, details)
        if (matchesNeedles(ownTexts, needles)) {
            return true
        }
        if (!item.isComponent) {
            return false
        }
        val methods = details?.methods ?: return false
        return methods.any { method -> matchesNeedles(ownTexts + apiTexts(method.api), needles) }
    }

    /** 组件收藏展开时展示的内部方法：行自身与该方法的可见文本合起来覆盖全部剩余条件。 */
    fun matchedComponentMethods(
        item: LuckyFavoriteItem,
        details: FavoriteComponentDetails?,
        queries: Collection<String>
    ): List<FavoriteComponentMethod> {
        val methods = details?.methods.orEmpty()
        val needles = needlesOf(queries)
        if (needles.isEmpty()) {
            return methods
        }
        val ownTexts = itemTexts(item, details)
        return methods.filter { method ->
            matchesNeedles(ownTexts + apiTexts(method.api), needles)
        }
    }

    /** 组件收藏是否需要因内部方法命中而自动展开：行自身已覆盖全部条件时保持折叠。 */
    fun shouldExpandComponent(
        item: LuckyFavoriteItem,
        details: FavoriteComponentDetails?,
        queries: Collection<String>
    ): Boolean {
        if (!item.isComponent || details == null) {
            return false
        }
        val needles = needlesOf(queries)
        if (needles.isEmpty()) {
            return false
        }
        val ownTexts = itemTexts(item, details)
        if (matchesNeedles(ownTexts, needles)) {
            return false
        }
        return details.methods.any { method ->
            matchesNeedles(ownTexts + apiTexts(method.api), needles)
        }
    }

    /** 组件内部是否有方法命中搜索词：名称、请求方法、路径、签名或注释预览。 */
    fun matchesComponentMethod(details: FavoriteComponentDetails?, query: String): Boolean =
        matchesComponentMethod(details, listOf(query))

    /** 多级搜索：组件内部同一个方法需同时命中全部条件。 */
    fun matchesComponentMethod(
        details: FavoriteComponentDetails?,
        queries: Collection<String>
    ): Boolean {
        if (details == null) {
            return false
        }
        val needles = needlesOf(queries)
        if (needles.isEmpty()) {
            return false
        }
        return details.methods.any { method -> matchesNeedles(apiTexts(method.api), needles) }
    }

    /**
     * 从条件列表中移除已被 [texts] 命中的条件：多级搜索下祖先收藏夹满足的
     * 条件不再向下传递，剩余条件仍须由子收藏夹或收藏项自身满足。
     */
    fun remainingConditions(
        queries: Collection<String>,
        texts: Collection<String>
    ): List<String> = queries.map { it.trim() }.filter { needle ->
        needle.isNotEmpty() && texts.none { it.contains(needle, ignoreCase = true) }
    }

    private fun needlesOf(queries: Collection<String>): List<String> =
        queries.map { it.trim() }.filter { it.isNotEmpty() }

    private fun matchesNeedles(texts: Collection<String>, needles: Collection<String>): Boolean =
        needles.all { needle -> texts.any { it.contains(needle, ignoreCase = true) } }

    /** 方法行展示的全部文本：名称、请求方法、路径、签名、声明类与注释预览。 */
    private fun apiTexts(api: LuckyItemNode.Api): List<String> = listOfNotNull(
        api.name,
        api.httpMethod,
        api.subtitle,
        api.signature,
        api.path?.text,
        api.declaredIn,
        api.comment?.text?.let(::visibleCommentText)
    )
}

/** 收藏夹图标选择项；[selected] 在文字后追加对勾。 */
internal data class IconChoice(
    val id: String,
    val label: String,
    val icon: Icon,
    val selected: Boolean
)

/** 图标选择列表项：当前收藏夹颜色渲染的图标 + 名称。 */
internal class IconChoiceRenderer : ListCellRenderer<IconChoice> {

    private val label = JBLabel()

    private val panel = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.empty(2, 3)
        add(label, BorderLayout.CENTER)
    }

    init {
        label.isOpaque = false
        label.iconTextGap = JBUI.scale(6)
    }

    override fun getListCellRendererComponent(
        list: JList<out IconChoice>?,
        value: IconChoice,
        index: Int,
        isSelected: Boolean,
        cellHasFocus: Boolean
    ): Component {
        label.icon = value.icon
        label.text = if (value.selected) "${value.label}  ✓" else value.label
        label.foreground = UIUtil.getLabelForeground()
        return panel
    }
}

/** 深色主题下把饱和度较高的品牌色提亮到可读范围。 */
private fun brightenForDarkTheme(color: Color): Color = Color(
    (color.red * 1.2f).toInt().coerceAtMost(255),
    (color.green * 1.2f).toInt().coerceAtMost(255),
    (color.blue * 1.2f).toInt().coerceAtMost(255),
    color.alpha
)

/** 行首标记胶囊的左右内边距；与历史记录胶囊的 insets 保持一致。 */
private fun chipPadding(): Int = JBUI.scale(7)

/** 组件收藏的副标题：类所属包名；默认包返回 null。 */
private fun packageNameOf(className: String): String? =
    className.substringBeforeLast('.', "").takeIf { it.isNotEmpty() }

/** 行首标记胶囊用的小一号字体；视觉大小对齐平台的 SMALLER 样式。 */
private fun chipFont(font: Font): Font = font.deriveFont(font.size2D - 1f)

/** 渐变标记的结束色；纯色返回 null，与历史记录胶囊的解析规则一致。 */
private fun tagEndColor(tag: DebugCallTag): Color? =
    if (tag.gradient) {
        tag.colorEnd?.takeIf { it.isNotBlank() }?.let(DebugCallTagColors::parse)
    } else {
        null
    }

/**
 * 收藏接口行中带标签行的行首图形：最左是标记胶囊，右侧是方法图标。
 *
 * 只有带标签的行使用该图标；胶囊宽度按所有标签行的最长文本统一，标签行
 * 的图标与文字因此从同一 x 开始。没有标签的行直接使用原图标，不会因为
 * 别的行加了标签而缩进。
 */
private class FavoriteItemIcon(
    private val tag: DebugCallTag,
    private val methodIcon: Icon,
    private val chipSlotWidth: Int,
    private val methodSlotWidth: Int,
    private val font: Font,
    private val metrics: FontMetrics
) : Icon {

    private val horizontalPadding = chipPadding()

    private val iconGap = JBUI.scale(4)

    private val pillHeight = metrics.height + JBUI.scale(2)

    override fun getIconWidth(): Int = chipSlotWidth + iconGap + methodSlotWidth

    override fun getIconHeight(): Int = maxOf(methodIcon.iconHeight, pillHeight)

    override fun paintIcon(component: Component?, g: Graphics, x: Int, y: Int) {
        val height = iconHeight
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON
            )
            g2.paintChip(tag, x, y + (height - pillHeight) / 2)
            methodIcon.paintIcon(
                component,
                g2,
                x + chipSlotWidth + iconGap,
                y + (height - methodIcon.iconHeight) / 2
            )
        } finally {
            g2.dispose()
        }
    }

    /** 胶囊宽度不超过统一槽宽，底色/渐变与文字都按实际胶囊宽度居中。 */
    private fun Graphics2D.paintChip(tag: DebugCallTag, x: Int, y: Int) {
        val base = DebugCallTagColors.parse(tag.color)
        val end = tagEndColor(tag)
        val textWidth = metrics.stringWidth(tag.text)
        val width = minOf(chipSlotWidth, textWidth + 2 * horizontalPadding)
        if (end == null) {
            color = base
        } else {
            paint = GradientPaint(x.toFloat(), 0f, base, (x + width).toFloat(), 0f, end)
        }
        // 圆角半径取胶囊高度，得到完整胶囊形状
        fillRoundRect(x, y, width - 1, pillHeight - 1, pillHeight, pillHeight)
        font = this@FavoriteItemIcon.font
        color = DebugCallTagColors.foregroundFor(base, end)
        drawString(
            tag.text,
            x + (width - textWidth) / 2,
            y + (pillHeight - metrics.height) / 2 + metrics.ascent
        )
    }
}
