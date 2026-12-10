package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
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

    fun testStructuredResultInstallsFoldsWithToolbarOnRight() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        val disposable = Disposer.newDisposable()
        try {
            var toolbarOnRight = false
            var formatEnabled: Boolean? = null
            ApplicationManager.getApplication().invokeAndWait {
                panel.show(record())
                val field = panel.codeFieldForTest("Result")
                field?.setDisposedWith(disposable)
                // 强制创建编辑器：折叠区在编辑器创建后由设置回调安装
                field?.getEditor(true)
                toolbarOnRight = panel.toolbarOnRightForTest("Result") == true
                formatEnabled = panel.formatEnabledForTest("Result")
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            var regions = 0
            ApplicationManager.getApplication().invokeAndWait {
                regions = panel.foldRegionCountForTest("Result")
            }
            assertTrue("result toolbar should be on the right", toolbarOnRight)
            assertEquals(true, formatEnabled)
            // 嵌套 JSON 至少能折外层对象与 data
            assertTrue("fold regions=$regions", regions > 0)
        } finally {
            Disposer.dispose(disposable)
        }
    }

    fun testJsonArgumentsInstallFoldRegions() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        val disposable = Disposer.newDisposable()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.show(
                    record().copy(
                        jsonArguments = MULTILINE_JSON,
                        argumentsText = MULTILINE_JSON
                    )
                )
                val field = panel.codeFieldForTest("Args")
                field?.setDisposedWith(disposable)
                field?.getEditor(true)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            var regions = 0
            ApplicationManager.getApplication().invokeAndWait {
                regions = panel.foldRegionCountForTest("Args")
            }
            assertTrue("args fold regions=$regions", regions > 0)
        } finally {
            Disposer.dispose(disposable)
        }
    }

    fun testFormatActionReformatsCompactJson() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        val disposable = Disposer.newDisposable()
        try {
            var before = ""
            var after = ""
            ApplicationManager.getApplication().invokeAndWait {
                panel.show(record().copy(resultText = COMPACT_JSON))
                val field = panel.codeFieldForTest("Result")
                field?.setDisposedWith(disposable)
                field?.getEditor(true)
                before = field?.text.orEmpty()
                panel.formatForTest("Result")
                after = field?.text.orEmpty()
            }
            assertEquals(COMPACT_JSON, before)
            // 格式化后应当换行缩进，且内容不变
            assertTrue("formatted text should break lines: $after", after.contains("\n"))
            assertTrue("formatted text should keep content: $after", after.contains("\"id\""))
        } finally {
            Disposer.dispose(disposable)
        }
    }

    fun testPlainTextResultHasNoFormatEntry() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            panel.show(record().copy(resultKind = "text", resultText = "just a single line"))

            assertEquals("PLAIN_TEXT", panel.fileTypeNameForTest("Result"))
            assertEquals(false, panel.formatEnabledForTest("Result"))
        }
    }

    fun testXmlResultInstallsFoldRegions() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        val disposable = Disposer.newDisposable()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.show(record().copy(resultKind = "", resultText = MULTILINE_XML))
                val field = panel.codeFieldForTest("Result")
                field?.setDisposedWith(disposable)
                field?.getEditor(true)
                assertEquals("XML", panel.fileTypeNameForTest("Result"))
                // PSI 文档就绪后格式化入口可用
                assertEquals(true, panel.formatEnabledForTest("Result"))
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            var regions = 0
            ApplicationManager.getApplication().invokeAndWait {
                regions = panel.foldRegionCountForTest("Result")
            }
            assertTrue("xml fold regions=$regions", regions > 0)
        } finally {
            Disposer.dispose(disposable)
        }
    }

    fun testHtmlResultInstallsFoldRegions() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        val disposable = Disposer.newDisposable()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                // 测试模式同步准备 HTML 虚拟 PSI，不经过后台线程
                panel.show(record().copy(resultKind = "", resultText = MULTILINE_HTML))
                val field = panel.codeFieldForTest("Result")
                field?.setDisposedWith(disposable)
                field?.getEditor(true)
                assertEquals("HTML", panel.fileTypeNameForTest("Result"))
                // 热切换后文档已是 PSI：Format 入口应可用
                assertEquals(true, panel.formatEnabledForTest("Result"))
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            var regions = 0
            ApplicationManager.getApplication().invokeAndWait {
                regions = panel.foldRegionCountForTest("Result")
            }
            assertTrue("html fold regions=$regions", regions > 0)
        } finally {
            Disposer.dispose(disposable)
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

    private companion object {
        /** 紧凑 JSON：用于验证 Format 会重排成多行。 */
        const val COMPACT_JSON = """{"ok":true,"data":{"id":1}}"""

        /** 多行嵌套 JSON：单行 JSON 没有跨行结构，平台不会生成折叠区。 */
        val MULTILINE_JSON = """
            {
              "id": 1,
              "nested": {
                "ok": true
              }
            }
        """.trimIndent()

        /** 多行 XML：标签跨行时平台 XmlFoldingBuilder 才会生成折叠区。 */
        val MULTILINE_XML = """
            <root>
              <item>
                <id>1</id>
              </item>
            </root>
        """.trimIndent()

        /** 多行 HTML：开头匹配 <html 时识别为 HTML，共用平台 XmlFoldingBuilder。 */
        val MULTILINE_HTML = """
            <html>
              <body>
                <p>hi</p>
              </body>
            </html>
        """.trimIndent()
    }
}
