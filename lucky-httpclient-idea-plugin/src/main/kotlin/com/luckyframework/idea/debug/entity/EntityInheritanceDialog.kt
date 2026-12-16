package com.luckyframework.idea.debug.entity

import com.intellij.icons.AllIcons
import com.intellij.ide.util.ClassFilter
import com.intellij.ide.util.TreeClassChooserFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiModifier
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.ui.CollectionListModel
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.fields.ExtendableTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListSelectionModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer

/**
 * 实体类的继承配置弹窗。
 *
 * 点击类名输入框内的省略号打开：可以选择一个父类（extends）和多个接口（implements）。
 * 选择结果保存全限定名，由 [EntityCodeGenerator] 在对应生成类声明处输出 extends / implements
 * 并按需生成 import。类与接口都通过平台的类选择器从项目及其依赖中挑选。
 * 已选父类与接口前分别展示类图标与接口图标。
 */
internal class EntityInheritanceDialog(
    private val project: Project,
    initialSuperClass: String?,
    initialInterfaces: List<String>,
    private val entityClassName: String
) : DialogWrapper(project) {

    private var superClass: String? = initialSuperClass?.trim()?.takeIf { it.isNotEmpty() }
    private val interfaces = LinkedHashSet<String>().apply {
        initialInterfaces.map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) }
    }

    private val superField = ExtendableTextField().apply {
        isEditable = false
        isOpaque = false
        border = JBUI.Borders.empty()
        emptyText.text = "None"
        toolTipText = "No superclass selected"
    }

    private val superClassIcon = JBLabel().apply {
        isVisible = false
        toolTipText = "Superclass"
        accessibleContext?.setAccessibleName("Superclass")
    }

    /** 父类展示框：左侧为类图标，右侧展示选中的父类全限定名。 */
    private val superFieldContainer = JPanel(BorderLayout(JBUI.scale(4), 0)).apply {
        background = UIUtil.getTextFieldBackground()
        border = BorderFactory.createCompoundBorder(
            JBUI.Borders.customLine(JBColor.border(), 1),
            JBUI.Borders.empty(JBUI.scale(2), JBUI.scale(4))
        )
        add(superClassIcon, BorderLayout.WEST)
        add(superField, BorderLayout.CENTER)
    }

    private val chooseSuperButton = iconButton(
        AllIcons.General.Add,
        "Select the superclass to extend"
    ) { chooseSuperClass() }

    private val clearSuperButton = iconButton(
        AllIcons.General.Remove,
        "Do not extend any class"
    ) {
        superClass = null
        updateState()
    }

    private val interfaceListModel = CollectionListModel<String>(interfaces.toList())

    private val interfaceList = JBList(interfaceListModel).apply {
        selectionMode = DefaultListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        visibleRowCount = 4
        emptyText.text = "No interfaces"
        cellRenderer = InterfaceListCellRenderer()
        addListSelectionListener {
            updateButtons()
        }
    }

    private val addInterfaceButton = iconButton(
        AllIcons.General.Add,
        "Select interfaces to implement"
    ) { addInterface() }

    private val removeInterfaceButton = iconButton(
        AllIcons.General.Remove,
        "Remove the selected interfaces"
    ) { removeSelectedInterfaces() }

    private val interfaceToolbar = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.X_AXIS)
        isOpaque = true
        background = interfaceList.background
        border = JBUI.Borders.empty(JBUI.scale(2), JBUI.scale(3))
        add(addInterfaceButton)
        add(Box.createHorizontalStrut(JBUI.scale(2)))
        add(removeInterfaceButton)
        add(Box.createHorizontalGlue())
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    private val interfaceScroll = JBScrollPane(interfaceList).apply {
        border = JBUI.Borders.empty()
    }

    /** 接口列表框：左上角内嵌 + / - 操作入口，列表支持多选以便一次移除多个接口。 */
    private val interfaceBox = JPanel(BorderLayout()).apply {
        alignmentX = Component.LEFT_ALIGNMENT
        background = interfaceList.background
        border = JBUI.Borders.customLine(JBColor.border(), 1)
        preferredSize = Dimension(JBUI.scale(420), JBUI.scale(140))
        maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(140))
        add(interfaceToolbar, BorderLayout.NORTH)
        add(interfaceScroll, BorderLayout.CENTER)
    }

    init {
        title = "Extends / Implements"
        setOKButtonText("Apply")
        init()
        updateState()
    }

    /** 用户确认后选中的父类全限定名；未选择时为 null。 */
    val selectedSuperClass: String?
        get() = superClass

    /** 用户确认后选中的接口全限定名列表，保持添加顺序。 */
    val selectedInterfaces: List<String>
        get() = interfaces.toList()

    override fun createCenterPanel(): JComponent {
        val root = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(8)
            preferredSize = Dimension(JBUI.scale(460), JBUI.scale(280))
        }
        root.add(sectionLabel("Extends class"))
        root.add(Box.createVerticalStrut(JBUI.scale(4)))
        root.add(
            JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                alignmentX = Component.LEFT_ALIGNMENT
                add(superFieldContainer, BorderLayout.CENTER)
                add(
                    JPanel().apply {
                        layout = BoxLayout(this, BoxLayout.X_AXIS)
                        add(chooseSuperButton)
                        add(Box.createHorizontalStrut(JBUI.scale(6)))
                        add(clearSuperButton)
                    },
                    BorderLayout.EAST
                )
                maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
            }
        )
        root.add(Box.createVerticalStrut(JBUI.scale(12)))
        root.add(sectionLabel("Implements interfaces"))
        root.add(Box.createVerticalStrut(JBUI.scale(4)))
        root.add(interfaceBox)
        return root
    }

    override fun doValidate(): ValidationInfo? {
        val inherited = listOfNotNull(superClass) + interfaces
        val simpleNames = inherited.map { it.substringAfterLast('.') }
        if (entityClassName.isNotEmpty() && simpleNames.any { it == entityClassName }) {
            return ValidationInfo(
                "Inherited types must not have the same name as the entity class.",
                null
            )
        }
        if (simpleNames.size != simpleNames.toSet().size) {
            return ValidationInfo(
                "Superclass and interfaces must have different simple names.",
                interfaceList
            )
        }
        return null
    }

    private fun updateState() {
        superField.text = superClass.orEmpty()
        superClassIcon.icon = if (superClass != null) AllIcons.Nodes.Class else null
        superClassIcon.isVisible = superClass != null
        superClassIcon.toolTipText = superClass ?: "Superclass"
        superField.toolTipText = superClass ?: "No superclass selected"
        superFieldContainer.revalidate()
        superFieldContainer.repaint()
        val previousSelection = interfaceList.selectedValuesList.toSet()
        interfaceListModel.replaceAll(interfaces.toList())
        if (previousSelection.isNotEmpty()) {
            val selectedIndices = interfaces.withIndex()
                .filter { it.value in previousSelection }
                .map { it.index }
            if (selectedIndices.isNotEmpty()) {
                interfaceList.selectedIndices = selectedIndices.toIntArray()
            }
        }
        updateButtons()
    }

    private fun updateButtons() {
        clearSuperButton.isEnabled = superClass != null
        removeInterfaceButton.isEnabled = interfaceList.selectedValuesList.isNotEmpty()
    }

    private fun chooseSuperClass() {
        val chooser = TreeClassChooserFactory.getInstance(project).createNoInnerClassesScopeChooser(
            "Choose Superclass",
            GlobalSearchScope.allScope(project),
            ClassFilter { candidate -> isSelectableSuperClass(candidate) },
            null
        )
        chooser.showDialog()
        val chosen = chooser.selected?.qualifiedName ?: return
        superClass = chosen
        updateState()
    }

    private fun addInterface() {
        val chooser = TreeClassChooserFactory.getInstance(project).createNoInnerClassesScopeChooser(
            "Choose Interface",
            GlobalSearchScope.allScope(project),
            ClassFilter { candidate ->
                candidate.qualifiedName != null &&
                    candidate.isInterface &&
                    !candidate.isAnnotationType
            },
            null
        )
        chooser.showDialog()
        val chosen = chooser.selected?.qualifiedName ?: return
        if (interfaces.add(chosen)) {
            updateState()
            val index = interfaces.indexOf(chosen)
            if (index >= 0) {
                interfaceList.selectedIndex = index
                interfaceList.ensureIndexIsVisible(index)
            }
        }
    }

    private fun removeSelectedInterfaces() {
        val selected = interfaceList.selectedValuesList
        if (selected.isEmpty()) {
            return
        }
        if (interfaces.removeAll(selected.toSet())) {
            updateState()
        }
    }

    private fun isSelectableSuperClass(candidate: PsiClass): Boolean {
        val qualifiedName = candidate.qualifiedName ?: return false
        if (qualifiedName == "java.lang.Object") {
            return false
        }
        if (candidate.isInterface || candidate.isAnnotationType || candidate.isEnum) {
            return false
        }
        if (candidate.isRecord) {
            return false
        }
        return !candidate.hasModifierProperty(PsiModifier.FINAL)
    }

    private fun sectionLabel(text: String): JBLabel = JBLabel(text).apply {
        alignmentX = Component.LEFT_ALIGNMENT
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
    }

    internal fun createCenterPanelForTest(): JComponent = createCenterPanel()

    internal fun superActionButtonsForTest(): List<JButton> = listOf(chooseSuperButton, clearSuperButton)

    internal fun interfaceActionButtonsForTest(): List<JButton> =
        listOf(addInterfaceButton, removeInterfaceButton)

    internal fun removeInterfaceEnabledForTest(): Boolean = removeInterfaceButton.isEnabled

    internal fun selectInterfacesForTest(indices: List<Int>) {
        interfaceList.selectedIndices = indices.toIntArray()
    }

    internal fun removeSelectedInterfacesForTest() {
        removeSelectedInterfaces()
    }

    internal fun superClassIconForTest(): Icon? =
        if (superClassIcon.isVisible) superClassIcon.icon else null

    internal fun interfaceRenderedRowForTest(index: Int): Component? {
        if (index !in 0 until interfaceListModel.size) {
            return null
        }
        val renderer = interfaceList.cellRenderer as? ListCellRenderer<*> ?: return null
        @Suppress("UNCHECKED_CAST")
        val typedRenderer = renderer as ListCellRenderer<String>
        return typedRenderer.getListCellRendererComponent(
            interfaceList,
            interfaceListModel.getElementAt(index),
            index,
            interfaceList.isSelectedIndex(index),
            false
        )
    }
}

/** 接口列表行渲染：每行展示接口图标与接口全限定名，并跟随列表选中状态着色。 */
private class InterfaceListCellRenderer : ListCellRenderer<String> {

    private val iconLabel = JBLabel(AllIcons.Nodes.Interface)
    private val nameLabel = JBLabel()
    private val row = JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
        isOpaque = true
        border = JBUI.Borders.empty(JBUI.scale(2), JBUI.scale(4))
        add(iconLabel, BorderLayout.WEST)
        add(nameLabel, BorderLayout.CENTER)
    }

    override fun getListCellRendererComponent(
        list: JList<out String>?,
        value: String?,
        index: Int,
        selected: Boolean,
        cellHasFocus: Boolean
    ): Component {
        val rowBackground = if (selected && list != null) list.selectionBackground else list?.background
        val rowForeground = if (selected && list != null) list.selectionForeground else list?.foreground
        row.background = rowBackground ?: JBColor.PanelBackground
        iconLabel.icon = AllIcons.Nodes.Interface
        iconLabel.toolTipText = value
        nameLabel.text = value.orEmpty()
        nameLabel.foreground = rowForeground ?: UIUtil.getLabelForeground()
        nameLabel.toolTipText = value
        row.toolTipText = value
        return row
    }
}

/** 无边框的图标按钮：用于弹窗内紧凑的新增/移除操作。 */
private fun iconButton(icon: Icon, tooltip: String, action: () -> Unit): JButton =
    JButton(icon).apply {
        toolTipText = tooltip
        accessibleContext?.setAccessibleName(tooltip)
        isFocusable = false
        isContentAreaFilled = false
        isBorderPainted = false
        margin = JBUI.insets(2)
        preferredSize = Dimension(JBUI.scale(24), JBUI.scale(24))
        addActionListener { action() }
    }
