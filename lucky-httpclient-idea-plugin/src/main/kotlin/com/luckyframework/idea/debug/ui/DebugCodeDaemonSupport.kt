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
import com.intellij.testFramework.LightVirtualFile
import com.luckyframework.idea.debug.invoke.DebugCodeArguments
import com.luckyframework.idea.debug.invoke.DebugResultScript
import java.beans.PropertyChangeListener
import javax.swing.JComponent

/**
 * 给 Label 模式 Java 代码参数的文件编辑器接上 daemon 的检查通道。
 *
 * daemon 只用 `TextEditorProvider.getTextEditor(editor)` 返回的 TextEditor 做
 * 分析目标，且 runUpdate 遇到 `getBackgroundHighlighter()` 为 null 会直接跳过：
 * 语法错误、inspection 都不会产生。真实文件编辑器（[DebugCodeEditorHost]）
 * 自带 Java 高亮器与文件 PSI，但平台在里面缓存的默认包装没有 background
 * highlighter；这里把真实 TextEditor 换成保留全部行为、只补上
 * [TextEditorBackgroundHighlighter] 的包装。适用于 [DebugCodeFile] 创建的
 * Java 调试源码文件（参数代码与结果脚本；含虚拟 JSON 参数文件在内的其它文件不在此列）。
 */
internal class DaemonBackedTextEditor(
    private val project: Project,
    private val editor: Editor,
    private val delegate: TextEditor
) : UserDataHolderBase(), TextEditor {

    /** 与真实文件编辑器相同：一个编辑器对应一个 background highlighter。 */
    private val highlighter by lazy { TextEditorBackgroundHighlighter(project, editor) }

    override fun getEditor(): Editor = editor

    override fun getBackgroundHighlighter(): BackgroundEditorHighlighter = highlighter

    override fun getFile(): VirtualFile = delegate.file

    // TextEditorImpl 的组件在有效期内非空，FileEditor 接口要求非空返回
    override fun getComponent(): JComponent = delegate.component

    override fun getPreferredFocusedComponent(): JComponent? = delegate.preferredFocusedComponent

    override fun getName(): String = delegate.name

    override fun setState(state: FileEditorState) = delegate.setState(state)

    override fun isModified(): Boolean = delegate.isModified

    override fun isValid(): Boolean = delegate.isValid

    override fun addPropertyChangeListener(listener: PropertyChangeListener) =
        delegate.addPropertyChangeListener(listener)

    override fun removePropertyChangeListener(listener: PropertyChangeListener) =
        delegate.removePropertyChangeListener(listener)

    override fun canNavigateTo(navigatable: Navigatable): Boolean = delegate.canNavigateTo(navigatable)

    override fun navigateTo(navigatable: Navigatable) = delegate.navigateTo(navigatable)

    /** 真实 FileEditor 由 [DebugCodeEditorHost] 释放，包装本身不持有资源。 */
    override fun dispose() = Unit
}

internal object DebugCodeDaemonSupport {

    /**
     * 给真实文件编辑器补上 daemon 检查通道；重复调用无副作用。
     *
     * [TextEditorProvider.putTextEditor] 写入 editor 的 user data，
     * daemon 的 `getSelectedEditors` 会优先取到它，不再退回没有 highlighter
     * 的默认包装。编辑器自身必须已经绑定参数源码文件（[DebugCodeEditorHost]）。
     */
    fun install(project: Project, textEditor: TextEditor) {
        val editor = textEditor.editor
        if (editor.isDisposed || !textEditor.isValid) {
            return
        }
        if (TextEditorProvider.getInstance().getTextEditor(editor) is DaemonBackedTextEditor) {
            return
        }
        TextEditorProvider.putTextEditor(editor, DaemonBackedTextEditor(project, editor, textEditor))
        // 安装发生在编辑器创建后：立刻安排一轮 daemon 检查，
        // 否则要等下一次文档修改或焦点切换才会为这个编辑器创建检查会话。
        DaemonCodeAnalyzer.getInstance(project).restart()
    }

    /** 是否为 [DebugCodeFile] 创建的 Java 调试源码文件（参数代码或结果脚本）。 */
    fun isCodeArgumentFile(file: VirtualFile): Boolean =
        (file is LightVirtualFile || file is DebugCodeVirtualFile) &&
            file.extension == "java" &&
            (file.name.startsWith(DebugCodeArguments.CLASS_PREFIX) ||
                file.name == "${DebugResultScript.CLASS_NAME}.java")
}

/**
 * 调试源码文件（参数代码与结果脚本）是事件系统开启的虚拟文件，不在任何模块内；
 * 平台的默认 resolve scope 只包含文件自身，`java.lang` 与项目类都会被判成无法解析，
 * 补全与错误检查随之失效。这里给这类文件返回项目全量 scope，让它按普通项目代码解析。
 */
class DebugCodeResolveScopeProvider : ResolveScopeProvider() {

    override fun getResolveScope(file: VirtualFile, project: Project): GlobalSearchScope? =
        if (DebugCodeDaemonSupport.isCodeArgumentFile(file)) {
            GlobalSearchScope.allScope(project)
        } else {
            null
        }
}
