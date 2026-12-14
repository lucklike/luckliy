package com.luckyframework.idea.navigator

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 顶层页签栏的文字/图标切换判定。
 *
 * 拖动窗口时宽度逐像素变化；临界宽度附近必须保持单一状态，
 * 否则整排页签会在「图标 + 文字」与纯图标之间来回闪烁。
 */
class TopPageBarSizingTest : BasePlatformTestCase() {

    fun testWideBarShowsText() {
        assertTrue(TopPageBarSizing.useText(400, FULL_WIDTH, compactNow = false, hysteresis = HYSTERESIS))
    }

    fun testExactlyFullWidthShowsText() {
        assertTrue(
            TopPageBarSizing.useText(FULL_WIDTH, FULL_WIDTH, compactNow = false, hysteresis = HYSTERESIS)
        )
    }

    fun testNarrowBarFallsBackToIcons() {
        assertFalse(
            TopPageBarSizing.useText(FULL_WIDTH - 1, FULL_WIDTH, compactNow = false, hysteresis = HYSTERESIS)
        )
    }

    /** 图标态下停在临界宽度附近来回抖动：始终只画图标，不会闪出文字。 */
    fun testJitterAroundThresholdKeepsIcons() {
        var compact = true
        val jitter = listOf(360, 368, 371, 370, 369, 361, 371, 370, 360)
        for (available in jitter) {
            val useText = TopPageBarSizing.useText(available, FULL_WIDTH, compact, HYSTERESIS)
            compact = !useText
            assertFalse("available=$available 时不应恢复文字", useText)
        }
    }

    /** 加宽超过缓冲宽度后才恢复文字。 */
    fun testCompactStateRestoresTextAfterHysteresis() {
        assertFalse(
            TopPageBarSizing.useText(FULL_WIDTH + HYSTERESIS - 1, FULL_WIDTH, compactNow = true, hysteresis = HYSTERESIS)
        )
        assertTrue(
            TopPageBarSizing.useText(FULL_WIDTH + HYSTERESIS, FULL_WIDTH, compactNow = true, hysteresis = HYSTERESIS)
        )
    }

    /** 模拟从宽到窄再拖回宽：整个过程中只发生两次切换，中途不来回翻转。 */
    fun testDragAcrossThresholdSwitchesOnceEachWay() {
        var compact = false
        val states = (500 downTo 300).map { available ->
            val useText = TopPageBarSizing.useText(available, FULL_WIDTH, compact, HYSTERESIS)
            compact = !useText
            useText
        } + (300..500).map { available ->
            val useText = TopPageBarSizing.useText(available, FULL_WIDTH, compact, HYSTERESIS)
            compact = !useText
            useText
        }
        assertEquals(2, states.zipWithNext().count { (previous, next) -> previous != next })
    }

    private companion object {
        /** 四个页签在文字态下的总宽度（含间距），仅用于宽度判定测试。 */
        private const val FULL_WIDTH = 360

        /** 与 [LuckyNavigatorPanel] 的 TOP_PAGE_BAR_HYSTERESIS 取值一致。 */
        private const val HYSTERESIS = 12
    }
}
