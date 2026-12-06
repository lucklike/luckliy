package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import com.luckyframework.idea.debug.invoke.DebugTarget
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import javax.swing.JTabbedPane
import javax.swing.SwingUtilities

/**
 * 调试页左侧对齐：方法展示胶囊、Args 标题与 Result/Logs 标签页共用导航栏
 * 按 Method 标签页实测出的左缩进。
 */
class DebugPanelLeftAlignTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        // Args 是项目级持久化，测试方法之间清空，避免相互恢复输入
        DebugArgumentsStore.getInstance(project).getState().entries.clear()
    }

    fun `test content blocks share the aligned left inset`() {
        val panel = panel()
        try {
            val inset = JBUI.scale(9)
            ApplicationManager.getApplication().invokeAndWait {
                panel.alignContentLeftTo(inset)
                val root = panel.component
                root.size = Dimension(JBUI.scale(800), JBUI.scale(600))
                layoutDeep(root)

                val urlLabel = findByName(root, "RequestUrlLabel") ?: error("方法路径标签未创建")
                val addressPanel = urlLabel.parent
                val argsTab = findByName(root, "ArgsTab") ?: error("Args 标题未创建")
                val tabs = findFirst(root, JTabbedPane::class.java) ?: error("Result 标签页未创建")

                assertEquals("方法展示胶囊", inset, xIn(addressPanel, root))
                assertEquals("Args 标题", inset, xIn(argsTab, root))
                // 标签页自身不移动，左缩进由边框内边距提供：标签区从边框右侧开始，
                // 平台标签栏（BasicTabbedPaneUI）的首个标签左边缘即对齐点。
                // 测试环境的原生 LAF 会把标签居中（绝对坐标不可比），这里校验对齐机制。
                assertEquals("Result 标签页", inset, xIn(tabs, root) + tabs.insets.left)
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test repeated alignment keeps the same inset`() {
        val panel = panel()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.alignContentLeftTo(JBUI.scale(9))
                panel.alignContentLeftTo(JBUI.scale(9))
                val root = panel.component
                root.size = Dimension(JBUI.scale(800), JBUI.scale(600))
                layoutDeep(root)
                val urlLabel = findByName(root, "RequestUrlLabel") ?: error("方法路径标签未创建")
                assertEquals(JBUI.scale(9), xIn(urlLabel.parent, root))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    private fun panel(): DebugNavigatorPanel {
        val module = ModuleManager.getInstance(project).modules.first()
        val target = DebugTarget(
            moduleName = module.name,
            className = "demo.Api",
            methodName = "get",
            parameters = emptyList(),
            signature = "get()",
            httpMethod = "GET",
            baseUrl = "http://localhost:8080",
            requestPath = "/api/get",
            returnType = null
        )
        return DebugNavigatorPanel(project, target)
    }

    private fun layoutDeep(component: Component) {
        component.doLayout()
        if (component is Container) component.components.forEach { layoutDeep(it) }
    }

    private fun findByName(root: Component, name: String): Component? {
        if (root.javaClass.simpleName == name) return root
        if (root is Container) {
            for (child in root.components) findByName(child, name)?.let { return it }
        }
        return null
    }

    private fun <T : Component> findFirst(root: Component, type: Class<T>): T? {
        if (type.isInstance(root)) return type.cast(root)
        if (root is Container) {
            for (child in root.components) findFirst(child, type)?.let { return it }
        }
        return null
    }

    private fun xIn(component: Component, root: Component): Int =
        SwingUtilities.convertPoint(component, 0, 0, root).x
}
