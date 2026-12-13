package com.luckyframework.idea.favorites

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.xmlb.XmlSerializer
import com.luckyframework.idea.debug.history.DebugCallTag

/**
 * [LuckyFavoritesService]：收藏夹增删改查、颜色标记、收藏项去重/移动，
 * 以及平台 XML 持久化的往返。
 */
class LuckyFavoritesServiceTest : BasePlatformTestCase() {

    fun testFolderCrudNotifiesListeners() {
        val service = LuckyFavoritesService(project)
        var notified = 0
        service.addListener { notified++ }

        val folder = service.createFolder("Auth")!!
        assertEquals(listOf("Auth"), service.folders().map { it.name })

        assertTrue(service.renameFolder(folder.id, "Auth APIs"))
        assertTrue(service.updateFolderColor(folder.id, "#3B82C4"))
        assertEquals("Auth APIs", service.folder(folder.id)?.name)
        assertEquals("#3B82C4", service.folder(folder.id)?.color)

        assertTrue(service.deleteFolder(folder.id))
        assertTrue(service.folders().isEmpty())
        assertEquals(4, notified)
    }

    fun testBlankFolderNameIsRejected() {
        val service = LuckyFavoritesService(project)
        assertNull(service.createFolder("   "))
        val valid = service.createFolder("Valid")!!
        assertFalse(service.renameFolder(valid.id, "  "))
    }

    fun testItemsAddMoveRemoveAndDedupe() {
        val service = LuckyFavoritesService(project)
        val first = service.createFolder("First")!!
        val second = service.createFolder("Second")!!
        val item = item("getUser")
        var notified = 0
        service.addListener { notified++ }

        assertTrue(service.addItem(first.id, item))
        assertFalse(service.addItem(first.id, item))
        assertEquals(listOf("getUser"), service.folder(first.id)!!.items.map { it.methodName })

        assertTrue(service.moveItem(first.id, second.id, item.key))
        assertTrue(service.folder(first.id)!!.items.isEmpty())
        assertEquals(listOf("getUser"), service.folder(second.id)!!.items.map { it.methodName })
        assertFalse(service.moveItem(first.id, second.id, item.key))

        assertTrue(service.removeItem(second.id, item.key))
        assertFalse(service.removeItem(second.id, item.key))
        assertEquals(3, notified)
    }

    fun testExpandedStateDoesNotNotify() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Collapsed")!!
        var notified = 0
        service.addListener { notified++ }

        service.setFolderExpanded(folder.id, false)
        assertFalse(service.folder(folder.id)!!.expanded)
        assertEquals(0, notified)
    }

    fun testCustomPickerColorIsPersisted() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Custom")!!
        service.updateFolderColor(folder.id, "#12AB34")

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        assertEquals("#12AB34", restored.folders().single().color)
    }

    fun testFolderIconUpdateAndPersistence() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Icon")!!
        assertTrue(service.updateFolderIcon(folder.id, "star"))
        assertFalse(service.updateFolderIcon(folder.id, "star"))
        assertEquals("star", service.folder(folder.id)?.icon)

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        assertEquals("star", restored.folders().single().icon)
    }

    fun testFontColorAndStyleArePersisted() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Font")!!
        assertTrue(service.updateFolderFontColor(folder.id, "#445566"))
        assertTrue(service.updateFolderFontStyle(folder.id, "bold,italic,underline"))
        assertFalse(service.updateFolderFontStyle(folder.id, "bold,italic,underline"))

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        val restoredFolder = restored.folders().single()
        assertEquals("#445566", restoredFolder.fontColor)
        assertEquals("bold,italic,underline", restoredFolder.fontStyle)
    }

    fun testDefaultFontStylesAreBoldAndTokenSerializationIsStable() {
        assertEquals(
            setOf(FavoriteFontStyles.Style.BOLD),
            FavoriteFontStyles.parse(null)
        )
        assertTrue(FavoriteFontStyles.parseTokens("").isEmpty())
        assertEquals(
            "bold,italic,underline",
            FavoriteFontStyles.serialize(
                setOf(
                    FavoriteFontStyles.Style.UNDERLINE,
                    FavoriteFontStyles.Style.BOLD,
                    FavoriteFontStyles.Style.ITALIC
                )
            )
        )
        assertEquals(
            SimpleTextAttributes.STYLE_BOLD or SimpleTextAttributes.STYLE_STRIKEOUT,
            FavoriteFontStyles.styleMask(
                setOf(
                    FavoriteFontStyles.Style.BOLD,
                    FavoriteFontStyles.Style.STRIKETHROUGH
                )
            )
        )
    }

    fun testNestedFoldersCreateMoveAndPersist() {
        val service = LuckyFavoritesService(project)
        val root = service.createFolder("Root")!!
        val child = service.createFolder("Child", parentId = root.id)!!
        assertEquals(listOf("Root"), service.folders().map { it.name })
        assertEquals(child.id, service.folder(root.id)?.folders?.single()?.id)
        assertEquals(root.id, service.parentIdOf(child.id))
        assertEquals("Root / Child", service.folderPath(child.id))

        // 收藏夹不能移动到自己或后代里
        assertFalse(service.moveFolder(root.id, child.id))
        assertFalse(service.moveFolder(child.id, child.id))

        assertTrue(service.moveFolder(child.id, null))
        assertEquals(listOf("Root", "Child"), service.folders().map { it.name })
        assertNull(service.parentIdOf(child.id))
        assertTrue(service.moveFolder(child.id, root.id))

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        val restoredRoot = restored.folders().single()
        assertEquals("Child", restoredRoot.folders.single().name)
        assertEquals("Root / Child", restored.folderPath(restoredRoot.folders.single().id))
    }

    fun testMoveItemWithinFolderChangesOrder() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Ordered")!!
        service.addItem(folder.id, item("a"))
        service.addItem(folder.id, item("b"))
        service.addItem(folder.id, item("c"))

        assertTrue(service.moveItem(folder.id, folder.id, item("a").key, 2))
        assertEquals(
            listOf("b", "c", "a"),
            service.folder(folder.id)!!.items.map { it.methodName }
        )
    }

    fun testItemMovesIntoSubfolderAndTagPersists() {
        val service = LuckyFavoritesService(project)
        val root = service.createFolder("Root")!!
        val child = service.createFolder("Child", parentId = root.id)!!
        val favorite = item("tagged")
        service.addItem(root.id, favorite)

        assertTrue(service.moveItem(root.id, child.id, favorite.key))
        assertTrue(service.folder(root.id)!!.items.isEmpty())
        assertEquals(listOf("tagged"), service.folder(child.id)!!.items.map { it.methodName })

        val tag = DebugCallTag(text = "regression", color = "#D1453B", colorEnd = "#E07B00")
        assertTrue(service.updateItemTag(child.id, favorite.key, tag))
        assertEquals(tag, service.folder(child.id)!!.items.single().tag)

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        val restoredChild = restored.folders().single().folders.single()
        assertEquals("regression", restoredChild.items.single().tag?.text)
        assertEquals("#D1453B", restoredChild.items.single().tag?.color)
        assertEquals("#E07B00", restoredChild.items.single().tag?.colorEnd)
    }

    fun testDeletingFolderRemovesNestedFolders() {
        val service = LuckyFavoritesService(project)
        val root = service.createFolder("Root")!!
        val child = service.createFolder("Child", parentId = root.id)!!
        service.addItem(child.id, item("nested"))

        assertTrue(service.deleteFolder(root.id))
        assertTrue(service.folders().isEmpty())
        assertNull(service.folder(child.id))
    }

    fun testStateRoundTripKeepsFoldersColorsAndItems() {
        val original = LuckyFavoritesService(project)
        val folder = original.createFolder("Auth", "#3B82C4")!!
        original.setFolderExpanded(folder.id, false)
        original.addItem(folder.id, item("login"))

        val element = XmlSerializer.serialize(original.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        val restoredFolder = restored.folders().single()
        assertEquals("Auth", restoredFolder.name)
        assertEquals("#3B82C4", restoredFolder.color)
        assertFalse(restoredFolder.expanded)
        val restoredItem = restoredFolder.items.single()
        assertEquals("demo.Api", restoredItem.className)
        assertEquals("login", restoredItem.methodName)
        assertEquals(listOf("java.lang.String"), restoredItem.parameterTypes)
        assertEquals("POST", restoredItem.httpMethod)
        assertEquals("/login", restoredItem.path)
        assertEquals(folder.id, restoredFolder.id)
    }

    private fun item(methodName: String): LuckyFavoriteItem = LuckyFavoriteItem(
        className = "demo.Api",
        methodName = methodName,
        parameterTypes = listOf("java.lang.String"),
        moduleName = "demo",
        componentTitle = "Api",
        httpMethod = "POST",
        path = "/login",
        signature = null,
        addedAt = 1
    )
}
