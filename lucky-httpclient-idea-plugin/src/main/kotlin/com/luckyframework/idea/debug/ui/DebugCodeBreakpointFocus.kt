package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.xdebugger.XSourcePosition
import com.luckyframework.idea.debug.breakpoint.DebugCodeSourceRegistry

/**
 * 断点/单步命中调试源码（Result Script / Args Java）时的面板定位。
 *
 * 平台调试器默认只负责源码打开与文档级执行点高亮；主编辑区已通过
 * [DebugCodeFileEditorProviderSuppressor] 禁止打开调试源码虚拟文件。这里在会话
 * 暂停时把 Lucky 调试面板切到对应的 Script / Args Java 编辑器，并把光标滚动
 * 到停住的行，确保断点到达时用户直接看到断点处。
 *
 * 除会话暂停外，平台主动导航（Show Execution Point、栈帧双击、Jump to Source）
 * 也通过 [focusDescriptor] 接到同一个内嵌编辑器上。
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
        return reveal(project, position.file, position.line)
    }

    /**
     * 平台按 [OpenFileDescriptor] 导航调试源码时定位到 Lucky 面板的内嵌编辑器。
     *
     * 栈帧双击、Show Execution Point（Alt+F10）这类执行点导航最终走
     * `XDebuggerUtil.openTextEditor`（平台 `ExecutionPositionNavigator`）；主编辑区
     * 已抑制这些虚拟文件，不在这里接管就会静默失效。必须在 EDT 上调用。
     */
    fun focusDescriptor(descriptor: OpenFileDescriptor): Boolean {
        val project = descriptor.project
        if (project.isDisposed) {
            return false
        }
        return reveal(project, descriptor.file, descriptor.debugCodeLine())
    }

    /** 切到该调试源码文件对应的内嵌编辑器并把光标移到 [line]；非调试源码或未登记时返回 false。 */
    private fun reveal(project: Project, file: VirtualFile, line: Int?): Boolean {
        if (!DebugCodeDaemonSupport.isCodeArgumentFile(file)) {
            return false
        }
        val owner = DebugCodeSourceRegistry.getInstance(project).findOwner(file) as? DebugNavigatorPanel
            ?: return false
        owner.revealDebugCodeSource(file, requestFocus = true, line = line)
        return true
    }
}

/**
 * 取描述符的 0 基行号；按 offset 构造的描述符 `line` 为 -1，此时用文档换算。
 *
 * 调用发生在平台导航的写意图读锁内，这里只是取文档，不额外申请读锁以外的权限。
 */
private fun OpenFileDescriptor.debugCodeLine(): Int? {
    if (line >= 0) {
        return line
    }
    val caret = offset
    if (caret < 0) {
        return null
    }
    val document = ReadAction.compute<Document?, RuntimeException> {
        FileDocumentManager.getInstance().getDocument(file)
    } ?: return null
    return document.getLineNumber(caret.coerceIn(0, document.textLength))
}
