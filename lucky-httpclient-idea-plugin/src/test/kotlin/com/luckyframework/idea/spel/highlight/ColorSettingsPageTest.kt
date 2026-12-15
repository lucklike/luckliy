package com.luckyframework.idea.spel.highlight

import com.intellij.application.options.colors.highlighting.HighlightData
import com.intellij.application.options.colors.highlighting.HighlightsExtractor
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 8.1 颜色设置页描述符与示例代码。
 */
class ColorSettingsPageTest : BasePlatformTestCase() {

    fun testDescriptorsAndDemoText() {
        val page = SpelColorSettingsPage()

        assertEquals(18, page.attributeDescriptors.size)
        assertTrue(page.displayName.isNotBlank())
        assertTrue(page.demoText.isNotBlank())
        assertTrue(page.demoText.contains("#{"))
        assertTrue(page.demoText.contains("\${"))
        assertNotNull(page.highlighter)
        assertTrue(page.colorDescriptors.isEmpty())
    }

    fun testHighlightTagsCoverAllDescriptors() {
        val page = SpelColorSettingsPage()
        val tags = page.additionalHighlightingTagToDescriptorMap
        assertNotNull(tags)
        val descriptorKeys = page.attributeDescriptors.map { it.key }.toSet()
        assertEquals(18, descriptorKeys.size)
        assertTrue(tags!!.values.containsAll(descriptorKeys))

        val highlights = ArrayList<HighlightData>()
        val visibleText = HighlightsExtractor(tags).extractHighlights(page.demoText, highlights)
        val highlightedKeys = highlights.map { it.highlightKey }.toSet()
        assertTrue("未覆盖的文本属性: ${descriptorKeys - highlightedKeys}", highlightedKeys.containsAll(descriptorKeys))
        assertTrue(visibleText.contains("#{"))
        assertTrue(visibleText.contains("\${"))
        assertTrue(visibleText.contains("@Get("))
    }

    fun testHttpUrlAndSingleQuotedStringAreHighlighted() {
        val page = SpelColorSettingsPage()
        val tags = page.additionalHighlightingTagToDescriptorMap!!
        assertEquals(DefaultLanguageHighlighterColors.STRING, tags["jstring"])
        assertEquals(SpelTextAttributes.STRING, tags["string"])

        val highlights = ArrayList<HighlightData>()
        val visibleText = HighlightsExtractor(tags).extractHighlights(page.demoText, highlights)
        val keysByText = highlights.associate { highlight ->
            visibleText.substring(highlight.startOffset, highlight.endOffset) to highlight.highlightKey
        }
        // Java 字符串里的 http:// 与 SpEL 单引号字符串都要按字符串配色显示
        assertEquals(DefaultLanguageHighlighterColors.STRING, keysByText["\"http://"])
        assertEquals(SpelTextAttributes.STRING, keysByText["'abc'"])
    }

    fun testEveryVisibleCharacterIsHighlighted() {
        val page = SpelColorSettingsPage()
        val tags = page.additionalHighlightingTagToDescriptorMap!!
        val highlights = ArrayList<HighlightData>()
        val visibleText = HighlightsExtractor(tags).extractHighlights(page.demoText, highlights)
        highlights.sortBy { it.startOffset }

        var coveredUntil = 0
        for (highlight in highlights) {
            assertTrue(
                "示例文本标签不能嵌套或重叠: ${visibleText.substring(highlight.startOffset, highlight.endOffset)}",
                highlight.startOffset >= coveredUntil
            )
            coveredUntil = highlight.endOffset
        }
        val covered = BooleanArray(visibleText.length)
        for (highlight in highlights) {
            for (index in highlight.startOffset until highlight.endOffset) {
                covered[index] = true
            }
        }
        val uncovered = visibleText.indices
            .filter { !visibleText[it].isWhitespace() && !covered[it] }
            .map { visibleText[it] }
        assertTrue("示例代码存在未高亮字符: $uncovered", uncovered.isEmpty())
    }

    fun testDemoTextIsEnglishOnly() {
        val demoText = SpelColorSettingsPage().demoText
        val cjk = demoText.filter {
            it.code in 0x4E00..0x9FFF || it.code in 0x3000..0x303F || it.code in 0xFF00..0xFFEF
        }
        assertTrue("示例代码不应包含中文字符: $cjk", cjk.isEmpty())
    }
}
