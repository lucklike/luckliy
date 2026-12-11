package com.luckyframework.idea.navigator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Component
import java.awt.Dimension
import javax.swing.JLabel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeCellRenderer
import javax.swing.tree.TreeNode

/**
 * 导航树点击命中：注释折叠后行内容变短，原预览位置变成行尾空白，
 * 点击仍应归属到该行，否则折叠后无法重新展开。
 */
class NavigatorRowHitTest {

    /** 行内容宽度可切换的渲染器，模拟注释折叠前后行宽的变化。 */
    private class WidthRenderer : TreeCellRenderer {
        var contentWidth = 320
        private val label = JLabel()

        override fun getTreeCellRendererComponent(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ): Component {
            label.preferredSize = Dimension(contentWidth, 20)
            return label
        }
    }

    private fun buildTree(renderer: WidthRenderer): JTree {
        val root = DefaultMutableTreeNode("root")
        val module = DefaultMutableTreeNode("module")
        val group = DefaultMutableTreeNode("group")
        val item = DefaultMutableTreeNode("item")
        root.add(module)
        module.add(group)
        group.add(item)
        val tree = JTree(DefaultTreeModel(root))
        tree.isRootVisible = false
        tree.cellRenderer = renderer
        tree.setSize(800, 300)
        var row = 0
        while (row < tree.rowCount) {
            tree.expandRow(row)
            row++
        }
        tree.doLayout()
        return tree
    }

    private fun lastRow(tree: JTree) = tree.getPathForRow(tree.rowCount - 1)!!

    @Test
    fun `click inside rendered content resolves the row exactly`() {
        val tree = buildTree(WidthRenderer())
        val path = lastRow(tree)
        val bounds = tree.getPathBounds(path)!!
        val y = bounds.y + bounds.height / 2
        assertEquals(path, tree.getPathForLocation(bounds.x + bounds.width - 1, y))
        assertEquals(path, navigatorRowAt(tree, bounds.x + bounds.width - 1, y))
    }

    @Test
    fun `tail click falls back to the nearest row`() {
        val tree = buildTree(WidthRenderer())
        val path = lastRow(tree)
        val bounds = tree.getPathBounds(path)!!
        val y = bounds.y + bounds.height / 2
        // 渲染内容右边界之外：精确命中丢失，回退仍应找到该行
        assertNull(tree.getPathForLocation(bounds.x + bounds.width, y))
        assertEquals(path, navigatorRowAt(tree, bounds.x + bounds.width, y))
        assertEquals(path, navigatorRowAt(tree, bounds.x + bounds.width + 80, y))
    }

    @Test
    fun `click at the old preview position still resolves after collapse`() {
        val renderer = WidthRenderer()
        val tree = buildTree(renderer)
        val path = lastRow(tree)
        val expanded = tree.getPathBounds(path)!!
        assertEquals(320, expanded.width)
        // 折叠前鼠标停在预览中部，折叠后这个位置变成行尾空白
        val clickX = expanded.x + expanded.width - 20

        renderer.contentWidth = 80
        (tree.model as DefaultTreeModel).nodeChanged(path.lastPathComponent as TreeNode)
        tree.doLayout()
        val collapsed = tree.getPathBounds(path)!!
        assertEquals(80, collapsed.width)
        assertTrue(clickX > collapsed.x + collapsed.width)

        val y = collapsed.y + collapsed.height / 2
        assertNull(tree.getPathForLocation(clickX, y))
        assertEquals(path, navigatorRowAt(tree, clickX, y))
    }

    @Test
    fun `click on indent keeps the expand arrow semantics`() {
        val tree = buildTree(WidthRenderer())
        val path = lastRow(tree)
        val bounds = tree.getPathBounds(path)!!
        val y = bounds.y + bounds.height / 2
        assertNull(navigatorRowAt(tree, bounds.x - 1, y))
    }

    @Test
    fun `click below the last row hits nothing`() {
        val tree = buildTree(WidthRenderer())
        val path = lastRow(tree)
        val bounds = tree.getRowBounds(tree.getRowForPath(path))!!
        val y = bounds.y + bounds.height + 5
        assertNull(navigatorRowAt(tree, bounds.x + 10, y))
    }
}
