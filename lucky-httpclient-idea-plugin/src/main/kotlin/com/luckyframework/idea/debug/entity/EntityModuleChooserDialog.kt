package com.luckyframework.idea.debug.entity

import com.intellij.icons.AllIcons
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

/**
 * 实体生成目标模块选择弹窗。
 *
 * 以树结构展示项目下的模块：项目为根节点，存在模块分组时按分组层级嵌套，模块为叶子节点；
 * 单选模块，打开时默认展开并定位到 [preferredModuleName] 对应的模块。
 */
internal class EntityModuleChooserDialog(
    private val project: Project,
    modules: List<Module>,
    preferredModuleName: String?
) : DialogWrapper(project) {

    private val rootNode = buildRootNode(project, modules)

    private val treeModel = DefaultTreeModel(rootNode)

    private val moduleTree = Tree(treeModel).apply {
        isRootVisible = true
        showsRootHandles = true
        selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        cellRenderer = ModuleTreeRenderer()
        addTreeSelectionListener { updateOkState() }
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 &&
                    SwingUtilities.isLeftMouseButton(e) &&
                    selectedModuleName != null
                ) {
                    doOKAction()
                }
            }
        })
    }

    private val preferredNode: DefaultMutableTreeNode? =
        findModuleNode(rootNode, preferredModuleName) ?: firstEntryNode(rootNode)

    init {
        title = "Choose Module"
        init()
        selectPreferredModule()
    }

    /** 当前选中的模块名；选中的不是模块节点时为 null。 */
    val selectedModuleName: String?
        get() {
            val node = moduleTree.selectionPath?.lastPathComponent as? DefaultMutableTreeNode
                ?: return null
            return (node.userObject as? ModuleNode.Entry)?.module?.name
        }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
        border = JBUI.Borders.empty(8)
        preferredSize = Dimension(JBUI.scale(420), JBUI.scale(360))
        add(
            JBLabel("Select the module where entity classes will be generated").apply {
                foreground = UIUtil.getLabelDisabledForeground()
            },
            BorderLayout.NORTH
        )
        add(JBScrollPane(moduleTree), BorderLayout.CENTER)
    }

    private fun selectPreferredModule() {
        val target = preferredNode ?: return
        expandAncestors(target)
        val path = treePathOf(target)
        moduleTree.selectionPath = path
        moduleTree.scrollPathToVisible(path)
        updateOkState()
    }

    private fun expandAncestors(node: DefaultMutableTreeNode) {
        val ancestors = ArrayList<DefaultMutableTreeNode>()
        var current = node.parent as? DefaultMutableTreeNode
        while (current != null) {
            ancestors.add(current)
            current = current.parent as? DefaultMutableTreeNode
        }
        ancestors.asReversed().forEach { ancestor ->
            moduleTree.expandPath(treePathOf(ancestor))
        }
    }

    private fun updateOkState() {
        setOKActionEnabled(selectedModuleName != null)
    }

    internal fun createCenterPanelForTest(): JComponent = createCenterPanel()

    internal fun projectRootNameForTest(): String =
        (rootNode.userObject as? ModuleNode.Root)?.displayName.orEmpty()

    internal fun rootChildrenNamesForTest(): List<String> =
        (0 until rootNode.childCount).map { index ->
            val child = rootNode.getChildAt(index) as? DefaultMutableTreeNode
            (child?.userObject as? ModuleNode)?.displayName.orEmpty()
        }

    internal fun moduleNamesInTreeForTest(): List<String> {
        val names = ArrayList<String>()
        fun collect(node: DefaultMutableTreeNode) {
            val entry = node.userObject as? ModuleNode.Entry
            if (entry != null) {
                names.add(entry.module.name)
                return
            }
            for (index in 0 until node.childCount) {
                val child = node.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                collect(child)
            }
        }
        collect(rootNode)
        return names
    }

    internal fun selectedModuleNameForTest(): String? = selectedModuleName

    internal fun okEnabledForTest(): Boolean = isOKActionEnabled

    private sealed class ModuleNode(
        val displayName: String,
        val icon: Icon,
        val tooltip: String
    ) {
        class Root(name: String) : ModuleNode(name, AllIcons.Nodes.Project, "Project")
        class Group(name: String) : ModuleNode(name, AllIcons.Nodes.ModuleGroup, "Module group")
        class Entry(val module: Module) :
            ModuleNode(module.name, AllIcons.Nodes.Module, "Module: ${module.name}")
    }

    private class ModuleTreeRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ) {
            val data = (value as? DefaultMutableTreeNode)?.userObject as? ModuleNode ?: return
            icon = data.icon
            append(
                data.displayName,
                if (data is ModuleNode.Entry) {
                    SimpleTextAttributes.REGULAR_ATTRIBUTES
                } else {
                    SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES
                }
            )
            toolTipText = data.tooltip
        }
    }

    private companion object {
        fun buildRootNode(project: Project, modules: List<Module>): DefaultMutableTreeNode {
            val projectName = project.name.takeIf { it.isNotBlank() } ?: "Project"
            val root = DefaultMutableTreeNode(ModuleNode.Root(projectName))
            val manager = ModuleManager.getInstance(project)
            val groupNodes = HashMap<String, DefaultMutableTreeNode>()
            modules.sortedBy { it.name }.forEach { module ->
                var parent = root
                var prefix = ""
                moduleGroupPath(manager, module).forEach { segment ->
                    prefix = if (prefix.isEmpty()) segment else "$prefix/$segment"
                    val groupNode = groupNodes.getOrPut(prefix) {
                        DefaultMutableTreeNode(ModuleNode.Group(segment)).also { parent.add(it) }
                    }
                    parent = groupNode
                }
                parent.add(DefaultMutableTreeNode(ModuleNode.Entry(module)))
            }
            return root
        }

        fun moduleGroupPath(manager: ModuleManager, module: Module): List<String> {
            val path = runCatching { manager.getModuleGroupPath(module) }.getOrNull() ?: return emptyList()
            return path.toList()
        }

        fun findModuleNode(root: DefaultMutableTreeNode, moduleName: String?): DefaultMutableTreeNode? {
            if (moduleName.isNullOrBlank()) {
                return null
            }
            fun find(node: DefaultMutableTreeNode): DefaultMutableTreeNode? {
                val entry = node.userObject as? ModuleNode.Entry
                if (entry != null) {
                    return if (entry.module.name == moduleName) node else null
                }
                for (index in 0 until node.childCount) {
                    val child = node.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                    find(child)?.let { return it }
                }
                return null
            }
            return find(root)
        }

        fun firstEntryNode(root: DefaultMutableTreeNode): DefaultMutableTreeNode? {
            val entry = root.userObject as? ModuleNode.Entry
            if (entry != null) {
                return root
            }
            for (index in 0 until root.childCount) {
                val child = root.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                firstEntryNode(child)?.let { return it }
            }
            return null
        }

        fun treePathOf(node: DefaultMutableTreeNode): TreePath =
            TreePath(node.path.map { it as Any? }.toTypedArray())
    }
}
