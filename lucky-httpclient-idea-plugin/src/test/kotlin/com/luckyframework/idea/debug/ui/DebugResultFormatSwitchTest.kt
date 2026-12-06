package com.luckyframework.idea.debug.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

/**
 * Result 数据类型下拉的数据格式转换：
 *
 * - 选中 Yaml/Xml 时把 JSON 正文转换成目标格式再展示；
 * - 切回 Json 恢复原始正文；
 * - XML 结果可以转换成 JSON；
 * - 非结构化正文无法转换时保持原正文（旧行为）。
 */
class DebugResultFormatSwitchTest : BasePlatformTestCase() {

    private val json = """{"name":"lucky","age":3,"tags":["a","b"]}"""

    fun testSwitchingToYamlConvertsJsonBody() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.User", "json", json, 1)
                assertEquals("Json", view.kindTextForTest())

                view.selectKindForTest("Yaml")

                assertTrue(view.displayConvertedForTest())
                assertEquals("Yaml", view.kindTextForTest())
                val body = view.shownBodyForTest()
                assertNotNull(body)
                assertTrue(body!!.contains("name: \"lucky\""))
                assertTrue(body.contains("age: 3"))
                assertTrue(body.contains("tags:\n  - \"a\"\n  - \"b\""))
                // 编辑器当前卡片已经换成 YAML 编辑器并写入转换结果
                assertTrue(view.textForTest().contains("name: \"lucky\""))
            }
        } finally {
            disposeView(view)
        }
    }

    fun testSwitchingToXmlConvertsJsonBody() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.User", "json", json, 1)

                view.selectKindForTest("Xml")

                assertTrue(view.displayConvertedForTest())
                assertEquals("Xml", view.kindTextForTest())
                val body = view.shownBodyForTest()
                assertNotNull(body)
                assertTrue(body!!.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
                assertTrue(body.contains("<name>lucky</name>"))
                assertTrue(body.contains("<tags>a</tags>"))
                assertTrue(body.contains("<tags>b</tags>"))
                // 编辑器当前卡片已经换成 XML 编辑器并写入转换结果
                assertTrue(view.textForTest().contains("<name>lucky</name>"))
            }
        } finally {
            disposeView(view)
        }
    }

    fun testSwitchingToPropertiesConvertsJsonBody() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.User", "json", json, 1)

                view.selectKindForTest("Properties")

                assertTrue(view.displayConvertedForTest())
                assertEquals("Properties", view.kindTextForTest())
                val body = view.shownBodyForTest()
                assertNotNull(body)
                assertTrue(body!!.contains("name=lucky"))
                assertTrue(body.contains("age=3"))
                assertTrue(body.contains("tags[0]=a"))
                assertTrue(body.contains("tags[1]=b"))
                // 编辑器当前卡片已经换成 Properties 编辑器并写入转换结果
                assertTrue(view.textForTest().contains("tags[0]=a"))
            }
        } finally {
            disposeView(view)
        }
    }

    fun testSwitchingBackToJsonRestoresOriginalBody() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.User", "json", json, 1)
                view.selectKindForTest("Yaml")
                view.selectKindForTest("Json")

                assertFalse(view.displayConvertedForTest())
                assertEquals(json, view.shownBodyForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun testXmlResultConvertsToJson() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess(
                    "demo.User",
                    "xml",
                    "<result><name>lucky</name><age>3</age></result>",
                    1
                )

                view.selectKindForTest("Json")

                assertTrue(view.displayConvertedForTest())
                assertEquals("Json", view.kindTextForTest())
                val body = view.shownBodyForTest()
                assertNotNull(body)
                assertTrue(body!!.contains("\"name\": \"lucky\""))
                assertTrue(body.contains("\"age\": 3"))
            }
        } finally {
            disposeView(view)
        }
    }

    fun testManualFormatAppliesToNextResult() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.User", "json", """{"name":"first"}""", 1)
                view.selectKindForTest("Yaml")

                view.showSuccess("demo.User", "json", """{"name":"second"}""", 1)

                // 手动选择属于当前接口页，重复执行沿用并转换新结果
                assertEquals("Yaml", view.kindTextForTest())
                assertTrue(view.displayConvertedForTest())
                val body = view.shownBodyForTest()
                assertNotNull(body)
                assertTrue(body!!.contains("name: \"second\""))
            }
        } finally {
            disposeView(view)
        }
    }

    fun testStructuredViewsKeepTableAndExpressionActions() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.User", "json", json, 1)
                view.selectKindForTest("Yaml")

                // YAML 视图仍以 JSON 为数据模型：表达式与表格入口可用
                assertTrue(view.expressionToggleVisibleForTest())
                assertTrue(view.tableAvailableForTest())

                view.toggleTableForTest()
                assertTrue(view.tableModeForTest())
                assertTrue(view.tablePanelForTest().tableText().contains("lucky"))

                view.toggleTableForTest()
                assertFalse(view.tableModeForTest())
                // 退出表格回到 YAML 源码，而不是 JSON 编辑器
                assertTrue(view.textForTest().contains("name: \"lucky\""))
            }
        } finally {
            disposeView(view)
        }
    }

    fun testCommentActionStaysInYamlAndRendersYamlComments() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                showWithComments(view)
                view.selectKindForTest("Yaml")
                assertFalse(view.commentsEnabledForTest())

                view.toggleCommentsForTest(true)
                view.ensureEditorForTest()

                // 注释不再跳回 JSON，而是在当前 YAML 编辑器上按 # 语法绘制
                assertTrue(view.commentsEnabledForTest())
                assertEquals("Yaml", view.kindTextForTest())
                assertEquals(2, view.commentInlayCountForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun testCommentActionRendersXmlCommentsInXmlView() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                showWithComments(view)
                view.selectKindForTest("Xml")

                view.toggleCommentsForTest(true)
                view.ensureEditorForTest()

                assertTrue(view.commentsEnabledForTest())
                assertEquals("Xml", view.kindTextForTest())
                assertEquals(2, view.commentInlayCountForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun testCommentActionRendersPropertiesCommentsInPropertiesView() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                showWithComments(view)
                view.selectKindForTest("Properties")

                view.toggleCommentsForTest(true)
                view.ensureEditorForTest()

                assertTrue(view.commentsEnabledForTest())
                assertEquals("Properties", view.kindTextForTest())
                assertEquals(2, view.commentInlayCountForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun testCommentActionLeavesTableForCurrentFormat() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                showWithComments(view)
                view.selectKindForTest("Yaml")
                view.toggleTableForTest()
                assertTrue(view.tableModeForTest())

                view.toggleCommentsForTest(true)
                view.ensureEditorForTest()

                // 表格没有文本行：退出表格回到当前 YAML 源码并绘制注释
                assertFalse(view.tableModeForTest())
                assertEquals("Yaml", view.kindTextForTest())
                assertEquals(2, view.commentInlayCountForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    private fun showWithComments(view: DebugResultView) {
        view.showSuccess(
            "demo.User",
            "json",
            """
                {
                  "name": "lucky",
                  "age": 3
                }
            """.trimIndent(),
            1,
            comments = mapOf("name" to "User name", "age" to "Age")
        )
    }

    fun testNonStructuredBodyKeepsRawText() {
        val view = createView()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("java.lang.String", "text", "plain text", 1)

                view.selectKindForTest("Yaml")

                assertFalse(view.displayConvertedForTest())
                assertEquals("Yaml", view.kindTextForTest())
                assertEquals("plain text", view.shownBodyForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    private fun createView(): DebugResultView {
        lateinit var view: DebugResultView
        ApplicationManager.getApplication().invokeAndWait {
            view = DebugResultView(project)
        }
        return view
    }

    private fun disposeView(view: DebugResultView) {
        ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(view) }
    }
}
