package com.luckyframework.idea.spel.settings

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.JBIntSpinner
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.util.IconUtil
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.luckyframework.idea.debug.protocol.DebugProtocol
import com.luckyframework.idea.spel.LuckyIcons
import com.luckyframework.idea.spel.component.ComponentIconResolver
import com.luckyframework.idea.spel.component.EditorTabIconRefresher
import com.luckyframework.idea.std.StdHttpClientIndex
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.event.DocumentEvent

/**
 * 设置页：SpEL 编辑支持总开关，以及 `@LuckyComponent` 组件类图标配置。
 *
 * 图标既可指定本地 SVG/PNG/JPG/GIF 文件，也可关闭替换沿用平台默认类图标；
 * 应用后重启代码分析并刷新项目视图，使开关与图标立即生效。
 */
class LuckyHttpClientConfigurable : SearchableConfigurable {

    private val log = Logger.getInstance(LuckyHttpClientConfigurable::class.java)

    private val enabledBox = JBCheckBox("Enable SpEL editor support for lucky-httpclient")

    private val enabledHint = hint(
        "When disabled, highlighting, completion, navigation and inspections stop working immediately. " +
            "No source files are modified."
    )

    private val environmentPreviewBox = JBCheckBox("Fold ${'$'}{key} to the resolved configuration value")

    private val environmentPreviewHint = hint(
        "Only applies to modules that depend on lucky-httpclient-spring-boot-starter. " +
            "Click the folded region to expand the original expression."
    )

    private val iconEnabledBox = JBCheckBox("Replace icons of @LuckyComponent classes")

    private val iconPathField = JBTextField()

    private val browseButton = JButton("Choose Icon File…")

    private val resetIconButton = JButton("Restore Default")

    private val previewLabel = JLabel()

    private val iconHint = hint(
        "Leave empty to use the plugin's built-in icon (or click \"Restore Default\"); " +
            "supports SVG, PNG and JPG files."
    )

    private val stdScopeBox = JComboBox(arrayOf(SCOPE_LABEL_ALL, SCOPE_LABEL_APPLICATION))

    private val stdMissingBox = JBCheckBox("Show hints for missing linked APIs or configurations")

    private val stdHint = hint(
        "Bidirectional navigation between API line markers and configuration files; " +
            "missing-link hints only affect line markers and never modify source files."
    )

    private val bundleBudgetSpinner = JBIntSpinner(
        DebugProtocol.DEFAULT_BUNDLE_MAX_BYTES_MB,
        DebugProtocol.MIN_BUNDLE_MAX_BYTES_MB,
        DebugProtocol.MAX_BUNDLE_MAX_BYTES_MB
    )

    private val bundleBudgetHint = hint(
        "Total single-transfer budget for collection results (binary resource lists); " +
            "entries beyond the budget are shown as not loaded, while single-value results are unaffected. " +
            "Restart the debug container to apply changes."
    )

    private val iconButtons = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.X_AXIS)
        add(browseButton)
        add(Box.createHorizontalStrut(JBUI.scale(4)))
        add(resetIconButton)
    }

    /** 输入框与按钮整行限定宽度，避免在宽设置页里被拉得过长。 */
    private val iconPathRow = JPanel(BorderLayout()).apply {
        add(iconPathField, BorderLayout.CENTER)
        add(iconButtons, BorderLayout.EAST)
        preferredSize = JBUI.size(ICON_PATH_ROW_WIDTH, preferredSize.height)
    }

    init {
        iconEnabledBox.addActionListener { updateIconControls() }
        browseButton.addActionListener { chooseIconFile() }
        resetIconButton.toolTipText = "Clear the custom icon and use the built-in icon"
        resetIconButton.addActionListener { restoreDefaultIcon() }
        iconPathField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                updatePreview()
            }
        })
    }

    override fun getId(): String = ID

    override fun getDisplayName(): String = "Lucky HttpClient"

    override fun createComponent(): JComponent {
        reset()
        return FormBuilder.createFormBuilder()
            .addComponent(enabledBox)
            .addComponent(enabledHint)
            .addVerticalGap(8)
            .addComponent(environmentPreviewBox)
            .addComponent(environmentPreviewHint)
            .addVerticalGap(16)
            .addComponent(iconEnabledBox)
            .addComponent(labeledRow("Icon file:", leftAligned(iconPathRow)))
            .addComponent(labeledRow("Preview:", previewLabel))
            .addComponent(iconHint)
            .addVerticalGap(16)
            .addSeparator()
            .addComponent(JLabel("StdHttpClient Configuration Links"))
            .addComponent(stdScopeBox)
            .addComponent(stdMissingBox)
            .addComponent(stdHint)
            .addVerticalGap(16)
            .addSeparator()
            .addComponent(JLabel("Debug Container"))
            .addLabeledComponent("Collection result transfer budget (MB):", bundleBudgetSpinner)
            .addComponent(bundleBudgetHint)
            .panel
            .apply { border = JBUI.Borders.empty(12) }
    }

    override fun isModified(): Boolean {
        val settings = LuckyHttpClientSettings.getInstance()
        return enabledBox.isSelected != settings.isEnabled ||
            environmentPreviewBox.isSelected != settings.isEnvironmentPreviewEnabled ||
            iconEnabledBox.isSelected != settings.isComponentIconEnabled ||
            iconPathField.text.trim() != settings.componentIconPath ||
            selectedScope() != settings.stdConfigFileScope ||
            stdMissingBox.isSelected != settings.stdConfigMissingHint ||
            bundleBudgetSpinner.number != settings.debugBundleMaxBytesMb
    }

    override fun apply() {
        val settings = LuckyHttpClientSettings.getInstance()
        settings.isEnabled = enabledBox.isSelected
        settings.isEnvironmentPreviewEnabled = environmentPreviewBox.isSelected
        settings.isComponentIconEnabled = iconEnabledBox.isSelected
        settings.componentIconPath = iconPathField.text.trim()
        settings.stdConfigFileScope = selectedScope()
        settings.stdConfigMissingHint = stdMissingBox.isSelected
        settings.debugBundleMaxBytesMb = bundleBudgetSpinner.number
        ComponentIconResolver.invalidate()
        ProjectManager.getInstance().openProjects
            .filterNot { it.isDisposed }
            .forEach { StdHttpClientIndex.getInstance(it).invalidate() }
        restartDaemons()
        refreshFolding()
        refreshProjectViews()
        log.info("[LuckyFold] apply global=${settings.isEnabled} preview=${settings.isEnvironmentPreviewEnabled}")
    }

    override fun reset() {
        val settings = LuckyHttpClientSettings.getInstance()
        enabledBox.isSelected = settings.isEnabled
        environmentPreviewBox.isSelected = settings.isEnvironmentPreviewEnabled
        iconEnabledBox.isSelected = settings.isComponentIconEnabled
        iconPathField.text = settings.componentIconPath
        stdScopeBox.selectedIndex =
            if (settings.stdConfigFileScope == LuckyHttpClientSettings.SCOPE_APPLICATION_ONLY) 1 else 0
        stdMissingBox.isSelected = settings.stdConfigMissingHint
        bundleBudgetSpinner.number = settings.debugBundleMaxBytesMb
        updateIconControls()
    }

    private fun selectedScope(): String =
        if (stdScopeBox.selectedIndex == 1) {
            LuckyHttpClientSettings.SCOPE_APPLICATION_ONLY
        } else {
            LuckyHttpClientSettings.SCOPE_ALL_YAML
        }

    private fun updateIconControls() {
        val selected = iconEnabledBox.isSelected
        iconPathField.isEnabled = selected
        browseButton.isEnabled = selected
        updatePreview()
    }

    private fun updatePreview() {
        if (!iconEnabledBox.isSelected) {
            previewLabel.icon = null
            previewLabel.text = "Disabled: using the platform default class icon"
            return
        }
        val path = iconPathField.text.trim()
        if (path.isEmpty()) {
            showPreview(LuckyIcons.Component, "Built-in icon")
            return
        }
        val custom = ComponentIconResolver.preview(path)
        showPreview(
            custom ?: LuckyIcons.Component,
            if (custom == null) "Cannot read this icon file; falling back to the built-in icon" else File(path).name
        )
    }

    /** 预览渲染失败时只显示文字，不能因为图标问题让整个设置页无法创建。 */
    private fun showPreview(icon: Icon, text: String) {
        previewLabel.icon = try {
            previewIcon(icon)
        } catch (e: Exception) {
            null
        }
        previewLabel.text = text
    }

    /**
     * 预览统一渲染到固定 32 逻辑尺寸。
     *
     * 使用平台缩放包装图标，避免把图标转成位图后调用 `Image#getScaledInstance`：
     * HiDPI 下位图的逻辑尺寸与像素栅格不一致，构造 `ImageIcon` 时会触发栅格越界，
     * 导致整个设置页创建失败。
     */
    private fun previewIcon(icon: Icon?): Icon? {
        icon ?: return null
        val width = icon.iconWidth
        if (width <= 0 || width == PREVIEW_SIZE) {
            return icon
        }
        return IconUtil.scale(icon, null, PREVIEW_SIZE.toFloat() / width)
    }

    private fun chooseIconFile() {
        val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
            .withTitle("Choose Component Class Icon")
            .withFileFilter { it.extension?.lowercase() in ICON_EXTENSIONS }
        val file = FileChooser.chooseFile(descriptor, null, null) ?: return
        iconPathField.text = file.path
    }

    /** 回到默认配置：开启图标替换并使用内置图标。 */
    private fun restoreDefaultIcon() {
        iconEnabledBox.isSelected = true
        iconPathField.text = ""
        updateIconControls()
    }

    private fun restartDaemons() {
        ProjectManager.getInstance().openProjects
            .filterNot { it.isDisposed }
            .forEach { DaemonCodeAnalyzer.getInstance(it).restart() }
    }

    /**
     * 让打开的编辑器重新运行折叠构建器。
     *
     * 折叠区域不随 daemon 重启重建，设置变化后必须显式刷新：关闭预览时
     * 本插件的 `${key}` 折叠立即移除并展开，开启后立即按配置值折叠。
     */
    private fun refreshFolding() {
        var editors = 0
        ProjectManager.getInstance().openProjects
            .filterNot { it.isDisposed }
            .forEach { project ->
                val foldingManager = CodeFoldingManager.getInstance(project)
                FileEditorManager.getInstance(project).allEditors
                    .filterIsInstance<TextEditor>()
                    .forEach {
                        editors++
                        foldingManager.updateFoldRegions(it.editor)
                    }
            }
        log.info("[LuckyFold] refreshFolding editors=$editors")
    }

    /** 让项目树与编辑器标签页重新查询元素图标，使新图标立即显示。 */
    private fun refreshProjectViews() {
        ProjectManager.getInstance().openProjects
            .filterNot { it.isDisposed }
            .forEach { project ->
                val projectView = ProjectView.getInstance(project)
                projectView.currentProjectViewPane?.updateFromRoot(true)
                projectView.refresh()
                refreshEditorTabIcons(project)
            }
        WindowManager.getInstance().allProjectFrames.forEach { it.component.repaint() }
    }

    /**
     * 编辑器标签页图标由 [com.intellij.ide.FileIconProvider] 提供，
     * 重新计算已打开文件的图标让新图标立即生效。
     */
    private fun refreshEditorTabIcons(project: Project) {
        EditorTabIconRefresher.refresh(project, FileEditorManager.getInstance(project))
    }

    private fun hint(text: String): JLabel = JLabel(text).apply {
        foreground = JBColor.GRAY
    }

    /** 左对齐包裹层：让子组件保持自身首选宽度，不被父容器横向拉伸。 */
    private fun leftAligned(component: JComponent): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { add(component) }

    /** 自定义标签行：值紧随标签展示，不受 FormBuilder 全局标签列宽对齐影响。 */
    private fun labeledRow(text: String, component: JComponent): JPanel = JPanel(BorderLayout()).apply {
        add(
            JLabel(text).apply {
                border = JBUI.Borders.emptyRight(JBUI.scale(8))
            },
            BorderLayout.WEST
        )
        add(component, BorderLayout.CENTER)
    }

    companion object {
        const val ID = "lucky.httpclient.spel.settings"

        private const val PREVIEW_SIZE = 32

        private const val ICON_PATH_ROW_WIDTH = 480

        private const val SCOPE_LABEL_ALL = "All YAML files"

        private const val SCOPE_LABEL_APPLICATION = "application/bootstrap only"

        private val ICON_EXTENSIONS = setOf("svg", "png", "jpg", "jpeg", "gif")
    }
}
