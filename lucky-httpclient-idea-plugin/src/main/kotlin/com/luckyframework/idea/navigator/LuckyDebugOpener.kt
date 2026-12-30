package com.luckyframework.idea.navigator

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.psi.PsiMethod
import com.luckyframework.idea.debug.ui.DebugNavigatorPanel

/**
 * 编辑器 gutter 调试图标与 Lucky 工具窗口之间的入口。
 *
 * 工具窗口内容是懒创建的：从编辑器点击图标时面板可能还不存在。这里先把
 * 目标方法挂起，等 [LuckyNavigatorPanel] 创建后再打开对应方法的调试页；
 * 面板已存在时直接转交。所有方法都应在 EDT 上调用。
 */
@Service(Service.Level.PROJECT)
class LuckyDebugOpener(private val project: Project) {

    /** 当前存活的导航面板；工具窗口内容销毁后置空。 */
    private var panel: LuckyNavigatorPanel? = null

    /** 面板尚未创建时挂起的调试目标。 */
    private var pendingMethod: PsiMethod? = null

    /** 挂起目标的 Bean 名；非空表示按容器单例（Run With）打开的 Spring Bean 方法。 */
    private var pendingBeanName: String? = null

    fun attach(panel: LuckyNavigatorPanel) {
        this.panel = panel
        val method = pendingMethod ?: return
        val beanName = pendingBeanName
        pendingMethod = null
        pendingBeanName = null
        panel.openDebugMethod(method, beanName = beanName)
    }

    fun detach(panel: LuckyNavigatorPanel) {
        if (this.panel === panel) {
            this.panel = null
        }
    }

    /**
     * 打开方法对应的调试页。
     *
     * 面板已存在时直接打开并确保工具窗口可见；否则先激活 Lucky 工具窗口，
     * 让平台创建内容，面板构造完成后消费挂起的目标。
     *
     * [beanName] 非空表示这是普通 Spring Bean 方法：按容器单例（Run With）
     * 打开。模块归属仍由 [LuckyNavigatorPanel.openDebugMethod] 按类所在模块判定：
     * 项目内 Bean 直接进对应模块调试页，只有被多个模块引入的依赖 Bean 才弹选。
     */
    fun open(method: PsiMethod, beanName: String? = null) {
        if (project.isDisposed || !method.isValid) {
            return
        }
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)
        val existing = panel
        if (existing != null) {
            toolWindow?.activate(null, true)
            existing.openDebugMethod(method, beanName = beanName)
            return
        }
        pendingMethod = method
        pendingBeanName = beanName
        if (toolWindow == null) {
            pendingMethod = null
            pendingBeanName = null
            return
        }
        toolWindow.activate(null, true)
    }

    /**
     * 把指定调试面板所在标签切到前台并激活 Lucky 工具窗口。
     *
     * 断点命中或平台导航回到调试源码时调用，强制用户看到面板内嵌的 Script / Args 编辑器。
     */
    fun reveal(debugPanel: DebugNavigatorPanel) {
        if (project.isDisposed) {
            return
        }
        panel?.revealDebugPanel(debugPanel)
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)
        // 已经停留在 Lucky 工具窗口时无需重复 activate，避免每次暂停都触发一次焦点/布局闪动
        if (toolWindow != null && !toolWindow.isActive) {
            toolWindow.activate(null, true)
        }
    }

    companion object {
        /** plugin.xml 中 Lucky 工具窗口的 id。 */
        private const val TOOL_WINDOW_ID = "Lucky"

        fun getInstance(project: Project): LuckyDebugOpener = project.service()
    }
}
