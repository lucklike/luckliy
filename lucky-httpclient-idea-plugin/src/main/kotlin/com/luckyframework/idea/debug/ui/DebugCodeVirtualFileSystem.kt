package com.luckyframework.idea.debug.ui

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.vfs.DeprecatedVirtualFileSystem
import com.intellij.openapi.vfs.NonPhysicalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileSystem
import com.intellij.openapi.vfs.VirtualFileWithAssignedFileType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * 调试源码（Args Java 代码 / Result Script）虚拟文件系统。
 *
 * `PsiFileFactory.createFileFromText` 默认生成 `LightVirtualFile`，存在两个问题：
 *  - 其 VFS 协议为 `mock`，`findFileByPath` 永远返回 null：断点对象按
 *    `file.getUrl()` 反查文件（[VirtualFileManager.findFileByUrl]）时拿不到源文件；
 *  - 平台 `XSourcePositionImpl` 对 `LightVirtualFile` 直接把源码偏移算成 -1，
 *    断点转成调试 `SourcePosition` 时行号丢失，导致
 *    “Breakpoint does not belong to any class”。
 *
 * 这里注册一个非物理文件系统，并提供独立的 [DebugCodeVirtualFile] 实现：
 *  - URL 可被平台解析，断点图标与调试器位置映射都走正常的虚拟文件链路；
 *  - 不是 `LightVirtualFile`，`XSourcePosition` 会按文档行号正确计算偏移；
 *  - 路径按「项目 + 调试目标 + 文件名」确定性生成，重开同一目标的调试页时
 *    复用同一 URL，已有断点可以重新绑定到新的虚拟文件。
 */
internal class DebugCodeVirtualFileSystem : DeprecatedVirtualFileSystem(), NonPhysicalFileSystem {

    /** 虚拟路径 → 当前有效的文件；同一路径新文件覆盖旧文件。 */
    private val files = ConcurrentHashMap<String, VirtualFile>()

    override fun getProtocol(): String = PROTOCOL

    override fun findFileByPath(path: String): VirtualFile? =
        files[path]?.takeIf { it.isValid }

    override fun refresh(asynchronous: Boolean) = Unit

    override fun refreshAndFindFileByPath(path: String): VirtualFile? = findFileByPath(path)

    override fun isReadOnly(): Boolean = true

    fun register(path: String, file: VirtualFile) {
        files[path] = file
    }

    /** 只移除仍指向 [file] 的登记，避免覆盖了同路径新文件后被旧文件释放删掉。 */
    fun unregister(path: String, file: VirtualFile) {
        files.remove(path, file)
    }

    companion object {
        const val PROTOCOL = "lucky-debug-code"

        /** 平台通过扩展点创建单例；取同一实例用于登记/注销虚拟文件。 */
        fun getInstance(): DebugCodeVirtualFileSystem? =
            VirtualFileManager.getInstance().getFileSystem(PROTOCOL) as? DebugCodeVirtualFileSystem
    }
}

/**
 * 挂在 [DebugCodeVirtualFileSystem] 下的 Java 调试源码虚拟文件。
 *
 * 实现最小可用的非物理 [VirtualFile]：内容由内存持有，文档与 PSI 交给平台
 * 的 `FileViewProvider` / `FileDocumentManager` 管理；刻意不继承
 * `LightVirtualFile`，避免平台把源码偏移当成不可计算（-1）。
 */
internal class DebugCodeVirtualFile(
    private val virtualFileSystem: VirtualFileSystem,
    private val virtualPath: String,
    private val fileName: String,
    private val fileType: FileType,
    content: CharSequence,
    private var timestamp: Long
) : VirtualFile(), VirtualFileWithAssignedFileType {

    @Volatile
    private var content: String = content.toString()

    @Volatile
    private var valid: Boolean = true

    override fun getName(): String = fileName

    override fun getFileSystem(): VirtualFileSystem = virtualFileSystem

    override fun getPath(): String = virtualPath

    override fun getAssignedFileType(): FileType = fileType

    override fun getCharset(): Charset = StandardCharsets.UTF_8

    override fun isWritable(): Boolean = true

    override fun isDirectory(): Boolean = false

    override fun isValid(): Boolean = valid

    /** 虚拟文件随面板销毁置为无效；[VirtualFile] 没有公开 `setValid`，由这里提供。 */
    fun setValid(value: Boolean) {
        valid = value
    }

    override fun getParent(): VirtualFile? = null

    override fun getChildren(): Array<VirtualFile> = VirtualFile.EMPTY_ARRAY

    override fun getTimeStamp(): Long = timestamp

    override fun getModificationStamp(): Long = timestamp

    override fun getLength(): Long =
        (FileDocumentManager.getInstance().getCachedDocument(this)?.textLength ?: content.length).toLong()

    override fun refresh(asynchronous: Boolean, recursive: Boolean, postRunnable: Runnable?) {
        postRunnable?.run()
    }

    override fun contentsToByteArray(): ByteArray = content.toByteArray(StandardCharsets.UTF_8)

    override fun getInputStream(): InputStream = ByteArrayInputStream(contentsToByteArray())

    override fun getOutputStream(
        requestor: Any?,
        newModificationStamp: Long,
        newTimeStamp: Long
    ): OutputStream = object : ByteArrayOutputStream() {
        override fun close() {
            super.close()
            content = toString(StandardCharsets.UTF_8)
            timestamp = if (newTimeStamp >= 0) newTimeStamp else System.currentTimeMillis()
        }
    }

    override fun toString(): String = "DebugCodeVirtualFile:$virtualPath"
}
