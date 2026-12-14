package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugBundleItem
import com.luckyframework.idea.debug.invoke.DebugCallOutcome
import com.luckyframework.idea.debug.invoke.DebugResultBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 历史 bundle 清单还原：[DebugCallRecordFactory.describeResult] 生成的条目清单
 * 应能原样解析回 [DebugResultBundle]，并保持名称、路径、存在性与跳过原因。
 */
class DebugCallHistoryBundleTest {

    @Test
    fun `parses every item kind produced by describeResult`() {
        val original = DebugResultBundle(
            items = listOf(
                DebugBundleItem.Binary(0, "[0]", 3, byteArrayOf(1, 2, 3), 0, 3),
                DebugBundleItem.Binary(1, "data.bin", 2048, ByteArray(2048), 3, 2048),
                DebugBundleItem.File(2, "a.txt", "D:\\out\\a.txt", 12, exists = true),
                DebugBundleItem.File(3, "missing.pdf", "/tmp/missing.pdf", 1024, exists = false),
                DebugBundleItem.Skipped(4, "[4]", -1, "item limit")
            ),
            totalBytes = 2051,
            omittedCount = 1
        )
        val text = DebugCallRecordFactory.describeResult(
            DebugCallOutcome.Success(
                returnType = "java.util.List<byte[]>",
                kind = "bundle",
                body = "",
                elapsedMs = 1,
                bundle = original
            )
        )

        val restored = DebugCallHistoryBundle.parse(text)
        assertNotNull(restored)
        restored!!
        assertEquals(5, restored.items.size)
        assertEquals(2051L, restored.totalBytes)
        assertEquals(1, restored.omittedCount)

        val firstBinary = restored.items[0] as DebugBundleItem.Binary
        assertEquals(0, firstBinary.index)
        assertEquals("[0]", firstBinary.name)
        assertEquals(3L, firstBinary.size)
        // 历史不保存二进制内容：标记为无内容，bytes() 返回空而不是伪装成 0 字节
        assertFalse(firstBinary.contentAvailable)
        assertTrue(firstBinary.bytes().isEmpty())

        val secondBinary = restored.items[1] as DebugBundleItem.Binary
        assertEquals("data.bin", secondBinary.name)
        assertEquals(2048L, secondBinary.size)
        assertFalse(secondBinary.contentAvailable)
        assertTrue(secondBinary.bytes().isEmpty())

        val existingFile = restored.items[2] as DebugBundleItem.File
        assertEquals("a.txt", existingFile.name)
        assertEquals("D:\\out\\a.txt", existingFile.path)
        assertEquals(12L, existingFile.size)
        assertTrue(existingFile.exists)

        val missingFile = restored.items[3] as DebugBundleItem.File
        assertEquals("missing.pdf", missingFile.name)
        assertEquals("/tmp/missing.pdf", missingFile.path)
        assertEquals(1024L, missingFile.size)
        assertFalse(missingFile.exists)

        val skipped = restored.items[4] as DebugBundleItem.Skipped
        assertEquals(4, skipped.index)
        assertEquals("[4]", skipped.name)
        assertEquals("item limit", skipped.reason)
        // 历史清单不保存跳过项的已知大小，还原后统一按未知处理
        assertEquals(-1L, skipped.size)
    }

    @Test
    fun `live binary still carries its bytes`() {
        val binary = DebugBundleItem.Binary(0, "a.bin", 3, byteArrayOf(1, 2, 3), 1, 2)
        assertTrue(binary.contentAvailable)
        assertEquals(listOf<Byte>(2, 3), binary.bytes().toList())
    }

    @Test
    fun `unavailable binary hides bytes even when body is present`() {
        val binary = DebugBundleItem.Binary(
            0, "a.bin", 3, byteArrayOf(1, 2, 3), 0, 3, contentAvailable = false
        )
        assertTrue(binary.bytes().isEmpty())
    }

    @Test
    fun `bytes returns empty when slice is invalid`() {
        val source = byteArrayOf(1, 2, 3)
        // offset + length 越界
        assertTrue(DebugBundleItem.Binary(0, "a.bin", 3, source, 2, 2).bytes().isEmpty())
        // 负偏移
        assertTrue(DebugBundleItem.Binary(0, "a.bin", 3, source, -1, 1).bytes().isEmpty())
        // 零长度
        assertTrue(DebugBundleItem.Binary(0, "a.bin", 0, source, 0, 0).bytes().isEmpty())
        // 缺少帧体
        assertTrue(DebugBundleItem.Binary(0, "a.bin", 3, null, 0, 3).bytes().isEmpty())
        // offset + length 溢出 Int 时也必须视为越界，不能回绕成合法范围
        assertTrue(
            DebugBundleItem.Binary(0, "a.bin", 3L, source, 1, Int.MAX_VALUE)
                .bytes().isEmpty()
        )
    }

    @Test
    fun `prefix only copies requested leading bytes`() {
        val binary = DebugBundleItem.Binary(0, "a.bin", 4, byteArrayOf(1, 2, 3, 4, 5, 6), 1, 4)
        assertEquals(listOf<Byte>(2, 3), binary.prefix(2).toList())
        // 请求长度超过切片长度时只返回到切片末尾
        assertEquals(listOf<Byte>(2, 3, 4, 5), binary.prefix(10).toList())
        // 非正请求返回空数组
        assertTrue(binary.prefix(0).isEmpty())
        assertTrue(binary.prefix(-1).isEmpty())
    }

    @Test
    fun `prefix returns empty for unavailable or invalid slice`() {
        val source = byteArrayOf(1, 2, 3)
        // 历史快照无内容
        assertTrue(
            DebugBundleItem.Binary(0, "a.bin", 3, source, 0, 3, contentAvailable = false)
                .prefix(2).isEmpty()
        )
        // offset + length 越界
        assertTrue(DebugBundleItem.Binary(0, "a.bin", 3, source, 2, 2).prefix(2).isEmpty())
        // 负偏移
        assertTrue(DebugBundleItem.Binary(0, "a.bin", 3, source, -1, 1).prefix(2).isEmpty())
        // 零长度
        assertTrue(DebugBundleItem.Binary(0, "a.bin", 0, source, 0, 0).prefix(2).isEmpty())
        // 缺少帧体
        assertTrue(DebugBundleItem.Binary(0, "a.bin", 3, null, 0, 3).prefix(2).isEmpty())
        // offset + length 溢出 Int 时也必须视为越界
        assertTrue(
            DebugBundleItem.Binary(0, "a.bin", 3L, source, 1, Int.MAX_VALUE)
                .prefix(2).isEmpty()
        )
    }

    @Test
    fun `empty bundle snapshot restores to empty bundle`() {
        val restored = DebugCallHistoryBundle.parse("Bundle result: <empty>\n")
        assertNotNull(restored)
        restored!!
        assertTrue(restored.items.isEmpty())
        assertEquals(0L, restored.totalBytes)
        assertEquals(0, restored.omittedCount)
    }

    @Test
    fun `complex names paths and reasons keep their punctuation`() {
        val text = """
            Bundle result: 3 items (1 skipped)
            #0 binary report (final) 2026.txt (128 bytes)
            #1 file C:\Program Files (x86)\out (1)\报告.pdf (2048 bytes)
            #2 skipped [2]: read failed: stream closed
        """.trimIndent()

        val restored = DebugCallHistoryBundle.parse(text)
        assertNotNull(restored)
        restored!!
        assertEquals(3, restored.items.size)
        assertEquals(1, restored.omittedCount)
        // 名称里的空格与括号不能被当成大小后缀的一部分
        assertEquals("report (final) 2026.txt", restored.items[0].name)
        assertEquals(128L, restored.items[0].size)

        val file = restored.items[1] as DebugBundleItem.File
        assertEquals("C:\\Program Files (x86)\\out (1)\\报告.pdf", file.path)
        assertEquals("报告.pdf", file.name)
        assertEquals(2048L, file.size)
        assertTrue(file.exists)

        val skipped = restored.items[2] as DebugBundleItem.Skipped
        assertEquals("[2]", skipped.name)
        // 跳过原因本身可能带冒号，不能在后一个冒号处截断
        assertEquals("read failed: stream closed", skipped.reason)
    }

    @Test
    fun `unknown binary size is ignored when summing total bytes`() {
        val text = """
            Bundle result: 2 items
            #0 binary unknown.bin (-1 bytes)
            #1 binary known.bin (10 bytes)
        """.trimIndent()

        val restored = DebugCallHistoryBundle.parse(text)
        assertNotNull(restored)
        restored!!
        assertEquals(-1L, restored.items[0].size)
        assertEquals(10L, restored.totalBytes)
    }

    @Test
    fun `record parse only accepts bundle kind`() {
        assertNotNull(
            DebugCallHistoryBundle.parse(record("bundle", "Bundle result: <empty>"))
        )
        assertNotNull(
            DebugCallHistoryBundle.parse(record("BUNDLE", "Bundle result: <empty>"))
        )
        assertNull(
            DebugCallHistoryBundle.parse(record("json", "Bundle result: <empty>"))
        )
        assertNull(
            DebugCallHistoryBundle.parse(record(null, "Bundle result: <empty>"))
        )
    }

    @Test
    fun `unrecognized or inconsistent text returns null`() {
        assertNull(DebugCallHistoryBundle.parse(""))
        assertNull(DebugCallHistoryBundle.parse("   \n  "))
        // 其他 resultKind 的清单文本不是 bundle 快照
        assertNull(DebugCallHistoryBundle.parse("Binary result: 4 bytes"))
        // 条目数量与头部声明不一致（截断或改写）
        assertNull(
            DebugCallHistoryBundle.parse(
                "Bundle result: 4 items\n#0 binary [0] (3 bytes)"
            )
        )
        // 未知条目类型
        assertNull(
            DebugCallHistoryBundle.parse(
                "Bundle result: 1 items\n#0 something new"
            )
        )
        // 重复的条目 index：面板以 index 为选中键，无法区分两项
        assertNull(
            DebugCallHistoryBundle.parse(
                "Bundle result: 2 items\n" +
                    "#0 binary a.bin (1 bytes)\n" +
                    "#0 binary b.bin (2 bytes)"
            )
        )
        // File 条目缺少路径
        assertNull(
            DebugCallHistoryBundle.parse(
                "Bundle result: 1 items\n#0 file  (5 bytes)"
            )
        )
        // 空集合快照不应再带条目行
        assertNull(
            DebugCallHistoryBundle.parse(
                "Bundle result: <empty>\n#0 binary [0] (3 bytes)"
            )
        )
    }

    private fun record(resultKind: String?, resultText: String): DebugCallRecord =
        DebugCallRecord(
            id = 1,
            timestampMillis = 1_000L,
            moduleName = "demo",
            className = "demo.Api",
            methodName = "call",
            parameterTypes = emptyList(),
            httpMethod = null,
            requestPath = null,
            argumentMode = DebugCallArgumentMode.JSON,
            argumentsText = "<no arguments>",
            scriptSource = null,
            success = true,
            status = "SUCCESS",
            elapsedMs = 1,
            returnType = "byte[][]",
            resultKind = resultKind,
            resultText = resultText,
            truncated = false
        )
}
