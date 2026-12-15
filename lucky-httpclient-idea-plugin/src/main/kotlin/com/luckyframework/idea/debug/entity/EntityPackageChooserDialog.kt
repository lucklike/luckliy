package com.luckyframework.idea.debug.entity

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.jps.model.java.JavaSourceRootType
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

/** 包选择结果：所选包所属的模块名与完整包名。 */
internal data class EntityPackageSelection(
    val moduleName: String,
    val packageName: String
)

/** 包选择器展示的一个模块及其 Java 源码根下的全部包名。 */
internal data class EntityModulePackages(
    val moduleName: String,
    val packages: List<String>
)

/** 从各模块的 Java 源码根收集包名，供包选择树按模块展示。 */
internal object EntityPackageIndex {

    /** 在后台读操作语义下收集每个模块源码根下的包名（按字母排序）。 */
    fun collect(project: Project, modules: List<Module>): List<EntityModulePackages> =
        ReadAction.compute<List<EntityModulePackages>, RuntimeException> {
            modules.sortedBy { it.name }.map { module ->
                EntityModulePackages(module.name, collectPackages(module))
            }
        }

    private fun collectPackages(module: Module): List<String> {
        val packages = sortedSetOf<String>()
        val roots = ModuleRootManager.getInstance(module).getSourceRoots(JavaSourceRootType.SOURCE)
        roots.filter { it.isDirectory }.forEach { root ->
            collectFromDirectory(root, "", packages)
        }
        return packages.toList()
    }

    private fun collectFromDirectory(directory: VirtualFile, prefix: String, out: MutableSet<String>) {
        val children = directory.children ?: return
        for (child in children) {
            if (!child.isDirectory) {
                continue
            }
            val name = child.name
            if (!EntityJavaNames.isValidIdentifier(name)) {
                continue
            }
            val packageName = if (prefix.isEmpty()) name else "$prefix.$name"
            out.add(packageName)
            collectFromDirectory(child, packageName, out)
        }
    }
}

/**
 * 实体生成目标包选择弹窗。
 *
 * 树结构顶层为项目模块，模块下按层级展示 Java 源码根中的包；只能确认选中包节点。
 * 打开时默认展开并展示 [preferredModuleName] 对应的模块，若该模块下存在 [preferredPackage]
 * 则同时选中并定位到该包。
 */
internal class EntityPackageChooserDialog(
    project: Project,
    private val modulePackages: List<EntityModulePackages>,
    private val preferredModuleName: String?,
    private val preferredPackage: String?
) : DialogWrapper(project) {

    private val rootNode = buildRootNode(modulePackages)

    private val treeModel = DefaultTreeModel(rootNode)

    private val packageTree = Tree(treeModel).apply {
        isRootVisible = false
        showsRootHandles = true
        selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        cellRenderer = PackageTreeRenderer()
        addTreeSelectionListener { updateOkState() }
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 &&
                    SwingUtilities.isLeftMouseButton(e) &&
                    selectedSelection != null
                ) {
                    doOKAction()
                }
            }
        })
    }

    /** 当前选中的包；选中的是模块节点时为 null。 */
    val selectedSelection: EntityPackageSelection?
        get() {
            val node = packageTree.selectionPath?.lastPathComponent as? DefaultMutableTreeNode
                ?: return null
            return (node.userObject as? PackageNode.Package)?.toSelection()
        }

    init {
        title = "Choose Package"
        init()
        selectPreferred()
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
        border = JBUI.Borders.empty(8)
        preferredSize = Dimension(JBUI.scale(420), JBUI.scale(400))
        add(
            JBLabel("Select a package from the project modules").apply {
                foreground = UIUtil.getLabelDisabledForeground()
            },
            BorderLayout.NORTH
        )
        add(JBScrollPane(packageTree), BorderLayout.CENTER)
    }

    private fun selectPreferred() {
        val moduleNode = findModuleNode(rootNode, preferredModuleName)
            ?: firstModuleNode(rootNode)
            ?: return
        expandAncestors(moduleNode)
        packageTree.expandPath(treePathOf(moduleNode))
        val preferred = preferredPackage?.trim().orEmpty()
        val packageNode = if (preferred.isEmpty()) {
            null
        } else {
            findPackageNode(moduleNode, preferred)
        }
        if (packageNode != null) {
            expandAncestors(packageNode)
        }
        val target = packageNode ?: moduleNode
        val path = treePathOf(target)
        packageTree.selectionPath = path
        packageTree.scrollPathToVisible(path)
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
            packageTree.expandPath(treePathOf(ancestor))
        }
    }

    private fun updateOkState() {
        setOKActionEnabled(selectedSelection != null)
    }

    internal fun createCenterPanelForTest(): JComponent = createCenterPanel()

    internal fun topLevelModuleNamesForTest(): List<String> =
        (0 until rootNode.childCount).mapNotNull { index ->
            val child = rootNode.getChildAt(index) as? DefaultMutableTreeNode
            (child?.userObject as? PackageNode.Module)?.moduleName
        }

    internal fun childPackageSegmentsForTest(moduleName: String, parentPackage: String?): List<String> {
        val moduleNode = findModuleNodeByRoot(moduleName) ?: return emptyList()
        val parentNode = if (parentPackage.isNullOrBlank()) {
            moduleNode
        } else {
            findPackageNode(moduleNode, parentPackage) ?: return emptyList()
        }
        return (0 until parentNode.childCount).mapNotNull { index ->
            val child = parentNode.getChildAt(index) as? DefaultMutableTreeNode
            (child?.userObject as? PackageNode.Package)?.segment
        }
    }

    internal fun selectedModuleNameForTest(): String? {
        val node = packageTree.selectionPath?.lastPathComponent as? DefaultMutableTreeNode
            ?: return null
        return when (val data = node.userObject) {
            is PackageNode.Module -> data.moduleName
            is PackageNode.Package -> data.moduleName
            else -> null
        }
    }

    internal fun selectedPackageNameForTest(): String? = selectedSelection?.packageName

    internal fun okEnabledForTest(): Boolean = isOKActionEnabled

    internal fun isModuleExpandedForTest(moduleName: String): Boolean {
        val node = findModuleNodeByRoot(moduleName) ?: return false
        return packageTree.isExpanded(treePathOf(node))
    }

    private fun findModuleNodeByRoot(moduleName: String): DefaultMutableTreeNode? =
        findModuleNode(rootNode, moduleName)

    private sealed class PackageNode(
        val displayName: String,
        val icon: Icon
    ) {
        object Root : PackageNode("", AllIcons.Nodes.Project)

        class Module(val moduleName: String) :
            PackageNode(moduleName, AllIcons.Nodes.Module)

        class Package(
            val moduleName: String,
            val packageName: String,
            val segment: String
        ) : PackageNode(segment, AllIcons.Nodes.Package) {
            fun toSelection(): EntityPackageSelection =
                EntityPackageSelection(moduleName, packageName)
        }
    }

    private class PackageTreeRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ) {
            val data = (value as? DefaultMutableTreeNode)?.userObject as? PackageNode ?: return
            when (data) {
                PackageNode.Root -> Unit
                is PackageNode.Module -> {
                    icon = data.icon
                    append(data.displayName, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    toolTipText = "Module: ${data.displayName}"
                }
                is PackageNode.Package -> {
                    icon = data.icon
                    append(data.displayName, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    toolTipText = data.packageName
                }
            }
        }
    }

    private companion object {
        fun buildRootNode(modules: List<EntityModulePackages>): DefaultMutableTreeNode {
            val root = DefaultMutableTreeNode(PackageNode.Root)
            modules.sortedBy { it.moduleName }.forEach { module ->
                val moduleNode = DefaultMutableTreeNode(PackageNode.Module(module.moduleName))
                root.add(moduleNode)
                val packageNodes = HashMap<String, DefaultMutableTreeNode>()
                module.packages.sorted().forEach { pkg ->
                    var parent = moduleNode
                    var currentPath = ""
                    pkg.split('.').forEach { segment ->
                        currentPath = if (currentPath.isEmpty()) segment else "$currentPath.$segment"
                        val existing = packageNodes[currentPath]
                        if (existing != null) {
                            parent = existing
                        } else {
                            val node = DefaultMutableTreeNode(
                                PackageNode.Package(module.moduleName, currentPath, segment)
                            )
                            parent.add(node)
                            packageNodes[currentPath] = node
                            parent = node
                        }
                    }
                }
            }
            return root
        }

        fun findModuleNode(root: DefaultMutableTreeNode, moduleName: String?): DefaultMutableTreeNode? {
            if (moduleName.isNullOrBlank()) {
                return null
            }
            for (index in 0 until root.childCount) {
                val child = root.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                val data = child.userObject as? PackageNode.Module ?: continue
                if (data.moduleName == moduleName) {
                    return child
                }
            }
            return null
        }

        fun firstModuleNode(root: DefaultMutableTreeNode): DefaultMutableTreeNode? {
            for (index in 0 until root.childCount) {
                val child = root.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                if (child.userObject is PackageNode.Module) {
                    return child
                }
            }
            return null
        }

        fun findPackageNode(moduleNode: DefaultMutableTreeNode, packageName: String): DefaultMutableTreeNode? {
            for (index in 0 until moduleNode.childCount) {
                val child = moduleNode.getChildAt(index) as? DefaultMutableTreeNode ?: continue
                val data = child.userObject as? PackageNode.Package ?: continue
                if (data.packageName == packageName) {
                    return child
                }
                findPackageNode(child, packageName)?.let { return it }
            }
            return null
        }

        fun treePathOf(node: DefaultMutableTreeNode): TreePath =
            TreePath(node.path.map { it as Any? }.toTypedArray())
    }
}
