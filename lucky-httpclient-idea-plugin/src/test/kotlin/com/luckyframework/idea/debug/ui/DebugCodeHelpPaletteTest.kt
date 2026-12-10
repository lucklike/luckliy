package com.luckyframework.idea.debug.ui

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.ColorUtil
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.invoke.DebugParameter
import com.luckyframework.idea.debug.invoke.DebugParameterKind
import java.awt.GraphicsEnvironment
import javax.swing.JEditorPane

/**
 * 帮助页代码块的配色必须跟随 IDE 当前方案：深色主题下关键字、字符串、
 * 注释、数字与注解仍然保持与代码编辑器一致的对比度。
 */
class DebugCodeHelpPaletteTest : BasePlatformTestCase() {

    fun testPaletteFollowsEditorColorScheme() {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val palette = CodePalette.current()

        assertEquals("#" + ColorUtil.toHex(scheme.defaultForeground), palette.foreground)
        assertPaletteColor(palette.keyword, DefaultLanguageHighlighterColors.KEYWORD)
        assertPaletteColor(palette.string, DefaultLanguageHighlighterColors.STRING)
        assertPaletteColor(palette.comment, DefaultLanguageHighlighterColors.LINE_COMMENT)
        assertPaletteColor(palette.number, DefaultLanguageHighlighterColors.NUMBER)
        assertPaletteColor(palette.annotation, DefaultLanguageHighlighterColors.METADATA)
    }

    /**
     * 弹窗实时刷新依赖这一点：切换方案后重新调用正文生成器，高亮颜色跟着换。
     */
    fun testRenderedHelpUsesNewSchemeColors() {
        val manager = EditorColorsManager.getInstance()
        val original = manager.globalScheme
        val target = manager.allSchemes.firstOrNull {
            it.name != original.name && keywordColor(it) != keywordColor(original)
        }
        assertNotNull("No alternative scheme with a distinct keyword color", target)
        try {
            manager.setGlobalScheme(target!!)
            val expected = keywordColor(target)
            assertNotNull("No keyword color in ${target.name}", expected)
            val body = DebugCodeHelp.argumentBody(parameter())
            assertTrue(body, body.contains("color=\"$expected\""))
        } finally {
            manager.setGlobalScheme(original)
        }
    }

    /**
     * 已打开的弹窗要跟着配色方案实时刷新：订阅真实方案事件后正文立即换色。
     */
    fun testSchemeChangeRefreshesOpenPane() {
        val pane = JEditorPane("text/html", "")
        val scroll = JBScrollPane(pane)
        val disposable = DebugCodeHelp.bindThemeRefresh(pane, scroll, { true }) {
            DebugCodeHelp.argumentBody(parameter())
        }
        try {
            val manager = EditorColorsManager.getInstance()
            val original = manager.globalScheme
            val target = manager.allSchemes.firstOrNull {
                it.name != original.name && keywordColor(it) != keywordColor(original)
            }
            assertNotNull("No alternative scheme with a distinct keyword color", target)
            try {
                manager.setGlobalScheme(target!!)
                UIUtil.dispatchAllInvocationEvents()
                val expected = keywordColor(target)
                assertNotNull("No keyword color in ${target.name}", expected)
                assertTrue(pane.text, pane.text.contains("color=\"$expected\""))
            } finally {
                manager.setGlobalScheme(original)
            }
        } finally {
            Disposer.dispose(disposable)
        }
    }

    fun testMonoFontMatchesEditorOrFallback() {
        val editorFont = EditorColorsManager.getInstance().globalScheme.editorFontName
        val installed = GraphicsEnvironment.getLocalGraphicsEnvironment()
            .availableFontFamilyNames
            .any { it.equals(editorFont, ignoreCase = true) }

        // 编辑器字体没安装时必须回退到逻辑等宽字体，否则代码块会变成比例字体
        assertEquals(if (installed) editorFont else "Monospaced", DebugCodeHighlighter.monoFontFamily())
    }

    private fun assertPaletteColor(actual: String, key: TextAttributesKey) {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val expected = scheme.getAttributes(key)?.foregroundColor
        assertNotNull("No color for $key in ${scheme.name}", expected)
        assertEquals("#" + ColorUtil.toHex(expected!!), actual)
    }

    private fun keywordColor(scheme: EditorColorsScheme): String? =
        scheme.getAttributes(DefaultLanguageHighlighterColors.KEYWORD)?.foregroundColor
            ?.let { "#" + ColorUtil.toHex(it) }

    private fun parameter(): DebugParameter = DebugParameter(
        index = 0,
        name = "listener",
        typeName = "com.example.EventListener",
        kind = DebugParameterKind.CODE,
        genericTypeName = "com.example.EventListener<java.lang.String>"
    )
}
