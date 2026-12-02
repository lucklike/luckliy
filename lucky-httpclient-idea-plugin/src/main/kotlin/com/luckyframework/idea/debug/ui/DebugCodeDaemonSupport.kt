package com.luckyframework.idea.debug.ui

import com.intellij.codeHighlighting.BackgroundEditorHighlighter
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.impl.TextEditorBackgroundHighlighter
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.Navigatable
import com.intellij.psi.ResolveScopeProvider
import com.intellij.psi.search.GlobalSearchScope
import com.luckyframework.idea.debug.invoke.DebugCodeArguments
import java.beans.PropertyChangeListener
import javax.swing.JComponent

/**
 * 给 Label 模式 Java 代码参数的内嵌编辑器接上 daemon 的检查通道。
 *
 * daemon 只处理 `TextEditorProvider.getTextEditor(editor)` 返回的 FileEditor，
 * 且 runUpdate 遇到 `getBackgroundHighlighter()` 为 null 会直接跳过编辑器：
 * 语法错误、inspection 与补全的 daemon 数据都不会产生。默认包装由
 * `textEditorProvider` 扩展点决定（当前各版本是 PsiAwareTextEditorProvider，
 * 自带 highlighter），单测平台上它同样存在；这里不依赖该扩展点的具体实现，
 * 统一注册带 [TextEditorBackgroundHighlighter] 的 TextEditor，并把 daemon
 * 分析的目标绑定到物理参数文件。只适用于物理 PSI 文件（[DebugCodeFile]），
 * 虚拟 JSON 参数文件不在此列。
 */
internal class DaemonBackedTextEditor(
    private val project: Project,
    private val editor: Editor,
    private val virtualFile: VirtualFile
) : UserDataHolderBase(), TextEditor {

    /** 与真实文件编辑器相同：一个编辑器对应一个 background highlighter。 */
    private val highlighter by lazy { TextEditorBackgroundHighlighter(project, editor) }

    override fun getEditor(): Editor = editor

    override fun getBackgroundHighlighter(): BackgroundEditorHighlighter = highlighter

    override fun getFile(): VirtualFile = virtualFile

    override fun getComponent(): JComponent = editor.component

    override fun getPreferredFocusedComponent(): JComponent = editor.contentComponent

    override fun getName(): String = virtualFile.name

    override fun setState(state: FileEditorState) = Unit

    override fun isModified(): Boolean =
        FileDocumentManager.getInstance().isDocumentUnsaved(editor.document)

    override fun isValid(): Boolean = !editor.isDisposed && virtualFile.isValid

    override fun addPropertyChangeListener(listener: PropertyChangeListener) = Unit

    override fun removePropertyChangeListener(listener: PropertyChangeListener) = Unit

    override fun canNavigateTo(navigatable: Navigatable): Boolean = false

    override fun navigateTo(navigatable: Navigatable) = Unit

    override fun dispose() = Unit
}

internal object DebugCodeDaemonSupport {

    /**
     * 把内嵌编辑器注册成 daemon 可识别的 TextEditor；重复调用无副作用。
     *
     * [TextEditorProvider.putTextEditor] 写入 editor 的 user data，
     * daemon 的 `getSelectedEditors` 会优先取到它，不再退回默认包装。
     */
    fun install(project: Project, editor: Editor, virtualFile: VirtualFile) {
        if (editor.isDisposed || !virtualFile.isValid) {
            return
        }
        if (TextEditorProvider.getInstance().getTextEditor(editor) is DaemonBackedTextEditor) {
            return
        }
        TextEditorProvider.putTextEditor(editor, DaemonBackedTextEditor(project, editor, virtualFile))
        // 安装发生在编辑器首次创建时：立刻安排一轮 daemon 检查，
        // 否则要等下一次文档修改或焦点切换才会为这个编辑器创建检查会话。
        DaemonCodeAnalyzer.getInstance(project).restart()
    }

    /** 是否为 [DebugCodeFile] 创建的参数源码文件。 */
    fun isCodeArgumentFile(file: VirtualFile): Boolean =
        file.extension == "java" &&
            file.name.startsWith(DebugCodeArguments.CLASS_PREFIX) &&
            file.parent?.name?.startsWith(DebugCodeFile.TEMP_DIRECTORY_PREFIX) == true
}

/**
 * 参数临时文件位于系统临时目录，不在任何模块内；平台的默认 resolve scope
 * 只包含文件自身，`java.lang` 与项目类都会被判成无法解析，补全与错误检查
 * 随之失效。这里给参数文件返回项目全量 scope，让它按普通项目代码解析。
 */
class DebugCodeResolveScopeProvider : ResolveScopeProvider() {

    override fun getResolveScope(file: VirtualFile, project: Project): GlobalSearchScope? =
        if (DebugCodeDaemonSupport.isCodeArgumentFile(file)) {
            GlobalSearchScope.allScope(project)
        } else {
            null
        }
}
