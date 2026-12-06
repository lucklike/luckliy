package com.luckyframework.idea.debug.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage

/**
 * 图片预览宽度跟随视口、高度保持原始宽高比。
 */
class ScaledImageComponentTest {

    @Test
    fun `preferred size keeps the image aspect ratio`() {
        val image = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB)
        val view = ScaledImageComponent(image)
        view.setSize(400, 100)

        assertEquals(400, view.preferredSize.width)
        assertEquals(200, view.preferredSize.height)
    }

    @Test
    fun `viewport width is tracked and height is not`() {
        val image = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB)
        val view = ScaledImageComponent(image)

        assertTrue(view.getScrollableTracksViewportWidth())
        assertTrue(!view.getScrollableTracksViewportHeight())
    }
}
