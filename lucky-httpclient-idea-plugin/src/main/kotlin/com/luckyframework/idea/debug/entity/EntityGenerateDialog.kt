package com.luckyframework.idea.debug.entity

import com.google.gson.JsonElement
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.fields.ExtendableTextComponent
import com.intellij.ui.components.fields.ExtendableTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.ItemEvent
import javax.swing.Action
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.ListCellRenderer
import javax.swing.ScrollPaneConstants
import javax.swing.Timer
import javax.swing.event.DocumentEvent

/**
 * 「根据返回数据生成实体类」配置弹窗。
 *
 * 左侧收集目标模块（框内省略号打开模块选择并定位到当前模块）、包名（默认当前接口包
 * 下的 response 子包，框内省略号打开包选择并定位到当前方法所在包）、类名（框内省略号
 * 可配置 extends / implements）、嵌套类组织方式、字段命名规范、Lombok 与序列化注解
 * （已选项以胶囊展示）以及是否替换方法返回值；包名/类名与序列化约束实时校验并内联
 * 提示。右侧上下分栏实时预览：数据预览支持语法高亮、折叠与格式化，代码预览支持语法
 * 高亮、折叠、编辑（Java 智能提示）与格式化，多文件时可切换查看。
 * 每次选项变化都会重新生成代码并检查目标文件是否已存在；代码预览的编辑内容会合并进
 * 最终生成计划，确认后由 [EntityGenerationService.applyPlan] 写盘并替换返回值。
 */
internal class EntityGenerateDialog(
    private val project: Project,
    private val context: EntityGenerationContext,
    private val root: JsonElement
) : DialogWrapper(project) {

    private var latestConfig: EntityGenerationConfig? = null
    private var latestOutcome: EntityGenerationOutcome? = null
    private var latestError: String? = null
    private var currentConflicts: List<String> = emptyList()
    private var selectedPreviewFile: String? = null
    private var syncingClassCombo = false
    private var syncingClassFields = false
    private var disposed = false

    private data class ClassUiInfo(
        val id: Int,
        val name: String,
        val packageName: String,
        val moduleName: String,
        val isRoot: Boolean,
        /** 泛型包装模式下的外层包装类。 */
        val isWrapper: Boolean = false
    )

    /** 当前选中的生成类 id；0 为主类。 */
    private var selectedClassId: Int = 0

    /** 最近一次成功生成的类描述信息（主类在首位）。 */
    private var latestClasses: List<GeneratedClassDescriptor> = emptyList()

    /** 按类 id 保存的类级覆盖；主类 id 0 始终存在并作为默认值来源。 */
    private val classOverrides = HashMap<Int, EntityClassOverride>().apply {
        put(
            0,
            EntityClassOverride(
                className = context.defaultClassName,
                packageName = context.defaultPackageName,
                moduleName = context.module.name
            )
        )
    }

    /** 选项已变化、等待下一次刷新：刷新时丢弃旧的代码编辑内容。 */
    private var optionsDirty = false

    /** 上一次生效的嵌套结构模式，用于识别泛型包装模式的进出切换。 */
    private var lastNestedMode = NestedClassMode.INNER_CLASS

    /** 根实体类继承的父类全限定名；null 表示不继承。 */
    private var superClassName: String? = null

    /** 根实体类实现的接口全限定名列表，保持添加顺序。 */
    private val interfaceNames = LinkedHashSet<String>()

    // 目标模块按类保存在 classOverrides 中，未覆盖的类默认沿用主类模块。

    /** 各字段命名策略下生成的字段名是否与数据 key 不一致（数据树不可变，可缓存）。 */
    private val fieldNameMismatchCache = HashMap<FieldNamingStrategy, Boolean>()

    /** 各预览文件相对最近一次生成结果的编辑内容。 */
    private val editedContents = HashMap<String, String>()

    /** 当前代码预览正在展示的文件名；错误提示状态为 null。 */
    private var currentPreviewFile: String? = null

    /** 代码预览中选中类声明前的 gutter 标记及其编辑器。 */
    private var classMarkerEditor: Editor? = null
    private var classMarkerHighlighter: RangeHighlighter? = null

    /** 程序化替换代码预览文本期间抑制编辑记录。 */
    private var suppressCodeChanges = false

    private val dialogDisposable = Disposer.newDisposable("lucky.entity.dialog")

    private val moduleField = ExtendableTextField(context.module.name).apply {
        isEditable = false
        toolTipText = "Module where the entity class will be generated. " +
            "Use the ellipsis in the field to choose another module."
        addExtension(
            ellipsisExtension({ "Choose module from project" }) { chooseModule() }
        )
    }

    private val packageField = ExtendableTextField(context.defaultPackageName).apply {
        emptyText.text = "e.g. com.example.response"
        toolTipText = "Default: ${context.defaultPackageName} (current method package plus \"response\"). " +
            "Use the ellipsis in the field to choose a package from the project, or keep editing it directly."
        addExtension(
            ellipsisExtension({ "Choose package from project" }) { choosePackage() }
        )
    }

    /** 类名输入框内的继承配置省略号；所有生成类均可配置各自的继承。 */
    private val inheritanceExtension: ExtendableTextComponent.Extension =
        ellipsisExtension(::inheritanceTooltip) { chooseInheritance() }

    private val classNameField = ExtendableTextField(context.defaultClassName).apply {
        emptyText.text = "e.g. UserInfoResponse"
        toolTipText = "Entity class name. Use the ellipsis in the field to extend a class or implement interfaces."
        addExtension(inheritanceExtension)
    }

    private val nestedCombo = ComboBox<NestedClassMode>().apply {
        NestedClassMode.values().forEach { addItem(it) }
        selectedItem = NestedClassMode.INNER_CLASS
        toolTipText = NESTED_MODE_TOOLTIP
    }

    private val namingCombo = ComboBox<FieldNamingStrategy>().apply {
        FieldNamingStrategy.values().forEach { addItem(it) }
        selectedItem = FieldNamingStrategy.SAME_AS_DATA
        toolTipText = "Java field naming: keep data keys, convert to camelCase, or convert to snake_case"
    }

    private val lombokDropdown = MultiSelectDropdown(
        availableItems = LombokAnnotation.values().toList(),
        initialSelection = setOf(LombokAnnotation.DATA),
        optionText = { it.displayName },
        optionTooltip = { it.importPath },
        trailingComponent = { annotation -> lombokRowGear(annotation) },
        emptyText = "None",
        onSelectionChanged = { onLombokSelectionChanged() }
    )

    /** 当前 Lombok 注解属性设置；初始值取自项目级持久化默认。 */
    private var lombokAttributes: Map<LombokAnnotation, LombokAttributeSettings> =
        LombokAttributeSettingsService.getInstance(project).snapshot()

    private val serializationDropdown = MultiSelectDropdown(
        availableItems = SerializationFramework.values().toList(),
        initialSelection = emptySet(),
        optionText = { it.displayName },
        optionIcon = { EntityFrameworkIcons.iconFor(it) },
        optionTooltip = { "Annotate fields with ${it.displayName} annotations" },
        emptyText = "None",
        onSelectionChanged = { onDropdownSelectionChanged() }
    )

    private val replaceReturnCheck = JBCheckBox(
        "Replace the interface method return type",
        context.canReplaceReturnType
    ).apply {
        isEnabled = context.canReplaceReturnType
        toolTipText = if (context.canReplaceReturnType) {
            "Update ${context.target.methodName}'s return type to the generated entity class"
        } else {
            "The current method is not declared in an editable Java interface or has no return type"
        }
    }

    /** 未选泛型包装模式时的返回值提示；泛型模式下由 [updateReplaceHint] 覆盖。 */
    private val defaultReplaceHint =
        "Array results are returned as List<${context.defaultClassName}>."

    private val replaceHintLabel = JBLabel(
        if (context.canReplaceReturnType) {
            defaultReplaceHint
        } else {
            "Not available: the method is not an editable Java interface method with a return type."
        }
    ).apply {
        font = UIUtil.getLabelFont().deriveFont(UIUtil.getLabelFont().size2D - 1f)
        foreground = UIUtil.getLabelDisabledForeground()
        toolTipText = text
    }

    private val overwriteCheck = JBCheckBox("Overwrite existing files", false).apply {
        isVisible = false
        toolTipText = "Replace the existing Java files listed above"
    }

    private val packageErrorLabel = InlineErrorLabel()
    private val classNameErrorLabel = InlineErrorLabel()
    private val serializationErrorLabel = InlineErrorLabel()

    private val conflictArea = createInfoArea().apply {
        foreground = JBColor(Color(0xC7222D), Color(0xFF6B68))
    }

    private val previewContent = EntityPreviewContent.dataPreview(
        root,
        context.dataFormat,
        DATA_PREVIEW_LIMIT
    )
    private val previewSyntax = PreviewSyntax.of(previewContent.format)
    private val dataDocument = EntityPreviewDocument(
        project,
        previewSyntax,
        "data-preview.${previewSyntax.extension}"
    )
    private val dataFolding = EntityPreviewFolding(project, previewSyntax)
    private val dataPreviewField = EntityPreviewField(
        dataDocument.document,
        project,
        dataDocument.fileType,
        readOnly = true,
        folding = dataFolding
    ).apply {
        border = JBUI.Borders.customLine(JBColor.border(), 1)
        setText(previewContent.text)
    }

    private val codeDocument = EntityPreviewDocument(project, PreviewSyntax.JAVA, "EntityPreview.java")
    private val codeFolding = EntityPreviewFolding(project, PreviewSyntax.JAVA)
    private val codePreviewField = EntityPreviewField(
        codeDocument.document,
        project,
        codeDocument.fileType,
        readOnly = false,
        folding = codeFolding,
        onEditorReady = { editor -> refreshSelectedClassMarker(editor) }
    ).apply {
        border = JBUI.Borders.customLine(JBColor.border(), 1)
        toolTipText = "Edit the generated Java code; code completion is available"
    }

    private val dataTitleLabel = JBLabel().apply {
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
        text = "Data preview (${EntityDataParser.displayName(previewContent.format)})"
    }

    private val dataExpandButton = previewActionButton(AllIcons.Actions.Expandall, "Expand all") {
        dataPreviewField.setAllExpanded(true)
    }
    private val dataCollapseButton = previewActionButton(AllIcons.Actions.Collapseall, "Collapse all") {
        dataPreviewField.setAllExpanded(false)
    }
    private val dataFormatButton = previewActionButton(AllIcons.Actions.ReformatCode, "Format data preview") {
        formatDataPreview()
    }

    private val codeExpandButton = previewActionButton(AllIcons.Actions.Expandall, "Expand all") {
        codePreviewField.setAllExpanded(true)
    }
    private val codeCollapseButton = previewActionButton(AllIcons.Actions.Collapseall, "Collapse all") {
        codePreviewField.setAllExpanded(false)
    }
    private val codeFormatButton = previewActionButton(AllIcons.Actions.ReformatCode, "Format generated code") {
        formatCodePreview()
    }

    private val classCombo = ComboBox<EntityClassChoice>().apply {
        isVisible = false
        preferredSize = Dimension(JBUI.scale(250), JBUI.scale(26))
        renderer = EntityClassChoiceRenderer(this)
        toolTipText = "Select the entity class to edit its module, package and class name"
        addActionListener {
            if (!syncingClassCombo) {
                onPreviewClassSelected()
            }
        }
    }

    private val conflictScroll = fixedHeightScroll(conflictArea, 84).apply {
        isVisible = false
    }

    private val refreshTimer = Timer(REFRESH_DELAY_MILLIS) { scheduleRefreshGeneration() }.apply {
        isRepeats = false
    }

    private val optionsPanel = buildOptionsPanel()
    private val dataPreviewPanel = buildDataPreviewPanel()
    private val codePreviewPanel = buildCodePreviewPanel()
    private val optionsScroll = JBScrollPane(
        optionsPanel,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    ).apply {
        preferredSize = Dimension(JBUI.scale(390), JBUI.scale(640))
        minimumSize = Dimension(JBUI.scale(260), JBUI.scale(300))
        border = JBUI.Borders.empty()
    }
    private val previewSplitter = JBSplitter(true, 0.36f).apply {
        setFirstComponent(dataPreviewPanel)
        setSecondComponent(codePreviewPanel)
    }

    /** 左侧类信息与右侧预览区之间的水平分栏，支持拖拽分隔条手动调整宽度。 */
    private val mainSplitter = JBSplitter(false, 0.34f).apply {
        setFirstComponent(optionsScroll)
        setSecondComponent(previewSplitter)
        dividerWidth = JBUI.scale(4)
    }

    /** 底部「测试映射」按钮：对当前数据与生成类做一次序列化/反序列化静态往返分析。 */
    private val testMappingButton = JButton("Test Mapping", AllIcons.Actions.Execute).apply {
        toolTipText = "Statically verify whether the generated class can round-trip the current data " +
            "under the selected serialization framework."
        addActionListener { runMappingTest() }
    }

    /** 用户确认后的生成计划；输入不合法或数据无法生成时为 null。 */
    val plan: EntityGenerationPlan?
        get() {
            val config = latestConfig ?: return null
            val outcome = latestOutcome ?: return null
            if (latestError != null) {
                return null
            }
            if (!disposed) {
                syncCodeEditorContent()
            }
            val hasEdits = outcome.files.any { file ->
                editedContents[file.fileName]?.let { it != file.content } == true
            }
            val finalOutcome = if (!hasEdits) {
                outcome
            } else {
                outcome.copy(
                    files = outcome.files.map { file ->
                        val edited = editedContents[file.fileName]
                        if (edited != null && edited != file.content) {
                            file.copy(content = edited)
                        } else {
                            file
                        }
                    }
                )
            }
            val replaceReturnType = replaceReturnCheck.isSelected &&
                replaceReturnCheck.isEnabled &&
                context.canReplaceReturnType
            val overwriteExisting = overwriteCheck.isSelected && currentConflicts.isNotEmpty()
            return EntityGenerationPlan(
                config = config,
                outcome = finalOutcome,
                replaceReturnType = replaceReturnType,
                overwriteExisting = overwriteExisting
            )
        }

    init {
        title = "Generate Entity Class"
        setOKButtonText("Generate")
        dataPreviewField.setDisposedWith(dialogDisposable)
        codePreviewField.setDisposedWith(dialogDisposable)
        setupListeners()
        updateOptionStates()
        init()
        refreshGeneration()
    }

    override fun createCenterPanel(): JComponent {
        val center = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4, 0)
            preferredSize = Dimension(JBUI.scale(1120), JBUI.scale(680))
        }
        center.add(mainSplitter, BorderLayout.CENTER)
        center.add(
            JPanel(FlowLayout(FlowLayout.LEFT, 0, JBUI.scale(2))).apply {
                isOpaque = false
                add(testMappingButton)
            },
            BorderLayout.SOUTH
        )
        return center
    }

    override fun doValidate(): ValidationInfo? {
        refreshTimer.stop()
        if (optionsDirty || latestConfig == null || latestOutcome == null) {
            refreshGeneration()
        }
        val inputError = validateInputs()
        if (inputError != null) {
            val target = when {
                inputError.startsWith(PACKAGE_ERROR_PREFIX) -> packageField
                inputError.startsWith(CLASS_ERROR_PREFIX) -> classNameField
                else -> null
            }
            return ValidationInfo(inputError, target)
        }
        val error = latestError
        if (error != null) {
            return ValidationInfo(error, null)
        }
        if (latestOutcome == null) {
            return ValidationInfo("Cannot generate entity classes from the current result.", null)
        }
        if (currentConflicts.isNotEmpty() && !overwriteCheck.isSelected) {
            return ValidationInfo(
                "Target files already exist. Check \"Overwrite existing files\" to continue.",
                overwriteCheck
            )
        }
        return null
    }

    override fun doOKAction() {
        refreshTimer.stop()
        syncCodeEditorContent()
        super.doOKAction()
    }

    /**
     * 运行序列化映射静态分析并弹出结果。
     *
     * 直接基于当前数据 [root] 与 [currentConfig] 分析，不依赖预览是否已成功生成（未选框架
     * 导致生成被阻断时仍可测试）；分析为纯内存操作，在 EDT 上直接执行。
     */
    private fun runMappingTest() {
        val report = try {
            EntityCodeGenerator.analyzeMapping(root, currentConfig())
        } catch (e: Exception) {
            Messages.showErrorDialog(
                project,
                e.message ?: "Cannot analyze the current data.",
                MAPPING_TEST_TITLE
            )
            return
        }
        EntityMappingResultDialog(project, report).show()
    }

    override fun dispose() {
        if (disposed) {
            super.dispose()
            return
        }
        disposed = true
        clearClassDeclarationMarker()
        refreshTimer.stop()
        Disposer.dispose(dialogDisposable)
        super.dispose()
    }

    // ===== 选项与联动 =====

    private fun setupListeners() {
        packageField.document.addDocumentListener(
            object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) {
                    if (syncingClassFields || !packageField.isEnabled) {
                        return
                    }
                    updateCurrentClassOverride { it.copy(packageName = packageField.text) }
                    onFieldEdited()
                }
            }
        )
        classNameField.document.addDocumentListener(
            object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) {
                    if (syncingClassFields) {
                        return
                    }
                    updateCurrentClassOverride { it.copy(className = classNameField.text) }
                    onFieldEdited()
                }
            }
        )
        codePreviewField.addDocumentListener(
            object : com.intellij.openapi.editor.event.DocumentListener {
                override fun documentChanged(event: com.intellij.openapi.editor.event.DocumentEvent) {
                    onCodeEdited()
                }
            }
        )
        nestedCombo.addItemListener { event ->
            if (event.stateChange == ItemEvent.SELECTED) {
                onNestedModeChanged()
            }
        }
        namingCombo.addItemListener { event ->
            if (event.stateChange == ItemEvent.SELECTED) {
                onOptionsChanged()
            }
        }
        replaceReturnCheck.addActionListener { refreshGeneration() }
        overwriteCheck.addActionListener { refreshTimer.stop() }
    }

    private fun updateOptionStates() {
        replaceReturnCheck.isEnabled = context.canReplaceReturnType
    }

    private fun onOptionsChanged() {
        optionsDirty = true
        refreshTimer.stop()
        refreshGeneration()
    }

    private fun onDropdownSelectionChanged() {
        onOptionsChanged()
    }

    /** Lombok 选项变化时走统一的选项变更刷新（齿轮行会在下次弹出时重建，无需手动刷新圆点）。 */
    private fun onLombokSelectionChanged() {
        onDropdownSelectionChanged()
    }

    /**
     * 为下拉选项行末尾构造齿轮按钮（@Data 无可配属性，不显示）。
     *
     * 每次弹出面板重建行时都会新建按钮，因此圆点能反映当前 [lombokAttributes] 的最新状态。
     */
    private fun lombokRowGear(annotation: LombokAnnotation): LombokSettingsButton? {
        if (annotation == LombokAnnotation.DATA) {
            return null
        }
        return LombokSettingsButton(
            "Configure ${annotation.displayName} attributes",
            initialHasSettings = lombokAttributes[annotation]?.isBlank == false
        ) { showLombokAnnotationSettingsPopup(annotation) }
    }

    /** 打开单个注解的属性设置弹窗；确认后回写内存、持久化并刷新预览。 */
    private fun showLombokAnnotationSettingsPopup(annotation: LombokAnnotation) {
        showLombokAnnotationSettingsPopup(
            owner = lombokDropdown,
            annotation = annotation,
            current = lombokAttributes[annotation] ?: LombokAttributeSettings.DEFAULT,
            classes = lombokClassCandidates()
        ) { settings ->
            val next = LinkedHashMap(lombokAttributes)
            if (settings.isBlank) {
                next.remove(annotation)
            } else {
                next[annotation] = settings
            }
            lombokAttributes = next
            LombokAttributeSettingsService.getInstance(project).update(next)
            onOptionsChanged()
        }
    }

    /**
     * exclude/ofFields 的逐类候选：当前预览生成的每个类及其字段名。
     *
     * 优先用最近一次生成结果 [latestClasses]；尚未生成时回退到仅含主类的空候选。
     */
    private fun lombokClassCandidates(): List<GeneratedClassDescriptor> = latestClasses

    private fun onFieldEdited() {
        optionsDirty = true
        updateValidationHints()
        refreshTimer.restart()
    }

    private fun chooseModule() {
        if (!selectedClassEditable()) {
            return
        }
        val modules = ModuleManager.getInstance(project).modules.toList()
        if (modules.isEmpty()) {
            return
        }
        val dialog = EntityModuleChooserDialog(
            project,
            modules,
            selectedClassInfo().moduleName.ifBlank { context.module.name }
        )
        if (!dialog.showAndGet()) {
            return
        }
        val chosen = dialog.selectedModuleName ?: return
        applyModuleSelection(chosen)
    }

    /**
     * 切换当前选中类的目标模块。
     *
     * 选择非当前模块时清空包名并将包名设为必填；切回当前模块且包名为空时恢复默认包名。
     * 内部类模式下仅主类可编辑模块与包名。
     */
    private fun applyModuleSelection(moduleName: String) {
        if (!selectedClassEditable()) {
            return
        }
        val normalized = moduleName.trim()
        if (normalized.isEmpty()) {
            return
        }
        val info = selectedClassInfo()
        if (normalized == info.moduleName) {
            return
        }
        var override = currentClassOverride().copy(moduleName = normalized)
        if (normalized != context.module.name) {
            override = override.copy(packageName = "")
        } else if (override.packageName.isNullOrBlank()) {
            val fallback = if (info.isRoot) {
                context.defaultPackageName
            } else {
                rootClassInfo().packageName.trim().ifEmpty { context.defaultPackageName }
            }
            override = override.copy(packageName = fallback)
        }
        classOverrides[info.id] = override
        syncFieldsForSelectedClass()
        packageField.caretPosition = packageField.text.length
        onOptionsChanged()
    }

    /** 包输入框占位符与悬停提示随选中类的模块与可编辑状态变化。 */
    private fun updatePackageFieldHints() {
        if (!selectedClassEditable()) {
            val rootName = rootClassInfo().name.trim().ifEmpty { context.defaultClassName }
            packageField.emptyText.text = "Uses the package of the main class"
            packageField.toolTipText =
                "Inner classes use the package of the main class \"$rootName\". " +
                    "Switch to the main class to change it."
            return
        }
        val moduleName = selectedClassInfo().moduleName
        if (moduleName != context.module.name) {
            packageField.emptyText.text = "Required: choose or enter a package"
            packageField.toolTipText =
                "Package name is required when generating into module \"$moduleName\"."
        } else {
            packageField.emptyText.text = "e.g. com.example.response"
            packageField.toolTipText =
                "Default: ${context.defaultPackageName} (current method package plus \"response\"). " +
                    "Use the ellipsis in the field to choose a package from the project, or keep editing it directly."
        }
    }

    /** 包选择器默认定位包：非主类优先当前类包名，主类沿用方法所在包；无包名时回退到输入框当前值。 */
    private fun packageChooserAnchor(): String {
        val info = selectedClassInfo()
        if (!info.isRoot) {
            val currentPackage = info.packageName.trim()
            if (currentPackage.isNotEmpty()) {
                return currentPackage
            }
        }
        val interfacePackage = context.interfacePackage.trim()
        if (interfacePackage.isNotEmpty()) {
            return interfacePackage
        }
        return packageField.text.trim()
    }

    /** 包选择器默认展示的模块：定位到当前选中类的模块。 */
    private fun packageChooserPreferredModule(): String =
        selectedClassInfo().moduleName.ifBlank { context.module.name }

    /** 包选择器默认定位的包：仅在当前模块生成时定位到锚点包。 */
    private fun packageChooserPreferredPackage(): String =
        if (selectedClassInfo().moduleName == context.module.name) packageChooserAnchor() else ""

    private fun choosePackage() {
        if (!selectedClassEditable()) {
            return
        }
        val modules = ModuleManager.getInstance(project).modules.toList()
        if (modules.isEmpty()) {
            return
        }
        val dialog = EntityPackageChooserDialog(
            project,
            EntityPackageIndex.collect(project, modules),
            packageChooserPreferredModule(),
            packageChooserPreferredPackage()
        )
        if (!dialog.showAndGet()) {
            return
        }
        val selection = dialog.selectedSelection ?: return
        applyPackageSelection(selection)
    }

    /** 应用包选择结果到当前选中类；若所选包属于其他模块，同时切换该类的目标模块。 */
    private fun applyPackageSelection(selection: EntityPackageSelection) {
        if (!selectedClassEditable()) {
            return
        }
        val moduleName = selection.moduleName.trim()
        val packageName = selection.packageName.trim()
        if (moduleName.isEmpty() || packageName.isEmpty()) {
            return
        }
        val info = selectedClassInfo()
        val override = currentClassOverride().copy(
            moduleName = moduleName,
            packageName = packageName
        )
        classOverrides[info.id] = override
        syncFieldsForSelectedClass()
        packageField.caretPosition = packageField.text.length
        onOptionsChanged()
    }

    private fun currentNestedMode(): NestedClassMode =
        nestedCombo.selectedItem as? NestedClassMode ?: NestedClassMode.INNER_CLASS

    /** 除单文件内部类外，其余模式都是每个类一个文件，支持逐类编辑模块与包名。 */
    private fun separateFileMode(): Boolean = currentNestedMode() != NestedClassMode.INNER_CLASS

    private fun currentClassOverride(): EntityClassOverride =
        classOverrides[selectedClassId] ?: EntityClassOverride()

    private fun updateCurrentClassOverride(transform: (EntityClassOverride) -> EntityClassOverride) {
        classOverrides[selectedClassId] = transform(currentClassOverride())
    }

    private fun rootClassInfo(): ClassUiInfo {
        val override = classOverrides[0]
        val descriptor = latestClasses.firstOrNull { it.isRoot }
        val name = override?.className ?: descriptor?.name ?: context.defaultClassName
        val packageName = override?.packageName ?: descriptor?.packageName ?: context.defaultPackageName
        val moduleName = override?.moduleName?.trim().orEmpty().ifEmpty {
            descriptor?.moduleName?.trim().orEmpty().ifEmpty { context.module.name }
        }
        return ClassUiInfo(0, name, packageName, moduleName, true)
    }

    /**
     * 合成当前所有生成类的 UI 信息。
     *
     * 内部类模式所有类共享主类的模块与包；独立类模式下每个类维护独立的模块与包快照。
     */
    private fun effectiveClasses(): List<ClassUiInfo> {
        val root = rootClassInfo()
        val descriptors = latestClasses.ifEmpty {
            listOf(GeneratedClassDescriptor(0, root.name, root.packageName, root.moduleName, true))
        }
        val innerMode = currentNestedMode() == NestedClassMode.INNER_CLASS
        return descriptors.map { descriptor ->
            if (descriptor.id == 0) {
                root
            } else {
                val override = classOverrides[descriptor.id]
                ClassUiInfo(
                    id = descriptor.id,
                    name = override?.className ?: descriptor.name,
                    packageName = if (innerMode) {
                        root.packageName
                    } else {
                        override?.packageName ?: root.packageName
                    },
                    moduleName = if (innerMode) {
                        root.moduleName
                    } else {
                        override?.moduleName?.trim().orEmpty().ifEmpty { root.moduleName }
                    },
                    isRoot = false,
                    isWrapper = descriptor.isWrapper
                )
            }
        }
    }

    private fun selectedClassInfo(): ClassUiInfo {
        val classes = effectiveClasses()
        return classes.firstOrNull { it.id == selectedClassId } ?: classes.first()
    }

    /** 内部类模式下只有主类可编辑模块、包名与类结构；独立类与泛型包装模式所有类均可编辑。 */
    private fun selectedClassEditable(): Boolean =
        selectedClassInfo().isRoot || separateFileMode()

    private fun syncFieldsForSelectedClass() {
        val info = selectedClassInfo()
        syncingClassFields = true
        try {
            if (moduleField.text != info.moduleName) {
                moduleField.text = info.moduleName
            }
            if (packageField.text != info.packageName) {
                packageField.text = info.packageName
            }
            if (classNameField.text != info.name) {
                classNameField.text = info.name
            }
        } finally {
            syncingClassFields = false
        }
        updateClassFieldStates()
        updatePackageFieldHints()
        updateValidationHints()
    }

    /** 按选中类与嵌套模式刷新左侧输入框的可编辑状态及省略号可见性。 */
    private fun updateClassFieldStates() {
        val editable = selectedClassEditable()
        moduleField.isEnabled = editable
        packageField.isEnabled = editable
        nestedCombo.isEnabled = editable
        classNameField.isEnabled = true
        moduleField.toolTipText = if (editable) {
            "Module where the entity class will be generated. " +
                "Use the ellipsis in the field to choose another module."
        } else {
            "Inner classes use the module of the main class."
        }
        nestedCombo.toolTipText = if (editable) NESTED_MODE_TOOLTIP else NESTED_MODE_LOCKED_TOOLTIP
        // 继承省略号对所有生成类始终展示：每个类都可配置自己的父类与接口
        if (classNameField.extensions.none { it === inheritanceExtension }) {
            classNameField.addExtension(inheritanceExtension)
        }
    }

    /**
     * 独立类模式下为非主类补齐模块与包快照：默认取主类当前值，之后各类的模块与包相互独立。
     * 主类包名为空（校验未通过）时暂不快照包名，待主类包名补齐后再补齐。
     */
    private fun materializeSeparateClassOverrides(descriptors: List<GeneratedClassDescriptor> = latestClasses) {
        if (!separateFileMode()) {
            return
        }
        val root = rootClassInfo()
        descriptors.filter { !it.isRoot }.forEach { descriptor ->
            val existing = classOverrides[descriptor.id]
            val existingPackage = existing?.packageName
            if (existingPackage == null && root.packageName.isBlank()) {
                return@forEach
            }
            val packageName = existingPackage ?: root.packageName
            val moduleName = existing?.moduleName?.trim().orEmpty().ifEmpty { root.moduleName }
            if (existing == null || existing.packageName != packageName || existing.moduleName != moduleName) {
                val base = existing ?: EntityClassOverride()
                classOverrides[descriptor.id] = base.copy(
                    packageName = packageName,
                    moduleName = moduleName
                )
            }
        }
    }

    /** 切换嵌套类模式：回到主类并重置非主类的覆盖配置。
     *
     * 进出泛型包装模式时类集合会发生结构性变化（主类换成数据类、id 1 换成包装类），
     * 旧的非主类覆盖与类名快照都会错配到别的类上，因此这两种切换下清空非主类覆盖并
     * 丢弃类名快照，让新结构按默认规则重新命名。
     */
    private fun onNestedModeChanged() {
        val previous = lastNestedMode
        val current = currentNestedMode()
        lastNestedMode = current
        val structureChanged = previous == NestedClassMode.GENERIC_WRAPPER ||
            current == NestedClassMode.GENERIC_WRAPPER
        selectedClassId = 0
        classOverrides.keys.filter { it != 0 }.forEach { id ->
            classOverrides[id] = if (structureChanged) {
                EntityClassOverride()
            } else {
                (classOverrides[id] ?: EntityClassOverride()).copy(
                    packageName = null,
                    moduleName = null
                )
            }
        }
        if (structureChanged) {
            latestClasses = emptyList()
        }
        materializeSeparateClassOverrides()
        syncFieldsForSelectedClass()
        onOptionsChanged()
        jumpToSelectedClassInPreview()
    }

    /** 切换当前编辑的生成类：左侧字段随之更新，独立类模式同时切换预览文件。 */
    private fun selectClass(classId: Int) {
        if (selectedClassId == classId) {
            return
        }
        if (latestClasses.isNotEmpty() && latestClasses.none { it.id == classId }) {
            return
        }
        if (!disposed) {
            syncCodeEditorContent()
        }
        selectedClassId = classId
        syncingClassCombo = true
        try {
            for (index in 0 until classCombo.itemCount) {
                if (classCombo.getItemAt(index).id == classId) {
                    classCombo.selectedIndex = index
                    break
                }
            }
        } finally {
            syncingClassCombo = false
        }
        syncFieldsForSelectedClass()
        if (separateFileMode() && latestOutcome != null) {
            showPreviewFile(latestOutcome)
        }
        jumpToSelectedClassInPreview()
        updateValidationHints()
    }

    /** 指定类继承的父类；主类读取配置字段，非主类读取类级覆盖。 */
    private fun superClassOf(info: ClassUiInfo): String? =
        if (info.isRoot) {
            superClassName
        } else {
            classOverrides[info.id]?.superClassName?.trim()?.takeIf { it.isNotEmpty() }
        }

    /** 指定类实现的接口列表；主类读取配置字段，非主类读取类级覆盖。 */
    private fun interfacesOf(info: ClassUiInfo): List<String> =
        if (info.isRoot) {
            interfaceNames.toList()
        } else {
            classOverrides[info.id]?.interfaceNames.orEmpty()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }

    /** 写入指定类的继承配置；主类写配置字段，非主类写类级覆盖。 */
    private fun setInheritanceFor(info: ClassUiInfo, superClass: String?, interfaces: List<String>) {
        val normalizedSuper = superClass?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedInterfaces = interfaces.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (info.isRoot) {
            superClassName = normalizedSuper
            interfaceNames.clear()
            interfaceNames.addAll(normalizedInterfaces)
        } else {
            val existing = classOverrides[info.id] ?: EntityClassOverride()
            classOverrides[info.id] = existing.copy(
                superClassName = normalizedSuper,
                interfaceNames = normalizedInterfaces
            )
        }
    }

    private fun chooseInheritance() {
        val info = selectedClassInfo()
        val currentSuperClass = superClassOf(info)
        val currentInterfaces = interfacesOf(info)
        val dialog = EntityInheritanceDialog(
            project,
            currentSuperClass,
            currentInterfaces,
            info.name.trim()
        )
        if (!dialog.showAndGet()) {
            return
        }
        val newSuperClass = dialog.selectedSuperClass?.trim()?.takeIf { it.isNotEmpty() }
        val newInterfaces = dialog.selectedInterfaces
        if (newSuperClass == currentSuperClass && newInterfaces == currentInterfaces) {
            return
        }
        setInheritanceFor(info, newSuperClass, newInterfaces)
        onOptionsChanged()
    }

    /** 类名输入框省略号的悬停提示，选过继承后展示当前类的配置。 */
    private fun inheritanceTooltip(): String {
        val info = selectedClassInfo()
        val parts = ArrayList<String>()
        superClassOf(info)?.let { parts.add("extends $it") }
        val interfaces = interfacesOf(info)
        if (interfaces.isNotEmpty()) {
            parts.add("implements ${interfaces.joinToString(", ")}")
        }
        return if (parts.isEmpty()) {
            "Extend a class or implement interfaces"
        } else {
            "Extend a class or implement interfaces (current: ${parts.joinToString("; ")})"
        }
    }

    /** 输入框内右侧的省略号扩展按钮。 */
    private fun ellipsisExtension(
        tooltip: () -> String,
        action: () -> Unit
    ): ExtendableTextComponent.Extension = object : ExtendableTextComponent.Extension {
        override fun getIcon(hovered: Boolean): Icon = AllIcons.General.Ellipsis

        override fun getTooltip(): String = tooltip()

        override fun getActionOnClick(): Runnable = Runnable { action() }
    }

    private fun packageValidationErrorFor(moduleName: String, packageName: String): String? {
        if (packageName.isEmpty()) {
            return if (moduleName == context.module.name) {
                "${PACKAGE_ERROR_PREFIX}must not be empty."
            } else {
                "${PACKAGE_ERROR_PREFIX}is required for module \"$moduleName\"."
            }
        }
        if (!EntityJavaNames.isValidPackageName(packageName)) {
            return "${PACKAGE_ERROR_PREFIX}is invalid: $packageName (use dot-separated Java identifiers)."
        }
        return null
    }

    private fun packageValidationError(): String? {
        val info = selectedClassInfo()
        return packageValidationErrorFor(info.moduleName, info.packageName.trim())
    }

    private fun classValidationErrorFor(
        info: ClassUiInfo,
        all: List<ClassUiInfo>,
        rawName: String = info.name
    ): String? {
        val className = rawName.trim()
        if (className.isEmpty()) {
            return "${CLASS_ERROR_PREFIX}must not be empty."
        }
        if (!EntityJavaNames.isValidIdentifier(className)) {
            return "${CLASS_ERROR_PREFIX}is not a valid Java identifier: $className"
        }
        if (!EntityJavaNames.isValidClassName(className)) {
            return "${CLASS_ERROR_PREFIX}\"$className\" conflicts with a reserved Java or annotation type."
        }
        if (all.any { it.id != info.id && it.name.trim() == className }) {
            return "${CLASS_ERROR_PREFIX}\"$className\" conflicts with another generated class."
        }
        val inherited = (listOfNotNull(superClassOf(info)) + interfacesOf(info))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val inheritedSimpleNames = inherited.map { it.substringAfterLast('.') }
        if (className in inheritedSimpleNames ||
            inheritedSimpleNames.size != inheritedSimpleNames.toSet().size
        ) {
            return "${CLASS_ERROR_PREFIX}conflicts with the superclass or interface names."
        }
        return null
    }

    private fun classValidationError(): String? {
        val all = effectiveClasses()
        val info = selectedClassInfo()
        return classValidationErrorFor(info, all, classNameField.text)
    }

    private fun currentNamingStrategy(): FieldNamingStrategy =
        namingCombo.selectedItem as? FieldNamingStrategy ?: FieldNamingStrategy.SAME_AS_DATA

    private fun requiresSerializationFramework(): Boolean {
        val strategy = currentNamingStrategy()
        return fieldNameMismatchCache.getOrPut(strategy) {
            EntityCodeGenerator.needsSerializationFramework(root, strategy)
        }
    }

    private fun serializationValidationError(): String? {
        if (serializationDropdown.selectedItems.isNotEmpty()) {
            return null
        }
        if (!requiresSerializationFramework()) {
            return null
        }
        // 区分两种原因：字段名与 key 不一致，或首字母大写无法通过 getter 映射
        return if (EntityCodeGenerator.hasFieldNameMismatch(root, currentNamingStrategy())) {
            EntityCodeGenerator.SERIALIZATION_FRAMEWORK_REQUIRED
        } else {
            EntityCodeGenerator.UPPERCASE_FIELD_FRAMEWORK_REQUIRED
        }
    }

    private fun validateInputs(): String? {
        val all = effectiveClasses()
        all.forEach { info ->
            packageValidationErrorFor(info.moduleName, info.packageName.trim())?.let { return it }
        }
        all.forEach { info ->
            classValidationErrorFor(info, all)?.let { return it }
        }
        return serializationValidationError()
    }

    /** 实时刷新包名、类名与序列化框架约束的内联错误提示。 */
    private fun updateValidationHints() {
        packageErrorLabel.showError(packageValidationError())
        classNameErrorLabel.showError(classValidationError())
        serializationErrorLabel.showError(
            when (serializationValidationError()) {
                EntityCodeGenerator.SERIALIZATION_FRAMEWORK_REQUIRED ->
                    "Select a serialization framework because field names differ from data keys."

                EntityCodeGenerator.UPPERCASE_FIELD_FRAMEWORK_REQUIRED ->
                    "Select a serialization framework: some fields start with an uppercase letter " +
                        "(e.g. Label) and cannot be mapped through getter/setter naming."

                else -> null
            }
        )
    }

    private fun currentConfig(): EntityGenerationConfig {
        val lombokSelection = lombokDropdown.selectedItems
        val serializationSelection = serializationDropdown.selectedItems
        val root = rootClassInfo()
        val nestedMode = currentNestedMode()
        val overrides = HashMap<Int, EntityClassOverride>()
        effectiveClasses().filter { !it.isRoot }.forEach { info ->
            val className = info.name.trim().ifEmpty { null }
            val superClass = superClassOf(info)
            val interfaces = interfacesOf(info)
            overrides[info.id] = if (separateFileMode()) {
                EntityClassOverride(
                    className = className,
                    packageName = info.packageName.trim().ifEmpty { null },
                    moduleName = info.moduleName.trim().ifEmpty { null },
                    superClassName = superClass,
                    interfaceNames = interfaces
                )
            } else {
                // 内部类模式只同步类名重命名与继承配置，包名与模块始终沿用主类
                EntityClassOverride(
                    className = className,
                    superClassName = superClass,
                    interfaceNames = interfaces
                )
            }
        }
        return EntityGenerationConfig(
            packageName = root.packageName.trim(),
            className = root.name.trim(),
            nestedMode = nestedMode,
            useLombok = lombokSelection.isNotEmpty(),
            lombokAnnotations = lombokSelection,
            lombokAttributes = lombokAttributes,
            serializationFrameworks = serializationSelection,
            fieldNamingStrategy = currentNamingStrategy(),
            sourceDescription = context.sourceDescription,
            superClassName = superClassName,
            interfaceNames = interfaceNames.toList(),
            moduleName = root.moduleName.trim().ifEmpty { context.module.name },
            classOverrides = overrides,
            wrapperClassName = wrapperClassNameOf()
        )
    }

    /**
     * 包装类名：优先用户在类选择下拉框选中包装类时输入的类名，否则沿用已记录的覆盖。
     *
     * 主类在泛型包装模式下是数据类，包装类默认名保留 `BaseResult`，重命名走逐类覆盖。
     */
    private fun wrapperClassNameOf(): String {
        val wrapper = effectiveClasses().firstOrNull { it.isWrapper }
            ?: return EntityCodeGenerator.DEFAULT_WRAPPER_CLASS_NAME
        return classOverrides[wrapper.id]?.className?.trim()?.takeIf { it.isNotEmpty() }
            ?: wrapper.name.trim().ifEmpty { EntityCodeGenerator.DEFAULT_WRAPPER_CLASS_NAME }
    }

    // ===== 生成与预览刷新 =====

    /**
     * 定时触发的刷新统一转投到当前模态状态执行。
     *
     * javax.swing.Timer 的 ActionEvent 不属于用户活动事件，回调期间处于写不安全上下文，
     * 直接刷新会在提交预览虚拟文档（commitDocument）时触发 Write-unsafe context。
     * 当前模态即本对话框的写安全模态，经 invokeLater 执行既保持写安全又不被模态阻塞。
     */
    private fun scheduleRefreshGeneration() {
        if (disposed) {
            return
        }
        ApplicationManager.getApplication().invokeLater(
            { if (!disposed) refreshGeneration() },
            ModalityState.current()
        )
    }

    private fun refreshGeneration() {
        if (disposed) {
            return
        }
        if (optionsDirty) {
            editedContents.clear()
            optionsDirty = false
        }
        updateValidationHints()
        val inputError = validateInputs()
        if (inputError != null) {
            latestError = inputError
            latestConfig = null
            latestOutcome = null
            currentConflicts = emptyList()
            updateConflicts(emptyList())
            updateFilePreview(null)
            setCodePreviewText(null, "// $inputError")
            return
        }
        val config = currentConfig()
        val outcome = try {
            EntityCodeGenerator.generate(root, config)
        } catch (e: Exception) {
            val message = e.message ?: "Cannot generate entity classes."
            latestError = message
            latestConfig = null
            latestOutcome = null
            currentConflicts = emptyList()
            updateConflicts(emptyList())
            updateFilePreview(null)
            setCodePreviewText(null, "// $message")
            return
        }
        val conflicts = EntityGenerationService.conflicts(context, outcome.files)
        latestError = null
        latestConfig = config
        latestOutcome = outcome
        currentConflicts = conflicts
        updateConflicts(conflicts)
        updateFilePreview(outcome)
    }

    private fun updateConflicts(conflicts: List<String>) {
        if (conflicts.isEmpty()) {
            conflictArea.text = ""
            conflictScroll.isVisible = false
            overwriteCheck.isVisible = false
            overwriteCheck.isSelected = false
        } else {
            conflictArea.text = buildString {
                append("The following files already exist:")
                conflicts.forEach { append("\n  - ").append(it) }
            }
            conflictScroll.isVisible = true
            overwriteCheck.isVisible = true
        }
        optionsPanel.revalidate()
        optionsPanel.repaint()
    }

    private fun updateFilePreview(outcome: EntityGenerationOutcome?) {
        if (outcome != null) {
            latestClasses = outcome.classes
            if (latestClasses.isNotEmpty() && latestClasses.none { it.id == selectedClassId }) {
                selectedClassId = latestClasses.first().id
            }
            materializeSeparateClassOverrides(outcome.classes)
        }
        syncClassCombo(outcome)
        updateClassFieldStates()
        updatePackageFieldHints()
        updateReplaceHint()
        if (outcome == null) {
            selectedPreviewFile = null
            currentPreviewFile = null
            setCodePreviewText(null, "")
        } else {
            showPreviewFile(outcome)
        }
    }

    /** 同步代码预览头部的类选择下拉框；仅存在多个生成类时展示。 */
    private fun syncClassCombo(outcome: EntityGenerationOutcome?) {
        syncingClassCombo = true
        try {
            if (outcome == null) {
                val visible = latestClasses.size > 1
                classCombo.isVisible = visible
                classCombo.isEnabled = visible
                return
            }
            val classes = outcome.classes
            classCombo.removeAllItems()
            if (classes.size <= 1) {
                classCombo.isVisible = false
                classCombo.isEnabled = false
                return
            }
            val infos = effectiveClasses()
            classes.forEach { descriptor ->
                val name = infos.firstOrNull { it.id == descriptor.id }?.name ?: descriptor.name
                classCombo.addItem(
                    EntityClassChoice(descriptor.id, name, descriptor.isRoot, descriptor.isWrapper)
                )
            }
            var selectedIndex = classes.indexOfFirst { it.id == selectedClassId }
            if (selectedIndex < 0) {
                selectedIndex = 0
                selectedClassId = classes.first().id
            }
            classCombo.isVisible = true
            classCombo.isEnabled = true
            classCombo.selectedIndex = selectedIndex
        } finally {
            syncingClassCombo = false
        }
        classCombo.parent?.revalidate()
        classCombo.parent?.repaint()
    }

    private fun onPreviewClassSelected() {
        val choice = classCombo.selectedItem as? EntityClassChoice ?: return
        if (choice.id != selectedClassId) {
            selectClass(choice.id)
        }
    }

    /** 泛型包装模式下把返回值提示换成实际生效的 `BaseResult<数据类>`，其余模式恢复默认文案。 */
    private fun updateReplaceHint() {
        if (!context.canReplaceReturnType) {
            return
        }
        val outcome = latestOutcome
        val generic = outcome?.genericReturnType
        if (outcome == null || generic == null) {
            replaceHintLabel.text = defaultReplaceHint
            replaceHintLabel.toolTipText = defaultReplaceHint
            replaceReturnCheck.toolTipText =
                "Update ${context.target.methodName}'s return type to the generated entity class"
            return
        }
        val text = "Return type will be ${outcome.returnTypeDisplay()} " +
            "(\"${generic.argumentSourceField}\" becomes the type argument)."
        replaceHintLabel.text = text
        replaceHintLabel.toolTipText = text
        replaceReturnCheck.toolTipText =
            "Update ${context.target.methodName}'s return type to ${generic.displayText}"
    }

    private fun showPreviewFile(outcome: EntityGenerationOutcome?) {
        if (outcome == null) {
            selectedPreviewFile = null
            currentPreviewFile = null
            setCodePreviewText(null, "")
            return
        }
        // 单文件模式唯一文件包含全部类；独立文件模式按选中类 id 定位对应文件
        val file = outcome.files.firstOrNull { selectedClassId in it.classIds }
            ?: outcome.files.firstOrNull { it.className == outcome.rootClassName }
            ?: outcome.files.firstOrNull()
        if (file == null) {
            selectedPreviewFile = null
            currentPreviewFile = null
            setCodePreviewText(null, "")
            return
        }
        selectedPreviewFile = file.fileName
        val content = editedContents[file.fileName] ?: file.content
        setCodePreviewText(file.fileName, content)
    }

    private fun setCodePreviewText(fileName: String?, text: String) {
        currentPreviewFile = fileName
        clearClassDeclarationMarker()
        // 虚拟文件名与当前预览的生成文件保持一致，否则 public 顶层类会被报文件名不匹配
        if (fileName != null && codeDocument.rename(fileName)) {
            codePreviewField.setNewDocumentAndFileType(codeDocument.fileType, codeDocument.document)
        }
        if (codePreviewField.document.text != text) {
            suppressCodeChanges = true
            try {
                codePreviewField.setText(text)
            } finally {
                suppressCodeChanges = false
            }
        }
        codePreviewField.reinstallFolding()
        refreshSelectedClassMarker()
    }

    /** 预览中当前选中类的声明位置；按类名定位类声明，找不到时返回 null。 */
    private data class ClassDeclarationLocation(
        val startOffset: Int,
        val endOffset: Int,
        val className: String,
        val isRoot: Boolean,
        val isWrapper: Boolean = false
    )

    private fun selectedClassDeclarationLocation(text: String): ClassDeclarationLocation? {
        val info = selectedClassInfo()
        val className = info.name.trim()
        if (className.isEmpty() || text.isEmpty()) {
            return null
        }
        val pattern = Regex("\\b(?:class|interface|enum|record)\\s+(${Regex.escape(className)})\\b")
        val match = pattern.find(text) ?: return null
        val nameRange = match.groups[1]?.range ?: return null
        return ClassDeclarationLocation(
            nameRange.first,
            nameRange.last + 1,
            className,
            info.isRoot,
            info.isWrapper
        )
    }

    /** 切换类时把代码预览光标和滚动位置移到当前类声明处，并将声明居中显示。 */
    private fun jumpToSelectedClassInPreview() {
        if (disposed) {
            return
        }
        val editor = codePreviewField.getEditor(true) ?: return
        val location = selectedClassDeclarationLocation(editor.document.text) ?: return
        editor.caretModel.moveToOffset(location.startOffset)
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        refreshSelectedClassMarker(editor, location)
    }

    /** 在选中类声明前显示 gutter 图标标记；编辑器未就绪时稍后由 [EntityPreviewField] 回调补齐。 */
    private fun refreshSelectedClassMarker(
        editor: Editor? = codePreviewField.getEditor(false),
        location: ClassDeclarationLocation? = null
    ) {
        clearClassDeclarationMarker()
        if (editor == null || editor.isDisposed) {
            return
        }
        val document = editor.document
        val target = location ?: selectedClassDeclarationLocation(document.text) ?: return
        if (target.endOffset > document.textLength) {
            return
        }
        val highlighter = editor.markupModel.addRangeHighlighter(
            target.startOffset,
            target.endOffset,
            HighlighterLayer.SYNTAX,
            null,
            HighlighterTargetArea.EXACT_RANGE
        )
        highlighter.gutterIconRenderer =
            EntityClassDeclarationGutterRenderer(target.isRoot, target.isWrapper, target.className)
        classMarkerEditor = editor
        classMarkerHighlighter = highlighter
    }

    private fun clearClassDeclarationMarker() {
        val editor = classMarkerEditor
        val highlighter = classMarkerHighlighter
        classMarkerEditor = null
        classMarkerHighlighter = null
        if (editor != null && highlighter != null && !editor.isDisposed) {
            editor.markupModel.removeHighlighter(highlighter)
        }
    }

    private fun onCodeEdited() {
        if (suppressCodeChanges || disposed) {
            return
        }
        val fileName = currentPreviewFile ?: return
        val original = latestOutcome?.files?.firstOrNull { it.fileName == fileName }?.content
        if (original == null) {
            editedContents.remove(fileName)
            return
        }
        val current = codePreviewField.document.text
        if (current == original) {
            editedContents.remove(fileName)
        } else {
            editedContents[fileName] = current
        }
    }

    private fun syncCodeEditorContent() {
        if (disposed) {
            return
        }
        onCodeEdited()
    }

    // ===== 格式化与折叠 =====

    private fun formatDataPreview() {
        val document = dataPreviewField.document
        if (document.textLength == 0) {
            return
        }
        if (document.textLength <= SYNC_FORMAT_CHARS) {
            reformatDocument(dataDocument.psiFile, document)
            dataPreviewField.reinstallFolding()
            return
        }
        val regenerated = EntityPreviewContent.dataPreview(root, context.dataFormat, DATA_PREVIEW_LIMIT)
        if (document.text != regenerated.text) {
            dataPreviewField.setText(regenerated.text)
        }
        dataPreviewField.reinstallFolding()
    }

    private fun formatCodePreview() {
        val document = codePreviewField.document
        if (document.textLength == 0 || document.textLength > SYNC_FORMAT_CHARS) {
            return
        }
        reformatDocument(codeDocument.psiFile, document)
        syncCodeEditorContent()
        codePreviewField.reinstallFolding()
    }

    /** 用平台代码风格格式化文档；返回文本是否发生变化。 */
    private fun reformatDocument(psiFile: PsiFile, document: Document): Boolean {
        val before = document.text
        val after = runCatching {
            WriteCommandAction.runWriteCommandAction(project) {
                val psiManager = PsiDocumentManager.getInstance(project)
                psiManager.commitDocument(document)
                CodeStyleManager.getInstance(project).reformatText(psiFile, 0, document.textLength)
                psiManager.commitDocument(document)
            }
            document.text
        }.getOrNull() ?: return false
        return after != before
    }

    // ===== 布局辅助 =====

    private fun buildOptionsPanel(): JPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = JBUI.Borders.emptyRight(JBUI.scale(4))

        add(iconFieldRow(AllIcons.Nodes.Module, "Module", moduleField))
        add(Box.createVerticalStrut(JBUI.scale(8)))

        add(iconFieldRow(AllIcons.Nodes.Package, "Package name", packageField))
        add(Box.createVerticalStrut(JBUI.scale(2)))
        add(packageErrorLabel)
        add(Box.createVerticalStrut(JBUI.scale(6)))

        add(iconFieldRow(AllIcons.Nodes.Class, "Class name", classNameField))
        add(Box.createVerticalStrut(JBUI.scale(2)))
        add(classNameErrorLabel)
        add(Box.createVerticalStrut(JBUI.scale(6)))

        add(iconFieldRow(AllIcons.Actions.ShowAsTree, "Nested structures", nestedCombo))
        add(Box.createVerticalStrut(JBUI.scale(8)))

        add(iconFieldRow(AllIcons.Nodes.Field, "Java field naming", namingCombo))
        add(Box.createVerticalStrut(JBUI.scale(3)))
        add(
            hintLabel("Keys that differ from field names require a serialization framework.").apply {
                toolTipText = "When a data key differs from the generated Java field name, select at " +
                    "least one serialization framework so the field is annotated with the original key."
            }
        )
        add(Box.createVerticalStrut(JBUI.scale(10)))

        add(
            iconFieldRow(
                AllIcons.Nodes.Annotationtype,
                "Use Lombok",
                lombokDropdown,
                "Select Lombok annotations; clear all selections to disable Lombok. The gear on each row configures that annotation's attributes."
            )
        )
        add(Box.createVerticalStrut(JBUI.scale(10)))

        add(
            iconFieldRow(
                AllIcons.FileTypes.Json,
                "Add serialization annotations",
                serializationDropdown,
                "Select serialization frameworks; clear all selections to disable annotations"
            )
        )
        add(Box.createVerticalStrut(JBUI.scale(2)))
        add(serializationErrorLabel)
        add(Box.createVerticalStrut(JBUI.scale(6)))

        add(fullWidthRow(replaceReturnCheck))
        add(Box.createVerticalStrut(JBUI.scale(3)))
        add(fullWidthRow(replaceHintLabel))
        add(Box.createVerticalStrut(JBUI.scale(10)))

        add(sectionLabel("Existing files"))
        add(Box.createVerticalStrut(JBUI.scale(4)))
        add(conflictScroll)
        add(Box.createVerticalStrut(JBUI.scale(4)))
        add(fullWidthRow(overwriteCheck))
        add(Box.createVerticalStrut(JBUI.scale(8)))
    }

    private fun buildDataPreviewPanel(): JPanel = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.emptyRight(JBUI.scale(4))
        add(
            JPanel(BorderLayout()).apply {
                isOpaque = false
                border = JBUI.Borders.empty(0, 0, JBUI.scale(4), 0)
                add(dataTitleLabel, BorderLayout.WEST)
                add(
                    JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(2), 0)).apply {
                        isOpaque = false
                        add(dataExpandButton)
                        add(dataCollapseButton)
                        add(dataFormatButton)
                    },
                    BorderLayout.EAST
                )
            },
            BorderLayout.NORTH
        )
        add(dataPreviewField, BorderLayout.CENTER)
    }

    private fun buildCodePreviewPanel(): JPanel = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.emptyLeft(JBUI.scale(4))
        add(
            JPanel(BorderLayout()).apply {
                isOpaque = false
                border = JBUI.Borders.empty(0, 0, JBUI.scale(4), 0)
                add(
                    JBLabel("Generated Java preview (editable)").apply {
                        font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
                        toolTipText = "Edit the generated Java code; code completion is available"
                    },
                    BorderLayout.WEST
                )
                add(
                    JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(2), 0)).apply {
                        isOpaque = false
                        add(classCombo)
                        add(codeExpandButton)
                        add(codeCollapseButton)
                        add(codeFormatButton)
                    },
                    BorderLayout.EAST
                )
            },
            BorderLayout.NORTH
        )
        add(codePreviewField, BorderLayout.CENTER)
    }

    private fun previewActionButton(icon: Icon, tooltip: String, action: () -> Unit): JButton =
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

    private fun iconFieldRow(
        icon: Icon,
        description: String,
        component: JComponent,
        tooltip: String = description
    ): JComponent {
        val iconLabel = JBLabel(icon).apply {
            toolTipText = tooltip
            accessibleContext?.setAccessibleName(description)
        }
        val row = object : JPanel(BorderLayout(JBUI.scale(6), 0)) {
            override fun getMaximumSize(): Dimension =
                Dimension(Int.MAX_VALUE, preferredSize.height.coerceAtLeast(JBUI.scale(24)))
        }
        row.isOpaque = false
        row.alignmentX = Component.LEFT_ALIGNMENT
        row.add(iconLabel, BorderLayout.WEST)
        row.add(component, BorderLayout.CENTER)
        return row
    }

    private fun sectionLabel(text: String): JBLabel = JBLabel(text).apply {
        alignmentX = Component.LEFT_ALIGNMENT
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
    }

    private fun hintLabel(text: String): JBLabel = JBLabel(text).apply {
        alignmentX = Component.LEFT_ALIGNMENT
        font = UIUtil.getLabelFont().deriveFont(UIUtil.getLabelFont().size2D - 1f)
        foreground = UIUtil.getLabelDisabledForeground()
        toolTipText = text
    }

    private fun fullWidthRow(component: JComponent): JComponent {
        val row = object : JPanel(BorderLayout()) {
            override fun getMaximumSize(): Dimension =
                Dimension(Int.MAX_VALUE, preferredSize.height.coerceAtLeast(JBUI.scale(1)))
        }
        row.isOpaque = false
        row.alignmentX = Component.LEFT_ALIGNMENT
        row.add(component, BorderLayout.CENTER)
        return row
    }

    private fun fixedHeightScroll(area: JTextArea, height: Int): JBScrollPane = JBScrollPane(area).apply {
        alignmentX = Component.LEFT_ALIGNMENT
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        preferredSize = Dimension(JBUI.scale(360), JBUI.scale(height))
        maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(height))
        minimumSize = Dimension(JBUI.scale(200), JBUI.scale(height))
    }

    private fun createInfoArea(): JTextArea = JTextArea().apply {
        isEditable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
        font = UIUtil.getLabelFont()
        foreground = UIUtil.getLabelForeground()
        border = JBUI.Borders.empty(4)
    }

    // ===== 测试钩子 =====

    internal fun dataPreviewTextForTest(): String = dataPreviewField.document.text

    internal fun codePreviewTextForTest(): String = codePreviewField.document.text

    internal fun dataPreviewEditorForTest(): Editor? = dataPreviewField.getEditor(true)

    internal fun codePreviewEditorForTest(): Editor? = codePreviewField.getEditor(true)

    internal fun codePreviewCaretOffsetForTest(): Int? =
        codePreviewField.getEditor(false)?.caretModel?.offset

    internal fun selectedClassGutterTooltipForTest(): String? =
        classMarkerHighlighter?.gutterIconRenderer?.tooltipText

    internal fun selectedClassGutterOffsetForTest(): Int? =
        classMarkerHighlighter?.startOffset

    internal fun dataEditorIsViewerForTest(): Boolean = dataPreviewField.isViewer

    internal fun codeEditorIsViewerForTest(): Boolean = codePreviewField.isViewer

    internal fun dataPreviewFileTypeForTest(): String = dataPreviewField.fileType.name

    internal fun codePreviewFileTypeForTest(): String = codePreviewField.fileType.name

    internal fun setDataExpandedForTest(expanded: Boolean) {
        dataPreviewField.setAllExpanded(expanded)
    }

    internal fun setCodeExpandedForTest(expanded: Boolean) {
        codePreviewField.setAllExpanded(expanded)
    }

    internal fun formatDataPreviewForTest() {
        formatDataPreview()
    }

    internal fun formatCodePreviewForTest() {
        formatCodePreview()
    }

    internal fun replaceDataTextForTest(text: String) {
        WriteCommandAction.runWriteCommandAction(project) {
            dataPreviewField.document.setText(text)
        }
    }

    internal fun setCodePreviewTextForTest(text: String) {
        codePreviewField.setText(text)
    }

    internal fun setNamingForTest(strategy: FieldNamingStrategy) {
        namingCombo.selectedItem = strategy
    }

    internal fun setNestedModeForTest(mode: NestedClassMode) {
        nestedCombo.selectedItem = mode
    }

    internal fun replaceHintTextForTest(): String = replaceHintLabel.text

    internal fun nestedModeTooltipForTest(): String = nestedCombo.toolTipText.orEmpty()

    internal fun toggleLombokForTest(annotation: LombokAnnotation) {
        lombokDropdown.toggleItem(annotation)
    }

    internal fun toggleSerializationForTest(framework: SerializationFramework) {
        serializationDropdown.toggleItem(framework)
    }

    internal fun selectPreviewFileForTest(fileName: String) {
        val file = latestOutcome?.files?.firstOrNull { it.fileName == fileName } ?: return
        val classId = file.classIds.firstOrNull() ?: return
        selectClass(classId)
    }

    internal fun classSelectorVisibleForTest(): Boolean = classCombo.isVisible

    internal fun classSelectorEnabledForTest(): Boolean = classCombo.isEnabled

    internal fun classSelectorItemsForTest(): List<String> =
        (0 until classCombo.itemCount).map { classCombo.getItemAt(it).name }

    internal fun classSelectorSelectedNameForTest(): String? =
        (classCombo.selectedItem as? EntityClassChoice)?.name

    internal fun classSelectorItemTagsForTest(): List<String> =
        (0 until classCombo.itemCount).map {
            entityClassKindLabel(classCombo.getItemAt(it).isRoot, classCombo.getItemAt(it).isWrapper)
        }

    internal fun classSelectorRenderedOptionForTest(index: Int): Component? =
        renderClassChoice(index, selected = false)

    internal fun classSelectorRenderedSelectedForTest(): Component? =
        renderClassChoice(-1, selected = false)

    private fun renderClassChoice(index: Int, selected: Boolean): Component? {
        val choice = if (index < 0) {
            classCombo.selectedItem as? EntityClassChoice
        } else if (index in 0 until classCombo.itemCount) {
            classCombo.getItemAt(index)
        } else {
            null
        } ?: return null
        val renderer = classCombo.renderer as? ListCellRenderer<*> ?: return null
        @Suppress("UNCHECKED_CAST")
        val typedRenderer = renderer as ListCellRenderer<EntityClassChoice>
        return typedRenderer.getListCellRendererComponent(
            JList<EntityClassChoice>(),
            choice,
            index,
            selected,
            false
        )
    }

    internal fun selectedClassIdForTest(): Int = selectedClassId

    internal fun selectClassForTest(classId: Int) {
        selectClass(classId)
    }

    internal fun classNameTextForTest(): String = classNameField.text

    internal fun moduleFieldEnabledForTest(): Boolean = moduleField.isEnabled

    internal fun packageFieldEnabledForTest(): Boolean = packageField.isEnabled

    internal fun nestedComboEnabledForTest(): Boolean = nestedCombo.isEnabled

    internal fun classNameFieldEnabledForTest(): Boolean = classNameField.isEnabled

    internal fun lombokSummaryForTest(): String = lombokDropdown.summaryText

    internal fun serializationSummaryForTest(): String = serializationDropdown.summaryText

    internal fun lombokSummaryChipsForTest(): List<String> = lombokDropdown.summaryChipTexts

    internal fun serializationSummaryChipsForTest(): List<String> =
        serializationDropdown.summaryChipTexts

    internal fun moduleFieldTextForTest(): String = moduleField.text

    internal fun moduleNameForTest(): String = selectedClassInfo().moduleName

    internal fun moduleEllipsisCountForTest(): Int = moduleField.extensions.size

    internal fun moduleEllipsisHasActionForTest(): Boolean =
        moduleField.extensions.singleOrNull()?.actionOnClick != null

    internal fun setModuleForTest(moduleName: String) {
        applyModuleSelection(moduleName)
    }

    internal fun packageTextForTest(): String = packageField.text

    internal fun setPackageTextForTest(text: String) {
        packageField.text = text
        onOptionsChanged()
    }

    internal fun packagePlaceholderForTest(): String = packageField.emptyText.text

    internal fun packageChooserAnchorForTest(): String = packageChooserAnchor()

    internal fun packageChooserPreferredModuleForTest(): String = packageChooserPreferredModule()

    internal fun packageChooserPreferredPackageForTest(): String = packageChooserPreferredPackage()

    internal fun selectPackageForTest(moduleName: String, packageName: String) {
        applyPackageSelection(EntityPackageSelection(moduleName, packageName))
    }

    internal fun removeLombokChipForTest(index: Int) {
        lombokDropdown.removeChipForTest(index)
    }

    internal fun removeSerializationChipForTest(index: Int) {
        serializationDropdown.removeChipForTest(index)
    }

    internal fun lombokChipHasRemoveAreaForTest(index: Int): Boolean =
        lombokDropdown.chipHasRemoveAreaForTest(index)

    internal fun serializationChipHasRemoveAreaForTest(index: Int): Boolean =
        serializationDropdown.chipHasRemoveAreaForTest(index)

    internal fun setClassNameTextForTest(text: String) {
        classNameField.text = text
        onOptionsChanged()
    }

    internal fun packageErrorForTest(): String = packageErrorLabel.text

    internal fun classNameErrorForTest(): String = classNameErrorLabel.text

    internal fun serializationErrorForTest(): String = serializationErrorLabel.text

    internal fun validateInputsForTest(): String? = validateInputs()

    internal fun packageEllipsisCountForTest(): Int = packageField.extensions.size

    internal fun classNameEllipsisCountForTest(): Int = classNameField.extensions.size

    internal fun packageEllipsisHasActionForTest(): Boolean =
        packageField.extensions.singleOrNull()?.actionOnClick != null

    internal fun classNameEllipsisHasActionForTest(): Boolean =
        classNameField.extensions.singleOrNull()?.actionOnClick != null

    internal fun classNameEllipsisTooltipForTest(): String? =
        classNameField.extensions.singleOrNull()?.tooltip

    internal fun setInheritanceForTest(superClass: String?, interfaces: List<String>) {
        setInheritanceFor(selectedClassInfo(), superClass, interfaces)
        onOptionsChanged()
    }

    internal fun superClassNameForTest(): String? = superClassOf(selectedClassInfo())

    internal fun interfaceNamesForTest(): List<String> = interfacesOf(selectedClassInfo())

    internal fun mainSplitterForTest(): JBSplitter = mainSplitter

    internal fun previewSplitterForTest(): JBSplitter = previewSplitter

    private companion object {
        const val REFRESH_DELAY_MILLIS = 180
        const val DATA_PREVIEW_LIMIT = 200_000
        const val SYNC_FORMAT_CHARS = 20_000
        const val PACKAGE_ERROR_PREFIX = "Package name "
        const val CLASS_ERROR_PREFIX = "Class name "
        const val NESTED_MODE_TOOLTIP =
            "How nested objects are written: static inner classes in one file, one file per class, " +
                "or a generic wrapper class (BaseResult<T>) whose first object field becomes the type argument"
        const val NESTED_MODE_LOCKED_TOOLTIP = "Nested structures can only be changed from the main class."
        const val MAPPING_TEST_TITLE = "Serialization Mapping Test"
    }
}

/** 外置于字段下方的内联校验提示：无错误时不占空间。 */
private class InlineErrorLabel : JLabel() {
    init {
        alignmentX = Component.LEFT_ALIGNMENT
        font = UIUtil.getLabelFont().deriveFont(UIUtil.getLabelFont().size2D - 1f)
        foreground = JBColor(Color(0xC7222D), Color(0xFF6B68))
        border = JBUI.Borders.emptyLeft(JBUI.scale(22))
        isVisible = false
    }

    fun showError(message: String?) {
        val error = message.orEmpty()
        text = error
        toolTipText = message
        isVisible = error.isNotEmpty()
    }

    override fun getPreferredSize(): Dimension =
        if (text.isEmpty()) Dimension(0, 0) else super.getPreferredSize()

    override fun getMaximumSize(): Dimension =
        Dimension(Int.MAX_VALUE, preferredSize.height)

    override fun getMinimumSize(): Dimension =
        Dimension(0, preferredSize.height)
}

/**
 * 「测试映射」结果弹窗：展示按当前所选序列化框架对数据与生成类做的静态往返分析结论。
 *
 * 头部给出总体结论（通过 / 存在无法映射的字段），下方只读文本区逐条列出映射失败的字段
 * （数据路径、原始 key、生成字段名、该框架实际推导出的属性名）。
 */
private class EntityMappingResultDialog(
    project: Project,
    private val report: EntityMappingReport
) : DialogWrapper(project) {

    init {
        title = "Serialization Mapping Test"
        setOKButtonText("Close")
        init()
    }

    override fun createActions(): Array<Action> = arrayOf(okAction)

    override fun createCenterPanel(): JComponent {
        val header = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
            isOpaque = false
            add(JBLabel(if (report.ok) AllIcons.General.InspectionsOK else AllIcons.General.Error))
            add(
                JBLabel(headline()).apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
                }
            )
        }
        val area = JTextArea(body()).apply {
            isEditable = false
            lineWrap = false
            wrapStyleWord = false
            font = Font(Font.MONOSPACED, Font.PLAIN, UIUtil.getLabelFont().size)
            foreground = UIUtil.getLabelForeground()
            border = JBUI.Borders.empty(6)
            caretPosition = 0
        }
        val lineCount = report.issues.size.coerceAtMost(40) + 6
        val scroll = JBScrollPane(area).apply {
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            preferredSize = Dimension(JBUI.scale(620), JBUI.scale(lineCount * 18 + 16).coerceAtMost(JBUI.scale(420)))
        }
        return JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4)
            add(header, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            preferredSize = Dimension(JBUI.scale(660), JBUI.scale(200))
        }
    }

    private fun frameworkLabel(): String =
        if (report.usedRuntimeDefault) "${report.framework.displayName} (runtime default, no framework selected)"
        else report.framework.displayName

    private fun headline(): String = when {
        report.ok -> "Mapping OK: all ${report.totalFields} field(s) map to their data keys."
        else -> "${report.issues.size} of ${report.totalFields} field(s) cannot be mapped under ${frameworkLabel()}."
    }

    private fun body(): String = buildString {
        append("Serialization framework: ").append(frameworkLabel()).append('\n')
        if (report.ok) {
            append("Round-trip result: every field can be serialized and deserialized correctly.")
            return@buildString
        }
        append("Round-trip result: the fields below would be lost or mis-mapped:\n\n")
        report.issues.take(40).forEach { issue ->
            append("  - ").append(issue.path).append('\n')
            append("      data key: \"").append(issue.rawKey).append("\"\n")
            append("      java field: ").append(issue.fieldName).append('\n')
            append("      mapped as: \"").append(issue.effectiveName).append("\"\n\n")
        }
        if (report.issues.size > 40) {
            append("  ... and ").append(report.issues.size - 40).append(" more\n\n")
        }
        if (report.usedRuntimeDefault) {
            append(
                "Tip: select a serialization framework (e.g. Jackson) to add per-field " +
                    "annotations (@JsonProperty/@SerializedName) that fix these mappings."
            )
        } else {
            append("Tip: adjust the field naming strategy or the selected framework to fix these mappings.")
        }
    }
}
