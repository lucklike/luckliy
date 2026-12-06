package com.luckyframework.idea.debug.ui

import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import com.luckyframework.idea.debug.invoke.DebugTarget

/**
 * 调试页 Args 的持久化与恢复：
 *
 * - Form / Json / Label 三种模式的输入实时写入项目存储；
 * - 重新创建同一方法的面板时恢复上次的模式与值；
 * - 全部清空后删除存储条目。
 */
class DebugNavigatorPanelArgsPersistenceTest : BasePlatformTestCase() {

    private lateinit var store: DebugArgumentsStore

    override fun setUp() {
        super.setUp()
        store = DebugArgumentsStore.getInstance(project)
        store.getState().entries.clear()
    }

    fun testFormInputIsPersistedAndRestored() {
        val target = target(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        val key = keyOf(target)

        val first = DebugNavigatorPanel(project, target)
        try {
            first.setInputValueForTest("token", "lucky")

            val saved = store.argumentsOf(key)
            assertNotNull(saved)
            assertEquals("FORM", saved!!.mode)
            assertEquals("lucky", saved.formValues["token"])
        } finally {
            Disposer.dispose(first)
        }

        val second = DebugNavigatorPanel(project, target)
        try {
            assertEquals("lucky", second.formValuesForTest()["token"])
        } finally {
            Disposer.dispose(second)
        }
    }

    fun testJsonInputIsPersistedAndRestored() {
        val target = target(
            parameter(
                "request",
                "demo.Request",
                DebugParameterKind.OBJECT,
                fields = listOf(parameter("city", "java.lang.String", DebugParameterKind.STRING))
            )
        )
        val key = keyOf(target)
        val json = """{"city":"上海"}"""

        val first = DebugNavigatorPanel(project, target)
        try {
            first.setJsonTextForTest(json)

            val saved = store.argumentsOf(key)
            assertNotNull(saved)
            assertEquals("JSON", saved!!.mode)
            assertEquals(json, saved.jsonArguments)
        } finally {
            Disposer.dispose(first)
        }

        val second = DebugNavigatorPanel(project, target)
        try {
            assertTrue(second.isJsonModeForTest())
            assertEquals(json, second.jsonTemplateForTest())
        } finally {
            Disposer.dispose(second)
        }
    }

    fun testLabelInputIsPersistedAndRestored() {
        val target = target(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        val key = keyOf(target)

        val first = DebugNavigatorPanel(project, target)
        try {
            first.selectArgumentModeForTest(2)
            first.setLabelEditorTextForTest(0, "lucky")

            val saved = store.argumentsOf(key)
            assertNotNull(saved)
            assertEquals("LABEL", saved!!.mode)
            assertEquals("lucky", saved.labelArguments.single().text)
        } finally {
            Disposer.dispose(first)
        }

        val second = DebugNavigatorPanel(project, target)
        try {
            assertTrue(second.isLabelModeForTest())
            assertEquals("lucky", second.labelEditorTextForTest(0)?.trim())
        } finally {
            Disposer.dispose(second)
        }
    }

    fun testClearingAllInputsRemovesEntry() {
        val target = target(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        val key = keyOf(target)

        val panel = DebugNavigatorPanel(project, target)
        try {
            panel.setInputValueForTest("token", "lucky")
            assertNotNull(store.argumentsOf(key))

            panel.setInputValueForTest("token", "")
            assertNull(store.argumentsOf(key))
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Args 与 Script 共用的方法 key：类名 + 方法签名。 */
    private fun keyOf(target: DebugTarget): String = "${target.className}#${target.signature}"

    private fun target(vararg parameters: DebugParameter): DebugTarget {
        val module = ModuleManager.getInstance(project).modules.first()
        val indexed = parameters.mapIndexed { index, parameter -> parameter.copy(index = index) }
        return DebugTarget(
            moduleName = module.name,
            className = "demo.Api",
            methodName = "get",
            parameters = indexed,
            signature = "get(${indexed.joinToString { it.typeName }})"
        )
    }

    private fun parameter(
        name: String,
        typeName: String,
        kind: DebugParameterKind,
        fields: List<DebugParameter> = emptyList()
    ): DebugParameter = DebugParameter(
        index = 0,
        name = name,
        typeName = typeName,
        kind = kind,
        fields = fields
    )
}
