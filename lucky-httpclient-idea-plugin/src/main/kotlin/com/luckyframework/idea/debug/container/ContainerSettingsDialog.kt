package com.luckyframework.idea.debug.container

import com.intellij.execution.configuration.EnvironmentVariablesTextFieldWithBrowseButton
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.ui.RawCommandLineEditor
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * 容器设置对话框：端口、上下文路径、JVM 参数、环境变量。
 *
 * 从容器右键菜单的「Container Settings...」入口打开。留空表示不覆盖，
 * 项目自身配置文件（application.yml / .env 等）生效。JVM 参数与环境变量的
 * 输入控件直接复用 IDEA Run/Debug Configuration 的原生组件：VM options 用
 * [RawCommandLineEditor]（带宏列表与展开按钮），Environment variables 用
 * [EnvironmentVariablesTextFieldWithBrowseButton]（单行输入 + 表格编辑弹窗）。
 */
internal class ContainerSettingsDialog(
    project: Project,
    moduleName: String,
    initialEnabled: Boolean,
    initialPort: Int,
    initialContextPath: String,
    initialJvmArgs: String,
    initialEnvVars: Map<String, String>
) : DialogWrapper(project, true) {

    private val enabledCheckBox = JCheckBox("Enable embedded web server", initialEnabled).apply {
        toolTipText = "When unchecked the container starts with --spring.main.web-application-type=none."
    }

    private val portField = JBTextField().apply {
        columns = 12
        emptyText.text = "0 or -1 = random free port"
        toolTipText = "Enter a specific port, or 0 / -1 to pick a random free port on start."
        if (initialPort != 0) text = initialPort.toString()
    }

    private val contextPathField = JBTextField().apply {
        columns = 24
        emptyText.text = "/app (leave empty for project default)"
        text = initialContextPath
    }

    /** VM options 输入：复用平台 RawCommandLineEditor，带宏列表与展开按钮。 */
    private val jvmArgsField = RawCommandLineEditor().apply {
        text = initialJvmArgs
    }

    /** 环境变量：复用平台组件，单行框 + 展开按钮打开表格编辑弹窗。 */
    private val envVarsField = EnvironmentVariablesTextFieldWithBrowseButton().apply {
        isPassParentEnvs = true
        setEnvs(initialEnvVars)
    }

    /** 用户确认后的 Web 开关状态。 */
    val enabled: Boolean
        get() = enabledCheckBox.isSelected

    /** 用户确认后的端口值；0（含留空）或 -1 表示启动时随机挑选空闲端口。 */
    val port: Int
        get() = portField.text.trim().toIntOrNull() ?: 0

    /** 用户确认后的上下文路径；空字符串表示不覆盖。 */
    val contextPath: String
        get() = contextPathField.text.trim()

    /** 用户确认的 JVM 参数（原始单行文本）。 */
    val jvmArgs: String
        get() = jvmArgsField.text.trim()

    /** 用户确认的环境变量，序列化为分号分隔的 KEY=VALUE 文本。 */
    val envVars: String
        get() = envVarsField.envs
            .entries.joinToString("; ") { "${it.key}=${it.value}" }

    init {
        title = "Container Settings - $moduleName"
        setOKButtonText("Apply")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val root = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(12, 4)
            preferredSize = Dimension(JBUI.scale(460), JBUI.scale(230))
        }

        root.add(enabledCheckBox.apply { alignmentX = Component.LEFT_ALIGNMENT })
        root.add(Box.createVerticalStrut(JBUI.scale(12)))

        root.add(fieldRow("Server Port:", portField))
        root.add(Box.createVerticalStrut(JBUI.scale(8)))

        root.add(fieldRow("Context Path:", contextPathField))
        root.add(Box.createVerticalStrut(JBUI.scale(8)))

        root.add(fieldRow("VM options:", jvmArgsField))
        root.add(Box.createVerticalStrut(JBUI.scale(8)))

        root.add(fieldRow("Environment variables:", envVarsField))
        root.add(Box.createVerticalStrut(JBUI.scale(10)))

        root.add(
            JBLabel("Leave fields empty to use the project's own configuration.").apply {
                alignmentX = Component.LEFT_ALIGNMENT
                font = font.deriveFont(font.size2D - 1f)
                border = JBUI.Borders.emptyLeft(4)
            }
        )
        return root
    }

    override fun doValidate(): ValidationInfo? {
        val text = portField.text.trim()
        if (text.isNotEmpty()) {
            val value = text.toIntOrNull()
                ?: return ValidationInfo("Port must be a number.", portField)
            // 0 / -1 为随机端口哨兵；其余必须是合法端口号
            if (value != 0 && value != -1 && value !in 1..65535) {
                return ValidationInfo(
                    "Port must be 0 or -1 (random), or between 1 and 65535.",
                    portField
                )
            }
        }
        val path = contextPathField.text.trim()
        if (path.isNotEmpty() && !path.startsWith("/")) {
            return ValidationInfo("Context path must start with '/'.", contextPathField)
        }
        return null
    }

    private fun fieldRow(label: String, field: JComponent): JComponent {
        return JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            add(
                JBLabel(label).apply { preferredSize = Dimension(JBUI.scale(150), preferredSize.height) },
                BorderLayout.WEST
            )
            add(field, BorderLayout.CENTER)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }
    }
}
