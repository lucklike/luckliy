package com.luckyframework.idea.debug.ui

import com.google.gson.JsonParser
import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementPresentation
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
import com.luckyframework.idea.debug.DebugRenderLimits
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

    /**
     * 求值动画做在表达式胶囊内部：提交后表达式先变成尾部待定胶囊，
     * 胶囊内部循环扫光；结果回来后才落定为正式胶囊。
     *
     * 求值任务交给暂存执行器，模拟异步求值期间观察待定胶囊。
     */
    fun `test pending capsule shimmers inside while evaluating and settles on result`() {
        val evaluator = FakeEvaluator(
            mapOf("#root.records" to ResultExpressionOutcome.success("""[{"id": 15}]"""))
        )
        val queued = ArrayList<Runnable>()
        val view = createView(evaluator) { queued += it }
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait {
                view.setExpressionInputForTest("#root.records")
                view.submitExpressionForTest()
                assertEquals(
                    "求值中表达式改成尾部待定胶囊",
                    "#root.records",
                    view.pendingExpressionPillTextForTest()
                )
                assertTrue(
                    "待定胶囊内部应循环扫光",
                    view.pendingExpressionPillAnimatingForTest()
                )
                assertTrue("求值中还没有正式胶囊", view.appliedExpressionsForTest().isEmpty())
            }

            ApplicationManager.getApplication().invokeAndWait { queued.single().run() }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                assertNull("成功后待定胶囊被正式胶囊接替", view.pendingExpressionPillTextForTest())
                assertEquals(listOf("#root.records"), view.appliedExpressionsForTest())
                assertEquals(1, view.expressionPillCountForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    /**
     * 大结果先美化再上屏：第一帧就是多行缩进 JSON，落定扫光收尾后
     * 正文不再整篇替换，不会出现「紧凑 JSON 闪现、动画结束后才跳成美化格式」。
     */
    fun `test large expression result is beautified before it is shown`() {
        val large = (1..800).joinToString(",", "[", "]") { index ->
            """{"id":$index,"name":"record-$index","note":"${"x".repeat(16)}"}"""
        }
        assertTrue("测试正文应超过同步格式化阈值", large.length > 20_000)
        val evaluator = FakeEvaluator(mapOf("#root.records" to ResultExpressionOutcome.success(large)))
        val view = createView(evaluator)
        try {
            showJson(view)
            submit(view, "#root.records")
            var first = ""
            ApplicationManager.getApplication().invokeAndWait {
                first = view.textForTest()
                assertTrue("大结果首次上屏就应是多行 JSON", first.contains("\n"))
                assertTrue("大结果首次上屏就应带缩进", first.contains("\n  {"))
                assertJsonEquals("美化不改变数据内容", large, first)
            }
            // 落定收尾（测试窗口不显示，收尾立即执行）后正文保持不动：不再有第二次整篇替换
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals("落定后正文不再变化", first, view.textForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    /**
     * 关闭最后一条胶囊：点 × 先同步还原结果（文本切换等重活先做掉），
     * 再播放胶囊内部的反向扫光与淡出；动画期间胶囊保持在原位，
     * 动画结束后胶囊行按新模型重建；重复点击不重复出栈。
     */
    fun `test closing capsule fades out while result rolls back`() {
        val evaluator = FakeEvaluator(
            mapOf("#root.records" to ResultExpressionOutcome.success("""[{"id": 15}]"""))
        )
        val view = createView(evaluator)
        try {
            showJson(view)
            submit(view, "#root.records")
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals(1, view.appliedExpressionsForTest().size)

                view.closeLastExpressionAnimatedForTest()
                assertTrue("关闭动画开始", view.expressionPillClosingForTest())
                assertTrue("数据立即回退，动画随后开始", view.appliedExpressionsForTest().isEmpty())
                assertEquals("动画期间胶囊仍在原位淡出", 1, view.expressionPillCountForTest())

                view.closeLastExpressionAnimatedForTest()
                assertTrue("重复点击不重复出栈", view.appliedExpressionsForTest().isEmpty())

                view.finishExpressionPillExitForTest()
                assertFalse("退场结束后动画收场", view.expressionPillClosingForTest())
                assertEquals("退场后胶囊行按新模型清空", 0, view.expressionPillCountForTest())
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
        // 重复多段，确保远超输入框宽度：不同字体/DPI 下单段可能刚好放得下，
        // 那样“超宽”前置条件不成立，测试就测不到横向滚动行为
        val segment =
            "province + city + '（' + adcode + '）' + weather + ' ' + wind_power + '，' + temperature + '℃'"
        val longExpression = (1..4).joinToString(" + ") { segment }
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
                    "长表达式应超出输入框宽度，测试场景必须触发横向滚动：" +
                        "content=${editor.contentComponent.preferredSize.width}, " +
                        "viewport=${scrollPane.viewport.width}, " +
                        "editor=${editor.component.size}, chars=${editor.document.textLength}",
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

    /**
     * 求值器抛出 Error（如 Gson 反射访问 Stream 内部字段失败）时，
     * 输入框必须从 busy 的禁用态恢复，不能变成灰色不可编辑。
     */
    fun `test evaluator crash restores input instead of leaving it disabled`() {
        var calls = 0
        val evaluator = ResultExpressionEvaluator { _, _, _ ->
            calls++
            throw StackOverflowError("模拟流序列化失败")
        }
        val view = createView(evaluator)
        try {
            showJson(view)
            submit(view, "#root.stream()")
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals("求值异常应转成弹窗提示", listOf("模拟流序列化失败"), expressionErrors)
                assertEquals("失败时保留输入便于修改", "#root.stream()", view.expressionInputForTest())
                assertTrue(
                    "输入框必须恢复可编辑，不能停在 busy 的禁用态",
                    view.ensureExpressionEditorForTest()?.contentComponent?.isEnabled == true
                )
            }
            // busy 已复位：再次提交仍会进入求值，而不是被丢弃
            submit(view, "#root.stream()")
            assertEquals("第二次提交不应被 busy 吞掉", 2, calls)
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
        // stream/forEach 依赖 lambda 或匿名内部类，SpEL 无法书写，不再出现在补全里
        assertFalse("不应补全依赖 lambda 的 stream", "stream" in collectionMethods)
        assertFalse("不应补全依赖 lambda 的 parallelStream", "parallelStream" in collectionMethods)
        assertFalse("不应补全依赖 lambda 的 forEach", "forEach" in collectionMethods)
        assertFalse("不应补全无法继续链式取值的 iterator", "iterator" in collectionMethods)
        assertTrue("集合应补全开箱方法 count", "count" in collectionMethods)
        assertTrue("集合应补全开箱方法 distinct", "distinct" in collectionMethods)
        assertTrue("集合应补全开箱方法 order", "order" in collectionMethods)
        assertTrue("集合应补全开箱方法 orderDesc", "orderDesc" in collectionMethods)
        assertTrue("集合应补全开箱方法 groupBy", "groupBy" in collectionMethods)
        assertTrue("集合应补全开箱方法 orderBy", "orderBy" in collectionMethods)
        assertTrue("集合应补全开箱方法 orderByDesc", "orderByDesc" in collectionMethods)
        assertTrue("集合应补全开箱方法 distinctBy", "distinctBy" in collectionMethods)
        assertTrue("集合应补全开箱方法 first", "first" in collectionMethods)
        assertTrue("集合应补全开箱方法 last", "last" in collectionMethods)
        assertTrue("集合应补全开箱方法 join", "join" in collectionMethods)
        assertTrue("集合应补全开箱方法 reverse", "reverse" in collectionMethods)
        assertTrue("集合应补全开箱方法 limit", "limit" in collectionMethods)
        assertTrue("集合应补全开箱方法 skip", "skip" in collectionMethods)
        assertTrue("集合应补全开箱方法 flatten", "flatten" in collectionMethods)
        assertTrue("集合应补全 toJson", "toJson" in collectionMethods)
        assertTrue("集合应补全 sumBy", "sumBy" in collectionMethods)
        assertTrue("集合应补全 averageBy", "averageBy" in collectionMethods)
        assertTrue("集合应补全 maxBy", "maxBy" in collectionMethods)
        assertTrue("集合应补全 minBy", "minBy" in collectionMethods)
        assertTrue("集合应补全 countBy", "countBy" in collectionMethods)
        assertTrue("集合应补全 takeLast", "takeLast" in collectionMethods)
        assertTrue("集合应补全 dropLast", "dropLast" in collectionMethods)
        assertTrue("集合应补全 elementAt", "elementAt" in collectionMethods)
        assertTrue("集合应补全 chunk", "chunk" in collectionMethods)
        assertTrue("集合应补全 union", "union" in collectionMethods)
        assertTrue("集合应补全 intersect", "intersect" in collectionMethods)
        assertTrue("集合应补全 difference", "difference" in collectionMethods)
        assertTrue("集合应补全 jsonPath", "jsonPath" in collectionMethods)
        assertTrue("集合应补全 toJsonPretty", "toJsonPretty" in collectionMethods)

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

        // 数值投影可直接聚合，无需 stream()
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("records.![id].sum()"))
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("records.![id].average()"))
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("records.![id].max()"))
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("records.![id].min()"))
        assertTrue(model.resolve("records.order()") is ResultJsonModel.ArrayNode)
        assertTrue(model.resolve("records.orderDesc()") is ResultJsonModel.ArrayNode)
        assertTrue(model.resolve("records.orderBy('id')") is ResultJsonModel.ArrayNode)
        assertTrue("排序/分页后仍是集合", model.resolve("records.limit(2)") is ResultJsonModel.ArrayNode)
        assertTrue("首元素应是对象", model.resolve("records.first()") is ResultJsonModel.ObjectNode)
        assertTrue(model.resolve("records.distinct()") is ResultJsonModel.ArrayNode)
        assertTrue(
            "多字段排序仍返回集合",
            model.resolve("records.order('id', 'projectName')") is ResultJsonModel.ArrayNode
        )
        assertTrue(
            "多字段降序仍返回集合",
            model.resolve("records.orderDesc('id', 'projectName')") is ResultJsonModel.ArrayNode
        )
        assertTrue(
            "多字段去重仍返回集合",
            model.resolve("records.distinct('id', 'projectName')") is ResultJsonModel.ArrayNode
        )
        assertTrue("分组结果是 Map", model.resolve("records.groupBy('projectName')") is ResultJsonModel.MapNode)
        assertTrue(
            "多字段分组结果仍是 Map",
            model.resolve("records.groupBy('id', 'projectName')") is ResultJsonModel.MapNode
        )
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            model.resolve("records.join(',')"))
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            model.resolve("records.toJson()"))
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("records.sumBy('id')"))
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("records.averageBy('id')"))
        assertTrue("maxBy 应返回元素对象", model.resolve("records.maxBy('id')") is ResultJsonModel.ObjectNode)
        assertTrue("最终值仍是元素对象", model.resolve("records.minBy('id')") is ResultJsonModel.ObjectNode)
        assertTrue("elementAt 应返回元素对象", model.resolve("records.elementAt(1)") is ResultJsonModel.ObjectNode)
        assertTrue("分块结果仍是集合", model.resolve("records.chunk(2)") is ResultJsonModel.ArrayNode)
        assertTrue(
            "chunk 的元素也是集合",
            (model.resolve("records.chunk(2)") as ResultJsonModel.ArrayNode).element is ResultJsonModel.ArrayNode
        )
        assertEquals(ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("records.maxBy('id').id"))

        // 流方法依赖 lambda，模型不再识别，避免补全误导（运行时仍兼容旧表达式）
        assertNull("模型不应再识别 stream()", model.resolve("records.![id].stream()"))
        assertNull(
            "字符串投影不应补全数值聚合",
            model.resolve("records.![projectName].sum()")
        )

        val stringNode = ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING))
        val stringMethods = ResultJsonModel.methodsOf(stringNode).map { it.name }
        assertTrue("字符串应补全 JDK 方法", "substring" in stringMethods)
        assertTrue("字符串应补全 JDK 方法", "toUpperCase" in stringMethods)
        assertTrue("字符串应补全 toJson", "toJson" in stringMethods)
        assertTrue("字符串应补全 fromJson", "fromJson" in stringMethods)
        assertTrue("字符串应补全 base64", "base64" in stringMethods)
        assertTrue("字符串应补全 base64Decode", "base64Decode" in stringMethods)
        assertTrue("字符串应补全 urlEncode", "urlEncode" in stringMethods)
        assertTrue("字符串应补全 urlDecode", "urlDecode" in stringMethods)
        assertTrue("字符串应补全 md5", "md5" in stringMethods)
        assertTrue("字符串应补全 sha1", "sha1" in stringMethods)
        assertTrue("字符串应补全 sha256", "sha256" in stringMethods)
        assertTrue("字符串应补全 hex", "hex" in stringMethods)
        assertTrue("字符串应补全 take", "take" in stringMethods)
        assertTrue("字符串应补全 substringAfter", "substringAfter" in stringMethods)
        assertTrue("字符串应补全 replaceAll", "replaceAll" in stringMethods)
        assertTrue("字符串应补全 toInt", "toInt" in stringMethods)
        assertTrue("字符串应补全 formatNumber", "formatNumber" in stringMethods)
        assertTrue("字符串应补全 formatTime", "formatTime" in stringMethods)
        assertTrue("字符串应补全 toTimestamp", "toTimestamp" in stringMethods)
        assertTrue("字符串应补全 drop", "drop" in stringMethods)
        assertTrue("字符串应补全 toCamel", "toCamel" in stringMethods)
        assertTrue("字符串应补全 find", "find" in stringMethods)
        assertTrue("字符串应补全 findAll", "findAll" in stringMethods)
        assertTrue("字符串应补全 extract", "extract" in stringMethods)
        assertTrue("字符串应补全 isEmail", "isEmail" in stringMethods)
        assertTrue("字符串应补全 toDateString", "toDateString" in stringMethods)
        assertTrue("字符串应补全 prettyJson", "prettyJson" in stringMethods)
        assertTrue("字符串应补全 jsonPath", "jsonPath" in stringMethods)
        assertTrue(
            "findAll 应返回字符串数组",
            model.resolve("#root.records[0].projectName.findAll('a')") is ResultJsonModel.ArrayNode
        )
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            model.resolve("#root.records[0].projectName.take(1)")
        )
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            model.resolve("#root.records[0].projectName.formatTime('yyyy')")
        )

        val numberMethods = ResultJsonModel.methodsOf(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER))
        ).map { it.name }
        assertTrue("数值应补全取整方法 round", "round" in numberMethods)
        assertTrue("数值应补全取整方法 floor", "floor" in numberMethods)
        assertTrue("数值应补全取整方法 ceil", "ceil" in numberMethods)
        assertTrue("数值应补全取整方法 truncate", "truncate" in numberMethods)
        assertTrue("数值应补全格式方法 toFixed", "toFixed" in numberMethods)
        assertTrue("数值应补全格式方法 percent", "percent" in numberMethods)
        assertTrue("数值应补全时间格式化", "formatTime" in numberMethods)
        assertTrue("数值应补全绝对值 abs", "abs" in numberMethods)
        assertTrue("数值应补全区间 clamp", "clamp" in numberMethods)
        assertTrue("数值应补全取整方向 roundUp", "roundUp" in numberMethods)
        assertTrue("数值应补全取整方向 roundDown", "roundDown" in numberMethods)
        assertTrue("数值应补全整数判定 isInteger", "isInteger" in numberMethods)
        assertTrue("数值应补全 toPlainString", "toPlainString" in numberMethods)
        assertTrue("数值应补全千分位 thousands", "thousands" in numberMethods)
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.BOOLEAN)),
            model.resolve("#root.records[0].id.between(1, 10)")
        )
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("#root.records[0].id.round()")
        )

        val mapMethods = ResultJsonModel.methodsOf(model.root).map { it.name }
        assertTrue("Map 应补全 JDK 方法", "keySet" in mapMethods)
        assertTrue("Map 应补全 JDK 方法", "containsKey" in mapMethods)
        assertTrue("Map 应补全 getOrDefault", "getOrDefault" in mapMethods)
        assertTrue("Map 应补全 toJson", "toJson" in mapMethods)
        assertTrue("Map 应补全 md5", "md5" in mapMethods)
        assertTrue("Map 应补全 containsValue", "containsValue" in mapMethods)
        assertTrue("Map 应补全 jsonPath", "jsonPath" in mapMethods)
        assertTrue("Map 应补全 toJsonPretty", "toJsonPretty" in mapMethods)
        assertEquals(
            "jsonPath 应按字面量路径推导出具体类型",
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            model.resolve("#root.jsonPath('$.records[0].id')")
        )
    }

    fun `test map selection and projection treat this as map entry`() {
        val model = ResultJsonModel.parse(json)!!

        // 根对象在运行期是 Map：过滤保持 Map，投影的 #this 是 Map.Entry
        assertTrue(
            "Map 过滤后仍应是 Map",
            model.resolve("#root.?[#this.key == 'records']") is ResultJsonModel.ObjectNode
        )
        val entries = model.resolve("#root.![#this]") as ResultJsonModel.ArrayNode
        assertTrue("投影元素应是 Map.Entry", entries.element is ResultJsonModel.EntryNode)

        // 过滤条件内的 #this 与投影一致，同样是 Map.Entry
        val filterText = "#root.?[#this."
        val filterSite = SpelCompletionAnalyzer().analyzeBare(filterText, filterText.length)!!
        assertTrue(
            "过滤条件内的 #this 也应是 Map.Entry",
            model.resolveElement(filterSite.elementScopes) is ResultJsonModel.EntryNode
        )

        // #this.key 恒为 String，#this.value 是值的合并结构
        val keys = model.resolve("#root.![#this.key]") as ResultJsonModel.ArrayNode
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            keys.element
        )
        val values = model.resolve("#root.![#this.value]") as ResultJsonModel.ArrayNode
        assertTrue("records 字段值是数组", values.element is ResultJsonModel.ArrayNode)

        // groupBy 单字段返回 Map<String, List<E>>：value 可继续投影到记录字段
        val text = "records.groupBy('projectName').![#this."
        val site = SpelCompletionAnalyzer().analyzeBare(text, text.length)!!
        val element = model.resolveElement(site.elementScopes)
        assertTrue("groupBy 的元素也应是 Map.Entry", element is ResultJsonModel.EntryNode)
        val entry = element as ResultJsonModel.EntryNode
        assertEquals(
            "Map 的键恒为 String",
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            entry.key
        )
        val grouped = entry.value as ResultJsonModel.ArrayNode
        assertTrue("groupBy 的值是原元素列表", grouped.element is ResultJsonModel.ObjectNode)

        // #this.key/#this.value 成员解析
        assertEquals(keys.element, model.resolve("#this.key", entry))
        assertTrue(model.resolve("#this.value", entry) is ResultJsonModel.ArrayNode)
    }

    fun `test groupBy fields and entrySet keep map entry semantics`() {
        val model = ResultJsonModel.parse(json)!!

        // 多字段 groupBy 逐层嵌套 Map：内层投影的 #this 才是键值对
        val nested = model.resolve("records.groupBy('projectName', 'id')") as ResultJsonModel.MapNode
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            nested.key
        )
        val inner = nested.value as ResultJsonModel.MapNode
        assertTrue("第二层仍是 Map", inner.value is ResultJsonModel.ArrayNode)

        val text = "records.groupBy('projectName', 'id').![#this.value.![#this."
        val site = SpelCompletionAnalyzer().analyzeBare(text, text.length)!!
        val element = model.resolveElement(site.elementScopes)
        assertTrue("多字段分组内层元素应为 Map.Entry", element is ResultJsonModel.EntryNode)
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            (element as ResultJsonModel.EntryNode).key
        )

        // entrySet() 必须返回 Map.Entry，才能继续补全 key/value
        val keys = model.resolve("#root.entrySet().![#this.key]") as ResultJsonModel.ArrayNode
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            keys.element
        )
        val values = model.resolve("#root.entrySet().![#this.value]") as ResultJsonModel.ArrayNode
        assertTrue("根 Map 的值是 records 数组的合并结构", values.element is ResultJsonModel.ArrayNode)
        val entry = model.resolve("#root.entrySet()[0]") as ResultJsonModel.EntryNode
        val entryMethods = ResultJsonModel.methodsOf(entry).map { it.name }
        assertTrue("Entry 应提供 getKey", "getKey" in entryMethods)
        assertTrue("Entry 应提供 getValue", "getValue" in entryMethods)
        assertFalse("Entry 不应提供 Map 的 get", "get" in entryMethods)
    }

    fun `test nested arrays and map in map keep this semantics`() {
        val model = ResultJsonModel.parse(
            """
            {
              "matrix": [[{"id": 1}]],
              "groups": {
                "a": {"x": {"y": 1}},
                "b": {"x": {"y": 2}}
              }
            }
            """.trimIndent()
        )!!

        // 嵌套数组：外层投影的 #this 是内层数组，内层投影的 #this 才是对象元素
        val matrix = model.resolve("#root.matrix.![#this.![#this.id]]") as ResultJsonModel.ArrayNode
        val rows = matrix.element as ResultJsonModel.ArrayNode
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            rows.element
        )

        // Map 套 Map：外层 #this.value 是内层 Map，继续投影得到内层 Entry
        val values = model.resolve("#root.groups.![#this.value.x.y]") as ResultJsonModel.ArrayNode
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            values.element
        )
        val text = "#root.groups.![#this.value.x.![#this."
        val site = SpelCompletionAnalyzer().analyzeBare(text, text.length)!!
        val element = model.resolveElement(site.elementScopes)
        assertTrue("内层 Map 的元素应为 Map.Entry", element is ResultJsonModel.EntryNode)
        val entry = element as ResultJsonModel.EntryNode
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING)),
            entry.key
        )
        assertEquals(
            ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER)),
            entry.value
        )
    }

    fun `test builtin methods infer result types from arguments`() {
        val model = ResultJsonModel.parse(json)!!
        val number = ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NUMBER))
        val string = ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.STRING))
        val nullNode = ResultJsonModel.ScalarNode(setOf(ResultJsonModel.ScalarKind.NULL))

        // jsonPath：按字面量路径在接收者结构上导航，而不是一律返回 Object
        assertEquals(number, model.resolve("#root.jsonPath('$.records[0].id')"))
        assertEquals(string, model.resolve("#root.jsonPath('$.records[0].projectName')"))
        assertEquals(number, model.resolve("#root.jsonPath(\"$.records[1].id\")"))
        assertTrue(
            "路径指向数组时应返回 List",
            model.resolve("#root.jsonPath('$.records')") is ResultJsonModel.ArrayNode
        )
        assertTrue(
            "路径指向对象时应保留字段结构",
            model.resolve("#root.jsonPath('$.records[0]')") is ResultJsonModel.ObjectNode
        )
        assertEquals(
            "路径缺失时运行期返回 null",
            nullNode,
            model.resolve("#root.jsonPath('$.missing')")
        )
        assertEquals(number, model.resolve("records.jsonPath('[0].id')"))

        // fromJson：字符串字面量按 JSON 解析出具体结构
        assertEquals(number, model.resolve("'{\"id\":1}'.fromJson().id"))
        assertTrue(
            "fromJson 应解析出嵌套数组",
            model.resolve("'{\"id\":1,\"tags\":[\"a\"]}'.fromJson().tags") is ResultJsonModel.ArrayNode
        )
        assertEquals(
            "纯文本在 lenient 模式下仍解析为字符串",
            string,
            model.resolve("'abc'.fromJson()")
        )
        assertTrue(
            "非法 JSON 无法推导",
            model.resolve("'{invalid'.fromJson()") is ResultJsonModel.Unknown
        )
        assertTrue(
            "普通字符串字段内容未知，不能假定是 JSON",
            model.resolve("#root.records[0].projectName.fromJson()") is ResultJsonModel.Unknown
        )
        assertTrue(
            "普通字符串字段的 jsonPath 同样无法推导",
            model.resolve("#root.records[0].projectName.jsonPath('$.a')") is ResultJsonModel.Unknown
        )

        // get/getOrDefault：按字面量 key 取具体字段或默认值
        assertTrue(
            "get('records') 应返回数组",
            model.resolve("#root.get('records')") is ResultJsonModel.ArrayNode
        )
        assertEquals(nullNode, model.resolve("#root.get('missing')"))
        assertEquals(number, model.resolve("#root.getOrDefault('missing', 0)"))
        assertTrue(
            "默认值决定 getOrDefault 的回退结构",
            model.resolve("#root.getOrDefault('missing', {a: 1})") is ResultJsonModel.ObjectNode
        )
        assertTrue(
            "数组 get(int) 仍返回元素",
            model.resolve("records.get(0)") is ResultJsonModel.ObjectNode
        )

        // union：合并两侧集合的元素结构
        val union = model.resolve("records.union(records.?[id > 6])")
        assertTrue("union 仍返回集合", union is ResultJsonModel.ArrayNode)
        assertTrue(
            "union 的元素结构来自两侧集合",
            (union as ResultJsonModel.ArrayNode).element is ResultJsonModel.ObjectNode
        )
        assertTrue(
            "实参不是集合时保持接收者结构",
            model.resolve("records.union('abc')") is ResultJsonModel.ArrayNode
        )
    }

    fun `test map entry this offers key and value completion`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait { view.toggleExpressionBarForTest() }
            val editor = view.ensureExpressionEditorForTest()
            assertNotNull("表达式编辑器应已创建", editor)
            replaceInput(editor!!, "#root.![#this.")
            ApplicationManager.getApplication().invokeAndWait {
                editor.caretModel.moveToOffset(editor.document.textLength)
                CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val lookup = LookupManager.getActiveLookup(editor)
            assertNotNull("Map.Entry 的成员补全应弹出", lookup)
            val strings = lookup!!.items.map { it.lookupString }
            assertTrue("应补全 key，实际：$strings", "key" in strings)
            assertTrue("应补全 value，实际：$strings", "value" in strings)
            assertFalse("Entry 不应出现 Map 的 get，实际：$strings", "get" in strings)
            ApplicationManager.getApplication().invokeAndWait { LookupManager.hideActiveLookup(project) }
        } finally {
            disposeView(view)
        }
    }

    fun `test groupBy value element offers record fields`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait { view.toggleExpressionBarForTest() }
            val editor = view.ensureExpressionEditorForTest()
            assertNotNull("表达式编辑器应已创建", editor)
            replaceInput(editor!!, "records.groupBy('projectName').![#this.value.![#this.")
            ApplicationManager.getApplication().invokeAndWait {
                editor.caretModel.moveToOffset(editor.document.textLength)
                CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val lookup = LookupManager.getActiveLookup(editor)
            assertNotNull("groupBy 值的元素补全应弹出", lookup)
            val strings = lookup!!.items.map { it.lookupString }
            assertTrue("应补全记录字段 id，实际：$strings", "id" in strings)
            assertTrue("应补全记录字段 projectName，实际：$strings", "projectName" in strings)
            ApplicationManager.getApplication().invokeAndWait { LookupManager.hideActiveLookup(project) }
        } finally {
            disposeView(view)
        }
    }

    fun `test groupBy entry value shows list type`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait { view.toggleExpressionBarForTest() }
            val editor = view.ensureExpressionEditorForTest()
            assertNotNull("表达式编辑器应已创建", editor)
            // 与截图一致：groupBy 后的 Entry 直接用于内联 Map，value 应是原始记录列表
            replaceInput(editor!!, "records.groupBy('id').![{id:#this.key, count:#this.v")
            ApplicationManager.getApplication().invokeAndWait {
                editor.caretModel.moveToOffset(editor.document.textLength)
                CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val lookup = LookupManager.getActiveLookup(editor)
            assertNotNull("Entry 的成员补全应弹出", lookup)
            val value = lookup!!.items.firstOrNull { it.lookupString == "value" }
            assertNotNull("应补全 value，实际：${lookup.items.map { it.lookupString }}", value)
            assertEquals("groupBy 的 value 是记录列表", "List", value!!.typeText())
            val getValue = lookup.items.firstOrNull { it.lookupString == "getValue" }
            assertNotNull("应补全 getValue", getValue)
            assertEquals("getValue() 的返回类型也是记录列表", "List", getValue!!.typeText())
            ApplicationManager.getApplication().invokeAndWait { LookupManager.hideActiveLookup(project) }
        } finally {
            disposeView(view)
        }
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

    fun `test collection completion offers builtin methods and hides stream`() {
        val view = createView(FakeEvaluator())
        try {
            showJson(view)
            ApplicationManager.getApplication().invokeAndWait { view.toggleExpressionBarForTest() }
            val editor = view.ensureExpressionEditorForTest()
            assertNotNull("表达式编辑器应已创建", editor)
            replaceInput(editor!!, "#root.records.")
            ApplicationManager.getApplication().invokeAndWait {
                editor.caretModel.moveToOffset(editor.document.textLength)
                CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val lookup = LookupManager.getActiveLookup(editor)
            assertNotNull("records. 后应弹出集合补全", lookup)
            val strings = lookup!!.items.map { it.lookupString }
            assertTrue("应补全 order，实际：$strings", "order" in strings)
            assertTrue("应补全 orderDesc，实际：$strings", "orderDesc" in strings)
            assertTrue("应补全 orderBy，实际：$strings", "orderBy" in strings)
            assertTrue("应补全 orderByDesc，实际：$strings", "orderByDesc" in strings)
            assertTrue("应补全 first，实际：$strings", "first" in strings)
            assertTrue("应补全 join，实际：$strings", "join" in strings)
            assertTrue("应补全 limit，实际：$strings", "limit" in strings)
            assertTrue("应补全 distinct，实际：$strings", "distinct" in strings)
            assertTrue("应补全 count，实际：$strings", "count" in strings)
            assertTrue("应补全 groupBy，实际：$strings", "groupBy" in strings)
            assertTrue("应补全 sumBy，实际：$strings", "sumBy" in strings)
            assertTrue("应补全 chunk，实际：$strings", "chunk" in strings)
            assertTrue("应补全 jsonPath，实际：$strings", "jsonPath" in strings)
            assertTrue("应补全 toJsonPretty，实际：$strings", "toJsonPretty" in strings)
            assertTrue("应补全 toJson，实际：$strings", "toJson" in strings)
            assertFalse("不应补全依赖 lambda 的 stream，实际：$strings", "stream" in strings)
            assertFalse("不应补全依赖 lambda 的 forEach，实际：$strings", "forEach" in strings)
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

    /** 按默认样式渲染候选的返回类型文本。 */
    private fun LookupElement.typeText(): String {
        val presentation = LookupElementPresentation()
        renderElement(presentation)
        return presentation.typeText ?: ""
    }

    /** 超过展示阈值只换渲染载体：类型标签与表格/格式化/SpEL 入口保持不变。 */
    fun `test oversized body renders plain text and keeps tools`() {
        val view = createView(FakeEvaluator())
        try {
            val body = """{"v":"${"x".repeat(DebugRenderLimits.MAX_RENDERED_CHARS + 1)}"}"""
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("java.lang.String", "json", body, 1)
            }
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals("Json", view.kindTextForTest())
                assertTrue("超大正文应走纯文本渲染", view.rawDisplayForTest())
                assertFalse("纯文本渲染不进入 JSON 编辑器", view.jsonModeForTest())
                assertTrue("超大正文仍保留表格入口", view.tableAvailableForTest())
                assertTrue("超大正文仍保留格式化入口", view.formatAvailableForTest())
                assertTrue("超大正文仍保留 SpEL 入口", view.expressionToggleVisibleForTest())
                assertFalse("表达式栏默认收起", view.expressionBarVisibleForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    /** 纯文本渲染下点击 Format Result：格式化并升级为完整编辑器渲染。 */
    fun `test format upgrades oversized body to full rendering`() {
        val view = createView(FakeEvaluator())
        try {
            val body = """{"v":"${"x".repeat(DebugRenderLimits.MAX_RENDERED_CHARS + 1)}"}"""
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("java.lang.String", "json", body, 1)
            }
            ApplicationManager.getApplication().invokeAndWait {
                assertTrue("初始应为纯文本渲染", view.rawDisplayForTest())
                assertTrue("格式化入口可用", view.formatAvailableForTest())
                view.formatResultForTest()
            }
            ApplicationManager.getApplication().invokeAndWait {
                assertFalse("格式化后应升级为完整渲染", view.rawDisplayForTest())
                assertTrue("格式化后进入 JSON 编辑器", view.jsonModeForTest())
                assertEquals("Json", view.kindTextForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    /** Properties 正文使用 Properties 类型与专用编辑器。 */
    fun `test properties body renders with properties kind`() {
        val view = createView(FakeEvaluator())
        try {
            val body = "db.url=jdbc:mysql://localhost/demo\ndb.user=root"
            ApplicationManager.getApplication().invokeAndWait {
                view.showSuccess("java.util.Properties", "text", body, 1)
            }
            ApplicationManager.getApplication().invokeAndWait {
                assertEquals("Properties", view.kindTextForTest())
                assertTrue("Properties 应使用专用编辑器", view.propertiesModeForTest())
            }
        } finally {
            disposeView(view)
        }
    }

    private fun assertJsonEquals(expected: String, actual: String) {
        assertEquals(JsonParser.parseString(expected), JsonParser.parseString(actual))
    }

    private fun assertJsonEquals(message: String, expected: String, actual: String) {
        assertEquals(message, JsonParser.parseString(expected), JsonParser.parseString(actual))
    }

    private fun createView(
        evaluator: ResultExpressionEvaluator,
        executor: (Runnable) -> Unit = { it.run() }
    ): DebugResultView {
        lateinit var view: DebugResultView
        ApplicationManager.getApplication().invokeAndWait {
            view = DebugResultView(
                project,
                moduleProvider = { ModuleManager.getInstance(project).modules.firstOrNull() },
                expressionEvaluator = evaluator,
                expressionExecutor = executor,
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
