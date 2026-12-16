package com.luckyframework.idea.debug.ui

import com.intellij.lang.LanguageUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.LanguageFileViewProviders
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.psi.SingleRootFileViewProvider
import com.intellij.psi.impl.PsiFileFactoryImpl
import com.intellij.testFramework.LightVirtualFile
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import com.intellij.xdebugger.impl.breakpoints.XLineBreakpointImpl
import java.util.UUID

/**
 * 调试面板动态 Java 源码（Args Java 代码 / Result Script）背后的虚拟文件。
 *
 * daemon 只处理 `isPhysical()` 为 true 的 PSI；2024.1 与 2026.3 里该判断都
 * 是“视图提供者是否会发送 PSI 事件”。[PsiFileFactory.createFileFromText]
 * 的默认重载关闭事件系统：PSI 不是物理文件、文档也无法提交，daemon 会静默
 * 跳过。这里显式打开事件系统，让虚拟 Java 文件获得与磁盘文件一致的 daemon 语义：
 *  - PSI `isPhysical()` 为 true，语法检查与错误波浪线可用；
 *  - 文档由 [PsiDocumentManager] 正常提交；
 *  - `PsiFileImpl.clone()` 会把副本的 original 指回原文件，平台补全的
 *    “副本必须带 original”断言自然通过。
 *
 * 虚拟文件挂在插件自己的 [DebugCodeVirtualFileSystem] 下（而不是默认
 * `LightVirtualFile` 的 `mock` 协议），URL 可按路径被平台反查：断点调试时
 * `XLineBreakpoint.getFile()` / Java 调试器解析源文件都依赖这一点。虚拟路径按
 * 「项目 + 调试目标 + 文件名」确定性生成，重开同一目标的调试页时 URL 不变，
 * 断点可继续绑定到新创建的虚拟文件。
 *
 * 注意不要手工把 PSI 的 `myOriginalFile` 绑定成自身：2026.3 的
 * `PsiJavaFileBaseImpl.getLanguageLevelInner` 会把自指 original 当成另一个
 * `PsiJavaFile` 继续取语言级别，无限递归直到 StackOverflowError。本方案的
 * PSI original 保持为空，由平台在复制文件时自然建立引用。
 */
internal class DebugCodeFile private constructor(
    private val project: Project,
    val virtualFile: VirtualFile,
    val psiFile: PsiFile,
    val document: Document?
) {

    /**
     * 让虚拟文件随面板失效：先提交未保存的编辑（避免残留文档卡住全局
     * daemon 的待提交队列），再从虚拟文件系统注销并把文件标记为无效。
     *
     * 虚拟文件没有磁盘内容需要清理，但提交涉及 PSI 修改，统一放进写操作；
     * 失败只记录，不影响面板关闭。
     */
    fun release() {
        // 面板销毁等路径可能来自非用户活动事件，提交文档与失效虚拟文件
        // 需要处在写安全上下文；写安全时同步，否则排到写安全事件
        runInWriteSafeContext {
            runCatching {
                ApplicationManager.getApplication().runWriteAction {
                    FileDocumentManager.getInstance().getDocument(virtualFile)?.let {
                        PsiDocumentManager.getInstance(project).commitDocument(it)
                    }
                    when (virtualFile) {
                        is DebugCodeVirtualFile -> {
                            DebugCodeVirtualFileSystem.getInstance()?.unregister(virtualFile.path, virtualFile)
                            virtualFile.setValid(false)
                        }
                        is LightVirtualFile -> virtualFile.setValid(false)
                    }
                }
            }.onFailure {
                LOG.warn("Cannot invalidate the code argument file ${virtualFile.path}", it)
            }
        }
    }

    companion object {

        private val LOG = Logger.getInstance(DebugCodeFile::class.java)

        /**
         * 创建 daemon 可分析的虚拟 Java 文件；文件名须与骨架的 public 类同名。
         *
         * `eventSystemEnabled=true` 是 daemon（isPhysical）、文档提交与补全
         * original 断言共同的前提；`markAsCopy=false` 避免整棵树被标记为
         * 生成代码。创建失败时返回 null，调用方回退到纯文本编辑器。
         *
         * @param scopeKey 调试目标标识（同一面板的源码共用一个值）：与项目路径、
         *   文件名一起生成确定性虚拟路径，不同调试标签的同名骨架文件 URL 互不冲突，
         *   重开同一目标时又能复用 URL 重新绑定断点。
         */
        fun create(
            project: Project,
            fileName: String,
            content: String,
            scopeKey: String? = null
        ): DebugCodeFile? = runCatching {
            inWriteAction(project) {
                val fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName)
                val timestamp = System.currentTimeMillis()
                val fileSystem = DebugCodeVirtualFileSystem.getInstance()
                val virtualPath = if (fileSystem != null) virtualPathOf(project, scopeKey, fileName) else null
                val virtualFile: VirtualFile = if (fileSystem != null && virtualPath != null) {
                    DebugCodeVirtualFile(fileSystem, virtualPath, fileName, fileType, content, timestamp)
                } else {
                    LightVirtualFile(fileName, fileType, content, timestamp)
                }
                val language = LanguageUtil.getLanguageForPsi(project, virtualFile, fileType)
                    ?: (fileType as? LanguageFileType)?.language
                    ?: error("Unknown language for $fileName")
                val psiFile = createPsiFile(project, virtualFile, language)
                val document = psiFile.viewProvider.document
                // PSI 创建成功后再登记到 VFS，失败时不会留下可被 URL 命中的半成品文件
                if (fileSystem != null && virtualPath != null) {
                    fileSystem.register(virtualPath, virtualFile)
                    notifyBreakpointsOfFile(project, virtualFile)
                }
                DebugCodeFile(project, virtualFile, psiFile, document)
            }
        }.onFailure {
            LOG.warn("Cannot create the code argument file $fileName", it)
        }.getOrNull()

        /**
         * 在写动作里创建虚拟文件与 PSI。
         *
         * 2026.3 的 `FileManagerImpl.setViewProvider` 对非 `LightVirtualFile`
         * 的文件要求写访问；面板构造常在写安全事件里调用，这里统一包一层写动作
         * （已处于写动作时直接执行）。同时取出文档交给编辑器，避免调用方再套读动作。
         */
        private fun <T> inWriteAction(project: Project, block: () -> T): T {
            val app = ApplicationManager.getApplication()
            if (app.isWriteAccessAllowed) {
                return block()
            }
            val writeBlock = Computable { block() }
            if (app.isDispatchThread) {
                return app.runWriteAction(writeBlock)
            }
            var result: T? = null
            var failure: Throwable? = null
            app.invokeAndWait({
                try {
                    result = app.runWriteAction(writeBlock)
                } catch (t: Throwable) {
                    failure = t
                }
            }, ModalityState.nonModal())
            failure?.let { throw it }
            @Suppress("UNCHECKED_CAST")
            return result as T
        }

        /**
         * 为虚拟源码文件创建 PSI 与文件视图提供者。
         *
         * [DebugCodeVirtualFile] 不是 `LightVirtualFile`，不能走
         * `PsiFileFactoryImpl.trySetupPsiForFile`；按平台同一流程创建
         * `FileViewProvider`。非物理文件在 `getPsi` 时会自动登记到 FileManager，
         * 之后 `PsiManager.findFile` / `PsiDocumentManager.getPsiFile` 都能找到它。
         */
        private fun createPsiFile(project: Project, virtualFile: VirtualFile, language: com.intellij.lang.Language): PsiFile {
            if (virtualFile is LightVirtualFile) {
                val factory = PsiFileFactory.getInstance(project) as? PsiFileFactoryImpl
                    ?: error("PsiFileFactoryImpl is required to create the debug code file")
                return factory.trySetupPsiForFile(virtualFile, language, true, false)
                    ?: error("Cannot setup PSI for ${virtualFile.name}")
            }
            val manager = PsiManager.getInstance(project)
            val viewProvider = LanguageFileViewProviders.INSTANCE.forLanguage(language)
                ?.createFileViewProvider(virtualFile, language, manager, true)
                ?: SingleRootFileViewProvider(manager, virtualFile, true)
            return viewProvider.getPsi(language)
                ?: error("Cannot setup PSI for ${virtualFile.name}")
        }

        /**
         * 通知同 URL 的已有断点重新解析源文件。
         *
         * 虚拟路径按「项目 + 调试目标 + 文件名」确定性生成：关闭再打开同一目标
         * 的调试页时新虚拟文件复用旧断点的 URL，需要清掉断点缓存的旧源码位置，
         * 否则断点仍指向已失效的虚拟文件。
         */
        private fun notifyBreakpointsOfFile(project: Project, file: VirtualFile) {
            runCatching {
                val manager = XDebuggerManager.getInstance(project).breakpointManager
                val url = file.url
                for (breakpoint in manager.allBreakpoints) {
                    val lineBreakpoint = breakpoint as? XLineBreakpoint<*> ?: continue
                    if (lineBreakpoint.fileUrl != url) {
                        continue
                    }
                    val impl = lineBreakpoint as? XLineBreakpointImpl<*> ?: continue
                    // setFileUrl 对相同 URL 是空操作；先置空再设回可重置 mySourcePosition，
                    // 同时触发 updateUI 把断点高亮重新安装到新虚拟文件的文档上
                    impl.setFileUrl("")
                    impl.setFileUrl(url)
                }
            }.onFailure {
                LOG.debug("Cannot refresh breakpoints for ${file.url}: ${it.message}")
            }
        }

        /** 虚拟路径：项目与目标各取稳定摘要，避免不同项目/标签的同名文件共用 URL。 */
        private fun virtualPathOf(project: Project, scopeKey: String?, fileName: String): String {
            val projectKey = stableKey(project.basePath ?: project.name)
            val scope = if (scopeKey.isNullOrBlank()) "default" else stableKey(scopeKey)
            return "/lucky-debug/$projectKey/$scope/$fileName"
        }

        private fun stableKey(value: String): String =
            UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString().replace("-", "")
    }
}
