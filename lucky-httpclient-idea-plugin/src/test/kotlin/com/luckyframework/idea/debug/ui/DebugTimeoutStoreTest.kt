package com.luckyframework.idea.debug.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.xmlb.XmlSerializer
import com.luckyframework.idea.debug.protocol.DebugProtocol

/**
 * 调用超时存储：默认回退、按方法保存/覆盖/清除、全局默认值，以及平台 XML 持久化往返。
 */
class DebugTimeoutStoreTest : BasePlatformTestCase() {

    fun testPutReplaceAndReset() {
        val store = DebugTimeoutStore()
        val key = "demo.Api#get(java.lang.String)"

        // 未保存过的方法由调用方回退协议默认值
        assertNull(store.timeoutSecondsOf(key))

        store.putTimeoutSeconds(key, 120)
        assertEquals(120, store.timeoutSecondsOf(key))

        // 同一方法再次保存时整体替换，不产生重复条目
        store.putTimeoutSeconds(key, 5)
        assertEquals(1, store.getState().entries.size)
        assertEquals(5, store.timeoutSecondsOf(key))

        store.reset(key)
        assertNull(store.timeoutSecondsOf(key))
    }

    fun testMethodsAreStoredIndependently() {
        val store = DebugTimeoutStore()
        store.putTimeoutSeconds("demo.Api#get(java.lang.String)", 10)
        store.putTimeoutSeconds("demo.Api#get(int)", 600)

        assertEquals(10, store.timeoutSecondsOf("demo.Api#get(java.lang.String)"))
        assertEquals(600, store.timeoutSecondsOf("demo.Api#get(int)"))
    }

    fun testStateSurvivesPlatformXmlRoundTrip() {
        val store = DebugTimeoutStore()
        store.putTimeoutSeconds("demo.Api#call(int)", 90)

        val element = XmlSerializer.serialize(store.getState())
        val loaded = XmlSerializer.deserialize(element, DebugTimeoutStore.State::class.java)
        val restored = DebugTimeoutStore()
        restored.loadState(loaded)

        assertEquals(90, restored.timeoutSecondsOf("demo.Api#call(int)"))
    }

    fun testGlobalTimeoutDefaultsAndPersists() {
        val store = DebugTimeoutStore()
        // 未设置过全局超时时使用协议默认值
        assertEquals(DebugProtocol.DEFAULT_TIMEOUT_SECONDS, store.globalTimeoutSeconds())

        store.putGlobalTimeoutSeconds(240)
        assertEquals(240, store.globalTimeoutSeconds())

        // 全局值与其他超时配置一起往返持久化
        val element = XmlSerializer.serialize(store.getState())
        val loaded = XmlSerializer.deserialize(element, DebugTimeoutStore.State::class.java)
        val restored = DebugTimeoutStore()
        restored.loadState(loaded)
        assertEquals(240, restored.globalTimeoutSeconds())

        // 旧配置文件没有该字段时不能留下无效值
        restored.putGlobalTimeoutSeconds(0)
        assertEquals(DebugProtocol.DEFAULT_TIMEOUT_SECONDS, restored.globalTimeoutSeconds())
    }
}
