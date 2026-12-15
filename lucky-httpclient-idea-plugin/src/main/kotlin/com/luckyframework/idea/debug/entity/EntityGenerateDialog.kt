package com.luckyframework.idea.debug.entity

import com.google.gson.JsonElement
import com.intellij.icons.AllIcons
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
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
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextArea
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
    private var syncingFileCombo = false
    private var disposed = false

    /** 选项已变化、等待下一次刷新：刷新时丢弃旧的代码编辑内容。 */
    private var optionsDirty = false

    /** 根实体类继承的父类全限定名；null 表示不继承。 */
    private var superClassName: String? = null

    /** 根实体类实现的接口全限定名列表，保持添加顺序。 */
    private val interfaceNames = LinkedHashSet<String>()

    /** 生成目标模块名，默认为当前接口所在模块。 */
    private var selectedModuleName: String = context.module.name

    /** 各字段命名策略下生成的字段名是否与数据 key 不一致（数据树不可变，可缓存）。 */
    private val fieldNameMismatchCache = HashMap<FieldNamingStrategy, Boolean>()

    /** 各预览文件相对最近一次生成结果的编辑内容。 */
    private val editedContents = HashMap<String, String>()

    /** 当前代码预览正在展示的文件名；错误提示状态为 null。 */
    private var currentPreviewFile: String? = null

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

    private val classNameField = ExtendableTextField(context.defaultClassName).apply {
        emptyText.text = "e.g. UserInfoResponse"
        toolTipText = "Entity class name. Use the ellipsis in the field to extend a class or implement interfaces."
        addExtension(
            ellipsisExtension(::inheritanceTooltip) { chooseInheritance() }
        )
    }

    private val nestedCombo = ComboBox<NestedClassMode>().apply {
        NestedClassMode.values().forEach { addItem(it) }
        selectedItem = NestedClassMode.INNER_CLASS
        toolTipText = "How nested objects are written: static inner classes in one file, or one file per class"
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
        emptyText = "None",
        onSelectionChanged = { onDropdownSelectionChanged() }
    )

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

    private val replaceHintLabel = JBLabel(
        if (context.canReplaceReturnType) {
            "Array results are returned as List<${context.defaultClassName}>."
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
        folding = codeFolding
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

    private val fileCombo = ComboBox<String>().apply {
        isVisible = false
        toolTipText = "Select the generated Java file to preview or edit"
        addActionListener {
            if (!syncingFileCombo) {
                onPreviewFileSelected()
            }
        }
    }

    private val conflictScroll = fixedHeightScroll(conflictArea, 84).apply {
        isVisible = false
    }

    private val refreshTimer = Timer(REFRESH_DELAY_MILLIS) { refreshGeneration() }.apply {
        isRepeats = false
    }

    private val optionsPanel = buildOptionsPanel()
    private val dataPreviewPanel = buildDataPreviewPanel()
    private val codePreviewPanel = buildCodePreviewPanel()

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
        val center = JPanel(BorderLayout(JBUI.scale(10), 0)).apply {
            border = JBUI.Borders.empty(4, 0)
            preferredSize = Dimension(JBUI.scale(1120), JBUI.scale(680))
        }
        val optionsScroll = JBScrollPane(
            optionsPanel,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        ).apply {
            preferredSize = Dimension(JBUI.scale(390), JBUI.scale(640))
            minimumSize = Dimension(JBUI.scale(320), JBUI.scale(300))
            border = JBUI.Borders.empty()
        }
        val splitter = JBSplitter(true, 0.36f).apply {
            setFirstComponent(dataPreviewPanel)
            setSecondComponent(codePreviewPanel)
        }
        center.add(optionsScroll, BorderLayout.WEST)
        center.add(splitter, BorderLayout.CENTER)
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

    override fun dispose() {
        if (disposed) {
            super.dispose()
            return
        }
        disposed = true
        refreshTimer.stop()
        Disposer.dispose(dialogDisposable)
        super.dispose()
    }

    // ===== 选项与联动 =====

    private fun setupListeners() {
        val onFieldsChanged = object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                optionsDirty = true
                updateValidationHints()
                refreshTimer.restart()
            }
        }
        packageField.document.addDocumentListener(onFieldsChanged)
        classNameField.document.addDocumentListener(onFieldsChanged)
        codePreviewField.addDocumentListener(
            object : com.intellij.openapi.editor.event.DocumentListener {
                override fun documentChanged(event: com.intellij.openapi.editor.event.DocumentEvent) {
                    onCodeEdited()
                }
            }
        )
        nestedCombo.addItemListener { event ->
            if (event.stateChange == ItemEvent.SELECTED) {
                onOptionsChanged()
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

    private fun chooseModule() {
        val modules = ModuleManager.getInstance(project).modules.toList()
        if (modules.isEmpty()) {
            return
        }
        val dialog = EntityModuleChooserDialog(project, modules, selectedModuleName)
        if (!dialog.showAndGet()) {
            return
        }
        val chosen = dialog.selectedModuleName ?: return
        applyModuleSelection(chosen)
    }

    /**
     * 切换目标模块。
     *
     * 选择非当前模块时清空包名并将包名设为必填；切回当前模块且包名为空时恢复默认包名。
     */
    private fun applyModuleSelection(moduleName: String) {
        val normalized = moduleName.trim()
        if (normalized.isEmpty() || normalized == selectedModuleName) {
            return
        }
        setSelectedModule(normalized)
        if (normalized != context.module.name) {
            packageField.text = ""
        } else if (packageField.text.trim().isEmpty()) {
            packageField.text = context.defaultPackageName
        }
        updatePackageFieldHints()
        packageField.caretPosition = packageField.text.length
        onOptionsChanged()
    }

    private fun setSelectedModule(moduleName: String) {
        selectedModuleName = moduleName
        moduleField.text = moduleName
        moduleField.caretPosition = moduleName.length
    }

    /** 包输入框占位符与悬停提示随目标模块变化：非当前模块时提示必填。 */
    private fun updatePackageFieldHints() {
        if (selectedModuleName != context.module.name) {
            packageField.emptyText.text = "Required: choose or enter a package"
            packageField.toolTipText =
                "Package name is required when generating into module \"$selectedModuleName\"."
        } else {
            packageField.emptyText.text = "e.g. com.example.response"
            packageField.toolTipText =
                "Default: ${context.defaultPackageName} (current method package plus \"response\"). " +
                "Use the ellipsis in the field to choose a package from the project, or keep editing it directly."
        }
    }

    /** 包选择器的默认定位包：当前方法所在的包；没有包名时回退到输入框当前值。 */
    private fun packageChooserAnchor(): String {
        val interfacePackage = context.interfacePackage.trim()
        if (interfacePackage.isNotEmpty()) {
            return interfacePackage
        }
        return packageField.text.trim()
    }

    /** 包选择器默认展示的模块：始终定位到当前已选择的目标模块。 */
    private fun packageChooserPreferredModule(): String = selectedModuleName

    /** 包选择器默认定位的包：仅在当前模块生成时定位到方法所在包。 */
    private fun packageChooserPreferredPackage(): String =
        if (selectedModuleName == context.module.name) packageChooserAnchor() else ""

    private fun choosePackage() {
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

    /** 应用包选择结果；若所选包属于其他模块，同时把目标模块切换为该模块。 */
    private fun applyPackageSelection(selection: EntityPackageSelection) {
        val moduleName = selection.moduleName.trim()
        val packageName = selection.packageName.trim()
        if (moduleName.isEmpty() || packageName.isEmpty()) {
            return
        }
        if (moduleName != selectedModuleName) {
            setSelectedModule(moduleName)
        }
        updatePackageFieldHints()
        if (packageField.text.trim() != packageName) {
            packageField.text = packageName
            packageField.caretPosition = packageName.length
        }
        onOptionsChanged()
    }

    private fun chooseInheritance() {
        val dialog = EntityInheritanceDialog(
            project,
            superClassName,
            interfaceNames.toList(),
            classNameField.text.trim()
        )
        if (!dialog.showAndGet()) {
            return
        }
        val newSuperClass = dialog.selectedSuperClass?.trim()?.takeIf { it.isNotEmpty() }
        val newInterfaces = dialog.selectedInterfaces
        if (newSuperClass == superClassName && newInterfaces == interfaceNames.toList()) {
            return
        }
        superClassName = newSuperClass
        interfaceNames.clear()
        interfaceNames.addAll(newInterfaces)
        onOptionsChanged()
    }

    /** 类名输入框省略号的悬停提示，选过继承后展示当前配置。 */
    private fun inheritanceTooltip(): String {
        val parts = ArrayList<String>()
        superClassName?.let { parts.add("extends $it") }
        if (interfaceNames.isNotEmpty()) {
            parts.add("implements ${interfaceNames.joinToString(", ")}")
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

    private fun packageValidationError(): String? {
        val packageName = packageField.text.trim()
        if (packageName.isEmpty()) {
            return if (selectedModuleName == context.module.name) {
                "${PACKAGE_ERROR_PREFIX}must not be empty."
            } else {
                "${PACKAGE_ERROR_PREFIX}is required for module \"$selectedModuleName\"."
            }
        }
        if (!EntityJavaNames.isValidPackageName(packageName)) {
            return "${PACKAGE_ERROR_PREFIX}is invalid: $packageName (use dot-separated Java identifiers)."
        }
        return null
    }

    private fun classValidationError(): String? {
        val className = classNameField.text.trim()
        if (className.isEmpty()) {
            return "${CLASS_ERROR_PREFIX}must not be empty."
        }
        if (!EntityJavaNames.isValidIdentifier(className)) {
            return "${CLASS_ERROR_PREFIX}is not a valid Java identifier: $className"
        }
        if (!EntityJavaNames.isValidClassName(className)) {
            return "${CLASS_ERROR_PREFIX}\"$className\" conflicts with a reserved Java or annotation type."
        }
        val inherited = (listOfNotNull(superClassName) + interfaceNames)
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

    private fun currentNamingStrategy(): FieldNamingStrategy =
        namingCombo.selectedItem as? FieldNamingStrategy ?: FieldNamingStrategy.SAME_AS_DATA

    private fun requiresSerializationFramework(): Boolean {
        val strategy = currentNamingStrategy()
        return fieldNameMismatchCache.getOrPut(strategy) {
            EntityCodeGenerator.hasFieldNameMismatch(root, strategy)
        }
    }

    private fun serializationValidationError(): String? {
        if (serializationDropdown.selectedItems.isNotEmpty()) {
            return null
        }
        return if (requiresSerializationFramework()) {
            EntityCodeGenerator.SERIALIZATION_FRAMEWORK_REQUIRED
        } else {
            null
        }
    }

    private fun validateInputs(): String? =
        packageValidationError() ?: classValidationError() ?: serializationValidationError()

    /** 实时刷新包名、类名与序列化框架约束的内联错误提示。 */
    private fun updateValidationHints() {
        packageErrorLabel.showError(packageValidationError())
        classNameErrorLabel.showError(classValidationError())
        serializationErrorLabel.showError(
            if (serializationValidationError() != null) {
                "Select a serialization framework because field names differ from data keys."
            } else {
                null
            }
        )
    }

    private fun currentConfig(): EntityGenerationConfig {
        val lombokSelection = lombokDropdown.selectedItems
        val serializationSelection = serializationDropdown.selectedItems
        return EntityGenerationConfig(
            packageName = packageField.text.trim(),
            className = classNameField.text.trim(),
            nestedMode = nestedCombo.selectedItem as? NestedClassMode ?: NestedClassMode.INNER_CLASS,
            useLombok = lombokSelection.isNotEmpty(),
            lombokAnnotations = lombokSelection,
            serializationFrameworks = serializationSelection,
            fieldNamingStrategy = currentNamingStrategy(),
            sourceDescription = context.sourceDescription,
            superClassName = superClassName,
            interfaceNames = interfaceNames.toList(),
            moduleName = selectedModuleName
        )
    }

    // ===== 生成与预览刷新 =====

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
        val conflicts = EntityGenerationService.conflicts(context, outcome.files, selectedModuleName)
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
        syncingFileCombo = true
        try {
            fileCombo.removeAllItems()
            if (outcome == null || outcome.files.isEmpty()) {
                selectedPreviewFile = null
                currentPreviewFile = null
                fileCombo.isVisible = false
            } else {
                outcome.files.forEach { file -> fileCombo.addItem(file.fileName) }
                val rootFileName = outcome.files
                    .firstOrNull { it.className == outcome.rootClassName }
                    ?.fileName
                    ?: outcome.files.first().fileName
                val chosen = selectedPreviewFile
                    ?.takeIf { name -> outcome.files.any { it.fileName == name } }
                    ?: rootFileName
                selectedPreviewFile = chosen
                fileCombo.isVisible = outcome.files.size > 1
                fileCombo.isEnabled = outcome.files.size > 1
                fileCombo.selectedItem = chosen
            }
        } finally {
            syncingFileCombo = false
        }
        fileCombo.parent?.revalidate()
        fileCombo.parent?.repaint()
        showPreviewFile(outcome)
    }

    private fun onPreviewFileSelected() {
        syncCodeEditorContent()
        selectedPreviewFile = fileCombo.selectedItem as? String
        showPreviewFile(latestOutcome)
    }

    private fun showPreviewFile(outcome: EntityGenerationOutcome?) {
        val file = outcome?.files?.firstOrNull { it.fileName == selectedPreviewFile }
            ?: outcome?.files?.firstOrNull()
        if (file == null) {
            setCodePreviewText(null, "")
            return
        }
        selectedPreviewFile = file.fileName
        val content = editedContents[file.fileName] ?: file.content
        setCodePreviewText(file.fileName, content)
    }

    private fun setCodePreviewText(fileName: String?, text: String) {
        currentPreviewFile = fileName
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
                "Select Lombok annotations; clear all selections to disable Lombok"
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
                        add(fileCombo)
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

    internal fun toggleLombokForTest(annotation: LombokAnnotation) {
        lombokDropdown.toggleItem(annotation)
    }

    internal fun toggleSerializationForTest(framework: SerializationFramework) {
        serializationDropdown.toggleItem(framework)
    }

    internal fun selectPreviewFileForTest(fileName: String) {
        fileCombo.selectedItem = fileName
    }

    internal fun lombokSummaryForTest(): String = lombokDropdown.summaryText

    internal fun serializationSummaryForTest(): String = serializationDropdown.summaryText

    internal fun lombokSummaryChipsForTest(): List<String> = lombokDropdown.summaryChipTexts

    internal fun serializationSummaryChipsForTest(): List<String> =
        serializationDropdown.summaryChipTexts

    internal fun moduleFieldTextForTest(): String = moduleField.text

    internal fun moduleNameForTest(): String = selectedModuleName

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
        superClassName = superClass?.trim()?.takeIf { it.isNotEmpty() }
        interfaceNames.clear()
        interfaces.map { it.trim() }.filter { it.isNotEmpty() }.forEach { interfaceNames.add(it) }
        onOptionsChanged()
    }

    internal fun superClassNameForTest(): String? = superClassName

    internal fun interfaceNamesForTest(): List<String> = interfaceNames.toList()

    private companion object {
        const val REFRESH_DELAY_MILLIS = 180
        const val DATA_PREVIEW_LIMIT = 200_000
        const val SYNC_FORMAT_CHARS = 20_000
        const val PACKAGE_ERROR_PREFIX = "Package name "
        const val CLASS_ERROR_PREFIX = "Class name "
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
