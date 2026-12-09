package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/**
 * 详情代码页：Arguments/Result/Script 使用只读编辑器，带高亮文件类型与折叠。
 */
class DebugCallHistoryDetailPanelTest : BasePlatformTestCase() {

    fun testShowsCodeEditorsWithSyntaxHighlightingFileTypes() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            panel.show(record())

            assertEquals(
                listOf("Args", "Script", "Result"),
                panel.tabTitlesForTest()
            )
            assertTrue(panel.editorTextForTest("Args")!!.contains("\"id\""))
            assertTrue(panel.editorTextForTest("Result")!!.contains("\"data\""))
            assertTrue(panel.editorTextForTest("Script")!!.contains("return result"))
            // 文件类型决定编辑器语法高亮与折叠构建器
            assertEquals("JSON", panel.fileTypeNameForTest("Args"))
            assertEquals("JSON", panel.fileTypeNameForTest("Result"))
            assertEquals("JAVA", panel.fileTypeNameForTest("Script"))
            // 只读 viewer：可滚动/折叠/选中复制，但不能编辑
            assertEquals(true, panel.viewerForTest("Args"))
            assertEquals(true, panel.viewerForTest("Result"))
            assertEquals(true, panel.viewerForTest("Script"))
        }
    }

    fun testScriptTabHiddenWithoutScript() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            panel.show(record(script = null))

            assertEquals(listOf("Args", "Result"), panel.tabTitlesForTest())
            assertNull(panel.editorTextForTest("Script"))
        }
    }

    fun testOpenButtonOpensCurrentRecord() {
        var opened: DebugCallRecord? = null
        val panel = DebugCallHistoryDetailPanel(project) { opened = it }
        val record = record()
        ApplicationManager.getApplication().invokeAndWait {
            panel.show(record)
            assertTrue(panel.openButtonEnabledForTest())
            panel.clickOpenForTest()
            assertEquals(record, opened)

            // 无选中记录时按钮禁用，点击不会触发跳转
            panel.show(null)
            assertFalse(panel.openButtonEnabledForTest())
            panel.clickOpenForTest()
            assertEquals(record, opened)
        }
    }

    fun testLabelArgumentsShowOneTabPerParameter() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            panel.show(labelRecord())

            // 每个方法参数一枚胶囊，参数名而不是平铺的代码块
            assertEquals(listOf("request", "handler"), panel.argumentTabTitlesForTest())
            assertTrue(panel.argumentTabBarVisibleForTest())
            // 默认展示第一个参数：JSON 值 + 简单类型名提示
            assertEquals("JSON", panel.fileTypeNameForTest("Args"))
            assertTrue(panel.editorTextForTest("Args")!!.contains("\"id\""))
            assertEquals("MockRequest", panel.argumentTypeHintForTest())

            // 切到第二个参数：只显示它自己的 Java 代码，不再混入上一个参数
            panel.selectArgumentTabForTest("handler")
            assertEquals("JAVA", panel.fileTypeNameForTest("Args"))
            assertEquals("public class LuckyDebugArg1 { ... }", panel.editorTextForTest("Args"))
            assertEquals("ResultHandler", panel.argumentTypeHintForTest())
        }
    }

    fun testLabelArgumentsOfDifferentModesUseTheirOwnEditors() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            panel.show(labelRecord())
            val first = panel.editorTextForTest("Args")

            panel.selectArgumentTabForTest("handler")
            val second = panel.editorTextForTest("Args")

            // 两个参数各用独立的只读编辑器，内容不会拼在同一页
            assertFalse(first == second)
            assertFalse(second!!.contains("\"id\""))
            assertEquals(true, panel.viewerForTest("Args"))
        }
    }

    fun testLegacyLabelRecordRecoversParameterNamesFromArgumentsSnapshot() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            // 旧版本历史没有 parameterNames/parameterTypes，只能从快照说明行还原
            panel.show(
                labelRecord().copy(
                    parameterNames = emptyList(),
                    parameterTypes = emptyList()
                )
            )

            assertEquals(listOf("request", "handler"), panel.argumentTabTitlesForTest())
            assertEquals("MockRequest", panel.argumentTypeHintForTest())
        }
    }

    fun testJsonArgumentsUseSingleEditorWithoutParameterTabs() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            panel.show(record())

            assertFalse(panel.argumentTabBarVisibleForTest())
            assertTrue(panel.argumentTabTitlesForTest().isEmpty())
            assertEquals("JSON", panel.fileTypeNameForTest("Args"))
        }
    }

    private fun labelRecord(): DebugCallRecord = record().copy(
        argumentMode = DebugCallArgumentMode.LABEL,
        parameterTypes = listOf(
            "io.github.demo.MockRequest",
            "com.luckyframework.httpclient.proxy.handle.ResultHandler"
        ),
        parameterNames = listOf("request", "handler"),
        labelArguments = listOf(
            DebugLabelInput(0, DebugLabelMode.JSON, """{"id": "1"}"""),
            DebugLabelInput(1, DebugLabelMode.JAVA, "public class LuckyDebugArg1 { ... }")
        ),
        argumentsText = """
            request (io.github.demo.MockRequest) [JSON]
            {"id": "1"}

            handler (com.luckyframework.httpclient.proxy.handle.ResultHandler) [JAVA]
            public class LuckyDebugArg1 { ... }
        """.trimIndent()
    )

    private fun record(script: String? = "return result;"): DebugCallRecord = DebugCallRecord(
        id = 1,
        timestampMillis = 1_700_000_000_000,
        moduleName = "demo",
        className = "demo.Api",
        methodName = "call",
        parameterTypes = emptyList(),
        httpMethod = "POST",
        requestPath = "/api/users",
        argumentMode = DebugCallArgumentMode.JSON,
        jsonArguments = """{"id": 1, "nested": {"ok": true}}""",
        argumentsText = """{"id": 1, "nested": {"ok": true}}""",
        scriptSource = script,
        success = true,
        status = "SUCCESS",
        elapsedMs = 140,
        returnType = "demo.Result",
        resultKind = "json",
        resultText = """
            {
              "ok": true,
              "data": {
                "id": 1
              }
            }
        """.trimIndent(),
        truncated = false
    )
}
