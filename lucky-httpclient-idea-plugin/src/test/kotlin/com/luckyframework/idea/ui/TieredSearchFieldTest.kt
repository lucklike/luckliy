package com.luckyframework.idea.ui

import com.intellij.icons.AllIcons
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.SwingUtilities

/**
 * 多级搜索框：回车把搜索词固化为依附输入框的条件胶囊，清空输入区；
 * 继续输入在当前条件之上追加过滤；胶囊超过输入框一半时折叠较早条件，
 * 移除胶囊后同步更新折叠方案。
 */
class TieredSearchFieldTest : BasePlatformTestCase() {

    fun testEnterCommitsInputIntoConditionChip() {
        val field = TieredSearchField()
        var notifications = 0
        field.addSearchListener { notifications++ }

        field.text = "backend"
        // 模拟在输入框中按回车
        field.textEditor.postActionEvent()

        // 搜索词变成胶囊，输入区清空，过滤词保留在已固化条件中
        assertEquals("", field.text)
        assertEquals(listOf("backend"), field.conditions)
        assertEquals(listOf("backend"), field.queries)
        assertEquals(listOf("backend"), field.visibleConditionsForTest())
        assertEquals(1, field.chipCountForTest())
        assertFalse(field.hasSummaryChipForTest())
        // 输入触发一次通知，回车固化触发一次通知
        assertEquals(2, notifications)
    }

    fun testBlankInputIsNotCommitted() {
        val field = TieredSearchField()
        var notifications = 0
        field.addSearchListener { notifications++ }

        assertFalse(field.commit())
        field.text = "   "
        notifications = 0
        assertFalse(field.commit())

        assertTrue(field.conditions.isEmpty())
        assertTrue(field.queries.isEmpty())
        assertEquals(0, notifications)
    }

    fun testTypingAfterCommitAppendsLiveQuery() {
        val field = TieredSearchField()
        field.text = "backend"
        assertTrue(field.commit())

        field.text = "deleteUser"

        // 已固化条件保持在先，输入框中的搜索词实时追加在后
        assertEquals(listOf("backend"), field.conditions)
        assertEquals(listOf("backend", "deleteUser"), field.queries)

        // 清空输入区后只剩已固化条件
        field.text = ""
        assertEquals(listOf("backend"), field.queries)
    }

    fun testRemoveConditionNotifiesAndRebuildsChips() {
        val field = TieredSearchField()
        commitAll(field, "alpha", "beta", "gamma")
        var notifications = 0
        field.addSearchListener { notifications++ }

        field.removeCondition(1)

        assertEquals(listOf("alpha", "gamma"), field.conditions)
        assertEquals(listOf("alpha", "gamma"), field.visibleConditionsForTest())
        assertEquals(1, notifications)

        // 越界下标忽略
        field.removeCondition(5)
        assertEquals(listOf("alpha", "gamma"), field.conditions)
        assertEquals(1, notifications)
    }

    fun testClearButtonClearsInputText() {
        val field = TieredSearchField()
        var notifications = 0
        field.addSearchListener { notifications++ }
        field.text = "backend"
        notifications = 0

        field.clearTextButtonForTest().doClick()

        assertEquals("", field.text)
        assertTrue(field.queries.isEmpty())
        assertEquals(1, notifications)
    }

    fun testClearAllResetsConditionsAndInputOnce() {
        val field = TieredSearchField()
        commitAll(field, "alpha", "beta")
        field.text = "pending"
        var notifications = 0
        field.addSearchListener { notifications++ }

        field.clearAll()

        assertTrue(field.conditions.isEmpty())
        assertEquals("", field.text)
        assertTrue(field.queries.isEmpty())
        assertEquals(0, field.chipCountForTest())
        assertFalse(field.hasSummaryChipForTest())
        assertEquals(1, notifications)

        // 已为空时再次清空保持静默
        field.clearAll()
        assertEquals(1, notifications)
    }

    fun testChipsBeforeLayoutKeepTailThreeAndFoldEarlier() {
        val field = TieredSearchField()
        assertEquals(0, field.width)
        commitAll(field, "one", "two", "three", "four", "five")

        // 首次布局前宽度未知：保留最后三条，较早的两条折叠进 +N
        assertEquals(listOf("one", "two"), field.hiddenConditionsForTest())
        assertEquals(listOf("three", "four", "five"), field.visibleConditionsForTest())
        assertTrue(field.hasSummaryChipForTest())
        // 一个 +N 胶囊 + 三个条件胶囊
        assertEquals(4, field.chipCountForTest())

        // 移除被折叠的条件后折叠集合同步更新
        field.removeCondition(0)
        assertEquals(listOf("two"), field.hiddenConditionsForTest())
        assertEquals(listOf("three", "four", "five"), field.visibleConditionsForTest())
    }

    fun testPlanFoldsEarliestChipsToFitBudget() {
        val field = TieredSearchField()
        val conditions = listOf("alpha", "beta", "gamma", "delta", "epsilon")
        commitAll(field, *conditions.toTypedArray())

        // 预算足够时全部展示，不出现折叠胶囊
        val wide = field.planForTest(field.budgetForTest(4000))
        assertEquals(conditions, wide.shown)
        assertEquals(0, wide.hidden)

        // 找到恰好只能放下最后两条的预算：更早的条件全部折叠
        val twoTailBudget = (1..4000).first { budget ->
            field.planForTest(budget).shown == conditions.takeLast(2)
        }
        val plan = field.planForTest(twoTailBudget)
        assertEquals(conditions.takeLast(2), plan.shown)
        assertEquals(3, plan.hidden)

        // 预算为 0 时一个条件也放不下，全部折叠
        val collapsed = field.planForTest(0)
        assertTrue(collapsed.shown.isEmpty())
        assertEquals(conditions.size, collapsed.hidden)
    }

    fun testBudgetIsHalfOfFieldContentWidth() {
        val field = TieredSearchField()
        val insets = field.insets
        val expected = (800 - insets.left - insets.right - JBUI.scale(4)) / 2

        assertEquals(expected, field.budgetForTest(800))
        assertEquals(-1, field.budgetForTest(0))
    }

    fun testResizeRelayoutsVisibleChips() {
        val field = TieredSearchField()
        field.setSize(1400, 40)
        commitAll(field, "one", "two", "three", "four", "five")
        field.relayoutForTest()

        // 宽度充足时全部条件直接展示
        assertTrue(field.hiddenConditionsForTest().isEmpty())
        assertEquals(5, field.visibleConditionsForTest().size)
        assertFalse(field.hasSummaryChipForTest())

        // 宽度变窄后较早条件折叠成 +N
        field.setSize(160, 40)
        field.relayoutForTest()
        assertTrue(field.hasSummaryChipForTest())
        assertTrue(field.hiddenConditionsForTest().isNotEmpty())
        assertEquals(
            5,
            field.visibleConditionsForTest().size + field.hiddenConditionsForTest().size
        )
        // 可见条件胶囊之外再多一个 +N 胶囊
        assertEquals(field.visibleConditionsForTest().size + 1, field.chipCountForTest())
    }

    fun testDoubleClickEditsConditionChipInline() {
        val field = TieredSearchField()
        commitAll(field, "backend", "delete")
        var notifications = 0
        field.addSearchListener { notifications++ }

        // 双击第一个胶囊进入原位编辑态，文本框预填原条件
        assertTrue(field.doubleClickConditionChipForTest(0))
        assertTrue(field.isEditingConditionForTest())
        assertEquals("backend", field.activeConditionEditorTextForTest())

        // 修改并提交：条件列表原位更新并通知监听器
        assertTrue(field.setConditionEditorTextForTest("  gateway  "))
        assertTrue(field.commitConditionEditForTest())
        assertFalse(field.isEditingConditionForTest())
        assertEquals(listOf("gateway", "delete"), field.conditions)
        assertEquals(listOf("gateway", "delete"), field.queries)
        assertEquals(listOf("gateway", "delete"), field.visibleConditionsForTest())
        assertEquals(1, notifications)
    }

    fun testCancelOrBlankConditionEditKeepsOriginal() {
        val field = TieredSearchField()
        commitAll(field, "alpha", "beta")
        var notifications = 0
        field.addSearchListener { notifications++ }

        // Esc 取消：编辑文本丢弃，原条件保持
        assertTrue(field.doubleClickConditionChipForTest(0))
        assertTrue(field.setConditionEditorTextForTest("changed"))
        assertTrue(field.cancelConditionEditForTest())
        assertFalse(field.isEditingConditionForTest())
        assertEquals(listOf("alpha", "beta"), field.conditions)
        assertEquals(0, notifications)

        // 空白提交：不改变条件也不通知
        assertTrue(field.doubleClickConditionChipForTest(0))
        assertTrue(field.setConditionEditorTextForTest("   "))
        assertTrue(field.commitConditionEditForTest())
        assertFalse(field.isEditingConditionForTest())
        assertEquals(listOf("alpha", "beta"), field.conditions)
        assertEquals(0, notifications)

        // 与原值相同：不重建也不通知
        assertTrue(field.doubleClickConditionChipForTest(1))
        assertTrue(field.setConditionEditorTextForTest("beta"))
        assertTrue(field.commitConditionEditForTest())
        assertFalse(field.isEditingConditionForTest())
        assertEquals(listOf("alpha", "beta"), field.conditions)
        assertEquals(0, notifications)
    }

    fun testEditVisibleChipAfterFoldingUpdatesCorrectCondition() {
        val field = TieredSearchField()
        commitAll(field, "one", "two", "three", "four", "five")

        // 宽度未知时前两条折叠进 +N，被折叠的条件没有直接展示的胶囊
        assertEquals(listOf("one", "two"), field.hiddenConditionsForTest())
        assertFalse(field.doubleClickConditionChipForTest(0))

        // 下标 2 对应第一条直接展示的胶囊（前面有 +N 胶囊占位）
        assertTrue(field.doubleClickConditionChipForTest(2))
        assertEquals("three", field.activeConditionEditorTextForTest())
        assertTrue(field.setConditionEditorTextForTest("third"))
        assertTrue(field.commitConditionEditForTest())
        assertEquals(listOf("one", "two", "third", "four", "five"), field.conditions)
    }

    fun testFilterSummaryChipInvokesEditCallbackOnDoubleClick() {
        val field = TieredSearchField()
        var edits = 0
        val chip = FilterSummaryChip(
            icon = AllIcons.General.Filter,
            tooltip = "Colors: Red",
            onRemove = {},
            onEdit = { edits++ }
        )
        field.setFilterChips(listOf(chip))

        // 单击不触发编辑，双击触发编辑回调
        chip.dispatchEvent(
            MouseEvent(
                chip, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(),
                0, 1, 1, 1, false, MouseEvent.BUTTON1
            )
        )
        assertEquals(0, edits)
        chip.dispatchEvent(
            MouseEvent(
                chip, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(),
                0, 1, 1, 2, false, MouseEvent.BUTTON1
            )
        )
        assertEquals(1, edits)
    }

    fun testTrailingComponentAndFilterChipsAreHostedInsideField() {
        val field = TieredSearchField()
        assertNull(field.trailingComponentForTest())
        assertEquals(0, field.filterChipCountForTest())
        assertFalse(field.filterChipsVisibleForTest())

        // 尾部组件固定在输入框最右侧
        val filterButton = JButton()
        field.setTrailingComponent(filterButton)
        assertSame(filterButton, field.trailingComponentForTest())
        assertTrue(SwingUtilities.isDescendingFrom(filterButton, field))
        field.setTrailingComponent(null)
        assertNull(field.trailingComponentForTest())

        // 过滤摘要胶囊独立展示，关闭按钮回调清空对应维度
        var colorRemoved = false
        val colorChip = FilterSummaryChip(
            icon = AllIcons.General.Filter,
            tooltip = "Colors: Red",
            removeTooltip = "Clear Color Filter",
            onRemove = { colorRemoved = true }
        )
        val iconChip = FilterSummaryChip(
            icon = AllIcons.General.Filter,
            tooltip = "Icons: Grid",
            removeTooltip = "Clear Icon Filter",
            onRemove = {}
        )
        field.setFilterChips(listOf(colorChip, iconChip))
        assertEquals(2, field.filterChipCountForTest())
        assertTrue(field.filterChipsVisibleForTest())
        assertEquals(listOf("Colors: Red", "Icons: Grid"), field.filterChipTooltipsForTest())
        assertEquals(
            listOf("Clear Color Filter", "Clear Icon Filter"),
            field.filterChipRemoveButtonsForTest().map { it.toolTipText }
        )
        field.filterChipRemoveButtonsForTest()[0].doClick()
        assertTrue(colorRemoved)

        // 空列表隐藏过滤胶囊行，不影响搜索条件胶囊
        field.setFilterChips(emptyList())
        assertEquals(0, field.filterChipCountForTest())
        assertFalse(field.filterChipsVisibleForTest())
    }

    private fun commitAll(field: TieredSearchField, vararg values: String) {
        for (value in values) {
            field.text = value
            assertTrue(field.commit())
        }
    }
}
