package com.luckyframework.idea.favorites

import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.luckyframework.idea.debug.history.DebugCallTag
import com.luckyframework.idea.navigator.NavigatorFixtureTestCase

/**
 * [LuckyFavoritesPanel] 的渲染与定位：收藏夹/接口来自项目级服务，
 * 新增收藏后能定位到对应收藏项。
 */
class LuckyFavoritesPanelTest : NavigatorFixtureTestCase() {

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

    fun testNewFolderDialogDefaultsToPlainFolder() {
        val dialog = FavoriteFolderDialog(project)
        try {
            assertEquals("", dialog.folderName)
            assertNull(dialog.iconColorValue)
            assertNull(dialog.iconValue)
            assertNull(dialog.fontColorValue)
            // 默认加粗不写 XML，与旧收藏夹的默认样式语义一致
            assertNull(dialog.fontStyleValue)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    fun testEditFolderDialogPrefillsExistingValues() {
        val folder = LuckyFavoriteFolder(
            id = "folder-1",
            name = "Existing",
            color = "#3B82C4",
            icon = "star",
            fontColor = "#C9A227",
            fontStyle = "italic,underline"
        )
        val dialog = FavoriteFolderDialog(project, folder)
        try {
            assertEquals("Existing", dialog.folderName)
            assertEquals("#3B82C4", dialog.iconColorValue)
            assertEquals("star", dialog.iconValue)
            assertEquals("#C9A227", dialog.fontColorValue)
            assertEquals("italic,underline", dialog.fontStyleValue)
        } finally {
            Disposer.dispose(dialog.disposable)
        }
    }

    fun testFolderChooserBuildsCascadingMenus() {
        val child = LuckyFavoriteFolder(id = "child", name = "Child")
        val root = LuckyFavoriteFolder(id = "root", name = "Root", folders = listOf(child))
        val group = DefaultActionGroup()
        val chosen = ArrayList<String>()

        val choices = addFolderChooser(group, listOf(root), { true }) { chosen += it.id }

        // 根级收藏夹作为级联子菜单，子菜单第一项选择自身
        assertEquals(2, choices)
        val submenu = group.getChildren(null).single() as DefaultActionGroup
        assertTrue(submenu.isPopup)
        assertEquals("Root", submenu.templatePresentation.text)
        assertEquals(
            listOf("Root", "Child"),
            submenu.getChildren(null).map { it.templatePresentation.text }
        )

        // 排除的收藏夹连同子树一起隐藏（移动时排除自身与后代）
        val excludedGroup = DefaultActionGroup()
        assertEquals(
            0,
            addFolderChooser(excludedGroup, listOf(root), { true }, { it.id == "root" }) {}
        )
        assertTrue(excludedGroup.getChildren(null).isEmpty())
    }

    fun testComponentFavoriteIsRenderedAndRevealed() {
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Components")!!
        val component = componentItem()
        service.addItem(folder.id, component)
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 组件收藏展示组件名，定位按组件 key 选中
            assertEquals(listOf("UserComponent"), panel.itemNamesForTest("Components"))
            panel.revealItem(folder.id, component.key)
            assertEquals(component, panel.selectedFavorite())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testComponentRowIsExpandable() {
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Components")!!
        service.addItem(folder.id, componentItem())
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 组件收藏带方法加载占位子节点，行首才会出现展开箭头
            assertTrue(panel.componentRowIsExpandableForTest("Components"))
            // 接口收藏不展开
            val apiFolder = service.createFolder("APIs")!!
            service.addItem(apiFolder.id, favoriteItem())
            assertFalse(panel.componentRowIsExpandableForTest("APIs"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testComponentDetailsComeFromNavigatorModel() {
        addClass(
            "LayoutComponent",
            """
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent;
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponentType;
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

/** Layout component. */
@LuckyComponent(type = LuckyComponentType.API)
@HttpRequest("http://localhost:8080")
public interface LayoutComponent {

    /** Get a layout. */
    @Get("/layouts/{id}")
    String layout(String id);
}
"""
        )

        val details = ReadAction.compute<FavoriteComponentDetails?, RuntimeException> {
            resolveFavoriteComponent(project, "demo.LayoutComponent")
        }

        // 组件行与导航栏同源：baseUrl 富文本与类注释
        val component = details!!.component
        assertEquals("LayoutComponent", component.title)
        assertEquals("http://localhost:8080", component.baseUrl?.text)
        assertEquals("Layout component.", component.comment?.text)

        // 方法行同样复用导航节点：HTTP 方法、路径富文本与注释
        val method = details.methods.single()
        assertEquals("layout", method.api.name)
        assertEquals("GET", method.api.httpMethod)
        assertEquals("/layouts/{id}", method.api.path?.text)
        assertEquals("Get a layout.", method.api.comment?.text)
        assertNull(method.api.declaredIn)
        // 测试夹具没有真实 JDK，参数类型只校验个数，不固定全限定名
        assertEquals(1, method.parameterTypes.size)
    }

    fun testSearchFiltersFoldersAndItems() {
        val service = LuckyFavoritesService.getInstance(project)
        val backend = service.createFolder("Backend", "#D1453B", icon = "star")!!
        val misc = service.createFolder("Misc")!!
        service.addItem(backend.id, favoriteItem())
        service.addItem(
            backend.id,
            favoriteItem().copy(
                methodName = "deleteUser",
                path = "/users/delete",
                tag = DebugCallTag("Slow", "#C9A227")
            )
        )
        service.addItem(misc.id, favoriteItem().copy(methodName = "ping", path = "/ping"))
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 文件夹名命中：展示整个收藏夹的全部接口
            panel.searchForTest("backend")
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("getUser", "deleteUser"), panel.itemNamesForTest("Backend"))

            // 名称匹配大小写不敏感
            panel.searchForTest("MISC")
            assertEquals(listOf("Misc"), panel.folderNamesForTest())

            // 收藏夹颜色名与图标名命中
            panel.searchForTest("red")
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            panel.searchForTest("star")
            assertEquals(listOf("Backend"), panel.folderNamesForTest())

            // 接口名命中：只保留命中的接口，并保留祖先收藏夹
            panel.searchForTest("DELETEUSER")
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))

            // 标签文案命中
            panel.searchForTest("slow")
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))

            // 清空搜索后恢复全部
            panel.searchForTest("")
            assertEquals(listOf("Backend", "Misc"), panel.folderNamesForTest())
            assertEquals(listOf("getUser", "deleteUser"), panel.itemNamesForTest("Backend"))
            assertEquals(listOf("ping"), panel.itemNamesForTest("Misc"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testRevealItemClearsActiveSearch() {
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Backend")!!
        val item = favoriteItem()
        service.addItem(folder.id, item)
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            panel.searchForTest("no-such-favorite")
            assertEquals("no-such-favorite", panel.queryForTest())

            // 新增/移动后定位会清掉搜索词，目标行不会被过滤隐藏
            panel.revealItem(folder.id, item.key)
            assertEquals("", panel.queryForTest())
            assertEquals(item, panel.selectedFavorite())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testSearchMatchesCommentsAndNestedComponentMethods() {
        addClass(
            "SearchComponent",
            """
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent;
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponentType;
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

/** Handles search requests. */
@LuckyComponent(type = LuckyComponentType.API)
@HttpRequest("http://localhost:8080")
public interface SearchComponent {

    /** Fetch matched items. */
    @Get("/search")
    String fetchItems();
}
"""
        )
        val details = ReadAction.compute<FavoriteComponentDetails?, RuntimeException> {
            resolveFavoriteComponent(project, "demo.SearchComponent")
        }!!

        val methodFavorite = LuckyFavoriteItem(
            className = "demo.SearchComponent",
            methodName = "fetchItems",
            parameterTypes = emptyList()
        )
        // 方法注释、组件注释与组件名都参与命中
        assertTrue(FavoriteSearch.matchesItem(methodFavorite, details, "matched items"))
        assertTrue(FavoriteSearch.matchesItem(methodFavorite, details, "search requests"))
        assertTrue(FavoriteSearch.matchesItem(methodFavorite, details, "searchcomponent"))
        assertFalse(FavoriteSearch.matchesItem(methodFavorite, details, "missing"))

        // 组件收藏还匹配内部接口名与注释（与导航栏一致）
        val componentFavorite = LuckyFavoriteItem(
            className = "demo.SearchComponent",
            methodName = "",
            parameterTypes = emptyList(),
            kind = LuckyFavoriteItem.KIND_COMPONENT
        )
        assertTrue(FavoriteSearch.matchesItem(componentFavorite, details, "fetchItems"))
        assertTrue(FavoriteSearch.matchesItem(componentFavorite, details, "matched items"))

        // 组件行因内部方法命中而自动展开
        assertTrue(FavoriteSearch.matchesComponentMethod(details, "fetchitems"))
        assertTrue(FavoriteSearch.matchesComponentMethod(details, "matched items"))
        assertFalse(FavoriteSearch.matchesComponentMethod(details, "missing"))
        assertFalse(FavoriteSearch.matchesComponentMethod(null, "fetchitems"))

        // 文件夹匹配颜色名/色值与图标名/标识
        val folder = LuckyFavoriteFolder(
            id = "folder",
            name = "Backend",
            color = "#D1453B",
            icon = "database"
        )
        assertTrue(FavoriteSearch.matchesFolder(folder, "back"))
        assertTrue(FavoriteSearch.matchesFolder(folder, "red"))
        assertTrue(FavoriteSearch.matchesFolder(folder, "D1453B"))
        assertTrue(FavoriteSearch.matchesFolder(folder, "database"))
        assertFalse(FavoriteSearch.matchesFolder(folder, "star"))

        // 多级搜索：收藏项与组件方法需同时命中全部条件
        assertTrue(
            FavoriteSearch.matchesItem(methodFavorite, details, listOf("matched items", "fetchitems"))
        )
        assertFalse(
            FavoriteSearch.matchesItem(methodFavorite, details, listOf("matched items", "missing"))
        )
        // 空条件列表不限制任何收藏项
        assertTrue(FavoriteSearch.matchesItem(methodFavorite, details, emptyList()))
        assertTrue(FavoriteSearch.matchesComponentMethod(details, listOf("fetch", "matched items")))
        assertFalse(FavoriteSearch.matchesComponentMethod(details, listOf("fetch", "missing")))
        assertTrue(FavoriteSearch.matchesFolder(folder, listOf("back", "database")))
        assertFalse(FavoriteSearch.matchesFolder(folder, listOf("back", "star")))

        // 祖先收藏夹命中的条件被消费，剩余条件继续向下传递
        assertEquals(
            listOf("delete"),
            FavoriteSearch.remainingConditions(
                listOf("backend", "delete"),
                FavoriteSearch.folderTexts(LuckyFavoriteFolder(id = "f", name = "Backend"))
            )
        )
        assertTrue(
            FavoriteSearch.remainingConditions(
                listOf("backend", " "),
                FavoriteSearch.folderTexts(LuckyFavoriteFolder(id = "f", name = "Backend"))
            ).isEmpty()
        )
    }

    fun testSearchStartsCollapsedAsIcon() {
        val service = LuckyFavoritesService.getInstance(project)
        service.createFolder("Backend")
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 默认只显示放大镜图标；点击后才展开输入框
            assertFalse(panel.searchExpandedForTest())
            panel.expandSearchForTest()
            assertTrue(panel.searchExpandedForTest())

            // 展开后输入照常过滤，清空后恢复全部
            panel.searchForTest("back")
            assertEquals("back", panel.queryForTest())
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            panel.searchForTest("")
            assertEquals("", panel.queryForTest())
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testToolbarDeleteEnableFollowsSelection() {
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Backend")!!
        val item = favoriteItem()
        service.addItem(folder.id, item)
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 没有选中任何行时 - 不可用，+ 落在根级
            assertFalse(panel.deleteEnabledForTest())
            assertEquals("Delete Folder or Remove Favorite", panel.deleteTooltipForTest())
            assertNull(panel.newFolderParentNameForTest())

            // 选中收藏夹：+ 建子收藏夹，- 可删除该收藏夹
            panel.revealItem(folder.id, null)
            assertTrue(panel.deleteEnabledForTest())
            assertEquals("Delete Folder", panel.deleteTooltipForTest())
            assertEquals("Backend", panel.newFolderParentNameForTest())

            // 选中接口：+ 回到根级，- 可移除该接口
            panel.revealItem(folder.id, item.key)
            assertTrue(panel.deleteEnabledForTest())
            assertEquals("Remove API", panel.deleteTooltipForTest())
            assertNull(panel.newFolderParentNameForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testMultiSelectItemsRemoveBatchOnce() {
        val service = LuckyFavoritesService.getInstance(project)
        val folderA = service.createFolder("Backend")!!
        val folderB = service.createFolder("Frontend")!!
        val first = favoriteItem()
        val second = favoriteItem().copy(methodName = "listUsers", path = "/users")
        val third = favoriteItem().copy(methodName = "ping", path = "/ping")
        service.addItem(folderA.id, first)
        service.addItem(folderA.id, second)
        service.addItem(folderB.id, third)
        val panel = LuckyFavoritesPanel(project, {}, {})
        var notified = 0
        val listener: () -> Unit = { notified++ }
        service.addListener(listener)

        try {
            assertTrue(
                panel.selectByKeysForTest(
                    listOf(
                        "item:${folderA.id}:${first.key}",
                        "item:${folderA.id}:${second.key}",
                        "item:${folderB.id}:${third.key}"
                    )
                )
            )
            assertTrue(panel.deleteEnabledForTest())
            assertEquals(3, panel.removableCountForTest())
            assertEquals("Remove 3 Favorites", panel.deleteTooltipForTest())

            panel.deleteSelectionForTest()

            // 跨收藏夹多选移除整批一次写回、只通知一次；收藏夹本身保留
            assertEquals(1, notified)
            assertEquals(emptyList<String>(), panel.itemNamesForTest("Backend"))
            assertEquals(emptyList<String>(), panel.itemNamesForTest("Frontend"))
            assertNotNull(service.folder(folderA.id))
            assertNotNull(service.folder(folderB.id))
        } finally {
            service.removeListener(listener)
            Disposer.dispose(panel)
        }
    }

    fun testMultiSelectFoldersDeleteInOneBatch() {
        val service = LuckyFavoritesService.getInstance(project)
        val lenovo = service.createFolder("Lenovo")!!
        val mock = service.createFolder("Mock")!!
        val child = service.createFolder("UApi", parentId = mock.id)!!
        service.addItem(child.id, favoriteItem())
        val panel = LuckyFavoritesPanel(project, {}, {})
        var notified = 0
        val listener: () -> Unit = { notified++ }
        service.addListener(listener)

        try {
            // 同时选中父收藏夹与其子收藏夹：子收藏夹随父一起删除，不重复计数
            assertTrue(
                panel.selectByKeysForTest(
                    listOf("folder:${lenovo.id}", "folder:${mock.id}", "folder:${child.id}")
                )
            )
            assertEquals(2, panel.removableCountForTest())
            assertEquals("Delete 2 Folders", panel.deleteTooltipForTest())

            panel.deleteSelectionForTest()

            assertEquals(1, notified)
            assertTrue(service.folders().isEmpty())
            assertNull(service.folder(child.id))
        } finally {
            service.removeListener(listener)
            Disposer.dispose(panel)
        }
    }

    fun testMultiSelectDeleteFoldersAndItemsRequiresConfirm() {
        val service = LuckyFavoritesService.getInstance(project)
        val mock = service.createFolder("Mock")!!
        val child = service.createFolder("UApi", parentId = mock.id)!!
        service.addItem(mock.id, favoriteItem())
        service.addItem(child.id, favoriteItem().copy(methodName = "weather", path = "/weather"))
        val keep = service.createFolder("Keep")!!
        val remove = favoriteItem().copy(methodName = "removeMe", path = "/remove")
        val stay = favoriteItem().copy(methodName = "stay", path = "/stay")
        service.addItem(keep.id, remove)
        service.addItem(keep.id, stay)
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            assertTrue(
                panel.selectByKeysForTest(
                    listOf(
                        "folder:${mock.id}",
                        "folder:${child.id}",
                        "item:${keep.id}:${remove.key}"
                    )
                )
            )
            assertEquals(2, panel.removableCountForTest())
            assertEquals("Delete 1 Folder and Remove 1 Favorite", panel.deleteTooltipForTest())

            var promptTitle: String? = null
            var promptMessage: String? = null
            panel.deleteSelectionForTest(confirm = false) { message, title ->
                promptMessage = message
                promptTitle = title
            }
            assertEquals("Delete Favorites", promptTitle)
            assertTrue(promptMessage!!.startsWith("Delete folder \"Mock\""))
            assertTrue(promptMessage!!.contains("1 favorite(s) from other folders"))
            // 取消确认时什么都不改
            assertNotNull(service.folder(mock.id))
            assertTrue(service.folder(keep.id)!!.items.any { it.key == remove.key })

            panel.deleteSelectionForTest(confirm = true)

            // 父收藏夹连同子收藏夹一起删除，另一收藏夹中选中的收藏项单独移除
            assertNull(service.folder(mock.id))
            assertNull(service.folder(child.id))
            assertEquals(listOf(stay.key), service.folder(keep.id)!!.items.map { it.key })
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testAddItemsAddsBatchOnceAndSkipsDuplicates() {
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Batch")!!
        val api = favoriteItem()
        val secondApi = api.copy(methodName = "listUsers", path = "/users")
        val component = componentItem()
        var notifications = 0
        val listener: () -> Unit = { notifications++ }
        service.addListener(listener)

        try {
            // 批内重复 + 收藏夹已存在项只保留一份，整批只通知一次
            service.addItem(folder.id, api)
            notifications = 0
            val added = service.addItems(folder.id, listOf(api, secondApi, secondApi.copy(), component))

            assertEquals(2, added)
            assertEquals(1, notifications)
            assertEquals(
                listOf(api.key, secondApi.key, component.key),
                service.folder(folder.id)!!.items.map { it.key }
            )

            // 全部已存在时不新增也不通知
            assertEquals(0, service.addItems(folder.id, listOf(api, secondApi)))
            assertEquals(1, notifications)
            // 不存在的收藏夹返回 0
            assertEquals(0, service.addItems("missing", listOf(component)))
        } finally {
            service.removeListener(listener)
        }
    }

    fun testMultiLevelSearchNarrowsPreviousResults() {
        val service = LuckyFavoritesService.getInstance(project)
        val backend = service.createFolder("Backend", "#D1453B", icon = "star")!!
        val misc = service.createFolder("Misc")!!
        service.addItem(backend.id, favoriteItem())
        service.addItem(
            backend.id,
            favoriteItem().copy(
                methodName = "deleteUser",
                path = "/users/delete",
                tag = DebugCallTag("Slow", "#C9A227")
            )
        )
        service.addItem(misc.id, favoriteItem().copy(methodName = "ping", path = "/ping"))
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 第一级：收藏夹名命中，展示整棵收藏夹
            panel.searchForTest("backend")
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("getUser", "deleteUser"), panel.itemNamesForTest("Backend"))

            // 回车固化：搜索词变成胶囊，输入区清空，结果保持不变
            panel.commitSearchForTest()
            assertEquals("", panel.queryForTest())
            assertEquals(listOf("backend"), panel.searchConditionsForTest())
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("getUser", "deleteUser"), panel.itemNamesForTest("Backend"))

            // 第二级：在上一级结果中继续搜索，只保留同时满足两个条件的收藏项
            panel.searchForTest("delete")
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))
            panel.commitSearchForTest()
            assertEquals(listOf("backend", "delete"), panel.searchConditionsForTest())
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))

            // 第三级：按标签继续收窄；不相交的条件得到空结果
            panel.searchForTest("slow")
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))
            panel.commitSearchForTest()
            assertEquals(listOf("backend", "delete", "slow"), panel.searchConditionsForTest())
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))
            panel.searchForTest("getuser")
            assertTrue(panel.folderNamesForTest().isEmpty())

            // 移除第一级条件后，剩余条件与输入框搜索词重新组合过滤
            panel.removeSearchConditionForTest(0)
            assertEquals(listOf("delete", "slow"), panel.searchConditionsForTest())
            assertTrue(panel.folderNamesForTest().isEmpty())
            panel.searchForTest("")
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))

            // 继续移除条件：只剩标签条件时仍能命中 deleteUser
            panel.removeSearchConditionForTest(0)
            assertEquals(listOf("slow"), panel.searchConditionsForTest())
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testRevealItemClearsCommittedSearchConditions() {
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Backend")!!
        val item = favoriteItem()
        service.addItem(folder.id, item)
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            panel.searchForTest("backend")
            panel.commitSearchForTest()
            panel.searchForTest("getuser")
            panel.commitSearchForTest()
            assertEquals(listOf("backend", "getuser"), panel.searchConditionsForTest())

            // 新增/移动后定位会清掉已固化条件与搜索词，目标行不会被过滤隐藏
            panel.revealItem(folder.id, item.key)
            assertTrue(panel.searchConditionsForTest().isEmpty())
            assertEquals("", panel.queryForTest())
            assertEquals(item, panel.selectedFavorite())
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("getUser"), panel.itemNamesForTest("Backend"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testFolderFilterMatchesByColorAndIcon() {
        fun folder(color: String? = null, icon: String? = null) =
            LuckyFavoriteFolder(id = "f", name = "Folder", color = color, icon = icon)

        // 空过滤不限制任何收藏夹
        assertFalse(FavoriteFolderFilter.EMPTY.isActive)
        assertTrue(FavoriteFolderFilter.EMPTY.matches(folder()))
        assertTrue(FavoriteFolderFilter.EMPTY.matches(folder("#D1453B", "grid")))

        // 颜色键规范化：大小写、有无 # 统一为大写 #RRGGBB；未设置或非法值归为默认色
        assertEquals(FavoriteFolderFilter.DEFAULT_COLOR, FavoriteFolderFilter.colorKeyOf(null))
        assertEquals(FavoriteFolderFilter.DEFAULT_COLOR, FavoriteFolderFilter.colorKeyOf(" "))
        assertEquals(FavoriteFolderFilter.DEFAULT_COLOR, FavoriteFolderFilter.colorKeyOf("default"))
        assertEquals("#D1453B", FavoriteFolderFilter.colorKeyOf("#d1453b"))
        assertEquals("#D1453B", FavoriteFolderFilter.colorKeyOf("d1453b"))
        assertEquals(FavoriteFolderFilter.DEFAULT_COLOR, FavoriteFolderFilter.colorKeyOf("#xyzxyz"))
        assertEquals(FavoriteFolderFilter.DEFAULT_COLOR, FavoriteFolderFilter.colorKeyOf("#12345"))

        // 默认色与默认文件夹图标
        val plainFilter = FavoriteFolderFilter(
            colors = setOf(FavoriteFolderFilter.DEFAULT_COLOR),
            icons = setOf(FavoriteFolderIcons.DEFAULT)
        )
        assertTrue(plainFilter.isActive)
        assertTrue(plainFilter.matches(folder()))
        assertFalse(plainFilter.matches(folder("#D1453B")))
        assertFalse(plainFilter.matches(folder(icon = "grid")))

        // 颜色多选为 OR，图标多选为 OR，颜色与图标之间为 AND
        val byColor = FavoriteFolderFilter.EMPTY.toggleColor("#d1453b").toggleColor("#2A9D8F")
        assertEquals(setOf("#D1453B", "#2A9D8F"), byColor.colors)
        assertTrue(byColor.matches(folder("#D1453B")))
        assertTrue(byColor.matches(folder("#2A9D8F")))
        assertFalse(byColor.matches(folder("#7C5CBF")))

        val byIcon = FavoriteFolderFilter.EMPTY.toggleIcon("grid").toggleIcon(null)
        assertEquals(setOf("grid", "folder"), byIcon.icons)
        assertTrue(byIcon.matches(folder(icon = "grid")))
        assertTrue(byIcon.matches(folder()))
        assertFalse(byIcon.matches(folder(icon = "layers")))

        val combined = byColor.toggleIcon("grid")
        assertTrue(combined.matches(folder("#2A9D8F", "grid")))
        assertFalse(combined.matches(folder("#D1453B", "folder")))
        assertFalse(combined.matches(folder("#7C5CBF", "grid")))

        // toggle 已选中的条件会移除；非法图标同样归一化为默认文件夹图标
        assertEquals(setOf("#2A9D8F"), byColor.toggleColor("#D1453B").colors)
        assertTrue(FavoriteFolderFilter.EMPTY.toggleIcon("no-such-icon").selectsIcon("folder"))
    }

    fun testFolderFilterOptionsCollectUsedAndCustomValues() {
        val folders = listOf(
            LuckyFavoriteFolder(
                id = "1",
                name = "Red",
                color = "#d1453b",
                icon = "star",
                folders = listOf(
                    LuckyFavoriteFolder(id = "2", name = "Custom", color = "#123456", icon = "grid")
                )
            ),
            LuckyFavoriteFolder(id = "3", name = "Plain")
        )

        val colors = FavoriteFolderFilterOptions.colors(folders)
        // 只列出列表中实际使用的颜色：默认色、预设红色与自定义色
        assertEquals(
            listOf(FavoriteFolderFilter.DEFAULT_COLOR, "#D1453B", "#123456"),
            colors.map { it.key }
        )
        assertNull(colors.first().colorHex)
        assertEquals("Default", colors.first().label)
        assertEquals("Red", colors[1].label)
        assertEquals("#123456", colors[2].label)
        // 没有收藏夹使用的预设色不出现
        assertTrue(colors.none { it.key == "#2A9D8F" })
        assertEquals(
            listOf("#D1453B"),
            FavoriteFolderFilterOptions.colors(
                listOf(LuckyFavoriteFolder(id = "1", name = "Red", color = "#d1453b"))
            ).map { it.key }
        )

        // 图标只列出实际使用的项，顺序与图标选择面板一致
        val icons = FavoriteFolderFilterOptions.icons(folders)
        assertEquals(listOf("folder", "star", "grid"), icons.map { it.id })
        assertEquals("Star", icons[1].label)
        assertEquals(
            listOf("folder"),
            FavoriteFolderFilterOptions.icons(
                listOf(LuckyFavoriteFolder(id = "3", name = "Plain"))
            ).map { it.id }
        )
    }

    fun testFolderFilterByColorAndIcon() {
        val service = LuckyFavoritesService.getInstance(project)
        val lenovo = service.createFolder("Lenovo", "#D1453B")!!
        val mock = service.createFolder("Mock", "#2A9D8F", icon = "grid")!!
        val uapi = service.createFolder("UApi", "#7C5CBF", icon = "layers")!!
        val plain = service.createFolder("Plain")!!
        service.addItem(lenovo.id, favoriteItem())
        service.addItem(
            mock.id,
            favoriteItem().copy(methodName = "ping", path = "/ping")
        )
        service.addItem(
            uapi.id,
            favoriteItem().copy(methodName = "deleteUser", path = "/users/delete")
        )
        service.addItem(
            plain.id,
            favoriteItem().copy(methodName = "index", path = "/index")
        )
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            assertEquals(listOf("Lenovo", "Mock", "UApi", "Plain"), panel.folderNamesForTest())
            assertFalse(panel.folderFilterActiveForTest())
            assertEquals("Filter Folders by Color and Icon", panel.folderFilterTooltipForTest())

            // 按颜色过滤：只保留命中颜色的收藏夹及其收藏项
            panel.toggleFolderFilterColorForTest("#D1453B")
            assertTrue(panel.folderFilterActiveForTest())
            assertEquals("Filter Folders (Active)", panel.folderFilterTooltipForTest())
            assertEquals(listOf("Lenovo"), panel.folderNamesForTest())
            assertEquals(listOf("getUser"), panel.itemNamesForTest("Lenovo"))

            // 颜色多选为 OR：再选 teal 后两个收藏夹都可见，各自的收藏项不串
            panel.toggleFolderFilterColorForTest("#2A9D8F")
            assertEquals(listOf("Lenovo", "Mock"), panel.folderNamesForTest())
            assertEquals(listOf("getUser"), panel.itemNamesForTest("Lenovo"))
            assertEquals(listOf("ping"), panel.itemNamesForTest("Mock"))

            // 再次点击已选颜色取消该条件
            panel.toggleFolderFilterColorForTest("#D1453B")
            assertEquals(listOf("Mock"), panel.folderNamesForTest())

            // 清空过滤恢复全部收藏夹
            panel.clearFolderFilterForTest()
            assertEquals(listOf("Lenovo", "Mock", "UApi", "Plain"), panel.folderNamesForTest())
            assertFalse(panel.folderFilterActiveForTest())

            // 按图标过滤：默认图标与自定义图标各自匹配
            panel.toggleFolderFilterIconForTest("grid")
            assertEquals(listOf("Mock"), panel.folderNamesForTest())
            panel.toggleFolderFilterIconForTest(null)
            assertEquals(listOf("Lenovo", "Mock", "Plain"), panel.folderNamesForTest())

            // 颜色与图标同时选择时为 AND 关系：没有同时满足红色的 grid 图标
            panel.clearFolderFilterForTest()
            panel.toggleFolderFilterColorForTest("#D1453B")
            panel.toggleFolderFilterIconForTest("grid")
            assertTrue(panel.folderNamesForTest().isEmpty())

            // 默认色（未设置颜色）同样可作为过滤条件
            panel.clearFolderFilterForTest()
            panel.toggleFolderFilterColorForTest(null)
            assertEquals(listOf("Plain"), panel.folderNamesForTest())

            panel.clearFolderFilterForTest()
            assertEquals(listOf("Lenovo", "Mock", "UApi", "Plain"), panel.folderNamesForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testFolderFilterKeepsMismatchedAncestorAsPathOnly() {
        val service = LuckyFavoritesService.getInstance(project)
        val root = service.createFolder("Root", "#D1453B")!!
        val child = service.createFolder("Child", "#2A9D8F", parentId = root.id, icon = "grid")!!
        service.createFolder("Empty", "#D1453B")
        service.addItem(root.id, favoriteItem())
        service.addItem(child.id, favoriteItem().copy(methodName = "ping", path = "/ping"))
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 子收藏夹命中过滤时保留未命中的父收藏夹作为路径节点，但不展示父收藏夹的收藏项
            panel.toggleFolderFilterColorForTest("#2A9D8F")
            assertEquals(listOf("Root"), panel.folderNamesForTest())
            assertEquals(listOf("Child"), panel.subfolderNamesForTest("Root"))
            assertTrue(panel.itemNamesForTest("Root").isEmpty())
            assertEquals(listOf("ping"), panel.itemNamesForTest("Child"))

            // 自身命中的收藏夹即使为空也保留；未命中的子收藏夹被隐藏
            panel.clearFolderFilterForTest()
            assertEquals(listOf("Root", "Empty"), panel.folderNamesForTest())
            panel.toggleFolderFilterColorForTest("#D1453B")
            assertEquals(listOf("Root", "Empty"), panel.folderNamesForTest())
            assertTrue(panel.subfolderNamesForTest("Root").isEmpty())
            assertEquals(listOf("getUser"), panel.itemNamesForTest("Root"))
            assertTrue(panel.itemNamesForTest("Empty").isEmpty())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testFolderFilterCombinesWithSearch() {
        val service = LuckyFavoritesService.getInstance(project)
        val backend = service.createFolder("Backend", "#D1453B", icon = "star")!!
        val misc = service.createFolder("Misc", "#2A9D8F", icon = "database")!!
        service.addItem(backend.id, favoriteItem())
        service.addItem(
            backend.id,
            favoriteItem().copy(methodName = "deleteUser", path = "/users/delete")
        )
        service.addItem(misc.id, favoriteItem().copy(methodName = "ping", path = "/ping"))
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 过滤 + 搜索为 AND：过滤红后搜索接口名只保留同时满足的接口
            panel.toggleFolderFilterColorForTest("#D1453B")
            panel.searchForTest("delete")
            assertEquals(listOf("Backend"), panel.folderNamesForTest())
            assertEquals(listOf("deleteUser"), panel.itemNamesForTest("Backend"))

            // 搜索命中收藏夹但收藏夹不满足过滤条件时不展示
            panel.searchForTest("misc")
            assertTrue(panel.folderNamesForTest().isEmpty())

            // 搜索命中收藏夹且过滤命中也满足时正常展示
            panel.clearFolderFilterForTest()
            panel.searchForTest("misc")
            assertEquals(listOf("Misc"), panel.folderNamesForTest())
            panel.toggleFolderFilterColorForTest("#2A9D8F")
            assertEquals(listOf("Misc"), panel.folderNamesForTest())

            // 清空搜索保留过滤条件
            panel.searchForTest("")
            assertEquals(listOf("Misc"), panel.folderNamesForTest())
            panel.clearFolderFilterForTest()
            assertEquals(listOf("Backend", "Misc"), panel.folderNamesForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testFolderFilterPopupTogglesOptionsAndClears() {
        val service = LuckyFavoritesService.getInstance(project)
        val lenovo = service.createFolder("Lenovo", "#D1453B")!!
        val mock = service.createFolder("Mock", "#2A9D8F", icon = "grid")!!
        service.addItem(lenovo.id, favoriteItem())
        service.addItem(mock.id, favoriteItem().copy(methodName = "ping", path = "/ping"))
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            val content = panel.filterPopupContentForTest()
            assertNotNull(content.colorButtonForTest("#D1453B"))
            assertNotNull(content.colorButtonForTest("#2A9D8F"))
            // 列表中没有默认色与紫色收藏夹，候选中不出现
            assertNull(content.colorButtonForTest(null))
            assertNull(content.colorButtonForTest("#7C5CBF"))
            assertNotNull(content.iconButtonForTest("folder"))
            assertNotNull(content.iconButtonForTest("grid"))
            // 没有实际使用的图标不出现在候选里
            assertNull(content.iconButtonForTest("layers"))
            assertFalse(content.clearButtonForTest().isEnabled)

            // 点击颜色选项：弹窗内容与收藏树同时更新，Clear Filter 变为可用
            content.colorButtonForTest("#D1453B")!!.doClick()
            assertEquals(setOf("#D1453B"), content.filterForTest().colors)
            assertTrue(content.clearButtonForTest().isEnabled)
            assertEquals(listOf("Lenovo"), panel.folderNamesForTest())
            assertEquals(listOf("Colors: Red"), panel.folderFilterChipTooltipsForTest())
            // 再次点击同一个色块取消选择，颜色胶囊随之消失
            content.colorButtonForTest("#D1453B")!!.doClick()
            assertTrue(content.filterForTest().colors.isEmpty())
            assertFalse(content.clearButtonForTest().isEnabled)
            assertEquals(listOf("Lenovo", "Mock"), panel.folderNamesForTest())
            assertTrue(panel.folderFilterChipTooltipsForTest().isEmpty())

            // 点击图标选项过滤收藏树，输入框出现图标胶囊；Clear Filter 一键恢复
            content.iconButtonForTest("grid")!!.doClick()
            assertEquals(setOf("grid"), content.filterForTest().icons)
            assertEquals(listOf("Mock"), panel.folderNamesForTest())
            assertEquals(listOf("Icons: Grid"), panel.folderFilterChipTooltipsForTest())
            content.clearButtonForTest().doClick()
            assertFalse(content.filterForTest().isActive)
            assertFalse(content.clearButtonForTest().isEnabled)
            assertEquals(listOf("Lenovo", "Mock"), panel.folderNamesForTest())
            assertTrue(panel.folderFilterChipTooltipsForTest().isEmpty())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testRevealItemClearsFolderFilter() {
        val service = LuckyFavoritesService.getInstance(project)
        val red = service.createFolder("Red", "#D1453B")!!
        val item = favoriteItem()
        service.addItem(red.id, item)
        val teal = service.createFolder("Teal", "#2A9D8F")!!
        service.addItem(teal.id, favoriteItem().copy(methodName = "ping", path = "/ping"))
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            panel.toggleFolderFilterColorForTest("#2A9D8F")
            assertEquals(listOf("Teal"), panel.folderNamesForTest())

            // 定位新增/移动的目标行会清空文件夹过滤，目标行不会被隐藏
            panel.revealItem(red.id, item.key)
            assertFalse(panel.folderFilterActiveForTest())
            assertEquals("Filter Folders by Color and Icon", panel.folderFilterTooltipForTest())
            assertTrue(panel.folderFilterChipTooltipsForTest().isEmpty())
            assertEquals(listOf("Red", "Teal"), panel.folderNamesForTest())
            assertEquals(item, panel.selectedFavorite())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testFilterButtonLivesAtTrailingEdgeOfSearchField() {
        val service = LuckyFavoritesService.getInstance(project)
        service.createFolder("Backend", "#D1453B")!!
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            // 过滤按钮不在左侧工具栏，而是位于搜索输入框内部最右侧
            assertFalse(panel.filterButtonInToolbarForTest())
            assertTrue(panel.filterButtonInsideSearchFieldForTest())
            // 搜索框收起时过滤按钮随之隐藏，点击放大镜展开后显示
            assertFalse(panel.searchExpandedForTest())
            assertFalse(panel.filterButtonShownForTest())
            panel.expandSearchForTest()
            assertTrue(panel.searchExpandedForTest())
            assertTrue(panel.filterButtonShownForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testSelectedFilterAppearsAsColorAndIconChipsInSearchField() {
        val service = LuckyFavoritesService.getInstance(project)
        val lenovo = service.createFolder("Lenovo", "#D1453B")!!
        val mock = service.createFolder("Mock", "#2A9D8F", icon = "grid")!!
        service.addItem(lenovo.id, favoriteItem())
        service.addItem(mock.id, favoriteItem().copy(methodName = "ping", path = "/ping"))
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            panel.expandSearchForTest()
            // 未选择过滤条件时输入框内没有过滤胶囊
            assertTrue(panel.folderFilterChipTooltipsForTest().isEmpty())

            // 选择颜色：出现一个颜色胶囊
            panel.toggleFolderFilterColorForTest("#D1453B")
            assertEquals(listOf("Colors: Red"), panel.folderFilterChipTooltipsForTest())
            // 多选颜色合并到同一个颜色胶囊，按选择顺序汇总
            panel.toggleFolderFilterColorForTest("#2A9D8F")
            assertEquals(listOf("Colors: Red, Teal"), panel.folderFilterChipTooltipsForTest())

            // 选择图标：图标单独成一个胶囊，排在颜色胶囊之后
            panel.toggleFolderFilterIconForTest("grid")
            assertEquals(
                listOf("Colors: Red, Teal", "Icons: Grid"),
                panel.folderFilterChipTooltipsForTest()
            )

            // 颜色胶囊的关闭按钮只清空颜色条件，图标条件与胶囊保留
            panel.folderFilterChipClearButtonsForTest()[0].doClick()
            assertTrue(panel.folderFilterForTest().colors.isEmpty())
            assertEquals(setOf("grid"), panel.folderFilterForTest().icons)
            assertEquals(listOf("Icons: Grid"), panel.folderFilterChipTooltipsForTest())
            assertEquals(listOf("Mock"), panel.folderNamesForTest())

            // 关闭图标胶囊清空全部过滤，收藏树恢复完整
            panel.folderFilterChipClearButtonsForTest().single().doClick()
            assertFalse(panel.folderFilterActiveForTest())
            assertTrue(panel.folderFilterChipTooltipsForTest().isEmpty())
            assertEquals(listOf("Lenovo", "Mock"), panel.folderNamesForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testEditingSearchConditionChipRefiltersFavorites() {
        val service = LuckyFavoritesService.getInstance(project)
        val backend = service.createFolder("Backend")!!
        val misc = service.createFolder("Misc")!!
        service.addItem(backend.id, favoriteItem())
        service.addItem(misc.id, favoriteItem().copy(methodName = "ping", path = "/ping"))
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            panel.searchForTest("backend")
            panel.commitSearchForTest()
            assertEquals(listOf("Backend"), panel.folderNamesForTest())

            // 双击条件胶囊原位编辑为新条件并提交，收藏树按新条件重新过滤
            assertTrue(panel.beginSearchConditionEditForTest(0))
            assertTrue(panel.setSearchConditionEditorTextForTest("misc"))
            assertTrue(panel.commitSearchConditionEditForTest())
            assertEquals(listOf("misc"), panel.searchConditionsForTest())
            assertEquals(listOf("Misc"), panel.folderNamesForTest())
            assertEquals(listOf("ping"), panel.itemNamesForTest("Misc"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testCommittedSearchConditionsFoldWhenTooMany() {
        val service = LuckyFavoritesService.getInstance(project)
        service.createFolder("Backend")!!
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            listOf("one", "two", "three", "four", "five").forEach { condition ->
                panel.searchForTest(condition)
                panel.commitSearchForTest()
            }
            assertEquals(
                listOf("one", "two", "three", "four", "five"),
                panel.searchConditionsForTest()
            )
            // 面板尚未布局、宽度未知：保留尾部三条，较早的两条折叠进 +N
            assertEquals(listOf("one", "two"), panel.hiddenSearchConditionsForTest())
            assertEquals(
                listOf("three", "four", "five"),
                panel.visibleSearchConditionsForTest()
            )

            panel.removeSearchConditionForTest(0)
            assertEquals(listOf("two"), panel.hiddenSearchConditionsForTest())
            assertEquals(
                listOf("three", "four", "five"),
                panel.visibleSearchConditionsForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    /**
     * 组件收藏的多个条件必须落在组件行自身或同一个方法上：展开时只保留
     * 同时覆盖剩余条件的方法，组件行自身覆盖全部条件时保留完整清单。
     */
    fun testComponentFavoritePreservesOnlyMethodsMatchingAllConditions() {
        addMockPluginApi("MockPluginApi")
        val details = ReadAction.compute<FavoriteComponentDetails?, RuntimeException> {
            resolveFavoriteComponent(project, "demo.MockPluginApi")
        }!!
        val componentFavorite = LuckyFavoriteItem(
            className = "demo.MockPluginApi",
            methodName = "",
            parameterTypes = emptyList(),
            componentTitle = "MockPluginApi",
            kind = LuckyFavoriteItem.KIND_COMPONENT
        )
        // 收藏夹 Mock 消费 mock 条件后，只剩 resources 需要由组件方法满足
        val remaining = FavoriteSearch.remainingConditions(
            listOf("mock", "resources"),
            FavoriteSearch.folderTexts(LuckyFavoriteFolder(id = "mock", name = "Mock"))
        )
        assertEquals(listOf("resources"), remaining)
        assertTrue(FavoriteSearch.matchesItem(componentFavorite, details, remaining))
        assertTrue(FavoriteSearch.shouldExpandComponent(componentFavorite, details, remaining))
        assertEquals(
            listOf("resources"),
            FavoriteSearch.matchedComponentMethods(componentFavorite, details, remaining)
                .map { it.api.name }
        )

        // 两个条件不能分别由不同的方法满足
        val disjoint = listOf("resources", "inputstreamarray")
        assertFalse(FavoriteSearch.matchesItem(componentFavorite, details, disjoint))
        assertTrue(
            FavoriteSearch.matchedComponentMethods(componentFavorite, details, disjoint).isEmpty()
        )

        // 组件行自身与同一个方法合起来覆盖全部条件时只保留该方法
        val combined = listOf("plugin", "resources")
        assertTrue(FavoriteSearch.matchesItem(componentFavorite, details, combined))
        assertTrue(FavoriteSearch.shouldExpandComponent(componentFavorite, details, combined))
        assertEquals(
            listOf("resources"),
            FavoriteSearch.matchedComponentMethods(componentFavorite, details, combined)
                .map { it.api.name }
        )

        // 组件行自身覆盖全部条件时保留全部方法，且不自动展开
        val wholeQueries = listOf("mock", "plugin")
        assertTrue(FavoriteSearch.matchesItem(componentFavorite, details, wholeQueries))
        assertFalse(FavoriteSearch.shouldExpandComponent(componentFavorite, details, wholeQueries))
        assertEquals(
            setOf("resources", "inputStreamArray", "byteArray"),
            FavoriteSearch.matchedComponentMethods(componentFavorite, details, wholeQueries)
                .map { it.api.name }.toSet()
        )
    }

    /** 注释只匹配行内 50 字预览：完整注释尾部的内容不能命中组件收藏或方法收藏。 */
    fun testFavoriteSearchIgnoresHiddenCommentTail() {
        addClass(
            "LongDocFavorite",
            """
import io.github.lucklike.httpclient.discovery.HttpClient;
import com.luckyframework.httpclient.proxy.annotations.Get;

/**
 * OAuth2 认证客户端（RFC 6749）。
 * <pre>
 *     演示如何使用框架级OAuth2注解套件（oauth2.annotation包）声明式地对接OAuth2认证服务器，
 *     服务器地址、超时时间以及各方法的Mock配置在httpclient-configuration.yml中配置，
 *     授权码模式中生成授权URL的步骤由 GenerateAuthorizationUrlProxyPlugin 插件实现，
 * </pre>
 */
@HttpClient
public interface LongDocFavorite {

    @Get("/oauth2/authorize")
    String buildAuthorizationUrl(String clientId);

    @Get("/userinfo")
    String userInfo(String accessToken);
}
"""
        )
        val details = ReadAction.compute<FavoriteComponentDetails?, RuntimeException> {
            resolveFavoriteComponent(project, "demo.LongDocFavorite")
        }!!
        assertTrue(details.component.comment!!.text.contains("Mock"))
        val methodFavorite = LuckyFavoriteItem(
            className = "demo.LongDocFavorite",
            methodName = "buildAuthorizationUrl",
            parameterTypes = listOf("java.lang.String")
        )
        val componentFavorite = LuckyFavoriteItem(
            className = "demo.LongDocFavorite",
            methodName = "",
            parameterTypes = emptyList(),
            componentTitle = "LongDocFavorite",
            kind = LuckyFavoriteItem.KIND_COMPONENT
        )
        // Mock 只出现在完整类注释的尾部，超出 50 字预览
        assertFalse(FavoriteSearch.matchesItem(methodFavorite, details, "mock"))
        assertFalse(FavoriteSearch.matchesItem(componentFavorite, details, "mock"))
        assertFalse(FavoriteSearch.matchesItem(componentFavorite, details, listOf("mock", "plugin")))
        // 行内可见的注释预览仍然命中
        assertTrue(FavoriteSearch.matchesItem(componentFavorite, details, "oauth2"))
    }

    /**
     * 面板级回归：收藏夹名消费 mock 条件后，组件收藏展开时只展示同时满足
     * 剩余条件 resources 的方法，而不是全部方法。
     */
    fun testComponentFavoriteSearchShowsOnlyMatchingMethods() {
        addMockPluginApi("PluginMockApi")
        val service = LuckyFavoritesService.getInstance(project)
        val folder = service.createFolder("Mock")!!
        service.addItem(
            folder.id,
            LuckyFavoriteItem(
                className = "demo.PluginMockApi",
                methodName = "",
                parameterTypes = emptyList(),
                componentTitle = "PluginMockApi",
                kind = LuckyFavoriteItem.KIND_COMPONENT,
                addedAt = 3
            )
        )
        val panel = LuckyFavoritesPanel(project, {}, {})

        try {
            panel.searchForTest("mock")
            panel.commitSearchForTest()
            panel.searchForTest("resources")
            val methods = awaitComponentMethods(panel, "Mock", "PluginMockApi")
            assertEquals(listOf("resources"), methods)
            assertEquals(listOf("Mock"), panel.folderNamesForTest())
            assertEquals(listOf("PluginMockApi"), panel.itemNamesForTest("Mock"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 等待后台解析回投并重建收藏树后的组件方法列表。 */
    private fun awaitComponentMethods(
        panel: LuckyFavoritesPanel,
        folderName: String,
        itemName: String
    ): List<String> {
        val deadline = System.currentTimeMillis() + 5000
        var methods = emptyList<String>()
        while (System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            methods = panel.componentMethodNamesForTest(folderName, itemName)
            if (methods.isNotEmpty()) {
                return methods
            }
            Thread.sleep(10)
        }
        return methods
    }

    private fun addMockPluginApi(name: String) {
        addClass(
            name,
            """
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponent;
import com.luckyframework.httpclient.proxy.spel.meta.LuckyComponentType;
import com.luckyframework.httpclient.proxy.annotations.Get;
import com.luckyframework.httpclient.proxy.annotations.HttpRequest;

/** 使用插件实现的模拟接口。 */
@LuckyComponent(type = LuckyComponentType.API)
@HttpRequest("http://localhost:9999/plugin-mock")
public interface $name {

    /** 获取资源列表。 */
    @Get("/resources")
    String resources();

    @Get("/stream")
    String inputStreamArray();

    @Get("/bytes")
    byte[] byteArray();
}
"""
        )
    }

    private fun favoriteItem(): LuckyFavoriteItem = LuckyFavoriteItem(
        className = "demo.Api",
        methodName = "getUser",
        parameterTypes = listOf("java.lang.String"),
        httpMethod = "GET",
        path = "/users/{id}",
        addedAt = 1
    )

    private fun componentItem(): LuckyFavoriteItem = LuckyFavoriteItem(
        className = "demo.UserComponent",
        methodName = "",
        parameterTypes = emptyList(),
        componentTitle = "UserComponent",
        kind = LuckyFavoriteItem.KIND_COMPONENT,
        addedAt = 2
    )
}
