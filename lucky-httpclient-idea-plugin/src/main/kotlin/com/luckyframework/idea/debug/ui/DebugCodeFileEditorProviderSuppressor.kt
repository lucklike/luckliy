package com.luckyframework.idea.debug.ui

import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.impl.FileEditorProviderSuppressor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/**
 * 阻止调试面板的动态 Java 源码（Args Java 代码 / Result Script）在 IntelliJ 主编辑区打开。
 *
 * 这两类源码已经有嵌入在 Lucky 调试面板里的真实文件编辑器；断点命中或单步时，
 * 平台调试器会按 `OpenFileDescriptor` 走 `FileEditorManager` 自动打开源码文件，
 * 在代码编辑区多开一个虚拟文件标签并抢走焦点。这里通过平台的
 * [FileEditorProviderSuppressor] 扩展点抑制这些虚拟文件的全部文件编辑器提供者：
 * `FileEditorManager.canOpenFile(file)` 返回 false，`FileEditorManager.openFile`
 * 得到空提供者列表后直接返回空 composite，不会创建主编辑区标签。
 *
 * 面板内嵌编辑器由 [DebugCodeEditorHost] 直接调用 `TextEditorProvider.createEditor`
 * 创建，不经过 [com.intellij.openapi.fileEditor.FileEditorManager]，不受影响；
 * 执行点高亮挂在虚拟文件的 Document 上，断点仍可正常安装和命中，Script / Args
 * 页面内的断住高亮保持不变。
 */
internal class DebugCodeFileEditorProviderSuppressor : FileEditorProviderSuppressor {

    override fun isSuppressed(project: Project, file: VirtualFile, provider: FileEditorProvider): Boolean =
        DebugCodeDaemonSupport.isCodeArgumentFile(file) && !DebugCodeManualOpens.isAllowed(file)
}

/**
 * 用户主动放行、允许在主编辑区打开的调试源码文件集合（按 URL 记录）。
 *
 * 调试器命中断点时仍会走 [DebugCodeFileEditorProviderSuppressor] 被抑制；只有用户
 * 点击工具栏「编辑区编辑」把某个文件登记进来后，这个文件才可在主编辑区打开。
 * 集合是应用级静态状态，跨项目按 URL 区分（URL 已含项目摘要），互不影响。
 */
internal object DebugCodeManualOpens {

    private val allowed = java.util.Collections.synchronizedSet(HashSet<String>())

    fun allow(file: VirtualFile) {
        allowed.add(file.url)
    }

    fun isAllowed(file: VirtualFile): Boolean = allowed.contains(file.url)
}
