package com.luckyframework.idea.favorites

import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.util.Disposer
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
            assertNull(panel.newFolderParentNameForTest())

            // 选中收藏夹：+ 建子收藏夹，- 可删除该收藏夹
            panel.revealItem(folder.id, null)
            assertTrue(panel.deleteEnabledForTest())
            assertEquals("Backend", panel.newFolderParentNameForTest())

            // 选中接口：+ 回到根级，- 可移除该接口
            panel.revealItem(folder.id, item.key)
            assertTrue(panel.deleteEnabledForTest())
            assertNull(panel.newFolderParentNameForTest())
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

    private fun componentItem(): LuckyFavoriteItem = LuckyFavoriteItem(
        className = "demo.UserComponent",
        methodName = "",
        parameterTypes = emptyList(),
        componentTitle = "UserComponent",
        kind = LuckyFavoriteItem.KIND_COMPONENT,
        addedAt = 2
    )
}
