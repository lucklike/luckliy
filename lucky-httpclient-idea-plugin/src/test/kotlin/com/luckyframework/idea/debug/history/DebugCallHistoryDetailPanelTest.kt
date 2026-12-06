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

    fun testLabelArgumentsHideParameterHeaderLines() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            panel.show(labelRecord())

            val text = panel.editorTextForTest("Args")
            assertTrue(text != null)
            // 参数说明行（名称/类型/模式）不再出现在 Args 代码页
            assertFalse(text!!.contains("[JAVA]"))
            assertFalse(text.contains("page (io.github.lucklike"))
            // 实际提交的代码保留
            assertTrue(text.contains("public class LuckyDebugArg0"))
        }
    }

    private fun labelRecord(): DebugCallRecord = record().copy(
        argumentMode = DebugCallArgumentMode.LABEL,
        labelArguments = listOf(
            DebugLabelInput(0, DebugLabelMode.JAVA, "public class LuckyDebugArg0 { ... }")
        ),
        argumentsText = """
            page (io.github.lucklike.httpclient.dbclient.sql.page.Page) [JAVA]
            // Return a Page instance from create().
            public class LuckyDebugArg0 {
                public static Page create() throws Throwable {
                    return Page.of(1, 40);
                }
            }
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
