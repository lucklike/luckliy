package com.luckyframework.idea.favorites

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.image.BufferedImage

/**
 * 收藏夹图标：id 唯一、全部可被 `normalize` 接受，并且每个形状都能完成绘制。
 *
 * 这里用离屏图像逐个触发 [FavoriteIcons.folder] 的绘制分支，避免新增图标时
 * 漏掉绘制实现或画出越界坐标。
 */
class LuckyFavoriteIconsTest : BasePlatformTestCase() {

    fun testAllIconOptionsAreUniqueAndRenderable() {
        val ids = FavoriteFolderIcons.options.map { it.first }
        assertEquals(ids.size, ids.toSet().size)

        ids.forEach { id ->
            assertEquals(id, FavoriteFolderIcons.normalize(id))
            val icon = FavoriteIcons.folder("#3B82C4", id)
            assertTrue("icon for $id has invalid size", icon.iconWidth > 0 && icon.iconHeight > 0)
            val image = BufferedImage(icon.iconWidth, icon.iconHeight, BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            try {
                icon.paintIcon(null, graphics, 0, 0)
            } finally {
                graphics.dispose()
            }
        }

        assertEquals(FavoriteFolderIcons.DEFAULT, FavoriteFolderIcons.normalize("not-an-icon"))
        assertEquals(FavoriteFolderIcons.DEFAULT, FavoriteFolderIcons.normalize(null))
    }
}
