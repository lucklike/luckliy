package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.ui.EditorTextField

/**
 * 调试面板统一的 [EditorTextField] 基类：创建编辑器时进入写意图读上下文。
 *
 * `EditorTextField` 在组件变为可见时由 Hierarchy 事件懒创建编辑器；2026.x 某些
 * 语言的高亮器会访问 PSI/VFS（如 Vue 插件处理 HTML 高亮时调用 `PsiManager.findFile`），
 * EDT 上没有读锁会触发 ThreadingAssertions 的
 * "Read access is allowed from inside read-action only"。这里用
 * [WriteIntentReadAction] 包住 `createEditor`，与平台创建文件编辑器时的要求一致，
 * 避免控制台刷出被本插件触发的线程访问断言。
 */
internal open class DebugEditorTextField : EditorTextField {
    constructor(project: Project, fileType: FileType) : super(project, fileType)

    constructor(text: String, project: Project, fileType: FileType) : super(text, project, fileType)

    constructor(document: Document?, project: Project, fileType: FileType) :
        super(document, project, fileType)

    override fun createEditor(): EditorEx {
        if (!ApplicationManager.getApplication().isDispatchThread) {
            return createEditorUnsafe()
        }
        return WriteIntentReadAction.compute(Computable { createEditorUnsafe() })
    }

    /** 避免在 lambda 内直接引用 `super`。 */
    private fun createEditorUnsafe(): EditorEx = super.createEditor()
}
