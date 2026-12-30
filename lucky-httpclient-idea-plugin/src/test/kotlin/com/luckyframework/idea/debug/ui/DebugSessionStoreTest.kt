package com.luckyframework.idea.debug.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.xmlb.XmlSerializer
import org.jdom.Element

/**
 * 调试页会话存储：标签顺序、选中项，以及平台 XML 持久化往返。
 *
 * 新增的分屏布局字段（unifiedMode/selectedPage/openedPages/layout）必须能
 * 写入 `.idea/lucky-debug-session.xml` 再原样读回；老格式文件（没有这些
 * 字段）反序列化后取默认值，行为与升级前一致。
 */
class DebugSessionStoreTest : BasePlatformTestCase() {

    fun testUpdateKeepsTabOrderAndSelection() {
        val store = DebugSessionStore()
        store.update(
            listOf(
                tab("demo.Api", "first", "java.lang.String"),
                tab("demo.Other", "second", "int")
            ),
            "module#demo.Other#second(int)"
        )

        assertEquals(
            listOf("demo.Api#first(java.lang.String)", "demo.Other#second(int)"),
            store.tabs().map { "${it.className}#${it.methodName}(${it.parameterTypes.joinToString(", ")})" }
        )
        assertEquals("module#demo.Other#second(int)", store.selectedTabKey())
    }

    fun testStateSurvivesPlatformXmlRoundTrip() {
        val store = DebugSessionStore()
        store.update(
            listOf(tab("demo.Api", "getUsers", "java.lang.String", "int")),
            "lucky-httpclient#demo.Api#getUsers(java.lang.String, int)"
        )

        val element = XmlSerializer.serialize(store.getState())
        val loaded = XmlSerializer.deserialize(element, DebugSessionStore.State::class.java)
        val restored = DebugSessionStore()
        restored.loadState(loaded)

        val tab = restored.tabs().single()
        assertEquals("module", tab.moduleName)
        assertEquals("demo.Api", tab.className)
        assertEquals("getUsers", tab.methodName)
        assertEquals(listOf("java.lang.String", "int"), tab.parameterTypes)
        assertEquals("lucky-httpclient#demo.Api#getUsers(java.lang.String, int)", restored.selectedTabKey())
    }

    fun testLayoutRoundTripThroughXml() {
        // 2×2 树（上下分屏，两排各自左右分屏）完整往返
        val layout = branch(
            "TOP_BOTTOM",
            branch("LEFT_RIGHT", leaf(listOf(100), 100), leaf(listOf(2), 2), 0.62f),
            branch("LEFT_RIGHT", leaf(listOf(0, 1), 1), leaf(listOf(1), 1), 0.4f),
            0.55f
        )
        val state = DebugSessionStore.State().apply {
            openTabs = mutableListOf(
                DebugSessionStore.PersistedDebugTab().apply {
                    moduleName = "lucky-demo"
                    className = "com.demo.UserService"
                    methodName = "get"
                    parameterTypes = mutableListOf("long")
                    unifiedMode = true
                    selectedPage = 100
                    openedPages = mutableListOf(0, 1, 2)
                    this.layout = layout
                }
            )
            selectedTab = "lucky-demo#com.demo.UserService#get(long)"
        }
        val element = XmlSerializer.serialize(state)
        val restored = XmlSerializer.deserialize(element, DebugSessionStore.State::class.java)

        assertEquals(1, restored.openTabs.size)
        val persistedTab = restored.openTabs.first()
        assertTrue(persistedTab.unifiedMode)
        assertEquals(100, persistedTab.selectedPage)
        assertEquals(listOf(0, 1, 2), persistedTab.openedPages)
        val restoredLayout = requireNotNull(persistedTab.layout)
        assertEquals("TOP_BOTTOM", restoredLayout.orientation)
        assertEquals(0.55f, restoredLayout.ratio, 0.001f)
        val topRow = requireNotNull(restoredLayout.first)
        assertEquals("LEFT_RIGHT", topRow.orientation)
        assertEquals(0.62f, topRow.ratio, 0.001f)
        assertEquals(listOf(100), requireNotNull(topRow.first).pages)
        assertEquals(2, requireNotNull(topRow.second).activePage)
        val bottomRow = requireNotNull(restoredLayout.second)
        assertEquals(listOf(0, 1), requireNotNull(bottomRow.first).pages)
        assertEquals(1, requireNotNull(bottomRow.first).activePage)
        assertEquals(state.selectedTab, restored.selectedTab)
    }

    fun testLegacyXmlWithoutLayoutFieldsKeepsDefaults() {
        // 老版本文件：布局相关 option 不存在，新字段必须回落默认值（等同未分屏）
        val state = DebugSessionStore.State().apply {
            openTabs = mutableListOf(
                DebugSessionStore.PersistedDebugTab().apply {
                    moduleName = "lucky-demo"
                    className = "com.demo.UserService"
                    methodName = "get"
                    parameterTypes = mutableListOf("long")
                    unifiedMode = true
                    selectedPage = 100
                    openedPages = mutableListOf(0)
                    layout = branch("TOP_BOTTOM", leaf(listOf(0), 0), leaf(listOf(1), 1), 0.5f)
                }
            )
        }
        val element = XmlSerializer.serialize(state)
        stripOptions(element, setOf("unifiedMode", "selectedPage", "openedPages", "layout"))
        val restored = XmlSerializer.deserialize(element, DebugSessionStore.State::class.java)

        val persistedTab = restored.openTabs.first()
        assertEquals("lucky-demo", persistedTab.moduleName)
        assertFalse(persistedTab.unifiedMode)
        assertEquals(-1, persistedTab.selectedPage)
        assertTrue(persistedTab.openedPages.isEmpty())
        assertNull(persistedTab.layout)
    }

    fun testBeanNameRoundTripThroughXml() {
        // Bean 调试目标：beanName 必须随会话写盘，重启后仍按容器单例恢复
        val state = DebugSessionStore.State().apply {
            openTabs = mutableListOf(
                tab("com.demo.QueueService", "process", "java.lang.String").apply {
                    beanName = "queueHandler"
                }
            )
            selectedTab = "module#com.demo.QueueService#process(java.lang.String)#@queueHandler"
        }

        val element = XmlSerializer.serialize(state)
        val restored = XmlSerializer.deserialize(element, DebugSessionStore.State::class.java)

        assertEquals("queueHandler", restored.openTabs.single().beanName)
        assertEquals(
            "module#com.demo.QueueService#process(java.lang.String)#@queueHandler",
            restored.selectedTab
        )
    }

    fun testLegacyXmlWithoutBeanNameFallsBackToProxy() {
        // 老会话文件没有 beanName 字段：读取后为 null，按 Lucky 代理模式恢复
        val state = DebugSessionStore.State().apply {
            openTabs = mutableListOf(
                tab("com.demo.QueueService", "process", "java.lang.String").apply {
                    beanName = "queueHandler"
                }
            )
        }
        val element = XmlSerializer.serialize(state)
        stripOptions(element, setOf("beanName"))

        val restored = XmlSerializer.deserialize(element, DebugSessionStore.State::class.java)

        assertNull(restored.openTabs.single().beanName)
    }

    /** 递归删除指定 name 的 option 子元素，模拟旧版本没有该字段。 */
    private fun stripOptions(element: Element, names: Set<String>) {
        element.getChildren("option")
            .filter { it.getAttributeValue("name") in names }
            .forEach { element.removeContent(it) }
        // 集合/嵌套 bean 的包装元素（list、PersistedDebugTab 等）也要深入
        element.children.filterIsInstance<Element>().forEach { stripOptions(it, names) }
    }

    private fun leaf(pages: List<Int>, active: Int) = DebugSessionStore.PersistedSplitPane().apply {
        this.pages = pages.toMutableList()
        activePage = active
    }

    private fun branch(
        orientation: String,
        first: DebugSessionStore.PersistedSplitPane,
        second: DebugSessionStore.PersistedSplitPane,
        ratio: Float
    ) = DebugSessionStore.PersistedSplitPane().apply {
        this.orientation = orientation
        this.first = first
        this.second = second
        this.ratio = ratio
    }

    private fun tab(
        className: String,
        methodName: String,
        vararg parameterTypes: String
    ): DebugSessionStore.PersistedDebugTab = DebugSessionStore.PersistedDebugTab().apply {
        moduleName = "module"
        this.className = className
        this.methodName = methodName
        this.parameterTypes = parameterTypes.toMutableList()
    }
}
