package com.luckyframework.idea.debug.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 首个窗格便签栏能否托管到外部 Args 行的判定。
 *
 * 只有首个窗格独占顶部整行（沿 first 分支向下没有任何左右分屏）时才允许托管；
 * 一旦首个窗格与右侧兄弟窗格同处一排，两者必须各自在窗格内渲染便签栏才能同高。
 * 判定要遍历整条 first 链路，而不是只看根节点方向——否则「上下分屏后上半区再左右
 * 分屏」时根是 TOP_BOTTOM，首个窗格仍与右侧兄弟并排，却会被错误托管到 Args 行，
 * 导致顶部两组便签栏不在同一水平线上。
 */
class ResultSplitContentTest : BasePlatformTestCase() {

    private fun leaf(page: Int) = ResultSplitNode.Leaf(page)

    private fun branch(
        orientation: ResultSplitOrientation,
        first: ResultSplitNode,
        second: ResultSplitNode
    ) = ResultSplitNode.Branch(orientation, first, second)

    fun testSingleLeafAndNullHostExternally() {
        assertTrue((null as ResultSplitNode?).hostsFirstPaneHeaderExternally())
        assertTrue(leaf(0).hostsFirstPaneHeaderExternally())
    }

    fun testRootLeftRightRendersInsidePane() {
        val root = branch(ResultSplitOrientation.LEFT_RIGHT, leaf(0), leaf(1))
        assertFalse(root.hostsFirstPaneHeaderExternally())
    }

    fun testTopBottomWithFullWidthFirstPaneHostsExternally() {
        // 上下分屏，顶部是独占整行的单窗格 → 首个窗格便签栏托管到 Args 行
        val root = branch(ResultSplitOrientation.TOP_BOTTOM, leaf(0), leaf(1))
        assertTrue(root.hostsFirstPaneHeaderExternally())
    }

    fun testTopBottomNestedTopBottomHostsExternally() {
        // first 链路全是上下分屏，首个窗格始终独占所在水平带 → 允许托管
        val inner = branch(ResultSplitOrientation.TOP_BOTTOM, leaf(0), leaf(1))
        val root = branch(ResultSplitOrientation.TOP_BOTTOM, inner, leaf(2))
        assertTrue(root.hostsFirstPaneHeaderExternally())
    }

    fun testTopBottomWithLeftRightTopRowRendersInsidePane() {
        // 复现分屏 2×2 布局：根是上下分屏，上半区再左右分屏（Args | Logs）。
        // 首个窗格与右侧兄弟同处一排，必须各自渲染便签栏，不能托管到 Args 行。
        val topRow = branch(ResultSplitOrientation.LEFT_RIGHT, leaf(0), leaf(1))
        val bottomRow = branch(ResultSplitOrientation.LEFT_RIGHT, leaf(2), leaf(3))
        val root = branch(ResultSplitOrientation.TOP_BOTTOM, topRow, bottomRow)
        assertFalse(root.hostsFirstPaneHeaderExternally())
    }

    // ---------- 布局快照编解码 ----------

    private fun persistedLeaf(pages: List<Int>, active: Int) = DebugSessionStore.PersistedSplitPane().apply {
        this.pages = pages.toMutableList()
        activePage = active
    }

    private fun persistedBranch(
        orientation: String?,
        first: DebugSessionStore.PersistedSplitPane?,
        second: DebugSessionStore.PersistedSplitPane?,
        ratio: Float = -1f
    ) = DebugSessionStore.PersistedSplitPane().apply {
        this.orientation = orientation
        this.first = first
        this.second = second
        this.ratio = ratio
    }

    fun testPaneRoundTripKeepsStructure() {
        // 2×2 树 → 快照 → 还原：方向、页面归属、活动页、比例全部保持
        val origin = branch(
            ResultSplitOrientation.TOP_BOTTOM,
            branch(ResultSplitOrientation.LEFT_RIGHT, leaf(100), leaf(2)),
            branch(ResultSplitOrientation.LEFT_RIGHT, leaf(0), leaf(1))
        )
        val snapshot = origin.toPersistedPane()
        assertEquals("TOP_BOTTOM", snapshot.orientation)
        val restored = snapshot.toSplitNodeOrNull(setOf(0, 1, 2, 100))
        requireNotNull(restored)
        // 还原后再序列化应与原快照同构
        val again = restored.toPersistedPane()
        assertEquals(snapshot.orientation, again.orientation)
        assertEquals(snapshot.ratio, again.ratio, 0.001f)
        assertEquals(snapshot.pages, again.pages)
        assertEquals(snapshot.activePage, again.activePage)
        requireNotNull(again.first)
        requireNotNull(again.second)
        assertEquals("LEFT_RIGHT", again.first?.orientation)
        assertEquals("LEFT_RIGHT", again.second?.orientation)
        assertEquals(
            listOf(100, 2, 0, 1),
            restored.leaves().flatMap { it.pages }
        )
        assertTrue(restored.hostsFirstPaneHeaderExternally() == origin.hostsFirstPaneHeaderExternally())
    }

    fun testDecodeDropsInvalidPagesAndPrunesEmptyLeaf() {
        // 参数已删导致 ARGS_PARAM 页 id 失效：该叶剔除，分支坍缩为另一侧
        val snapshot = persistedBranch(
            "LEFT_RIGHT",
            persistedLeaf(listOf(1001), 1001),
            persistedLeaf(listOf(0, 2), 2)
        )
        val node = snapshot.toSplitNodeOrNull(setOf(0, 1, 2, 100))
        assertTrue(node is ResultSplitNode.Leaf)
        assertEquals(listOf(0, 2), (node as ResultSplitNode.Leaf).pages)
        assertEquals(2, node.activePage)
    }

    fun testDecodeFallsBackWhenActivePageInvalid() {
        val snapshot = persistedLeaf(listOf(0, 1), active = 99)
        val node = snapshot.toSplitNodeOrNull(setOf(0, 1, 2))
        assertEquals(0, (node as ResultSplitNode.Leaf).activePage)
    }

    fun testDecodeClampsRatio() {
        val snapshot = persistedBranch(
            "TOP_BOTTOM",
            persistedLeaf(listOf(0), 0),
            persistedLeaf(listOf(1), 1),
            ratio = 0.99f
        )
        val node = snapshot.toSplitNodeOrNull(setOf(0, 1, 2)) as ResultSplitNode.Branch
        assertTrue(node.ratio <= 0.95f && node.ratio >= 0.05f)

        val missing = persistedBranch(
            "TOP_BOTTOM",
            persistedLeaf(listOf(0), 0),
            persistedLeaf(listOf(1), 1),
            ratio = -1f
        )
        val fallback = missing.toSplitNodeOrNull(setOf(0, 1, 2)) as ResultSplitNode.Branch
        assertEquals(0.5f, fallback.ratio, 0.001f)
    }

    fun testDecodeRejectsCorruptedOrientationAndEmptyTree() {
        val corrupted = persistedBranch(
            "DIAGONAL",
            persistedLeaf(listOf(0), 0),
            persistedLeaf(listOf(1), 1)
        )
        assertNull(corrupted.toSplitNodeOrNull(setOf(0, 1, 2)))

        val allInvalid = persistedBranch(
            "LEFT_RIGHT",
            persistedLeaf(listOf(1001), 1001),
            persistedLeaf(listOf(1002), 1002)
        )
        assertNull(allInvalid.toSplitNodeOrNull(setOf(0, 1, 2)))
    }
}
