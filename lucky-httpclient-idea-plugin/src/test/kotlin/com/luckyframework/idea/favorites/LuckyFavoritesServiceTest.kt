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

    fun testCreateFolderWithStyleOptionsIsSingleWriteAndPersists() {
        val service = LuckyFavoritesService(project)
        var notified = 0
        service.addListener { notified++ }

        val folder = service.createFolder(
            name = "Styled",
            color = "#3B82C4",
            icon = "star",
            fontStyle = "italic,underline",
            fontColor = "#C9A227"
        )!!

        // 新建弹窗里的颜色/图标/字体与创建一次写入，只通知一次重建
        assertEquals(1, notified)
        val created = service.folder(folder.id)!!
        assertEquals("#3B82C4", created.color)
        assertEquals("star", created.icon)
        assertEquals("italic,underline", created.fontStyle)
        assertEquals("#C9A227", created.fontColor)

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        val restoredFolder = restored.folders().single()
        assertEquals("#3B82C4", restoredFolder.color)
        assertEquals("star", restoredFolder.icon)
        assertEquals("italic,underline", restoredFolder.fontStyle)
        assertEquals("#C9A227", restoredFolder.fontColor)
    }

    fun testUpdateFolderDetailsIsSingleWriteAndPersists() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Before")!!
        var notified = 0
        service.addListener { notified++ }

        fun details(name: String = "After") = service.updateFolderDetails(
            id = folder.id,
            name = name,
            color = "#3B82C4",
            icon = "star",
            fontStyle = "italic",
            fontColor = "#C9A227"
        )

        assertTrue(details())
        // 编辑弹窗一次提交全部属性，只通知一次重建
        assertEquals(1, notified)
        assertFalse(details())
        assertEquals(1, notified)

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        val restoredFolder = restored.folders().single()
        assertEquals("After", restoredFolder.name)
        assertEquals("#3B82C4", restoredFolder.color)
        assertEquals("star", restoredFolder.icon)
        assertEquals("italic", restoredFolder.fontStyle)
        assertEquals("#C9A227", restoredFolder.fontColor)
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

    fun testMoveItemsMovesSelectionAcrossFoldersInOrder() {
        val service = LuckyFavoritesService(project)
        val source = service.createFolder("Source")!!
        val target = service.createFolder("Target")!!
        val first = item("first")
        val second = item("second")
        service.addItem(source.id, first)
        service.addItem(source.id, second)
        service.addItem(target.id, item("existing"))
        var notified = 0
        service.addListener { notified++ }

        assertTrue(
            service.moveItems(
                listOf(
                    FavoriteItemRef(source.id, first.key),
                    FavoriteItemRef(source.id, second.key)
                ),
                target.id
            )
        )

        // 多选拖动整批一次写入，保持拖动顺序并只通知一次
        assertEquals(1, notified)
        assertTrue(service.folder(source.id)!!.items.isEmpty())
        assertEquals(
            listOf("existing", "first", "second"),
            service.folder(target.id)!!.items.map { it.methodName }
        )
    }

    fun testMoveItemsReordersSelectionWithinFolder() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Ordered")!!
        val items = listOf("a", "b", "c", "d").map { item(it) }
        items.forEach { service.addItem(folder.id, it) }

        // 选中前两项拖到 d 的位置：删除后目标下标前移，插入位置要修正偏移
        assertTrue(
            service.moveItems(
                listOf(
                    FavoriteItemRef(folder.id, items[0].key),
                    FavoriteItemRef(folder.id, items[1].key)
                ),
                folder.id,
                index = 3
            )
        )

        assertEquals(
            listOf("c", "a", "b", "d"),
            service.folder(folder.id)!!.items.map { it.methodName }
        )
    }

    fun testMoveItemsSkipsItemAlreadyInTargetFolder() {
        val service = LuckyFavoritesService(project)
        val source = service.createFolder("Source")!!
        val target = service.createFolder("Target")!!
        val shared = item("shared")
        val only = item("only")
        service.addItem(source.id, shared)
        service.addItem(target.id, shared)
        service.addItem(source.id, only)

        assertTrue(
            service.moveItems(
                listOf(FavoriteItemRef(source.id, shared.key), FavoriteItemRef(source.id, only.key)),
                target.id
            )
        )

        // 目标已有同一接口：跳过该项（来源保留），其余项正常移入
        assertEquals(
            listOf("shared", "only"),
            service.folder(target.id)!!.items.map { it.methodName }
        )
        assertEquals(listOf("shared"), service.folder(source.id)!!.items.map { it.methodName })
    }

    fun testMoveItemsFindsItemsInNestedFolders() {
        val service = LuckyFavoritesService(project)
        val root = service.createFolder("Root")!!
        val nested = service.createFolder("Nested", parentId = root.id)!!
        val target = service.createFolder("Target")!!
        val deep = item("deep")
        service.addItem(nested.id, deep)

        assertTrue(service.moveItems(listOf(FavoriteItemRef(nested.id, deep.key)), target.id))

        // 深层子收藏夹内的接口也能被批量删除
        assertTrue(service.folder(nested.id)!!.items.isEmpty())
        assertEquals(listOf("deep"), service.folder(target.id)!!.items.map { it.methodName })
    }

    fun testMoveFoldersMovesSelectionToRootInOrder() {
        val service = LuckyFavoritesService(project)
        val parent = service.createFolder("Parent")!!
        val first = service.createFolder("First", parentId = parent.id)!!
        val second = service.createFolder("Second", parentId = parent.id)!!
        var notified = 0
        service.addListener { notified++ }

        assertTrue(service.moveFolders(listOf(first.id, second.id), null))

        // 多选收藏夹整批移回根级，只通知一次并保持原顺序
        assertEquals(1, notified)
        assertEquals(listOf("Parent", "First", "Second"), service.folders().map { it.name })

        // 移回收纳父级时按传入顺序排列
        assertTrue(service.moveFolders(listOf(second.id, first.id), parent.id))
        assertEquals(listOf(parent.id), service.folders().map { it.id })
        assertEquals(listOf("Second", "First"), service.folder(parent.id)!!.folders.map { it.name })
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

    fun testRemoveItemsRemovesBatchOnceAndSkipsMissing() {
        val service = LuckyFavoritesService(project)
        val first = service.createFolder("First")!!
        val second = service.createFolder("Second")!!
        val a = item("a")
        val b = item("b")
        val c = item("c")
        service.addItem(first.id, a)
        service.addItem(first.id, b)
        service.addItem(second.id, c)
        var notified = 0
        service.addListener { notified++ }

        val removed = service.removeItems(
            listOf(
                FavoriteItemRef(first.id, a.key),
                FavoriteItemRef(first.id, a.key),
                FavoriteItemRef(second.id, c.key),
                FavoriteItemRef(second.id, item("missing").key),
                FavoriteItemRef("missing-folder", b.key)
            )
        )

        // 跨收藏夹批量移除：重复引用与不存在的目标自动跳过，整批一次写回、只通知一次
        assertEquals(2, removed)
        assertEquals(1, notified)
        assertEquals(listOf("b"), service.folder(first.id)!!.items.map { it.methodName })
        assertTrue(service.folder(second.id)!!.items.isEmpty())

        // 没有实际移除时不通知
        assertEquals(0, service.removeItems(listOf(FavoriteItemRef(first.id, a.key))))
        assertEquals(1, notified)
        assertEquals(0, service.removeItems(emptyList()))
    }

    fun testDeleteFoldersDeletesBatchOnceAndSkipsMissing() {
        val service = LuckyFavoritesService(project)
        val first = service.createFolder("First")!!
        val child = service.createFolder("Child", parentId = first.id)!!
        val second = service.createFolder("Second")!!
        val third = service.createFolder("Third")!!
        var notified = 0
        service.addListener { notified++ }

        val deleted = service.deleteFolders(listOf(second.id, "missing", first.id, child.id))

        // 父收藏夹删除后子收藏夹随之消失，重复/不存在的 id 跳过；整批只通知一次
        assertEquals(2, deleted)
        assertEquals(1, notified)
        assertEquals(listOf(third.id), service.folders().map { it.id })
        assertNull(service.folder(child.id))
        assertEquals(0, service.deleteFolders(listOf("missing")))
        assertEquals(1, notified)
    }

    fun testComponentFavoritePersistsAndDedupes() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Components")!!
        val component = LuckyFavoriteItem(
            className = "demo.UserComponent",
            methodName = "",
            parameterTypes = emptyList(),
            componentTitle = "UserComponent",
            path = "http://localhost:8080/users",
            kind = LuckyFavoriteItem.KIND_COMPONENT,
            addedAt = 2
        )

        assertTrue(service.addItem(folder.id, component))
        assertFalse(service.addItem(folder.id, component))
        // 组件与同类的接口方法使用不同的去重键，可以同时收藏
        val method = item("getUser")
        assertTrue(service.addItem(folder.id, method))
        assertEquals("component:demo.UserComponent", component.key)
        assertNotSame(component.key, method.key)

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        val restoredItems = restored.folders().single().items
        assertEquals(2, restoredItems.size)
        val restoredComponent = restoredItems.single { it.isComponent }
        assertEquals("demo.UserComponent", restoredComponent.className)
        assertEquals("UserComponent", restoredComponent.componentTitle)
        assertEquals("http://localhost:8080/users", restoredComponent.path)
        assertTrue(restoredComponent.methodName.isEmpty())
        // 旧版本记录没有 kind 字段，仍按接口方法读取
        assertFalse(restoredItems.single { !it.isComponent }.isComponent)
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

    fun testBeanFavoriteKeyDiffersFromProxyAndPersists() {
        val service = LuckyFavoritesService(project)
        val folder = service.createFolder("Beans")!!
        val proxy = item("getUser")
        val bean = item("getUser").copy(beanName = "queueHandler")
        // beanName 参与去重键：同一方法的 proxy 与 bean 收藏可同时存在
        assertEquals("queueHandler@demo.Api#getUser(java.lang.String)", bean.key)
        assertEquals("component:demo.UserComponent@queueHandler", bean.copy(
            className = "demo.UserComponent",
            methodName = "",
            parameterTypes = emptyList(),
            kind = LuckyFavoriteItem.KIND_COMPONENT
        ).key)

        assertTrue(service.addItem(folder.id, proxy))
        assertTrue(service.addItem(folder.id, bean))
        assertFalse(service.addItem(folder.id, bean))

        val element = XmlSerializer.serialize(service.getState())
        val loaded = XmlSerializer.deserialize(element, LuckyFavoritesService.State::class.java)
        val restored = LuckyFavoritesService(project)
        restored.loadState(loaded)

        val items = restored.folders().single().items
        assertEquals(2, items.size)
        assertEquals("queueHandler", items.single { it.beanName != null }.beanName)
        // 旧版本收藏没有 beanName 字段，读取后为 null 按代理打开
        assertNull(items.single { it.beanName == null }.beanName)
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
