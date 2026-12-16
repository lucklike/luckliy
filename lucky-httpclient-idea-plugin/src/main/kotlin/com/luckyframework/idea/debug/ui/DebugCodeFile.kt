package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.LightVirtualFile

/**
 * Label 模式 Java 代码参数背后的虚拟源码文件。
 *
 * daemon 只处理 `isPhysical()` 为 true 的 PSI；2024.1 与 2026.3 里该判断都
 * 是“视图提供者是否会发送 PSI 事件”。[PsiFileFactory.createFileFromText]
 * 的默认重载关闭事件系统：PSI 不是物理文件、文档也无法提交，daemon 会静默
 * 跳过。这里显式打开 `eventSystemEnabled`，让虚拟 Java 文件获得与磁盘文件
 * 一致的 daemon 语义：
 *  - PSI `isPhysical()` 为 true，语法检查与错误波浪线可用；
 *  - 文档由 [PsiDocumentManager] 正常提交；
 *  - `PsiFileImpl.clone()` 会把副本的 original 指回原文件，平台补全的
 *    “副本必须带 original”断言自然通过。
 *
 * 注意不要手工把 PSI 的 `myOriginalFile` 绑定成自身：2026.3 的
 * `PsiJavaFileBaseImpl.getLanguageLevelInner` 会把自指 original 当成另一个
 * `PsiJavaFile` 继续取语言级别，无限递归直到 StackOverflowError。本方案的
 * PSI original 保持为空，由平台在复制文件时自然建立引用。
 */
internal class DebugCodeFile private constructor(
    private val project: Project,
    val virtualFile: VirtualFile,
    val psiFile: PsiFile
) {

    /**
     * 让虚拟文件随面板失效：先提交未保存的编辑（避免残留文档卡住全局
     * daemon 的待提交队列），再把文件标记为无效。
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
                    (virtualFile as? LightVirtualFile)?.setValid(false)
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
         */
        fun create(project: Project, fileName: String, content: String): DebugCodeFile? = runCatching {
            val fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName)
            val psiFile = PsiFileFactory.getInstance(project).createFileFromText(
                fileName,
                fileType,
                content,
                System.currentTimeMillis(),
                true,
                false
            )
            DebugCodeFile(project, psiFile.virtualFile, psiFile)
        }.onFailure {
            LOG.warn("Cannot create the code argument file $fileName", it)
        }.getOrNull()
    }
}
