package com.luckyframework.idea.debug.ui

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * 调试页的 Result / Script / Logs 标签控制器。
 *
 * 左侧竖排入口条常驻方法调试页，顶部是参数编辑模式下拉，下方用一条横线分隔出
 * Result / Script / Logs 图标；
 * 点击图标在 Args 行的参数标签列表末尾追加（或切到）一枚同名标签页，
 * 并切换下方内容区展示对应页面；Args 与各参数标签仍在同一行，点击即可切回
 * 参数编辑。已打开的标签页会一直保留在标签行中，切换参数模式重建标签行时
 * 也会重新接在参数标签之后；标签右侧带关闭按钮，关闭当前页后回到 Args 参数页。
 * 标签还可拖到内容区上/下/左/右边缘创建上下或左右分屏，分屏中的各页可同时展示；
 * 分屏时每个窗格顶部会带自己的标签便签，Args 行里不再重复显示已经落入分屏窗格的
 * 结果标签页（收起为单页后回到 Args 行），与 IDEA 编辑器分屏的标签归属一致。
 * 拖到另一个窗格的便签栏时不会交换窗格，而是并入该窗格的便签组，
 * 同组便签点击即可切换当前展示页，关闭同组最后一枚便签后窗格才收起。
 */
internal class DebugResultTabs(
    private val editorFont: Font,
    private val onStateChanged: () -> Unit = {}
) {

    /** 左侧竖排标签条：始终显示，底部弹簧把标签顶到顶部。 */
    val tabStrip: JComponent = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        add(Box.createVerticalGlue())
    }

    /** 每个结果页在分屏窗格顶部使用的便签；单页模式保持不变但未挂载。 */
    private val paneHeaders = ArrayList<ParameterTab>()

    /** 额外注册的页面（例如 Args 参数页/Args 编辑页），与结果页共用同一分屏分组树。 */
    internal data class ExtraPage(
        val content: JComponent,
        val header: ParameterTab
    )

    private val extraPages = LinkedHashMap<Int, ExtraPage>()

    /** 当前安装的窗格便签拖动处理器，注册新页面时一并挂上。 */
    private var paneDragHandler: TabDragHandler? = null

    private val contentPanel = ResultSplitContent { id ->
        extraPages[id]?.header ?: paneHeaders.getOrNull(id)
    }.apply {
        isVisible = false
    }

    /** 结果页面容器：Args 行下方展示 Result/Script/Logs 当前页。 */
    val content: JComponent get() = contentPanel

    private val tabButtons = ArrayList<ResultTab>()
    private val headerTabButtons = ArrayList<ParameterTab>()
    private val pages = ArrayList<JComponent>()
    private val opened = LinkedHashSet<Int>()
    private var selectedPage = -1
    /**
     * 当前分屏树；null 表示单页模式。
     *
     * 分屏树独立于 Args/结果页切换保存：切回 Args 编辑参数时暂时隐藏内容区，
     * 再次点击结果标签仍可恢复之前的分屏布局；关闭页面时从树中移除对应叶子。
     */
    private var splitRoot: ResultSplitNode? = null
    private var leadingSeparator: JComponent? = null

    /** 最近一次上下分屏折叠为单窗格组时保留的上下比例，用于 Args 独立窗格布局。 */
    internal var lastCollapsedRatio: Float = 0.45f

    /**
     * Args 参数便签是否独立成一个自己的窗格：
     * 当首个窗格里的最后一个结果标签被移走、剩下 Args 参数单独成组时为 true；
     * 此时 Args 窗格与结果窗格上下分屏。若结果标签被并入首个 Args 所在窗格，
     * 则保持 false，按 IDEA 编辑器分组逻辑只剩一个分组时铺满内容区。
     */
    private var argsStandalone = false

    /** 当前展示的结果页下标；Args 页激活时为 -1。 */
    val selectedIndex: Int get() = selectedPage

    /** 当前是否激活了某个结果页。 */
    val hasSelection: Boolean get() = selectedPage >= 0

    /** 追加到 Args 标签行末尾的标签页组件；未打开时保持不可见。 */
    val headerTabs: List<JComponent> get() = headerTabButtons

    /**
     * 追加一页并创建左右两处标签。
     *
     * 左侧竖排标签以 [icon] 展示，点击后打开该页；Args 行标签展示
     * [icon] + 标题文字，点击后在已打开的页之间切换。
     */
    fun addPage(title: String, page: JComponent, tooltip: String, icon: Icon? = null) {
        val index = pages.size
        val entry = ResultTab(title, editorFont, tooltip, icon) { click(index) }
        tabButtons += entry
        pages += page
        val header = ParameterTab(
            label = title,
            font = editorFont,
            onSelect = { select(index) },
            onClose = { close(index) }
        ).apply {
            modeIcon = icon
            toolTipText = tooltip
            isVisible = false
        }
        headerTabButtons += header
        val paneHeader = ParameterTab(
            label = title,
            font = editorFont,
            onSelect = { select(index) },
            onClose = { close(index) }
        ).apply {
            modeIcon = icon
            toolTipText = tooltip
        }
        paneHeaders += paneHeader
        // 插入到底部弹簧之前，保证标签始终从顶部开始排列
        tabStrip.add(entry, tabStrip.componentCount - 1)
        contentPanel.addPage(page)
    }

    /** 注册一个额外页面（Args 参数页/Args 编辑页），与结果页共用统一分屏分组。 */
    internal fun registerExtraPage(id: Int, content: JComponent, header: ParameterTab) {
        extraPages[id] = ExtraPage(content, header)
        header.dragHandler = paneDragHandler
        contentPanel.registerPage(id, content)
    }

    /** 注销额外页面；调用方负责把页面组件迁移回自己的容器。 */
    internal fun unregisterExtraPage(id: Int) {
        val page = extraPages.remove(id) ?: return
        page.header.dragHandler = null
        contentPanel.unregisterPage(id)
    }

    /** 当前已注册的额外页面 id（按注册顺序）。 */
    internal fun extraPageIds(): List<Int> = extraPages.keys.toList()

    /** 页面 id 是否是额外注册页面。 */
    internal fun isExtraPage(id: Int): Boolean = extraPages.containsKey(id)

    /** 取得额外页面注册的便签组件。 */
    internal fun extraPageHeader(id: Int): ParameterTab? = extraPages[id]?.header

    /** 页面 id 是否是当前已知页面（结果页或额外页）。 */
    internal fun isKnownPage(id: Int): Boolean = id in pages.indices || extraPages.containsKey(id)

    /**
     * 在竖排入口条顶部放置前置控件（参数编辑模式下拉），并在其与
     * Result / Script / Logs 图标之间加一条横向分隔线。
     */
    fun setLeadingControl(control: JComponent) {
        val separator = LeadingSeparator()
        control.alignmentX = Component.LEFT_ALIGNMENT
        tabStrip.add(control, 0)
        tabStrip.add(separator, 1)
        leadingSeparator = separator
    }

    /** 竖排入口条里的横向分隔线组件；未设置前置控件时为 null。 */
    internal fun leadingSeparatorComponent(): JComponent? = leadingSeparator

    /** 点击左侧竖排标签：打开该页（已打开则切过去）并展示。 */
    fun click(index: Int) {
        if (index in pages.indices) {
            open(index)
        }
    }

    /** 打开结果页：首次打开时把标签追加到 Args 标签行末尾，随后选中展示。 */
    fun open(index: Int) {
        if (index !in pages.indices) {
            return
        }
        opened.add(index)
        headerTabButtons[index].isVisible = true
        val root = splitRoot
        if (root != null && !root.contains(index)) {
            // 左侧图标打开新页时，始终加入第一个（主）窗格，避免落入最后聚焦的分组
            val firstLeaf = root.firstLeaf()
            val newLeaf = ResultSplitNode.Leaf(firstLeaf.pages + index, index)
            splitRoot = normalizeRoot(updateLeaf(root, firstLeaf.activePage) { newLeaf })
            selectedPage = index
            syncVisuals()
            onStateChanged()
        } else {
            showPage(index)
        }
    }

    /** 点击 Args 行里的结果标签页：在已打开的页之间切换。 */
    fun select(index: Int) {
        if (index !in pages.indices || index !in opened) {
            return
        }
        showPage(index)
    }

    /** 点击统一窗格便签：切换到任意结果页或额外页面。 */
    fun selectPage(id: Int) {
        if (!isKnownPage(id)) return
        if (id in pages.indices && id !in opened) return
        showPage(id)
    }

    /**
     * 关闭已打开的结果标签页：隐藏 Args 行的标签。
     *
     * 未分屏且关闭当前页时回到 Args 参数页；分屏或单窗格便签组中关闭某页则从所在窗格
     * 的便签组移除该便签，同组还有其它便签时窗格保留并切到剩余便签；窗格空了则收起，
     * 只剩一个窗格时保留该窗格便签组，不跳回初始单页布局。
     */
    fun close(index: Int) {
        if (index !in pages.indices || index !in opened) {
            return
        }
        opened.remove(index)
        headerTabButtons[index].isVisible = false
        val root = splitRoot
        if (root != null) {
            rememberCollapsedRatio(root)
            val firstLeafBefore = if (root is ResultSplitNode.Branch) root.firstLeaf() else null
            if (root.contains(index)) {
                val leaf = leafContaining(root, index)
                val remainingInPane = leaf?.pages?.filter { it != index }.orEmpty()
                val leafRemoved = leaf != null && leaf.pages.size <= 1
                val neighborActive = leaf?.let { neighborAfterRemoving(it.pages, index) }
                val keptActive = when {
                    leaf == null -> null
                    leaf.activePage != index -> leaf.activePage
                    else -> neighborActive ?: remainingInPane.firstOrNull()
                }
                val updated = if (leaf != null && leaf.pages.size > 1 && keptActive != null) {
                    updateLeaf(root, index) { ResultSplitNode.Leaf(remainingInPane, keptActive) }
                } else {
                    updateLeaf(root, index) { null }
                }
                splitRoot = normalizeRoot(updated)
                if (splitRoot == null) {
                    argsStandalone = false
                } else if (leafRemoved && firstLeafBefore != null && leaf === firstLeafBefore) {
                    argsStandalone = splitRoot is ResultSplitNode.Leaf
                }
                if (selectedPage == index) {
                    // 优先切到同组相邻便签，窗格被移除时再取剩余窗格活动页
                    selectedPage = if (!leafRemoved && keptActive != null) {
                        keptActive
                    } else {
                        updated?.firstLeaf()?.activePage ?: -1
                    }
                }
            } else if (selectedPage == index) {
                selectedPage = splitRoot?.firstLeaf()?.activePage ?: -1
            }
        } else if (selectedPage == index) {
            selectedPage = -1
        }
        syncVisuals()
        onStateChanged()
    }

    /** 切回 Args 参数页：结果标签页与分屏布局仍保留。 */
    fun selectArgs() {
        applySelection(-1)
    }

    /** 该页是否已打开并显示在 Args 标签行里。 */
    fun isOpened(index: Int): Boolean = index in opened

    /** 当前是否存在分屏（两个及以上窗格）；单窗格标签组不算分屏。 */
    fun isSplitActive(): Boolean = splitRoot is ResultSplitNode.Branch

    /** 当前是否使用窗格标签树（包含分屏和各窗格便签组）。 */
    internal fun hasPaneLayout(): Boolean = splitRoot != null

    /** 统一分组模式下 Args 不再是特殊独立窗格。 */
    internal fun isArgsStandalone(): Boolean = false

    /** 当前是否处于统一分组分屏模式（注册了 Args 等额外页面）。 */
    internal fun isUnifiedMode(): Boolean = extraPages.isNotEmpty() && splitRoot != null

    /** 当前分屏方向；根节点不是分屏分支时返回 null。 */
    fun splitOrientation(): ResultSplitOrientation? =
        (splitRoot as? ResultSplitNode.Branch)?.orientation

    /** 当前内容区同时展示的页面（每个窗格取其便签组活动页）；传统 Args 页激活时为空。 */
    fun visiblePageIndices(): List<Int> {
        val root = splitRoot
        if (root != null) {
            return root.leaves().map { it.activePage }
        }
        if (selectedPage !in pages.indices) {
            return emptyList()
        }
        return listOf(selectedPage)
    }

    /**
     * 计算拖动 [pageIndex] 到内容区 [pointInContent] 的分屏落点。
     *
     * 只有当前正展示某个结果页、被拖页已打开，且还存在可以与它组成分屏的
     * 其他已打开页时才给出落点；拖动当前选中的页也可以分屏，其余已打开页
     * 会留在原窗格。
     */
    fun splitSideForDrag(
        pageIndex: Int,
        pointInContent: Point,
        contentSize: Dimension
    ): ResultSplitSide? {
        if (!canSplitWith(pageIndex)) return null
        return ResultSplitGeometry.sideAt(pointInContent, contentSize)
    }

    /**
     * 把 [pageIndex] 拖到 [side] 指定的一侧创建分屏；成功返回 true。
     *
     * 第一次分屏把当前展示页与新页并排/上下摆放；已有窗格时以当前活动窗格为目标
     * 继续拆分并保留该窗格的便签组，当前活动页切到被拖页面。
     */
    fun splitAt(pageIndex: Int, side: ResultSplitSide): Boolean {
        if (!canSplitWith(pageIndex)) return false
        val root = splitRoot
        val incoming = ResultSplitNode.Leaf(pageIndex)
        if (root == null) {
            // 单页模式下 Args 行是一个整体便签组；拆分出被拖页后，其余已打开页仍留在原窗格构成便签组，
            // 避免已分屏时 Args 行还残留 Result/Script/Logs 标签。
            val remainingOpened = opened.filter { it != pageIndex }
            if (remainingOpened.isEmpty()) return false
            // 拖动未选中页时原窗格保持当前选中页；拖动当前选中页时原窗格切到剩余页中的第一个，
            // 与 IDEA 编辑器拖动活动标签分屏时的行为一致。
            val targetPage = if (selectedPage != pageIndex && selectedPage in remainingOpened) {
                selectedPage
            } else {
                remainingOpened.first()
            }
            val target = ResultSplitNode.Leaf(remainingOpened, targetPage)
            val newSplit = ResultSplitNode.Branch(
                orientation = side.orientation,
                first = if (side.incomingFirst) incoming else target,
                second = if (side.incomingFirst) target else incoming
            )
            splitRoot = normalizeRoot(newSplit)
        } else {
            val targetLeaf = root.leaves().firstOrNull { it.containsPage(selectedPage) } ?: root.firstLeaf()
            if (targetLeaf.containsPage(pageIndex)) return false
            // 把尚未进入分屏树的其他已打开页一并收进目标窗格，保持分屏时 Args 行不残留结果标签
            val extraOpened = opened.filter {
                it != pageIndex && !root.contains(it) && it !in targetLeaf.pages
            }
            val targetSide = if (extraOpened.isEmpty()) {
                targetLeaf
            } else {
                ResultSplitNode.Leaf(targetLeaf.pages + extraOpened, targetLeaf.activePage)
            }
            val newSplit = ResultSplitNode.Branch(
                orientation = side.orientation,
                first = if (side.incomingFirst) incoming else targetSide,
                second = if (side.incomingFirst) targetSide else incoming
            )
            splitRoot = updateLeaf(root, targetLeaf.pages.first()) { newSplit }
        }
        selectedPage = pageIndex
        syncVisuals()
        onStateChanged()
        return true
    }

    /**
     * 从传统单页布局首次进入统一分屏分组：所有当前页面（Args 页 + 已打开结果页）按顺序
     * 构成原分组，被拖页面落入 side 对应的新分组。
     */
    fun startUnifiedSplit(
        allPages: List<Int>,
        sourcePage: Int,
        side: ResultSplitSide,
        targetActivePage: Int
    ): Boolean {
        if (sourcePage !in allPages) return false
        if (allPages.any { !isKnownPage(it) }) return false
        val remaining = allPages.filter { it != sourcePage }
        if (remaining.isEmpty()) return false
        val active = targetActivePage.takeIf { it in remaining } ?: remaining.first()
        val target = ResultSplitNode.Leaf(remaining, active)
        val incoming = ResultSplitNode.Leaf(sourcePage)
        splitRoot = ResultSplitNode.Branch(
            orientation = side.orientation,
            first = if (side.incomingFirst) incoming else target,
            second = if (side.incomingFirst) target else incoming
        )
        selectedPage = sourcePage
        syncVisuals()
        onStateChanged()
        return true
    }

    /** 当前分屏树的持久化快照；单窗格（未分屏）模式返回 null。 */
    internal fun serializeLayout(): DebugSessionStore.PersistedSplitPane? =
        splitRoot?.toPersistedPane()

    /** 用户拖动窗格间分割条改变比例后的回调透传；面板用它触发布局持久化。 */
    internal var onPaneRatioChanged: (() -> Unit)?
        get() = contentPanel.onPaneRatioChanged
        set(value) {
            contentPanel.onPaneRatioChanged = value
        }

    /** 已打开的结果页下标（按打开顺序）。 */
    internal fun openedPageIds(): List<Int> = opened.toList()

    /**
     * 会话恢复：把快照里已打开的结果页重新标记为打开。
     *
     * 只恢复 [opened] 集合与 Args 行标签可见性，不改变选中页、不触发分屏；
     * 统一模式的选中与展示由 [restoreUnifiedLayout] 接管。
     */
    internal fun restoreOpenedPages(pageIds: List<Int>) {
        pageIds.filter { it in pages.indices }.forEach { index ->
            opened.add(index)
            headerTabButtons[index].isVisible = true
        }
    }

    /**
     * 会话恢复：用快照重建统一分屏树。
     *
     * 调用方必须已完成进入统一分屏的面板侧准备（Args 额外页注册、竖排工具栏
     * 收纳）；这里只写入现成的树引用，再走既有的视觉同步与状态回调。
     * 选中页限定在各窗格活动页内，失效时退回首个窗格的活动页。
     */
    internal fun restoreUnifiedLayout(root: ResultSplitNode, selectedPageId: Int?) {
        splitRoot = root
        val allActive = root.leaves().map { it.activePage }
        selectedPage = selectedPageId?.takeIf { it in allActive } ?: allActive.first()
        syncVisuals()
        onStateChanged()
    }

    /**
     * 参数模式切换后替换统一分组里的 Args 页面：保留结果页所在分组与分割比例，
     * 旧 Args 页面所在叶子换成新的 Args 页面集合。
     */
    fun replaceExtraPages(oldIds: Set<Int>, newIds: List<Int>, selectedNewId: Int?) {
        val root = splitRoot ?: return
        var inserted = false
        fun transform(node: ResultSplitNode): ResultSplitNode? = when (node) {
            is ResultSplitNode.Leaf -> {
                val firstOldIndex = node.pages.indexOfFirst { it in oldIds }
                val hadOld = firstOldIndex >= 0
                val before = if (hadOld) node.pages.take(firstOldIndex) else node.pages
                val after = if (hadOld) node.pages.drop(firstOldIndex + 1) else emptyList()
                val pages = if (!inserted && (hadOld || node === root.firstLeaf())) {
                    inserted = true
                    if (hadOld) before + newIds + after else before + newIds
                } else {
                    node.pages
                }
                if (pages.isEmpty()) {
                    null
                } else {
                    val active = when {
                        node.activePage !in oldIds && node.activePage in pages -> node.activePage
                        newIds.isNotEmpty() && !hadOld -> selectedNewId?.takeIf { it in pages } ?: pages.last()
                        newIds.isNotEmpty() -> selectedNewId?.takeIf { it in pages } ?: newIds.last()
                        else -> pages.first()
                    }
                    ResultSplitNode.Leaf(pages, active)
                }
            }
            is ResultSplitNode.Branch -> {
                val first = transform(node.first)
                val second = transform(node.second)
                when {
                    first == null -> second
                    second == null -> first
                    else -> ResultSplitNode.Branch(
                        node.orientation,
                        first,
                        second,
                        node.currentRatio()
                    )
                }
            }
        }
        splitRoot = transform(root)
        if (selectedPage in oldIds) {
            selectedPage = selectedNewId?.takeIf { isKnownPage(it) }
                ?: newIds.firstOrNull { isKnownPage(it) }
                ?: splitRoot?.firstLeaf()?.activePage
                ?: -1
        } else if (!isKnownPage(selectedPage)) {
            selectedPage = splitRoot?.firstLeaf()?.activePage ?: -1
        }
        syncVisuals()
        onStateChanged()
    }

    /**
     * 把单窗格便签组里的 [pageIndex] 拖回上方 Args 组：拆出为上下分屏的顶部结果窗格，
     * 其余便签留在下方窗格，Args 参数便签仍与顶部窗格共享固定的 Args 行。
     */
    fun splitPaneToTop(pageIndex: Int): Boolean {
        val root = splitRoot as? ResultSplitNode.Leaf ?: return false
        if (!isKnownPage(pageIndex)) return false
        val leaf = leafContaining(root, pageIndex) ?: return false
        if (pageIndex !in leaf.pages) return false
        rememberCollapsedRatio(root)
        argsStandalone = false
        if (leaf.pages.size <= 1) {
            // 拖走的正是下方结果组最后一个标签：结果组关闭，标签并入 Args 组铺满内容区
            selectedPage = pageIndex
            syncVisuals()
            onStateChanged()
            return true
        }
        val remaining = leaf.pages.filter { it != pageIndex }
        val keptActive = if (leaf.activePage == pageIndex) remaining.first() else leaf.activePage
        splitRoot = ResultSplitNode.Branch(
            ResultSplitOrientation.TOP_BOTTOM,
            first = ResultSplitNode.Leaf(pageIndex),
            second = ResultSplitNode.Leaf(remaining, keptActive)
        )
        argsStandalone = false
        selectedPage = pageIndex
        syncVisuals()
        onStateChanged()
        return true
    }

    /**
     * 把 [sourcePage] 的便签拖入 [targetPage] 所在窗格的便签组。
     *
     * 源页与目标页在同一窗格时即在组内按 [insertIndex] 重排；在不同窗格时把源页从原组
     * 移出并插入目标组，原组只剩空窗格就收起。来源页也可以尚未在窗格树里（Args 行标签
     * 拖入窗格便签栏），此时直接追加到目标组。被拖页成为该组活动页。
     */
    fun joinPaneTab(sourcePage: Int, targetPage: Int, insertIndex: Int): Boolean {
        if (!isKnownPage(sourcePage) || !isKnownPage(targetPage)) return false
        val root = splitRoot ?: return false
        rememberCollapsedRatio(root)
        val firstLeafBefore = if (root is ResultSplitNode.Branch) root.firstLeaf() else null
        val targetLeaf = leafContaining(root, targetPage) ?: return false
        if (!root.contains(sourcePage)) {
            if (targetLeaf.pages.contains(sourcePage)) return false
            val index = insertIndex.coerceIn(0, targetLeaf.pages.size)
            val newPages = targetLeaf.pages.toMutableList().apply { add(index, sourcePage) }
            splitRoot = normalizeRoot(updateLeaf(root, targetPage) { ResultSplitNode.Leaf(newPages, sourcePage) })
            if (sourcePage in pages.indices) opened.add(sourcePage)
            selectedPage = sourcePage
            syncVisuals()
            onStateChanged()
            return true
        }
        if (sourcePage == targetPage) return false
        val sourceLeaf = leafContaining(root, sourcePage) ?: return false
        if (sourceLeaf === targetLeaf) {
            val others = sourceLeaf.pages.filter { it != sourcePage }
            if (others.isEmpty()) return false
            val index = insertIndex.coerceIn(0, others.size)
            val reordered = others.toMutableList().apply { add(index, sourcePage) }
            if (reordered == sourceLeaf.pages && sourceLeaf.activePage == sourcePage) return false
            splitRoot = normalizeRoot(updateLeaf(root, sourcePage) { ResultSplitNode.Leaf(reordered, sourcePage) })
            selectedPage = sourcePage
            syncVisuals()
            onStateChanged()
            return true
        }
        // 先把来源页移出原窗格（原窗格空了就整块收起），再插入目标窗格的便签组
        val sourceLeafEmptied = sourceLeaf.pages.size <= 1
        var tree: ResultSplitNode? = if (sourceLeafEmptied) {
            updateLeaf(root, sourcePage) { null }
        } else {
            val remaining = sourceLeaf.pages.filter { it != sourcePage }
            val keptActive = if (sourceLeaf.activePage == sourcePage) {
                neighborAfterRemoving(sourceLeaf.pages, sourcePage) ?: remaining.first()
            } else {
                sourceLeaf.activePage
            }
            updateLeaf(root, sourcePage) { ResultSplitNode.Leaf(remaining, keptActive) }
        }
        val targetNow = tree?.let { leafContaining(it, targetPage) } ?: return false
        val index = insertIndex.coerceIn(0, targetNow.pages.size)
        val newPages = targetNow.pages.toMutableList().apply { add(index, sourcePage) }
        tree = updateLeaf(tree, targetPage) { ResultSplitNode.Leaf(newPages, sourcePage) }
        splitRoot = normalizeRoot(tree)
        if (sourceLeafEmptied && firstLeafBefore != null && sourceLeaf === firstLeafBefore) {
            // 首个窗格（Args 所在组）的结果标签被移空：Args 独立成上方窗格，下方保留结果组
            argsStandalone = splitRoot is ResultSplitNode.Leaf
        } else if (splitRoot == null) {
            argsStandalone = false
        }
        selectedPage = sourcePage
        syncVisuals()
        onStateChanged()
        return true
    }

    /**
     * 把 [sourcePage] 的便签拖到 [targetPage] 窗格的 [side] 侧：
     * 先从原窗格便签组移除 [sourcePage]（原窗格空了就收起），再把目标窗格按方向拆成两块，
     * 被拖页面放到落点一侧，其余同组便签、窗格与分割比例保持不变。
     */
    fun splitPaneAt(sourcePage: Int, targetPage: Int, side: ResultSplitSide): Boolean {
        val root = splitRoot ?: return false
        if (sourcePage == targetPage || !root.contains(sourcePage) || !root.contains(targetPage)) return false
        val sourceLeaf = leafContaining(root, sourcePage) ?: return false
        val targetLeaf = leafContaining(root, targetPage) ?: return false
        val incoming = ResultSplitNode.Leaf(sourcePage)
        if (sourceLeaf === targetLeaf) {
            val remaining = sourceLeaf.pages.filter { it != sourcePage }
            if (remaining.isEmpty()) return false
            val keptActive = if (sourceLeaf.activePage == sourcePage) {
                neighborAfterRemoving(sourceLeaf.pages, sourcePage) ?: remaining.first()
            } else {
                sourceLeaf.activePage
            }
            val kept = ResultSplitNode.Leaf(remaining, keptActive)
            val newSplit = ResultSplitNode.Branch(
                orientation = side.orientation,
                first = if (side.incomingFirst) incoming else kept,
                second = if (side.incomingFirst) kept else incoming
            )
            splitRoot = updateLeaf(root, sourcePage) { newSplit } as? ResultSplitNode.Branch
        } else {
            var tree: ResultSplitNode? = if (sourceLeaf.pages.size <= 1) {
                updateLeaf(root, sourcePage) { null }
            } else {
                val remaining = sourceLeaf.pages.filter { it != sourcePage }
                val keptActive = if (sourceLeaf.activePage == sourcePage) {
                    neighborAfterRemoving(sourceLeaf.pages, sourcePage) ?: remaining.first()
                } else {
                    sourceLeaf.activePage
                }
                updateLeaf(root, sourcePage) { ResultSplitNode.Leaf(remaining, keptActive) }
            }
            val targetNow = tree?.let { leafContaining(it, targetPage) } ?: return false
            val newSplit = ResultSplitNode.Branch(
                orientation = side.orientation,
                first = if (side.incomingFirst) incoming else targetNow,
                second = if (side.incomingFirst) targetNow else incoming
            )
            tree = updateLeaf(tree, targetPage) { newSplit }
            splitRoot = tree as? ResultSplitNode.Branch ?: return false
        }
        argsStandalone = false
        selectedPage = sourcePage
        syncVisuals()
        onStateChanged()
        return true
    }

    /** 为分屏窗格顶部便签安装/取下拖动处理器（结果页与额外页面统一接入）。 */
    fun setPaneTabDragHandler(handler: TabDragHandler?) {
        paneDragHandler = handler
        paneHeaders.forEach { it.dragHandler = handler }
        extraPages.values.forEach { it.header.dragHandler = handler }
    }

    /** 设置多窗格分屏时承载各窗格便签栏的外部宿主（Args 行内）。 */
    fun setExternalHeaderHost(host: JComponent?) {
        contentPanel.setExternalHeaderHost(host)
    }

    /** 设置统一分屏时首个窗格左侧的竖排工具栏，让其他窗格占满整行宽度。 */
    fun setFirstPaneSidebar(component: JComponent?) {
        contentPanel.setFirstPaneSidebar(component)
    }

    /** 首个窗格便签栏的左缩进：与分屏前 Args 行的统一缩进对齐（面板 alignContentLeftTo 下发）。 */
    fun setPaneHeaderLeftInset(inset: Int) {
        contentPanel.setPaneHeaderLeftInset(inset)
    }

    /**
     * 当前是否由外部 Args 行承载首个窗格便签栏。
     *
     * 与 [ResultSplitContent.showSplit] 的托管规则一致：左右分屏时每个窗格各自
     * 渲染便签栏（两条便签栏同高），固定的 Args 行整行让位给内容区。
     */
    internal fun hostsFirstPaneHeaderExternally(): Boolean =
        extraPages.isNotEmpty() && splitRoot.hostsFirstPaneHeaderExternally()

    /** 窗格便签组：每块窗格包含的页面下标与当前活动页（按界面顺序）；单页模式为空。 */
    internal data class PaneGroup(val pages: List<Int>, val activePage: Int)

    internal fun paneGroups(): List<PaneGroup> =
        splitRoot?.leaves()?.map { PaneGroup(it.pages, it.activePage) }.orEmpty()

    /** 窗格顶部便签组件对应的页下标；不是当前分屏窗格便签时为 null。 */
    internal fun paneHeaderPageIndex(tab: JComponent): Int? {
        val index = paneHeaders.indexOfFirst { it === tab }
        if (index >= 0) return index.takeIf { splitRoot?.contains(it) == true }
        extraPages.entries.firstOrNull { it.value.header === tab }?.let { entry ->
            return entry.key.takeIf { splitRoot?.contains(it) == true }
        }
        return null
    }

    /** 某页分屏窗格顶部便签的边界（内容容器坐标）；单页模式或未展示时为 null。 */
    internal fun paneHeaderBounds(index: Int): Rectangle? = contentPanel.paneHeaderBounds(index)

    /** 某页所在分屏窗格顶部整条便签栏的边界（内容容器坐标）；单页模式或未展示时为 null。 */
    internal fun paneHeaderBarBounds(index: Int): Rectangle? = contentPanel.paneHeaderBarBounds(index)

    /** 某页分屏窗格内容区的边界（内容容器坐标）；单页模式或未展示时为 null。 */
    internal fun paneBodyBounds(index: Int): Rectangle? = contentPanel.pageBounds(index)

    /** 在目标窗格便签栏中显示拖入便签组的插入占位条；返回占位目标（内容容器坐标）。 */
    internal fun showPaneHeaderDropPlaceholder(
        targetPage: Int,
        sourcePage: Int,
        insertIndex: Int,
        width: Int,
        height: Int
    ): Rectangle? = contentPanel.showPaneHeaderDropPlaceholder(targetPage, sourcePage, insertIndex, width, height)

    /** 清理拖入窗格便签组时的插入占位条。 */
    internal fun clearPaneHeaderDropPlaceholder() {
        contentPanel.clearPaneHeaderDropPlaceholder()
    }

    /** 测试：某页在内容区中的边界；当前未展示时为 null。 */
    internal fun pageBoundsForTest(index: Int): Rectangle? = contentPanel.pageBoundsForTest(index)

    /** 测试：内容容器当前展示的页面下标。 */
    internal fun displayedPagesForTest(): List<Int> = contentPanel.displayedPagesForTest()

    /** 测试：某页分屏窗格顶部该页的便签组件。 */
    internal fun paneHeaderForTest(index: Int): ParameterTab? = paneHeaders.getOrNull(index)

    /** 测试：所有结果页的窗格便签组件（用于统一分屏按标题查找）。 */
    internal fun paneHeaderForTestList(): List<ParameterTab> = paneHeaders

    /** 测试：某页分屏窗格顶部该页的便签边界；单页模式或未展示时为 null。 */
    internal fun paneHeaderBoundsForTest(index: Int): Rectangle? = paneHeaderBounds(index)

    private fun canSplitWith(pageIndex: Int): Boolean {
        if (!isKnownPage(pageIndex)) return false
        if (pageIndex in pages.indices && pageIndex !in opened) return false
        if (selectedPage != -1 && !isKnownPage(selectedPage)) return false
        val root = splitRoot
        if (root != null) return !root.contains(pageIndex)
        // 单页模式下需要至少另一枚已打开标签留在原窗格；拖当前活动页也可以分屏。
        return opened.any { it != pageIndex }
    }

    /**
     * 把页展示到当前结果区。
     *
     * 已在某个窗格便签组里时切到该便签（更新窗格活动页）；尚不在窗格树里时
     * 作为新便签加入当前活动窗格，像 IDEA 编辑器一样保留该窗格原有便签。
     */
    private fun showPage(index: Int) {
        if (!isKnownPage(index)) return
        val changed = selectedPage != index
        var structureChanged = false
        val root = splitRoot
        if (root != null) {
            if (root.contains(index)) {
                val leaf = leafContaining(root, index)
                if (leaf != null && leaf.activePage != index) {
                    splitRoot = updateLeaf(root, index) { leaf.withActive(index) }
                    structureChanged = true
                }
            } else {
                val targetLeaf = root.leaves().firstOrNull { it.containsPage(selectedPage) } ?: root.firstLeaf()
                if (!targetLeaf.pages.contains(index)) {
                    val newLeaf = ResultSplitNode.Leaf(targetLeaf.pages + index, index)
                    splitRoot = normalizeRoot(updateLeaf(root, targetLeaf.pages.first()) { newLeaf })
                    structureChanged = true
                }
            }
        }
        selectedPage = index
        syncVisuals()
        if (changed || structureChanged) {
            onStateChanged()
        }
    }

    /** 按当前激活页刷新左右标签的选中态；参数模式重建标签行后也调用。 */
    fun refreshSelectionVisuals() {
        syncVisuals()
    }

    private fun applySelection(index: Int) {
        val changed = selectedPage != index
        selectedPage = index
        syncVisuals()
        if (changed) {
            onStateChanged()
        }
    }

    private fun syncVisuals() {
        tabButtons.forEachIndexed { i, button -> button.isSelected = i == selectedPage }
        val root = splitRoot
        headerTabButtons.forEachIndexed { i, button ->
            // 传统单页模式由 Args 行标签承载结果页；统一分屏后由各窗格便签承载
            button.isVisible = i in opened && (root == null || !root.contains(i))
            button.isSelected = i == selectedPage
        }
        val activePages = HashSet<Int>()
        root?.leaves()?.forEach { leaf -> activePages += leaf.activePage }
        if (root != null) {
            paneHeaders.forEachIndexed { i, button -> button.isSelected = i in activePages }
            extraPages.forEach { (id, page) -> page.header.isSelected = id in activePages }
        } else {
            paneHeaders.forEachIndexed { i, button -> button.isSelected = i == selectedPage }
            extraPages.forEach { (id, page) -> page.header.isSelected = id == selectedPage }
        }
        if (root == null) {
            argsStandalone = false
        }
        if (root != null && isKnownPage(selectedPage) && root.contains(selectedPage)) {
            // 统一分组模式：上下分屏/单窗格组时首个窗格便签栏托管在 Args 行，
            // 左右分屏时改由各窗格自绘便签栏，两条便签栏才能处于同一水平线
            contentPanel.showSplit(root, hostFirstPaneHeader = extraPages.isNotEmpty())
        } else if (selectedPage in pages.indices) {
            contentPanel.showSingle(selectedPage)
        }
    }

    /** 关闭/移走 [removed] 后优先激活相邻标签（先右后左），与 IDEA 编辑器一致。 */
    private fun neighborAfterRemoving(pages: List<Int>, removed: Int): Int? {
        val pos = pages.indexOf(removed)
        if (pos < 0) return null
        return pages.getOrNull(pos + 1)?.takeIf { it != removed }
            ?: pages.getOrNull(pos - 1)?.takeIf { it != removed }
    }

    /** 找到包含 [pageIndex] 的窗格便签组叶子。 */
    private fun leafContaining(node: ResultSplitNode, pageIndex: Int): ResultSplitNode.Leaf? = when (node) {
        is ResultSplitNode.Leaf -> node.takeIf { it.containsPage(pageIndex) }
        is ResultSplitNode.Branch ->
            leafContaining(node.first, pageIndex) ?: leafContaining(node.second, pageIndex)
    }

    /**
     * 在分屏树中更新包含 [pageIndex] 的叶子：transform 返回新节点，返回 null 表示移除该窗格。
     * 路径上生成新节点以触发视图重建，未变化的分支复用原节点并保留分割比例。
     */
    private fun updateLeaf(
        node: ResultSplitNode?,
        pageIndex: Int,
        transform: (ResultSplitNode.Leaf) -> ResultSplitNode?
    ): ResultSplitNode? {
        if (node == null) return null
        return when (node) {
            is ResultSplitNode.Leaf -> if (node.containsPage(pageIndex)) transform(node) else node
            is ResultSplitNode.Branch -> {
                val first = updateLeaf(node.first, pageIndex, transform)
                val second = updateLeaf(node.second, pageIndex, transform)
                when {
                    first == null -> second
                    second == null -> first
                    first === node.first && second === node.second -> node
                    else -> ResultSplitNode.Branch(
                        node.orientation,
                        first,
                        second,
                        node.currentRatio()
                    )
                }
            }
        }
    }

    /**
     * 只要没有真正的分屏（根节点是单窗格），就收起为普通单页模式：
     * 结果便签回到 Args 同一行，只有根节点为分屏分支时才在窗格顶部显示便签组。
     */
    /** 折叠前记下上下分屏比例，Args 独立窗格沿用原来的上下比例。 */
    private fun rememberCollapsedRatio(root: ResultSplitNode?) {
        if (root is ResultSplitNode.Branch) {
            lastCollapsedRatio = root.currentRatio().coerceIn(0.15f, 0.85f)
        }
    }

    /**
     * 归一化分屏树根节点。
     *
     * 单叶节点保留为“单窗格便签组”，不再自动收拢回 Args 行的普通单页模式：
     * 非 Args 标签页全部并入同一组时，仍保持窗格便签栏与 Args 便签合并后的布局，
     * 不会突然跳回初始状态。只有所有结果页都关闭时根节点才为 null。
     */
    private fun normalizeRoot(node: ResultSplitNode?): ResultSplitNode? = node

    /** 标签条左侧缩进：与导航栏 Method 标签页左对齐，见 [DebugNavigatorPanel.alignContentLeftTo]。 */
    fun setLeftInset(inset: Int) {
        tabStrip.border = JBUI.Borders.empty(LEFT_INSET_TOP, inset, 0, TAB_GAP)
    }

    /** 测试：左侧竖排标签条组件，用于校验左缩进对齐。 */
    internal fun tabStripForTest(): JComponent = tabStrip

    /** 测试：向左侧竖排标签派发鼠标移入/移出事件。 */
    internal fun hoverLeftTabForTest(index: Int, hover: Boolean): Boolean {
        val button = tabButtons.getOrNull(index) ?: return false
        val id = if (hover) MouseEvent.MOUSE_ENTERED else MouseEvent.MOUSE_EXITED
        button.dispatchEvent(
            MouseEvent(button, id, System.currentTimeMillis(), 0, 0, 0, 0, false)
        )
        return true
    }

    /** 测试：左侧竖排标签当前是否处于悬停态。 */
    internal fun leftTabHoveredForTest(index: Int): Boolean =
        tabButtons.getOrNull(index)?.hoveredForTest == true

    /** 测试：左侧竖排标签当前展示的图标。 */
    internal fun leftTabIconForTest(index: Int): Icon? =
        tabButtons.getOrNull(index)?.iconForTest

    /** 测试：组件在竖排入口条中的排列下标。 */
    internal fun tabStripIndexOfForTest(component: Component): Int =
        tabStrip.components.indexOf(component)

    /** 测试：前置控件是否位于分隔线上方、分隔线是否位于首个图标标签上方。 */
    internal fun isLeadingControlAboveTabsForTest(control: Component): Boolean {
        val controlIndex = tabStripIndexOfForTest(control)
        val separatorIndex = leadingSeparator?.let { tabStripIndexOfForTest(it) } ?: -1
        val firstTabIndex = tabButtons.firstOrNull()?.let { tabStripIndexOfForTest(it) } ?: -1
        return controlIndex >= 0 && controlIndex < separatorIndex && separatorIndex < firstTabIndex
    }

    /** 测试：前置控件与图标标签之间的横向分隔线宽度，未布局时为 0。 */
    internal fun leadingSeparatorWidthForTest(): Int = leadingSeparator?.width ?: -1

    companion object {
        /** Result 页下标。 */
        const val RESULT = 0

        /** Script 页下标。 */
        const val SCRIPT = 1

        /** Logs 页下标。 */
        const val LOGS = 2

        /** 标签条顶部留白。 */
        private const val LEFT_INSET_TOP = 2

        /** 标签条与右侧内容区的水平间距。 */
        private const val TAB_GAP = 6
    }
}

/**
 * 竖排入口条顶部前置控件与图标标签之间的横向分隔线：1px 平台边框色，
 * 左右各留少量边距，上下留白由组件高度提供。
 */
private class LeadingSeparator : JComponent() {

    init {
        isOpaque = false
        alignmentX = Component.LEFT_ALIGNMENT
    }

    override fun getPreferredSize(): Dimension =
        Dimension(0, JBUI.scale(SEPARATOR_LINE_HEIGHT + SEPARATOR_VERTICAL_GAP * 2))

    override fun getMaximumSize(): Dimension =
        Dimension(Int.MAX_VALUE, preferredSize.height)

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            val inset = JBUI.scale(SEPARATOR_HORIZONTAL_INSET)
            val lineHeight = JBUI.scale(SEPARATOR_LINE_HEIGHT)
            g2.color = JBColor.border()
            g2.fillRect(inset, (height - lineHeight) / 2, maxOf(0, width - inset * 2), lineHeight)
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        private const val SEPARATOR_LINE_HEIGHT = 1
        private const val SEPARATOR_VERTICAL_GAP = 4
        private const val SEPARATOR_HORIZONTAL_INSET = 4
    }
}

/**
 * 左侧竖排图标标签：选中态为胶囊选中块（与 Args 胶囊一致），未选中态只展示图标，
 * 鼠标移入时显示悬停底色；宽度随标签条拉伸保持一致，点击后在 Args 标签行打开
 * 对应标签页。没有图标时退回展示文字。
 */
private class ResultTab(
    private val label: String,
    private val tabFont: Font,
    tooltip: String,
    private val icon: Icon?,
    private val onClick: () -> Unit
) : JComponent() {

    var isSelected: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            repaint()
        }

    private var hovered = false

    init {
        font = tabFont
        isOpaque = false
        toolTipText = tooltip
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        alignmentX = Component.LEFT_ALIGNMENT
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                updateHovered(true)
            }

            override fun mouseExited(e: MouseEvent) {
                updateHovered(false)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && contains(e.point)) {
                    onClick()
                }
            }
        })
        addComponentListener(object : ComponentAdapter() {
            override fun componentHidden(e: ComponentEvent) {
                clearHoverState()
            }
        })
    }

    /** 清掉悬停态；标签被重新挂载或隐藏时避免残留悬停底色。 */
    internal fun clearHoverState() {
        updateHovered(false)
    }

    override fun addNotify() {
        super.addNotify()
        clearHoverState()
    }

    override fun removeNotify() {
        clearHoverState()
        super.removeNotify()
    }

    private fun updateHovered(value: Boolean) {
        if (hovered == value) return
        hovered = value
        repaint()
    }

    /** 供测试读取鼠标是否悬停在标签上。 */
    val hoveredForTest: Boolean get() = hovered

    /** 供测试读取左侧标签展示的图标。 */
    val iconForTest: Icon? get() = icon

    override fun getPreferredSize(): Dimension {
        if (icon != null) {
            return Dimension(
                maxOf(icon.iconWidth + JBUI.scale(ICON_BUTTON_PADDING_X * 2), JBUI.scale(ICON_BUTTON_WIDTH)),
                maxOf(icon.iconHeight + JBUI.scale(ICON_BUTTON_PADDING_Y * 2), JBUI.scale(ICON_BUTTON_HEIGHT))
            )
        }
        val metrics = getFontMetrics(tabFont)
        val insets = JBUI.insets(5, 8, 5, 8)
        return Dimension(
            metrics.stringWidth(label) + insets.left + insets.right,
            metrics.height + insets.top + insets.bottom
        )
    }

    override fun getMaximumSize(): Dimension =
        Dimension(Int.MAX_VALUE, preferredSize.height)

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            val arc = JBUI.scale(SelectedTabStyle.arc).toFloat()
            // 半像素偏移让 1px 描边落在整像素上，圆角边缘不发虚
            val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
            if (isSelected || hovered) {
                g2.color = if (isSelected) SelectedTabStyle.background else SelectedTabStyle.hoverBackground
                g2.fill(shape)
            }
            if (isSelected) {
                g2.color = SelectedTabStyle.border
                g2.stroke = BasicStroke(1f)
                g2.draw(shape)
            }
            if (icon != null) {
                icon.paintIcon(
                    this,
                    g2,
                    (width - icon.iconWidth) / 2,
                    (height - icon.iconHeight) / 2
                )
            } else {
                g2.font = tabFont
                g2.color = UIUtil.getLabelForeground()
                val metrics = g2.fontMetrics
                g2.drawString(
                    label,
                    (width - metrics.stringWidth(label)) / 2,
                    (height - metrics.height) / 2 + metrics.ascent
                )
            }
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        /** 左侧图标按钮的胶囊尺寸与图标四周留白。 */
        private const val ICON_BUTTON_WIDTH = 32
        private const val ICON_BUTTON_HEIGHT = 24
        private const val ICON_BUTTON_PADDING_X = 8
        private const val ICON_BUTTON_PADDING_Y = 4
    }
}
