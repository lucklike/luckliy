package com.luckyframework.idea.debug.ui

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.JBSplitter
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.invoke.DebugCallOutcome
import com.luckyframework.idea.debug.invoke.DebugJsonDocumentation
import com.luckyframework.idea.debug.invoke.DebugJsonDocumentationTargetProvider
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.protocol.DebugErrorCode
import com.luckyframework.idea.spel.settings.LuckyHttpClientSettings
import java.awt.BorderLayout
import java.awt.Color
import java.io.File
import java.util.Base64

class DebugNavigatorPanelTest : BasePlatformTestCase() {

    private var originalSettings: LuckyHttpClientSettings.State? = null

    override fun setUp() {
        super.setUp()
        val settings = LuckyHttpClientSettings.getInstance()
        originalSettings = settings.getState().copy()
        settings.loadState(LuckyHttpClientSettings.State())
    }

    override fun tearDown() {
        try {
            originalSettings?.let { LuckyHttpClientSettings.getInstance().loadState(it) }
        } finally {
            super.tearDown()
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
                    "Copy JSON",
                    "Insert File Path",
                    "Insert File as Base64",
                    "Wrap Lines",
                    "Reset JSON"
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

    fun `test start hint is one line and starts plus runs the method`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertTrue("start hint should be laid out in one row", panel.startHintSingleRowForTest())
            assertEquals(
                "Container is not running. Click ▶ to start it and run this method.",
                panel.startHintTextForTest()
            )
            assertEquals(
                "the hint icon should start the container and run the method",
                "Start the container and run this method",
                panel.startHintButtonTooltipForTest()
            )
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

            // 二进制结果按 Base64 头部魔数区分图片与普通字节
            render("bytes", "Base64 长度：8\n\niVBORw0KGgo")
            assertKind("Image")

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
                    listOf("Auto (Html)", "Json", "Xml", "Html", "Txt"),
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
                // 箭头按钮能被找到，间隙收紧才会生效
                assertTrue("下拉箭头按钮应存在", view.kindArrowButtonCountForTest() > 0)
                assertTrue(
                    "箭头按钮宽度应不大于图标宽度",
                    view.kindArrowButtonWidthForTest() <= view.kindIconForTest()!!.iconWidth
                )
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
            // 接口签名写了 String，实际返回 JSON：自动识别只能给出纯文本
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
                assertEquals("Txt", view.kindTextForTest())
                assertFalse("string body should start as plain text", view.jsonModeForTest())
                assertFalse("plain text has no SpEL entry", view.expressionToggleVisibleForTest())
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

                // 回到 Auto：重新按返回值类型与正文识别
                view.selectKindForTest(null)
                assertEquals("Txt", view.kindTextForTest())
                assertFalse(view.jsonModeForTest())
                assertFalse(view.expressionToggleVisibleForTest())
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

    fun `test more menu hosts argument switches`() {
        val panel = panel(parameter("token", "java.lang.String", DebugParameterKind.STRING))
        try {
            assertEquals(
                listOf("Show method path", "JSON arguments", "Web server"),
                panel.moreOptionsForTest()
            )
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

    private fun parameter(
        name: String,
        typeName: String,
        kind: DebugParameterKind,
        unsupportedReason: String? = null,
        description: String? = null,
        fields: List<DebugParameter> = emptyList(),
        element: DebugParameter? = null
    ): DebugParameter = DebugParameter(
        index = 0,
        name = name,
        typeName = typeName,
        kind = kind,
        unsupportedReason = unsupportedReason,
        description = description,
        fields = fields,
        element = element
    )

    /**
     * Windows 的 JTextPane 会把插入的 `\n` 规范成 `\r\n`；
     * 日志断言只比较逻辑行，避免平台差异导致误报。
     */
    private fun String.normalizedNewlines(): String = replace("\r\n", "\n")
}
