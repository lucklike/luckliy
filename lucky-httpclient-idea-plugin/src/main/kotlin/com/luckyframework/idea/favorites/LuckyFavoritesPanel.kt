package com.luckyframework.idea.favorites

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ColorChooser
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.history.DebugCallHistoryTagDialog
import com.luckyframework.idea.debug.history.DebugCallTagColors
import com.luckyframework.idea.spel.LuckyIcons
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.MouseInfo
import java.awt.Point
import java.awt.RenderingHints
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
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
import javax.swing.SwingUtilities
import javax.swing.TransferHandler
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeExpansionListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

/** 收藏树右键菜单的动作位置；平台要求唯一，避免日志输出来源告警。 */
private const val FAVORITES_POPUP_PLACE = "LuckyFavoritesTreePopup"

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

/** 一次收藏树内拖动的来源；收藏夹与接口二选一。 */
private data class FavoriteDragPayload(
    val folderId: String? = null,
    val itemFolderId: String? = null,
    val itemKey: String? = null
)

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

    /** 重建树期间抑制展开状态回写，避免恢复展开时覆盖持久化值。 */
    private var rebuilding = false

    private var disposed = false

    /** 当前拖动的收藏夹/接口；只在同一棵树内使用。 */
    private var dragPayload: FavoriteDragPayload? = null

    /** 拖动悬停的目标行；用于自绘落点描边。 */
    private var dropHighlightNode: DefaultMutableTreeNode? = null

    /**
     * 服务可能在平台加载状态时从后台线程通知；重建树统一回到 EDT。
     *
     * 同一轮事件里的多次修改只排一次刷新，避免新建收藏项时连续重建。
     */
    private val serviceListener: () -> Unit = { reloadFromService() }

    private val newFolderButton = JButton("New Folder", AllIcons.General.Add).apply {
        putClientProperty("JButton.buttonType", "toolbar")
        toolTipText = "Create a favorite folder"
        addActionListener { createFolder() }
    }

    private val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(2))).apply {
        isOpaque = false
        border = JBUI.Borders.emptyBottom(2)
        add(newFolderButton)
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        add(toolbar, BorderLayout.NORTH)
        add(JBScrollPane(tree), BorderLayout.CENTER)
    }

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        // 双击语义由面板自己处理：接口打开调试页，收藏夹展开/折叠
        tree.toggleClickCount = 0
        tree.cellRenderer = Renderer()
        tree.background = UIUtil.getPanelBackground()
        // 拖动只做移动：收藏夹可拖入其它收藏夹，接口可拖入收藏夹/调整位置
        tree.dragEnabled = true
        tree.dropMode = DropMode.ON
        tree.transferHandler = FavoriteTransferHandler()
        installMouseHandler()
        installKeyboardHandler()
        tree.addTreeExpansionListener(
            object : TreeExpansionListener {
                override fun treeExpanded(event: TreeExpansionEvent) = persistExpanded(event, true)

                override fun treeCollapsed(event: TreeExpansionEvent) = persistExpanded(event, false)
            }
        )
        service.addListener(serviceListener)
        reload()
    }

    /** 页签切换到收藏页时调用：订阅已保证实时刷新，这里再兜底一次选中态。 */
    fun onShown() {
        reload()
        tree.requestFocusInWindow()
    }

    /** 当前选中的接口；选中的是收藏夹或空提示时返回 null。 */
    fun selectedFavorite(): LuckyFavoriteItem? = (selectedData() as? ItemNode)?.item

    /** 标题栏 Jump to Source：跳转到当前选中接口的源码。 */
    fun jumpToSourceSelected() {
        selectedFavorite()?.let(onJumpToSource)
    }

    /** 新增收藏后定位到对应收藏夹/接口，给用户明确的落点。 */
    fun revealItem(folderId: String, itemKey: String?) {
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
        val selected = selectedKey()
        rebuilding = true
        try {
            root.removeAllChildren()
            val folders = service.folders()
            if (folders.isEmpty()) {
                root.add(DefaultMutableTreeNode(EmptyNode))
            } else {
                folders.forEach { addFolderNode(root, it) }
            }
            model.reload()
            allFolderNodes().forEach { node ->
                val folder = (node.userObject as? FolderNode)?.folder ?: return@forEach
                if (folder.expanded && node.childCount > 0) {
                    tree.expandPath(TreePath(node.path))
                }
            }
            restoreSelection(selected)
        } finally {
            rebuilding = false
        }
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

    /** 按“子收藏夹在前、接口在后”的固定顺序填充节点。 */
    private fun addFolderNode(parent: DefaultMutableTreeNode, folder: LuckyFavoriteFolder) {
        val folderNode = DefaultMutableTreeNode(FolderNode(folder))
        folder.folders.forEach { addFolderNode(folderNode, it) }
        folder.items.forEach { item ->
            folderNode.add(DefaultMutableTreeNode(ItemNode(folder.id, item)))
        }
        parent.add(folderNode)
    }

    private fun selectedNode(): DefaultMutableTreeNode? =
        tree.selectionPath?.lastPathComponent as? DefaultMutableTreeNode

    private fun selectedData(): FavoriteNode? = selectedNode()?.userObject as? FavoriteNode

    private fun selectedKey(): String? = selectedNode()?.let(::keyOf)

    private fun keyOf(node: DefaultMutableTreeNode): String? = when (val data = node.userObject) {
        is FolderNode -> "folder:${data.folder.id}"
        is ItemNode -> "item:${data.folderId}:${data.item.key}"
        else -> null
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

    // ---------------------------------------------------------------------------------------------
    // 交互
    // ---------------------------------------------------------------------------------------------

    private fun installMouseHandler() {
        tree.addMouseListener(
            object : MouseAdapter() {
                override fun mousePressed(event: MouseEvent) = maybeShowPopup(event)

                override fun mouseReleased(event: MouseEvent) = maybeShowPopup(event)

                override fun mouseClicked(event: MouseEvent) {
                    if (!SwingUtilities.isLeftMouseButton(event) || event.clickCount != 2) {
                        return
                    }
                    val node = nodeAt(event.point) ?: return
                    when (val data = node.userObject) {
                        is ItemNode -> onOpenItem(data.item)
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

    // ---------------------------------------------------------------------------------------------
    // 拖动移动
    // ---------------------------------------------------------------------------------------------

    /**
     * 树内拖动：按住收藏夹/接口拖到目标行。
     *
     * - 收藏夹 → 收藏夹内容（成为子收藏夹）；拖到空白处移回根级；
     * - 接口 → 收藏夹内容；拖到接口上时插入到该接口的位置，可跨收藏夹或排序。
     *
     * 拖动的目标与来源都用节点快照判断；移动写回服务后由监听器统一重建。
     */
    private inner class FavoriteTransferHandler : TransferHandler() {

        override fun getSourceActions(component: JComponent?): Int = MOVE

        override fun createTransferable(component: JComponent?): Transferable? {
            val node = selectedNode() ?: return null
            val payload = when (val data = node.userObject) {
                is FolderNode -> FavoriteDragPayload(folderId = data.folder.id)
                is ItemNode -> FavoriteDragPayload(
                    itemFolderId = data.folderId,
                    itemKey = data.item.key
                )

                else -> return null
            }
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
            val target = (support.dropLocation as? JTree.DropLocation)
                ?.path?.lastPathComponent as? DefaultMutableTreeNode
            val folderId = payload.folderId
            val valid = if (folderId != null) {
                // 收藏夹不能拖进自身或后代
                target == null || !isSameOrDescendant(target, folderId)
            } else {
                target?.userObject is FolderNode || target?.userObject is ItemNode
            }
            updateDropHighlight(if (valid) target else null)
            return valid
        }

        override fun importData(support: TransferSupport): Boolean {
            val payload = dragPayload ?: return false
            val target = (support.dropLocation as? JTree.DropLocation)
                ?.path?.lastPathComponent as? DefaultMutableTreeNode
            val folderId = payload.folderId
            val moved = if (folderId != null) {
                dropFolder(folderId, target)
            } else {
                dropItem(payload, target)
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

    private fun updateDropHighlight(target: DefaultMutableTreeNode?) {
        if (dropHighlightNode === target) {
            return
        }
        dropHighlightNode = target
        tree.repaint()
    }

    private fun dropFolder(folderId: String, target: DefaultMutableTreeNode?): Boolean {
        if (target == null) {
            val moved = service.moveFolder(folderId, null)
            if (moved) {
                revealItem(folderId, null)
            }
            return moved
        }
        if (isSameOrDescendant(target, folderId)) {
            return false
        }
        val parentId = when (val data = target.userObject) {
            is FolderNode -> data.folder.id
            is ItemNode -> data.folderId
            else -> return false
        }
        service.setFolderExpanded(parentId, true)
        val moved = service.moveFolder(folderId, parentId)
        if (moved) {
            revealItem(folderId, null)
        }
        return moved
    }

    private fun dropItem(
        payload: FavoriteDragPayload,
        target: DefaultMutableTreeNode?
    ): Boolean {
        val fromFolderId = payload.itemFolderId ?: return false
        val itemKey = payload.itemKey ?: return false
        return when (val data = target?.userObject) {
            is FolderNode -> {
                service.setFolderExpanded(data.folder.id, true)
                val moved = service.moveItem(fromFolderId, data.folder.id, itemKey)
                if (moved) {
                    revealItem(data.folder.id, itemKey)
                }
                moved
            }

            is ItemNode -> {
                val moved = service.moveItem(
                    fromFolderId,
                    data.folderId,
                    itemKey,
                    itemIndexInFolder(target)
                )
                if (moved) {
                    revealItem(data.folderId, itemKey)
                }
                moved
            }

            else -> false
        }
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

    private fun activateSelection() {
        when (val data = selectedData()) {
            is ItemNode -> onOpenItem(data.item)
            is FolderNode -> selectedNode()?.let(::toggleExpanded)
            else -> Unit
        }
    }

    private fun deleteSelection() {
        when (val data = selectedData()) {
            is FolderNode -> deleteFolder(data.folder)
            is ItemNode -> service.removeItem(data.folderId, data.item.key)
            else -> Unit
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
        tree.selectionPath = TreePath(node.path)
        when (val data = node.userObject) {
            is FolderNode -> showFolderMenu(data.folder, event.x, event.y)
            is ItemNode -> showItemMenu(data, event.x, event.y)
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
        group.add(platformAction("Rename...", AllIcons.Actions.Edit) { renameFolder(folder) })
        group.add(
            platformAction("Folder Icon...", FavoriteIcons.folder(folder.color, folder.icon)) {
                showIconPopup(folder)
            }
        )
        group.add(
            platformAction("Folder Color...", FavoriteIcons.swatch(folder.color)) {
                showFolderColorPopup(folder)
            }
        )
        group.add(platformAction("Folder Font...") { showFontPopup(folder) })
        group.add(Separator.getInstance())
        group.add(folderMoveGroup(folder))
        group.add(Separator.getInstance())
        group.add(platformAction("Delete Folder", AllIcons.Actions.GC) { deleteFolder(folder) })
        showPopup(group, x, y)
    }

    private fun showItemMenu(node: ItemNode, x: Int, y: Int) {
        val group = DefaultActionGroup()
        val tagLabel = if (node.item.tag == null) "Add Tag..." else "Edit Tag..."
        group.add(platformAction(tagLabel, AllIcons.Nodes.Tag) { editItemTag(node) })
        group.add(Separator.getInstance())
        group.add(platformAction("Open Debug", LuckyIcons.Send) { onOpenItem(node.item) })
        group.add(platformAction("Jump to Source", AllIcons.General.Locate) { onJumpToSource(node.item) })
        group.add(Separator.getInstance())
        group.add(moveGroup(node))
        group.add(
            platformAction("Remove from Favorites", AllIcons.Actions.GC) {
                service.removeItem(node.folderId, node.item.key)
            }
        )
        showPopup(group, x, y)
    }

    private fun showEmptyMenu(x: Int, y: Int) {
        val group = DefaultActionGroup()
        group.add(platformAction("New Folder...", AllIcons.General.Add) { createFolder() })
        showPopup(group, x, y)
    }

    private fun showPopup(group: DefaultActionGroup, x: Int, y: Int) {
        ActionManager.getInstance()
            .createActionPopupMenu(FAVORITES_POPUP_PLACE, group)
            .component
            .show(tree, x, y)
    }

    /**
     * 在鼠标位置弹出平台动作菜单。
     *
     * 从右键菜单项打开第二个菜单时延迟到当前事件处理结束，避免前一个菜单
     * 尚未关闭就显示新菜单导致立刻失焦。
     */
    private fun showPopupAtPointer(group: DefaultActionGroup) {
        val pointer = MouseInfo.getPointerInfo()?.location
        val local = if (pointer == null) {
            Point(tree.width / 2, tree.height / 2)
        } else {
            Point(pointer).also { SwingUtilities.convertPointFromScreen(it, tree) }
        }
        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed || !tree.isShowing) {
                return@invokeLater
            }
            val popup = ActionManager.getInstance()
                .createActionPopupMenu(FAVORITES_POPUP_PLACE, group)
            popup.setTargetComponent(tree)
            popup.component.show(tree, local.x, local.y)
        }, ModalityState.any())
    }

    private fun moveGroup(node: ItemNode): DefaultActionGroup {
        val group = DefaultActionGroup("Move to Folder", true)
        val targets = service.allFoldersWithPaths()
            .filter { (folder, _) -> folder.id != node.folderId }
        if (targets.isEmpty()) {
            group.add(platformAction("No Other Folders", enabled = false) {})
            return group
        }
        targets.forEach { (target, label) ->
            group.add(
                platformAction(label, FavoriteIcons.folder(target.color, target.icon)) {
                    service.setFolderExpanded(target.id, true)
                    if (service.moveItem(node.folderId, target.id, node.item.key)) {
                        revealItem(target.id, node.item.key)
                    }
                }
            )
        }
        return group
    }

    /** 收藏夹移动菜单：排除自身与后代，嵌套时可移回根级。 */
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
        service.allFoldersWithPaths()
            .filter { (candidate, _) ->
                candidate.id != folder.id &&
                    folder.findFolder(candidate.id) == null &&
                    candidate.id != currentParent
            }
            .forEach { (target, label) ->
                group.add(
                    platformAction(label, FavoriteIcons.folder(target.color, target.icon)) {
                        service.setFolderExpanded(target.id, true)
                        if (service.moveFolder(folder.id, target.id)) {
                            revealItem(folder.id, null)
                        }
                    }
                )
                added = true
            }
        if (!added) {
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

    /** 收藏夹图标选择：与颜色选择相同的平台列表弹窗。 */
    private fun showIconPopup(folder: LuckyFavoriteFolder) {
        val current = FavoriteFolderIcons.normalize(folder.icon)
        val choices = FavoriteFolderIcons.options.map { (id, name) ->
            IconChoice(id, name, FavoriteIcons.folder(folder.color, id), id == current)
        }
        val popup = JBPopupFactory.getInstance()
            .createPopupChooserBuilder(choices)
            .setRenderer(IconChoiceRenderer())
            .setTitle("Folder Icon")
            .setItemChosenCallback { choice ->
                service.updateFolderIcon(
                    folder.id,
                    choice.id.takeIf { it != FavoriteFolderIcons.DEFAULT }
                )
            }
            .createPopup()
        showAtPointer(popup)
    }

    /**
     * 字体设置：与收藏树右键菜单一致，使用平台 [ActionPopupMenu] 渲染。
     *
     * 四个样式选项用 [ToggleAction] 呈现，勾选状态由平台菜单的勾选列绘制；
     * 每次打开都读取服务中的最新状态，勾选/取消后立即写回。
     */
    private fun showFontPopup(folder: LuckyFavoriteFolder) {
        val folderId = folder.id
        val group = DefaultActionGroup()

        fun addStyle(style: FavoriteFontStyles.Style) {
            group.add(
                object : ToggleAction(style.label) {
                    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

                    override fun isSelected(event: AnActionEvent): Boolean =
                        style in FavoriteFontStyles.parse(service.folder(folderId)?.fontStyle)

                    override fun setSelected(event: AnActionEvent, state: Boolean) {
                        val current = service.folder(folderId) ?: return
                        val styles = FavoriteFontStyles.parse(current.fontStyle).toMutableSet()
                        if (state) {
                            styles += style
                        } else {
                            styles -= style
                        }
                        service.updateFolderFontStyle(
                            folderId,
                            FavoriteFontStyles.serialize(styles)
                        )
                    }
                }
            )
        }

        FavoriteFontStyles.Style.entries.forEach(::addStyle)
        group.add(Separator.getInstance())

        val current = service.folder(folderId) ?: folder
        group.add(
            platformAction(
                "Font Color...",
                FavoriteIcons.swatch(current.fontColor ?: current.color)
            ) {
                service.folder(folderId)?.let(::showFontColorPopup)
            }
        )
        group.add(
            platformAction("Reset Font") {
                service.updateFolderFontStyle(folderId, null)
                service.updateFolderFontColor(folderId, null)
            }
        )
        showPopupAtPointer(group)
    }

    private fun showFolderColorPopup(folder: LuckyFavoriteFolder) = showColorPopup(
        title = "Folder Color",
        value = folder.color,
        fallback = null,
        defaultLabel = "Default",
        onChosen = { service.updateFolderColor(folder.id, it) }
    )

    private fun showFontColorPopup(folder: LuckyFavoriteFolder) = showColorPopup(
        title = "Folder Font Color",
        value = folder.fontColor,
        fallback = folder.color,
        defaultLabel = "Follow Folder Color",
        onChosen = { service.updateFolderFontColor(folder.id, it) }
    )

    /**
     * 颜色选择使用平台 [JBPopupFactory.createPopupChooserBuilder] 列表弹窗。
     *
     * 平台 ActionPopupMenu 的文本不支持自定义颜色（HTML 会被原样显示），
     * 列表渲染器则可以逐项绘制色块与对应颜色的文字。最后一项打开内置调色盘。
     *
     * [fallback] 用于“继承”选项的色块预览：字体颜色未单独设置时显示收藏夹颜色。
     */
    private fun showColorPopup(
        title: String,
        value: String?,
        fallback: String?,
        defaultLabel: String,
        onChosen: (String?) -> Unit
    ) {
        val choices = ArrayList<ColorChoice>()
        choices += ColorChoice(defaultLabel, null, value == null, displayHex = fallback)
        FavoriteColors.palette.forEach { (name, hex) ->
            choices += ColorChoice(
                name,
                hex,
                value.equals(hex, ignoreCase = true),
                displayHex = hex
            )
        }
        // 调色盘选出的颜色不在预设列表里：单独展示一条带对勾的自定义色
        val custom = value?.takeIf { current ->
            FavoriteColors.palette.none { it.second.equals(current, ignoreCase = true) }
        }
        if (custom != null) {
            choices += ColorChoice(
                "Custom (${custom.uppercase()})",
                custom,
                true,
                displayHex = custom
            )
        }
        choices += ColorChoice("Choose Color...", null, false, picker = true)

        val popup = JBPopupFactory.getInstance()
            .createPopupChooserBuilder(choices)
            .setRenderer(ColorChoiceRenderer())
            .setTitle(title)
            .setItemChosenCallback { choice ->
                if (choice.picker) {
                    chooseCustomColor(title, value ?: fallback, onChosen)
                } else {
                    onChosen(choice.hex)
                }
            }
            .createPopup()
        showAtPointer(popup)
    }

    /** 在鼠标位置弹出列表；拿不到指针时回退到树中心。 */
    private fun showAtPointer(popup: JBPopup) {
        val pointer = MouseInfo.getPointerInfo()?.location
        if (pointer == null) {
            popup.showInCenterOf(tree)
            return
        }
        val local = Point(pointer)
        SwingUtilities.convertPointFromScreen(local, tree)
        popup.show(RelativePoint(tree, local))
    }

    /** 打开 IDEA 内置调色盘；取消时保持原颜色。 */
    private fun chooseCustomColor(
        title: String,
        initialHex: String?,
        onChosen: (String) -> Unit
    ) {
        val initial = FavoriteColors.parse(initialHex) ?: UIUtil.getLabelForeground()
        // 平台内置调色盘；该静态入口在 241 API 中标记为 deprecated，但仍是
        // 各版本都能直接使用的稳定入口，内部委托给 ColorChooserService
        @Suppress("DEPRECATION")
        val chosen = ColorChooser.chooseColor(project, tree, title, initial) ?: return
        onChosen(colorHexOf(chosen))
    }

    private fun colorHexOf(color: Color): String =
        String.format(java.util.Locale.ROOT, "#%02X%02X%02X", color.red, color.green, color.blue)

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

    /** 新建收藏夹；[parent] 为空时建在根级。 */
    private fun createFolder(parent: LuckyFavoriteFolder? = null) {
        val name = promptFolderName("New Favorite Folder", null) ?: return
        // 先展开父收藏夹，服务通知触发的重建就能直接看到新子收藏夹
        if (parent != null) {
            service.setFolderExpanded(parent.id, true)
        }
        service.createFolder(name, parentId = parent?.id)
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

    private fun deleteFolder(folder: LuckyFavoriteFolder) {
        val items = totalItems(folder)
        val subfolders = totalFolders(folder)
        val message = buildString {
            append("Delete folder \"${folder.name}\"")
            val details = ArrayList<String>()
            if (items > 0) {
                details += "$items favorite(s)"
            }
            if (subfolders > 0) {
                details += "$subfolders subfolder(s)"
            }
            if (details.isNotEmpty()) {
                append(" and its ").append(details.joinToString(" and "))
            }
            append("?")
        }
        if (Messages.showYesNoDialog(project, message, "Delete Favorite Folder", Messages.getWarningIcon()) !=
            Messages.YES
        ) {
            return
        }
        service.deleteFolder(folder.id)
    }

    private fun totalItems(folder: LuckyFavoriteFolder): Int =
        folder.items.size + folder.folders.sumOf { totalItems(it) }

    private fun totalFolders(folder: LuckyFavoriteFolder): Int =
        folder.folders.size + folder.folders.sumOf { totalFolders(it) }

    // ---------------------------------------------------------------------------------------------
    // 渲染与测试辅助
    // ---------------------------------------------------------------------------------------------

    private inner class Renderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ) {
            val node = value as? DefaultMutableTreeNode ?: return
            when (val data = node.userObject) {
                is FolderNode -> {
                    icon = FavoriteIcons.folder(data.folder.color, data.folder.icon)
                    // 字体颜色单独设置时优先；否则仍跟随收藏夹颜色（最后回退主题色）。
                    // 深色主题下统一提亮，保证彩色文字可读。
                    val color = FavoriteColors.parse(data.folder.fontColor)
                        ?: FavoriteColors.parse(data.folder.color)
                    val displayColor = color?.let {
                        if (JBColor.isBright()) it else brightenForDarkTheme(it)
                    }
                    val styles = FavoriteFontStyles.parse(data.folder.fontStyle)
                    append(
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
                    icon = LuckyIcons.httpMethod(data.item.httpMethod) ?: AllIcons.Nodes.Method
                    append(data.item.methodName, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    data.item.tag?.let { tag ->
                        val base = DebugCallTagColors.parse(tag.color)
                        val color = if (JBColor.isBright()) base else brightenForDarkTheme(base)
                        append(
                            "  ● ${tag.text}",
                            SimpleTextAttributes(SimpleTextAttributes.STYLE_SMALLER, color)
                        )
                    }
                    val detail = data.item.path ?: data.item.signature
                    if (!detail.isNullOrBlank()) {
                        append("  $detail", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    }
                    data.item.componentTitle?.takeIf { it.isNotBlank() }?.let {
                        append("  $it", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
                    }
                }

                EmptyNode -> {
                    icon = null
                    append(
                        "No favorite folders yet. Create one, then right-click an API in Navigator.",
                        SimpleTextAttributes.GRAYED_ATTRIBUTES
                    )
                }

                else -> Unit
            }
        }
    }

    internal fun folderNamesForTest(): List<String> =
        folderNodes().mapNotNull { (it.userObject as? FolderNode)?.folder?.name }

    internal fun itemNamesForTest(folderName: String): List<String> {
        val folderNode = allFolderNodes().firstOrNull {
            (it.userObject as? FolderNode)?.folder?.name == folderName
        } ?: return emptyList()
        return (0 until folderNode.childCount).mapNotNull { index ->
            ((folderNode.getChildAt(index) as? DefaultMutableTreeNode)?.userObject as? ItemNode)
                ?.item?.methodName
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

    private sealed interface FavoriteNode

    private class FolderNode(val folder: LuckyFavoriteFolder) : FavoriteNode

    private class ItemNode(val folderId: String, val item: LuckyFavoriteItem) : FavoriteNode

    private object EmptyNode : FavoriteNode
}

/** 调色板弹窗的一项；[picker] 表示“打开内置调色盘”这一行。 */
private data class ColorChoice(
    val label: String,
    /** 持久化的颜色值；null 表示继承/默认。 */
    val hex: String?,
    val selected: Boolean,
    /** 色块与文字展示用的颜色；“跟随收藏夹颜色”时显示收藏夹颜色。 */
    val displayHex: String? = hex,
    val picker: Boolean = false
)

/**
 * 调色板列表项：色块 + 对应颜色的文字。
 *
 * 平台 ActionPopupMenu 不支持逐项文字颜色，列表弹窗的渲染器可以；
 * 选中背景仍由平台列表绘制，渲染组件保持透明。
 */
private class ColorChoiceRenderer : ListCellRenderer<ColorChoice> {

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
        list: JList<out ColorChoice>?,
        value: ColorChoice,
        index: Int,
        isSelected: Boolean,
        cellHasFocus: Boolean
    ): Component {
        label.text = value.label
        label.icon = if (value.picker) {
            AllIcons.Actions.Colors
        } else {
            FavoriteIcons.swatch(value.displayHex, value.selected)
        }
        val base = FavoriteColors.parse(value.displayHex)
        label.foreground = when {
            base == null -> UIUtil.getLabelForeground()
            JBColor.isBright() -> base
            else -> brightenForDarkTheme(base)
        }
        return panel
    }
}

/** 收藏夹图标选择项；[selected] 在文字后追加对勾。 */
private data class IconChoice(
    val id: String,
    val label: String,
    val icon: Icon,
    val selected: Boolean
)

/** 图标选择列表项：当前收藏夹颜色渲染的图标 + 名称。 */
private class IconChoiceRenderer : ListCellRenderer<IconChoice> {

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
