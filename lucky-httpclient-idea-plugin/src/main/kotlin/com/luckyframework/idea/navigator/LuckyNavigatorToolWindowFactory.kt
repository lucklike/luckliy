package com.luckyframework.idea.navigator

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import com.luckyframework.idea.spel.LuckyIcons
import com.luckyframework.idea.spel.activation.LuckyHttpClientPresence

/**
 * Lucky 侧边导航栏的 Tool Window。
 *
 * 只在至少一个模块能解析到 lucky-httpclient 注解时出现，与其他能力
 * 的依赖感知激活保持一致；面板本身是 DumbAware 的，索引期间展示提示，
 * 索引结束后自动刷新。
 */
class LuckyNavigatorToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun init(toolWindow: ToolWindow) {
        // id 保持 "Lucky" 以兼容已有的窗口布局持久化，展示标题使用完整插件名
        toolWindow.title = TOOL_WINDOW_TITLE
        toolWindow.stripeTitle = TOOL_WINDOW_TITLE
    }

    override fun shouldBeAvailable(project: Project): Boolean {
        // 平台只在项目打开时评估一次可用性：索引构建期间无法探测依赖，
        // 此时先显示，面板会先展示「索引构建中」并在就绪后自动刷新。
        if (DumbService.isDumb(project)) {
            return true
        }
        return runCatching {
            val presence = LuckyHttpClientPresence.getInstance(project)
            ModuleManager.getInstance(project).modules.any { presence.isEnabledFor(it) }
        }.getOrDefault(true)
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = LuckyNavigatorPanel(project, toolWindow)
        val content = ContentFactory.getInstance().createContent(panel.component, null, false)
        // 面板订阅了 PSI 事件与定时器，content 关闭时一并释放
        Disposer.register(content, panel)
        // 关 IDE 时 content 的释放晚于项目服务：调试参数编辑器（虚拟 Java 文件）
        // 释放时项目已经是 disposed 状态，LineStatusTrackerManager 的
        // editorReleased 判断会短路，tracker 占用记录来不及注销，退出日志里
        // 会出现 "Tracker is being held on dispose"。projectClosing 阶段项目
        // 尚未 disposed，提前释放面板可让编辑器 tracker 正常配对注销。
        // 事件发布在 application 总线上（按项目逐个广播），需过滤当前项目；
        // 连接挂在 panel 上，面板释放时自动断开。
        ApplicationManager.getApplication().messageBus.connect(panel).subscribe(
            ProjectManager.TOPIC,
            object : ProjectManagerListener {
                override fun projectClosing(closingProject: Project) {
                    if (closingProject === project) {
                        Disposer.dispose(panel)
                    }
                }
            }
        )
        toolWindow.setIcon(LuckyIcons.ToolWindow)
        toolWindow.contentManager.addContent(content)
    }

    private companion object {
        /** 导航栏标题与插件名保持一致，右侧 stripe 按钮也使用该名称。 */
        private const val TOOL_WINDOW_TITLE = "Lucky HttpClient"
    }
}
