package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.math.abs

/**
 * 标记胶囊的离屏绘制：渐变从左到右过渡，纯色胶囊两端颜色一致。
 */
class DebugTagChipTest : BasePlatformTestCase() {

    fun testGradientPaintsFromStartToEnd() {
        val image = paint(DebugCallTag("gradient", "#D1453B", "#2F6FBE"), 160, 20)

        val left = Color(image.getRGB(5, 10))
        val right = Color(image.getRGB(154, 10))
        assertTrue("left pixel should be near start color: $left", distance(left, Color(0xD1453B)) < 40)
        assertTrue("right pixel should be near end color: $right", distance(right, Color(0x2F6FBE)) < 40)
    }

    fun testSolidChipUsesSingleColor() {
        val image = paint(DebugCallTag("solid", "#2F6FBE"), 120, 20)

        val left = Color(image.getRGB(5, 10))
        val right = Color(image.getRGB(114, 10))
        assertTrue(distance(left, Color(0x2F6FBE)) < 20)
        assertTrue(distance(right, Color(0x2F6FBE)) < 20)
    }

    private fun paint(tag: DebugCallTag, width: Int, height: Int): BufferedImage {
        var image: BufferedImage? = null
        ApplicationManager.getApplication().invokeAndWait {
            val chip = DebugTagChip()
            chip.update(tag, UIUtil.getLabelFont(), width)
            chip.setSize(width, height)
            chip.doLayout()
            val rendered = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            val g = rendered.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, width, height)
            chip.paint(g)
            g.dispose()
            image = rendered
        }
        return image!!
    }

    private fun distance(a: Color, b: Color): Int =
        abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)
}
