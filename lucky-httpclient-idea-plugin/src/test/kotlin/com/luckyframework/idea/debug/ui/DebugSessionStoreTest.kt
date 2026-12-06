package com.luckyframework.idea.debug.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.xmlb.XmlSerializer

/**
 * 调试页会话存储：标签顺序、选中项，以及平台 XML 持久化往返。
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
