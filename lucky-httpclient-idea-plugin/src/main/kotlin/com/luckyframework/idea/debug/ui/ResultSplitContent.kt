package com.luckyframework.idea.debug.ui

import com.intellij.ui.JBColor
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/**
 * 拖动 Result / Script / Logs 标签到内容区时的分屏落点。
 *
 * 图标栏和 Args 行保持不变，被拖标签落到内容区的左/右边缘时创建左右分屏，
 * 落到上/下边缘时创建上下分屏；被拖页面放在落点对应的一侧。
 */
internal enum class ResultSplitSide {
    LEFT,
    RIGHT,
    TOP,
    BOTTOM;

    /** 该落点对应的分屏方向。 */
    val orientation: ResultSplitOrientation
        get() = when (this) {
            LEFT, RIGHT -> ResultSplitOrientation.LEFT_RIGHT
            TOP, BOTTOM -> ResultSplitOrientation.TOP_BOTTOM
        }

    /** 被拖页面是否放在分屏后的第一块（左/上）。 */
    val incomingFirst: Boolean
        get() = this == LEFT || this == TOP
}

/** 内容区分屏方向：上下排列或左右排列。 */
internal enum class ResultSplitOrientation {
    /** 上/下两块，分割线水平，可上下拖动。 */
    TOP_BOTTOM,

    /** 左/右两块，分割线竖直，可左右拖动。 */
    LEFT_RIGHT
}

/**
 * 结果页分屏树：叶子是一个窗格里的可切换便签组，分支记录分屏方向与分割比例。
 *
 * 页面数量最多三个（Result / Script / Logs），一个窗格可以承载多个标签页，
 * 像 IDEA 编辑器的标签组一样点击便签切换当前页；每次增删叶子都返回新的节点，
 * 让内容容器能通过引用变化判断是否需要重建视图。
 */
internal sealed class ResultSplitNode {

    class Leaf(
        val pages: List<Int>,
        val activePage: Int
    ) : ResultSplitNode() {
        constructor(pageIndex: Int) : this(listOf(pageIndex), pageIndex)

        init {
            require(pages.isNotEmpty()) { "pane tab group must contain at least one page" }
            require(activePage in pages) { "active page must belong to pane tab group" }
        }

        /** 当前窗格正在展示的页面下标（便签组中的活动页）。 */
        val pageIndex: Int get() = activePage

        fun containsPage(page: Int): Boolean = page in pages

        fun withActive(page: Int): Leaf =
            if (page == activePage && page in pages) this else Leaf(pages, page)
    }

    class Branch(
        val orientation: ResultSplitOrientation,
        val first: ResultSplitNode,
        val second: ResultSplitNode,
        var ratio: Float = 0.5f
    ) : ResultSplitNode() {
        /** 当前分支对应的分割器；重建视图前用它同步最新的分割比例。 */
        var splitter: DividerGripSplitter? = null

        /** 用户拖动分割条后的比例优先于初始比例。 */
        fun currentRatio(): Float = splitter?.proportion ?: ratio
    }

    /** 该页是否正在分屏窗格的便签组中展示。 */
    fun contains(pageIndex: Int): Boolean = when (this) {
        is Leaf -> containsPage(pageIndex)
        is Branch -> first.contains(pageIndex) || second.contains(pageIndex)
    }

    /** 分屏中的第一个叶子窗格，作为当前活动页不可用时的后备目标。 */
    fun firstLeaf(): Leaf = when (this) {
        is Leaf -> this
        is Branch -> first.firstLeaf()
    }

    /** 按界面从左到右、从上到下的顺序返回所有叶子窗格。 */
    fun leaves(): List<Leaf> = when (this) {
        is Leaf -> listOf(this)
        is Branch -> first.leaves() + second.leaves()
    }
}

/**
 * 分屏树是否允许把首个窗格的便签栏托管到外部固定的 Args 行。
 *
 * 便签栏同高取决于首个窗格是否与右侧兄弟窗格同处一排：只要首个窗格所在的水平带里
 * 存在左右并排的另一块窗格，两者就必须各自在窗格顶部渲染便签栏，才能落在同一水平线上；
 * 此时外部 Args 行让位给内容区。只有首个窗格独占顶部整行（沿 first 分支向下没有任何
 * 左右分屏）时，才把它托管到上方固定的 Args 行。
 *
 * 判定必须遍历从根沿 first 子节点向下的整条链路，而不是只看根节点方向：
 * 例如「上下分屏 → 上半区再左右分屏」时根是 TOP_BOTTOM，但首个窗格仍与右侧兄弟并排，
 * 若只检查根会把首个窗格便签栏错误地托管到 Args 行，导致它比右侧兄弟窗格的便签栏高一整行。
 */
internal fun ResultSplitNode?.hostsFirstPaneHeaderExternally(): Boolean {
    var node: ResultSplitNode? = this
    while (node is ResultSplitNode.Branch) {
        if (node.orientation == ResultSplitOrientation.LEFT_RIGHT) return false
        node = node.first
    }
    return true
}

/** 恢复时分隔比例允许的最窄一侧；超出范围的快照值被钉回该区间。 */
private const val SPLIT_RATIO_LIMIT = 0.05f

/**
 * 分屏树 → 持久化纯数据快照。
 *
 * 分支优先取分割器上的实时比例（[ResultSplitNode.Branch.currentRatio]），
 * 重建视图前把布局写进存储时不会丢失用户刚拖过的比例。
 */
internal fun ResultSplitNode.toPersistedPane(): DebugSessionStore.PersistedSplitPane = when (this) {
    is ResultSplitNode.Leaf -> DebugSessionStore.PersistedSplitPane().apply {
        pages = this@toPersistedPane.pages.toMutableList()
        activePage = this@toPersistedPane.activePage
    }

    is ResultSplitNode.Branch -> DebugSessionStore.PersistedSplitPane().apply {
        orientation = this@toPersistedPane.orientation.name
        ratio = this@toPersistedPane.currentRatio()
        first = this@toPersistedPane.first.toPersistedPane()
        second = this@toPersistedPane.second.toPersistedPane()
    }
}

/**
 * 持久化快照 → 分屏树，边还原边净化；无法还原时返回 null 由调用方降级。
 *
 * 净化规则：叶子只保留 [validPages] 白名单内的页 id（去重），空叶剔除；
 * 活动页失效时取过滤后首页。分支一侧失效时坍缩为另一侧，两侧都失效返回 null；
 * 方向名非法的损坏分支整体丢弃。比例钳制到 [SPLIT_RATIO_LIMIT]..1-[SPLIT_RATIO_LIMIT]，
 * 非法值（≤0 / ≥1，含缺省的 -1）回退 0.5。
 */
internal fun DebugSessionStore.PersistedSplitPane.toSplitNodeOrNull(validPages: Set<Int>): ResultSplitNode? {
    val orientationName = orientation
    if (orientationName == null) {
        val pages = pages.filter { it in validPages }.distinct()
        if (pages.isEmpty()) return null
        return ResultSplitNode.Leaf(
            pages,
            activePage.takeIf { it in pages } ?: pages.first()
        )
    }
    val direction = runCatching { ResultSplitOrientation.valueOf(orientationName) }.getOrNull()
        ?: return null
    val f = first?.toSplitNodeOrNull(validPages)
    val s = second?.toSplitNodeOrNull(validPages)
    return when {
        f == null -> s
        s == null -> f
        else -> ResultSplitNode.Branch(direction, f, s, sanitizePersistedRatio(ratio))
    }
}

/** 快照比例合法性处理：越界钉回允许区间，缺省或非法值用默认 0.5。 */
private fun sanitizePersistedRatio(ratio: Float): Float {
    if (ratio <= 0f || ratio >= 1f) return 0.5f
    return ratio.coerceIn(SPLIT_RATIO_LIMIT, 1f - SPLIT_RATIO_LIMIT)
}

/** 结果页分屏落点判定与分屏预览区域计算。 */
internal object ResultSplitGeometry {

    /** 内容区边缘多宽/多高范围内触发分屏落点。 */
    const val DROP_ZONE_FRACTION = 0.28f

    /**
     * 按指针在内容区内的位置返回分屏落点；指针在中央区域或内容区外时返回 null。
     * 四角同时接近两条边时取归一化距离最近的那条边，避免角落判定来回跳动。
     */
    fun sideAt(point: Point, size: Dimension): ResultSplitSide? {
        val width = size.width
        val height = size.height
        if (width <= 0 || height <= 0) return null
        if (point.x < 0 || point.y < 0 || point.x >= width || point.y >= height) return null
        val left = point.x.toFloat() / width
        val right = (width - point.x).toFloat() / width
        val top = point.y.toFloat() / height
        val bottom = (height - point.y).toFloat() / height
        val nearest = minOf(left, right, top, bottom)
        if (nearest > DROP_ZONE_FRACTION) return null
        return when (nearest) {
            left -> ResultSplitSide.LEFT
            right -> ResultSplitSide.RIGHT
            top -> ResultSplitSide.TOP
            else -> ResultSplitSide.BOTTOM
        }
    }

    /** 分屏预览高亮区域：内容区被落点分出去的那一半。 */
    fun previewBounds(side: ResultSplitSide, contentBounds: Rectangle): Rectangle {
        val halfWidth = contentBounds.width / 2
        val halfHeight = contentBounds.height / 2
        return when (side) {
            ResultSplitSide.LEFT -> Rectangle(
                contentBounds.x,
                contentBounds.y,
                halfWidth,
                contentBounds.height
            )

            ResultSplitSide.RIGHT -> Rectangle(
                contentBounds.x + contentBounds.width - halfWidth,
                contentBounds.y,
                halfWidth,
                contentBounds.height
            )

            ResultSplitSide.TOP -> Rectangle(
                contentBounds.x,
                contentBounds.y,
                contentBounds.width,
                halfHeight
            )

            ResultSplitSide.BOTTOM -> Rectangle(
                contentBounds.x,
                contentBounds.y + contentBounds.height - halfHeight,
                contentBounds.width,
                halfHeight
            )
        }
    }
}

/** 分屏拖动预览的强调色，与 Args 行拖动插入指示线一致。 */
private val SPLIT_PREVIEW_ACCENT = JBColor(Color(0x3574F0), Color(0x548AF7))

/** 在根面板浮层上绘制分屏落点预览：半透明强调色填充 + 2px 描边，[alpha] 控制整体淡入淡出。 */
internal fun paintResultSplitPreview(g: Graphics, bounds: Rectangle, alpha: Float = 1f) {
    val opacity = alpha.coerceIn(0f, 1f)
    if (opacity <= 0.01f || bounds.width <= 1 || bounds.height <= 1) return
    val g2 = g.create() as Graphics2D
    try {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val inset = JBUI.scale(2)
        val x = bounds.x + inset
        val y = bounds.y + inset
        val w = (bounds.width - inset * 2).coerceAtLeast(1)
        val h = (bounds.height - inset * 2).coerceAtLeast(1)
        val arc = JBUI.scale(6).toFloat()
        val shape = RoundRectangle2D.Float(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), arc, arc)
        val accent = SPLIT_PREVIEW_ACCENT
        g2.color = Color(
            accent.red,
            accent.green,
            accent.blue,
            (38 * opacity).roundToInt().coerceIn(0, 255)
        )
        g2.fill(shape)
        g2.color = Color(
            accent.red,
            accent.green,
            accent.blue,
            (215 * opacity).roundToInt().coerceIn(0, 255)
        )
        g2.stroke = BasicStroke(JBUI.scale(2).toFloat())
        g2.draw(shape)
    } finally {
        g2.dispose()
    }
}

/**
 * Result / Script / Logs 页面容器：负责在单页与分屏树之间切换页面宿主。
 *
 * 每个结果页有固定的宿主面板，切换布局时只需要把宿主挂到内容区或分割器上，
 * 页面实例本身（编辑器、滚动位置、日志视图）不会重建；分割比例由分屏树节点
 * 保存，重建视图时也能保留用户拖动过的位置。分屏时每个窗格顶部是一条便签栏，
 * 同一窗格的多个页面像 IDEA 编辑器标签组一样排列并可点击切换。
 */
internal class ResultSplitContent(
    private val paneHeaderForPage: (Int) -> JComponent? = { null }
) : JPanel(BorderLayout()) {

    /** 页面 id → 页面宿主；结果页使用 0..2，Args 等额外页面由面板注册。 */
    private val hosts = LinkedHashMap<Int, JPanel>()

    /** 下一个结果页注册 id（结果页按 addPage 顺序为 0、1、2…）。 */
    private var nextResultPageId = 0

    /** 当前视图模式：单页时记录页面下标，分屏时记录展示的树根引用。 */
    private var showingSplit = false
    private var displayedSingle = -1
    private var displayedRoot: ResultSplitNode? = null

    /** 当前显示拖入便签组的插入占位条的窗格便签栏。 */
    private var placeholderBar: PaneHeaderBar? = null

    /**
     * 多窗格分屏时承载各窗格便签栏的外部宿主（Args 行里位于参数便签右侧）。
     * 设为 null 时窗格便签栏渲染在各自窗格内容顶部。
     */
    private var externalHeaderHost: JComponent? = null

    /** 当前挂在外部宿主上的窗格便签栏，重建视图前用于清理。 */
    private val externalHeaderBars = ArrayList<PaneHeaderBar>()

    /** 当前视图是否把首个（或唯一）窗格的便签栏托管到 Args 行。 */
    private var hostFirstPaneHeader = false

    /** 统一分屏模式下挂在首个窗格左侧的竖排工具栏，避免下方窗格留白。 */
    private var firstPaneSidebar: JComponent? = null

    /** 首个窗格便签栏的左缩进（设备像素），与分屏前 Args 行的统一缩进对齐；0 用默认留白。 */
    private var paneHeaderLeftInset = 0

    /** 用户拖动窗格间分割条改变比例后的回调；面板用它触发布局持久化。 */
    internal var onPaneRatioChanged: (() -> Unit)? = null

    init {
        isOpaque = false
    }

    /** 登记一个结果页；页面宿主在首次展示时才挂到内容区。 */
    fun addPage(page: JComponent) {
        val id = nextResultPageId++
        hosts[id] = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(page, BorderLayout.CENTER)
        }
    }

    /** 注册任意页面（例如 Args 参数页/Args 编辑页），复用统一的窗格宿主。 */
    fun registerPage(id: Int, page: JComponent) {
        val host = JPanel(BorderLayout()).apply {
            isOpaque = false
            (page.parent as? java.awt.Container)?.remove(page)
            add(page, BorderLayout.CENTER)
        }
        hosts.remove(id)?.removeAll()
        hosts[id] = host
    }

    /** 注销页面宿主；页面组件由调用方保留或移走。 */
    fun unregisterPage(id: Int) {
        val host = hosts.remove(id) ?: return
        host.removeAll()
    }

    /** 单页展示 [index]；重复展示同一页时不重建宿主，避免打断编辑器。 */
    fun showSingle(index: Int) {
        val host = hosts[index] ?: return
        if (!showingSplit && displayedSingle == index &&
            componentCount == 1 && getComponent(0) === host
        ) {
            return
        }
        clearPaneHeaderDropPlaceholder()
        clearExternalHeaders()
        removeAll()
        showingSplit = false
        displayedRoot = null
        displayedSingle = index
        hostFirstPaneHeader = false
        add(host, BorderLayout.CENTER)
        revalidate()
        repaint()
    }

    /**
     * 按分屏树展示多个页面；树引用与便签宿主方式都不变时不重建分割器。
     *
     * [hostFirstPaneHeader] 为 true 时把首个（或唯一）窗格的便签栏托管到固定的 Args 行，
     * 窗格内容区不再重复显示这行便签；左右分屏除外，见 [hostsFirstPaneHeaderExternally]。
     * 其余窗格的便签栏始终保留在各自窗格内。
     */
    fun showSplit(root: ResultSplitNode, hostFirstPaneHeader: Boolean = false) {
        // 左右分屏下强制窗格自绘便签栏，保证相邻窗格的便签栏同高
        val hostFirst = hostFirstPaneHeader && root.hostsFirstPaneHeaderExternally()
        if (showingSplit && displayedRoot === root && this.hostFirstPaneHeader == hostFirst) {
            return
        }
        clearPaneHeaderDropPlaceholder()
        clearExternalHeaders()
        captureRatios(root)
        removeAll()
        showingSplit = true
        displayedRoot = root
        displayedSingle = -1
        this.hostFirstPaneHeader = hostFirst
        val host = externalHeaderHost
        if (hostFirst && host != null) {
            // 首个（或唯一）窗格的便签栏托管到固定的 Args 行，避免 Args 行/工具栏移动
            host.removeAll()
            val firstLeaf = root.firstLeaf()
            val headers = firstLeaf.pages.mapNotNull { paneHeaderForPage(it) }
            if (headers.isNotEmpty()) {
                val bar = PaneHeaderBar(compact = true).apply {
                    headers.forEach { header ->
                        (header as? ParameterTab)?.clearHoverState()
                        (header.parent as? java.awt.Container)?.remove(header)
                        add(header)
                    }
                }
                externalHeaderBars += bar
                host.add(bar)
            }
            host.revalidate()
            host.repaint()
            add(
                buildView(root, firstLeaf = firstLeaf, skipFirstLeafHeader = true),
                BorderLayout.CENTER
            )
        } else {
            add(
                buildView(root, firstLeaf = root.firstLeaf(), skipFirstLeafHeader = false),
                BorderLayout.CENTER
            )
        }
        revalidate()
        repaint()
    }

    /** 设置统一分屏时首个窗格左侧的竖排工具栏；下方等其他窗格占满全宽。 */
    fun setFirstPaneSidebar(component: JComponent?) {
        if (firstPaneSidebar === component) return
        firstPaneSidebar = component
        val root = displayedRoot
        if (showingSplit && root != null) {
            val keepHostFirst = hostFirstPaneHeader
            displayedRoot = null
            showSplit(root, keepHostFirst)
        }
    }

    /** 设置首个窗格便签栏的左缩进，使分屏后 Args 便签与分屏前距面板左边缘的间距一致。 */
    fun setPaneHeaderLeftInset(inset: Int) {
        if (paneHeaderLeftInset == inset) return
        paneHeaderLeftInset = inset
        val root = displayedRoot
        if (showingSplit && root != null) {
            val keepHostFirst = hostFirstPaneHeader
            displayedRoot = null
            showSplit(root, keepHostFirst)
        }
    }

    /** 设置分屏时承载首个窗格便签栏的外部宿主（Args 行内参数便签右侧）。 */
    fun setExternalHeaderHost(host: JComponent?) {
        if (externalHeaderHost === host) return
        clearExternalHeaders()
        externalHeaderHost = host
        val root = displayedRoot
        if (showingSplit && root != null) {
            // 宿主变化后按新宿主重建视图；置空引用绕过 showSplit 的引用去重
            val keepHostFirst = hostFirstPaneHeader
            displayedRoot = null
            showSplit(root, keepHostFirst)
        }
    }

    private fun clearExternalHeaders() {
        if (externalHeaderBars.isEmpty() && (externalHeaderHost?.componentCount ?: 0) == 0) return
        for (bar in externalHeaderBars) {
            bar.components.forEach { (it as? ParameterTab)?.clearHoverState() }
            bar.removeAll()
        }
        externalHeaderBars.clear()
        externalHeaderHost?.let { host ->
            if (host.componentCount > 0) {
                host.removeAll()
                host.revalidate()
                host.repaint()
            }
        }
    }

    /** 重新挂载前先记下用户拖动分割条后的比例，避免增删页面时位置回弹。 */
    private fun captureRatios(node: ResultSplitNode) {
        if (node !is ResultSplitNode.Branch) return
        node.splitter?.let { node.ratio = it.proportion }
        captureRatios(node.first)
        captureRatios(node.second)
    }

    private fun buildView(
        node: ResultSplitNode,
        firstLeaf: ResultSplitNode.Leaf,
        skipFirstLeafHeader: Boolean
    ): JComponent = when (node) {
        is ResultSplitNode.Leaf -> buildLeafView(
            node,
            includeHeaders = !(skipFirstLeafHeader && node === firstLeaf),
            isFirstLeaf = node === firstLeaf
        )

        is ResultSplitNode.Branch -> {
            val splitter = DividerGripSplitter(
                node.orientation == ResultSplitOrientation.TOP_BOTTOM,
                node.ratio,
                showGrip = false
            ).apply {
                border = JBUI.Borders.empty()
                firstComponent = buildView(node.first, firstLeaf, skipFirstLeafHeader)
                secondComponent = buildView(node.second, firstLeaf, skipFirstLeafHeader)
                // 拖动分割条将最终比例写回树节点，并通知面板布局已变（去抖落盘）
                addPropertyChangeListener("proportion", PropertyChangeListener {
                    val value = (it.newValue as? Number)?.toFloat() ?: return@PropertyChangeListener
                    if (value == node.ratio) return@PropertyChangeListener
                    node.ratio = value
                    onPaneRatioChanged?.invoke()
                })
            }
            node.splitter = splitter
            splitter
        }
    }

    /**
     * 分屏或标签组窗格顶部带自己的结果标签便签，像 IDEA 编辑器分屏一样
     * 让被拖页面连同便签一起落到新窗格里；单页模式不重复显示便签。
     * 上下分屏/单窗格组时首个窗格便签栏托管到 Args 行，窗格内不再渲染；
     * 左右分屏时每个窗格各自渲染便签栏，两条便签栏才能同高。
     * 首个窗格的竖排工具栏只占便签栏下方的内容区，不挤压便签栏起始位置。
     */
    private fun buildLeafView(
        leaf: ResultSplitNode.Leaf,
        includeHeaders: Boolean,
        isFirstLeaf: Boolean = false
    ): JComponent {
        val host = hosts[leaf.activePage] ?: JPanel(BorderLayout()).apply { isOpaque = false }
        val sidebar = if (isFirstLeaf) firstPaneSidebar else null
        val headerView: JComponent? = if (!includeHeaders) {
            null
        } else {
            val headers = leaf.pages.mapNotNull { paneHeaderForPage(it) }
            if (headers.isEmpty()) {
                null
            } else {
                // 首个窗格（左窗格）沿用分屏前 Args 行的统一左缩进，其余窗格贴齐自身左缘
                val headerBar = PaneHeaderBar(
                    leftInset = if (isFirstLeaf) paneHeaderLeftInset else 0
                ).apply {
                    headers.forEach { header ->
                        (header as? ParameterTab)?.clearHoverState()
                        (header.parent as? java.awt.Container)?.remove(header)
                        add(header)
                    }
                }
                PaneHeaderScroll(headerBar)
            }
        }
        if (headerView == null) {
            // 无窗格内便签栏（单页/托管模式）：竖排工具栏占满窗格左侧
            if (sidebar == null) return host
            (sidebar.parent as? java.awt.Container)?.remove(sidebar)
            return JPanel(BorderLayout()).apply {
                isOpaque = false
                add(sidebar, BorderLayout.WEST)
                add(host, BorderLayout.CENTER)
            }
        }
        (sidebar?.parent as? java.awt.Container)?.remove(sidebar)
        // 便签栏横跨窗格整行，从窗格左边缘起算；竖排工具栏只占内容区左侧，
        // 避免分屏后首个窗格的便签栏被工具栏右推、工具栏上顶到标题行
        val center: JComponent = if (sidebar == null) host else JPanel(BorderLayout()).apply {
            isOpaque = false
            add(sidebar, BorderLayout.WEST)
            add(host, BorderLayout.CENTER)
        }
        return JPanel(BorderLayout()).apply {
            isOpaque = false
            add(headerView, BorderLayout.NORTH)
            add(center, BorderLayout.CENTER)
        }
    }

    private fun topAncestorOf(component: java.awt.Component): java.awt.Component? {
        var current: java.awt.Component? = component
        while (current?.parent != null) {
            current = current.parent
        }
        return current
    }

    private fun locationInAncestor(component: java.awt.Component, ancestor: java.awt.Component): Point? {
        var x = 0
        var y = 0
        var current: java.awt.Component? = component
        while (current != null && current !== ancestor) {
            x += current.x
            y += current.y
            current = current.parent
        }
        return if (current === ancestor) Point(x, y) else null
    }

    /** 组件边界换算到本内容容器坐标；支持便签栏被挂到 Args 行等外部宿主的情况。 */
    private fun boundsRelativeToThis(component: JComponent): Rectangle? {
        val top = topAncestorOf(this) ?: return null
        if (topAncestorOf(component) !== top) return null
        val base = locationInAncestor(this, top) ?: return null
        val location = locationInAncestor(component, top) ?: return null
        return Rectangle(location.x - base.x, location.y - base.y, component.width, component.height)
    }

    /** 组件内坐标换算到本内容容器坐标；组件可能位于 Args 行等外部宿主。 */
    private fun pointRelativeToThis(component: java.awt.Component, x: Int, y: Int): Point? {
        val top = topAncestorOf(this) ?: return null
        if (topAncestorOf(component) !== top) return null
        val base = locationInAncestor(this, top) ?: return null
        val location = locationInAncestor(component, top) ?: return null
        return Point(location.x - base.x + x, location.y - base.y + y)
    }

    /** 某页宿主相对内容容器的边界；当前未展示时为 null。 */
    internal fun pageBounds(index: Int): Rectangle? {
        val host = hosts[index] ?: return null
        if (!SwingUtilities.isDescendingFrom(host, this)) return null
        val location = SwingUtilities.convertPoint(host, 0, 0, this)
        return Rectangle(location.x, location.y, host.width, host.height)
    }

    /** 某页分屏窗格顶部便签相对内容容器的边界；单页模式或未展示时为 null。 */
    internal fun paneHeaderBounds(index: Int): Rectangle? {
        val header = paneHeaderForPage(index) ?: return null
        return boundsRelativeToThis(header)
    }

    /** 某页所在分屏窗格顶部整条便签栏相对内容容器的边界；单页模式或未展示时为 null。 */
    internal fun paneHeaderBarBounds(index: Int): Rectangle? {
        val header = paneHeaderForPage(index) ?: return null
        val bar = header.parent as? PaneHeaderBar ?: return null
        return boundsRelativeToThis(bar)
    }

    /**
     * 在目标窗格的便签栏中为目标插入位置显示占位条；原便签会平滑让位。
     * 返回占位条在内容容器坐标中的目标区域，未命中目标便签栏或源便签与目标同组时为 null。
     */
    internal fun showPaneHeaderDropPlaceholder(
        targetPage: Int,
        sourcePage: Int,
        insertIndex: Int,
        width: Int,
        height: Int
    ): Rectangle? {
        val header = paneHeaderForPage(targetPage) ?: return null
        val bar = header.parent as? PaneHeaderBar ?: return null
        if (paneHeaderForPage(sourcePage)?.parent === bar) return null
        if (placeholderBar != null && placeholderBar !== bar) {
            placeholderBar?.clearPlaceholder()
        }
        val slot = bar.showPlaceholder(width, height, insertIndex)
        if (slot == null) {
            if (placeholderBar === bar) {
                bar.clearPlaceholder()
                placeholderBar = null
            }
            return null
        }
        placeholderBar = bar
        val location = pointRelativeToThis(bar, slot.x, slot.y) ?: return null
        return Rectangle(location.x, location.y, slot.width, slot.height)
    }

    /** 清理拖动过程中在目标窗格便签栏里显示的插入占位条。 */
    internal fun clearPaneHeaderDropPlaceholder() {
        val bar = placeholderBar ?: return
        placeholderBar = null
        bar.clearPlaceholder()
    }

    /** 测试：某页宿主相对内容容器的边界；当前未展示时为 null。 */
    internal fun pageBoundsForTest(index: Int): Rectangle? = pageBounds(index)

    /** 测试：某页分屏窗格顶部的便签边界；单页模式或未展示时为 null。 */
    internal fun paneHeaderBoundsForTest(index: Int): Rectangle? = paneHeaderBounds(index)

    /** 测试：当前分屏或单页展示的页面下标（按界面顺序，每窗格只取活动页）。 */
    internal fun displayedPagesForTest(): List<Int> = when {
        !showingSplit -> if (displayedSingle >= 0) listOf(displayedSingle) else emptyList()
        else -> displayedRoot?.leaves()?.map { it.activePage }.orEmpty()
    }

    /**
     * 首个窗格便签栏里的分组分隔线：把 Args 参数便签条与窗格结果便签分成两个可见的组，
     * 即使结果便签全部并入同一窗格组，也不会看起来像回退到初始的一整条 Args 行。
     */
    private class PaneHeaderSeparator : JComponent() {

        init {
            isOpaque = false
        }

        override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(9), JBUI.scale(16))

        override fun getMaximumSize(): Dimension = preferredSize

        override fun paintComponent(g: Graphics) {
            g.color = JBColor.border()
            val lineWidth = JBUI.scale(1)
            val x = (width - lineWidth) / 2
            val inset = JBUI.scale(3)
            g.fillRect(x, inset, lineWidth, (height - inset * 2).coerceAtLeast(1))
        }
    }

    /**
     * 窗格便签栏的横向滚动容器。
     *
     * 便签栏只排一行，Args 参数便签加上同窗格结果便签超过窗格宽度时横向滚动，
     * 不换行把窗格标题撑成两行；横向滚动条出现时同步增加首选高度，避免裁切便签。
     */
    private class PaneHeaderScroll(view: JComponent) : JBScrollPane(view) {

        private val headerView: JComponent? get() = viewport.view as? JComponent

        /** 当前首选高度是否已计入横向滚动条高度，避免滚动条显隐时反复触发重排。 */
        private var scrollbarReserved = false

        init {
            isOpaque = false
            border = JBUI.Borders.empty()
            viewport.isOpaque = false
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        }

        private fun overflow(currentWidth: Int): Boolean {
            if (currentWidth <= 0) return false
            val preferredWidth = headerView?.preferredSize?.width ?: 0
            return preferredWidth > currentWidth
        }

        override fun getPreferredSize(): Dimension {
            val size = super.getPreferredSize()
            if (overflow(width)) {
                size.height += horizontalScrollBar.preferredSize.height
            }
            return size
        }

        override fun doLayout() {
            super.doLayout()
            // 宽度变化导致横向滚动条显隐时，通知父布局重新分配标题高度，避免裁切便签
            val needScrollbar = overflow(width)
            if (needScrollbar != scrollbarReserved) {
                scrollbarReserved = needScrollbar
                revalidate()
                invalidate()
            }
        }
    }

    /**
     * 窗格顶部的便签栏：同组便签像 IDEA 编辑器标签组一样横向排开，
     * 底部用 1px 边框与内容分隔；复用 [ReorderableTabBar] 的让位动画，
     * 拖入其他窗格便签时通过插入占位条平滑腾出槽位。
     */
    private class PaneHeaderBar(
        private val compact: Boolean = false,
        leftInset: Int = 0
    ) : ReorderableTabBar(JBUI.scale(PANE_TAB_GAP)) {

        private var placeholder: JComponent? = null

        init {
            isOpaque = false
            border = if (compact) {
                // 与 Args 行原 labelTabBar 的左对齐一致：FlowLayout 的 hgap 用负左内边距抵消
                JBUI.Borders.empty(0, -JBUI.scale(PANE_TAB_GAP), 0, PANE_HEADER_RIGHT)
            } else if (leftInset > 0) {
                // 左侧用面板统一的设备像素缩进（与竖排工具栏、分屏前 Args 行对齐），
                // 负左内边距抵消 FlowLayout 的 hgap，首枚便签左缘与分屏前完全一致
                javax.swing.border.EmptyBorder(
                    JBUI.scale(PANE_HEADER_TOP), leftInset - JBUI.scale(PANE_TAB_GAP),
                    JBUI.scale(PANE_HEADER_BOTTOM), JBUI.scale(PANE_HEADER_RIGHT)
                )
            } else {
                // 其余窗格首枚便签贴齐窗格自身左缘：负左内边距抵消 FlowLayout 的 hgap，不留多余空白
                javax.swing.border.EmptyBorder(
                    JBUI.scale(PANE_HEADER_TOP), -JBUI.scale(PANE_TAB_GAP),
                    JBUI.scale(PANE_HEADER_BOTTOM), JBUI.scale(PANE_HEADER_RIGHT)
                )
            }
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            g.color = JBColor.border()
            g.fillRect(0, height - 1, width, 1)
        }

        /** 在 [insertIndex] 处插入一个与源便签等宽的占位条，并让已有便签平滑让位。 */
        fun showPlaceholder(width: Int, height: Int, insertIndex: Int): Rectangle? {
            val visible = components
                .filterIsInstance<JComponent>()
                .filter { it !== placeholder && it.isVisible && it.width > 0 }
            // 首个窗格便签栏最前面的 Args 等全局便签不参与插入位置计算，但占据左侧宽度
            val tabs = visible.filterIsInstance<ParameterTab>()
            if (tabs.isEmpty()) return null
            val clamped = insertIndex.coerceIn(0, tabs.size)
            val tabHeight = tabs.first().height.coerceAtLeast(JBUI.scale(22))
            val slotHeight = if (height > 0) height.coerceAtMost(tabHeight * 2) else tabHeight
            val slotWidth = width.coerceAtLeast(JBUI.scale(24))
            val gap = JBUI.scale(PANE_TAB_GAP)
            val barInsets = getInsets()
            // FlowLayout 在首组件前也留一个 hgap，占位条起点需同步加上，避免负左内边距下画到可视区外
            var slotX = barInsets.left + gap
            for (component in visible) {
                if (component is ParameterTab) break
                slotX += component.width + gap
            }
            for (i in 0 until clamped) {
                slotX += tabs[i].width + gap
            }
            val slotY = tabs.first().y
            val slotComponentIndex = if (clamped < tabs.size) {
                visible.indexOf(tabs[clamped])
            } else {
                visible.size
            }
            val existing = placeholder
            val bar = if (existing == null) {
                JPanel().apply {
                    isOpaque = false
                    preferredSize = Dimension(slotWidth, slotHeight)
                    setBounds(slotX, slotY, slotWidth, slotHeight)
                }.also {
                    placeholder = it
                    add(it, slotComponentIndex)
                }
            } else {
                if (existing.width != slotWidth || existing.height != slotHeight) {
                    existing.preferredSize = Dimension(slotWidth, slotHeight)
                    existing.setSize(slotWidth, slotHeight)
                }
                val currentIndex = components.indexOf(existing)
                if (currentIndex != slotComponentIndex) {
                    remove(existing)
                    add(existing, slotComponentIndex)
                }
                existing
            }
            val order = visible.toMutableList().apply { add(slotComponentIndex, bar) }
            setDragPreview(order)
            return previewTargetBounds(bar) ?: bar.bounds
        }

        fun clearPlaceholder() {
            val bar = placeholder ?: return
            placeholder = null
            remove(bar)
            finishDragPreview()
            revalidate()
            repaint()
        }

        private companion object {
            private const val PANE_HEADER_TOP = 4
            private const val PANE_HEADER_BOTTOM = 3
            private const val PANE_HEADER_RIGHT = 6
            private const val PANE_TAB_GAP = 4
        }
    }
}
