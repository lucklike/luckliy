package com.luckyframework.idea.debug.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.xmlb.XmlSerializer

/**
 * Args 项目级存储：按方法 key 保存、覆盖、清除，以及平台 XML 持久化往返。
 */
class DebugArgumentsStoreTest : BasePlatformTestCase() {

    fun testPutReplaceAndClear() {
        val store = DebugArgumentsStore()
        val key = "demo.Api#get(java.lang.String)"

        store.putArguments(key, formEntry("token", "lucky"))
        assertEquals("lucky", store.argumentsOf(key)!!.formValues["token"])

        // 同一方法再次保存时整体替换，不产生重复条目
        store.putArguments(key, formEntry("token", "changed"))
        assertEquals(1, store.getState().entries.size)
        assertEquals("changed", store.argumentsOf(key)!!.formValues["token"])

        store.putArguments(key, null)
        assertNull(store.argumentsOf(key))
    }

    fun testHasContentIgnoresEmptyFields() {
        val empty = DebugArgumentsStore.PersistedArguments()
        assertFalse(empty.hasContent())

        val form = empty.apply { formValues = linkedMapOf("token" to " ") }
        assertFalse(form.hasContent())

        val label = DebugArgumentsStore.PersistedArguments().apply {
            labelArguments = mutableListOf(
                DebugArgumentsStore.PersistedLabelInput().apply { text = "lucky" }
            )
        }
        assertTrue(label.hasContent())
    }

    fun testStateSurvivesPlatformXmlRoundTrip() {
        val store = DebugArgumentsStore()
        val key = "demo.Api#call(java.lang.String)"
        store.putArguments(
            key,
            DebugArgumentsStore.PersistedArguments().apply {
                mode = "LABEL"
                formValues = linkedMapOf("token" to "lucky", "count" to "42")
                jsonArguments = """{"token":"lucky"}"""
                labelArguments = mutableListOf(
                    DebugArgumentsStore.PersistedLabelInput().apply {
                        index = 0
                        mode = "JAVA"
                        text = "public class LuckyDebugArg0 {}"
                    }
                )
            }
        )

        val element = XmlSerializer.serialize(store.getState())
        val loaded = XmlSerializer.deserialize(element, DebugArgumentsStore.State::class.java)
        val restored = DebugArgumentsStore()
        restored.loadState(loaded)

        val arguments = restored.argumentsOf(key)!!
        assertEquals("LABEL", arguments.mode)
        assertEquals("lucky", arguments.formValues["token"])
        assertEquals("42", arguments.formValues["count"])
        assertEquals("""{"token":"lucky"}""", arguments.jsonArguments)
        assertEquals(0, arguments.labelArguments.single().index)
        assertEquals("JAVA", arguments.labelArguments.single().mode)
        assertEquals("public class LuckyDebugArg0 {}", arguments.labelArguments.single().text)
    }

    private fun formEntry(name: String, value: String): DebugArgumentsStore.PersistedArguments =
        DebugArgumentsStore.PersistedArguments().apply {
            mode = "FORM"
            formValues = linkedMapOf(name to value)
        }
}
