package com.luckyframework.idea.debug.ui

import com.google.gson.JsonParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.luckyframework.idea.debug.expr.ResultExpressionEvaluator
import com.luckyframework.idea.debug.expr.ResultExpressionOutcome
import com.luckyframework.idea.debug.expr.ResultJsonModel

/**
 * Result 页 SpEL 表达式栏：入口图标、叠加/LIFO 取消与 JSON 结构补全模型。
 *
 * 求值器换成同步假实现，测试不依赖项目 classpath 中的 spring-expression。
 */
class DebugResultExpressionTest : BasePlatformTestCase() {

    /** 表达式错误上报：正式环境是弹窗，测试中收集消息后断言。 */
    private val expressionErrors = ArrayList<String>()

    private val json = """
        {
          "records": [
            {
              "id": 5,
              "projectName": "a"
            },
            {
              "id": 15,
              "projectName": "b"
            }
          ]
        }
    """.trimIndent()

    fun `test expression entry is shown only for json results`() {
        val view = createView(FakeEvaluator())
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                assertTrue("JSON 结果应显示表达式图标", view.expressionToggleVisibleForTest())
                assertTrue(view.expressionToggleBesideKindForTest())
                assertTrue("数据类型文字仍在最右侧", view.kindLabelOnRightForTest())
                assertFalse("表达式栏默认收起", view.expressionBarVisibleForTest())

                view.toggleExpressionBarForTest()
                assertTrue("图标选中后显示输入框", view.expressionBarVisibleForTest())
                view.toggleExpressionBarForTest()
                assertFalse("再次点击图标收起输入框", view.expressionBarVisibleForTest())

                view.showSuccess("java.lang.String", "text", "hello", 1)
                assertFalse("非 JSON 结果不显示表达式图标", view.expressionToggleVisibleForTest())
                assertFalse(view.expressionBarVisibleForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test expressions stack and cancel in lifo order`() {
        val filtered = """[{"id": 15, "projectName": "b"}]"""
        val projected = "[15]"
        val evaluator = FakeEvaluator(
            mapOf(
                "#root.records.?[#this.id > 10]" to ResultExpressionOutcome.success(filtered),
                "#root.![#this.id]" to ResultExpressionOutcome.success(projected)
            )
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            submit(view, "#root.records.?[#this.id > 10]")
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(
                    listOf("#root.records.?[#this.id > 10]"),
                    view.appliedExpressionsForTest()
                )
                assertTrue(view.textForTest(), view.textForTest().contains("\"projectName\": \"b\""))
                assertEquals("第一条表达式以原始结果作为 #root", json, evaluator.roots.single())
                assertEquals("应用成功后清空输入", "", view.expressionInputForTest())
            }

            submit(view, "#root.![#this.id]")
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(2, view.appliedExpressionsForTest().size)
                assertEquals("第二条表达式以上一条结果作为 #root", filtered, evaluator.roots[1])
                assertJsonEquals(projected, view.textForTest())
            }

            ApplicationManager.getApplication().invokeAndWait {
                view.removeLastExpressionForTest()
                assertEquals(1, view.appliedExpressionsForTest().size)
                assertJsonEquals("取消最后一条后回到上一条结果", filtered, view.textForTest())

                view.removeLastExpressionForTest()
                assertTrue(view.appliedExpressionsForTest().isEmpty())
                assertEquals("全部取消后回到原始 JSON", json, view.textForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test expression pills share the input shell and have no execute button`() {
        val evaluator = FakeEvaluator(
            mapOf("#root.records" to ResultExpressionOutcome.success("""[{"id": 15}]"""))
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            submit(view, "#root.records")
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(1, view.appliedExpressionsForTest().size)
                assertTrue("胶囊与输入框应同处一个边框内", view.expressionPillsInsideInputForTest())
                assertEquals("提交只由回车触发，不再保留执行按钮", 0, view.expressionExecuteButtonCountForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test highlighter survives continuous typing`() {
        // 直接构造编辑器与高亮器：不依赖 EditorTextField 挂到窗口后的延迟初始化
        var created: Editor? = null
        ApplicationManager.getApplication().invokeAndWait {
            created = EditorFactory.getInstance().createEditor(
                EditorFactory.getInstance().createDocument(""),
                project,
                PlainTextFileType.INSTANCE,
                false
            )
        }
        val editor = created ?: error("无法创建测试编辑器")
        val highlighter = ResultExpressionHighlighter(editor)
        try {
            ApplicationManager.getApplication().invokeAndWait { highlighter.install() }
            replaceInput(editor, "records")
            assertTrue("首次输入应有高亮", highlighterCount(editor) > 0)

            replaceInput(editor, "records.?[id > 6]")
            assertTrue("继续输入后高亮不能丢失", highlighterCount(editor) > 0)

            replaceInput(editor, "records.?[id > 6][0].projectName")
            assertTrue("多次修改后高亮仍需重建", highlighterCount(editor) > 0)
        } finally {
            ApplicationManager.getApplication().invokeAndWait {
                highlighter.dispose()
                EditorFactory.getInstance().releaseEditor(editor)
            }
        }
    }

    fun `test failed expression keeps input and reports error in dialog`() {
        val evaluator = FakeEvaluator(
            mapOf("bad(" to ResultExpressionOutcome.failure("表达式不合法"))
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            submit(view, "bad(")
            ApplicationManager.getApplication().invokeAndWait {
                assertTrue(view.appliedExpressionsForTest().isEmpty())
                assertEquals("错误应通过弹窗上报", listOf("表达式不合法"), expressionErrors)
                assertEquals("失败时保留输入便于修改", "bad(", view.expressionInputForTest())
                assertEquals(json, view.textForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test syntax error appears below input while typing`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait {
                view.setExpressionInputForTest("""records.?[answer2.contains("/")]""")
                assertNull("合法表达式不应提示语法错误", view.expressionSyntaxErrorForTest())

                view.setExpressionInputForTest("#root.^[id >= 20]")
                assertNull("选择语法应判定为合法", view.expressionSyntaxErrorForTest())

                view.setExpressionInputForTest("#root.")
                val missingMember = view.expressionSyntaxErrorForTest()
                assertNotNull("'.' 后缺少成员应立即提示", missingMember)
                assertTrue(missingMember!!, missingMember.contains("缺少"))

                view.setExpressionInputForTest("#root. !]")
                assertNotNull("多余的 ']' 应提示语法错误", view.expressionSyntaxErrorForTest())

                view.setExpressionInputForTest("#root")
                assertNull("修正输入后错误提示应消失", view.expressionSyntaxErrorForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test syntax check covers common structure mistakes`() {
        assertNull(ResultExpressionSyntaxCheck.check("records.?[id > 6]"))
        assertNull(ResultExpressionSyntaxCheck.check("#root.![#this.projectName]"))
        assertNull(ResultExpressionSyntaxCheck.check("#root.name == 'abc'"))
        assertNotNull(ResultExpressionSyntaxCheck.check("#root."))
        assertNotNull(ResultExpressionSyntaxCheck.check("#root[0"))
        assertNotNull(ResultExpressionSyntaxCheck.check("#root + "))
        assertNotNull(ResultExpressionSyntaxCheck.check("#root.name == 'abc"))
    }

    fun `test json model resolves fields projections and jdk methods`() {
        val model = ResultJsonModel.parse(json)!!
        val records = model.resolve("#root.records")
        assertTrue(records is ResultJsonModel.ArrayNode)
        assertTrue(ResultJsonModel.methodsOf(records).any { it.name == "size" })
        assertTrue(ResultJsonModel.methodsOf(records).any { it.name == "get" })

        val first = model.resolve("#root.records[0]")
        assertTrue(first is ResultJsonModel.ObjectNode)
        assertTrue((first as ResultJsonModel.ObjectNode).fields.containsKey("projectName"))

        val firstId = model.resolve("#root.records[0].id")
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            firstId
        )

        // SpEL 允许省略 #root：裸标识符直接读取根对象字段
        assertTrue(model.resolve("records") is ResultJsonModel.ArrayNode)
        assertTrue(model.resolve("records.?[id > 6]") is ResultJsonModel.ArrayNode)
        assertEquals(firstId, model.resolve("records.?[id > 6][0].id"))

        val projected = model.resolve("#root.records.![{id: #this.id, name: #this.projectName}]")
        assertTrue(projected is ResultJsonModel.ArrayNode)
        assertTrue((projected as ResultJsonModel.ArrayNode).element is ResultJsonModel.ObjectNode)

        val stringNode = ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING))
        val stringMethods = ResultJsonModel.methodsOf(stringNode).map { it.name }
        assertTrue("字符串应补全 JDK 方法", "substring" in stringMethods)
        assertTrue("字符串应补全 JDK 方法", "toUpperCase" in stringMethods)

        val mapMethods = ResultJsonModel.methodsOf(model.root).map { it.name }
        assertTrue("Map 应补全 JDK 方法", "keySet" in mapMethods)
        assertTrue("Map 应补全 JDK 方法", "containsKey" in mapMethods)
    }

    private fun showJson(view: DebugResultView) {
        ApplicationManager.getApplication().invokeAndWait {
            view.showSuccess("demo.PageResult", "json", json, 3)
        }
    }

    private fun submit(view: DebugResultView, expression: String) {
        ApplicationManager.getApplication().invokeAndWait {
            view.setExpressionInputForTest(expression)
            view.submitExpressionForTest()
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun replaceInput(editor: Editor, text: String) {
        // 独立编辑器没有 EditorTextField 的隐式写权限，改文档需要显式写操作
        ApplicationManager.getApplication().invokeAndWait {
            ApplicationManager.getApplication().runWriteAction {
                editor.document.setText(text)
            }
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun highlighterCount(editor: Editor): Int = editor.markupModel.allHighlighters.size

    private fun assertJsonEquals(expected: String, actual: String) {
        assertEquals(JsonParser.parseString(expected), JsonParser.parseString(actual))
    }

    private fun assertJsonEquals(message: String, expected: String, actual: String) {
        assertEquals(message, JsonParser.parseString(expected), JsonParser.parseString(actual))
    }

    private fun createView(evaluator: ResultExpressionEvaluator): DebugResultView {
        lateinit var view: DebugResultView
        ApplicationManager.getApplication().invokeAndWait {
            view = DebugResultView(
                project,
                moduleProvider = { ModuleManager.getInstance(project).modules.firstOrNull() },
                expressionEvaluator = evaluator,
                expressionExecutor = { it.run() },
                expressionErrorReporter = { expressionErrors += it }
            )
        }
        return view
    }

    private fun disposeView(view: DebugResultView) {
        ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(view) }
    }

    /** 同步假求值器：记录每条表达式实际使用的 `#root`。 */
    private class FakeEvaluator(
        private val results: Map<String, ResultExpressionOutcome> = emptyMap()
    ) : ResultExpressionEvaluator {

        val roots = ArrayList<String>()

        override fun evaluate(
            expression: String,
            rootJson: String,
            module: Module?
        ): ResultExpressionOutcome {
            roots += rootJson
            return results[expression] ?: ResultExpressionOutcome.failure("未知表达式：$expression")
        }
    }
}
