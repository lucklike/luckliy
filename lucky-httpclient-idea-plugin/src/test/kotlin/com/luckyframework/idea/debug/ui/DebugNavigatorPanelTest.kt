package com.luckyframework.idea.debug.ui

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.diff.DiffContentFactory
import com.intellij.ide.FileSelectInContext
import com.intellij.ide.SelectInManager
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.json.JsonFileType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.impl.ResolveScopeManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerUtil
import com.luckyframework.idea.debug.breakpoint.DebugCodeSourceRegistry
import com.luckyframework.idea.debug.invoke.DebugBinaryResult
import com.luckyframework.idea.debug.invoke.DebugBundleItem
import com.luckyframework.idea.debug.invoke.DebugCallOutcome
import com.luckyframework.idea.debug.invoke.DebugCodeArguments
import com.luckyframework.idea.debug.invoke.DebugJsonDocumentation
import com.luckyframework.idea.debug.invoke.DebugJsonDocumentationTargetProvider
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterCollector
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import com.luckyframework.idea.debug.invoke.DebugResultBundle
import com.luckyframework.idea.debug.invoke.DebugResultScript
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.invoke.DebugValidationKind
import com.luckyframework.idea.debug.invoke.DebugValidationRule
import com.luckyframework.idea.debug.protocol.DebugErrorCode
import com.luckyframework.idea.debug.protocol.DebugProtocol
import com.luckyframework.idea.spel.settings.LuckyHttpClientSettings
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Point
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javax.imageio.ImageIO
import java.io.File
import java.util.Base64
import javax.swing.JMenuItem
import javax.swing.SwingConstants

class DebugNavigatorPanelTest : BasePlatformTestCase() {

    private var originalSettings: LuckyHttpClientSettings.State? = null

    override fun setUp() {
        super.setUp()
        // 测试虚拟文件系统的允许根不包含系统临时目录；真实文件编辑器创建时
        // LineStatusTracker 会校验路径。Label 参数已是虚拟文件，这里仍放行
        // 临时目录，避免其它调试组件使用真实临时文件时被拒。
        // macOS 的 /var 是 /private/var 的符号链接，两种形式都要放行。
        val tempDir = File(System.getProperty("java.io.tmpdir"))
        VfsRootAccess.allowRootAccess(
            testRootDisposable,
            tempDir.path,
            runCatching { tempDir.canonicalPath }.getOrDefault(tempDir.path)
        )
        val settings = LuckyHttpClientSettings.getInstance()
        originalSettings = settings.getState().copy()
        settings.loadState(LuckyHttpClientSettings.State())
        // Args 是项目级持久化，测试方法之间清空，避免上一个用例的输入被下一个恢复
        DebugArgumentsStore.getInstance(project).getState().entries.clear()
        // 调用超时同样按项目持久化，用例之间隔离
        DebugTimeoutStore.getInstance(project).apply {
            getState().entries.clear()
            putGlobalTimeoutSeconds(DebugProtocol.DEFAULT_TIMEOUT_SECONDS)
        }
    }

    override fun tearDown() {
        try {
            originalSettings?.let { LuckyHttpClientSettings.getInstance().loadState(it) }
        } finally {
            super.tearDown()
        }
    }

    /** 调用超时按方法持久化：默认沿用协议值，设置后重新打开同一方法仍能读到。 */
    fun `test invoke timeout defaults to protocol value and is stored per method`() {
        val panel = panel()
        try {
            assertEquals(DebugProtocol.DEFAULT_TIMEOUT_SECONDS, panel.timeoutSeconds())
            panel.setTimeoutSeconds(180)
            assertEquals(180, panel.timeoutSeconds())

            val reopened = panel()
            try {
                assertEquals(180, reopened.timeoutSeconds())
            } finally {
                Disposer.dispose(reopened)
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 全局超时是未单独设置超时方法的默认值，方法级设置优先。 */
    fun `test invoke timeout falls back to global timeout`() {
        DebugTimeoutStore.getInstance(project).putGlobalTimeoutSeconds(240)
        val panel = panel()
        try {
            assertEquals(240, panel.timeoutSeconds())

            panel.setTimeoutSeconds(30)
            assertEquals(30, panel.timeoutSeconds())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test builds one input row per parameter`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT)
        )
        try {
            assertEquals(2, panel.inputRowCountForTest())
            assertTrue(panel.executeEnabledForTest())
            // 参数区背景必须跟随 IDE 主题（亮色主题下不能是编辑器深色底）
            assertTrue(panel.parameterBackgroundForTest() is JBColor)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test two argument rows fill the arguments area`() {
        val panel = panel(
            parameter("origin", "java.lang.String", DebugParameterKind.STRING),
            parameter("destination", "java.lang.String", DebugParameterKind.STRING)
        )
        try {
            layoutPanel(panel)
            val contentHeight = panel.parameterContentHeightForTest()
            val chrome = panel.argumentsChromeHeightForTest()
            val argumentsHeight = panel.argumentsHeightForTest()
            // 两行参数时参数区高度贴合内容，不按比例预留空白
            assertTrue(
                "arguments area should hug two rows: $argumentsHeight, content $contentHeight, chrome $chrome",
                argumentsHeight >= contentHeight + chrome - 4 && argumentsHeight <= contentHeight + chrome + 6
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test more than three argument rows reveal only three rows`() {
        val panel = panel(
            parameter("a", "java.lang.String", DebugParameterKind.STRING),
            parameter("b", "java.lang.String", DebugParameterKind.STRING),
            parameter("c", "java.lang.String", DebugParameterKind.STRING),
            parameter("d", "java.lang.String", DebugParameterKind.STRING)
        )
        try {
            val splitter = layoutPanel(panel)
            val contentHeight = panel.parameterContentHeightForTest()
            val chrome = panel.argumentsChromeHeightForTest()
            val argumentsHeight = panel.argumentsHeightForTest()
            val state = "rows=${panel.parameterRowCountForTest()}, splitter=${splitter.height}, " +
                "proportion=${splitter.proportion}, content=$contentHeight, chrome=$chrome, " +
                "arguments=$argumentsHeight, heights=${panel.parameterRowHeightsForTest()}"
            // 四行参数时只露出三行，第四行隐藏到滚动区
            assertTrue(
                "arguments area should hide the fourth row ($state)",
                argumentsHeight < contentHeight + chrome - 8
            )
            assertTrue(
                "arguments area should keep about three rows ($state)",
                argumentsHeight > (contentHeight + chrome) / 2
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test arguments use the editor font and show an Args tab`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            val scheme = EditorColorsManager.getInstance().globalScheme
            // 输入值可能包含中文：控件用带中文回退的 UI 字体，字号仍与编辑器一致
            assertEquals(UIUtil.getLabelFont().family, panel.parameterFontFamilyForTest())
            assertEquals(
                scheme.editorFontSize.toFloat(),
                panel.parameterInputFontForTest()?.size2D ?: -1f
            )
            // Args 标题仍用编辑器等宽字体
            assertEquals(scheme.editorFontName, panel.argsTabFontFamilyForTest())
            assertTrue("Args tab should sit above the argument cards", panel.argsTabAboveArgumentsForTest())
            assertEquals(listOf("token"), panel.groupLabelsForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test form inputs use a chinese capable font`() {
        val panel = panel(parameter("origin", "java.lang.String", DebugParameterKind.STRING))
        try {
            val font = panel.parameterInputFontForTest()
            assertNotNull(font)
            // 编辑器等宽字体（JetBrains Mono 等）不含中文字形，输入中文会变方块
            assertFalse(
                "form inputs must not reuse the editor font: ${font!!.family}",
                font.family == EditorColorsManager.getInstance().globalScheme.editorFontName
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test object parameter flattens into property paths`() {
        val panel = panel(requestParameter())
        try {
            // 参数标题只显示参数名，字段缩进且不带参数前缀
            assertEquals(listOf("request"), panel.groupLabelsForTest())
            assertEquals(2, panel.inputRowCountForTest())
            assertEquals(
                listOf("city", "location.lat"),
                panel.inputPathsForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test multiple parameters keep the parameter prefix`() {
        val panel = panel(
            requestParameter(),
            parameter("token", "java.lang.String", DebugParameterKind.STRING)
        )
        try {
            assertEquals(
                listOf("request", "token"),
                panel.groupLabelsForTest()
            )
            // 多参数的内部路径保留前缀，避免同名字段互相覆盖；字段行仍只显示相对名
            assertEquals(
                listOf("request.city", "request.location.lat", "token"),
                panel.inputPathsForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test object group can collapse and expand field rows`() {
        val panel = panel(requestParameter())
        try {
            assertFalse(panel.groupCollapsedForTest(0))
            assertTrue(panel.groupFieldRowsVisibleForTest(0))

            panel.setGroupCollapsedForTest(0, true)
            assertTrue(panel.groupCollapsedForTest(0))
            assertFalse(panel.groupFieldRowsVisibleForTest(0))

            panel.setGroupCollapsedForTest(0, false)
            assertFalse(panel.groupCollapsedForTest(0))
            assertTrue(panel.groupFieldRowsVisibleForTest(0))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test form values assemble nested object json`() {
        val panel = panel(requestParameter())
        try {
            panel.setInputValueForTest("city", "Shanghai")
            panel.setInputValueForTest("location.lat", "31.2")

            assertEquals(
                """{"city":"Shanghai","location":{"lat":31.2}}""",
                panel.formValuesForTest()["request"]
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test empty object fields are omitted from form json`() {
        val panel = panel(requestParameter())
        try {
            panel.setInputValueForTest("city", "Shanghai")

            assertEquals("""{"city":"Shanghai"}""", panel.formValuesForTest()["request"])
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test field descriptions are shown in the form`() {
        val panel = panel(requestParameter())
        try {
            assertEquals(mapOf("city" to "城市名"), panel.inputDescriptionsForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test file and bytes parameters offer local file pickers`() {
        val panel = panel(
            parameter("path", "java.nio.file.Path", DebugParameterKind.FILE),
            parameter("content", "byte[]", DebugParameterKind.BYTES),
            parameter("token", "java.lang.String", DebugParameterKind.STRING)
        )
        try {
            assertEquals(listOf("path", "content"), panel.filePickerPathsForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test applying local file fills path or base64`() {
        val file = File.createTempFile("lucky-debug", ".bin")
        try {
            file.writeText("lucky")
            val panel = panel(
                parameter("path", "java.nio.file.Path", DebugParameterKind.FILE),
                parameter("content", "byte[]", DebugParameterKind.BYTES)
            )
            try {
                panel.applyFileForTest("path", file, base64 = false)
                panel.applyFileForTest("content", file, base64 = true)

                val values = panel.formValuesForTest()
                assertEquals(file.absolutePath, values["path"])
                assertEquals(
                    Base64.getEncoder().encodeToString("lucky".toByteArray()),
                    values["content"]
                )
            } finally {
                Disposer.dispose(panel)
            }
        } finally {
            file.delete()
        }
    }

    fun `test json mode template carries argument structure`() {
        val panel = panel(requestParameter())
        try {
            // 模板保持纯 JSON：字段说明改由悬停文档展示，不再写注释
            val template = panel.jsonTemplateForTest()
            assertFalse(template.contains("//"))

            val root = JsonParser.parseString(template).asJsonObject
            assertTrue(root["request"].asJsonObject["location"].isJsonObject)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json key hover provides field documentation`() {
        val panel = panel(requestParameter())
        try {
            val file = panel.jsonPsiFileForTest()
            val template = panel.jsonTemplateForTest()
            val offset = template.indexOf("\"city\"") + 2
            var targets: List<DocumentationTarget> = emptyList()
            ApplicationManager.getApplication().runReadAction(
                Computable {
                    targets = DebugJsonDocumentationTargetProvider().documentationTargets(file, offset)
                }
            )
            assertEquals(1, targets.size)
            val hint = targets[0].computeDocumentationHint()
            assertNotNull(hint)
            assertTrue(hint!!, hint.contains("String"))
            assertTrue(hint, hint.contains("城市名"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json mode inserts selected file path or content`() {
        val file = File.createTempFile("lucky-debug", ".json")
        try {
            file.writeText("lucky")
            val base64 = Base64.getEncoder().encodeToString("lucky".toByteArray())
            val panel = panel(parameter("content", "byte[]", DebugParameterKind.BYTES))
            try {
                panel.insertJsonFileForTest(file, base64 = false)
                assertEquals(JsonPrimitive(file.absolutePath).toString(), panel.jsonTemplateForTest())

                panel.insertJsonFileForTest(file, base64 = true)
                assertEquals(JsonPrimitive(base64).toString(), panel.jsonTemplateForTest())
            } finally {
                Disposer.dispose(panel)
            }
        } finally {
            file.delete()
        }
    }

    fun `test json mode formats compact text and keeps comments`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.setJsonTextForTest("""{"a":1,"tags":[1,2]} // 行尾注释""")
            panel.formatJsonForTest()

            assertEquals(
                """
                {
                  "a": 1,
                  "tags": [
                    1,
                    2
                  ]
                } // 行尾注释
                """.trimIndent(),
                panel.jsonTemplateForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json mode keeps block comments`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.setJsonTextForTest("""{"a":1 /* x */,"b":2}""")
            panel.formatJsonForTest()

            // 平台格式化器保留块注释，只调整它周围的空白
            val text = panel.jsonTemplateForTest()
            assertTrue(text, text.contains("/* x */"))
            assertTrue(text, text.contains("\"a\": 1"))
            assertTrue(text, text.contains("\"b\": 2"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json mode formats incomplete text without throwing`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.setJsonTextForTest("""{"a":"未闭合""")
            panel.formatJsonForTest()

            // 未闭合字符串原样保留，已识别的键值仍按平台缩进排版
            val text = panel.jsonTemplateForTest()
            assertTrue(text, text.contains("\"a\""))
            assertTrue(text, text.contains("未闭合"))
            assertTrue(text, text.lines().size > 1)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test execute button spins while busy`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertFalse(panel.executeSpinningForTest())

            panel.setBusyForTest(true)
            assertTrue(panel.executeSpinningForTest())

            panel.setBusyForTest(false)
            assertFalse(panel.executeSpinningForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test execute button offers restart and run on right click`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 右键菜单只有「重启容器+执行方法」一项，固定英文，不支持切换
            assertEquals(
                listOf("Restart Run"),
                panel.executeMenuTextsForTest()
            )
            // 菜单项文本前带循环箭头+播放三角的组合图标
            assertNotNull(
                "restart and run menu item should show its icon",
                panel.executeMenuItemIconForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test unsupported parameter disables execute`() {
        val panel = panel(
            parameter(
                "stream",
                "java.io.InputStream",
                DebugParameterKind.UNSUPPORTED,
                unsupportedReason = "P1 不支持流类型参数"
            )
        )
        try {
            assertEquals(1, panel.inputRowCountForTest())
            assertFalse(panel.executeEnabledForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test web server is disabled by default`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertFalse(panel.isWebServerEnabledForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test web server checkbox reflects persisted setting`() {
        LuckyHttpClientSettings.getInstance().isDebugWebServerEnabled = true
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertTrue(panel.isWebServerEnabledForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json mode toggles without losing parameter rows`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.switchJsonModeForTest(true)
            assertTrue(panel.isJsonModeForTest())
            assertEquals(1, panel.inputRowCountForTest())

            panel.switchJsonModeForTest(false)
            assertFalse(panel.isJsonModeForTest())
            assertEquals(1, panel.inputRowCountForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test simple parameters default to the form`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT)
        )
        try {
            assertFalse("simple parameters should open in form mode", panel.isJsonModeForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test object parameter defaults to json mode`() {
        val panel = panel(requestParameter())
        try {
            assertTrue("object parameter should open in JSON mode", panel.isJsonModeForTest())
            // JSON 模板仍按参数骨架生成，首次打开就能直接填值
            assertTrue(panel.jsonTemplateForTest().contains("\"city\""))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test collection parameter defaults to json mode`() {
        val panel = panel(parameter("query", "java.util.Map", DebugParameterKind.MAP))
        try {
            assertTrue("map parameter should open in JSON mode", panel.isJsonModeForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json arguments use the editor font and single line by default`() {
        val panel = panel(requestParameter())
        try {
            // 手动释放句柄让 getEditor(true) 真正创建编辑器
            panel.jsonEditorForTest().setDisposedWith(panel)
            var font: String? = null
            var wrap = true
            ApplicationManager.getApplication().invokeAndWait {
                font = panel.jsonEditorFontFamilyForTest()
                wrap = panel.jsonSoftWrapEnabledForTest()
            }
            // 与 Logs/Result 同一编辑器字体；默认单行，长行横向滚动
            assertEquals(EditorColorsManager.getInstance().globalScheme.editorFontName, font)
            assertFalse("JSON arguments should default to single line", wrap)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json toolbar uses icons like the result view`() {
        val panel = panel(requestParameter())
        try {
            val actions = panel.jsonToolbarActionsForTest()
            assertEquals(
                listOf(
                    "Show Field Comments",
                    "Format JSON",
                    "Reset JSON",
                    "Copy JSON",
                    "Insert File Path",
                    "Insert File as Base64",
                    "Wrap Lines"
                ),
                actions.map { it.templatePresentation.text }
            )
            assertTrue(
                "JSON toolbar actions should render as icons",
                actions.all { it.templatePresentation.icon != null }
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json toolbar reset restores the initial template`() {
        val panel = panel(requestParameter())
        try {
            val initial = panel.jsonTemplateForTest()
            assertTrue("初始模板应包含参数字段", initial.contains("\"request\""))

            // 用户改掉参数内容
            panel.setJsonTextForTest("{ \"city\": \"changed\" }")
            assertEquals("{ \"city\": \"changed\" }", panel.jsonTemplateForTest())

            // 点击重置：回到按方法参数生成的初始模板
            panel.resetJsonForTest()
            assertEquals("重置应恢复初始模板", initial, panel.jsonTemplateForTest())

            // 已是初始模板时再点重置不产生变化
            panel.resetJsonForTest()
            assertEquals(initial, panel.jsonTemplateForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json comments toggle shows field documents`() {
        val panel = panel(requestParameter())
        try {
            val field = panel.jsonEditorForTest()
            field.setDisposedWith(panel)
            ApplicationManager.getApplication().invokeAndWait {
                // 默认关闭：模板保持纯 JSON，不显示任何字段注释
                assertFalse(panel.jsonCommentsEnabledForTest())
                assertEquals(0, panel.jsonCommentInlayCountForTest())

                panel.setJsonCommentsForTest(true)
                assertTrue(panel.jsonCommentsEnabledForTest())
                // request 与 request.city 有文档；location 及其 lat 没有文档
                assertEquals(2, panel.jsonCommentInlayCountForTest())

                panel.setJsonCommentsForTest(false)
                assertEquals(0, panel.jsonCommentInlayCountForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result comments toggle shows return type documents`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            returnType = parameter(
                "result",
                "demo.PageResult",
                DebugParameterKind.OBJECT,
                fields = listOf(
                    parameter("total", "long", DebugParameterKind.LONG, description = "总数"),
                    parameter(
                        "items",
                        "java.util.List",
                        DebugParameterKind.LIST,
                        description = "条目列表",
                        element = parameter(
                            "element",
                            "demo.Item",
                            DebugParameterKind.OBJECT,
                            fields = listOf(
                                parameter(
                                    "name",
                                    "java.lang.String",
                                    DebugParameterKind.STRING,
                                    description = "名称"
                                )
                            )
                        )
                    )
                )
            )
        )
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "demo.PageResult",
                        kind = "json",
                        body = """
                            {
                              "total": 1,
                              "items": [
                                {
                                  "name": "a"
                                }
                              ]
                            }
                        """.trimIndent(),
                        elapsedMs = 3
                    )
                )
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                view.ensureEditorForTest()
                assertFalse("comments should default to off", view.commentsEnabledForTest())
                assertEquals(0, view.commentInlayCountForTest())

                view.setCommentsForTest(true)
                assertTrue(view.commentsEnabledForTest())
                // total / items / items.name 都有文档
                assertEquals(3, view.commentInlayCountForTest())

                view.setCommentsForTest(false)
                assertEquals(0, view.commentInlayCountForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result json key hover provides field documentation`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            returnType = parameter(
                "result",
                "demo.PageResult",
                DebugParameterKind.OBJECT,
                fields = listOf(
                    parameter("total", "long", DebugParameterKind.LONG, description = "总数"),
                    parameter(
                        "items",
                        "java.util.List",
                        DebugParameterKind.LIST,
                        description = "条目列表",
                        element = parameter(
                            "element",
                            "demo.Item",
                            DebugParameterKind.OBJECT,
                            fields = listOf(
                                parameter(
                                    "name",
                                    "java.lang.String",
                                    DebugParameterKind.STRING,
                                    description = "名称"
                                )
                            )
                        )
                    )
                )
            )
        )
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "demo.PageResult",
                        kind = "json",
                        body = """
                            {
                              "total": 1,
                              "items": [
                                {
                                  "name": "a"
                                }
                              ]
                            }
                        """.trimIndent(),
                        elapsedMs = 3
                    )
                )
                // 提交 PSI，悬停文档链看到的是最新 JSON 树
                panel.resultViewForTest().ensureEditorForTest()
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                val file = view.jsonPsiFileForTest()
                val text = view.textForTest()
                // 顶层 key 与 lists 元素 key 都能按路径找到字段文档
                val hints = listOf("\"total\"", "\"name\"").map { key ->
                    val offset = text.indexOf(key) + 2
                    var targets: List<DocumentationTarget> = emptyList()
                    ApplicationManager.getApplication().runReadAction(
                        Computable {
                            targets = DebugJsonDocumentationTargetProvider()
                                .documentationTargets(file, offset)
                        }
                    )
                    assertEquals(1, targets.size)
                    targets[0].computeDocumentationHint()
                }
                assertNotNull(hints[0])
                assertTrue(hints[0]!!, hints[0]!!.contains("long"))
                assertTrue(hints[0]!!, hints[0]!!.contains("总数"))
                assertNotNull(hints[1])
                assertTrue(hints[1]!!, hints[1]!!.contains("名称"))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test text result drops stale field documentation`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            returnType = parameter(
                "result",
                "demo.PageResult",
                DebugParameterKind.OBJECT,
                fields = listOf(parameter("total", "long", DebugParameterKind.LONG, description = "总数"))
            )
        )
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "demo.PageResult",
                        kind = "json",
                        body = """{"total": 1}""",
                        elapsedMs = 3
                    )
                )
                panel.resultViewForTest().ensureEditorForTest()
            }
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "hello",
                        elapsedMs = 1
                    )
                )
                val view = panel.resultViewForTest()
                val offset = view.jsonPsiFileForTest().text.indexOf("\"total\"") + 2
                assertNull(DebugJsonDocumentation.parameterAt(view.jsonPsiFileForTest(), offset))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json toolbar sits vertically on the right of the json editor`() {
        val panel = panel(requestParameter())
        try {
            assertTrue("JSON toolbar should sit on the editor's right edge", panel.jsonToolbarOnRightForTest())
            // 图标条直接显示，不做悬停显隐
            assertTrue("JSON mode shows the toolbar directly", panel.jsonToolbarVisibleForTest())

            panel.switchJsonModeForTest(false)
            assertFalse("form mode hides the toolbar", panel.jsonToolbarVisibleForTest())

            panel.switchJsonModeForTest(true)
            assertTrue("switching back to JSON shows the toolbar", panel.jsonToolbarVisibleForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result toolbar sits vertically on the right of the body`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertTrue(
                "result toolbar should sit on the editor's right edge",
                panel.resultViewForTest().toolbarOnRightForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result toolbar is shown directly without hovering`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            val view = panel.resultViewForTest()
            // 图标条不依赖悬停，组件本身始终可见；无结果时只是动作被隐藏
            assertTrue("result toolbar should be shown directly", view.toolbarVisibleForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json wrap toggle switches soft wraps`() {
        val panel = panel(requestParameter())
        try {
            panel.jsonEditorForTest().setDisposedWith(panel)
            ApplicationManager.getApplication().invokeAndWait {
                panel.setJsonSoftWrapForTest(true)
            }
            var wrap = false
            ApplicationManager.getApplication().invokeAndWait {
                wrap = panel.jsonSoftWrapEnabledForTest()
            }
            assertTrue(wrap)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result view defaults to single line`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertFalse("result view should default to single line", panel.resultViewForTest().wrapLinesEnabled)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json mode builds folding regions from psi`() {
        val panel = panel(
            parameter(
                "request",
                "demo.WeatherRequest",
                DebugParameterKind.OBJECT,
                fields = listOf(
                    parameter("city", "java.lang.String", DebugParameterKind.STRING),
                    parameter("lat", "double", DebugParameterKind.DOUBLE)
                )
            )
        )
        try {
            // 纯文本 document 没有 PsiFile，JSON folding builder 不会产生任何区域
            assertTrue("JSON 编辑器应基于 PSI 文件", panel.jsonFoldRegionCountForTest() > 0)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json editor installs fold regions`() {
        val panel = panel(requestParameter())
        try {
            val field = panel.jsonEditorForTest()
            field.setDisposedWith(panel)
            var regions = 0
            var outline = false
            var lineNumbers = false
            ApplicationManager.getApplication().invokeAndWait {
                // 编辑器创建时折叠区域就装进折叠模型；折叠栏可见才会画箭头
                val editor = field.getEditor(true)
                regions = panel.jsonEditorFoldRegionCountForTest()
                outline = editor?.settings?.isFoldingOutlineShown ?: false
                lineNumbers = editor?.settings?.isLineNumbersShown ?: false
            }
            assertTrue("folding outline should be visible", outline)
            assertTrue("line numbers should be visible", lineNumbers)
            assertTrue("fold regions=$regions", regions > 0)

            // 文本变化后重建：多行嵌套对象应重新得到折叠区域
            ApplicationManager.getApplication().invokeAndWait {
                panel.setJsonTextForTest("{\n  \"a\": {\n    \"b\": 1\n  }\n}")
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            var rebuilt = 0
            ApplicationManager.getApplication().invokeAndWait {
                rebuilt = panel.jsonEditorFoldRegionCountForTest()
            }
            assertTrue("rebuilt fold regions=$rebuilt", rebuilt > 0)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json syntax errors are highlighted`() {
        val panel = panel(requestParameter())
        try {
            val field = panel.jsonEditorForTest()
            field.setDisposedWith(panel)
            var valid = -1
            ApplicationManager.getApplication().invokeAndWait {
                valid = panel.jsonSyntaxErrorCountForTest()
            }
            assertEquals("valid template should have no syntax errors", 0, valid)

            // 缺值：平台解析器产出 PsiErrorElement
            assertJsonErrorHighlighted(panel, "{\n  \"city\": \n}", "missing value should be highlighted")

            // 尾逗号：平台解析器不报错，严格 JSON 校验兜底
            assertJsonErrorHighlighted(panel, "{\n  \"city\": \"ok\",\n}", "trailing comma should be highlighted")

            // 修好之后错误高亮随重建移除
            ApplicationManager.getApplication().invokeAndWait {
                panel.setJsonTextForTest("{\n  \"city\": \"ok\"\n}")
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            var fixed = -1
            ApplicationManager.getApplication().invokeAndWait {
                fixed = panel.jsonSyntaxErrorCountForTest()
            }
            assertEquals(0, fixed)
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 替换 JSON 文本后断言出现语法错误高亮。 */
    private fun assertJsonErrorHighlighted(panel: DebugNavigatorPanel, text: String, message: String) {
        ApplicationManager.getApplication().invokeAndWait {
            panel.setJsonTextForTest(text)
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        var broken = 0
        ApplicationManager.getApplication().invokeAndWait {
            broken = panel.jsonSyntaxErrorCountForTest()
        }
        assertTrue("$message, got $broken", broken > 0)
    }

    fun `test log area appends new lines incrementally`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.renderLogsForTest(listOf("a", "b"))
            assertEquals("a\nb", panel.logTextForTest().normalizedNewlines())

            panel.renderLogsForTest(listOf("a", "b", "c"))
            assertEquals("a\nb\nc", panel.logTextForTest().normalizedNewlines())

            // 容器清空日志或环形缓冲滚动后重新回到全量渲染
            panel.renderLogsForTest(emptyList())
            assertEquals("", panel.logTextForTest())
            panel.renderLogsForTest(listOf("x"))
            assertEquals("x", panel.logTextForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test auto scroll is enabled by default and can be toggled`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertTrue(panel.autoScrollEnabledForTest())

            panel.toggleAutoScrollForTest()
            assertFalse(panel.autoScrollEnabledForTest())

            panel.toggleAutoScrollForTest()
            assertTrue(panel.autoScrollEnabledForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test copy text strips ansi escapes`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.renderLogsForTest(listOf("\u001B[1;31mred\u001B[0m", "plain"))

            assertEquals("red\nplain", panel.copyableLogsForTest())
            assertTrue(panel.copyLogsEnabledForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test clear logs only clears the view`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.renderLogsForTest(listOf("a", "b"))
            assertEquals("a\nb", panel.logTextForTest().normalizedNewlines())
            assertTrue(panel.copyLogsEnabledForTest())

            panel.clearLogsForTest()
            assertEquals("", panel.logTextForTest())
            assertFalse(panel.copyLogsEnabledForTest())

            // 清空后新的日志仍能继续显示
            panel.renderLogsForTest(listOf("c"))
            assertEquals("c", panel.logTextForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test log view defaults to single line and supports wrap toggle`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertFalse(panel.logWrapEnabledForTest())
            assertFalse(panel.logWrapLinesForTest())
            assertFalse(panel.logTracksViewportWidthForTest())

            panel.toggleLogWrapForTest()
            assertTrue(panel.logWrapEnabledForTest())
            assertTrue(panel.logWrapLinesForTest())
            assertTrue(panel.logTracksViewportWidthForTest())

            panel.toggleLogWrapForTest()
            assertFalse(panel.logWrapLinesForTest())
            assertFalse(panel.logTracksViewportWidthForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test log view uses the editor scheme like the run console`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            val scheme = EditorColorsManager.getInstance().globalScheme
            assertEquals(scheme.defaultBackground, panel.logBackgroundForTest())
            assertEquals(scheme.editorFontName, panel.logFontFamilyForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result view uses the editor font and shows line numbers`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "demo.Result",
                        kind = "json",
                        body = """
                            {
                              "a": {
                                "b": 1
                              }
                            }
                        """.trimIndent(),
                        elapsedMs = 12
                    )
                )
            }
            val scheme = EditorColorsManager.getInstance().globalScheme
            ApplicationManager.getApplication().invokeAndWait {
                // 结果正文与 Logs 用同一套编辑器字体
                assertEquals(scheme.editorFontName, panel.resultFontFamilyForTest())
                assertTrue("line numbers should be visible", panel.resultLineNumbersShownForTest())
                assertTrue("json body should use the json editor", panel.resultJsonModeForTest())
            }
            ApplicationManager.getApplication().invokeAndWait {
                assertTrue("json result should install fold regions", panel.resultFoldRegionCountForTest() > 0)
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result toolbar drops fold actions and adds single line toggle`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            val view = panel.resultViewForTest()
            assertEquals(
                listOf(
                    "SpEL Expression",
                    "Show as Table",
                    "Generate Entity Class",
                    "Preview HTML",
                    "Show Field Comments",
                    "Format Result",
                    "Copy Result",
                    "Show as Single Line",
                    "Wrap Lines"
                ),
                view.toolbarActionTextsForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test single line merges line breaks and restores them`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "json",
                        body = """
                            {
                              "city": "a",
                              "items": [
                                1,
                                2
                              ]
                            }
                        """.trimIndent(),
                        elapsedMs = 2
                    )
                )
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                view.ensureEditorForTest()
                assertFalse(view.singleLineForTest())
                assertTrue("原始结果保留换行", view.textForTest().contains('\n'))

                view.setSingleLineForTest(true)
                assertTrue(view.singleLineForTest())
                val compacted = view.textForTest()
                assertFalse("单行显示不应包含换行", compacted.contains('\n'))
                // 行首缩进与行尾空白不保留，行间只用单个空格连接
                assertFalse("单行显示不应包含制表符", compacted.contains('\t'))
                assertFalse("单行显示不应保留连续缩进空格", compacted.contains("  "))
                assertEquals("压缩结果应保持字段值", "{ \"city\": \"a\", \"items\": [ 1, 2 ] }", compacted)

                view.setSingleLineForTest(false)
                assertFalse(view.singleLineForTest())
                assertTrue("关闭后恢复原始换行", view.textForTest().contains('\n'))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test single line collapses inner whitespace outside string values`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "json",
                        // 结构外包含连续空格与制表符，字符串值内部也含连续空格与制表符
                        body = "{\n  \"city\":\t\"a\",\n  \"note\": \"hello   world\",\n  \"raw\": \"x\ty\"\n}",
                        elapsedMs = 2
                    )
                )
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                view.ensureEditorForTest()
                view.setSingleLineForTest(true)
                val compacted = view.textForTest()
                // 结构外的缩进、连续空格与制表符折叠成单个空格
                assertTrue("结构外空白应折叠成单个空格", compacted.startsWith("{ \"city\": \"a\","))
                // 字符串值内的连续空格与制表符保持原样
                assertTrue("字符串值内的连续空格应保留", compacted.contains("\"note\": \"hello   world\""))
                assertTrue("字符串值内的制表符应保留", compacted.contains("\"raw\": \"x\ty\""))
                assertEquals(
                    "{ \"city\": \"a\", \"note\": \"hello   world\", \"raw\": \"x\ty\" }",
                    compacted
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test text result stays on the plain editor`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "hello",
                        elapsedMs = 5
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                assertFalse("text body should not use the json editor", panel.resultJsonModeForTest())
                assertEquals("hello", panel.resultTextForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test text result normalizes line separators and trailing spaces`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "东北 2003米  \r\n东南 448米\t\r\n\r\n尾行\r\n",
                        elapsedMs = 1
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                // \r 与行尾空格在软换行下会被折成空续行，展示前必须清掉
                assertEquals(
                    "东北 2003米\n东南 448米\n\n尾行\n",
                    panel.resultTextForTest()
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test html text result offers embedded preview`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "  <!DOCTYPE html>\n<html><body><h1>lucky</h1></body></html>",
                        elapsedMs = 7
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue("html body should enable the preview action", view.htmlPreviewAvailableForTest())
                // 结果默认仍展示源码，预览由工具栏按钮主动切换
                assertFalse("preview should be off by default", view.htmlPreviewShownForTest())
                assertFalse(panel.resultJsonModeForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test non html text result has no preview`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "hello <b>world</b>",
                        elapsedMs = 1
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                // 只有以 doctype/html 开头的正文才当作页面
                assertFalse(panel.resultViewForTest().htmlPreviewAvailableForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test xml result uses xml highlighting and folds tags`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = """
                            <?xml version="1.0" encoding="UTF-8"?>
                            <root>
                              <item>
                                <name>lucky</name>
                              </item>
                            </root>
                        """.trimIndent(),
                        elapsedMs = 4
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                // XML 正文走 XML 文件类型编辑器：语法高亮 + 标签折叠
                assertTrue("xml body should use the xml editor", view.xmlModeForTest())
                assertEquals("xml", view.currentFileTypeForTest()?.defaultExtension)
                assertEquals("Xml", view.kindTextForTest())
                // XML 不是 HTML：不提供页面预览
                assertFalse(view.htmlPreviewAvailableForTest())

                view.ensureEditorForTest()
                // root 与 item 的内容跨行，各生成一个折叠区；name 单行不折叠
                assertTrue("xml result should install fold regions", view.foldRegionCountForTest() >= 2)
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test html result uses html highlighting and folds tags`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = """
                            <!DOCTYPE html>
                            <html>
                            <head><title>lucky</title></head>
                            <body>
                              <h1>Hello</h1>
                              <p>world</p>
                            </body>
                            </html>
                        """.trimIndent(),
                        elapsedMs = 6
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                // HTML 默认展示带高亮的源码，预览由工具栏按钮切换
                assertTrue("html body should use the html editor", view.htmlSourceModeForTest())
                assertEquals("html", view.currentFileTypeForTest()?.defaultExtension)
                assertEquals("Html", view.kindTextForTest())
                assertTrue(view.htmlPreviewAvailableForTest())
                assertFalse(view.htmlPreviewShownForTest())

                view.ensureEditorForTest()
                // html 与 body 的内容跨行，各生成一个折叠区
                assertTrue("html result should install fold regions", view.foldRegionCountForTest() >= 2)
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /**
     * Markdown 结果：识别为 Markdown、默认进预览、提供预览开关但不提供格式化。
     *
     * 预览需要 JCEF，单测环境不一定可用，因此不断言预览卡片已经展示，
     * 只验证“预览可用 + 关掉预览后回到 Markdown 源码编辑器”。
     */
    fun `test markdown result is detected and offers preview`() {
        val markdown = """
            **我的能力：**

            - 📤 支持文件上传
            - 📥 支持结果下载
        """.trimIndent()
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = markdown,
                        elapsedMs = 3
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Markdown", view.kindTextForTest())
                assertTrue("markdown body should be detected", view.markdownModeForTest())
                assertTrue("markdown body should offer the preview action", view.htmlPreviewAvailableForTest())
                assertTrue("markdown defaults to the preview", view.markdownPreviewEnabledForTest())
                // Markdown 没有平台格式化器：重排会改动正文
                assertFalse("markdown should not be formattable", view.formatAvailableForTest())
                assertEquals(markdown, view.textForTest())

                view.togglePreviewForTest(false)
                assertTrue("closing the preview shows the markdown source", view.markdownSourceModeForTest())
                assertFalse(view.markdownPreviewEnabledForTest())
                assertEquals(markdown, view.textForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /**
     * 预览渲染状态联动渲染遮罩：未渲染默认隐藏，渲染中显示，成功/失败隐藏。
     *
     * 不依赖 JCEF：直接驱动状态机，验证遮罩显隐与状态一致。
     */
    fun `test preview render state drives the rendering overlay`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "<html><body><p>hi</p></body></html>",
                        elapsedMs = 4
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                // HTML 结果默认展示源码，尚未渲染，遮罩隐藏
                assertEquals(PreviewRenderState.NOT_RENDERED, view.previewRenderStateForTest())
                assertFalse(view.previewOverlayVisibleForTest())

                view.forcePreviewRenderStateForTest(PreviewRenderState.RENDERING)
                assertEquals(PreviewRenderState.RENDERING, view.previewRenderStateForTest())
                assertTrue("rendering must show the overlay", view.previewOverlayVisibleForTest())

                view.forcePreviewRenderStateForTest(PreviewRenderState.SUCCESS)
                assertEquals(PreviewRenderState.SUCCESS, view.previewRenderStateForTest())
                assertFalse(view.previewOverlayVisibleForTest())

                view.forcePreviewRenderStateForTest(PreviewRenderState.FAILURE)
                assertEquals(PreviewRenderState.FAILURE, view.previewRenderStateForTest())
                assertFalse(view.previewOverlayVisibleForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json result formats with the platform formatter`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "json",
                        body = """{"a":1,"tags":[1,2]}""",
                        elapsedMs = 2
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue("json body should be formattable", view.formatAvailableForTest())
                assertTrue(view.jsonModeForTest())
                view.formatForTest()
                val formatted = view.textForTest()
                assertEquals(
                    """
                    {
                      "a": 1,
                      "tags": [
                        1,
                        2
                      ]
                    }
                    """.trimIndent(),
                    formatted
                )
                // 幂等：再次格式化不应再改变文本
                view.formatForTest()
                assertEquals(formatted, view.textForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json result with comments formats with the platform formatter`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "json",
                        body = """{"a":1,"tags":[1,2]} // 行尾注释""",
                        elapsedMs = 2
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                // 带注释的 JSON 仍按 JSON 展示：严格解析会把它误判成纯文本
                assertTrue("commented json should use the json editor", view.jsonModeForTest())
                assertTrue("commented json should be formattable", view.formatAvailableForTest())
                view.formatForTest()
                assertEquals(
                    """
                    {
                      "a": 1,
                      "tags": [
                        1,
                        2
                      ]
                    } // 行尾注释
                    """.trimIndent(),
                    view.textForTest()
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test incomplete json result formats with the platform formatter`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "json",
                        body = """{"a":"未闭合""",
                        elapsedMs = 2
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue("incomplete json should use the json editor", view.jsonModeForTest())
                assertTrue("incomplete json should be formattable", view.formatAvailableForTest())
                view.formatForTest()
                val formatted = view.textForTest()
                // 未闭合字符串原样保留，已识别的键值按平台缩进排版
                assertTrue(formatted, formatted.contains("\"a\""))
                assertTrue(formatted, formatted.contains("未闭合"))
                assertTrue(formatted, formatted.lines().size > 1)
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test xml result formats with the platform formatter`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "<root><item><name>lucky</name></item></root>",
                        elapsedMs = 3
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue("xml body should be formattable", view.formatAvailableForTest())
                view.formatForTest()
                val formatted = view.textForTest()
                // 平台格式化器把每个标签拆到独立缩进行
                assertTrue("formatted xml should span several lines: $formatted", formatted.lines().size >= 4)
                assertTrue(formatted.contains("<name>lucky</name>"))
                // 幂等：再次格式化不应再改变文本
                view.formatForTest()
                assertEquals(formatted, view.textForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test html result formats with the platform formatter`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "<!DOCTYPE html><html><head><title>lucky</title></head>" +
                            "<body><h1>Hello</h1></body></html>",
                        elapsedMs = 3
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue("html body should be formattable", view.formatAvailableForTest())
                view.formatForTest()
                val formatted = view.textForTest()
                assertTrue("formatted html should span several lines: $formatted", formatted.lines().size >= 4)
                assertTrue(formatted.contains("<title>lucky</title>"))
                // 幂等：再次格式化不应再改变文本
                view.formatForTest()
                assertEquals(formatted, view.textForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test text result is not formattable`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "hello",
                        elapsedMs = 1
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertFalse("plain text has no structure to reformat", view.formatAvailableForTest())
                view.formatForTest()
                assertEquals("hello", view.textForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test next result resets html preview state`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "<html><body>page</body></html>",
                        elapsedMs = 2
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "demo.PageResult",
                        kind = "json",
                        body = "{\"items\":[]}",
                        elapsedMs = 3
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                // 新结果不是 HTML：预览按钮消失，正文回到 JSON 源码
                val view = panel.resultViewForTest()
                assertFalse(view.htmlPreviewAvailableForTest())
                assertFalse(view.htmlPreviewShownForTest())
                assertTrue(panel.resultJsonModeForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result meta shows a short return type link with full path tooltip`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.util.List<demo.PageResult>",
                        kind = "json",
                        body = """{"items":[]}""",
                        elapsedMs = 12
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                // 正文只显示简单类型，容器类与泛型参数各自带自己的全路径
                assertEquals("List<PageResult>", view.returnTypeLinkTextForTest())
                assertEquals(
                    listOf("java.util.List", "demo.PageResult"),
                    view.returnTypeSegmentTooltipsForTest()
                )
                // 两个类名片段用不同颜色区分
                assertEquals(
                    "container class and type argument should use different colors",
                    2,
                    view.returnTypeSegmentColorsForTest().distinct().size
                )
                // 三个胶囊按「状态、执行时间、返回值类型」排一行；数据类型图标单独贴最右
                assertTrue("meta pills should be laid out in order", view.metaPillsInOrderForTest())
                assertEquals(
                    listOf("SUCCESS", "12 ms", "List<PageResult>"),
                    view.metaPillTextsForTest()
                )
                assertTrue("kind label should sit on the far right", view.kindLabelOnRightForTest())
                assertEquals("Json", view.kindTextForTest())
                // 三个胶囊字体完全一致（含类型胶囊内的类名片段）
                val fonts = view.metaPillFontsForTest()
                assertTrue(
                    "pills should share one font: $fonts",
                    fonts.all {
                        it.name == fonts.first().name &&
                            it.size == fonts.first().size &&
                            it.isBold
                    }
                )
                // 成功状态用绿色
                val statusColor = view.statusPillForegroundForTest()
                assertTrue("success status should be green: $statusColor", statusColor.green > statusColor.red)
                val elapsedColor = view.elapsedForegroundForTest()
                assertTrue(
                    "elapsed time should use a warm accent color: $elapsedColor",
                    elapsedColor.red > elapsedColor.blue
                )
                // 类型胶囊不再用中性灰底
                val pillColor = view.typePillBackgroundForTest()
                assertTrue(
                    "return type pill should not be neutral gray: $pillColor",
                    pillColor.red != pillColor.green || pillColor.green != pillColor.blue
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test failure pills show red status and text kind`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Failure(
                        code = DebugErrorCode.TIMEOUT,
                        message = "执行超时",
                        elapsedMs = 5
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                // 状态红、耗时、错误标题；数据类型下拉贴最右并显示 Txt
                assertEquals(
                    listOf("ERROR", "5 ms", "[TIMEOUT] 执行超时"),
                    view.metaPillTextsForTest()
                )
                assertEquals("Txt", view.kindTextForTest())
                assertTrue("kind label should sit on the far right", view.kindLabelOnRightForTest())
                val statusColor = view.statusPillForegroundForTest()
                assertTrue("failure status should be red: $statusColor", statusColor.red > statusColor.green)
                assertTrue(view.metaPillsInOrderForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test kind label maps json txt html xml and image results`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            fun render(kind: String, body: String) {
                ApplicationManager.getApplication().invokeAndWait {
                    panel.renderOutcomeForTest(
                        DebugCallOutcome.Success(
                            returnType = "java.lang.String",
                            kind = kind,
                            body = body,
                            elapsedMs = 1
                        )
                    )
                }
            }

            fun assertKind(expectedText: String) {
                ApplicationManager.getApplication().invokeAndWait {
                    val view = panel.resultViewForTest()
                    assertEquals(expectedText, view.kindTextForTest())
                    assertTrue("kind label should sit on the far right", view.kindLabelOnRightForTest())
                }
            }

            render("text", "hello")
            assertKind("Txt")

            render("text", "<?xml version=\"1.0\"?><root/>")
            assertKind("Xml")

            render("text", "<!DOCTYPE html><html><body>x</body></html>")
            assertKind("Html")

            // 旧的 bytes 文本结果统一按 kind 展示，不再嗅探 Base64 内容
            render("bytes", "Base64 长度：8\n\niVBORw0KGgo")
            assertKind("Bytes")

            render("bytes", "Base64 长度：4\n\nAAAA")
            assertKind("Bytes")

            render("json", "{}")
            assertKind("Json")
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test kind label keeps file type colors`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            fun colorOf(kind: String, body: String): Color {
                ApplicationManager.getApplication().invokeAndWait {
                    panel.renderOutcomeForTest(
                        DebugCallOutcome.Success(
                            returnType = "java.lang.String",
                            kind = kind,
                            body = body,
                            elapsedMs = 1
                        )
                    )
                }
                var color: Color? = null
                ApplicationManager.getApplication().invokeAndWait {
                    color = panel.resultViewForTest().kindColorForTest()
                }
                return color!!
            }

            // 文字颜色沿用平台文件类型图标主色：JSON 紫、XML 橙、HTML 绿
            val json = colorOf("json", "{}")
            assertTrue("json label should stay purple: $json", json.blue > json.red && json.blue > json.green)
            val xml = colorOf("text", "<root><item>1</item></root>")
            assertTrue("xml label should stay orange: $xml", xml.red > xml.green && xml.red > xml.blue)
            val html = colorOf("text", "<!DOCTYPE html><html><body>x</body></html>")
            assertTrue("html label should stay green: $html", html.green > html.red && html.green > html.blue)

            // 下拉项与右上角类型同字体、同颜色，并带平台文件类型图标
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals(
                    listOf(
                        "Auto (Html)", "Json", "Xml", "Html", "Markdown", "Yaml",
                        "Properties", "Java", "Sql", "Txt"
                    ),
                    view.kindOptionsForTest()
                )
                val kindFont = view.kindFontForTest()
                assertEquals("类型文字应与胶囊同字体", view.metaPillFontsForTest()[0], kindFont)
                assertNotNull("数据类型应带平台文件类型图标", view.kindIconForTest())
                val htmlOption = view.kindOptionVisualForTest("Html")!!
                assertEquals("Html", htmlOption.first)
                assertEquals("下拉项字体应与右上角一致", kindFont, htmlOption.second)
                assertEquals("下拉项颜色应与右上角一致", view.kindColorForTest(), htmlOption.third)
                val autoOption = view.kindOptionVisualForTest(null)!!
                assertEquals("Auto (Html)", autoOption.first)
                assertEquals(kindFont, autoOption.second)
                // 箭头已隐藏：类型文字贴整行最右侧，点击文字弹出下拉
                assertTrue("下拉箭头按钮应仍可被找到", view.kindArrowButtonCountForTest() > 0)
                assertFalse("下拉箭头应隐藏", view.kindArrowButtonVisibleForTest())
                assertEquals("隐藏后箭头不应占宽度", 0, view.kindArrowButtonWidthForTest())
                assertEquals("数据类型文字应贴到最右边缘", 0, view.kindAreaRightGapForTest())
                // 平台绘制当前值时会把前景色改成 ComboBox 默认色，类型色不能被冲掉
                assertEquals(
                    "下拉文字应保留类型色",
                    view.kindColorForTest(),
                    view.kindValueForegroundAfterRepaintForTest()
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result data type can be switched manually`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 接口签名写了 String，实际返回 JSON：正文内容自动识别为 JSON
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = """{"province":"湖北省","city":"荆州市"}""",
                        elapsedMs = 7
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Json", view.kindTextForTest())
                assertTrue("string JSON body should use the json editor", view.jsonModeForTest())
                assertTrue("string JSON body should offer SpEL", view.expressionToggleVisibleForTest())
                assertTrue("success result should allow switching", view.kindSwitchableForTest())

                // 手动切到 JSON：高亮、折叠、格式化与 SpEL 入口一起生效
                view.selectKindForTest("Json")
                assertEquals("Json", view.kindTextForTest())
                assertTrue("manual JSON should use the json editor", view.jsonModeForTest())
                assertTrue("manual JSON should be formattable", view.formatAvailableForTest())
                assertTrue("manual JSON should offer SpEL", view.expressionToggleVisibleForTest())
                assertTrue(view.kindHintForTest().orEmpty().contains("manual"))
                val jsonColor = view.kindColorForTest()
                assertTrue("json label should turn purple: $jsonColor", jsonColor.blue > jsonColor.red)
                // 切换类型后平台重绘会覆盖前景色，必须仍然显示 Json 的紫色
                assertEquals(
                    "切换后下拉文字颜色不应丢失",
                    jsonColor,
                    view.kindValueForegroundAfterRepaintForTest()
                )

                // 回到 Auto：重新按返回值类型与正文识别，String JSON 仍识别为 JSON
                view.selectKindForTest(null)
                assertEquals("Json", view.kindTextForTest())
                assertTrue(view.jsonModeForTest())
                assertTrue(view.expressionToggleVisibleForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test manual data type sticks to the debug panel`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            fun render(kind: String, body: String) {
                ApplicationManager.getApplication().invokeAndWait {
                    panel.renderOutcomeForTest(
                        DebugCallOutcome.Success(
                            returnType = "java.lang.String",
                            kind = kind,
                            body = body,
                            elapsedMs = 1
                        )
                    )
                }
            }

            render("json", """{"a":1}""")
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                // JSON 结果手动切成纯文本
                view.selectKindForTest("Txt")
                assertEquals("Txt", view.kindTextForTest())
                assertFalse(view.jsonModeForTest())
                assertFalse(view.expressionToggleVisibleForTest())
            }

            // 同一个接口页重复执行沿用手动选择：只切一次，不需要每次都切
            render("json", """{"a":2}""")
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Txt", view.kindTextForTest())
                assertFalse(view.jsonModeForTest())

                // 选 Auto 恢复自动识别
                view.selectKindForTest(null)
                assertEquals("Json", view.kindTextForTest())
                assertTrue(view.jsonModeForTest())
            }

            // 失败正文固定是纯文本：不提供切换入口，但保留开关给下次成功结果
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Failure(
                        code = DebugErrorCode.TIMEOUT,
                        message = "执行超时",
                        elapsedMs = 2
                    )
                )
                val view = panel.resultViewForTest()
                assertEquals("Txt", view.kindTextForTest())
                assertFalse("failure body should not be switchable", view.kindSwitchableForTest())
                assertNull("failure body should not offer the switch hint", view.kindHintForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test return type segments resolve to their own classes`() {
        myFixture.addFileToProject("demo/PageResult.java", "package demo; public class PageResult { }")
        myFixture.addFileToProject("demo/PageItem.java", "package demo; public class PageItem { }")
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "demo.PageResult<demo.PageItem>",
                        kind = "json",
                        body = "[]",
                        elapsedMs = 1
                    )
                )
            }
            // 容器类与泛型参数各自解析到自己的类，点击分别跳转
            assertEquals(
                listOf("demo.PageResult", "demo.PageItem"),
                panel.resultViewForTest().resolvedReturnTypeSegmentsForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test log scrollbar follows console and actions sit on the right`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 平台控制台自带右侧滚动条，日志区不再做左右镜像
            assertTrue(panel.logScrollBarRightSideForTest())
            assertTrue(panel.logActionsOnRightForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test log actions update on the EDT`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 平台 2026.x 拒绝默认的 OLD_EDT，工具栏动作必须显式选择更新线程
            assertEquals(
                List(4) { ActionUpdateThread.EDT },
                panel.logActionUpdateThreadsForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test more menu hosts header switches only`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 参数模式已移到 Args 行右侧的下拉框，不再进入「更多」菜单
            assertEquals(
                listOf("Show method path", "Web server"),
                panel.moreOptionsForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test argument mode combo sits on the args header right`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertEquals(listOf("Form", "Json", "Label"), panel.argumentModeOptionsForTest())
            assertTrue(
                "mode combo should sit at the args header right",
                panel.argumentModeComboOnHeaderRightForTest()
            )
            // 箭头已去掉：模式文字贴 Args 行最右侧，点击文字展开下拉
            assertTrue("mode combo arrow should be hidden", panel.argumentModeComboArrowHiddenForTest())
            assertEquals("模式文字应贴到最右边缘", 0, panel.argumentModeRightGapForTest())
            // 简单参数默认表单模式
            assertEquals("Form", panel.argumentModeComboSelectedForTest())
            assertFalse(panel.isJsonModeForTest())
            assertTrue(panel.argumentModeComboEnabledForTest())

            // 下拉选择 JSON：参数卡片与内部状态同步切换
            panel.selectArgumentModeForTest(1)
            assertTrue(panel.isJsonModeForTest())
            assertEquals("Json", panel.argumentModeComboSelectedForTest())

            panel.selectArgumentModeForTest(0)
            assertFalse(panel.isJsonModeForTest())
            assertEquals("Form", panel.argumentModeComboSelectedForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test argument mode combo follows the default json mode`() {
        val panel = panel(requestParameter())
        try {
            // 对象参数默认整段 JSON 编辑，下拉框应直接显示 Json
            assertTrue(panel.isJsonModeForTest())
            assertEquals("Json", panel.argumentModeComboSelectedForTest())

            // 内部切回表单时，下拉框跟随更新
            panel.switchJsonModeForTest(false)
            assertEquals("Form", panel.argumentModeComboSelectedForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test label mode replaces args tab with per parameter tabs`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT)
        )
        try {
            // 下拉选择 Label：每个方法参数抽成一枚标签
            panel.selectArgumentModeForTest(2)
            assertTrue(panel.isLabelModeForTest())
            assertEquals("Label", panel.argumentModeComboSelectedForTest())
            assertEquals(listOf("token", "count"), panel.labelTabLabelsForTest())
            // Args 胶囊隐藏，参数标签从原 Args 位置开始
            assertTrue(panel.argsTabHiddenInLabelModeForTest())
            assertTrue(
                "parameter tabs should take the args tab position",
                panel.labelTabsOnArgsRowForTest()
            )

            // 默认选中第一个参数：下方显示该参数的代码编辑器
            assertEquals(0, panel.selectedLabelIndexForTest())
            assertTrue(panel.labelTabSelectedForTest(0))
            assertFalse(panel.labelTabSelectedForTest(1))
            assertEquals(0, panel.shownLabelEditorForTest())
            // String 与 int 都是简单类型，默认进入 Simple 模式；int 的示例值为 0
            assertEquals(DebugLabelMode.SIMPLE, panel.labelArgumentModeForTest(0))
            assertEquals(DebugLabelMode.SIMPLE, panel.labelArgumentModeForTest(1))
            assertEquals("0", panel.labelEditorTextForTest(1)?.trim())

            // 点击第二个参数标签：编辑器跟着切换
            panel.selectLabelTabForTest(1)
            assertEquals(1, panel.selectedLabelIndexForTest())
            assertTrue(panel.labelTabSelectedForTest(1))
            assertEquals(1, panel.shownLabelEditorForTest())

            // 切回表单：Args 胶囊恢复显示
            panel.selectArgumentModeForTest(0)
            assertFalse(panel.argsTabHiddenInLabelModeForTest())
            assertFalse(panel.isLabelModeForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test label editor shows line numbers in the logs font`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.selectArgumentModeForTest(2)
            panel.setLabelEditorTextForTest(0, "中文参数")
            var font: String? = null
            var lineNumbers: Boolean? = null
            var editorBackground: Color? = null
            ApplicationManager.getApplication().invokeAndWait {
                font = panel.labelEditorFontFamilyForTest(0)
                lineNumbers = panel.labelEditorLineNumbersForTest(0)
                editorBackground = panel.labelEditorBackgroundForTest(0)
            }
            // 字体与 Logs 窗口、编辑器 scheme 完全一致；中文由编辑器文本层回退显示
            assertEquals(panel.logFontFamilyForTest(), font)
            assertEquals(EditorColorsManager.getInstance().globalScheme.editorFontName, font)
            assertEquals(panel.logBackgroundForTest(), editorBackground)
            assertTrue("label editor should show line numbers", lineNumbers == true)
            // 中文按原样保存与读取，不经过任何编码转换，不会乱码；
            // Simple 模式直接输入字面量，不需要 JSON 引号
            assertEquals("中文参数", panel.labelEditorTextForTest(0))
            assertEquals("中文参数", panel.labelValuesForTest()["token"])
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test non json creatable parameter defaults to label java mode`() {
        val panel = panel(
            parameter("page", "demo.Page", DebugParameterKind.OBJECT, jsonCreatable = false),
            parameter("token", "java.lang.String", DebugParameterKind.STRING)
        )
        try {
            // 没有无参构造/@JsonCreator 的实体无法用 Json 构造，默认进 Label 并给 Java 骨架
            assertTrue("immutable object should open in Label mode", panel.isLabelModeForTest())
            assertEquals("Label", panel.argumentModeComboSelectedForTest())
            assertEquals(DebugLabelMode.JAVA, panel.labelArgumentModeForTest(0))
            assertEquals(DebugLabelMode.SIMPLE, panel.labelArgumentModeForTest(1))
            assertEquals(JavaFileType.INSTANCE.name, panel.labelEditorFileTypeForTest(0))
            val source = panel.labelEditorTextForTest(0).orEmpty()
            assertTrue(source, source.contains("public Page create()"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test code parameter defaults to label mode with java editor`() {
        val panel = panel(
            requestParameter(),
            parameter("listener", "demo.EventListener", DebugParameterKind.CODE)
        )
        try {
            // 含 Java 代码参数时直接进 Label，避免用户先在 Form/Json 里碰壁
            assertTrue("code parameter should open in Label mode", panel.isLabelModeForTest())
            assertEquals("Label", panel.argumentModeComboSelectedForTest())
            assertEquals(JavaFileType.INSTANCE.name, panel.labelEditorFileTypeForTest(1))
            // 补全与错误波浪线由 daemon 提供；daemon 只分析物理 PSI，
            // eventSystemEnabled 的虚拟文件同样满足
            assertTrue(panel.labelEditorHasPsiFileForTest(1))
            assertTrue(panel.labelEditorPhysicalForTest(1))
            // 虚拟文件名必须与骨架的 public 类同名，否则会多出一条文件名告警
            assertEquals("LuckyDebugArg1.java", panel.labelEditorVirtualFileForTest(1)?.name)
            assertEquals(true, panel.labelEditorLineNumbersForTest(1))
            ApplicationManager.getApplication().runReadAction {
                val codePsi = panel.labelEditorPsiFileForTest(1)
                assertNotNull(codePsi)
                // daemon 只为物理 PSI 提供高亮，这是错误波浪线生效的前提
                assertTrue(DaemonCodeAnalyzer.getInstance(project).isHighlightingAvailable(codePsi!!))
                // 补全初始化会复制文件并断言副本带 original；
                // eventSystemEnabled 的文件 clone() 时自动带上
                val copy = codePsi.copy() as PsiFile
                assertSame(codePsi, copy.originalFile)
                // 参数文件不在模块内：resolve scope 扩展点必须返回项目全量 scope；
                // 默认的 fileScope 不搜索库，System 等 java.lang 类与项目类都无法解析
                val scope = ResolveScopeManager.getInstance(project).getResolveScope(codePsi)
                assertTrue(
                    "parameter file must use a project-wide resolve scope",
                    scope.isSearchInLibraries
                )
            }
            // JSON 参数仍使用 JSON 编辑器
            assertEquals(JsonFileType.INSTANCE.name, panel.labelEditorFileTypeForTest(0))

            val source = panel.labelEditorTextForTest(1).orEmpty()
            // 虚拟文件名与骨架类名一致，编辑器能按 Java 源码高亮
            assertTrue(source, source.contains("public class LuckyDebugArg1"))
            assertTrue(source, source.contains("public EventListener create()"))
            // 对象参数照旧从 JSON 模板继承字段
            val request = panel.labelEditorTextForTest(0).orEmpty()
            assertTrue(request, request.contains("\"city\""))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test script virtual file shares the project resolve scope`() {
        val codeFile = DebugCodeFile.create(
            project,
            DebugResultScript.CLASS_NAME + ".java",
            "import org.springframework.stereotype.Component;\n" +
                "@Component\n" +
                "public class ${DebugResultScript.CLASS_NAME} {\n" +
                "    public Object handle(String result) throws Throwable { return result; }\n" +
                "}"
        )
        assertNotNull("script source file should be created", codeFile)
        try {
            ApplicationManager.getApplication().runReadAction {
                // Script 文件与参数代码同走 DebugCodeFile，必须命中扩展点拿项目全量 scope，
                // 否则骨架里的 import（返回类型、ApplicationContext 等）无法解析
                val scope = ResolveScopeManager.getInstance(project)
                    .getResolveScope(codeFile!!.psiFile)
                assertTrue(
                    "script file must use a project-wide resolve scope",
                    scope.isSearchInLibraries
                )
            }
        } finally {
            codeFile?.release()
        }
    }

    fun `test script and label java sources are registered for breakpoint mapping`() {
        val panel = panel(
            parameter("listener", "demo.EventListener", DebugParameterKind.CODE),
            parameter("token", "java.lang.String", DebugParameterKind.STRING)
        )
        val registry = DebugCodeSourceRegistry.getInstance(project)
        val argClass = DebugCodeArguments.classNameOf(0)
        val argPsi = panel.labelEditorPsiFileForTest(0)
            ?: error("code argument should have a Java PSI file")
        val scriptPsi: PsiFile
        try {
            assertSame(argPsi, registry.findPsiFile(argClass))

            panel.openScriptTabForTest()
            scriptPsi = panel.scriptPsiFileForTest()
                ?: error("script editor should have a Java PSI file")
            assertSame(scriptPsi, registry.findPsiFile(DebugResultScript.CLASS_NAME))

            // 多面板存在同名骨架类时，执行前激活的面板优先映射到自己的虚拟源码
            val other = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
            try {
                other.openScriptTabForTest()
                other.activateDebugCodeSourcesForTest()
                assertSame(
                    other.scriptPsiFileForTest(),
                    registry.findPsiFile(DebugResultScript.CLASS_NAME)
                )
                assertSame(
                    other.labelEditorPsiFileForTest(0),
                    registry.findPsiFile(argClass)
                )
                panel.activateDebugCodeSourcesForTest()
                assertSame(scriptPsi, registry.findPsiFile(DebugResultScript.CLASS_NAME))
                assertSame(argPsi, registry.findPsiFile(argClass))
            } finally {
                Disposer.dispose(other)
            }

            // 编辑源码加入 package 后二进制类名同步更新
            val packaged = "package demo.script;\n" + DebugResultScript.skeleton(panel.target)
            panel.setScriptTextForTest(packaged)
            assertSame(scriptPsi, registry.findPsiFile("demo.script." + DebugResultScript.CLASS_NAME))
            assertNull(registry.findPsiFile(DebugResultScript.CLASS_NAME))
        } finally {
            Disposer.dispose(panel)
        }
        // 面板销毁后注销全部登记
        assertNull(registry.findPsiFile(DebugResultScript.CLASS_NAME))
        assertNull(registry.findPsiFile("demo.script." + DebugResultScript.CLASS_NAME))
        assertNull(registry.findPsiFile(argClass))
    }

    fun `test default script with breakpoint is compiled for debugging`() {
        val panel = panel(parameter("city", "java.lang.String", DebugParameterKind.STRING))
        var breakpoint: com.intellij.xdebugger.breakpoints.XLineBreakpoint<*>? = null
        try {
            panel.openScriptTabForTest()
            val skeleton = panel.scriptTextForTest()
            val file = panel.scriptVirtualFileForTest()
                ?: error("script editor should have a virtual file")
            // 默认骨架与模板一致：普通调用不发送脚本
            assertEquals("", panel.scriptSourceForExecuteForTest())

            val line = skeleton.lines().indexOfFirst { it.contains("return result;") }
            assertTrue("expected handle body line", line > 0)
            breakpoint = (XDebuggerUtil.getInstance() as com.intellij.xdebugger.impl.XDebuggerUtilImpl)
                .toggleAndReturnLineBreakpoint(project, file, line, false)
                .blockingGet(5000)
            assertNotNull("script breakpoint should be created", breakpoint)
            // 有断点时默认骨架也必须编译执行，断点才能命中
            assertEquals(skeleton, panel.scriptSourceForExecuteForTest())

            // 执行前激活把脚本类名登记为本次调用编译的类
            panel.activateDebugCodeSourcesForTest()
            assertSame(
                panel.scriptPsiFileForTest(),
                DebugCodeSourceRegistry.getInstance(project).findPsiFile(DebugResultScript.CLASS_NAME)
            )
        } finally {
            breakpoint?.let { XDebuggerManager.getInstance(project).breakpointManager.removeBreakpoint(it) }
            Disposer.dispose(panel)
        }
    }

    fun `test breakpoint focus jumps to script line and selects script tab`() {
        val panel = panel(parameter("city", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.openScriptTabForTest()
            val skeleton = panel.scriptTextForTest()
            val line = skeleton.lines().indexOfFirst { it.contains("return result;") }
            assertTrue("expected handle body line", line > 0)
            val scriptFile = panel.scriptVirtualFileForTest()
                ?: error("script editor should have a virtual file")
            val editor = panel.scriptEditorForTest()
                ?: error("script editor should expose a real editor")
            ApplicationManager.getApplication().invokeAndWait {
                // 用户停留在 Result 标签页时断点到达，应强制切回 Script 并定位到断点行
                panel.openResultTabForTest()
                editor.caretModel.moveToOffset(0)
                assertFalse(panel.scriptTabSelectedForTest())

                val position = XDebuggerUtil.getInstance().createPosition(scriptFile, line)
                assertTrue(
                    "breakpoint focus should reveal the debug code source",
                    DebugCodeBreakpointFocus.focus(project, position)
                )
                assertTrue("breakpoint focus must select the Script tab", panel.scriptTabSelectedForTest())
                assertEquals(
                    "caret should move to the breakpoint line",
                    line,
                    editor.caretModel.logicalPosition.line
                )
                // 非调试源码位置不接管焦点
                assertFalse(DebugCodeBreakpointFocus.focus(project, null))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /**
     * Show Execution Point（Alt+F10）等平台执行点导航最终走
     * `XDebuggerUtil.openTextEditor`：调试源码不能在主编辑区打开，但必须
     * 落到面板内嵌编辑器并定位到执行行，否则该动作静默无响应。
     */
    fun `test execution point navigation reveals embedded script editor`() {
        val panel = panel(parameter("city", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.openScriptTabForTest()
            val skeleton = panel.scriptTextForTest()
            val line = skeleton.lines().indexOfFirst { it.contains("return result;") }
            assertTrue("expected handle body line", line > 0)
            val scriptFile = panel.scriptVirtualFileForTest()
                ?: error("script editor should have a virtual file")
            val editor = panel.scriptEditorForTest()
                ?: error("script editor should expose a real editor")
            ApplicationManager.getApplication().invokeAndWait {
                val debuggerUtil = XDebuggerUtil.getInstance()
                assertTrue(
                    "platform XDebuggerUtil service must be overridden",
                    debuggerUtil is LuckyDebuggerUtil
                )
                panel.openResultTabForTest()
                editor.caretModel.moveToOffset(0)
                assertFalse(panel.scriptTabSelectedForTest())
                // 主编辑区不创建标签（返回 null），但面板已切到 Script 并定位到行
                assertNull(
                    "debug code source must not be opened through XDebuggerUtil",
                    debuggerUtil.openTextEditor(OpenFileDescriptor(project, scriptFile, line, 0))
                )
                assertTrue(
                    "execution point navigation should select the Script tab",
                    panel.scriptTabSelectedForTest()
                )
                assertEquals(
                    "caret should move to the execution point line",
                    line,
                    editor.caretModel.logicalPosition.line
                )

                // 只带 offset 的描述符（line 为 -1）同样要能换算到执行行
                panel.openResultTabForTest()
                editor.caretModel.moveToOffset(0)
                val offset = editor.document.getLineStartOffset(line)
                debuggerUtil.openTextEditor(OpenFileDescriptor(project, scriptFile, offset))
                assertEquals(
                    "offset-only descriptor should be resolved to its line",
                    line,
                    editor.caretModel.logicalPosition.line
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test breakpoint focus jumps to args java line`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            val argFile = panel.labelEditorVirtualFileForTest(0)
                ?: error("code argument should have a virtual file")
            val argText = panel.labelEditorTextForTest(0).orEmpty()
            val line = argText.lines().indexOfFirst { it.contains("return null;") }
            assertTrue("expected create body line", line > 0)
            val editor = panel.labelEditorForTest(0)
                ?: error("args java editor should exist")
            ApplicationManager.getApplication().invokeAndWait {
                panel.selectArgumentModeForTest(0)
                assertFalse(panel.isLabelModeForTest())
                editor.caretModel.moveToOffset(0)

                val position = XDebuggerUtil.getInstance().createPosition(argFile, line)
                assertTrue(
                    "breakpoint focus should reveal the args Java source",
                    DebugCodeBreakpointFocus.focus(project, position)
                )
                assertTrue("args breakpoint focus must switch back to Label mode", panel.isLabelModeForTest())
                assertEquals(0, panel.selectedLabelIndexForTest())
                assertEquals(DebugLabelMode.JAVA, panel.labelArgumentModeForTest(0))
                assertEquals(
                    "args editor caret should move to the breakpoint line",
                    line,
                    editor.caretModel.logicalPosition.line
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test debug code navigation reveals embedded script and args editors`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            val target = SelectInManager.getInstance(project).targetList
                .filterIsInstance<DebugCodeSelectInTarget>()
                .firstOrNull()
                ?: error("debug code select-in target must be registered in plugin.xml")
            val argFile = panel.labelEditorVirtualFileForTest(0)
                ?: error("code argument should have a virtual file")
            panel.openScriptTabForTest()
            val scriptFile = panel.scriptVirtualFileForTest()
                ?: error("script editor should have a virtual file")

            ApplicationManager.getApplication().invokeAndWait {
                val argContext = FileSelectInContext(project, argFile)
                val scriptContext = FileSelectInContext(project, scriptFile)
                assertTrue("args Java file should route to the debug panel", target.canSelect(argContext))
                assertTrue("script file should route to the debug panel", target.canSelect(scriptContext))
                // FileNavigator 回退项目视图时按目标顺序取第一个接受文件的 SelectInTarget；
                // 必须由调试面板目标接管，否则会落到其它目标或弹出无法打开文件错误
                val targets = SelectInManager.getInstance(project).targetList
                assertSame(
                    target,
                    targets.firstOrNull { it.canSelect(scriptContext) }
                )
                assertSame(
                    target,
                    targets.firstOrNull { it.canSelect(argContext) }
                )

                // Script：从 Result 标签导航回 Script 标签，不打开主编辑区文件
                panel.openResultTabForTest()
                assertFalse(panel.scriptTabSelectedForTest())
                target.selectIn(scriptContext, false)
                assertTrue("script navigation should select the Script tab", panel.scriptTabSelectedForTest())

                // Args Java：从 Form 模式导航回对应参数的 Label/Java 编辑器
                panel.selectArgumentModeForTest(0)
                assertFalse(panel.isLabelModeForTest())
                assertTrue(panel.labelEditorVirtualFileForTest(0) === argFile)
                target.selectIn(argContext, false)
                assertTrue("args navigation should switch back to Label mode", panel.isLabelModeForTest())
                assertEquals(0, panel.selectedLabelIndexForTest())
                assertEquals(DebugLabelMode.JAVA, panel.labelArgumentModeForTest(0))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test code label editor survives mode switches`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            val source = "public class LuckyDebugArg0 {\n" +
                "    public demo.EventListener create() { return null; }\n" +
                "}"
            panel.setLabelEditorTextForTest(0, source)

            // Form 里代码参数只有禁用提示；切回 Label 时不能丢代码
            panel.selectArgumentModeForTest(0)
            panel.selectArgumentModeForTest(2)
            assertEquals(source, panel.labelEditorTextForTest(0))
            // 提交给编码器时原样返回，交给 launcher 编译
            assertEquals(source, panel.labelValuesForTest()["listener"])
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test code label editor runs the java daemon channel`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            var javaTokens = 0
            var daemonEditor: TextEditor? = null
            ApplicationManager.getApplication().invokeAndWait {
                val editor = panel.labelEditorForTest(0)
                assertNotNull("code editor should be created", editor)
                // 编辑器是平台真实文件编辑器：自带 Java lexer 高亮器（关键字着色）
                val ex = editor as EditorEx
                assertTrue(
                    "expected a lexer highlighter: ${ex.highlighter.javaClass.name}",
                    ex.highlighter is LexerEditorHighlighter
                )
                // 关键：编辑器必须绑定物理参数文件。263 的语言上下文、补全数据与
                // inspection 都按“编辑器 → 文件 → PSI”取，没有文件绑定就会静默失效
                assertEquals("LuckyDebugArg0.java", ex.virtualFile?.name)
                val iterator = ex.highlighter.createIterator(0)
                while (!iterator.atEnd()) {
                    javaTokens++
                    iterator.advance()
                }
                // daemon 只处理带 background highlighter 的 TextEditor：
                // 安装后必须拿到 DaemonBackedTextEditor，而不是默认包装
                daemonEditor = TextEditorProvider.getInstance().getTextEditor(editor)
                assertNotNull(
                    "daemon background highlighter is required for error waves",
                    daemonEditor!!.getBackgroundHighlighter()
                )
            }
            assertTrue("expected java lexer tokens, got $javaTokens", javaTokens > 10)
            assertTrue(
                "code editor must be registered on the daemon channel: ${daemonEditor!!.javaClass.name}",
                daemonEditor is DaemonBackedTextEditor
            )
            // daemon 分析的目标是物理参数文件
            assertEquals("LuckyDebugArg0.java", daemonEditor!!.file?.name)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json label editor keeps the default text editor wrapper`() {
        val panel = panel(requestParameter())
        try {
            // 对象参数默认 JSON 模式；切到 Label 才会创建内嵌编辑器
            panel.selectArgumentModeForTest(2)
            var daemonEditor: TextEditor? = null
            ApplicationManager.getApplication().invokeAndWait {
                val editor = panel.labelEditorForTest(0)
                assertNotNull("json editor should be created", editor)
                daemonEditor = TextEditorProvider.getInstance().getTextEditor(editor!!)
            }
            // 虚拟 JSON 文件不装 daemon 包装：保持平台默认包装（PsiAwareEditorWrapper，
            // 其 highlighter 指向虚拟文件，daemon 的 isHighlightingAvailable 会返回 false，
            // 不会产生分析结果），文件仍是虚拟 JSON 而非临时物理文件
            assertFalse(
                "json editor must keep the default wrapper: ${daemonEditor!!.javaClass.name}",
                daemonEditor is DaemonBackedTextEditor
            )
            assertEquals("lucky-argument-0.json", daemonEditor!!.file?.name)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test code argument virtual file is invalidated with the panel`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        val codeFile = panel.labelEditorVirtualFileForTest(0)
        assertNotNull("code parameter should have a virtual file", codeFile)
        assertTrue(codeFile!!.isValid)
        Disposer.dispose(panel)
        // 虚拟文件随面板销毁置为失效，不会在磁盘上留下临时文件
        assertFalse("the virtual file must be invalidated with the panel", codeFile.isValid)
    }

    fun `test code label editor psi copy keeps original without self reference`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            ApplicationManager.getApplication().runReadAction {
                val codePsi = panel.labelEditorPsiFileForTest(0) as? PsiJavaFile
                assertNotNull(codePsi)
                // daemon 只分析物理 PSI；eventSystemEnabled 的虚拟文件满足该条件
                assertTrue(codePsi!!.isPhysical)
                // original 没有被手工绑定成自身，语言级别可正常解析；
                // 自指 original 会让 2026.3 的 getLanguageLevelInner 无限递归
                assertSame(codePsi, codePsi.originalFile)
                assertNotNull(codePsi.languageLevel)
                // 补全初始化复制文件时要求副本的 original 指回原文件，
                // 平台 clone() 会为事件系统开启的文件自动建立该引用
                val copy = codePsi.copy() as PsiFile
                assertSame(codePsi, copy.originalFile)
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test label page seeds object parameter from the json template`() {
        val panel = panel(
            requestParameter(),
            parameter("token", "java.lang.String", DebugParameterKind.STRING)
        )
        try {
            // 对象参数默认 JSON，切到 Label 后每个参数页继承同名 JSON 值
            panel.switchJsonModeForTest(true)
            panel.selectArgumentModeForTest(2)
            assertTrue(panel.isLabelModeForTest())
            assertEquals(0, panel.selectedLabelIndexForTest())

            val requestText = panel.labelEditorTextForTest(0).orEmpty()
            assertTrue("object page should keep its fields: $requestText", requestText.contains("\"city\""))
            assertTrue("object page should keep nested fields: $requestText", requestText.contains("\"lat\""))

            // 页面内容转回表单值后仍是合法 JSON 对象，与 Form 共用同一套编码
            val values = panel.labelValuesForTest()
            val request = JsonParser.parseString(values.getValue("request")).asJsonObject
            assertTrue(request.has("city"))
            assertTrue(request.getAsJsonObject("location").has("lat"))
            assertEquals("", values["token"])
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test switching modes keeps typed form values`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT)
        )
        try {
            panel.setInputValueForTest("token", "lucky")
            panel.setInputValueForTest("count", "42")

            // Form → Json：整段 JSON 带上已输入的参数值
            panel.selectArgumentModeForTest(1)
            val json = JsonParser.parseString(panel.jsonTemplateForTest()).asJsonObject
            assertEquals("lucky", json["token"].asString)
            assertEquals(42, json["count"].asInt)

            // Json → Form：值回到表单输入框
            panel.selectArgumentModeForTest(0)
            assertEquals("lucky", panel.formValuesForTest()["token"])
            assertEquals("42", panel.formValuesForTest()["count"])
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test switching to label keeps typed values and back`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "int", DebugParameterKind.INT)
        )
        try {
            panel.setInputValueForTest("token", "中文参数")
            panel.setInputValueForTest("count", "7")

            // Form → Label：每个参数页拿到该参数已输入的值
            panel.selectArgumentModeForTest(2)
            // token 是 String，默认 Simple：直接拿到字面量，不补 JSON 引号
            assertEquals("中文参数", panel.labelEditorTextForTest(0))
            assertEquals("7", panel.labelEditorTextForTest(1)?.trim())

            // Label → Form：编辑器里改过的值带回来
            panel.setLabelEditorTextForTest(1, "8")
            panel.selectArgumentModeForTest(0)
            assertEquals("中文参数", panel.formValuesForTest()["token"])
            assertEquals("8", panel.formValuesForTest()["count"])
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test form input shows type and constraint errors`() {
        val panel = panel(
            parameter("count", "int", DebugParameterKind.INT),
            parameter(
                "name",
                "java.lang.String",
                DebugParameterKind.STRING,
                validationRules = listOf(
                    DebugValidationRule(DebugValidationKind.NOT_BLANK),
                    DebugValidationRule(
                        DebugValidationKind.SIZE,
                        mapOf("min" to "2", "max" to "4")
                    )
                )
            ),
            parameter(
                "type",
                "java.lang.String",
                DebugParameterKind.STRING,
                validationRules = listOf(
                    DebugValidationRule(
                        DebugValidationKind.PATTERN,
                        mapOf("regexp" to "^(A|B|C)?${'$'}")
                    )
                )
            ),
            parameter(
                "email",
                "java.lang.String",
                DebugParameterKind.STRING,
                validationRules = listOf(DebugValidationRule(DebugValidationKind.EMAIL))
            )
        )
        try {
            // 类型错误：Integer 输入 asc；提示回显输入且不带图标
            panel.setInputValueForTest("count", "asc")
            assertTrue("非法整数应显示红框", panel.formErrorBorderShownForTest("count"))
            assertEquals("asc不是合法整数", panel.formErrorForTest("count"))
            panel.setInputValueForTest("count", "12")
            assertFalse("修复后应恢复边框", panel.formErrorBorderShownForTest("count"))
            assertNull(panel.formErrorForTest("count"))

            // JSR-380：@NotBlank 与 @Size
            panel.setInputValueForTest("name", "  ")
            assertTrue(
                "空白应触发 @NotBlank",
                panel.formErrorForTest("name").orEmpty().contains("不能为空白")
            )
            panel.setInputValueForTest("name", "a")
            assertTrue(
                "长度不足应触发 @Size",
                panel.formErrorForTest("name").orEmpty().contains("长度")
            )
            panel.setInputValueForTest("name", "ab")
            assertNull(panel.formErrorForTest("name"))

            // 空串同样触发格式/邮箱约束，且提示不重复回显空值
            panel.setInputValueForTest("type", "D")
            assertEquals(
                "D格式不匹配：^(A|B|C)?${'$'}",
                panel.formErrorForTest("type")
            )
            panel.setInputValueForTest("type", "")
            assertEquals("格式不匹配：^(A|B|C)?${'$'}", panel.formErrorForTest("type"))
            panel.setInputValueForTest("type", "A")
            assertNull(panel.formErrorForTest("type"))

            panel.setInputValueForTest("email", "not-an-email")
            assertEquals("not-an-email不是合法的邮箱地址", panel.formErrorForTest("email"))
            panel.setInputValueForTest("email", "")
            assertEquals("不是合法的邮箱地址", panel.formErrorForTest("email"))
            panel.setInputValueForTest("email", "a@b.com")
            assertNull(panel.formErrorForTest("email"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json mode shows inline validation hints`() {
        val panel = panel(
            parameter("count", "int", DebugParameterKind.INT),
            parameter(
                "name",
                "java.lang.String",
                DebugParameterKind.STRING,
                validationRules = listOf(DebugValidationRule(DebugValidationKind.NOT_BLANK))
            )
        )
        try {
            panel.jsonEditorForTest().setDisposedWith(panel)
            ApplicationManager.getApplication().invokeAndWait {
                panel.jsonEditorForTest().getEditor(true)
            }
            panel.selectArgumentModeForTest(1)
            panel.setJsonTextForTest("""{"count":"asc","name":"  "}""")
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val messages = panel.jsonValidationMessagesForTest()
            assertEquals(2, messages.size)
            assertTrue("提示应回显非法输入", messages.any { it == "asc不是合法整数" })
            assertTrue(messages.any { it == "不能为空白" })
            assertFalse(
                "JSON 行尾提示不应带括号或图标",
                messages.any { it.contains("【") || it.contains("❌") }
            )

            panel.setJsonTextForTest("""{"count":42,"name":"lucky"}""")
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue("修复后应清空行尾提示", panel.jsonValidationMessagesForTest().isEmpty())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json key colors apply when editors are created`() {
        val entity = parameter(
            "entity",
            "demo.Entity",
            DebugParameterKind.OBJECT,
            fields = listOf(
                parameter("id", "java.lang.Integer", DebugParameterKind.INT),
                parameter("name", "java.lang.String", DebugParameterKind.STRING)
            )
        )
        val panel = panel(entity)
        try {
            // 对象参数默认进入 JSON 模式；编辑器创建时应立即给两个 key 上色
            panel.jsonEditorForTest().setDisposedWith(panel)
            var argsKeyCount = 0
            ApplicationManager.getApplication().invokeAndWait {
                val editor = panel.jsonEditorForTest().getEditor(true)!!
                argsKeyCount = JsonPropertyKeyHighlighter.count(editor)
            }
            // 整段 JSON 有外层 entity 与 id/name 三个属性名
            assertEquals("Args JSON 的属性名应立即着色", 3, argsKeyCount)

            // Label 页的 JSON 子模式同样在编辑器创建时上色
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val labelEditor = panel.labelEditorForTest(0)!!
            assertEquals(
                "Label JSON 的两个属性名应立即着色",
                2,
                JsonPropertyKeyHighlighter.count(labelEditor)
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test collected field constraints validate json template defaults`() {
        myFixture.addFileToProject("java/lang/String.java", "package java.lang; public class String {}")
        myFixture.addFileToProject("java/lang/Integer.java", "package java.lang; public class Integer {}")
        myFixture.addFileToProject(
            "jakarta/validation/constraints/NotBlank.java",
            "package jakarta.validation.constraints; public @interface NotBlank {}"
        )
        myFixture.addFileToProject(
            "jakarta/validation/constraints/NotNull.java",
            "package jakarta.validation.constraints; public @interface NotNull {}"
        )
        myFixture.addFileToProject(
            "jakarta/validation/constraints/Pattern.java",
            "package jakarta.validation.constraints; public @interface Pattern { String regexp(); }"
        )
        myFixture.addFileToProject(
            "jakarta/validation/constraints/Email.java",
            "package jakarta.validation.constraints; public @interface Email {}"
        )
        myFixture.configureByText(
            "Api.java",
            """
            package p;

            import jakarta.validation.constraints.*;

            class Api {
                static class Entity {
                    @NotNull
                    Integer id;

                    @Pattern(regexp = "^([A|B|C])?${'$'}")
                    String type;

                    @NotBlank
                    String name;

                    @Email
                    String email;
                }

                void save(Entity entity) {
                }
            }
            """
        )
        val method = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiMethod::class.java)
            .first { it.name == "save" }
        val parameters = DebugParameterCollector().collect(method)
        val entity = parameters.single()
        assertTrue(
            "字段注解应被收集到参数模型",
            entity.fields.first { it.name == "name" }.validationRules.isNotEmpty()
        )

        val panel = panel(entity)
        try {
            panel.jsonEditorForTest().setDisposedWith(panel)
            ApplicationManager.getApplication().invokeAndWait {
                panel.jsonEditorForTest().getEditor(true)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val messages = panel.jsonValidationMessagesForTest()
            assertTrue(
                "空 type 应提示格式不匹配，实际提示：$messages",
                messages.any { it == "格式不匹配：^([A|B|C])?${'$'}" }
            )
            assertTrue(
                "空 name 应触发 @NotBlank，实际提示：$messages",
                messages.any { it == "不能为空白" }
            )
            assertTrue(
                "空 email 应提示非法邮箱，实际提示：$messages",
                messages.any { it == "不是合法的邮箱地址" }
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test json template defaults are validated`() {
        val entity = parameter(
            "entity",
            "demo.Entity",
            DebugParameterKind.OBJECT,
            fields = listOf(
                parameter(
                    "id",
                    "java.lang.Integer",
                    DebugParameterKind.INT,
                    validationRules = listOf(DebugValidationRule(DebugValidationKind.NOT_NULL))
                ),
                parameter(
                    "type",
                    "java.lang.String",
                    DebugParameterKind.STRING,
                    validationRules = listOf(
                        DebugValidationRule(
                            DebugValidationKind.PATTERN,
                            mapOf("regexp" to "^([A|B|C])?$")
                        )
                    )
                ),
                parameter(
                    "name",
                    "java.lang.String",
                    DebugParameterKind.STRING,
                    validationRules = listOf(DebugValidationRule(DebugValidationKind.NOT_BLANK))
                ),
                parameter(
                    "email",
                    "java.lang.String",
                    DebugParameterKind.STRING,
                    validationRules = listOf(DebugValidationRule(DebugValidationKind.EMAIL))
                )
            )
        )
        val panel = panel(entity)
        try {
            panel.jsonEditorForTest().setDisposedWith(panel)
            ApplicationManager.getApplication().invokeAndWait {
                panel.jsonEditorForTest().getEditor(true)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val messages = panel.jsonValidationMessagesForTest()
            assertTrue(
                "模板里的空 name 也应触发 @NotBlank，实际提示：$messages",
                messages.any { it.contains("不能为空白") }
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test label modes show validation errors`() {
        val panel = panel(
            parameter(
                "name",
                "java.lang.String",
                DebugParameterKind.STRING,
                validationRules = listOf(DebugValidationRule(DebugValidationKind.NOT_BLANK))
            ),
            parameter("count", "java.lang.Integer", DebugParameterKind.INT)
        )
        try {
            panel.selectArgumentModeForTest(2)
            // name 默认 Simple：空白触发 @NotBlank，红字显示在页底
            panel.selectLabelTabForTest(0)
            panel.setLabelEditorTextForTest(0, "  ")
            assertEquals("不能为空白", panel.labelErrorForTest(0))
            panel.setLabelEditorTextForTest(0, "lucky")
            assertNull(panel.labelErrorForTest(0))

            // count 默认 Json：字符串 asc 不是合法整数，行尾红色提示
            panel.selectLabelTabForTest(1)
            panel.labelEditorForTest(1)
            panel.setLabelEditorTextForTest(1, "\"asc\"")
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(
                "Json 模式应显示带输入值的整数类型错误",
                panel.labelJsonValidationMessagesForTest(1).any { it == "asc不是合法整数" }
            )
            panel.setLabelEditorTextForTest(1, "42")
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(
                "修复后应清空行尾提示",
                panel.labelJsonValidationMessagesForTest(1).isEmpty()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test label page modes default by type and can be switched`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            parameter("count", "java.lang.Integer", DebugParameterKind.INT),
            parameter("listener", "demo.EventListener", DebugParameterKind.CODE)
        )
        try {
            panel.selectArgumentModeForTest(2)
            // String 默认 Simple；包装类 Integer 默认 Json；接口/抽象类默认 Java
            assertEquals(DebugLabelMode.SIMPLE, panel.labelArgumentModeForTest(0))
            assertEquals(DebugLabelMode.JSON, panel.labelArgumentModeForTest(1))
            assertEquals(DebugLabelMode.JAVA, panel.labelArgumentModeForTest(2))
            assertEquals(PlainTextFileType.INSTANCE.name, panel.labelEditorFileTypeForTest(0))
            assertEquals(JsonFileType.INSTANCE.name, panel.labelEditorFileTypeForTest(1))
            assertEquals(JavaFileType.INSTANCE.name, panel.labelEditorFileTypeForTest(2))
            // 页头（类型 + 模式下拉）已移除，模式入口改到参数标签上的图标
            assertFalse(panel.labelPageHasModeHeaderForTest(0))
            val simpleIcon = panel.labelTabModeIconForTest(0)
            assertNotNull("Simple tab should carry the mode icon", simpleIcon)
            assertNotNull("Json tab should carry the mode icon", panel.labelTabModeIconForTest(1))
            assertNotNull("Java tab should carry the mode icon", panel.labelTabModeIconForTest(2))
            // Json 模式自带右侧工具栏；Simple 模式隐藏
            assertFalse(panel.labelJsonToolbarVisibleForTest(0))
            assertTrue(panel.labelJsonToolbarVisibleForTest(1))
            assertTrue(panel.labelJsonToolbarOnRightForTest(1))

            // Simple → Json：字面量自动补引号，工具栏出现
            panel.setLabelEditorTextForTest(0, "lucky")
            panel.selectLabelArgumentModeForTest(0, DebugLabelMode.JSON)
            assertEquals("\"lucky\"", panel.labelEditorTextForTest(0))
            // 标签图标跟随模式切换
            assertNotSame(simpleIcon, panel.labelTabModeIconForTest(0))
            assertTrue(panel.labelJsonToolbarVisibleForTest(0))
            assertTrue(panel.labelJsonToolbarOnRightForTest(0))

            // Json → Simple：去引号回到字面量，工具栏隐藏
            panel.selectLabelArgumentModeForTest(0, DebugLabelMode.SIMPLE)
            assertEquals("lucky", panel.labelEditorTextForTest(0))
            assertFalse(panel.labelJsonToolbarVisibleForTest(0))

            // Java 与值模式之间切换不丢已写代码
            val skeleton = panel.labelEditorTextForTest(2).orEmpty()
            assertTrue(skeleton, skeleton.contains("public EventListener create()"))
            panel.selectLabelArgumentModeForTest(2, DebugLabelMode.SIMPLE)
            panel.selectLabelArgumentModeForTest(2, DebugLabelMode.JAVA)
            assertEquals(skeleton, panel.labelEditorTextForTest(2))
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Java 与 Script 工具栏都提供帮助按钮，图标与文案一致。 */
    fun `test java and script toolbars offer a code help action`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)

            // Java 工具栏：重置、历史之后是帮助
            val javaHelp = panel.labelJavaHelpActionForTest(0)
            assertNotNull("Java toolbar should offer code help", javaHelp)
            assertEquals("Code Help", javaHelp?.templatePresentation?.text)
            assertNotNull("Java help should render as an icon", javaHelp?.templatePresentation?.icon)

            // Script 工具栏同样带帮助按钮
            val scriptHelp = panel.scriptHelpActionForTest()
            assertEquals("Code Help", scriptHelp.templatePresentation.text)
            assertNotNull("Script help should render as an icon", scriptHelp.templatePresentation.icon)
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 骨架被改坏时错误直接标在代码区域，右侧重置按钮强制恢复原始模板。 */
    fun `test label java skeleton is protected and can be reset`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val skeleton = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()
            assertTrue(skeleton, skeleton.contains("@Component"))
            assertTrue("Java reset should sit right of the editor", panel.labelJavaToolbarOnRightForTest(0))
            assertNull(panel.labelErrorForTest(0))
            assertTrue(panel.labelJavaSkeletonMessagesForTest(0).isEmpty())

            // 改坏类名，同时改方法体、import 并加辅助方法
            val broken = skeleton
                .replace("public class LuckyDebugArg0", "public class Renamed")
                .replace("import demo.EventListener;\n", "")
                .replaceFirst("import ", "import java.util.List;\nimport ")
                .replace(
                    "        // TODO: return a EventListener instance\n        return null;",
                    "        System.out.println(\"kept\");\n        return null;"
                )
                .replace(
                    "    }\n}",
                    "    }\n\n    private EventListener helper() {\n        return null;\n    }\n}"
                )
            panel.setLabelEditorTextForTest(0, broken)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals(
                "Keep the class declaration: public class LuckyDebugArg0",
                panel.labelJavaSkeletonMessagesForTest(0).firstOrNull()
            )
            // 错误范围落在类声明上，编辑器里有实际波浪线
            assertTrue(panel.labelJavaSkeletonHighlightCountForTest(0) > 0)
            // 错误不再落到页底红字
            assertNull(panel.labelErrorForTest(0))

            // 右侧重置按钮：丢弃全部修改，强制恢复原始模板
            panel.resetLabelJavaCodeForTest(0)
            assertEquals(skeleton, panel.labelEditorTextForTest(0, DebugLabelMode.JAVA))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(panel.labelJavaSkeletonMessagesForTest(0).isEmpty())
            assertEquals(0, panel.labelJavaSkeletonHighlightCountForTest(0))
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Script 页骨架实时校验与重置；与模板一致时视为没有脚本。 */
    fun `test script skeleton is protected and can be reset`() {
        val panel = panel(parameter("city", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.openScriptTabForTest()
            val skeleton = panel.scriptTextForTest()
            assertTrue(skeleton, skeleton.contains("@Component"))
            assertTrue("Script reset should sit right of the editor", panel.scriptToolbarOnRightForTest())
            assertNull(panel.scriptErrorForTest())

            // 删掉 @Component 并改方法体、加辅助方法：右侧重置按钮应丢弃全部修改
            val broken = skeleton
                .replace("@Component\n", "")
                .replace(
                    "        return result;",
                    "        System.out.println(\"kept\");\n        return result;"
                )
                .replace(
                    "    }\n}",
                    "    }\n\n    private Object helper(Object value) {\n        return value;\n    }\n}"
                )
            panel.setScriptTextForTest(broken)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals(
                "Missing @Component on class LuckyDebugResultScript — the launcher creates the instance through Spring",
                panel.scriptErrorForTest()
            )
            // 错误提示直接画在 Script 代码区
            assertTrue(panel.scriptSkeletonHighlightCountForTest() > 0)

            // 重置：强制恢复骨架并清掉提示
            panel.resetScriptForTest()
            assertEquals(skeleton, panel.scriptTextForTest())
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertNull(panel.scriptErrorForTest())
            assertEquals(0, panel.scriptSkeletonHighlightCountForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 行尾提示里的 Restore 链接直接恢复被改坏的骨架。 */
    fun `test label java skeleton hint offers a restore link`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val skeleton = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()

            // 改坏类名：行尾提示同时给出可点击的 Restore 链接
            panel.setLabelEditorTextForTest(
                0,
                skeleton.replace("public class LuckyDebugArg0", "public class Renamed")
            )
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(panel.labelJavaSkeletonHighlightCountForTest(0) > 0)

            assertTrue("hint should expose a restore link", panel.clickLabelJavaRestoreForTest(0))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals(skeleton, panel.labelEditorTextForTest(0, DebugLabelMode.JAVA))
            assertTrue(panel.labelJavaSkeletonMessagesForTest(0).isEmpty())
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Script 行尾提示里的 Restore 链接恢复初始骨架。 */
    fun `test script skeleton hint offers a restore link`() {
        val panel = panel(parameter("city", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.openScriptTabForTest()
            val skeleton = panel.scriptTextForTest()
            panel.setScriptTextForTest(skeleton.replace("@Component\n", ""))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(panel.scriptSkeletonHighlightCountForTest() > 0)

            assertTrue(panel.clickScriptRestoreForTest())
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals(skeleton, panel.scriptTextForTest())
            assertNull(panel.scriptErrorForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 历史对比右侧直接包装当前编辑器文档，Diff 里的编辑即写回。 */
    fun `test history diff current side shares the editor document`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val document = panel.labelJavaDocumentForTest(0)
                ?: error("Java editor should have a document")
            val content = DiffContentFactory.getInstance().create(project, document)
            assertSame(document, content.document)
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 行尾 Restore 链接只修骨架结构：类声明恢复，方法体保留。 */
    fun `test label java restore link keeps the method body`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val skeleton = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()
            val broken = skeleton
                .replace("public class LuckyDebugArg0", "public class Renamed")
                // 用户自行增删 import：重置时 import 区原样保留
                .replace("import demo.EventListener;\n", "")
                .replaceFirst("import ", "import java.util.List;\nimport ")
                .replace(
                    "        // TODO: return a EventListener instance\n        return null;",
                    "        System.out.println(\"kept\");\n        return null;"
                )
                // 用户在骨架类里自己加的辅助方法：重置时不能删
                .replace(
                    "    }\n}",
                    "    }\n\n    private EventListener helper() {\n        return null;\n    }\n}"
                )
            panel.setLabelEditorTextForTest(0, broken)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(panel.labelJavaSkeletonHighlightCountForTest(0) > 0)

            assertTrue("restore link should be clickable", panel.clickLabelJavaRestoreForTest(0))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val restored = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()
            // 类声明与方法签名恢复，用户写的方法体不变
            assertTrue(restored, restored.contains("public class LuckyDebugArg0"))
            assertTrue(restored, restored.contains("System.out.println(\"kept\");"))
            assertFalse(restored, restored.contains("Renamed"))
            // import 区也不能动：新增的保留、删除的不回填
            assertTrue(restored, restored.contains("import java.util.List;"))
            assertFalse(restored, restored.contains("import demo.EventListener;"))
            // 用户添加的辅助方法也要保留
            assertTrue(restored, restored.contains("private EventListener helper()"))
            assertTrue(panel.labelJavaSkeletonMessagesForTest(0).isEmpty())
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 入口方法名被改后点击行尾 Restore：恢复 create，类体里其它方法不能丢。 */
    fun `test label java restore link keeps members when the entry is renamed`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val skeleton = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()
            val broken = skeleton
                .replace("public EventListener create()", "public EventListener build()")
                // 用户在骨架类里自己加的辅助方法：重置时不能删
                .replace(
                    "    }\n}",
                    "    }\n\n    private EventListener helper() {\n        return null;\n    }\n}"
                )
            panel.setLabelEditorTextForTest(0, broken)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(panel.labelJavaSkeletonHighlightCountForTest(0) > 0)

            assertTrue("restore link should be clickable", panel.clickLabelJavaRestoreForTest(0))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val restored = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()
            assertTrue(restored, restored.contains("public EventListener create()"))
            // 改名的旧方法与辅助方法都保留
            assertTrue(restored, restored.contains("public EventListener build()"))
            assertTrue(restored, restored.contains("private EventListener helper()"))
            assertTrue(panel.labelJavaSkeletonMessagesForTest(0).isEmpty())
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Script 行尾 Restore 只修结构：handle 签名恢复，方法体与 import 区保留。 */
    fun `test script restore link keeps the handle body`() {
        val panel = panel(parameter("city", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.openScriptTabForTest()
            // 存储可能带着上一个用例的脚本：先回到当前方法的默认骨架
            panel.setScriptTextForTest(DebugResultScript.skeleton(panel.target))
            val skeleton = panel.scriptTextForTest()
            val broken = skeleton
                .replace("public class LuckyDebugResultScript", "public class Renamed")
                // 用户自行新增的 import：重置时原样保留
                .replaceFirst("import ", "import java.util.List;\nimport ")
                .replace(
                    "        return result;",
                    "        System.out.println(\"kept\");\n        return result;"
                )
                // 用户添加的辅助方法同样保留
                .replace(
                    "    }\n}",
                    "    }\n\n    private Object helper(Object value) {\n        return value;\n    }\n}"
                )
            panel.setScriptTextForTest(broken)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(panel.scriptSkeletonHighlightCountForTest() > 0)

            assertTrue(panel.clickScriptRestoreForTest())
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            val restored = panel.scriptTextForTest()
            assertTrue(restored, restored.contains("public class LuckyDebugResultScript"))
            assertTrue(restored, restored.contains("public Object handle("))
            assertTrue(restored, restored.contains("System.out.println(\"kept\");"))
            assertFalse(restored, restored.contains("Renamed"))
            assertTrue(restored, restored.contains("import java.util.List;"))
            assertTrue(restored, restored.contains("private Object helper(Object value)"))
            assertNull(panel.scriptErrorForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 调试代码编辑器在项目里登记了右键 Local History 的绑定。 */
    fun `test debug code editors expose local history links`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val links = DebugCodeHistoryLinks.getInstance(project)
            val javaDocument = panel.labelJavaDocumentForTest(0)
                ?: error("Java editor should have a document")
            val javaLink = links.linkOf(javaDocument)
                ?: error("Java editor should be linked to code history")
            assertEquals(panel.javaHistoryKeyForTest(0), javaLink.key)
            assertEquals("Java Code History — listener", javaLink.title)

            panel.openScriptTabForTest()
            val scriptDocument = panel.scriptDocumentForTest()
                ?: error("Script editor should have a document")
            val scriptLink = links.linkOf(scriptDocument)
                ?: error("Script editor should be linked to code history")
            assertEquals(panel.scriptHistoryKeyForTest(), scriptLink.key)
            assertTrue(scriptLink.title, scriptLink.title.startsWith("Script History — "))
            // 右键菜单组与两个动作已由 plugin.xml 注册
            val actionManager = ActionManager.getInstance()
            assertNotNull(actionManager.getAction("LuckyDebug.LocalHistory"))
            assertNotNull(actionManager.getAction("LuckyDebug.LocalHistory.Show"))
            assertNotNull(actionManager.getAction("LuckyDebug.LocalHistory.Recent"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 连续编辑合并进同一个版本：五分钟窗口内只保留最终文本。 */
    fun `test code history merges rapid edits into one version`() {
        val panel = panel(parameter("listener", "demo.EventListener", DebugParameterKind.CODE))
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val key = panel.javaHistoryKeyForTest(0)
            panel.clearCodeHistoryForTest(key)
            val skeleton = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()
            val first = skeleton.replace("return null;", "return null; // first")
            val second = skeleton.replace("return null;", "return null; // second")

            panel.setLabelEditorTextForTest(0, first)
            panel.flushCodeHistoryForTest()
            panel.setLabelEditorTextForTest(0, second)
            panel.flushCodeHistoryForTest()
            assertEquals(listOf(second), panel.javaCodeHistoryForTest(0))
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Args 的 Java 代码与 Script 各自记录编辑历史，供右侧历史按钮查看。 */
    fun `test code history records java and script edits`() {
        val panel = panel(
            parameter("listener", "demo.EventListener", DebugParameterKind.CODE),
            parameter("other", "demo.EventListener", DebugParameterKind.CODE)
        )
        try {
            panel.selectArgumentModeForTest(2)
            panel.selectLabelTabForTest(0)
            val skeleton = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()
            // 历史是项目级存储，先清掉其它用例留下的同名方法记录
            panel.clearCodeHistoryForTest(panel.javaHistoryKeyForTest(0))
            panel.clearCodeHistoryForTest(panel.javaHistoryKeyForTest(1))
            panel.clearCodeHistoryForTest(panel.scriptHistoryKeyForTest())
            assertFalse(panel.javaHistoryKeyForTest(0) == panel.javaHistoryKeyForTest(1))
            // 没编辑过的参数不产生记录
            assertTrue(panel.javaCodeHistoryForTest(0).isEmpty())
            assertTrue(panel.javaCodeHistoryForTest(1).isEmpty())

            // 修改后落库：停止输入时记录新版本，不产生编译错误
            panel.setLabelEditorTextForTest(
                0,
                skeleton.replace("public EventListener create()", "public EventListener create() // edited")
            )
            panel.flushCodeHistoryForTest()
            val edited = panel.labelEditorTextForTest(0, DebugLabelMode.JAVA).orEmpty()
            assertEquals(listOf(edited), panel.javaCodeHistoryForTest(0))
            assertTrue(panel.labelJavaSkeletonMessagesForTest(0).isEmpty())
            // 另一个参数不受影响
            assertTrue(panel.javaCodeHistoryForTest(1).isEmpty())

            // 与最新版本相同的文本不重复记录
            panel.setLabelEditorTextForTest(0, edited)
            panel.flushCodeHistoryForTest()
            assertEquals(1, panel.javaCodeHistoryForTest(0).size)

            // Script 独立记录，以创建时的骨架为基线
            panel.openScriptTabForTest()
            val script = panel.scriptTextForTest()
            assertEquals(listOf(script), panel.scriptCodeHistoryForTest())
            // 存储可能带着上一次用例的修改：保证本次编辑一定改变了文本
            val modified = if (script.contains("return result;")) {
                script.replace("return result;", "return \"changed\";")
            } else {
                script + "\n// edited\n"
            }
            panel.setScriptTextForTest(modified)
            panel.flushCodeHistoryForTest()
            assertEquals(listOf(script, modified), panel.scriptCodeHistoryForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test label mode menu shows icons and colored text`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.selectArgumentModeForTest(2)
            val items = panel.labelModeListItemsForTest()
            assertEquals(listOf("Simple", "Json", "Java"), items.map { it.text })
            // 每项都带模式图标，文字保留各自的模式色（Simple 灰 / Json 紫 / Java 蓝）；
            // 列表项是带图标的标签，不再显示复选框
            assertTrue("every mode item should show its icon", items.all { it.icon != null })
            assertEquals(3, items.map { it.foreground }.distinct().size)
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test label json template covers all object fields`() {
        val panel = panel(
            parameter(
                "request",
                "demo.ChatRequest",
                DebugParameterKind.OBJECT,
                fields = listOf(
                    parameter("model", "java.lang.String", DebugParameterKind.STRING),
                    parameter(
                        "messages",
                        "java.util.List<demo.Message>",
                        DebugParameterKind.LIST,
                        element = parameter(
                            "element",
                            "demo.Message",
                            DebugParameterKind.OBJECT,
                            fields = listOf(
                                parameter("role", "java.lang.String", DebugParameterKind.STRING),
                                parameter("content", "java.lang.String", DebugParameterKind.STRING)
                            )
                        )
                    ),
                    parameter("stream", "java.lang.Boolean", DebugParameterKind.BOOLEAN),
                    parameter(
                        "thinking",
                        "demo.Thinking",
                        DebugParameterKind.OBJECT,
                        fields = listOf(parameter("type", "java.lang.String", DebugParameterKind.STRING))
                    ),
                    parameter("reasoning_effort", "java.lang.String", DebugParameterKind.STRING),
                    parameter("max_tokens", "java.lang.Integer", DebugParameterKind.INT)
                )
            )
        )
        try {
            // Form 组装对象时会跳过留空字段；Label 的 JSON 初始值必须用完整
            // 模板补齐，而不是直接采用不完整的表单值
            panel.selectArgumentModeForTest(2)
            val json = JsonParser.parseString(panel.labelEditorTextForTest(0).orEmpty()).asJsonObject
            assertEquals(
                setOf("model", "messages", "stream", "thinking", "reasoning_effort", "max_tokens"),
                json.keySet()
            )
            assertEquals("", json["model"].asString)
            assertFalse(json["stream"].asBoolean)
            assertEquals("", json["thinking"].asJsonObject["type"].asString)
            assertEquals(0, json["max_tokens"].asInt)
            val message = json["messages"].asJsonArray[0].asJsonObject
            assertEquals(setOf("role", "content"), message.keySet())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test switching from json fills form fields and round trips`() {
        val panel = panel(
            requestParameter(),
            parameter("token", "java.lang.String", DebugParameterKind.STRING)
        )
        try {
            val json = """{"request":{"city":"上海","location":{"lat":31.5}},"token":"abc"}"""
            panel.switchJsonModeForTest(true)
            panel.setJsonTextForTest(json)

            // Json → Form：对象字段拆回表单输入框
            panel.selectArgumentModeForTest(0)
            val values = panel.formValuesForTest()
            assertEquals("abc", values["token"])
            val request = JsonParser.parseString(values.getValue("request")).asJsonObject
            assertEquals("上海", request["city"].asString)
            assertEquals(31.5, request.getAsJsonObject("location")["lat"].asDouble, 0.0)

            // Form → Json：未改动的值原样带回，手写格式与注释不被重排
            panel.selectArgumentModeForTest(1)
            assertEquals(json, panel.jsonTemplateForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test untouched object form keeps the json template`() {
        val panel = panel(requestParameter())
        try {
            // 对象参数默认 JSON；切到 Form 后不填任何字段
            panel.selectArgumentModeForTest(0)
            assertEquals("{}", panel.formValuesForTest()["request"])

            // 切回 JSON：空表单不覆盖模板骨架
            panel.selectArgumentModeForTest(1)
            val request = JsonParser.parseString(panel.jsonTemplateForTest())
                .asJsonObject.getAsJsonObject("request")
            assertTrue(request.has("city"))
            assertTrue(request.getAsJsonObject("location").has("lat"))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test argument mode fold display is flush right`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 折叠显示右对齐 + 箭头布局宽度为 0，文字才能真的贴到行右缘；
            // 右侧留出内边距，避免最后一个字符被组件边缘裁掉
            assertEquals(SwingConstants.RIGHT, panel.argumentModeFoldedAlignmentForTest())
            assertEquals(0, panel.argumentModeComboArrowWidthAfterLayoutForTest())
            assertEquals(JBUI.scale(6), panel.argumentModeFoldedRightInsetForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test result kind fold display is flush right`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            val view = panel.resultViewForTest()
            assertEquals(SwingConstants.RIGHT, view.kindFoldedAlignmentForTest())
            // 文字贴右但留出内边距，最后一个字符不会被组件边缘裁掉
            assertEquals(JBUI.scale(6), view.kindFoldedRightInsetForTest())
            assertTrue("kind combo should touch the right edge", view.kindComboFlushRightForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test header switches between method and url dimensions`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            httpMethod = "GET",
            baseUrl = "http://localhost:8080",
            requestPath = "/users"
        )
        try {
            // 默认方法维度：方法图标 + 完整方法路径（类名.方法名(简单参数类型)）
            assertTrue(panel.headerShowsMethodPathForTest())
            assertFalse(panel.headerUsesHttpMethodIconForTest())
            assertEquals("demo.Api.get(String)", panel.headerTextForTest())
            assertEquals("GET", panel.requestMethodForTest())

            // URL 维度：HTTP 方法徽标 + 完整地址
            panel.switchHeaderMethodPathForTest(false)
            assertFalse(panel.headerShowsMethodPathForTest())
            assertTrue(panel.headerUsesHttpMethodIconForTest())
            assertEquals("http://localhost:8080/users", panel.headerTextForTest())

            panel.switchHeaderMethodPathForTest(true)
            assertTrue(panel.headerShowsMethodPathForTest())
            assertFalse(panel.headerUsesHttpMethodIconForTest())
            assertEquals("demo.Api.get(String)", panel.headerTextForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test header method dimension falls back to method path without request path`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertTrue(panel.headerShowsMethodPathForTest())
            assertEquals("demo.Api.get(String)", panel.headerTextForTest())
            assertFalse(panel.headerUsesHttpMethodIconForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test title row shows class name and hosts the close button`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertEquals("Api", panel.headerClassNameForTest())
            assertTrue(panel.closeButtonInTitleRowForTest())
            assertFalse(panel.addressBarHasCloseButtonForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test header dimension choice is persisted across panels`() {
        val first = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            baseUrl = "http://localhost:8080",
            requestPath = "/users"
        )
        first.switchHeaderMethodPathForTest(false)
        Disposer.dispose(first)

        val second = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            baseUrl = "http://localhost:8080",
            requestPath = "/users"
        )
        try {
            assertFalse(second.headerShowsMethodPathForTest())
            assertEquals("http://localhost:8080/users", second.headerTextForTest())
        } finally {
            Disposer.dispose(second)
        }
    }

    fun `test header falls back to fully qualified target without request path`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertEquals("demo.Api#get", panel.requestUrlForTest())
            assertNull(panel.requestMethodForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test header shows method badge and joined request path`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            httpMethod = "GET",
            baseUrl = "http://localhost:8080",
            requestPath = "/users"
        )
        try {
            // 调试窗口头部与导航栏一致：方法徽标 + baseUrl/接口 path 拼接后的完整路径
            assertEquals("GET", panel.requestMethodForTest())
            assertEquals("http://localhost:8080/users", panel.requestUrlForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test header keeps a single slash between base url and path`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            baseUrl = "http://localhost:8080/",
            requestPath = "/users"
        )
        try {
            assertEquals("http://localhost:8080/users", panel.requestUrlForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test header shows full url without base url`() {
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            baseUrl = "",
            requestPath = "https://api.example.com/v1/users"
        )
        try {
            assertEquals("https://api.example.com/v1/users", panel.requestUrlForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test target menu stays at the left edge without sibling methods`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 单方法组件也保留三角入口，且固定贴在输入框最左端
            assertTrue(panel.targetMenuVisibleForTest())
            assertTrue(panel.targetMenuAtLeftEdgeForTest())
            assertEquals(listOf("Api#get(String)"), panel.targetLabelsForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test target menu lists sibling methods with parameter types`() {
        val module = ModuleManager.getInstance(project).modules.first()
        val sibling = DebugTarget(
            moduleName = module.name,
            className = "demo.Api",
            methodName = "post",
            parameters = listOf(parameter("body", "demo.Body", DebugParameterKind.OBJECT)),
            signature = "post(demo.Body)"
        )
        val panel = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            siblings = listOf(sibling)
        )
        try {
            assertTrue(panel.targetMenuVisibleForTest())
            assertTrue(panel.targetMenuAtLeftEdgeForTest())
            assertEquals(
                listOf("Api#get(String)", "Api#post(Body)"),
                panel.targetLabelsForTest()
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test logs are scoped to the panel's own execution windows`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 没有执行过：即使容器里有日志也不展示，避免多个标签页共用同一份日志
            assertTrue(panel.visibleLogsForTest(listOf("a", "b", "c", "d"), 0, 4).isEmpty())

            // 第一次执行窗口 [1,3)：只拼接这一段的日志
            panel.addLogWindowForTest(1, 3)
            assertEquals(
                listOf("b", "c"),
                panel.visibleLogsForTest(listOf("a", "b", "c", "d"), 0, 4)
            )

            // 第二次执行仍在进行中（end 为负）：展示到当前末尾
            panel.addLogWindowForTest(2, -1)
            assertEquals(
                listOf("b", "c", "c", "d"),
                panel.visibleLogsForTest(listOf("a", "b", "c", "d"), 0, 4)
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test new execution drops previous log windows`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            panel.addLogWindowForTest(1, 3)
            panel.addLogWindowForTest(2, -1)
            assertEquals(2, panel.logWindowCountForTest())

            // 点击执行：上一次请求的日志窗口不再保留，只展示本次请求
            panel.startLogWindowForTest()
            assertEquals(1, panel.logWindowCountForTest())
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test log window skips lines scrolled out of the ring buffer`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            // 窗口起点早于当前缓冲：已被环形缓冲挤掉的旧行直接跳过
            panel.addLogWindowForTest(0, 10)
            assertEquals(
                listOf("c", "d"),
                panel.visibleLogsForTest(listOf("c", "d"), 2, 4)
            )
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun `test embedded panel hides its own title row and exposes tab title`() {
        val standalone = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        val embedded = panel(
            parameter("token", "java.lang.String", DebugParameterKind.STRING),
            showTitleRow = false
        )
        try {
            // 标签页模式下标题与关闭由标签头承担，面板内部不再重复一行；标签标题只保留方法名
            assertTrue(standalone.titleRowVisibleForTest())
            assertFalse(embedded.titleRowVisibleForTest())
            assertEquals("get", embedded.tabTitleForTest())
        } finally {
            Disposer.dispose(standalone)
            Disposer.dispose(embedded)
        }
    }

    /**
     * 模拟首次显示：给根面板尺寸后手动布局。
     *
     * 不创建真实窗口，直接调用 doLayout，避免测试依赖窗口系统；
     * 分割条的默认高度校准就发生在它的 doLayout 里。
     */
    private fun layoutPanel(panel: DebugNavigatorPanel): JBSplitter {
        val root = panel.component
        root.setSize(800, 900)
        root.doLayout()
        val splitter = (root.layout as BorderLayout)
            .getLayoutComponent(BorderLayout.CENTER) as JBSplitter
        splitter.doLayout()
        return splitter
    }

    private fun panel(
        vararg parameters: DebugParameter,
        returnType: DebugParameter? = null,
        siblings: List<DebugTarget> = emptyList(),
        httpMethod: String? = null,
        baseUrl: String? = null,
        requestPath: String? = null,
        showTitleRow: Boolean = true
    ): DebugNavigatorPanel {
        val module = ModuleManager.getInstance(project).modules.first()
        val target = DebugTarget(
            moduleName = module.name,
            className = "demo.Api",
            methodName = "get",
            parameters = parameters.mapIndexed { index, parameter -> parameter.copy(index = index) },
            signature = "get(${parameters.joinToString { it.typeName }})",
            httpMethod = httpMethod,
            baseUrl = baseUrl,
            requestPath = requestPath,
            returnType = returnType
        )
        return DebugNavigatorPanel(project, target, siblings = listOf(target) + siblings, showTitleRow = showTitleRow)
    }

    private fun requestParameter(): DebugParameter = parameter(
        "request",
        "demo.WeatherRequest",
        DebugParameterKind.OBJECT,
        description = "天气查询请求",
        fields = listOf(
            parameter("city", "java.lang.String", DebugParameterKind.STRING, description = "城市名"),
            parameter(
                "location",
                "demo.Location",
                DebugParameterKind.OBJECT,
                fields = listOf(parameter("lat", "double", DebugParameterKind.DOUBLE))
            )
        )
    )

    /** YAML / Java / SQL 文本结果自动选择对应编辑器。 */
    fun `test yaml java and sql text results use their editors`() {
        val panel = panel()
        try {
            fun render(body: String) {
                ApplicationManager.getApplication().invokeAndWait {
                    panel.renderOutcomeForTest(
                        DebugCallOutcome.Success(
                            returnType = "java.lang.String",
                            kind = "text",
                            body = body,
                            elapsedMs = 1
                        )
                    )
                }
            }

            render(
                """
                server:
                  port: 8088
                spring:
                  application:
                    name: demo
                """.trimIndent()
            )
            ApplicationManager.getApplication().invokeAndWait {
                assertTrue("YAML should use its editor", panel.resultViewForTest().yamlModeForTest())
            }

            render(
                """
                public class Demo {
                    public String hello() {
                        return "ok";
                    }
                }
                """.trimIndent()
            )
            ApplicationManager.getApplication().invokeAndWait {
                assertTrue("Java should use its editor", panel.resultViewForTest().javaModeForTest())
            }

            render("SELECT id, name FROM users WHERE id = 1")
            ApplicationManager.getApplication().invokeAndWait {
                assertTrue("SQL should use its editor", panel.resultViewForTest().sqlModeForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Java 结果使用 Java 编辑器，并可走平台格式化。 */
    fun `test java result formats with the platform formatter`() {
        val panel = panel()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = """public class Demo{public String hello(){return "ok";}}""",
                        elapsedMs = 1
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue(view.javaModeForTest())
                assertTrue("Java should use the platform formatter", view.formatAvailableForTest())
                view.formatForTest()
                assertTrue(
                    "Java formatting should introduce line breaks",
                    view.textForTest().contains('\n')
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Binary 文本内容自动识别为 JSON，并复用主编辑器与工具栏。 */
    fun `test binary json text uses the main editor and keeps save attachment`() {
        val panel = panel()
        try {
            val bytes = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "byte[]",
                        kind = "binary",
                        body = "",
                        elapsedMs = 1,
                        binary = DebugBinaryResult(bytes, bytes.size.toLong())
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Json", view.kindTextForTest())
                assertTrue(view.jsonModeForTest())
                assertTrue("Binary attachment should stay visible", view.attachmentVisibleForTest())
                assertEquals(
                    "Binary result · Json · ${bytes.size} B",
                    view.binarySummaryForTest()
                )
                assertEquals("debug-result.json", view.suggestedBinaryFileNameForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** PDF/Word 等无法渲染的二进制只显示提示卡片，Save 入口仍在附件条。 */
    fun `test binary pdf uses the message card and keeps save attachment`() {
        val panel = panel()
        try {
            val bytes = "%PDF-1.4\n1 0 obj\n".toByteArray(StandardCharsets.UTF_8)
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "byte[]",
                        kind = "binary",
                        body = "",
                        elapsedMs = 1,
                        binary = DebugBinaryResult(bytes, bytes.size.toLong())
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("PDF", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertTrue("Binary attachment should stay visible", view.attachmentVisibleForTest())
                assertEquals(
                    "Binary result · PDF · ${bytes.size} B",
                    view.binarySummaryForTest()
                )
                assertEquals("debug-result.pdf", view.suggestedBinaryFileNameForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 图片二进制走自适应宽度卡片，而不是文本编辑器。 */
    fun `test binary image uses the scaled image card`() {
        val panel = panel()
        try {
            val image = BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB)
            val out = ByteArrayOutputStream()
            ImageIO.write(image, "png", out)
            val bytes = out.toByteArray()
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "byte[]",
                        kind = "binary",
                        body = "",
                        elapsedMs = 1,
                        binary = DebugBinaryResult(bytes, bytes.size.toLong())
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("PNG", view.kindTextForTest())
                assertTrue(view.imageModeForTest())
                assertTrue("Binary attachment should stay visible", view.attachmentVisibleForTest())
                assertEquals(
                    "Binary result · PNG · ${bytes.size} B",
                    view.binarySummaryForTest()
                )
                assertEquals("debug-result.png", view.suggestedBinaryFileNameForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Bundle 条目列表：摘要、标签、首项预览、逐项切换与动作按钮。 */
    fun `test bundle shows item list and previews selected item`() {
        val panel = panel()
        val tempDir = Files.createTempDirectory("lucky-bundle-items").toFile()
        try {
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val image = pngBytes(4, 2)
            val pdf = "%PDF-1.4\n1 0 obj\n".toByteArray(StandardCharsets.UTF_8)
            val body = json + image + pdf
            val noteFile = File(tempDir, "note.txt").apply { writeText("hello bundle") }
            val missingFile = File(tempDir, "missing.txt")
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, "data.json", json.size.toLong(), body, 0, json.size),
                    DebugBundleItem.Binary(1, "image.png", image.size.toLong(), body, json.size, image.size),
                    DebugBundleItem.Binary(
                        2, "doc.pdf", pdf.size.toLong(), body, json.size + image.size, pdf.size
                    ),
                    DebugBundleItem.File(3, "note.txt", noteFile.path, noteFile.length(), true),
                    DebugBundleItem.File(4, "missing.txt", missingFile.path, 5L, false),
                    DebugBundleItem.Skipped(5, "huge.bin", 1024L, "budget exhausted"),
                    DebugBundleItem.Skipped(6, "broken.bin", -1L, "read failed: boom")
                ),
                totalBytes = body.size.toLong(),
                omittedCount = 2
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(bundle))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue("Bundle attachment should be visible", view.attachmentVisibleForTest())
                assertEquals(
                    "Bundle · 7 items (2 skipped) · ${body.size} B",
                    view.bundleSummaryForTest()
                )
                assertEquals(
                    listOf(
                        "#0  data.json · Json · ${json.size} B",
                        "#1  image.png · PNG · ${image.size} B",
                        "#2  doc.pdf · PDF · ${pdf.size} B",
                        "#3  note.txt · File · ${noteFile.length()} B",
                        "#4  missing.txt · File · 5 B · missing",
                        "#5  huge.bin · Not loaded · budget exhausted",
                        "#6  broken.bin · Skipped · read failed: boom"
                    ),
                    view.bundleItemLabelsForTest()
                )
                assertEquals(0, view.selectedBundleItemIndexForTest())
                assertEquals("Json", view.kindTextForTest())
                assertTrue(view.jsonModeForTest())
                assertEquals(listOf("Save…"), view.bundleItemActionTextsForTest())
                assertTrue(view.bundleSaveAllEnabledForTest())

                // 图片条目走缩放图片卡片
                view.selectBundleItemForTest(1)
                assertEquals(1, view.selectedBundleItemIndexForTest())
                assertEquals("PNG", view.kindTextForTest())
                assertTrue(view.imageModeForTest())
                assertEquals(listOf("Save…"), view.bundleItemActionTextsForTest())

                // PDF 等不可渲染二进制显示提示，仍可 Save
                view.selectBundleItemForTest(2)
                assertEquals("PDF", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertEquals(
                    "No built-in preview for this binary content. Use Save… to save it locally.",
                    view.messageTextForTest()
                )
                assertEquals(listOf("Save…"), view.bundleItemActionTextsForTest())

                // 存在的 File 条目提供 Open / Show in Folder，内容异步读取
                view.selectBundleItemForTest(3)
                assertEquals("File", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertEquals("Loading file content…", view.messageTextForTest())
                assertEquals(listOf("Open", "Show in Folder"), view.bundleItemActionTextsForTest())
            }

            // 等待后台读取文件完成：文本内容进入主编辑器
            val deadline = System.currentTimeMillis() + 5000
            var loaded = false
            while (System.currentTimeMillis() < deadline && !loaded) {
                ApplicationManager.getApplication().invokeAndWait {
                    UIUtil.dispatchAllInvocationEvents()
                    loaded = panel.resultViewForTest().textForTest() == "hello bundle"
                }
                if (!loaded) {
                    Thread.sleep(10)
                }
            }
            assertTrue("Bundle file item should load its text preview", loaded)

            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("File", view.kindTextForTest())
                assertEquals("hello bundle", view.textForTest())

                // 缺失的 File 条目显示路径提示，动作仍可用
                view.selectBundleItemForTest(4)
                assertEquals("File", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertEquals("File not found: ${missingFile.path}", view.messageTextForTest())
                assertEquals(listOf("Open", "Show in Folder"), view.bundleItemActionTextsForTest())

                // 预算/条目数限制显示未加载，读取异常才显示被跳过
                view.selectBundleItemForTest(5)
                assertEquals(5, view.selectedBundleItemIndexForTest())
                assertEquals("Skipped", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertEquals("Item not loaded: budget exhausted", view.messageTextForTest())
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())

                view.selectBundleItemForTest(6)
                assertEquals("Skipped", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertEquals("Item skipped: read failed: boom", view.messageTextForTest())
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())

                // 切回文本条目恢复 JSON 预览
                view.selectBundleItemForTest(0)
                assertEquals("Json", view.kindTextForTest())
                assertTrue(view.jsonModeForTest())
                assertTrue(view.textForTest().contains("\"a\""))
            }
        } finally {
            Disposer.dispose(panel)
            tempDir.deleteRecursively()
        }
    }

    /** 条目下拉自定义弹层：点击选项不自动关闭，指针离开弹出列表与下拉框后才关闭。 */
    fun `test bundle popup stays open on item click and closes when pointer leaves`() {
        val panel = panel()
        try {
            val first = "hello".toByteArray(StandardCharsets.UTF_8)
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, "first.txt", first.size.toLong(), first, 0, first.size),
                    DebugBundleItem.Skipped(1, "lazy.bin", 16L, "budget exhausted", loadable = true)
                ),
                totalBytes = first.size.toLong(),
                omittedCount = 1
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.resultViewForTest().showSuccess(
                    returnType = "java.util.List<byte[]>",
                    kind = "bundle",
                    body = "",
                    elapsedMs = 1,
                    bundle = bundle,
                    bundleLoader = DebugBundleItemLoader {
                        throw IllegalStateException("should not load in this test")
                    }
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue("应使用自定义弹层而不是平台自动关闭弹层", view.bundlePopupUsesCustomListForTest())
                assertTrue(
                    "下拉弹层应比平台默认（8 行）更长",
                    view.bundlePopupMaxRowsForTest() > 16
                )
                assertEquals(0, view.selectedBundleItemIndexForTest())
                assertEquals(0, view.selectedBundlePopupItemIndexForTest())
                // 点击其他条目：切换选中与预览，弹层由同一自定义列表持续托管
                assertTrue(view.clickBundlePopupItemForTest(1))
                assertEquals(1, view.selectedBundleItemIndexForTest())
                assertEquals(1, view.selectedBundlePopupItemIndexForTest())
                assertTrue(view.bundlePopupUsesCustomListForTest())
                assertTrue(view.clickBundlePopupItemForTest(0))
                assertEquals(0, view.selectedBundleItemIndexForTest())
                assertEquals(0, view.selectedBundlePopupItemIndexForTest())
                // 指针在弹出列表或触发下拉框内保持打开，离开两者后才自动关闭
                val popupBounds = Rectangle(10, 120, 320, 240)
                val comboBounds = Rectangle(10, 90, 320, 28)
                assertTrue(bundlePopupPointerInside(Point(20, 140), popupBounds, comboBounds))
                assertTrue(bundlePopupPointerInside(Point(20, 100), popupBounds, comboBounds))
                assertFalse(bundlePopupPointerInside(Point(500, 500), popupBounds, comboBounds))
                assertTrue(
                    "读不到指针或边界时不应主动关闭",
                    bundlePopupPointerInside(null, popupBounds, comboBounds)
                )
                assertTrue(
                    "没有弹出列表边界时不应主动关闭",
                    bundlePopupPointerInside(Point(500, 500), null, comboBounds)
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 条目弹出列表展示更多行，并按条目数与屏幕可用高度收敛。 */
    fun `test bundle popup shows more rows and respects screen height`() {
        assertEquals(0, bundlePopupVisibleRows(0, 18, 28, 800))
        assertEquals(5, bundlePopupVisibleRows(5, 18, 28, 800))
        assertEquals(18, bundlePopupVisibleRows(100, 18, 28, 800))
        assertEquals(10, bundlePopupVisibleRows(100, 18, 28, 280))
        assertEquals(1, bundlePopupVisibleRows(100, 18, 28, 10))
        assertEquals(18, bundlePopupVisibleRows(100, 18, 28, null))
    }

    /** 自建弹出列表不再被平台弹层监听绕过：真实左键点击行首刷新图标会同步选中并触发加载。 */
    fun `test bundle popup leading refresh icon handles real mouse press`() {
        val panel = panel()
        try {
            val first = "hello".toByteArray(StandardCharsets.UTF_8)
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, "first.txt", first.size.toLong(), first, 0, first.size),
                    DebugBundleItem.Skipped(1, "lazy.bin", 16L, "budget exhausted", loadable = true)
                ),
                totalBytes = first.size.toLong(),
                omittedCount = 1
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.resultViewForTest().showSuccess(
                    returnType = "java.util.List<byte[]>",
                    kind = "bundle",
                    body = "",
                    elapsedMs = 1,
                    bundle = bundle,
                    bundleLoader = DebugBundleItemLoader { ByteArray(4) }
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue(
                    "平台弹层鼠标监听必须摘掉，否则点击会打开平台原生弹层",
                    view.bundleComboDetachedFromPlatformPopupForTest()
                )
                assertEquals(0, view.selectedBundleItemIndexForTest())
                assertTrue(view.dispatchBundlePopupMousePressForTest(1, onLoadIcon = true))
                assertEquals(
                    "点击行首刷新图标应同步选中该条目",
                    1,
                    view.selectedBundleItemIndexForTest()
                )
                assertEquals(
                    "点击行首刷新图标应进入加载态",
                    setOf(1),
                    view.loadingBundleItemIndexesForTest()
                )
            }

            val deadline = System.currentTimeMillis() + 5000
            var finished = false
            while (System.currentTimeMillis() < deadline && !finished) {
                ApplicationManager.getApplication().invokeAndWait {
                    UIUtil.dispatchAllInvocationEvents()
                    finished = panel.resultViewForTest().loadingBundleItemIndexesForTest().isEmpty()
                }
                if (!finished) {
                    Thread.sleep(10)
                }
            }
            assertTrue("Lazy load should finish", finished)
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 可懒加载条目：只有同时具备 resultId 与 loadable 标记时才在行首显示刷新图标。 */
    fun `test lazy load icon follows result session and loadable flag`() {
        val panel = panel()
        try {
            val loadableBundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Skipped(0, "lazy.bin", 16L, "budget exhausted", loadable = true)
                ),
                totalBytes = 0,
                omittedCount = 1
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(loadableBundle).copy(resultId = "result-1"))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Item not loaded: budget exhausted", view.messageTextForTest())
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())
                assertTrue(view.bundleItemShowsLoadIconForTest(0))
                assertEquals(listOf(0), view.bundleLoadableItemIndexesForTest())
            }

            // 无 resultId（历史回放 / 旧 launcher）：即使条目标记 loadable 也不显示刷新图标
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(loadableBundle))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Item not loaded: budget exhausted", view.messageTextForTest())
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())
                assertFalse(view.bundleItemShowsLoadIconForTest(0))
                assertTrue(view.bundleLoadableItemIndexesForTest().isEmpty())
            }

            // 有 resultId 但条目不可加载（如读取失败）同样不显示刷新图标
            val brokenBundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Skipped(0, "broken.bin", -1L, "read failed: boom")
                ),
                totalBytes = 0,
                omittedCount = 1
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(brokenBundle).copy(resultId = "result-2"))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())
                assertFalse(view.bundleItemShowsLoadIconForTest(0))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 点击行首刷新图标：进入加载态，后台加载完成后替换为 Binary 条目并可预览与保存。 */
    fun `test lazy bundle item load replaces skipped item with binary`() {
        val panel = panel()
        val tempDir = Files.createTempDirectory("lucky-bundle-lazy").toFile()
        try {
            val loadedJson = """{"loaded":true}""".toByteArray(StandardCharsets.UTF_8)
            val known = "hello".toByteArray(StandardCharsets.UTF_8)
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Skipped(0, "lazy.json", 16L, "budget exhausted", loadable = true),
                    DebugBundleItem.Binary(1, "known.txt", known.size.toLong(), known, 0, known.size)
                ),
                totalBytes = known.size.toLong(),
                omittedCount = 1
            )
            var requestedIndex: Int? = null
            ApplicationManager.getApplication().invokeAndWait {
                panel.resultViewForTest().showSuccess(
                    returnType = "java.util.List<byte[]>",
                    kind = "bundle",
                    body = "",
                    elapsedMs = 1,
                    bundle = bundle,
                    bundleLoader = DebugBundleItemLoader { index ->
                        requestedIndex = index
                        loadedJson
                    }
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals(0, view.selectedBundleItemIndexForTest())
                assertEquals(
                    "#0  lazy.json · Not loaded · budget exhausted",
                    view.bundleItemLabelsForTest()[0]
                )
                assertEquals("Item not loaded: budget exhausted", view.messageTextForTest())
                // Load 入口是条目行首的刷新图标，不再占用动作按钮
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())
                assertTrue(view.bundleItemShowsLoadIconForTest(0))
                assertFalse(view.bundleItemShowsLoadIconForTest(1))
                assertTrue(view.clickBundleItemLoadIconForTest(0))
                // 后台线程尚未完成：图标进入禁用态，重复点击不会再次发起请求
                assertEquals(setOf(0), view.loadingBundleItemIndexesForTest())
                assertFalse(view.clickBundleItemLoadIconForTest(0))
                assertTrue(view.bundleItemShowsLoadIconForTest(0))
            }

            val deadline = System.currentTimeMillis() + 5000
            var finished = false
            while (System.currentTimeMillis() < deadline && !finished) {
                ApplicationManager.getApplication().invokeAndWait {
                    UIUtil.dispatchAllInvocationEvents()
                    finished = panel.resultViewForTest().loadingBundleItemIndexesForTest().isEmpty()
                }
                if (!finished) {
                    Thread.sleep(10)
                }
            }
            assertTrue("Lazy load should finish", finished)

            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals(0, requestedIndex)
                assertEquals(0, view.selectedBundleItemIndexForTest())
                assertEquals(
                    "#0  lazy.json · Json · ${loadedJson.size} B",
                    view.bundleItemLabelsForTest()[0]
                )
                assertEquals(
                    "Bundle · 2 items · ${known.size + loadedJson.size} B",
                    view.bundleSummaryForTest()
                )
                assertEquals("Json", view.kindTextForTest())
                assertTrue(view.jsonModeForTest())
                assertTrue(view.textForTest().contains("\"loaded\""))
                assertFalse(view.bundleItemShowsLoadIconForTest(0))
                assertTrue(view.bundleLoadableItemIndexesForTest().isEmpty())
                assertEquals(listOf("Save…"), view.bundleItemActionTextsForTest())
                assertTrue(view.bundleSaveAllEnabledForTest())
                val saved = File(tempDir, "lazy.json")
                assertTrue(view.saveSelectedBundleItemToForTest(saved))
                assertTrue(loadedJson.contentEquals(saved.readBytes()))
            }
        } finally {
            Disposer.dispose(panel)
            tempDir.deleteRecursively()
        }
    }

    /** 加载失败：保留 Skipped 条目并恢复行首刷新图标，切到该条目展示失败原因。 */
    fun `test lazy bundle item load failure keeps skipped item`() {
        val panel = panel()
        try {
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Skipped(0, "lazy.bin", 16L, "budget exhausted", loadable = true)
                ),
                totalBytes = 0,
                omittedCount = 1
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.resultViewForTest().showSuccess(
                    returnType = "java.util.List<byte[]>",
                    kind = "bundle",
                    body = "",
                    elapsedMs = 1,
                    bundle = bundle,
                    bundleLoader = DebugBundleItemLoader {
                        throw IllegalStateException("Result session expired")
                    }
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue(view.clickBundleItemLoadIconForTest(0))
                assertEquals(setOf(0), view.loadingBundleItemIndexesForTest())
                assertFalse(view.clickBundleItemLoadIconForTest(0))
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())
            }

            val deadline = System.currentTimeMillis() + 5000
            var finished = false
            while (System.currentTimeMillis() < deadline && !finished) {
                ApplicationManager.getApplication().invokeAndWait {
                    UIUtil.dispatchAllInvocationEvents()
                    finished = panel.resultViewForTest().loadingBundleItemIndexesForTest().isEmpty()
                }
                if (!finished) {
                    Thread.sleep(10)
                }
            }
            assertTrue("Lazy load should finish", finished)

            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals(
                    "#0  lazy.bin · Not loaded · budget exhausted",
                    view.bundleItemLabelsForTest()[0]
                )
                assertEquals(0, view.selectedBundleItemIndexForTest())
                assertTrue(view.messageModeForTest())
                assertEquals(
                    "Cannot load item #0: Result session expired",
                    view.messageTextForTest()
                )
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())
                assertTrue(view.bundleItemShowsLoadIconForTest(0))
                assertEquals(listOf(0), view.bundleLoadableItemIndexesForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 空 bundle 与仅含 File 的 bundle：提示、类型与 Save All 状态。 */
    fun `test empty and file only bundle states`() {
        val panel = panel()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(DebugResultBundle(emptyList(), 0)))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue(view.attachmentVisibleForTest())
                assertEquals("Bundle · 0 items", view.bundleSummaryForTest())
                assertTrue(view.bundleItemLabelsForTest().isEmpty())
                assertEquals(-1, view.selectedBundleItemIndexForTest())
                assertTrue(view.bundleItemActionTextsForTest().isEmpty())
                assertFalse(view.bundleSaveAllEnabledForTest())
                assertEquals("Bundle", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertEquals("This bundle is empty.", view.messageTextForTest())
            }

            val fileOnly = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.File(0, "local.txt", "C:/tmp/local.txt", 12L, true)
                ),
                totalBytes = 0
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(fileOnly))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Bundle · 1 item", view.bundleSummaryForTest())
                assertEquals(listOf("#0  local.txt · File · 12 B"), view.bundleItemLabelsForTest())
                assertFalse("File-only bundle has nothing to save", view.bundleSaveAllEnabledForTest())
                assertEquals(listOf("Open", "Show in Folder"), view.bundleItemActionTextsForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Bundle 单项保存与 Save All：文件名清洗、重名去重并跳过 File / Skipped 条目。 */
    fun `test bundle save item and save all write binary items`() {
        val panel = panel()
        val tempDir = Files.createTempDirectory("lucky-bundle-save").toFile()
        try {
            val placeholder = "hello".toByteArray(StandardCharsets.UTF_8)
            val report = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val invalid = "x".toByteArray(StandardCharsets.UTF_8)
            // 同名条目内容也按 .json 声明保持一致，才能触发同名去重而不是被内容探测改写为 .txt
            val duplicate = """{"b":2}""".toByteArray(StandardCharsets.UTF_8)
            val body = placeholder + report + invalid + duplicate
            val reportOffset = placeholder.size
            val invalidOffset = reportOffset + report.size
            val duplicateOffset = invalidOffset + invalid.size
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, "[0]", placeholder.size.toLong(), body, 0, placeholder.size),
                    DebugBundleItem.Binary(
                        1, "sub/dir/报告.json", report.size.toLong(), body, reportOffset, report.size
                    ),
                    DebugBundleItem.Binary(
                        2, "bad:name?.txt", invalid.size.toLong(), body, invalidOffset, invalid.size
                    ),
                    DebugBundleItem.Binary(3, "报告.json", duplicate.size.toLong(), body, duplicateOffset, duplicate.size),
                    DebugBundleItem.File(4, "local.txt", File(tempDir, "local.txt").path, 1L, true),
                    DebugBundleItem.Skipped(5, "skipped.bin", 10L, "budget exhausted")
                ),
                totalBytes = body.size.toLong(),
                omittedCount = 1
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(bundle))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                // 占位名 [0] 按内容探测结果回退为 debug-result.txt
                assertEquals("debug-result.txt", view.suggestedBundleFileNameForTest())
                // 单项保存：写出的字节与所选条目一致
                val single = File(tempDir, "single.bin")
                assertTrue(view.saveSelectedBundleItemToForTest(single))
                assertTrue(placeholder.contentEquals(single.readBytes()))

                // File / Skipped 条目没有建议文件名，也不能走 Binary 保存
                view.selectBundleItemForTest(4)
                assertNull(view.suggestedBundleFileNameForTest())
                assertFalse(view.saveSelectedBundleItemToForTest(File(tempDir, "never.bin")))
                view.selectBundleItemForTest(5)
                assertNull(view.suggestedBundleFileNameForTest())
                assertFalse(view.saveSelectedBundleItemToForTest(File(tempDir, "never.bin")))
                view.selectBundleItemForTest(1)
                assertEquals("报告.json", view.suggestedBundleFileNameForTest())
                view.selectBundleItemForTest(2)
                assertEquals("bad_name_.txt", view.suggestedBundleFileNameForTest())
            }

            // Save All：预置同名文件不覆盖，目录内重名自动追加 -1 / -2
            val existing = File(tempDir, "debug-result.txt")
            existing.writeBytes("keep".toByteArray(StandardCharsets.UTF_8))
            var saved: List<File> = emptyList()
            ApplicationManager.getApplication().invokeAndWait {
                saved = panel.resultViewForTest().saveAllBundleItemsToForTest(tempDir)
            }
            assertEquals(4, saved.size)
            assertEquals(
                listOf("debug-result-1.txt", "报告.json", "bad_name_.txt", "报告-1.json"),
                saved.map { it.name }
            )
            assertEquals("keep", existing.readText())
            assertTrue(placeholder.contentEquals(saved[0].readBytes()))
            assertTrue(report.contentEquals(saved[1].readBytes()))
            assertEquals("x", saved[2].readText())
            assertEquals("""{"b":2}""", saved[3].readText())
        } finally {
            Disposer.dispose(panel)
            tempDir.deleteRecursively()
        }
    }

    /** 普通结果替换 Bundle 时，附件条与条目状态一起清空。 */
    fun `test regular result clears bundle attachment`() {
        val panel = panel()
        try {
            val bytes = "hello".toByteArray(StandardCharsets.UTF_8)
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, "a.bin", bytes.size.toLong(), bytes, 0, bytes.size)
                ),
                totalBytes = bytes.size.toLong()
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(bundle))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertTrue(view.attachmentVisibleForTest())
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "java.lang.String",
                        kind = "text",
                        body = "plain",
                        elapsedMs = 1
                    )
                )
                assertFalse(view.attachmentVisibleForTest())
                assertNull(view.bundleSummaryForTest())
                assertTrue(view.bundleItemLabelsForTest().isEmpty())
                assertEquals(-1, view.selectedBundleItemIndexForTest())
                assertFalse(view.bundleSaveAllEnabledForTest())
                assertNull(view.binarySummaryForTest())
                assertEquals("Txt", view.kindTextForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Bundle 内容探测：条目标签、选中条目类型胶囊与保存文件名都按内容推断。 */
    fun `test bundle type inference drives labels kind and file names`() {
        val panel = panel()
        try {
            val png = pngBytes(4, 2)
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)
            val text = "notes".toByteArray(StandardCharsets.UTF_8)
            val unknown = byteArrayOf(0, 1, 2, 3, 4)
            val body = png + jpeg + jpeg + unknown + unknown + text
            var offset = 0
            fun slice(bytes: ByteArray): Pair<Int, Int> {
                val start = offset
                offset += bytes.size
                return start to bytes.size
            }
            val (pngOffset, pngLength) = slice(png)
            val (avatarOffset, avatarLength) = slice(jpeg)
            val (photoOffset, photoLength) = slice(jpeg)
            val (blobOffset, blobLength) = slice(unknown)
            val (placeholderOffset, placeholderLength) = slice(unknown)
            val (notesOffset, notesLength) = slice(text)
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, "[0]", pngLength.toLong(), body, pngOffset, pngLength),
                    DebugBundleItem.Binary(
                        1, "avatar", avatarLength.toLong(), body, avatarOffset, avatarLength
                    ),
                    DebugBundleItem.Binary(
                        2, "photo.jpg", photoLength.toLong(), body, photoOffset, photoLength
                    ),
                    DebugBundleItem.Binary(
                        3, "blob", blobLength.toLong(), body, blobOffset, blobLength
                    ),
                    DebugBundleItem.Binary(
                        4, "[4]", placeholderLength.toLong(), body, placeholderOffset, placeholderLength
                    ),
                    DebugBundleItem.Binary(
                        5, "notes", notesLength.toLong(), body, notesOffset, notesLength
                    )
                ),
                totalBytes = body.size.toLong()
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(bundle))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals(
                    listOf(
                        "#0  [0] · PNG · ${png.size} B",
                        "#1  avatar · JPG · ${jpeg.size} B",
                        "#2  photo.jpg · JPG · ${jpeg.size} B",
                        "#3  blob · Binary · ${unknown.size} B",
                        "#4  [4] · Binary · ${unknown.size} B",
                        "#5  notes · Txt · ${text.size} B"
                    ),
                    view.bundleItemLabelsForTest()
                )

                // 首项占位名按 PNG 内容推断：胶囊 PNG、图片卡片、保存名回退 debug-result.png
                assertEquals("PNG", view.kindTextForTest())
                assertTrue(view.imageModeForTest())
                assertEquals("debug-result.png", view.suggestedBundleFileNameForTest())

                // 已有名称无扩展名：补上推断出的扩展名
                view.selectBundleItemForTest(1)
                assertEquals("JPG", view.kindTextForTest())
                assertEquals("avatar.jpg", view.suggestedBundleFileNameForTest())

                // 已有扩展名与内容类型一致：保留原扩展名
                view.selectBundleItemForTest(2)
                assertEquals("JPG", view.kindTextForTest())
                assertEquals("photo.jpg", view.suggestedBundleFileNameForTest())

                // 无法识别的内容回退 Binary，名称保持原样
                view.selectBundleItemForTest(3)
                assertEquals("Binary", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertEquals("blob", view.suggestedBundleFileNameForTest())

                // 占位名且无法识别：回退 debug-result.bin
                view.selectBundleItemForTest(4)
                assertEquals("Binary", view.kindTextForTest())
                assertEquals("debug-result.bin", view.suggestedBundleFileNameForTest())

                // 文本条目：胶囊与保存名按文本格式推断
                view.selectBundleItemForTest(5)
                assertEquals("Txt", view.kindTextForTest())
                assertEquals("notes.txt", view.suggestedBundleFileNameForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 单值 Binary 文本按内容推断类型胶囊、摘要与建议文件名；未知内容回退 Binary。 */
    fun `test binary text and unknown content summaries`() {
        val panel = panel()
        try {
            val text = "hello".toByteArray(StandardCharsets.UTF_8)
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "byte[]",
                        kind = "binary",
                        body = "",
                        elapsedMs = 1,
                        binary = DebugBinaryResult(text, text.size.toLong())
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Txt", view.kindTextForTest())
                assertEquals("Binary result · Txt · ${text.size} B", view.binarySummaryForTest())
                assertEquals("debug-result.txt", view.suggestedBinaryFileNameForTest())
            }

            val unknown = byteArrayOf(0, 1, 2, 3)
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "byte[]",
                        kind = "binary",
                        body = "",
                        elapsedMs = 1,
                        binary = DebugBinaryResult(unknown, unknown.size.toLong())
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Binary", view.kindTextForTest())
                assertTrue(view.messageModeForTest())
                assertEquals("Binary result · ${unknown.size} B", view.binarySummaryForTest())
                assertEquals("debug-result.bin", view.suggestedBinaryFileNameForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 截断前缀与完整正文使用同一类型，避免大 XML/日志的胶囊与预览口径不一致。 */
    fun `test truncated binary text keeps detector type for kind and preview`() {
        val panel = panel()
        try {
            val xmlBytes = ("<root><payload>" + "x".repeat(5000) + "</payload></root>")
                .toByteArray(StandardCharsets.UTF_8)
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "byte[]",
                        kind = "binary",
                        body = "",
                        elapsedMs = 1,
                        binary = DebugBinaryResult(xmlBytes, xmlBytes.size.toLong())
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Xml", view.kindTextForTest())
                assertTrue("truncated XML should use the XML editor", view.xmlModeForTest())
                assertTrue(
                    "summary=${view.binarySummaryForTest()}",
                    view.binarySummaryForTest()?.startsWith("Binary result · Xml · ") == true
                )
                assertEquals("debug-result.xml", view.suggestedBinaryFileNameForTest())
            }

            val logBytes = "[INFO] started\n".repeat(500).toByteArray(StandardCharsets.UTF_8)
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    DebugCallOutcome.Success(
                        returnType = "byte[]",
                        kind = "binary",
                        body = "",
                        elapsedMs = 1,
                        binary = DebugBinaryResult(logBytes, logBytes.size.toLong())
                    )
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                assertEquals("Txt", view.kindTextForTest())
                assertFalse("log prefix must not become JSON", view.jsonModeForTest())
                assertFalse("log prefix must not become XML", view.xmlModeForTest())
                assertTrue(
                    "summary=${view.binarySummaryForTest()}",
                    view.binarySummaryForTest()?.startsWith("Binary result · Txt · ") == true
                )
                assertEquals("debug-result.txt", view.suggestedBinaryFileNameForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 保存命名：内容冲突时以探测类型为准，版本号后缀补扩展名，隐藏文件与保留名不被破坏。 */
    fun `test bundle save names handle version hidden and reserved names`() {
        val panel = panel()
        try {
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val text = "hello".toByteArray(StandardCharsets.UTF_8)
            val png = pngBytes(4, 2)
            val body = json + text + text + png
            val jsonOffset = 0
            val envOffset = json.size
            val reservedOffset = envOffset + text.size
            val photoOffset = reservedOffset + text.size
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, "report.2026", json.size.toLong(), body, jsonOffset, json.size),
                    DebugBundleItem.Binary(1, ".env", text.size.toLong(), body, envOffset, text.size),
                    DebugBundleItem.Binary(2, "CON", text.size.toLong(), body, reservedOffset, text.size),
                    DebugBundleItem.Binary(3, "photo.jpg", png.size.toLong(), body, photoOffset, png.size)
                ),
                totalBytes = body.size.toLong()
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(bundle))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                view.selectBundleItemForTest(0)
                assertEquals("Json", view.kindTextForTest())
                assertEquals("report.2026.json", view.suggestedBundleFileNameForTest())

                view.selectBundleItemForTest(1)
                assertEquals("Txt", view.kindTextForTest())
                assertEquals(".env", view.suggestedBundleFileNameForTest())

                view.selectBundleItemForTest(2)
                assertEquals("Txt", view.kindTextForTest())
                assertEquals("_CON.txt", view.suggestedBundleFileNameForTest())

                // 内容 PNG 与名称的 .jpg 冲突：保存名改用探测出的扩展名
                view.selectBundleItemForTest(3)
                assertEquals("PNG", view.kindTextForTest())
                assertEquals("photo.png", view.suggestedBundleFileNameForTest())
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 保存命名以内容类型为准：冲突后缀换成探测结果，同族后缀与自定义文本后缀保持原样。 */
    fun `test bundle save name prefers detected content type`() {
        val panel = panel()
        try {
            val png = pngBytes(4, 2)
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00)
            val ole = byteArrayOf(
                0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte()
            )
            val text = "hello".toByteArray(StandardCharsets.UTF_8)
            val unknown = byteArrayOf(0, 1, 2, 3)
            val names = listOf(
                "photo.jpg", "data.xml", "archive.docx", "legacy.doc",
                "avatar.jpeg", "image.png", "readme.md", "blob.dat"
            )
            val parts = listOf(png, json, zip, ole, jpeg, text, text, unknown)
            val body = parts.reduce { acc, bytes -> acc + bytes }
            var offset = 0
            val items = names.mapIndexed { index, name ->
                val bytes = parts[index]
                DebugBundleItem.Binary(index, name, bytes.size.toLong(), body, offset, bytes.size)
                    .also { offset += bytes.size }
            }
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    bundleOutcome(DebugResultBundle(items = items, totalBytes = body.size.toLong()))
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                val expected = listOf(
                    // 冲突：PNG / JSON 内容覆盖 .jpg / .xml
                    "photo.png", "data.json",
                    // 同族：ZIP 头无法区分 docx，OLE 复合文档保留 doc
                    "archive.docx", "legacy.doc",
                    // 别名后缀不算冲突
                    "avatar.jpeg",
                    // 普通文本覆盖二进制名称，自定义文本后缀保留
                    "image.txt", "readme.md",
                    // 无法识别的内容保留原名
                    "blob.dat"
                )
                expected.forEachIndexed { index, name ->
                    view.selectBundleItemForTest(index)
                    assertEquals(name, view.suggestedBundleFileNameForTest())
                }

                // Save All 使用同一命名规则写出文件
                val directory = Files.createTempDirectory("lucky-bundle-content-name").toFile()
                try {
                    val saved = view.saveAllBundleItemsToForTest(directory)
                    assertEquals(expected, saved.map { it.name })
                    assertTrue(png.contentEquals(saved[0].readBytes()))
                } finally {
                    directory.deleteRecursively()
                }
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 单值 Binary 保存与 Bundle 保存共用同一命名规则：同一内容得到同样的回退名。 */
    fun `test single binary and bundle saves share content first names`() {
        val panel = panel()
        try {
            val cases = listOf(
                pngBytes(4, 2) to "debug-result.png",
                """{"a":1}""".toByteArray(StandardCharsets.UTF_8) to "debug-result.json",
                byteArrayOf(0, 1, 2, 3) to "debug-result.bin"
            )
            for ((bytes, expected) in cases) {
                ApplicationManager.getApplication().invokeAndWait {
                    panel.renderOutcomeForTest(
                        DebugCallOutcome.Success(
                            returnType = "byte[]",
                            kind = "binary",
                            body = "",
                            elapsedMs = 1,
                            binary = DebugBinaryResult(bytes, bytes.size.toLong())
                        )
                    )
                }
                val bundle = DebugResultBundle(
                    items = listOf(
                        DebugBundleItem.Binary(0, "[0]", bytes.size.toLong(), bytes, 0, bytes.size)
                    ),
                    totalBytes = bytes.size.toLong()
                )
                ApplicationManager.getApplication().invokeAndWait {
                    val view = panel.resultViewForTest()
                    assertEquals(expected, view.suggestedBinaryFileNameForTest())
                    panel.renderOutcomeForTest(bundleOutcome(bundle))
                    assertEquals(expected, view.suggestedBundleFileNameForTest())

                    // Save All 与单值保存使用同一命名规则写盘
                    val directory = Files.createTempDirectory("lucky-shared-name").toFile()
                    try {
                        val saved = view.saveAllBundleItemsToForTest(directory)
                        assertEquals(listOf(expected), saved.map { it.name })
                    } finally {
                        directory.deleteRecursively()
                    }
                }
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 同族后缀例外表驱动：探测器给出粗粒度类型时保留原始后缀。 */
    fun `test save names keep compatible extension families`() {
        val panel = panel()
        try {
            val view = panel.resultViewForTest()
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)
            val tiff = byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00)
            val html = "<!DOCTYPE html><html><body>hi</body></html>"
                .toByteArray(StandardCharsets.UTF_8)
            val xhtml = "<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"></html>"
                .toByteArray(StandardCharsets.UTF_8)
            val yaml = "a: 1\nb: 2".toByteArray(StandardCharsets.UTF_8)
            val properties = "a=1\nb=2".toByteArray(StandardCharsets.UTF_8)
            val xml = "<?xml version=\"1.0\"?><root/>".toByteArray(StandardCharsets.UTF_8)
            val gz = byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00)
            val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00)
            val ole = byteArrayOf(
                0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte()
            )
            val cases = listOf(
                Triple("photo.jpeg", jpeg, "photo.jpeg"),
                Triple("photo.jpg", jpeg, "photo.jpg"),
                Triple("scan.tif", tiff, "scan.tif"),
                Triple("scan.tiff", tiff, "scan.tiff"),
                Triple("index.htm", html, "index.htm"),
                Triple("index.xhtml", html, "index.xhtml"),
                Triple("declared.xhtml", xhtml, "declared.xhtml"),
                Triple("config.yml", yaml, "config.yml"),
                Triple("config.yaml", yaml, "config.yaml"),
                Triple("app.props", properties, "app.props"),
                Triple("app.ini", properties, "app.ini"),
                Triple("app.cfg", properties, "app.cfg"),
                Triple("app.conf", properties, "app.conf"),
                Triple("app.properties", properties, "app.properties"),
                Triple("schema.xsd", xml, "schema.xsd"),
                Triple("style.xsl", xml, "style.xsl"),
                Triple("style.xslt", xml, "style.xslt"),
                Triple("feed.rss", xml, "feed.rss"),
                Triple("info.plist", xml, "info.plist"),
                Triple("icon.svg", xml, "icon.svg"),
                Triple("archive.tgz", gz, "archive.tgz"),
                Triple("archive.gz", gz, "archive.gz"),
                Triple("icon.svgz", gz, "icon.svgz"),
                Triple("report.docx", zip, "report.docx"),
                Triple("report.docm", zip, "report.docm"),
                Triple("sheet.xlsx", zip, "sheet.xlsx"),
                Triple("sheet.xlsm", zip, "sheet.xlsm"),
                Triple("slides.pptx", zip, "slides.pptx"),
                Triple("slides.pptm", zip, "slides.pptm"),
                Triple("text.odt", zip, "text.odt"),
                Triple("sheet.ods", zip, "sheet.ods"),
                Triple("slides.odp", zip, "slides.odp"),
                Triple("book.epub", zip, "book.epub"),
                Triple("lib.jar", zip, "lib.jar"),
                Triple("app.war", zip, "app.war"),
                Triple("app.apk", zip, "app.apk"),
                Triple("lib.aar", zip, "lib.aar"),
                Triple("app.ear", zip, "app.ear"),
                Triple("map.kmz", zip, "map.kmz"),
                Triple("app.ipa", zip, "app.ipa"),
                Triple("pkg.egg", zip, "pkg.egg"),
                Triple("pkg.nupkg", zip, "pkg.nupkg"),
                Triple("ext.vsix", zip, "ext.vsix"),
                Triple("pkg.whl", zip, "pkg.whl"),
                Triple("ext.xpi", zip, "ext.xpi"),
                Triple("legacy.doc", ole, "legacy.doc"),
                Triple("legacy.xls", ole, "legacy.xls"),
                Triple("legacy.ppt", ole, "legacy.ppt"),
                Triple("mail.msg", ole, "mail.msg")
            )
            cases.forEach { (name, bytes, expected) ->
                assertEquals("name=$name", expected, view.saveFileNameForTest(name, bytes))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 同族映射的 key 必须是探测器实际输出的规范扩展名，防止新增别名时写错 key。 */
    fun `test extension family keys are canonical detected extensions`() {
        val panel = panel()
        try {
            val view = panel.resultViewForTest()
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)
            val tiff = byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00)
            val html = "<!DOCTYPE html><html><body>hi</body></html>"
                .toByteArray(StandardCharsets.UTF_8)
            val yaml = "a: 1\nb: 2".toByteArray(StandardCharsets.UTF_8)
            // Markdown 样本靠围栏代码块 + 标题识别，不依赖列表项
            val markdown = "# 标题\n```java\nint a = 1;\n```".toByteArray(StandardCharsets.UTF_8)
            val properties = "a=1\nb=2".toByteArray(StandardCharsets.UTF_8)
            val xml = "<?xml version=\"1.0\"?><root/>".toByteArray(StandardCharsets.UTF_8)
            val gz = byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00)
            val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00)
            val ole = byteArrayOf(
                0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte()
            )
            val samples = linkedMapOf(
                "jpg" to jpeg,
                "tiff" to tiff,
                "html" to html,
                "yaml" to yaml,
                "md" to markdown,
                "properties" to properties,
                "xml" to xml,
                "gz" to gz,
                "zip" to zip,
                "ole" to ole
            )
            val keys = view.extensionFamilyKeysForTest()
            assertEquals(samples.keys, keys)
            keys.forEach { key ->
                assertEquals(
                    "key=$key",
                    key,
                    DebugContentTypeDetector.detect(samples.getValue(key))?.extension
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 大小写、未知内容与隐藏/保留名在内容优先命名下的边界。 */
    fun `test save names handle case unknown and hidden names`() {
        val panel = panel()
        try {
            val view = panel.resultViewForTest()
            val png = pngBytes(4, 2)
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val text = "hello".toByteArray(StandardCharsets.UTF_8)
            val unknown = byteArrayOf(0, 1, 2, 3)
            val cases = listOf(
                // 大小写冲突：保留主名，改用探测扩展名的小写形式
                Triple("PHOTO.JPG", png, "PHOTO.png"),
                Triple("DATA.XML", text, "DATA.txt"),
                // 大小写同族不冲突
                Triple("AVATAR.JPEG", jpeg, "AVATAR.JPEG"),
                // 未知内容保留原名，不补扩展名也不改后缀
                Triple("blob.jpg", unknown, "blob.jpg"),
                Triple("blob.dat", unknown, "blob.dat"),
                Triple("blob", unknown, "blob"),
                // 隐藏文件优先于内容冲突
                Triple(".env", png, ".env"),
                // 带内部点的隐藏点文件仍按带扩展名的名称参与内容冲突判定
                Triple(".config.json", json, ".config.json"),
                Triple(".config.json", png, ".config.png"),
                // Windows 保留名先加下划线，再按内容补扩展名
                Triple("CON", png, "_CON.png")
            )
            cases.forEach { (name, bytes, expected) ->
                assertEquals("name=$name", expected, view.saveFileNameForTest(name, bytes))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 普通文本与结构化文本/二进制后缀冲突时改成 .txt，自定义文本后缀保留。 */
    fun `test save names handle text content conflicts`() {
        val panel = panel()
        try {
            val view = panel.resultViewForTest()
            val text = "hello".toByteArray(StandardCharsets.UTF_8)
            val cases = listOf(
                // 结构化文本格式与普通文本冲突
                "data.json" to "data.txt",
                "data.JSON" to "data.txt",
                "config.yaml" to "config.txt",
                "config.yml" to "config.txt",
                "page.html" to "page.txt",
                "page.htm" to "page.txt",
                "index.xhtml" to "index.txt",
                "page.xml" to "page.txt",
                "schema.xsd" to "schema.txt",
                "icon.svg" to "icon.txt",
                "app.properties" to "app.txt",
                "Main.java" to "Main.txt",
                "query.sql" to "query.txt",
                // 明确二进制后缀与普通文本冲突
                "image.png" to "image.txt",
                "report.bin" to "report.txt",
                "program.elf" to "program.txt",
                "archive.docx" to "archive.txt",
                "sheet.xlsx" to "sheet.txt",
                "legacy.doc" to "legacy.txt",
                "icon.svgz" to "icon.txt",
                "pkg.whl" to "pkg.txt",
                "app.ear" to "app.txt",
                "map.kmz" to "map.txt",
                "app.ipa" to "app.txt",
                "lib.jar" to "lib.txt",
                "app.war" to "app.txt",
                "app.apk" to "app.txt",
                "lib.aar" to "lib.txt",
                "pkg.egg" to "pkg.txt",
                "pkg.nupkg" to "pkg.txt",
                "ext.vsix" to "ext.txt",
                "ext.xpi" to "ext.txt",
                // 自定义文本后缀与 properties 别名保持一致：普通文本保留原名
                "app.props" to "app.props",
                "app.ini" to "app.ini",
                "app.cfg" to "app.cfg",
                "app.conf" to "app.conf",
                "readme.md" to "readme.md",
                "app.log" to "app.log",
                "server.conf" to "server.conf",
                "notes.txt" to "notes.txt",
                "notes.text" to "notes.text",
                "blob.foo" to "blob.foo"
            )
            cases.forEach { (name, expected) ->
                assertEquals("name=$name", expected, view.saveFileNameForTest(name, text))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 多后缀备份/下载临时名先剥离临时后缀，避免重写成重复后缀。 */
    fun `test save names strip transient suffixes before rewriting`() {
        val panel = panel()
        try {
            val view = panel.resultViewForTest()
            val png = pngBytes(4, 2)
            val html = "<!DOCTYPE html><html><body>hi</body></html>"
                .toByteArray(StandardCharsets.UTF_8)
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00)
            val text = "hello".toByteArray(StandardCharsets.UTF_8)
            val unknown = byteArrayOf(0, 1, 2, 3)
            val cases = listOf(
                Triple("page.html.bak", html, "page.html"),
                Triple("page.html.BAK", html, "page.html"),
                Triple("photo.jpg.bak", png, "photo.png"),
                Triple("file.zip.crdownload", zip, "file.zip"),
                Triple("archive.zip.part", zip, "archive.zip"),
                Triple("data.json.tmp", json, "data.json"),
                Triple("notes.md.bak", text, "notes.md"),
                Triple("layers.tmp.bak", png, "layers.png"),
                Triple("blob.dat.bak", unknown, "blob.dat.bak"),
                // 纯文本冲突：先剥离临时后缀，再按内容改名
                Triple("page.html.bak", text, "page.txt"),
                Triple("image.png.tmp", text, "image.txt"),
                Triple("app.properties.bak", text, "app.txt"),
                // 隐藏备份保留原备份名，避免把配置备份直接保存成隐藏原文件
                Triple(".env.bak", text, ".env.bak"),
                Triple(".env.bak", png, ".env.bak"),
                Triple(".gitignore.bak", html, ".gitignore.bak"),
                Triple(".env.bak.tmp", text, ".env.bak.tmp"),
                // 带扩展名的隐藏点文件备份同样保留原备份名
                Triple(".config.json.bak", json, ".config.json.bak"),
                Triple(".config.json.bak", text, ".config.json.bak"),
                Triple(".config.json.bak.tmp", text, ".config.json.bak.tmp"),
                Triple(".config.json.bak.tmp", png, ".config.json.bak.tmp"),
                Triple(".config.json.tmp", text, ".config.json.tmp"),
                Triple(".config.json.tmp", png, ".config.json.tmp"),
                Triple(".env.local.bak", html, ".env.local.bak"),
                Triple(".env.local.bak", text, ".env.local.bak"),
                Triple(".env.local.tmp", png, ".env.local.tmp"),
                // 大小写不同的隐藏备份同样保护
                Triple(".ENV.BAK", text, ".ENV.BAK"),
                Triple(".CONFIG.JSON.TMP", png, ".CONFIG.JSON.TMP"),
                // 未知内容在剥离临时后缀之前直接保留原名
                Triple(".env.bak", unknown, ".env.bak"),
                // Windows 保留名先加下划线，再剥离临时后缀并按内容补扩展名
                Triple("CON.bak", text, "_CON.txt")
            )
            cases.forEach { (name, bytes, expected) ->
                assertEquals("name=$name", expected, view.saveFileNameForTest(name, bytes))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 声明格式的 YAML / Properties 单行与多行合法内容，探测降级或被抢识后仍保留格式后缀。 */
    fun `test save names keep declared yaml and properties`() {
        val panel = panel()
        try {
            val view = panel.resultViewForTest()
            val cases = listOf(
                Triple("config.yaml", "a: 1", "config.yaml"),
                Triple("config.yml", "a: 1\n", "config.yml"),
                Triple("config.yaml", "- item", "config.yaml"),
                Triple("config.yaml", "[a, b]", "config.yaml"),
                Triple("config.yaml", "# comment\na: 1\n# tail", "config.yaml"),
                Triple("config.yaml", "# only comment", "config.yaml"),
                Triple("config.yaml", "warning: disk full", "config.yaml"),
                Triple("config.yaml", "http://example.com", "config.txt"),
                Triple("config.yaml", "a:1", "config.txt"),
                Triple("config.yaml", "hello", "config.txt"),
                Triple("config.yaml", "a: 1\nhello", "config.txt"),
                Triple("config.yaml", "create: 1", "config.yaml"),
                Triple("config.yaml", "delete: true", "config.yaml"),
                Triple("config.yaml", "update: 1", "config.yaml"),
                Triple("config.yaml", "- a\n- b", "config.yaml"),
                Triple("config.yaml", "[a, b]\n[c, d]", "config.yaml"),
                Triple("config.yaml", "a:\n  b", "config.yaml"),
                Triple("config.yaml", "a: 1\n  continued", "config.yaml"),
                Triple("config.yaml", "[[a], [b]]", "config.yaml"),
                Triple("config.yaml", "[a, b] # note", "config.yaml"),
                Triple("config.yaml", "{a: 1}", "config.yaml"),
                Triple("config.yaml", "---\na: 1", "config.yaml"),
                Triple("config.YAML", "a: 1", "config.YAML"),
                Triple("config.yml", "# c\r\na: 1\r\n", "config.yml"),
                Triple("app.properties", "a=1", "app.properties"),
                Triple("app.properties", "a: 1", "app.properties"),
                Triple("app.properties", "a 1", "app.properties"),
                Triple("app.properties", "update=true", "app.properties"),
                Triple("app.properties", "select=1", "app.properties"),
                Triple("app.properties", "update = true", "app.properties"),
                Triple("app.properties", "UPDATE true", "app.properties"),
                Triple("app.properties", "class 1", "app.properties"),
                Triple("app.properties", "a: 1\nb: 2", "app.properties"),
                Triple("app.properties", "a: 1\n# c\nb: 2", "app.properties"),
                Triple("app.properties", "a 1\nb 2", "app.properties"),
                Triple("app.properties", "a=1\\\n  2", "app.properties"),
                Triple("app.properties", "a 1\\\n  2", "app.properties"),
                Triple("app.properties", "# db\na=1\n! tail", "app.properties"),
                Triple("app.properties", "warning: disk full", "app.properties"),
                Triple("app.PROPERTIES", "a=1", "app.PROPERTIES"),
                Triple("app.properties", "hello", "app.txt"),
                Triple("app.properties", "a=1\nhello", "app.txt"),
                Triple("app.properties", "a: 1\nhello", "app.txt"),
                Triple("app.properties.bak", "a=1", "app.properties")
            )
            cases.forEach { (name, content, expected) ->
                assertEquals(
                    "name=$name content=$content",
                    expected,
                    view.saveFileNameForTest(name, content.toByteArray(StandardCharsets.UTF_8))
                )
            }
            val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
            val byteCases = listOf(
                Triple(
                    "config.yaml",
                    bom + "a: 1".toByteArray(StandardCharsets.UTF_8),
                    "config.yaml"
                ),
                Triple(
                    "app.properties",
                    bom + "a=1".toByteArray(StandardCharsets.UTF_8),
                    "app.properties"
                ),
                Triple(
                    "config.yaml",
                    "   \n".toByteArray(StandardCharsets.UTF_8),
                    "config.yaml"
                ),
                Triple(
                    "app.properties",
                    "# only comment\n! tail".toByteArray(StandardCharsets.UTF_8),
                    "app.properties"
                )
            )
            byteCases.forEach { (name, bytes, expected) ->
                assertEquals("name=$name", expected, view.saveFileNameForTest(name, bytes))
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 内容优先改写出同名文件时，Save All 按 -N 去重并保留已有文件。 */
    fun `test save all deduplicates rewritten names`() {
        val panel = panel()
        try {
            val png = pngBytes(4, 2)
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val parts = listOf(png, png, json, json)
            val names = listOf("photo.jpg", "photo.png", "data.xml", "data.json")
            val body = parts.reduce { acc, bytes -> acc + bytes }
            var offset = 0
            val items = names.mapIndexed { index, name ->
                val bytes = parts[index]
                DebugBundleItem.Binary(index, name, bytes.size.toLong(), body, offset, bytes.size)
                    .also { offset += bytes.size }
            }
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    bundleOutcome(DebugResultBundle(items = items, totalBytes = body.size.toLong()))
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                val directory = Files.createTempDirectory("lucky-bundle-dedupe-rewrite").toFile()
                try {
                    File(directory, "photo.png").writeText("keep")
                    val saved = view.saveAllBundleItemsToForTest(directory)
                    assertEquals(
                        listOf("photo-1.png", "photo-2.png", "data.json", "data-1.json"),
                        saved.map { it.name }
                    )
                    assertTrue("saved[0]", png.contentEquals(saved[0].readBytes()))
                    assertTrue("saved[1]", png.contentEquals(saved[1].readBytes()))
                    assertTrue("saved[2]", json.contentEquals(saved[2].readBytes()))
                    assertTrue("saved[3]", json.contentEquals(saved[3].readBytes()))
                    assertEquals("keep", File(directory, "photo.png").readText())
                } finally {
                    directory.deleteRecursively()
                }

                // 已有大写同名文件时仍按大小写不敏感去重
                val upperDirectory = Files.createTempDirectory("lucky-bundle-dedupe-case").toFile()
                try {
                    File(upperDirectory, "PHOTO.PNG").writeText("keep")
                    val saved = view.saveAllBundleItemsToForTest(upperDirectory)
                    assertEquals(
                        listOf("photo-1.png", "photo-2.png", "data.json", "data-1.json"),
                        saved.map { it.name }
                    )
                    assertTrue("saved[0]", png.contentEquals(saved[0].readBytes()))
                    assertTrue("saved[1]", png.contentEquals(saved[1].readBytes()))
                    assertTrue("saved[2]", json.contentEquals(saved[2].readBytes()))
                    assertTrue("saved[3]", json.contentEquals(saved[3].readBytes()))
                    assertEquals("keep", File(upperDirectory, "PHOTO.PNG").readText())
                } finally {
                    upperDirectory.deleteRecursively()
                }
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Save All 保留隐藏点文件备份与声明格式 YAML/Properties 的名称，并写入对应内容。 */
    fun `test save all keeps hidden backups and declared structured names`() {
        val panel = panel()
        try {
            val png = pngBytes(4, 2)
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val yaml = "- a\n- b".toByteArray(StandardCharsets.UTF_8)
            val props = "a: 1\nb: 2".toByteArray(StandardCharsets.UTF_8)
            val parts = listOf(png, json, png, yaml, props)
            val names = listOf(
                ".env.bak",
                ".config.json.bak",
                ".config.json.bak.tmp",
                "config.yaml",
                "app.properties"
            )
            val body = parts.reduce { acc, bytes -> acc + bytes }
            var offset = 0
            val items = names.mapIndexed { index, name ->
                val bytes = parts[index]
                DebugBundleItem.Binary(index, name, bytes.size.toLong(), body, offset, bytes.size)
                    .also { offset += bytes.size }
            }
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(
                    bundleOutcome(DebugResultBundle(items = items, totalBytes = body.size.toLong()))
                )
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                val directory = Files.createTempDirectory("lucky-bundle-hidden-single-line").toFile()
                try {
                    val saved = view.saveAllBundleItemsToForTest(directory)
                    assertEquals(names, saved.map { it.name })
                    parts.forEachIndexed { index, bytes ->
                        assertTrue("saved[$index]", bytes.contentEquals(saved[index].readBytes()))
                    }
                } finally {
                    directory.deleteRecursively()
                }
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 名称无扩展名且探测出类型时，补扩展名后仍遵守文件名长度上限。 */
    fun `test bundle inferred extension respects file name limit`() {
        val panel = panel()
        try {
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val longName = "n".repeat(120)
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, longName, json.size.toLong(), json, 0, json.size)
                ),
                totalBytes = json.size.toLong()
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(bundle))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                val suggested = view.suggestedBundleFileNameForTest().orEmpty()
                assertEquals(120, suggested.length)
                assertTrue("suggested=$suggested", suggested.endsWith(".json"))

                // Save All 去重时先为 -N 预留空间，不能重新超过 120 字符。
                val directory = Files.createTempDirectory("lucky-bundle-long-name").toFile()
                try {
                    File(directory, suggested).writeText("keep")
                    val saved = view.saveAllBundleItemsToForTest(directory)
                    assertEquals(1, saved.size)
                    assertTrue(
                        "saved=${saved[0].name}",
                        saved[0].name.length <= 120 && saved[0].name.endsWith(".json")
                    )
                    assertFalse(
                        "deduplicated name must differ: ${saved[0].name}",
                        saved[0].name == suggested
                    )
                } finally {
                    directory.deleteRecursively()
                }
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** 文件名同时受字符数与 UTF-8 字节数限制，扩展名保持完整。 */
    fun `test bundle inferred extension respects utf8 byte limit`() {
        val panel = panel()
        try {
            val json = """{"a":1}""".toByteArray(StandardCharsets.UTF_8)
            val longName = "中".repeat(120)
            val bundle = DebugResultBundle(
                items = listOf(
                    DebugBundleItem.Binary(0, longName, json.size.toLong(), json, 0, json.size)
                ),
                totalBytes = json.size.toLong()
            )
            ApplicationManager.getApplication().invokeAndWait {
                panel.renderOutcomeForTest(bundleOutcome(bundle))
            }
            ApplicationManager.getApplication().invokeAndWait {
                val view = panel.resultViewForTest()
                val suggested = view.suggestedBundleFileNameForTest().orEmpty()
                assertTrue(suggested.endsWith(".json"))
                assertTrue(suggested.length <= 120)
                assertTrue(
                    "utf8 bytes=${suggested.toByteArray(StandardCharsets.UTF_8).size}",
                    suggested.toByteArray(StandardCharsets.UTF_8).size <= 200
                )
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    private fun bundleOutcome(bundle: DebugResultBundle): DebugCallOutcome.Success =
        DebugCallOutcome.Success(
            returnType = "java.util.List<byte[]>",
            kind = "bundle",
            body = "",
            elapsedMs = 1,
            bundle = bundle
        )

    private fun pngBytes(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }

    private fun parameter(
        name: String,
        typeName: String,
        kind: DebugParameterKind,
        unsupportedReason: String? = null,
        description: String? = null,
        fields: List<DebugParameter> = emptyList(),
        element: DebugParameter? = null,
        jsonCreatable: Boolean = true,
        validationRules: List<DebugValidationRule> = emptyList()
    ): DebugParameter = DebugParameter(
        index = 0,
        name = name,
        typeName = typeName,
        kind = kind,
        unsupportedReason = unsupportedReason,
        description = description,
        fields = fields,
        element = element,
        jsonCreatable = jsonCreatable,
        validationRules = validationRules
    )

    /**
     * Windows 的 JTextPane 会把插入的 `\n` 规范成 `\r\n`；
     * 日志断言只比较逻辑行，避免平台差异导致误报。
     */
    private fun String.normalizedNewlines(): String = replace("\r\n", "\n")
}
