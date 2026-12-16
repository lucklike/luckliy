package com.luckyframework.idea.debug.ui

import com.intellij.openapi.project.Project
import com.intellij.xdebugger.XSourcePosition
import com.luckyframework.idea.debug.breakpoint.DebugCodeSourceRegistry

/**
 * 断点/单步命中调试源码（Result Script / Args Java）时的面板定位。
 *
 * 平台调试器默认只负责源码打开与文档级执行点高亮；主编辑区已通过
 * [DebugCodeFileEditorProviderSuppressor] 禁止打开调试源码虚拟文件。这里在会话
 * 暂停时把 Lucky 调试面板切到对应的 Script / Args Java 编辑器，并把光标滚动
 * 到停住的行，确保断点到达时用户直接看到断点处。
 */
internal object DebugCodeBreakpointFocus {

    /**
     * 定位到暂停位置对应的内嵌编辑器；不是已登记调试源码的位置时返回 false。
     *
     * 必须在 EDT 上调用（[com.luckyframework.idea.debug.container.DebugContainerService]
     * 会把会话暂停事件排队到 EDT）。
     */
    fun focus(project: Project, position: XSourcePosition?): Boolean {
        if (project.isDisposed || position == null) {
            return false
        }
        val file = position.file
        if (!DebugCodeDaemonSupport.isCodeArgumentFile(file)) {
            return false
        }
        val owner = DebugCodeSourceRegistry.getInstance(project).findOwner(file) as? DebugNavigatorPanel
            ?: return false
        owner.revealDebugCodeSource(file, requestFocus = true, line = position.line)
        return true
    }
}
