package com.luckyframework.idea.debug.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color

/**
 * 标记胶囊的配色规则：颜色解析、持久化格式与前景对比色。
 */
class DebugCallTagColorsTest {

    @Test
    fun `hex round trip keeps color`() {
        assertEquals("#2F6FBE", DebugCallTagColors.hex(DebugCallTagColors.parse("#2F6FBE")))
    }

    @Test
    fun `palette fills three rows with distinct colors`() {
        assertEquals(DebugCallTagColors.COLUMNS * 3, DebugCallTagColors.PALETTE.size)
        assertEquals(DebugCallTagColors.PALETTE.size, DebugCallTagColors.PALETTE.toSet().size)
        // 默认色必须是可选项之一，否则编辑已有标记时会显示为未选中
        assertEquals(true, DebugCallTagColors.PALETTE.contains(DebugCallTagColors.DEFAULT))
    }

    @Test
    fun `invalid color falls back to default`() {
        assertEquals(Color.decode(DebugCallTagColors.DEFAULT), DebugCallTagColors.parse("not-a-color"))
        assertEquals(Color.decode(DebugCallTagColors.DEFAULT), DebugCallTagColors.parse(""))
    }

    @Test
    fun `dark backgrounds use white text`() {
        assertEquals(Color.WHITE, DebugCallTagColors.foregroundFor(DebugCallTagColors.parse("#2F6FBE")))
        assertEquals(Color.WHITE, DebugCallTagColors.foregroundFor(DebugCallTagColors.parse("#D1453B")))
    }

    @Test
    fun `light backgrounds use black text`() {
        assertEquals(Color.BLACK, DebugCallTagColors.foregroundFor(Color.WHITE))
        assertEquals(Color.BLACK, DebugCallTagColors.foregroundFor(Color(0xFFE58A)))
    }

    @Test
    fun `gradient foreground uses blended color`() {
        assertEquals(
            Color.BLACK,
            DebugCallTagColors.foregroundFor(Color.WHITE, Color.WHITE)
        )
        // 深蓝与紫色混合后仍是深色底，使用白字
        assertEquals(
            Color.WHITE,
            DebugCallTagColors.foregroundFor(Color(0x2F6FBE), Color(0x7150A8))
        )
    }

    @Test
    fun `blend averages both channels`() {
        // 整数除法：(0 + 255) / 2 = 127
        assertEquals(Color(0x7F7F7F), DebugCallTagColors.blend(Color.BLACK, Color.WHITE))
    }

    @Test
    fun `gradient flag requires a distinct end color`() {
        assertFalse(DebugCallTag("a", "#2F6FBE").gradient)
        assertFalse(DebugCallTag("a", "#2F6FBE", "").gradient)
        assertFalse(DebugCallTag("a", "#2F6FBE", "#2f6fbe").gradient)
        assertTrue(DebugCallTag("a", "#2F6FBE", "#7150A8").gradient)
    }
}
