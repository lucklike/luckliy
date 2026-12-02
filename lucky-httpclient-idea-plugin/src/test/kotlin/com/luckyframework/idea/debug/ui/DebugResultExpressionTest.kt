package com.luckyframework.idea.debug.ui

import com.google.gson.JsonParser
import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.expr.ResultExpressionEvaluator
import com.luckyframework.idea.debug.expr.ResultExpressionOutcome
import com.luckyframework.idea.debug.expr.ResultJsonModel
import com.luckyframework.idea.debug.expr.ResultTypeCompletion
import com.luckyframework.idea.spel.completion.SpelCompletionAnalyzer
import com.luckyframework.idea.spel.completion.SpelCompletionMode
import java.awt.Component
import java.awt.Container
import javax.swing.JComponent
import javax.swing.JList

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

    override fun setUp() {
        super.setUp()
        addTypeStubs()
    }

    /** MockJdk 不含 java.lang/java.util 的常用类，T() 补全测试补上类型桩。 */
    private fun addTypeStubs() {
        myFixture.addFileToProject(
            "java/lang/Math.java",
            """
            package java.lang;

            public final class Math {

                public static final double PI = 3.141592653589793;

                public static final double E = 2.718281828459045;

                public static double max(double a, double b) {
                    return a;
                }

                public static int abs(int a) {
                    return a;
                }

                private Math() {
                }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "java/util/ArrayList.java",
            """
            package java.util;

            public class ArrayList<E> {

                public int size() {
                    return 0;
                }
            }
            """.trimIndent()
        )
        // 与 Math 同前缀的第二个候选：避免唯一候选项被平台自动插入后关闭 lookup
        myFixture.addFileToProject(
            "java/math/MathContext.java",
            """
            package java.math;

            public final class MathContext {

                public static final MathContext DECIMAL32 = new MathContext();

                public int getPrecision() {
                    return 0;
                }
            }
            """.trimIndent()
        )
    }

    fun `test expression entry is shown only for json results`() {
        val view = createView(FakeEvaluator())
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("demo.PageResult", "json", json, 3)
                assertTrue("JSON 结果应显示表达式图标", view.expressionToggleVisibleForTest())
                assertTrue("表达式图标应排在右侧工具栏第一个", view.expressionToggleFirstOnToolbarForTest())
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

    fun `test loading state clears the previous result and stops on arrival`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait {
                assertFalse(view.loadingShownForTest())

                view.showLoading("Invoking method…", "demo.Api#run")
                // 执行期间不保留上一次结果，只看加载卡片
                assertTrue(view.loadingShownForTest())
                assertEquals("", view.textForTest())
                assertTrue(view.loadingAnimationRunningForTest())
                assertEquals("Invoking method…" to "demo.Api#run", view.loadingTextsForTest())

                view.showSuccess("demo.PageResult", "json", json, 3)
                assertFalse("结果到达后离开加载卡片", view.loadingShownForTest())
                assertFalse("隐藏后动画必须停止", view.loadingAnimationRunningForTest())
                assertJsonEquals(json, view.textForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test expression bar keeps clear of the meta pills`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait {
                // 展开后的输入框圆角上边框不能被胶囊行压住
                assertTrue(
                    "表达式栏顶部应留出间距",
                    view.expressionBarTopInsetForTest() >= JBUI.scale(8)
                )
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

    fun `test last expression pill can be edited by double click`() {
        val filtered = """[{"id": 15, "projectName": "b"}]"""
        val evaluator = FakeEvaluator(
            mapOf(
                "#root.records.?[#this.id > 10]" to ResultExpressionOutcome.success(filtered),
                "#root.![#this.id]" to ResultExpressionOutcome.success("[15]")
            )
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            submit(view, "#root.records.?[#this.id > 10]")
            submit(view, "#root.![#this.id]")
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(2, view.expressionPillCountForTest())
                // 非栈顶胶囊不可编辑：前面表达式的结果被后续表达式依赖
                view.doubleClickExpressionPillForTest(0)
                assertEquals("双击前面的胶囊不改变表达式栈", 2, view.appliedExpressionsForTest().size)
                assertEquals("双击前面的胶囊不回填输入", "", view.expressionInputForTest())
            }

            ApplicationManager.getApplication().invokeAndWait {
                view.doubleClickExpressionPillForTest(1)
                assertEquals(
                    "取回最后一条后栈里只剩前一条",
                    listOf("#root.records.?[#this.id > 10]"),
                    view.appliedExpressionsForTest()
                )
                assertEquals(
                    "被取回的表达式回填输入框等待修改",
                    "#root.![#this.id]",
                    view.expressionInputForTest()
                )
                assertJsonEquals("编辑期间结果回退到上一条表达式", filtered, view.textForTest())
            }

            // 修改后重新提交：取回只是编辑入口，成功求值后重新回到栈顶
            submit(view, "#root.![#this.id]")
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(2, view.appliedExpressionsForTest().size)
                assertEquals("重新提交后清空输入", "", view.expressionInputForTest())
                assertJsonEquals("[15]", view.textForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test folded pills list earlier expressions for viewing`() {
        val expressions = listOf("#root.one", "#root.two", "#root.three", "#root.four", "#root.five")
        val evaluator = FakeEvaluator(
            expressions.mapIndexed { index, expression ->
                expression to ResultExpressionOutcome.success("${index + 1}")
            }.toMap()
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            expressions.forEach { submit(view, it) }
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(5, view.appliedExpressionsForTest().size)
                // `+2` 折叠提示 + 最后 3 条胶囊
                assertEquals(4, view.expressionPillCountForTest())
                assertEquals(
                    "只列出被折叠的前两条，顺序与应用顺序一致",
                    listOf("#root.one", "#root.two"),
                    view.hiddenExpressionPillsForTest()
                )

                // 下拉项与行内胶囊一致：圆角胶囊 + 语法着色 + 超长自动换行
                val renderer = FoldedExpressionPillRenderer(UIUtil.getLabelFont())
                val expression = "#root.split('\\n')"
                val cell = renderer.getListCellRendererComponent(JList(arrayOf(expression)), expression, 0, false, false)
                val text = UIUtil.findComponentOfType(cell as JComponent, WrappedExpressionText::class.java)
                assertNotNull("下拉项应是可换行的高亮文字组件", text)
                assertTrue("下拉项表达式应按 token 着色", text!!.pieceCountForTest() > 1)

                // 超长表达式宽度受弹窗上限约束，在胶囊内折行
                val longExpression =
                    "data.translated_text.?[#this.value.length() > 10].![#this.value.toUpperCase()]"
                val longCell = renderer.getListCellRendererComponent(
                    JList(arrayOf(longExpression)), longExpression, 0, false, false
                )
                val longText = UIUtil.findComponentOfType(longCell as JComponent, WrappedExpressionText::class.java)
                assertNotNull(longText)
                assertTrue(
                    "超长表达式应在胶囊内折行",
                    longText!!.lineCountForTest(longText.preferredSize.width) > 1
                )

                // 列表行高随换行增长，弹窗不再是固定单行高度
                val list = JList(arrayOf("#root", longExpression)).apply { cellRenderer = renderer }
                list.setSize(list.preferredSize)
                val shortHeight = list.getCellBounds(0, 0)!!.height
                val longHeight = list.getCellBounds(1, 1)!!.height
                assertTrue("超长列表项应换行并增高", longHeight > shortHeight)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test expression pills fold to half of the bar and restore when widened`() {
        val expressions = listOf(
            "#root.records[0].id",
            "#root.records[0].projectName",
            "#root.records.size()"
        )
        val evaluator = FakeEvaluator(
            expressions.mapIndexed { index, expression ->
                expression to ResultExpressionOutcome.success("${index + 1}")
            }.toMap()
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait { view.toggleExpressionBarForTest() }
            expressions.forEach { submit(view, it) }

            // 宽屏：三条胶囊都放得进一半宽度
            layoutExpressionBar(view, 2000)
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals("宽度足够时三条胶囊全部显示", expressions, view.visibleExpressionPillsForTest())
                assertEquals(3, view.expressionPillCountForTest())
                assertTrue(view.hiddenExpressionPillsForTest().isEmpty())
                assertTrue(
                    "胶囊行只占可用宽度的一半",
                    view.expressionPillsRowWidthForTest() <= view.expressionPillsBudgetForTest()
                )
            }

            // 收窄：胶囊超过一半后，更早的表达式折叠到 +N
            layoutExpressionBar(view, 500)
            ApplicationManager.getApplication().invokeAndWait {
                val budget = view.expressionPillsBudgetForTest()
                assertEquals(
                    "只保留最后一条",
                    listOf(expressions.last()),
                    view.visibleExpressionPillsForTest()
                )
                assertEquals(
                    "更早的表达式按顺序折叠到 +N",
                    expressions.dropLast(1),
                    view.hiddenExpressionPillsForTest()
                )
                assertEquals("胶囊数 = +N + 最后一条", 2, view.expressionPillCountForTest())
                assertTrue("胶囊行不能超出半宽预算", view.expressionPillsRowWidthForTest() <= budget)
                assertTrue("最后一条仍然可关闭", view.lastExpressionPillClosableForTest())
                assertTrue(
                    "最后一条胶囊必须完整落在半宽预算内",
                    (view.lastExpressionPillWidthForTest() ?: Int.MAX_VALUE) <= budget
                )
            }

            // 再拉宽：折叠数回落，三条重新出现
            layoutExpressionBar(view, 2000)
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals("拉宽后折叠数回落", expressions, view.visibleExpressionPillsForTest())
                assertTrue(view.hiddenExpressionPillsForTest().isEmpty())
                assertEquals(3, view.expressionPillCountForTest())
                assertEquals(
                    "宽度恢复后不再按像素截断",
                    expressions.last(),
                    view.lastExpressionPillTextForTest()
                )
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test single overwide expression is truncated to the half width budget`() {
        val longExpression =
            "normalBMI.split('-').![#this.trim()].![T(Double).parseDouble(#this)]"
        val evaluator = FakeEvaluator(
            mapOf(longExpression to ResultExpressionOutcome.success("18.5"))
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait { view.toggleExpressionBarForTest() }
            submit(view, longExpression)
            layoutExpressionBar(view, 400)
            ApplicationManager.getApplication().invokeAndWait {
                val budget = view.expressionPillsBudgetForTest()
                assertEquals(
                    "单条超宽表达式仍保留在胶囊行",
                    listOf(longExpression),
                    view.visibleExpressionPillsForTest()
                )
                assertTrue("胶囊行不能超出半宽预算", view.expressionPillsRowWidthForTest() <= budget)
                assertTrue(
                    "最后一条胶囊必须完整落在半宽预算内",
                    (view.lastExpressionPillWidthForTest() ?: Int.MAX_VALUE) <= budget
                )
                val text = view.lastExpressionPillTextForTest()
                assertNotNull("胶囊文本应可读取", text)
                assertTrue("超宽表达式按像素省略，实际：$text", text!!.endsWith("..."))
                assertTrue("截断后的文本应短于完整表达式", text.length < longExpression.length)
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

    fun `test input highlighter survives the editor rebuilt by submit`() {
        val evaluator = FakeEvaluator(
            mapOf("records" to ResultExpressionOutcome.success("[]"))
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait {
                view.toggleExpressionBarForTest()
                view.ensureExpressionEditorForTest()
                view.setExpressionInputForTest("records")
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(
                    "高亮器应挂在当前编辑器上",
                    view.expressionEditorForTest(),
                    view.expressionHighlighterEditorForTest()
                )
                assertTrue("首次输入应有高亮", view.expressionHighlightCountForTest() > 0)
            }

            // 提交后 setBusy(true/false) 经 setEnabled 触发 EditorTextField 重建编辑器，
            // 重建路径不回调 onEditorAdded，高亮器必须由 settings provider 重新安装
            submit(view, "records")

            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(
                    "编辑器重建后高亮器必须重装到新编辑器",
                    view.expressionEditorForTest(),
                    view.expressionHighlighterEditorForTest()
                )
                view.setExpressionInputForTest("records.?[id > 6]")
                assertTrue("重建后的输入仍需有高亮", view.expressionHighlightCountForTest() > 0)
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test long expression keeps one visible line in the input`() {
        val longExpression =
            "province + city + '（' + adcode + '）' + weather + ' ' + wind_power + '，' + temperature + '℃'"
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait {
                view.toggleExpressionBarForTest()
                view.ensureExpressionEditorForTest()
                view.setExpressionInputForTest(longExpression)
                // 模拟真实页面宽度：整页完成布局后滚动条的显隐才会被计算
                layoutDeep(view.component.apply { setSize(JBUI.scale(760), JBUI.scale(460)) })
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                val editor = view.expressionEditorForTest() ?: error("输入框编辑器未创建")
                val scrollPane = (editor as EditorEx).scrollPane
                assertTrue(
                    "长表达式应超出输入框宽度，测试场景必须触发横向滚动",
                    editor.contentComponent.preferredSize.width > scrollPane.viewport.width
                )
                assertFalse(
                    "单行输入框不能出现水平滚动条：滚动条会挤掉唯一可见的文本行",
                    scrollPane.horizontalScrollBar.isVisible
                )
                assertTrue(
                    "输入框视口高度必须至少能显示一行文本：" +
                        "visibleArea=${editor.scrollingModel.visibleArea}, lineHeight=${editor.lineHeight}, " +
                        "editorComponent=${editor.component.size}, viewport=${scrollPane.viewport.size}",
                    editor.scrollingModel.visibleArea.height >= editor.lineHeight
                )
            }
        } finally {
            disposeView(view)
        }
    }

    fun `test truncated body is marked on the kind label`() {
        val view = createView(FakeEvaluator())
        try {
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess(
                    "java.lang.String",
                    "text",
                    "<!DOCTYPE html><html><head><style></style></head></html>",
                    5,
                    truncated = true
                )
                assertTrue("HTML 结果应提供预览", view.htmlPreviewAvailableForTest())
                assertTrue(view.kindTextForTest(), view.kindTextForTest().contains("已截断"))
            }
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("java.lang.String", "text", "ok", 1)
                assertEquals("未截断的结果不带标记", "Txt", view.kindTextForTest())
            }
        } finally {
            disposeView(view)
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

    fun `test input border follows focus success and error states`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait {
                view.toggleExpressionBarForTest()
                view.ensureExpressionEditorForTest()
                assertEquals("空输入未聚焦时保持中性描边", SHELL_LINE, view.expressionBorderColorForTest())

                view.focusExpressionInputForTest(focused = true)
                assertEquals("空输入聚焦时显示蓝色焦点框", FOCUS_LINE, view.expressionBorderColorForTest())

                view.setExpressionInputForTest("records.?[id > 6]")
                assertEquals(
                    "语法正确时描边变绿，优先于焦点蓝",
                    SUCCESS_LINE,
                    view.expressionBorderColorForTest()
                )

                view.focusExpressionInputForTest(focused = false)
                assertEquals("语法正确时失焦仍保持绿色", SUCCESS_LINE, view.expressionBorderColorForTest())

                view.setExpressionInputForTest("#root.")
                assertEquals("语法错误优先显示红色", SYNTAX_ERROR_LINE, view.expressionBorderColorForTest())

                view.setExpressionInputForTest("")
                assertEquals("清空并失焦后回到中性描边", SHELL_LINE, view.expressionBorderColorForTest())

                view.focusExpressionInputForTest(focused = true)
                assertEquals("清空后聚焦回到蓝色焦点框", FOCUS_LINE, view.expressionBorderColorForTest())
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
        val collectionMethods = ResultJsonModel.methodsOf(records).map { it.name }
        assertTrue("集合应补全 List 方法", "size" in collectionMethods)
        assertTrue("集合应补全 List 方法", "get" in collectionMethods)
        // 运行时是 ArrayList：Collection 的 stream/forEach/iterator 也能调用
        assertTrue("集合应补全 Collection 方法", "stream" in collectionMethods)
        assertTrue("集合应补全 Collection 方法", "forEach" in collectionMethods)
        assertTrue("集合应补全 Collection 方法", "iterator" in collectionMethods)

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

    fun `test type parenthesis and type reference are recognized`() {
        val analyzer = SpelCompletionAnalyzer()
        val typeText = "#root.records.![T("
        val typeSite = analyzer.analyzeBare(typeText, typeText.length)
        assertNotNull("T( 之后应是类型位置", typeSite)
        assertEquals(SpelCompletionMode.TYPE, typeSite!!.mode)
        assertEquals("", typeSite.typePrefix)

        val memberText = "#root.records.![T(Math)."
        val memberSite = analyzer.analyzeBare(memberText, memberText.length)
        assertNotNull("T(Math). 之后应是成员位置", memberSite)
        assertEquals(SpelCompletionMode.MEMBER, memberSite!!.mode)
        assertEquals("T(Math)", memberSite.qualifier)
    }

    fun `test T parenthesis completes common types with simple insert name`() {
        val candidates = ResultTypeCompletion(project).typeCandidates("Ma", "")
        val math = candidates.firstOrNull { it.qualifiedName == "java.lang.Math" }
        assertNotNull("T( 内应补全 java.lang.Math", math)
        assertEquals("常用纯计算包类型插入短名", "Math", math!!.insertText)
        // 前缀命中排在仅包含命中之前：Math 在 MathContext 前面
        val mathIndex = candidates.indexOf(math)
        val contextIndex = candidates.indexOfFirst { it.qualifiedName == "java.lang.MathContext" }
        if (contextIndex >= 0) {
            assertTrue("前缀命中应排在包含命中之前", mathIndex < contextIndex)
        }
    }

    fun `test T parenthesis completes qualified names after package prefix`() {
        val candidates = ResultTypeCompletion(project).typeCandidates("Ar", "java.util.")
        val arrayList = candidates.firstOrNull { it.qualifiedName == "java.util.ArrayList" }
        assertNotNull("已输入的包前缀内应补全 ArrayList", arrayList)
        assertEquals("已输入的包前缀不重复插入", "ArrayList", arrayList!!.insertText)
        assertFalse(
            "子包类型不匹配直接包前缀",
            candidates.any { it.qualifiedName == "java.util.concurrent.ArrayBlockingQueue" }
        )
    }

    fun `test T type reference lists only public static members`() {
        val completion = ResultTypeCompletion(project)
        val members = completion.staticMembers("Math")
        assertTrue("应包含静态常量 PI", members.any { it.name == "PI" && it.signature == null })
        val max = members.firstOrNull { it.name == "max" }
        assertNotNull("应包含静态方法 max", max)
        assertNotNull("方法候选应携带签名", max!!.signature)
        assertFalse(
            "实例成员不应出现",
            members.any { it.name == "getClass" || it.name == "toString" }
        )
        assertTrue(
            "全限定名与短名等价",
            completion.staticMembers("java.lang.Math").any { it.name == "PI" }
        )
        assertTrue("未知类型不应抛异常", completion.staticMembers("NoSuchTypeXyz").isEmpty())
    }

    fun `test T parenthesis offers types in the expression editor`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait { view.toggleExpressionBarForTest() }
            val editor = view.ensureExpressionEditorForTest()
            assertNotNull("表达式编辑器应已创建", editor)
            replaceInput(editor!!, "#root.records.![T(Ma")
            ApplicationManager.getApplication().invokeAndWait {
                editor.caretModel.moveToOffset(editor.document.textLength)
                CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val lookup = LookupManager.getActiveLookup(editor)
            assertNotNull("T( 内应弹出类型补全", lookup)
            val strings = lookup!!.items.map { it.lookupString }
            assertTrue("应补全 Math，实际：$strings", "Math" in strings)
            ApplicationManager.getApplication().invokeAndWait { LookupManager.hideActiveLookup(project) }
        } finally {
            disposeView(view)
        }
    }

    fun `test T type reference offers static members in the expression editor`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait { view.toggleExpressionBarForTest() }
            val editor = view.ensureExpressionEditorForTest()
            assertNotNull("表达式编辑器应已创建", editor)
            replaceInput(editor!!, "#root.records.![T(Math).")
            ApplicationManager.getApplication().invokeAndWait {
                editor.caretModel.moveToOffset(editor.document.textLength)
                CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val lookup = LookupManager.getActiveLookup(editor)
            assertNotNull("T(Math). 后应弹出静态成员补全", lookup)
            val strings = lookup!!.items.map { it.lookupString }
            assertTrue("应补全静态常量 PI，实际：$strings", "PI" in strings)
            assertTrue("应补全静态方法 max，实际：$strings", "max" in strings)
            assertFalse("实例方法不应出现，实际：$strings", "getClass" in strings)
            ApplicationManager.getApplication().invokeAndWait { LookupManager.hideActiveLookup(project) }
        } finally {
            disposeView(view)
        }
    }

    /** 按父先子后的顺序手动布局：测试窗口未显示，validate 不会触发真实布局。 */
    private fun layoutDeep(component: Component) {
        if (component is Container) {
            component.invalidate()
            component.doLayout()
            component.components.forEach { layoutDeep(it) }
        }
    }

    /**
     * 按给定宽度完成一次整页布局：宽度变化后胶囊行按半宽预算重新折叠。
     *
     * 组件尺寸变化事件（componentResized）是异步投递的，必须把事件队列一并清空，
     * 否则重新折叠不会发生。
     */
    private fun layoutExpressionBar(view: DebugResultView, width: Int) {
        ApplicationManager.getApplication().invokeAndWait {
            layoutDeep(view.component.apply { setSize(JBUI.scale(width), JBUI.scale(460)) })
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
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
