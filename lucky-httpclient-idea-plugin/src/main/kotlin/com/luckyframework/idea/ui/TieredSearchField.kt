package com.luckyframework.idea.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.JBColor
import com.intellij.ui.ScreenUtil
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * 多级搜索框：圆角外框内嵌搜索图标、可选前置/尾部组件、过滤摘要胶囊、已固化的
 * 搜索条件胶囊与输入区。
 *
 * 在输入框中输入搜索词后按回车，当前搜索词固化为一个依附在输入框内的胶囊，
 * 输入框清空；继续输入是在已有条件之上追加过滤（各条件 AND 叠加）。点击胶囊
 * 上的关闭按钮可单独移除该条件；双击胶囊可原位编辑条件文本，回车或失焦
 * 提交，Esc 取消。胶囊总宽超过输入框可用宽度一半时，把较早的
 * 条件折叠成 `+N` 胶囊，点击弹出带编号的条件列表，可逐条查看与移除。
 *
 * 过滤摘要胶囊通过 [setFilterChips] 注入，显示在搜索图标之后、搜索条件胶囊之前，
 * 不参与搜索条件折叠；尾部组件通过 [setTrailingComponent] 注入，固定贴在输入框
 * 最右侧。
 *
 * 过滤词统一从 [queries] 读取：已固化条件在前，输入框当前搜索词在后，均为已去
 * 首尾空白的非空字符串。文本或条件变化时通过 [addSearchListener] 通知调用方。
 */
internal class TieredSearchField : JPanel(BorderLayout()) {

    /** 文本编辑区；对外暴露占位提示与按键监听。 */
    val textEditor = JBTextField().apply {
        columns = 15
        isOpaque = false
        border = JBUI.Borders.empty()
    }

    /** 文本清空按钮：只有输入了过滤词时才出现，与平台搜索框一致。 */
    private val clearTextButton = JButton(AllIcons.Actions.Close).apply {
        toolTipText = "Clear filter"
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(18, 18)
        isVisible = false
        // 显式指向搜索框：JButton 自身也有 text 属性，否则只会改按钮文字
        addActionListener { this@TieredSearchField.text = "" }
    }

    /** 前置组件插槽：用于把方法过滤胶囊等外部组件贴在搜索图标右侧。 */
    private val leadingSlot = JPanel(BorderLayout()).apply { isOpaque = false }

    private var leadingComponent: JComponent? = null

    /** 尾部组件插槽：用于把过滤按钮等外部组件贴在输入框最右侧。 */
    private val trailingSlot = JPanel(BorderLayout()).apply {
        isOpaque = false
    }

    private var trailingComponent: JComponent? = null

    /** 过滤摘要胶囊行：颜色/图标等过滤条件的胶囊，始终完整展示不参与折叠。 */
    private val filterChipsPanel = JPanel(FlowLayout(FlowLayout.LEFT, CHIP_GAP, 0)).apply {
        isOpaque = false
        isVisible = false
    }

    /** 已固化的搜索条件，按固化顺序排列。 */
    private val conditionsInternal = ArrayList<String>()

    /** 已固化的搜索条件胶囊行：放不下时折叠较早的条件。 */
    private val conditionsPanel = JPanel(FlowLayout(FlowLayout.LEFT, CHIP_GAP, 0)).apply {
        isOpaque = false
        isVisible = false
    }

    private val leadingRow = JPanel(GridBagLayout()).apply { isOpaque = false }

    /** 搜索词或条件变化时的回调列表。 */
    private val searchListeners = ArrayList<() -> Unit>()

    /** 程序改动文本（固化/清空）时抑制文档监听的通知，避免重复刷新。 */
    private var suppressNotify = false

    /** 当前展示方案：直接显示的尾部条件与折叠条数。 */
    private var currentPlan = ConditionPlan(emptyList(), 0)

    /** 条件胶囊宽度缓存：宽度只与条件文本相关。 */
    private val chipWidthCache = HashMap<String, Int>()

    /** `+N` 胶囊宽度缓存：宽度只与折叠条数相关。 */
    private val summaryWidthCache = HashMap<Int, Int>()

    init {
        isOpaque = false
        border = JBUI.Borders.empty(3, 8, 3, 8)
        leadingRow.add(
            JBLabel(AllIcons.Actions.Search),
            GridBagConstraints().apply {
                gridx = 0
                gridy = 0
                insets = JBUI.insets(0, 0, 0, 4)
            }
        )
        leadingRow.add(
            leadingSlot,
            GridBagConstraints().apply {
                gridx = 1
                gridy = 0
                insets = JBUI.insets(0)
            }
        )
        leadingRow.add(
            filterChipsPanel,
            GridBagConstraints().apply {
                gridx = 2
                gridy = 0
                anchor = GridBagConstraints.WEST
                insets = JBUI.insets(0)
            }
        )
        leadingRow.add(
            conditionsPanel,
            GridBagConstraints().apply {
                gridx = 3
                gridy = 0
                anchor = GridBagConstraints.WEST
                insets = JBUI.insets(0)
            }
        )
        add(leadingRow, BorderLayout.WEST)
        add(textEditor, BorderLayout.CENTER)
        val trailingRow = JPanel(BorderLayout()).apply { isOpaque = false }
        trailingRow.add(clearTextButton, BorderLayout.WEST)
        trailingRow.add(trailingSlot, BorderLayout.EAST)
        add(trailingRow, BorderLayout.EAST)

        textEditor.addFocusListener(object : FocusAdapter() {
            override fun focusGained(event: FocusEvent) = repaint()

            override fun focusLost(event: FocusEvent) = repaint()
        })
        textEditor.addActionListener { commit() }
        textEditor.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(event: DocumentEvent) {
                syncClearButton()
                notifyIfNeeded()
            }

            override fun removeUpdate(event: DocumentEvent) {
                syncClearButton()
                notifyIfNeeded()
            }

            override fun changedUpdate(event: DocumentEvent) = Unit
        })
        val focusOnClick = object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                textEditor.requestFocusInWindow()
            }
        }
        addMouseListener(focusOnClick)
        leadingRow.addMouseListener(focusOnClick)
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) = rebuildConditions()
        })
    }

    /** 文本框内容；接口与平台搜索框的文本属性保持一致。 */
    var text: String
        get() = textEditor.text
        set(value) {
            textEditor.text = value
        }

    /** 当前已固化的搜索条件（不含输入框中的搜索词）。 */
    val conditions: List<String>
        get() = conditionsInternal.toList()

    /** 当前生效的全部搜索条件：已固化条件在前，输入框中的搜索词在后。 */
    val queries: List<String>
        get() {
            val result = ArrayList<String>(conditionsInternal.size + 1)
            result += conditionsInternal
            val current = textEditor.text.trim()
            if (current.isNotEmpty()) {
                result += current
            }
            return result
        }

    /** 搜索词或已固化条件变化时回调。 */
    fun addSearchListener(listener: () -> Unit) {
        searchListeners += listener
    }

    /**
     * 回车固化当前搜索词为条件胶囊并清空输入框。
     *
     * 输入为空白时不产生任何变化并返回 false；固化成功后通知监听器。
     */
    fun commit(): Boolean {
        val value = textEditor.text.trim()
        if (value.isEmpty()) {
            return false
        }
        conditionsInternal += value
        suppressNotify = true
        try {
            textEditor.text = ""
        } finally {
            suppressNotify = false
        }
        rebuildConditions(force = true)
        notifySearchListeners()
        return true
    }

    /** 移除指定下标的已固化条件；下标无效时忽略。 */
    fun removeCondition(index: Int) {
        if (index !in conditionsInternal.indices) {
            return
        }
        conditionsInternal.removeAt(index)
        rebuildConditions(force = true)
        notifySearchListeners()
    }

    /** 编辑指定下标的已固化条件；空白或与原值相同则忽略。 */
    private fun updateCondition(index: Int, value: String) {
        if (index !in conditionsInternal.indices) {
            return
        }
        val next = value.trim()
        if (next.isEmpty() || next == conditionsInternal[index]) {
            return
        }
        conditionsInternal[index] = next
        rebuildConditions(force = true)
        notifySearchListeners()
    }

    /** 清空已固化条件与输入框文本；没有任何内容时保持静默。 */
    fun clearAll() {
        if (conditionsInternal.isEmpty() && textEditor.text.isEmpty()) {
            return
        }
        val hadConditions = conditionsInternal.isNotEmpty()
        suppressNotify = true
        try {
            conditionsInternal.clear()
            textEditor.text = ""
        } finally {
            suppressNotify = false
        }
        if (hadConditions) {
            rebuildConditions(force = true)
        }
        notifySearchListeners()
    }

    /** 设置搜索图标右侧的前置组件；null 表示移除。 */
    fun setLeadingComponent(component: JComponent?) {
        if (leadingComponent === component) {
            return
        }
        leadingComponent?.let { leadingSlot.remove(it) }
        leadingComponent = component
        if (component != null) {
            leadingSlot.add(component, BorderLayout.CENTER)
        }
        refreshLeading()
    }

    /** 前置组件可见性或文案变化后刷新布局。 */
    fun refreshLeading() {
        leadingSlot.revalidate()
        leadingRow.revalidate()
        revalidate()
        repaint()
    }

    /** 设置输入框最右侧的尾部组件（如文件夹过滤按钮）；null 表示移除。 */
    fun setTrailingComponent(component: JComponent?) {
        if (trailingComponent === component) {
            return
        }
        trailingComponent?.let { trailingSlot.remove(it) }
        trailingComponent = component
        if (component != null) {
            trailingSlot.add(component, BorderLayout.CENTER)
        }
        trailingSlot.revalidate()
        revalidate()
        repaint()
    }

    /**
     * 设置输入框内的过滤摘要胶囊列表；空列表时隐藏胶囊行。
     *
     * 胶囊由调用方按当前过滤条件构建，每次变化替换整行组件，避免复用过期图标。
     */
    fun setFilterChips(chips: List<JComponent>) {
        filterChipsPanel.removeAll()
        chips.forEach { filterChipsPanel.add(it) }
        filterChipsPanel.isVisible = chips.isNotEmpty()
        filterChipsPanel.revalidate()
        leadingRow.revalidate()
        revalidate()
        repaint()
    }

    override fun requestFocusInWindow(): Boolean = textEditor.requestFocusInWindow()

    private fun syncClearButton() {
        val visible = text.isNotEmpty()
        if (clearTextButton.isVisible != visible) {
            clearTextButton.isVisible = visible
            clearTextButton.parent?.revalidate()
            clearTextButton.parent?.repaint()
        }
    }

    private fun notifyIfNeeded() {
        if (!suppressNotify) {
            notifySearchListeners()
        }
    }

    private fun notifySearchListeners() {
        for (listener in searchListeners.toList()) {
            listener()
        }
    }

    /** 当前宽度下的折叠方案：直接显示的尾部条件与折叠条数。 */
    internal data class ConditionPlan(val shown: List<String>, val hidden: Int)

    /**
     * 胶囊行可用的像素宽度：搜索框内容宽度的一半。
     *
     * 胶囊总宽超过一半后，更早的条件折叠进 `+N`，另一半留给输入框；宽度未知
     * （首次布局前）时返回负数，退回固定条数折叠。
     */
    private fun budgetFor(width: Int): Int {
        if (width <= 0) {
            return -1
        }
        val insets = insets
        val content = width - insets.left - insets.right - PILL_ROW_INSET
        return (content / 2).coerceAtLeast(0)
    }

    /**
     * 计算折叠方案：从最后一条往前累计宽度，装不下时把更早的条件折叠进 `+N`。
     * 一条也放不下时全部折叠，只保留 `+N` 胶囊。
     */
    private fun computePlan(items: List<String>, budget: Int): ConditionPlan {
        if (items.isEmpty()) {
            return ConditionPlan(emptyList(), 0)
        }
        if (budget < 0) {
            val shown = items.takeLast(MAX_VISIBLE_CHIPS)
            return ConditionPlan(shown, items.size - shown.size)
        }
        for (count in items.size downTo 1) {
            if (rowWidth(items, count) <= budget) {
                return ConditionPlan(items.takeLast(count), items.size - count)
            }
        }
        return ConditionPlan(emptyList(), items.size)
    }

    /** 显示最后 [count] 条时胶囊行的自然宽度；与 FlowLayout 的算法保持一致。 */
    private fun rowWidth(items: List<String>, count: Int): Int {
        val hidden = items.size - count
        val components = count + if (hidden > 0) 1 else 0
        var total = CHIP_GAP * (components + 1)
        if (hidden > 0) {
            total += summaryWidth(hidden)
        }
        for (index in items.size - count until items.size) {
            total += conditionChipWidth(items[index])
        }
        return total
    }

    private fun conditionChipWidth(value: String): Int =
        chipWidthCache.getOrPut(value) {
            ConditionChip(
                value = value,
                maxChipWidth = JBUI.scale(MAX_CONDITION_CHIP_WIDTH),
                onRemove = {}
            ).preferredSize.width
        }

    private fun summaryWidth(hidden: Int): Int =
        summaryWidthCache.getOrPut(hidden) { SummaryChip(hidden).preferredSize.width }

    /**
     * 按当前宽度重建条件胶囊行。
     *
     * 方案未变化且组件仍在时不重建，避免拖动窗口时反复创建组件；[force] 用于
     * 条件增删：条件变化但折叠方案恰好相同时仍须重建并更新下标。
     */
    private fun rebuildConditions(force: Boolean = false) {
        if (conditionsInternal.isEmpty()) {
            if (conditionsPanel.componentCount > 0 || conditionsPanel.isVisible) {
                conditionsPanel.removeAll()
                conditionsPanel.isVisible = false
                currentPlan = ConditionPlan(emptyList(), 0)
                conditionsPanel.revalidate()
                conditionsPanel.repaint()
                revalidate()
                repaint()
            }
            return
        }
        val plan = computePlan(conditionsInternal, budgetFor(width))
        if (!force && plan == currentPlan && conditionsPanel.componentCount > 0) {
            return
        }
        currentPlan = plan
        conditionsPanel.removeAll()
        if (plan.hidden > 0) {
            conditionsPanel.add(SummaryChip(plan.hidden))
        }
        val start = conditionsInternal.size - plan.shown.size
        plan.shown.forEachIndexed { offset, value ->
            val index = start + offset
            conditionsPanel.add(
                ConditionChip(
                    value = value,
                    maxChipWidth = JBUI.scale(MAX_CONDITION_CHIP_WIDTH),
                    onRemove = { removeCondition(index) },
                    onEdit = { next -> updateCondition(index, next) }
                )
            )
        }
        conditionsPanel.isVisible = true
        conditionsPanel.revalidate()
        conditionsPanel.repaint()
        revalidate()
        repaint()
    }

    /** 弹出被折叠的条件列表：带编号，可逐条移除；点击弹窗外部或按 Esc 关闭。 */
    private fun showHiddenConditions(anchor: JComponent) {
        val hiddenCount = currentPlan.hidden
        if (hiddenCount <= 0) {
            return
        }
        val hidden = conditionsInternal.take(hiddenCount)
        var popup: JBPopup? = null
        val content = JPanel(GridBagLayout()).apply {
            isOpaque = false
            hidden.forEachIndexed { index, condition ->
                add(
                    ConditionChip(
                        value = condition,
                        maxChipWidth = JBUI.scale(MAX_POPUP_CHIP_WIDTH),
                        displayText = "${index + 1}. $condition",
                        onRemove = {
                            removeCondition(index)
                            popup?.cancel()
                        }
                    ),
                    GridBagConstraints().apply {
                        gridx = 0
                        gridy = index
                        this.anchor = GridBagConstraints.WEST
                        insets = JBUI.insets(1, 0)
                    }
                )
            }
        }
        val scrollPane = JBScrollPane(content).apply {
            border = JBUI.Borders.empty(6, 8)
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
        }
        fitPopupSize(scrollPane, content, anchor)
        popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(scrollPane, content)
            .setRequestFocus(true)
            .setCancelOnClickOutside(true)
            .setResizable(false)
            .setMovable(false)
            .createPopup()
        popup?.showUnderneathOf(anchor)
    }

    /** 按屏幕可用高度压缩弹窗高度；内容过高时出现纵向滚动条，宽度补回滚动条占位。 */
    private fun fitPopupSize(scrollPane: JBScrollPane, content: JComponent, anchor: Component) {
        val contentSize = content.preferredSize
        val insets = scrollPane.insets
        val maxHeight = availablePopupHeight(anchor)
        val fullHeight = contentSize.height + insets.top + insets.bottom
        val needsScroll = fullHeight > maxHeight
        val extraWidth = insets.left + insets.right +
            if (needsScroll) scrollPane.verticalScrollBar.preferredSize.width else 0
        scrollPane.preferredSize = Dimension(
            contentSize.width + extraWidth,
            fullHeight.coerceAtMost(maxHeight)
        )
    }

    /** 弹窗最大高度：anchor 下方到屏幕底部的可用空间（扣除边距）。 */
    private fun availablePopupHeight(anchor: Component): Int {
        val margin = JBUI.scale(16)
        val screen = runCatching { ScreenUtil.getScreenRectangle(anchor) }.getOrNull()
            ?: return JBUI.scale(480)
        val anchorBottom = runCatching { anchor.locationOnScreen.y + anchor.height }
            .getOrDefault(screen.y + screen.height / 2)
        val below = screen.y + screen.height - anchorBottom - margin
        return below.coerceAtLeast(JBUI.scale(80))
    }

    /** 圆角外框：输入框底色 + 中性描边，聚焦时描边切成平台焦点色。 */
    override fun paintComponent(g: Graphics) {
        if (width <= 0 || height <= 0) return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(ARC)
            val focused = textEditor.hasFocus()
            g2.color = UIUtil.getTextFieldBackground()
            g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            g2.color = if (focused) FOCUS_COLOR else JBColor.border()
            g2.stroke = BasicStroke(JBUI.scale(if (focused) 2 else 1).toFloat())
            val inset = JBUI.scale(if (focused) 1 else 0)
            g2.drawRoundRect(
                inset,
                inset,
                width - 1 - inset * 2,
                height - 1 - inset * 2,
                arc,
                arc
            )
        } finally {
            g2.dispose()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 测试辅助
    // ---------------------------------------------------------------------------------------------

    /** 当前直接展示的条件胶囊（不含折叠部分）。 */
    internal fun visibleConditionsForTest(): List<String> = currentPlan.shown

    /** 折叠进 `+N` 的条件（按原顺序）。 */
    internal fun hiddenConditionsForTest(): List<String> = conditionsInternal.take(currentPlan.hidden)

    /** 按给定预算计算折叠方案，供测试验证阈值逻辑。 */
    internal fun planForTest(budget: Int): ConditionPlan = computePlan(conditionsInternal, budget)

    /** 按给定搜索框宽度计算胶囊行预算。 */
    internal fun budgetForTest(fieldWidth: Int): Int = budgetFor(fieldWidth)

    /** 条件胶囊行内的组件数量（含 `+N` 胶囊）。 */
    internal fun chipCountForTest(): Int = conditionsPanel.componentCount

    /** 当前尾部组件。 */
    internal fun trailingComponentForTest(): JComponent? = trailingComponent

    /** 测试用：输入框右侧的清除按钮。 */
    internal fun clearTextButtonForTest(): JButton = clearTextButton

    /** 过滤摘要胶囊数量。 */
    internal fun filterChipCountForTest(): Int = filterChipsPanel.componentCount

    /** 过滤摘要胶囊行是否可见。 */
    internal fun filterChipsVisibleForTest(): Boolean = filterChipsPanel.isVisible

    /** 过滤摘要胶囊的悬停提示，按展示顺序返回。 */
    internal fun filterChipTooltipsForTest(): List<String?> =
        (0 until filterChipsPanel.componentCount).map { index ->
            (filterChipsPanel.getComponent(index) as? JComponent)?.toolTipText
        }

    /** 过滤摘要胶囊的关闭按钮，按展示顺序返回。 */
    internal fun filterChipRemoveButtonsForTest(): List<JButton> =
        (0 until filterChipsPanel.componentCount).mapNotNull { index ->
            (filterChipsPanel.getComponent(index) as? FilterSummaryChip)?.clearButtonForTest()
        }

    /** 条件胶囊行当前是否展示 `+N` 折叠胶囊。 */
    internal fun hasSummaryChipForTest(): Boolean = currentPlan.hidden > 0

    /** 触发一次按当前宽度的重新布局，供测试模拟宽度变化。 */
    internal fun relayoutForTest() = rebuildConditions()

    /** 模拟双击直接展示的条件胶囊，返回是否进入编辑态。 */
    internal fun doubleClickConditionChipForTest(index: Int): Boolean {
        val chip = visibleConditionChip(index) ?: return false
        val event = MouseEvent(
            chip,
            MouseEvent.MOUSE_CLICKED,
            System.currentTimeMillis(),
            0,
            1,
            1,
            2,
            false,
            MouseEvent.BUTTON1
        )
        chip.dispatchEvent(event)
        return chip.isEditingForTest()
    }

    /** 正在编辑的条件胶囊文本；没有编辑中的胶囊时返回 null。 */
    internal fun activeConditionEditorTextForTest(): String? =
        editingConditionChip()?.editorTextForTest()

    /** 设置正在编辑的条件胶囊文本；没有编辑中的胶囊时返回 false。 */
    internal fun setConditionEditorTextForTest(text: String): Boolean {
        val chip = editingConditionChip() ?: return false
        chip.setEditorTextForTest(text)
        return true
    }

    /** 提交正在编辑的条件胶囊（等价回车/失焦）；没有编辑中的胶囊时返回 false。 */
    internal fun commitConditionEditForTest(): Boolean {
        val chip = editingConditionChip() ?: return false
        chip.commitEditForTest()
        return true
    }

    /** 取消正在编辑的条件胶囊（等价 Esc）；没有编辑中的胶囊时返回 false。 */
    internal fun cancelConditionEditForTest(): Boolean {
        val chip = editingConditionChip() ?: return false
        chip.cancelEditForTest()
        return true
    }

    /** 当前是否有条件胶囊处于编辑态。 */
    internal fun isEditingConditionForTest(): Boolean = editingConditionChip() != null

    /** 按条件下标找到当前直接展示的胶囊；已折叠或无对应组件时返回 null。 */
    private fun visibleConditionChip(index: Int): ConditionChip? {
        if (index !in conditionsInternal.indices) {
            return null
        }
        val hidden = currentPlan.hidden
        if (index < hidden) {
            return null
        }
        val position = index - hidden + if (hidden > 0) 1 else 0
        return conditionsPanel.getComponent(position) as? ConditionChip
    }

    /** 当前正在编辑的条件胶囊；没有时返回 null。 */
    private fun editingConditionChip(): ConditionChip? {
        for (i in 0 until conditionsPanel.componentCount) {
            val chip = conditionsPanel.getComponent(i) as? ConditionChip ?: continue
            if (chip.isEditingForTest()) {
                return chip
            }
        }
        return null
    }

    /** `+N` 折叠胶囊：点击弹出被折叠的搜索条件列表。 */
    private inner class SummaryChip(private val hidden: Int) : JPanel(BorderLayout()) {

        init {
            isOpaque = false
            border = JBUI.Borders.empty(1, 0)
            val tip = "Show $hidden hidden search conditions"
            toolTipText = tip
            val label = JBLabel("+$hidden").apply {
                border = JBUI.Borders.empty(0, 8)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                toolTipText = tip
            }
            add(label, BorderLayout.CENTER)
            // Swing 鼠标事件不会冒泡到父面板：面板与文字标签都要注册点击监听
            val openList = object : MouseAdapter() {
                override fun mouseClicked(event: MouseEvent) {
                    if (event.button == MouseEvent.BUTTON1) {
                        showHiddenConditions(this@SummaryChip)
                    }
                }
            }
            addMouseListener(openList)
            label.addMouseListener(openList)
        }

        override fun paintComponent(g: Graphics) {
            paintPill(g, width, height)
        }
    }

    private companion object {
        /** 外框圆角半径；比胶囊更克制，贴近平台输入框。 */
        const val ARC = 10

        /** 首次布局前宽度未知时固定保留的尾部条件条数。 */
        const val MAX_VISIBLE_CHIPS = 3

        /** 条件胶囊总宽上限（逻辑像素）；超出后尾部省略。 */
        const val MAX_CONDITION_CHIP_WIDTH = 170

        /** 折叠弹窗内条件胶囊的总宽上限（逻辑像素）。 */
        const val MAX_POPUP_CHIP_WIDTH = 360

        /** 胶囊行与输入区之间的预留间距。 */
        val PILL_ROW_INSET = JBUI.scale(4)

        /** 胶囊之间的水平间距。 */
        val CHIP_GAP = JBUI.scale(4)

        val FOCUS_COLOR = JBColor.namedColor(
            "Component.focusColor",
            JBColor(0x3B82F6, 0x5A9CF8)
        )
    }
}

/**
 * 搜索条件胶囊：条件文本 + 关闭按钮，绘制为圆角药丸。
 *
 * [value] 是完整条件文本（tooltip 与移除回调对应）；[displayText] 允许展示
 * 带编号的文案（折叠弹窗列表）；[onEdit] 非空时支持双击原位编辑，回车或失焦
 * 提交，Esc 取消。超宽时尾部省略，标题与 tooltip 保留全文。
 */
private class ConditionChip(
    val value: String,
    maxChipWidth: Int,
    displayText: String = value,
    private val onRemove: () -> Unit,
    private val onEdit: ((String) -> Unit)? = null
) : JPanel(BorderLayout()) {

    private val label = JBLabel().apply {
        border = JBUI.Borders.emptyLeft(6)
    }

    private val clearButton = JButton(AllIcons.Actions.Close).apply {
        toolTipText = "Remove filter"
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty(0, 3)
        preferredSize = JBUI.size(22, 18)
        addActionListener { onRemove() }
    }

    private var editor: JBTextField? = null

    private var editing = false

    init {
        isOpaque = false
        border = JBUI.Borders.empty(1, 0)
        toolTipText = value
        val textBudget = maxOf(
            maxChipWidth - JBUI.scale(6) - clearButton.preferredSize.width,
            JBUI.scale(48)
        )
        label.text = ellipsizeTail(displayText, textBudget)
        add(label, BorderLayout.CENTER)
        add(clearButton, BorderLayout.EAST)
        if (onEdit != null) {
            val editOnDoubleClick = object : MouseAdapter() {
                override fun mouseClicked(event: MouseEvent) {
                    if (event.button == MouseEvent.BUTTON1 && event.clickCount == 2) {
                        beginEdit()
                    }
                }
            }
            addMouseListener(editOnDoubleClick)
            label.addMouseListener(editOnDoubleClick)
        }
    }

    /** 切换到原位编辑态：显示文本框并自动聚焦全选，隐藏关闭按钮。 */
    internal fun beginEdit() {
        if (editing || onEdit == null) {
            return
        }
        editing = true
        val field = JBTextField(value).apply {
            columns = value.length.coerceIn(MIN_EDIT_COLUMNS, MAX_EDIT_COLUMNS)
            isOpaque = false
            border = JBUI.Borders.emptyLeft(6)
            addActionListener { commitEdit() }
            addFocusListener(object : FocusAdapter() {
                override fun focusLost(event: FocusEvent) = commitEdit()
            })
            addKeyListener(object : KeyAdapter() {
                override fun keyPressed(event: KeyEvent) {
                    if (event.keyCode == KeyEvent.VK_ESCAPE) {
                        event.consume()
                        cancelEdit()
                    }
                }
            })
        }
        editor = field
        remove(label)
        clearButton.isVisible = false
        add(field, BorderLayout.CENTER)
        revalidate()
        parent?.revalidate()
        SwingUtilities.invokeLater {
            if (editing && editor === field) {
                field.requestFocusInWindow()
                field.selectAll()
            }
        }
    }

    private fun commitEdit() {
        if (!editing) {
            return
        }
        val next = editor?.text?.trim().orEmpty()
        finishEdit()
        if (next.isEmpty() || next == value) {
            return
        }
        onEdit?.invoke(next)
    }

    private fun cancelEdit() {
        if (!editing) {
            return
        }
        finishEdit()
    }

    private fun finishEdit() {
        editing = false
        editor?.let { remove(it) }
        editor = null
        add(label, BorderLayout.CENTER)
        clearButton.isVisible = true
        revalidate()
        parent?.revalidate()
        repaint()
    }

    internal fun isEditingForTest(): Boolean = editing

    internal fun editorTextForTest(): String? = editor?.text

    internal fun setEditorTextForTest(text: String) {
        editor?.text = text
    }

    internal fun commitEditForTest() = commitEdit()

    internal fun cancelEditForTest() = cancelEdit()

    /** 超出像素预算时保留文本开头、尾部用省略号占位。 */
    private fun ellipsizeTail(text: String, maxWidth: Int): String {
        val fm: FontMetrics = label.getFontMetrics(label.font)
        if (fm.stringWidth(text) <= maxWidth) {
            return text
        }
        val ellipsis = CHIP_ELLIPSIS
        val budget = maxWidth - fm.stringWidth(ellipsis)
        if (budget <= 0) {
            return ellipsis
        }
        var used = 0
        var end = 0
        while (end < text.length) {
            val width = fm.charWidth(text[end])
            if (used + width > budget) {
                break
            }
            used += width
            end++
        }
        if (end == 0) {
            return ellipsis
        }
        return text.substring(0, end) + ellipsis
    }

    override fun paintComponent(g: Graphics) {
        paintPill(g, width, height)
    }
}

/**
 * 过滤摘要胶囊：显示颜色/图标等过滤维度的摘要图标与关闭按钮，绘制为圆角药丸。
 *
 * 与搜索条件胶囊一致支持悬浮提示与单独移除，并支持双击回调编辑过滤条件；
 * 点击关闭按钮清空该过滤维度，弹窗保持打开时由调用方重建胶囊列表。
 */
internal class FilterSummaryChip(
    icon: Icon,
    tooltip: String,
    removeTooltip: String = "Remove filter",
    private val onRemove: () -> Unit,
    private val onEdit: (() -> Unit)? = null
) : JPanel(BorderLayout()) {

    private val clearButton = JButton(AllIcons.Actions.Close).apply {
        toolTipText = removeTooltip
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = JBUI.insets(0)
        border = JBUI.Borders.empty(0, 3)
        preferredSize = JBUI.size(22, 18)
        addActionListener { onRemove() }
    }

    init {
        isOpaque = false
        border = JBUI.Borders.empty(1, 0)
        toolTipText = tooltip
        val label = JBLabel(icon).apply {
            border = JBUI.Borders.emptyLeft(6)
            toolTipText = tooltip
        }
        add(label, BorderLayout.CENTER)
        add(clearButton, BorderLayout.EAST)
        val edit = onEdit
        if (edit != null) {
            val editOnDoubleClick = object : MouseAdapter() {
                override fun mouseClicked(event: MouseEvent) {
                    if (event.button == MouseEvent.BUTTON1 && event.clickCount == 2) {
                        edit()
                    }
                }
            }
            addMouseListener(editOnDoubleClick)
            label.addMouseListener(editOnDoubleClick)
        }
    }

    internal fun clearButtonForTest(): JButton = clearButton

    override fun paintComponent(g: Graphics) {
        paintPill(g, width, height)
    }
}

/** 圆角药丸背景：圆角取高度，两端为半圆。 */
private fun paintPill(g: Graphics, width: Int, height: Int) {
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

private const val CHIP_ELLIPSIS = "…"

private const val MIN_EDIT_COLUMNS = 8
private const val MAX_EDIT_COLUMNS = 22

private val CHIP_BACKGROUND = JBColor(Color(0xE8EAED), Color(0x3E4145))
private val CHIP_BORDER = JBColor(Color(0xD4D7DC), Color(0x50545A))
