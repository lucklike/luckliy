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
                val tabStrip = panel.resultTabsTabStripForTest()

                // 头部方法展示区独占顶部一行，与竖排标签条共用左缩进
                assertEquals("方法展示胶囊", inset, xIn(addressPanel, root))
                // 竖排标签条位于方法展示区下方，自身不移动，左缩进由边框内边距提供
                assertEquals("Result 标签页", inset, xIn(tabStrip, root) + tabStrip.insets.left)
                // 入口条保持普通图标宽度：顶部模式图标不被选项文案撑宽整列
                assertEquals(
                    "竖排图标栏宽度",
                    JBUI.scale(32),
                    tabStrip.width - tabStrip.insets.left - tabStrip.insets.right
                )
                // Args 标题行横跨整行，第一个参数标签贴在左侧缩进处
                assertEquals("Args 标题在最左侧", inset, xIn(argsTab, root))
                // 竖排标签条整体位于 Args 标签行下方，不再与标签行并排
                assertTrue(
                    "竖排标签条应在 Args 标签行下方",
                    yIn(tabStrip, root) >= yIn(argsTab, root) + argsTab.height
                )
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

    private fun xIn(component: Component, root: Component): Int =
        SwingUtilities.convertPoint(component, 0, 0, root).x

    private fun yIn(component: Component, root: Component): Int =
        SwingUtilities.convertPoint(component, 0, 0, root).y
}
