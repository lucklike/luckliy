package com.luckyframework.idea.debug.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 代码历史存储：按编辑器 key 独立、连续相同不重复、超过上限丢弃最旧。
 *
 * 这里直接实例化存储，不依赖项目服务与 XML 持久化；落盘由平台在
 * 项目保存时根据 [DebugCodeHistoryStore.State] 完成。
 */
class DebugCodeHistoryStoreTest {

    @Test
    fun `records versions per key`() {
        val store = DebugCodeHistoryStore()
        store.record("java:0", "a", 1L)
        store.record("java:0", "b", 2L)
        store.record("script", "s", 3L)
        assertEquals(listOf("a", "b"), store.entriesOf("java:0").map { it.text })
        assertEquals(listOf("s"), store.entriesOf("script").map { it.text })
        assertTrue(store.entriesOf("missing").isEmpty())
        assertEquals(2L, store.entriesOf("java:0").last().timestamp)
    }

    @Test
    fun `duplicate latest version is skipped`() {
        val store = DebugCodeHistoryStore()
        store.record("java:0", "a", 1L)
        store.record("java:0", "a", 2L)
        assertEquals(1, store.entriesOf("java:0").size)
    }

    @Test
    fun `blank text is ignored`() {
        val store = DebugCodeHistoryStore()
        store.record("java:0", "  ", 1L)
        store.record("java:0", "", 2L)
        assertTrue(store.entriesOf("java:0").isEmpty())
    }

    @Test
    fun `old versions are dropped beyond the limit`() {
        val store = DebugCodeHistoryStore()
        repeat(DebugCodeHistoryStore.MAX_ENTRIES + 5) { index ->
            store.record("java:0", "version-$index", index.toLong())
        }
        val entries = store.entriesOf("java:0")
        assertEquals(DebugCodeHistoryStore.MAX_ENTRIES, entries.size)
        assertEquals("version-5", entries.first().text)
        assertEquals("version-${DebugCodeHistoryStore.MAX_ENTRIES + 4}", entries.last().text)
    }

    @Test
    fun `edits inside the merge window update the latest version`() {
        val store = DebugCodeHistoryStore()
        store.record("java:0", "a", 1L)
        store.record("java:0", "b", 2L, mergeWindowMillis = 100L)
        assertEquals(listOf("b"), store.entriesOf("java:0").map { it.text })
        // 连续输入只保留最终文本，版本起点时间不变
        assertEquals(1L, store.entriesOf("java:0").single().timestamp)
    }

    @Test
    fun `edits after the merge window start a new version`() {
        val store = DebugCodeHistoryStore()
        store.record("java:0", "a", 1L)
        store.record("java:0", "b", 200L, mergeWindowMillis = 100L)
        assertEquals(listOf("a", "b"), store.entriesOf("java:0").map { it.text })
    }

    @Test
    fun `pinned baseline is never merged away`() {
        val store = DebugCodeHistoryStore()
        store.record("java:0", "baseline", 1L, pinned = true)
        store.record("java:0", "edit", 2L, mergeWindowMillis = 100L)
        store.record("java:0", "edit2", 3L, mergeWindowMillis = 100L)
        assertEquals(listOf("baseline", "edit2"), store.entriesOf("java:0").map { it.text })
    }

    @Test
    fun `clear removes only the requested key`() {
        val store = DebugCodeHistoryStore()
        store.record("java:0", "a")
        store.record("script", "s")
        store.clear("java:0")
        assertTrue(store.entriesOf("java:0").isEmpty())
        assertEquals(1, store.entriesOf("script").size)
    }
}
