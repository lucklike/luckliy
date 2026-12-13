package com.luckyframework.idea.favorites

import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * [LuckyFavoritesPanel] 的渲染与定位：收藏夹/接口来自项目级服务，
 * 新增收藏后能定位到对应收藏项。
 */
class LuckyFavoritesPanelTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        // 项目级服务在同一个测试类的用例间复用，先清空避免互相干扰
        val service = LuckyFavoritesService.getInstance(project)
        service.folders().forEach { service.deleteFolder(it.id) }
    }

    fun testFoldersAndItemsComeFromService() {
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Test Folder", "#3B82C4")!!
        val item = favoriteItem()
        service.addItem(folder.id, item)
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            assertEquals(listOf("Test Folder"), panel.folderNamesForTest())
            assertEquals(listOf("getUser"), panel.itemNamesForTest("Test Folder"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testNestedFoldersAreRendered() {
        val service = LuckyFavoritesService.getInstance(project)
        val root = service.createFolder("Root")!!
        val child = service.createFolder("Child", parentId = root.id)!!
        val item = favoriteItem()
        service.addItem(child.id, item)
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            assertEquals(listOf("Root"), panel.folderNamesForTest())
            assertEquals(listOf("Child"), panel.subfolderNamesForTest("Root"))
            assertEquals(listOf("getUser"), panel.itemNamesForTest("Child"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testRevealItemSelectsFavorite() {
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Test Folder")!!
        val item = favoriteItem()
        service.addItem(folder.id, item)
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            panel.revealItem(folder.id, item.key)
            assertEquals(item, panel.selectedFavorite())
        } finally {
            Disposer.dispose(panel)
        }
    }

    private fun favoriteItem(): LuckyFavoriteItem = LuckyFavoriteItem(
        className = "demo.Api",
        methodName = "getUser",
        parameterTypes = listOf("java.lang.String"),
        httpMethod = "GET",
        path = "/users/{id}",
        addedAt = 1
    )
}
