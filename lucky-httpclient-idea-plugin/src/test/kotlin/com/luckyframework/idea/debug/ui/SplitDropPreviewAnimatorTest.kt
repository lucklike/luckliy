package com.luckyframework.idea.debug.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.Rectangle

/**
 * 分屏落点预览动画：
 *
 * - 首次出现从略小矩形淡入；
 * - 切换落点时从当前预览位置缓出过渡到新半屏，不跳变；
 * - 离开落点时保留当前位置淡出，提交/取消时立即清理。
 */
class SplitDropPreviewAnimatorTest : BasePlatformTestCase() {

    fun testDropPreviewAnimatesBetweenSidesAndFadesOut() {
        var now = 0L
        val dirtyAreas = ArrayList<Rectangle>()
        val animator = SplitDropPreviewAnimator(
            repaintArea = { dirtyAreas += it },
            nanoTime = { now },
            useTimer = false
        )
        val left = Rectangle(0, 0, 200, 300)
        val right = Rectangle(200, 0, 200, 300)

        // 首次出现：目标已是左半屏，但当前插值区域从略小的居中矩形放大并淡入
        animator.show(ResultSplitSide.LEFT, left)
        assertEquals(ResultSplitSide.LEFT, animator.side)
        assertEquals(left, animator.targetBoundsForTest())
        assertTrue(animator.isAnimatingForTest())
        val appearing = requireNotNull(animator.currentBoundsForTest())
        assertTrue("preview should grow in from a smaller rect", appearing.width < left.width)
        assertTrue("appearing preview should stay inside target", left.contains(appearing))
        assertTrue("show should repaint preview area", dirtyAreas.isNotEmpty())

        now = 200_000_000L
        animator.tickForTest()
        assertFalse(animator.isAnimatingForTest())
        assertEquals(left, animator.currentBoundsForTest())
        assertEquals(1f, animator.currentAlphaForTest(), 0.001f)

        // 从左落点切到右落点：第一帧停留在旧的左半屏位置，随后向右平滑滑过去
        animator.show(ResultSplitSide.RIGHT, right)
        assertEquals(ResultSplitSide.RIGHT, animator.side)
        assertEquals(right, animator.targetBoundsForTest())
        assertTrue(animator.isAnimatingForTest())
        assertEquals(left, animator.currentBoundsForTest())

        now += 80_000_000L
        animator.tickForTest()
        val mid = requireNotNull(animator.currentBoundsForTest())
        assertTrue("mid transition should lie between left and right", mid.x in 1 until right.x)
        assertEquals("width should remain half of content", right.width, mid.width)

        now += 100_000_000L
        animator.tickForTest()
        assertFalse(animator.isAnimatingForTest())
        assertEquals(right, animator.currentBoundsForTest())

        // 重复设置相同落点不重启动画
        animator.show(ResultSplitSide.RIGHT, right)
        assertFalse(animator.isAnimatingForTest())

        // 指针进入中央区域：落点立即失效，但预览在原地淡出
        animator.hide()
        assertNull(animator.side)
        assertNull(animator.targetBoundsForTest())
        assertTrue(animator.isAnimatingForTest())
        assertEquals(right, animator.currentBoundsForTest())

        now += 50_000_000L
        animator.tickForTest()
        assertTrue(animator.currentAlphaForTest() in 0.01f..0.99f)
        assertEquals(right, animator.currentBoundsForTest())

        now += 100_000_000L
        animator.tickForTest()
        assertFalse(animator.isAnimatingForTest())
        assertNull(animator.currentBoundsForTest())
        assertEquals(0f, animator.currentAlphaForTest(), 0.001f)
    }

    fun testSwitchingSidesDuringAppearGlidesFromCurrentGeometry() {
        var now = 0L
        val animator = SplitDropPreviewAnimator(
            repaintArea = {},
            nanoTime = { now },
            useTimer = false
        )
        val left = Rectangle(0, 0, 200, 300)
        val right = Rectangle(200, 0, 200, 300)
        animator.show(ResultSplitSide.LEFT, left)
        val appearing = requireNotNull(animator.currentBoundsForTest())

        // 淡入首帧还没走到下一帧就切到右落点：仍从左半屏当前几何出发，而不是在右半屏重新放大
        animator.show(ResultSplitSide.RIGHT, right)
        assertEquals(ResultSplitSide.RIGHT, animator.side)
        assertEquals(appearing, animator.currentBoundsForTest())
        assertTrue(animator.isAnimatingForTest())

        now += 200_000_000L
        animator.tickForTest()
        assertEquals(right, animator.currentBoundsForTest())
        assertEquals(1f, animator.currentAlphaForTest(), 0.001f)
    }

    fun testReenteringDuringFadeOutResumesFromCurrentBounds() {
        var now = 0L
        val animator = SplitDropPreviewAnimator(
            repaintArea = {},
            nanoTime = { now },
            useTimer = false
        )
        val left = Rectangle(0, 0, 200, 300)
        val top = Rectangle(0, 0, 400, 150)
        animator.show(ResultSplitSide.LEFT, left)
        now = 200_000_000L
        animator.tickForTest()

        animator.hide()
        now += 50_000_000L
        animator.tickForTest()
        val fading = requireNotNull(animator.currentBoundsForTest())

        // 淡出途中重新进入新的落点：从当前淡出位置继续放大/淡入，不闪回旧终点
        now += 10_000_000L
        animator.show(ResultSplitSide.TOP, top)
        assertEquals(ResultSplitSide.TOP, animator.side)
        assertEquals(top, animator.targetBoundsForTest())
        assertTrue(animator.isAnimatingForTest())
        assertEquals(fading, animator.currentBoundsForTest())
        assertTrue(animator.currentAlphaForTest() in 0.01f..0.99f)

        now += 200_000_000L
        animator.tickForTest()
        assertEquals(top, animator.currentBoundsForTest())
        assertEquals(1f, animator.currentAlphaForTest(), 0.001f)
        assertFalse(animator.isAnimatingForTest())
    }

    fun testHeaderHighlightMorphsFromSplitPreviewWithoutSide() {
        var now = 0L
        val animator = SplitDropPreviewAnimator(
            repaintArea = {},
            nanoTime = { now },
            useTimer = false
        )
        val left = Rectangle(0, 0, 200, 300)
        val header = Rectangle(220, 10, 90, 26)
        animator.show(ResultSplitSide.LEFT, left)
        now = 200_000_000L
        animator.tickForTest()

        // 通用目标高亮不关联分屏方向，从当前分屏预览区域平滑变形到目标便签
        animator.show(header)
        assertNull(animator.side)
        assertEquals(header, animator.targetBoundsForTest())
        assertTrue(animator.isAnimatingForTest())
        assertEquals(left, animator.currentBoundsForTest())

        now += 80_000_000L
        animator.tickForTest()
        val mid = requireNotNull(animator.currentBoundsForTest())
        assertTrue(mid.x in left.x..header.x)
        assertTrue(mid.width < left.width)

        now += 100_000_000L
        animator.tickForTest()
        assertEquals(header, animator.currentBoundsForTest())
        assertEquals(1f, animator.currentAlphaForTest(), 0.001f)
        assertFalse(animator.isAnimatingForTest())
    }

    fun testClearImmediatelyRemovesPreviewAndStopsAnimation() {
        val animator = SplitDropPreviewAnimator(
            repaintArea = {},
            nanoTime = { 0L },
            useTimer = false
        )
        animator.show(ResultSplitSide.LEFT, Rectangle(0, 0, 200, 300))
        assertTrue(animator.isAnimatingForTest())

        animator.clearImmediately()
        assertNull(animator.side)
        assertNull(animator.targetBoundsForTest())
        assertNull(animator.currentBoundsForTest())
        assertEquals(0f, animator.currentAlphaForTest(), 0.001f)
        assertFalse(animator.isAnimatingForTest())
    }
}
