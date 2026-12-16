package com.luckyframework.idea.navigator

import com.intellij.icons.AllIcons
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.luckyframework.idea.debug.container.DebugContainerService.State
import java.awt.Graphics2D
import java.awt.image.BufferedImage

/**
 * 模块菜单电源图标测试：Debug 模式直接复用平台 Debug 小虫子图标。
 */
class ContainerPowerIconTest : BasePlatformTestCase() {

    fun testDebugPowerIconPaintsPlatformDebuggerIcon() {
        val icon = ContainerPowerIcon(State.READY, debug = true)
        val actual = paint(icon.iconWidth, icon.iconHeight) { g -> icon.paintIcon(null, g, 0, 0) }
        val platform = AllIcons.Actions.StartDebugger
        val expected = paint(icon.iconWidth, icon.iconHeight) { g ->
            platform.paintIcon(
                null,
                g,
                (icon.iconWidth - platform.iconWidth) / 2,
                (icon.iconHeight - platform.iconHeight) / 2
            )
        }
        assertTrue(
            "Debug 图标应绘制平台 Debug 小虫子图标",
            pixels(actual).contentEquals(pixels(expected))
        )
    }

    fun testDebugPowerIconDiffersFromNormalPowerIcon() {
        val normalIcon = ContainerPowerIcon(State.READY)
        val debugIcon = ContainerPowerIcon(State.READY, debug = true)
        val normal = paint(normalIcon.iconWidth, normalIcon.iconHeight) { g ->
            normalIcon.paintIcon(null, g, 0, 0)
        }
        val debug = paint(debugIcon.iconWidth, debugIcon.iconHeight) { g ->
            debugIcon.paintIcon(null, g, 0, 0)
        }
        assertFalse("Debug 图标应与普通电源符号不同", pixels(normal).contentEquals(pixels(debug)))
    }

    private fun paint(width: Int, height: Int, block: (Graphics2D) -> Unit): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            block(g)
        } finally {
            g.dispose()
        }
        return image
    }

    private fun pixels(image: BufferedImage): IntArray =
        image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
}
