package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.project.Project
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.stream.Collectors

/**
 * 大结果正文的外置磁盘缓存。
 *
 * 目录：`PathManager.getSystemPath()/lucky-httpclient/history/<projectHash>/`。
 * 每个项目按 `basePath` 的 SHA-1 前 16 位分子目录，避免同名记录跨项目冲突。
 * 单条正文落成一个 `<recordId>.txt` 文件；XML 里只记文件名，重启后按需读回。
 *
 * 该目录不进 VCS，跨机器不同步。删除记录、容量淘汰、孤儿扫描都通过这里执行，
 * 保证 XML 里不再引用的文件不会长期堆积（参考 MemoryCacheImpl 的被动清理
 * 教训：只靠访问触发不够，项目打开时主动扫一次孤儿）。
 */
class DebugCallHistoryBlobStore private constructor(val root: Path) {

    /** 把整段正文写入 `<recordId>.txt`，返回文件名（相对 root，便于随 XML 迁移）。 */
    fun write(recordId: Long, text: String): String {
        Files.createDirectories(root)
        val name = fileNameOf(recordId)
        Files.write(root.resolve(name), text.toByteArray(StandardCharsets.UTF_8))
        return name
    }

    /** 把 payload 写入 `<recordId>.payload`；使用 [DebugCallPayloadCodec] 的 length-prefixed 二进制格式。 */
    fun writePayload(recordId: Long, payload: DebugCallPayload): String {
        Files.createDirectories(root)
        val name = payloadFileNameOf(recordId)
        Files.write(root.resolve(name), DebugCallPayloadCodec.encode(payload))
        return name
    }

    /** 读取并反序列化 payload；文件缺失或损坏时返回空 payload，不抛异常。 */
    fun readPayload(fileName: String): DebugCallPayload {
        val path = root.resolve(fileName)
        if (!Files.isRegularFile(path)) {
            return DebugCallPayload()
        }
        val bytes = runCatching { Files.readAllBytes(path) }.getOrNull() ?: return DebugCallPayload()
        return DebugCallPayloadCodec.decode(bytes) ?: DebugCallPayload()
    }

    /** payload 文件名；与 [writePayload] 一致。 */
    fun payloadFileNameOf(recordId: Long): String = "$recordId.payload"

    /** 读取外置正文；文件不存在或读失败返回 null，调用方按缺失快照处理。 */
    fun read(fileName: String): String? {
        val path = root.resolve(fileName)
        if (!Files.isRegularFile(path)) {
            return null
        }
        return runCatching { String(Files.readAllBytes(path), StandardCharsets.UTF_8) }.getOrNull()
    }

    /** 删除指定外置文件；文件已不存在时静默成功。 */
    fun delete(fileName: String) {
        runCatching { Files.deleteIfExists(root.resolve(fileName)) }
    }

    /** 列出目录下的全部外置文件名，供孤儿扫描与总大小计算。 */
    fun listFileNames(): Set<String> {
        if (!Files.isDirectory(root)) {
            return emptySet()
        }
        return Files.list(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .map { it.fileName.toString() }
                .collect(Collectors.toSet())
        }
    }

    /** 清空整个项目目录。测试 setUp 用，避免上一次用例残留文件串扰。 */
    fun clearAll() {
        if (!Files.isDirectory(root)) {
            return
        }
        Files.list(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { file ->
                runCatching { Files.deleteIfExists(file) }
            }
        }
    }

    /** recordId 对应的文件名，与 [write] 保持一致，方便调用方从 id 直接推算。 */
    fun fileNameOf(recordId: Long): String = "$recordId.txt"

    companion object {
        private const val SUBDIR = "lucky-httpclient/history"

        /** 生产入口：按项目 basePath 分桶到系统缓存目录。 */
        fun forProject(project: Project): DebugCallHistoryBlobStore {
            val base = project.basePath ?: project.locationHash
            val dir = Paths.get(PathManager.getSystemPath(), SUBDIR, hashOf(base))
            return DebugCallHistoryBlobStore(dir)
        }

        /** 测试入口：把 root 指向自定义目录，与生产路径隔离。 */
        internal fun forTesting(dir: Path) = DebugCallHistoryBlobStore(dir)

        private fun hashOf(input: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.substring(0, 16)
        }
    }
}
