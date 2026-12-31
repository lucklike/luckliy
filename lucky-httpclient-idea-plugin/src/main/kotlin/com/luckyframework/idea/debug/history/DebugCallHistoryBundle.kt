package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugBundleItem
import com.luckyframework.idea.debug.invoke.DebugResultBundle

/**
 * 从历史记录还原 bundle 条目清单。
 *
 * 历史记录只保存 [DebugCallRecordFactory.describeResult] 生成的多行清单文本，
 * 不保存二进制内容。这里把清单解析回 [DebugResultBundle]，供详情页按条目
 * 展示：Binary 条目保留名称与大小但没有内容，File 条目保留调用时的磁盘
 * 路径，Skipped 条目保留跳过原因。
 *
 * 格式无法识别（截断、旧格式或被改写）时返回 null，调用方回退到纯文本展示，
 * 不会因为还原失败丢失历史内容。
 */
internal object DebugCallHistoryBundle {

    private const val RESULT_KIND = "bundle"

    /** 空集合快照：`Bundle result: <empty>`。 */
    private const val EMPTY_BODY = "Bundle result: <empty>"

    /** 清单头：`Bundle result: 4 items (1 skipped)`；历史早期版本可能写 `1 item`。 */
    private val HEADER = Regex("""^Bundle result: (\d+) items?(?: \((\d+) skipped\))?$""")

    /** Binary 条目：`#0 binary avatar.png (512000 bytes)`，大小未知时可能是负数。 */
    private val BINARY_LINE = Regex("""^#(\d+) binary (.*) \((-?\d+) bytes\)$""")

    /** File 条目：`#2 file D:\out\report.pdf (1024 bytes, missing)`。 */
    private val FILE_LINE = Regex("""^#(\d+) file (.*) \((-?\d+) bytes(, missing)?\)$""")

    /** Skipped 条目：`#3 skipped [3]: item limit`。 */
    private val SKIPPED_LINE = Regex("""^#(\d+) skipped (.*?): (.*)$""")

    /**
     * 已知正文时按记录元信息还原。UI 从 [DebugCallHistoryService.loadPayload]
     * 拿回 [DebugCallPayload.resultText] 后走这个入口；[record] 只用于校验
     * `resultKind == bundle`。
     */
    fun parse(record: DebugCallRecord, text: String): DebugResultBundle? {
        if (!record.resultKind.equals(RESULT_KIND, ignoreCase = true)) {
            return null
        }
        return parse(text)
    }

    /** 解析清单文本；任一非空行不符合格式或条目数与头部不一致时返回 null。 */
    fun parse(text: String): DebugResultBundle? {
        val lines = text.lines()
            .map { it.trimEnd('\r') }
            .filter { it.isNotBlank() }
        if (lines.isEmpty()) {
            return null
        }
        val header = lines.first()
        if (header == EMPTY_BODY) {
            // 空集合快照不应再带条目行
            return if (lines.size == 1) DebugResultBundle(emptyList(), 0L, 0) else null
        }
        val match = HEADER.matchEntire(header) ?: return null
        val declaredCount = match.groupValues[1].toIntOrNull() ?: return null
        val omittedCount = match.groupValues[2].toIntOrNull() ?: 0
        if (lines.size - 1 != declaredCount) {
            return null
        }
        val items = ArrayList<DebugBundleItem>(declaredCount)
        val seenIndexes = HashSet<Int>(declaredCount)
        for (line in lines.drop(1)) {
            val item = parseItem(line) ?: return null
            // 面板以下拉项的 index 作为选中键：重复 index 会让后一项永远选不中，按损坏快照回退
            if (!seenIndexes.add(item.index)) {
                return null
            }
            items.add(item)
        }
        // 历史清单没有总字节数字段：按已还原的 Binary 条目大小求和（忽略未知大小）
        val totalBytes = items.filterIsInstance<DebugBundleItem.Binary>()
            .sumOf { if (it.size > 0L) it.size else 0L }
        return DebugResultBundle(
            items = items,
            totalBytes = totalBytes,
            omittedCount = omittedCount
        )
    }

    private fun parseItem(line: String): DebugBundleItem? {
        BINARY_LINE.matchEntire(line)?.let { match ->
            val index = match.groupValues[1].toIntOrNull() ?: return null
            val name = match.groupValues[2].ifEmpty { "[$index]" }
            val size = match.groupValues[3].toLongOrNull() ?: return null
            return DebugBundleItem.Binary(
                index = index,
                name = name,
                size = size,
                body = null,
                offset = 0,
                length = 0,
                contentAvailable = false
            )
        }
        FILE_LINE.matchEntire(line)?.let { match ->
            val index = match.groupValues[1].toIntOrNull() ?: return null
            val path = match.groupValues[2]
            // 空路径无法定位文件，也缺少可展示的名称，按损坏快照回退
            if (path.isBlank()) {
                return null
            }
            val size = match.groupValues[3].toLongOrNull() ?: return null
            return DebugBundleItem.File(
                index = index,
                name = fileNameOf(path, index),
                path = path,
                size = size,
                exists = match.groupValues[4].isEmpty()
            )
        }
        SKIPPED_LINE.matchEntire(line)?.let { match ->
            val index = match.groupValues[1].toIntOrNull() ?: return null
            val name = match.groupValues[2].ifEmpty { "[$index]" }
            val reason = match.groupValues[3].ifBlank { "skipped" }
            return DebugBundleItem.Skipped(index, name, -1L, reason)
        }
        return null
    }

    /** File 条目的清单只记录路径，名称取路径最后一段，缺失时回退 `[index]`。 */
    private fun fileNameOf(path: String, index: Int): String {
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        return name.ifBlank { "[$index]" }
    }
}
