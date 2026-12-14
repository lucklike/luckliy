package com.luckyframework.idea.debug

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [DebugElapsedFormat] 的单位切换规则：
 *
 * - 不足 1 秒保持毫秒，避免小耗时出现 `0.0 s`；
 * - 1 分钟以内用秒（一位小数，整秒省略 `.0`）；
 * - 1 分钟及以上用分秒。
 */
class DebugElapsedFormatTest {

    @Test
    fun `sub second values stay in milliseconds`() {
        assertEquals("0 ms", DebugElapsedFormat.format(0))
        assertEquals("1 ms", DebugElapsedFormat.format(1))
        assertEquals("938 ms", DebugElapsedFormat.format(938))
        assertEquals("999 ms", DebugElapsedFormat.format(999))
    }

    @Test
    fun `second values keep one decimal and drop trailing zero`() {
        assertEquals("1 s", DebugElapsedFormat.format(1_000))
        assertEquals("2 s", DebugElapsedFormat.format(2_016))
        assertEquals("3.4 s", DebugElapsedFormat.format(3_395))
        assertEquals("4.4 s", DebugElapsedFormat.format(4_350))
        assertEquals("12.4 s", DebugElapsedFormat.format(12_400))
        assertEquals("30 s", DebugElapsedFormat.format(30_000))
    }

    @Test
    fun `minute values show minutes and seconds`() {
        assertEquals("1 m 0 s", DebugElapsedFormat.format(60_000))
        assertEquals("1 m 5 s", DebugElapsedFormat.format(65_000))
        assertEquals("2 m 30 s", DebugElapsedFormat.format(150_000))
    }
}
