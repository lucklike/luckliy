package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.ui.ArgsTabIcon
import com.luckyframework.idea.debug.ui.ResultTabIcon
import com.luckyframework.idea.debug.ui.ScriptTabIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

/**
 * 详情代码页：Arguments/Result/Script 使用只读编辑器，带高亮文件类型与折叠。
 *
 * 大字段全部外置后，测试需要先经 [DebugCallHistoryService.record] 落盘 payload，
 * 再拿回带 `payloadFile` 的记录喂给 `panel.show(...)`；`loadPayload` 会走缓存或
 * 读盘还原内容，与真实使用路径一致。
 */
class DebugCallHistoryDetailPanelTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        // 项目级 service 与 system path 上的 payload 文件都会跨用例复用，
        // 这里统一清一次，避免上一例同 id 不同 fingerprint 的记录抢同
        // 一份 `<id>.payload`，导致下一例 loadPayload 拿到脏数据。
        val service = DebugCallHistoryService.getInstance(project)
        service.clear()
        DebugCallHistoryBlobStore.forProject(project).clearAll()
    }

    fun testShowsCodeEditorsWithSyntaxHighlightingFileTypes() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            showOn(panel, record())

            assertEquals(
                listOf("Args", "Script", "Result"),
                panel.tabTitlesForTest()
            )
            // 页签图标：Args/Script/Result 均复用调试页自绘图标
            assertEquals(
                listOf(ArgsTabIcon, ScriptTabIcon, ResultTabIcon),
                panel.tabIconsForTest()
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
            showOn(panel, record(script = null))

            assertEquals(listOf("Args", "Result"), panel.tabTitlesForTest())
            assertNull(panel.editorTextForTest("Script"))
        }
    }

    fun testOpenButtonOpensCurrentRecord() {
        var opened: DebugCallRecord? = null
        val panel = DebugCallHistoryDetailPanel(project) { opened = it }
        ApplicationManager.getApplication().invokeAndWait {
            val persisted = showOn(panel, record())
            assertTrue(panel.openButtonEnabledForTest())
            panel.clickOpenForTest()
            assertEquals(persisted, opened)

            // 无选中记录时按钮禁用，点击不会触发跳转
            panel.show(null)
            assertFalse(panel.openButtonEnabledForTest())
            panel.clickOpenForTest()
            assertEquals(persisted, opened)
        }
    }

    fun testLabelArgumentsShowOneTabPerParameter() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            showOn(panel, labelRecord())

            // 每个方法参数一枚胶囊，参数名而不是平铺的代码块
            assertEquals(listOf("request", "handler"), panel.argumentTabTitlesForTest())
            assertTrue(panel.argumentTabBarVisibleForTest())
            // Label 模式与调试页一致：Args 页签仍用自绘图标，模式图标在参数胶囊上
            assertEquals(ArgsTabIcon, panel.tabIconsForTest().first())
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
            showOn(panel, labelRecord())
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
            showOn(
                panel,
                labelRecord().let {
                    DebugCallRecordFactory.Result(it.record.copy(parameterNames = emptyList(), parameterTypes = emptyList()), it.payload)
                }
            )

            assertEquals(listOf("request", "handler"), panel.argumentTabTitlesForTest())
            assertEquals("MockRequest", panel.argumentTypeHintForTest())
        }
    }

    fun testJsonArgumentsUseSingleEditorWithoutParameterTabs() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            showOn(panel, record())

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
                showOn(panel, record())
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
                showOn(
                    panel,
                    record(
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
                showOn(panel, record(resultText = COMPACT_JSON))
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
            showOn(panel, record(resultKind = "text", resultText = "just a single line"))

            assertEquals("PLAIN_TEXT", panel.fileTypeNameForTest("Result"))
            assertEquals(false, panel.formatEnabledForTest("Result"))
        }
    }

    fun testXmlResultInstallsFoldRegions() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        val disposable = Disposer.newDisposable()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                showOn(panel, record(resultKind = "", resultText = MULTILINE_XML))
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
                showOn(panel, record(resultKind = "", resultText = MULTILINE_HTML))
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

    fun testBundleResultShowsStructuredItemsAndFileActions() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            showOn(panel, bundleRecord())

            // bundle 清单可还原时 Result 页切换到结构化条目视图
            assertTrue(panel.resultShowsBundleForTest())
            assertEquals("Bundle · 4 items (1 skipped) · 3 B", panel.bundleSummaryForTest())
            assertEquals(
                listOf(
                    "#0  [0] · Binary · 3 B",
                    "#1  report.pdf · File · 9 B",
                    "#2  missing.txt · File · 4 B · missing",
                    "#3  [3] · Skipped · item limit"
                ),
                panel.bundleItemLabelsForTest()
            )
            assertTrue(panel.bundleComboEnabledForTest())
            assertEquals(0, panel.selectedBundleItemIndexForTest())

            // Binary 条目只展示元信息并提示内容未入历史，没有可执行动作
            val binary = panel.bundleDetailForTest().orEmpty()
            assertTrue(binary.contains("#0  [0]"))
            assertTrue(binary.contains("Type: Binary · Size: 3 B"))
            assertTrue(binary.contains("Binary content is not stored in call history"))
            assertTrue(panel.bundleItemActionTextsForTest().isEmpty())

            // 存在的 File 条目保留路径，可打开或定位
            panel.selectBundleItemForTest(1)
            assertEquals(1, panel.selectedBundleItemIndexForTest())
            val existing = panel.bundleDetailForTest().orEmpty()
            assertTrue(existing.contains("#1  report.pdf"))
            assertTrue(existing.contains("Type: File · Size: 9 B · Exists"))
            assertTrue(existing.contains("Path: /tmp/lucky/report.pdf"))
            assertEquals(listOf("Open", "Show in Folder"), panel.bundleItemActionTextsForTest())
            assertEquals(listOf(true, true), panel.bundleItemActionEnabledForTest())

            // 记录时已缺失的 File 条目：保留路径与缺失状态，动作置灰
            panel.selectBundleItemForTest(2)
            val missing = panel.bundleDetailForTest().orEmpty()
            assertTrue(missing.contains("#2  missing.txt"))
            assertTrue(missing.contains("Type: File · Size: 4 B · Missing"))
            assertTrue(missing.contains("Path: /tmp/lucky/missing.txt"))
            assertTrue(missing.contains("The file was missing when this call was recorded."))
            assertEquals(listOf("Open", "Show in Folder"), panel.bundleItemActionTextsForTest())
            assertEquals(listOf(false, false), panel.bundleItemActionEnabledForTest())

            // Skipped 条目展示跳过原因，没有动作；历史回放不可懒加载，引导重跑
            panel.selectBundleItemForTest(3)
            val skipped = panel.bundleDetailForTest().orEmpty()
            assertTrue(skipped.contains("#3  [3]"))
            assertTrue(skipped.contains("Type: Skipped · Reason: item limit"))
            assertTrue(skipped.contains("Lazy loading is not available for history records"))
            assertTrue(skipped.contains("Re-run the call to load it."))
            assertTrue(panel.bundleItemActionTextsForTest().isEmpty())
        }
    }

    fun testEmptyBundleShowsEmptyState() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            showOn(panel, bundleRecord(resultText = "Bundle result: <empty>"))

            assertTrue(panel.resultShowsBundleForTest())
            assertEquals("Bundle · 0 items", panel.bundleSummaryForTest())
            assertTrue(panel.bundleItemLabelsForTest().isEmpty())
            assertEquals(-1, panel.selectedBundleItemIndexForTest())
            assertFalse(panel.bundleComboEnabledForTest())
            assertEquals("This bundle is empty.", panel.bundleDetailForTest())
            assertTrue(panel.bundleItemActionTextsForTest().isEmpty())
        }
    }

    fun testUnrecognizedBundleDescriptionFallsBackToCodeEditor() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            // 旧格式或无法识别的 bundle 文本：不丢内容，退回只读代码页
            showOn(panel, bundleRecord(resultText = "legacy bundle output"))

            assertFalse(panel.resultShowsBundleForTest())
            assertNull(panel.bundleSummaryForTest())
            assertTrue(panel.bundleItemLabelsForTest().isEmpty())
            assertNull(panel.bundleDetailForTest())
            assertEquals("PLAIN_TEXT", panel.fileTypeNameForTest("Result"))
            assertEquals("legacy bundle output", panel.editorTextForTest("Result"))
        }
    }

    fun testRegularResultAfterBundleShowsCodeEditorAgain() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            showOn(panel, bundleRecord())
            assertTrue(panel.resultShowsBundleForTest())

            showOn(panel, record())
            assertFalse(panel.resultShowsBundleForTest())
            assertNull(panel.bundleSummaryForTest())
            assertNull(panel.bundleDetailForTest())
            assertEquals(-1, panel.selectedBundleItemIndexForTest())
            assertFalse(panel.bundleHasRetainedStateForTest())
            assertEquals("JSON", panel.fileTypeNameForTest("Result"))
            assertTrue(panel.editorTextForTest("Result")!!.contains("\"data\""))
        }
    }

    fun testRepeatedShowOfSameBundleRecordKeepsSelectedItem() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            val persisted = showOn(panel, bundleRecord())
            panel.selectBundleItemForTest(1)

            // 同一条记录重复展示（服务刷新、主题切换）时保留选中条目
            panel.show(persisted)
            assertEquals(1, panel.selectedBundleItemIndexForTest())
            assertEquals(listOf("Open", "Show in Folder"), panel.bundleItemActionTextsForTest())
            assertTrue(panel.bundleDetailForTest().orEmpty().contains("Path: /tmp/lucky/report.pdf"))
        }
    }

    fun testBundleCopyCopiesRawSnapshot() {
        val clipboard = CopyPasteManager.getInstance()
        val previous = runCatching {
            clipboard.getContents(DataFlavor.stringFlavor) as? String
        }.getOrNull()
        try {
            val panel = DebugCallHistoryDetailPanel(project) {}
            val result = bundleRecord()
            ApplicationManager.getApplication().invokeAndWait {
                showOn(panel, result)
                val action = panel.bundleCopyActionForTest()
                assertNotNull(action)
                val event = TestActionEvent.createTestEvent(action!!)
                // 工具栏动作在 bundle 视图下应可用，触发后复制历史快照原文
                action.update(event)
                assertTrue(event.presentation.isEnabled)
                action.actionPerformed(event)
                assertEquals(
                    result.payload.resultText,
                    clipboard.getContents(DataFlavor.stringFlavor) as? String
                )
            }
        } finally {
            // 平台 2024.1 的 setContents 不接受 null：原本有文本时恢复，避免污染后续用例
            if (previous != null) {
                clipboard.setContents(StringSelection(previous))
            }
        }
    }

    fun testSwitchingToAnotherBundleRecordResetsSelection() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            showOn(panel, bundleRecord(id = 1))
            panel.selectBundleItemForTest(1)
            assertEquals(1, panel.selectedBundleItemIndexForTest())

            // 不同 bundle 记录不复用上一条的选中项，回到第一项并重建动作
            showOn(panel, bundleRecord(id = 2))
            assertEquals(0, panel.selectedBundleItemIndexForTest())
            assertTrue(panel.bundleDetailForTest().orEmpty().contains("#0  [0]"))
            assertTrue(panel.bundleItemActionTextsForTest().isEmpty())
        }
    }

    fun testNonEmptyBundleToEmptyClearsActionsAndDetail() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            showOn(panel, bundleRecord(id = 1))
            panel.selectBundleItemForTest(1)
            assertEquals(listOf("Open", "Show in Folder"), panel.bundleItemActionTextsForTest())

            showOn(panel, bundleRecord(id = 2, resultText = "Bundle result: <empty>"))
            assertTrue(panel.resultShowsBundleForTest())
            assertEquals("Bundle · 0 items", panel.bundleSummaryForTest())
            assertTrue(panel.bundleItemActionTextsForTest().isEmpty())
            assertEquals("This bundle is empty.", panel.bundleDetailForTest())
            assertEquals(-1, panel.selectedBundleItemIndexForTest())
            assertFalse(panel.bundleComboEnabledForTest())
        }
    }

    fun testTruncatedBundleSnapshotFallsBackToCodeEditor() {
        val truncated = "Bundle result: 4 items (1 skipped)\n#0 binary [0] (3 bytes)"
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            // 截断快照无法完整还原：回退只读代码页，原文不丢
            showOn(panel, bundleRecord(resultText = truncated))

            assertFalse(panel.resultShowsBundleForTest())
            assertNull(panel.bundleSummaryForTest())
            assertFalse(panel.bundleHasRetainedStateForTest())
            assertEquals("PLAIN_TEXT", panel.fileTypeNameForTest("Result"))
            assertEquals(truncated, panel.editorTextForTest("Result"))
        }
    }

    fun testLeavingBundleViewClearsBundleState() {
        val panel = DebugCallHistoryDetailPanel(project) {}
        ApplicationManager.getApplication().invokeAndWait {
            val bundlePersisted = showOn(panel, bundleRecord())
            panel.selectBundleItemForTest(1)

            // 切到普通记录：bundle 视图状态清空
            showOn(panel, record())
            assertFalse(panel.resultShowsBundleForTest())
            assertFalse(panel.bundleHasRetainedStateForTest())
            assertTrue(panel.bundleItemActionTextsForTest().isEmpty())

            // 回到原 bundle 记录：不再沿用离开前的选中项
            panel.show(bundlePersisted)
            assertTrue(panel.resultShowsBundleForTest())
            assertEquals(0, panel.selectedBundleItemIndexForTest())

            // 清空选中记录同样复位 bundle 形态与内部状态
            panel.selectBundleItemForTest(2)
            panel.show(null)
            assertFalse(panel.resultShowsBundleForTest())
            assertNull(panel.bundleSummaryForTest())
            assertNull(panel.bundleDetailForTest())
            assertEquals(-1, panel.selectedBundleItemIndexForTest())
            assertFalse(panel.bundleHasRetainedStateForTest())
        }
    }

    /**
     * 把工厂产物落盘，然后把带 `payloadFile` 的记录喂给面板；
     * 返回快照记录以便断言 open 回调等场景。
     */
    private fun showOn(
        panel: DebugCallHistoryDetailPanel,
        result: DebugCallRecordFactory.Result
    ): DebugCallRecord {
        val service = DebugCallHistoryService.getInstance(project)
        service.record(result.record, result.payload)
        val persisted = service.snapshot().first { it.id == result.record.id }
        panel.show(persisted)
        return persisted
    }

    private fun labelRecord(): DebugCallRecordFactory.Result = record(
        argumentMode = DebugCallArgumentMode.LABEL,
        parameterTypes = listOf(
            "io.github.demo.MockRequest",
            "com.luckyframework.httpclient.proxy.handle.ResultHandler"
        ),
        parameterNames = listOf("request", "handler"),
        jsonArguments = null,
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

    private fun bundleRecord(
        id: Long = 100,
        resultText: String = BUNDLE_TEXT
    ): DebugCallRecordFactory.Result = record(
        id = id,
        methodName = "download",
        argumentsText = """{"path":"/tmp/lucky"}""",
        jsonArguments = """{"path":"/tmp/lucky"}""",
        returnType = "java.util.List<byte[]>",
        resultKind = "bundle",
        resultText = resultText
    )

    private fun record(
        id: Long = 1,
        script: String? = "return result;",
        argumentMode: DebugCallArgumentMode = DebugCallArgumentMode.JSON,
        parameterTypes: List<String> = emptyList(),
        parameterNames: List<String> = emptyList(),
        methodName: String = "call",
        returnType: String? = "demo.Result",
        resultKind: String? = "json",
        jsonArguments: String? = """{"id": 1, "nested": {"ok": true}}""",
        argumentsText: String = """{"id": 1, "nested": {"ok": true}}""",
        labelArguments: List<DebugLabelInput> = emptyList(),
        resultText: String = DEFAULT_RESULT_TEXT
    ): DebugCallRecordFactory.Result {
        val payload = DebugCallPayload(
            argumentsText = argumentsText,
            jsonArguments = jsonArguments,
            scriptSource = script,
            labelArguments = labelArguments,
            resultText = resultText
        )
        val record = DebugCallRecord(
            id = id,
            timestampMillis = 1_700_000_000_000,
            moduleName = "demo",
            className = "demo.Api",
            methodName = methodName,
            parameterTypes = parameterTypes,
            parameterNames = parameterNames,
            httpMethod = "POST",
            requestPath = "/api/users",
            argumentMode = argumentMode,
            success = true,
            status = "SUCCESS",
            elapsedMs = 140,
            returnType = returnType,
            resultKind = resultKind,
            truncated = false,
            payloadFile = "",
            argumentFingerprint = payload.argumentFingerprint(),
            scriptFingerprint = payload.scriptFingerprint(),
            resultSizeChars = payload.resultText.length
        )
        return DebugCallRecordFactory.Result(record, payload)
    }

    private companion object {
        /** 默认 Result 页展示的 JSON 正文。 */
        val DEFAULT_RESULT_TEXT = """
            {
              "ok": true,
              "data": {
                "id": 1
              }
            }
        """.trimIndent()

        /** 典型 bundle 清单：Binary + 存在 File + 缺失 File + Skipped。 */
        val BUNDLE_TEXT = """
            Bundle result: 4 items (1 skipped)
            #0 binary [0] (3 bytes)
            #1 file /tmp/lucky/report.pdf (9 bytes)
            #2 file /tmp/lucky/missing.txt (4 bytes, missing)
            #3 skipped [3]: item limit
        """.trimIndent()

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
