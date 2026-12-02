package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.AppExecutorUtil
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * Label 模式 Java 代码参数背后的物理临时文件。
 *
 * 补全与错误波浪线都由平台的 daemon 提供，而 daemon 只对
 * `isPhysical()` 为 true 的 PSI 文件工作；`PsiFileFactory.createFileFromText`
 * 创建的 LightVirtualFile 既不是物理文件，文档也无法提交，还会让 2026.3 的
 * `PsiJavaFileBaseImpl.getLanguageLevelInner` 在自指 original 上无限递归。
 *
 * 这里在系统临时目录创建真实文件，用 [PsiManager] 取得 Java PSI，
 * 编辑器挂它的文档；面板销毁时保存并删除文件与目录。
 */
internal class DebugCodeFile private constructor(
    val virtualFile: VirtualFile,
    val psiFile: PsiFile,
    private val directory: Path
) {

    /**
     * 保存未提交的编辑内容并删除临时文件；清理失败只记录，不影响面板关闭。
     *
     * 删除文件与刷新 VFS 都是平台慢操作，禁止在 EDT 执行，所以交给后台线程；
     * 面板关闭不等待清理完成。
     */
    fun release() {
        AppExecutorUtil.getAppExecutorService().execute {
            // 2026.3 允许后台线程申请写锁；2024.1 等旧锁模型要求写操作在 EDT，
            // 后台删除失败时回退到 EDT 重试（生产新平台不会走到这里）。
            if (!deleteNow()) {
                runCatching {
                    ApplicationManager.getApplication().invokeLater { deleteNow() }
                }
            }
        }
    }

    private fun deleteNow(): Boolean = runCatching {
        ApplicationManager.getApplication().runWriteAction {
            FileDocumentManager.getInstance().getDocument(virtualFile)?.let {
                FileDocumentManager.getInstance().saveDocument(it)
            }
            if (virtualFile.isValid) {
                virtualFile.delete(this)
            }
        }
        directory.toFile().deleteRecursively()
        true
    }.onFailure {
        LOG.warn("Cannot delete the code argument file ${virtualFile.path}", it)
    }.getOrDefault(false)

    companion object {

        private val LOG = Logger.getInstance(DebugCodeFile::class.java)

        /** 临时目录前缀：daemon 的 resolve scope 提供者按它识别参数文件。 */
        internal const val TEMP_DIRECTORY_PREFIX = "lucky-debug-args-"

        /**
         * 创建临时 Java 文件并返回对应的物理 PSI。
         *
         * 创建文件与刷新 VFS 都是慢操作，平台禁止在 EDT 执行（会刷
         * SlowOperations 错误日志）；面板构建在 EDT，所以提交到后台线程后同步
         * 等待结果。任务只做文件与 PSI 操作，不回调 EDT，不会与等待方死锁。
         * 失败（临时目录不可写、VFS 刷新失败等）时返回 null，调用方回退到纯文本。
         */
        fun create(project: Project, fileName: String, content: String): DebugCodeFile? {
            val future = AppExecutorUtil.getAppExecutorService().submit(
                Callable { createOnBackground(project, fileName, content) }
            )
            return try {
                future.get(CREATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (t: Throwable) {
                future.cancel(true)
                LOG.warn("Cannot create the code argument file $fileName", t)
                null
            }
        }

        private fun createOnBackground(project: Project, fileName: String, content: String): DebugCodeFile? {
            var directory: Path? = null
            return try {
                directory = Files.createTempDirectory(TEMP_DIRECTORY_PREFIX)
                val file = directory.resolve(fileName)
                Files.write(file, content.toByteArray(StandardCharsets.UTF_8))
                val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file.toFile())
                    ?: error("Cannot find the created file: $file")
                val psiFile = ApplicationManager.getApplication().runReadAction<PsiFile?> {
                    PsiManager.getInstance(project).findFile(virtualFile)
                } ?: error("Cannot create PSI for the file: $file")
                DebugCodeFile(virtualFile, psiFile, directory)
            } catch (t: Throwable) {
                LOG.warn("Cannot create the code argument file $fileName", t)
                runCatching { directory?.toFile()?.deleteRecursively() }
                null
            }
        }

        /** 后台等待的上限；超过说明文件系统异常，回退纯文本避免卡住 EDT。 */
        private const val CREATE_TIMEOUT_SECONDS = 10L
    }
}
