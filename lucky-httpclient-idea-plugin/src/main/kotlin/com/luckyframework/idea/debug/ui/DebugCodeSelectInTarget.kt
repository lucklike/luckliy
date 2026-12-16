package com.luckyframework.idea.debug.ui

import com.intellij.ide.SelectInContext
import com.intellij.ide.SelectInTarget
import com.luckyframework.idea.debug.breakpoint.DebugCodeSourceRegistry

/**
 * 调试源码虚拟文件的 Select In 兜底目标。
 *
 * 调试源码不允许在主编辑区打开（见 [DebugCodeFileEditorProviderSuppressor]）；
 * 平台调试器对栈帧双击、Jump to Source 等动作走 `OpenFileDescriptor.navigate`，
 * 在没有可用文件编辑器时会回退到项目视图并弹出无法打开文件的错误提示。这里提供
 * 一个只接受调试源码的 Select In 目标，让这类导航直接定位到 Lucky 调试面板中的
 * Script / Args Java 内嵌编辑器，只聚焦面板，不打开主编辑区标签。
 */
internal class DebugCodeSelectInTarget : SelectInTarget {

    override fun toString(): String = "Lucky Debug Panel"

    override fun canSelect(context: SelectInContext): Boolean {
        val file = context.virtualFile ?: return false
        if (!DebugCodeDaemonSupport.isCodeArgumentFile(file)) {
            return false
        }
        return DebugCodeSourceRegistry.getInstance(context.project).findOwner(file) != null
    }

    override fun selectIn(context: SelectInContext, requestFocus: Boolean) {
        val file = context.virtualFile ?: return
        val owner = DebugCodeSourceRegistry.getInstance(context.project)
            .findOwner(file) as? DebugNavigatorPanel ?: return
        owner.revealDebugCodeSource(file, requestFocus)
    }

    override fun getToolWindowId(): String = TOOL_WINDOW_ID

    companion object {
        private const val TOOL_WINDOW_ID = "Lucky"
    }
}
