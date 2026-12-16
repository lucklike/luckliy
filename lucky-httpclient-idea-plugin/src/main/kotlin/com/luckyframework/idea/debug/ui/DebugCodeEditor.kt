package com.luckyframework.idea.debug.ui

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.TextEditorComponent
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import javax.swing.JComponent

/**
 * Label 模式 Java 参数的编辑器宿主：平台标准的“文件编辑器”。
 *
 * `EditorTextField` 的编辑器由 `EditorFactory.createEditor(document, project)`
 * 创建，编辑器不绑定 VirtualFile。2026.3 的语言上下文、daemon 补全数据与
 * inspection 都按“编辑器 → 文件 → PSI”的链路取上下文；没有文件绑定时，
 * 语法高亮、错误检查与补全都会静默失效。
 *
 * 这里不再自建普通编辑器，而是走 `TextEditorProvider.createEditor`——与在
 * Project 视图里双击文件完全同一条创建路径：`MAIN_EDITOR` 上下文、Java
 * lexer 高亮器、文件 PSI、EditorTracker 注册都由平台完成。daemon 的
 * 默认包装 [TextEditorProvider.getTextEditor] 没有 background highlighter，
 * 因此仍由 [DebugCodeDaemonSupport.install] 显式补上检查通道。
 */
internal class DebugCodeEditorHost private constructor(
    private val fileEditor: TextEditor,
    val virtualFile: VirtualFile
) : Disposable {

    /** 放进卡片里的 Swing 组件；真实文件编辑器自带滚动条与行号。 */
    val component: JComponent get() = fileEditor.component

    val editor: EditorEx get() = fileEditor.editor as EditorEx

    val document: Document get() = editor.document

    /** 与 Json 页共用软换行开关。 */
    fun setSoftWraps(value: Boolean) {
        editor.settings.isUseSoftWraps = value
    }

    override fun dispose() {
        // 平台的 releaseEditor 只能在 EDT 执行，测试从测试线程销毁面板时
        // 要先切回 EDT，否则编辑器会泄漏
        val application = ApplicationManager.getApplication()
        val release: () -> Unit = {
            runCatching {
                // 必须走 Disposer.dispose：平台会给真实 TextEditor 挂子 disposable
                // （如悬浮代码工具栏），直接调用 dispose() 只释放对象本身，Disposer
                // 树中的节点与子对象会残留到应用退出，触发 "Editor ... wasn't disposed"
                // 内存泄漏告警。未注册到 Disposer 时该调用等价于直接 dispose。
                Disposer.dispose(fileEditor)
                // 2024.1 的 TextEditorImpl.dispose 只释放 AsyncEditorLoader，
                // 组件要显式销毁才会走 EditorFactory.releaseEditor 释放编辑器；
                // 2026.3 已在 dispose 内销毁组件，isDisposed 保证不会重复释放
                (fileEditor.component as? TextEditorComponent)
                    ?.takeIf { !it.isDisposed }
                    ?.dispose()
            }.onFailure {
                LOG.warn("Cannot release the debug code editor ${virtualFile.path}", it)
            }
            Unit
        }
        if (application.isDispatchThread) {
            release()
        } else {
            // 非模态模态状态在写安全表中，平台会为回调提供写安全包装；any() 不会
            application.invokeAndWait(release, ModalityState.nonModal())
        }
    }

    private fun applyEditorSettings(softWrap: Boolean) {
        // 与 Logs/Json 同一编辑器 scheme：字体、前景/背景色完全一致
        editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
        editor.settings.apply {
            isLineNumbersShown = true
            isFoldingOutlineShown = false
            isAutoCodeFoldingEnabled = false
            isUseSoftWraps = softWrap
            isCaretRowShown = false
            isWhitespacesShown = false
            isRightMarginShown = false
            additionalLinesCount = 0
            additionalColumnsCount = 0
        }
        editor.setVerticalScrollbarVisible(true)
        editor.setHorizontalScrollbarVisible(true)
    }

    companion object {

        private val LOG = Logger.getInstance(DebugCodeEditorHost::class.java)

        /**
         * 为参数源码文件创建真实文件编辑器；失败时返回 null，调用方回退纯文本。
         *
         * `EditorImpl` 只能在 EDT 创建：面板本身在 EDT 构建，测试从测试线程构建时
         * 切到 EDT 再建，避免平台断言。
         */
        fun create(project: Project, codeFile: DebugCodeFile, softWrap: Boolean): DebugCodeEditorHost? {
            val application = ApplicationManager.getApplication()
            val create = {
                runCatching { createNow(project, codeFile, softWrap) }
                    .onFailure {
                        LOG.warn("Cannot create the debug code editor ${codeFile.virtualFile.path}", it)
                    }
                    .getOrNull()
            }
            if (application.isDispatchThread) {
                return create()
            }
            var host: DebugCodeEditorHost? = null
            application.invokeAndWait({ host = create() }, ModalityState.nonModal())
            return host
        }

        private fun createNow(
            project: Project,
            codeFile: DebugCodeFile,
            softWrap: Boolean
        ): DebugCodeEditorHost {
            val application = ApplicationManager.getApplication()
            // 必须使用写意图读锁：编辑器创建会触发 VCS LineStatusTracker 的
            // editorCreated 回调，该回调内部执行 WriteIntentReadAction；
            // 2026.3 禁止在普通 ReadAction 中再进入写意图读锁，否则抛
            // "WriteIntentReadAction can not be called from ReadAction"。
            val fileEditor = WriteIntentReadAction.compute(Computable {
                TextEditorProvider.getInstance().createEditor(project, codeFile.virtualFile)
            }) as? TextEditor
                ?: error("Not a text editor: ${codeFile.virtualFile.path}")
            val editor = fileEditor.editor as? EditorEx
                ?: error("Not an EditorEx: ${fileEditor.editor.javaClass.name}")
            val host = DebugCodeEditorHost(fileEditor, codeFile.virtualFile)
            host.applyEditorSettings(softWrap)
            // 文件编辑器通常已由平台设置 Java 高亮器；显式再设一次，
            // 让关键字着色不依赖具体平台版本的编辑器创建细节
            editor.setHighlighter(
                application.runReadAction(Computable {
                    EditorHighlighterFactory.getInstance()
                        .createEditorHighlighter(project, codeFile.virtualFile)
                })
            )
            DebugCodeDaemonSupport.install(project, fileEditor)
            application.runReadAction {
                DaemonCodeAnalyzer.getInstance(project).setHighlightingEnabled(codeFile.psiFile, true)
            }
            DaemonCodeAnalyzer.getInstance(project).restart()
            return host
        }
    }
}
