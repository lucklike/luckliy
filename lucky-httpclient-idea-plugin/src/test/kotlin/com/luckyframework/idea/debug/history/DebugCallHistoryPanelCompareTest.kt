package com.luckyframework.idea.debug.history

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.ui.ResultTabIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue

/**
 * 历史页的多选对比与调试标签入口：
 *
 * - 「Show Call History」只保留目标方法的调用记录，可一键清除过滤；
 * - 选中两条时使用平台原生左右 diff，三到四条时切换为并排对比；
 * - 并排对比最多四列，Script 页按选中记录按需出现；
 * - 多选删除会一次删除全部选中记录。
 */
class DebugCallHistoryPanelCompareTest : BasePlatformTestCase() {

    private lateinit var panel: DebugCallHistoryPanel

    fun testMethodFilterKeepsOnlyCallsOfTargetMethod() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1))
        service.recordPair(record(2))
        // 同类不同方法、同名方法不同类都不应命中
        service.recordPair(record(3, methodName = "get"))
        service.recordPair(record(4, className = "demo.OtherApi"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                panel.showMethodHistory(target("demo.Api", "list"))

                assertEquals("Api#list", panel.methodFilterLabelForTest())
                assertEquals(
                    listOf(
                        "module:module-a:2:true",
                        "day:module-a:1970-01-01:2:true",
                        "call:2",
                        "call:1"
                    ),
                    panel.rowKindsForTest()
                )

                // 清除过滤后恢复全部记录，过滤标签随之隐藏
                panel.clearMethodFilterForTest()
                assertNull(panel.methodFilterLabelForTest())
                assertEquals(4, panel.rowKindsForTest().count { it.startsWith("call:") })
            }
        } finally {
            disposePanel()
        }
    }

    fun testLongMethodFilterIsMiddleEllipsizedButKeepsMethodSuffix() {
        prepareRecords(1)

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                panel.showMethodHistory(target("com.example.VeryLongClassNameForTest", "get"))
                // 胶囊宽度上限：类名中间省略，方法名保持完整
                val label = panel.methodFilterLabelForTest()!!
                assertTrue("expected ellipsis in $label", label.contains("…"))
                assertTrue("expected method suffix in $label", label.endsWith("#get"))
            }
        } finally {
            disposePanel()
        }
    }

    fun testRecordRowPopupCanShowMethodHistory() {
        prepareRecords(1)

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 行结构：module / day / call:1
                panel.selectRowsForTest(listOf(2))
                val methodHistoryAction = panel.rowActionsForTest(2)!!
                    .firstOrNull {
                        it.templatePresentation.text == "Show Call History for This Method"
                    }
                assertNotNull(methodHistoryAction)

                // 触发动作后只保留该记录所属方法的调用，过滤胶囊同步出现
                methodHistoryAction!!.actionPerformed(
                    AnActionEvent.createFromAnAction(
                        methodHistoryAction,
                        null,
                        ActionPlaces.UNKNOWN,
                        DataContext.EMPTY_CONTEXT
                    )
                )
                assertEquals("Api#list", panel.methodFilterLabelForTest())
            }
        } finally {
            disposePanel()
        }
    }

    fun testSelectingTwoRecordsSwitchesDetailToComparison() {
        prepareRecords(3)

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 行结构：module / day / call:3 / call:2 / call:1
                panel.selectRowsForTest(listOf(2, 3))

                assertTrue(panel.comparingForTest())
                assertEquals(listOf(3L, 2L), panel.compareRecordIdsForTest())
                // 两条记录走平台原生左右 diff
                assertTrue(panel.compareUsesNativeDiffForTest())

                // 回到单选：详情区恢复单条记录视图
                panel.selectRowsForTest(listOf(4))
                assertFalse(panel.comparingForTest())
            }
        } finally {
            disposePanel()
        }
    }

    fun testComparisonShowsAtMostFourColumns() {
        prepareRecords(5)

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 行结构：module / day / call:5 … call:1
                panel.selectRowsForTest(listOf(2, 3, 4, 5, 6))

                assertEquals(listOf(5L, 4L, 3L, 2L), panel.compareRecordIdsForTest())
                // 超过两条时保持并排代码页模式
                assertFalse(panel.compareUsesNativeDiffForTest())
            }
        } finally {
            disposePanel()
        }
    }

    fun testScriptTabAppearsWhenAnyComparedCallHasScript() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1, scriptSource = "return result;"))
        service.recordPair(record(2))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 行结构：module / day / call:2 / call:1
                panel.selectRowsForTest(listOf(2, 3))

                assertTrue(panel.compareTabTitlesForTest().contains("Script"))
                assertTrue(panel.compareUsesNativeDiffForTest())
                // 没有脚本的一侧用占位文本参与原生 diff
                assertEquals(
                    "// This call has no result script." to "return result;",
                    panel.compareNativeDiffTextsForTest("Script")
                )
            }
        } finally {
            disposePanel()
        }
    }

    fun testDeletingMultipleSelectedRecordsRemovesAll() {
        prepareRecords(3)
        val service = DebugCallHistoryService.getInstance(project)

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                panel.selectRowsForTest(listOf(2, 3))
                panel.deleteSelectedRowForTest()

                // 选中的 id=3、id=2 一并删除，只剩最早的 id=1
                assertEquals(listOf(1L), service.snapshot().map { it.id })
            }
        } finally {
            disposePanel()
        }
    }

    fun testTwoCallsUseNativeSideBySideDiff() {
        prepareRecords(2)

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 行结构：module / day / call:2 / call:1
                panel.selectRowsForTest(listOf(2, 3))

                assertTrue(panel.compareUsesNativeDiffForTest())
                assertEquals(listOf("Args", "Result"), panel.compareTabTitlesForTest())
                // 原生 diff 左右两侧分别对应选中的最新与较早记录
                assertEquals("id=2" to "id=1", panel.compareNativeDiffTextsForTest("Args"))
                assertEquals("" to "", panel.compareNativeDiffTextsForTest("Result"))
                assertNull(panel.compareNativeDiffTextsForTest("Script"))
            }
        } finally {
            disposePanel()
        }
    }

    fun testArgsDiffHighlightsOnlyChangedFragments() {
        prepareRecords(3)

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 行结构：module / day / call:3 / call:2 / call:1；默认参数分别为 id=3、id=2 与 id=1
                panel.selectRowsForTest(listOf(2, 3, 4))

                assertFalse(panel.compareUsesNativeDiffForTest())
                val args = panel.compareDiffRangesForTest("Args")
                assertEquals(3, args.size)
                val columnTexts = listOf("id=3", "id=2", "id=1")
                args.forEachIndexed { index, ranges ->
                    val highlighted = ranges.joinToString("") { range ->
                        columnTexts[index].substring(range.first, range.last + 1)
                    }
                    // 只标出取值不同的字符，公共的 "id=" 不高亮
                    assertEquals(columnTexts[index].substringAfter("="), highlighted)
                }
                // Result 各列内容相同，不应出现差异高亮
                assertTrue(panel.compareDiffRangesForTest("Result").all { it.isEmpty() })
            }
        } finally {
            disposePanel()
        }
    }

    fun testIdenticalArgumentsKeepArgsUnhighlighted() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(record(1, argumentsText = "id=1", resultText = "{\"ok\":true}"))
        service.recordPair(record(2, argumentsText = "id=1", resultText = "{\"ok\":false}"))
        service.recordPair(record(3, argumentsText = "id=1", resultText = "{\"ok\":true}"))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 行结构：module / day / call:3 / call:2 / call:1
                panel.selectRowsForTest(listOf(2, 3, 4))

                // 参数相同：Args 不出现差异高亮；结果列只看与基线的差异
                assertTrue(panel.compareDiffRangesForTest("Args").all { it.isEmpty() })
                val results = panel.compareDiffRangesForTest("Result")
                assertEquals(3, results.size)
                assertTrue(results[0].isNotEmpty())
                assertTrue(results[1].isNotEmpty())
                assertTrue(results[2].isEmpty())
            }
        } finally {
            disposePanel()
        }
    }

    fun testMultilineDiffHighlightsOnlyChangedLine() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        val withOne = "{\n  \"id\": 1\n}"
        val withTwo = "{\n  \"id\": 2\n}"
        service.recordPair(record(1, argumentsText = withOne))
        service.recordPair(record(2, argumentsText = withTwo))
        service.recordPair(record(3, argumentsText = withTwo))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 列 1、2 是 withTwo，列 3 是 withOne
                panel.selectRowsForTest(listOf(2, 3, 4))

                val args = panel.compareDiffRangesForTest("Args")
                assertEquals(3, args.size)
                val columnTexts = listOf(withTwo, withTwo, withOne)
                args.forEachIndexed { index, ranges ->
                    if (columnTexts[index] == withTwo && index > 0) {
                        assertTrue(ranges.isEmpty())
                        return@forEachIndexed
                    }
                    val text = columnTexts[index]
                    val range = ranges.single()
                    // 差异只在第二行的取值上，前后行不变
                    assertEquals(
                        if (text == withTwo) "2" else "1",
                        text.substring(range.first, range.last + 1)
                    )
                    assertTrue(range.first > text.indexOf('\n'))
                }
            }
        } finally {
            disposePanel()
        }
    }

    private fun prepareRecords(count: Int) {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        (1..count).forEach { service.recordPair(record(it.toLong())) }
    }

    /** Label 模式对比：Args 按参数拆成独立标签页，不再整段拼在一页。 */
    fun testLabelModeComparisonSplitsArgsIntoPerParameterTabs() {
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        service.recordPair(labelRecord(1))
        service.recordPair(labelRecord(2))

        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel = DebugCallHistoryPanel(project) {}
                // 行结构：module / day / call:2 / call:1
                panel.selectRowsForTest(listOf(2, 3))

                assertTrue(panel.compareUsesNativeDiffForTest())
                // 页签为每个参数一页 + Result，没有单页 Args
                assertEquals(listOf("request", "handler", "Result"), panel.compareTabTitlesForTest())
                // 页签图标：参数页跟随传参方式，Result 页复用调试页自绘图标
                val icons = panel.compareTabIconsForTest()
                assertEquals(3, icons.size)
                assertEquals(JavaFileType.INSTANCE.icon, icons[0])
                assertEquals(PlainTextFileType.INSTANCE.icon, icons[1])
                assertSame(ResultTabIcon, icons[2])
                // 参数页内左右两侧只含各自参数的原始输入（列表最新在前）
                assertEquals(
                    "class Arg2 { }" to "class Arg1 { }",
                    panel.compareNativeDiffTextsForTest("request")
                )
                assertEquals(
                    "handler-2" to "handler-1",
                    panel.compareNativeDiffTextsForTest("handler")
                )
            }
        } finally {
            disposePanel()
        }
    }

    private fun labelRecord(id: Long): DebugCallRecordFactory.Result {
        val payload = DebugCallPayload(
            argumentsText = "request (java.lang.Object) [JAVA]\nhandler (java.lang.String) [SIMPLE]",
            labelArguments = listOf(
                DebugLabelInput(0, DebugLabelMode.JAVA, "class Arg$id { }"),
                DebugLabelInput(1, DebugLabelMode.SIMPLE, "handler-$id")
            )
        )
        val record = DebugCallRecord(
            id = id,
            timestampMillis = id,
            moduleName = "module-a",
            className = "demo.Api",
            methodName = "chat",
            parameterTypes = listOf("java.lang.Object", "java.lang.String"),
            parameterNames = listOf("request", "handler"),
            httpMethod = null,
            requestPath = null,
            argumentMode = DebugCallArgumentMode.LABEL,
            success = true,
            status = "SUCCESS",
            elapsedMs = 1,
            returnType = null,
            resultKind = null,
            truncated = false,
            payloadFile = "",
            argumentFingerprint = payload.argumentFingerprint(),
            scriptFingerprint = payload.scriptFingerprint(),
            resultSizeChars = payload.resultText.length
        )
        return DebugCallRecordFactory.Result(record, payload)
    }

    private fun disposePanel() {
        ApplicationManager.getApplication().invokeAndWait {
            if (this::panel.isInitialized) {
                Disposer.dispose(panel)
            }
        }
    }

    private fun target(className: String, methodName: String): DebugTarget = DebugTarget(
        moduleName = "module-a",
        className = className,
        methodName = methodName,
        parameters = emptyList(),
        signature = "$methodName()"
    )

    private fun record(
        id: Long,
        className: String = "demo.Api",
        methodName: String = "list",
        argumentsText: String = "id=$id",
        scriptSource: String? = null,
        resultText: String = ""
    ): DebugCallRecordFactory.Result {
        val payload = DebugCallPayload(
            argumentsText = argumentsText,
            scriptSource = scriptSource,
            resultText = resultText,
            // 参数取值必须各不相同：服务按「方法 + 参数 + 脚本」去重，相同输入只保留最新一条
            formValues = mapOf("id" to id.toString())
        )
        val record = DebugCallRecord(
            id = id,
            timestampMillis = id,
            moduleName = "module-a",
            className = className,
            methodName = methodName,
            parameterTypes = emptyList(),
            httpMethod = null,
            requestPath = null,
            success = true,
            status = "SUCCESS",
            elapsedMs = 1,
            returnType = null,
            resultKind = null,
            truncated = false,
            payloadFile = "",
            argumentFingerprint = payload.argumentFingerprint(),
            scriptFingerprint = payload.scriptFingerprint(),
            resultSizeChars = payload.resultText.length
        )
        return DebugCallRecordFactory.Result(record, payload)
    }

    private fun DebugCallHistoryService.recordPair(result: DebugCallRecordFactory.Result) {
        record(result.record, result.payload)
    }
}
