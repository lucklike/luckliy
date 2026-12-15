package com.luckyframework.idea.debug.entity

import com.luckyframework.idea.debug.ui.DebugDataFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 弹窗数据预览内容生成：
 *
 * - JSON 保持美化后的 JSON；
 * - XML/YAML/Properties 由 JSON 树转换为对应格式，保持原始数据格式展示；
 * - 超过长度上限时截断并回退为 JSON。
 */
class EntityPreviewContentTest {

    @Test
    fun `json preview keeps formatted json`() {
        val preview = EntityPreviewContent.dataPreview(sampleRoot(), DebugDataFormat.JSON, 10_000)
        assertEquals(DebugDataFormat.JSON, preview.format)
        assertTrue(preview.text.contains("\"user\": {"))
        assertTrue(preview.text.contains("\"name\": \"alice\""))
    }

    @Test
    fun `xml yaml and properties previews convert from json tree`() {
        val xml = EntityPreviewContent.dataPreview(sampleRoot(), DebugDataFormat.XML, 10_000)
        assertEquals(DebugDataFormat.XML, xml.format)
        assertTrue(xml.text.contains("<result>"))
        assertTrue(xml.text.contains("<name>alice</name>"))
        assertTrue(xml.text.contains("<tags>a</tags>"))

        val yaml = EntityPreviewContent.dataPreview(sampleRoot(), DebugDataFormat.YAML, 10_000)
        assertEquals(DebugDataFormat.YAML, yaml.format)
        assertTrue(yaml.text.contains("user:"))
        assertTrue(yaml.text.contains("name: \"alice\""))

        val properties = EntityPreviewContent.dataPreview(sampleRoot(), DebugDataFormat.PROPERTIES, 10_000)
        assertEquals(DebugDataFormat.PROPERTIES, properties.format)
        assertTrue(properties.text.contains("user.name=alice"))
        assertTrue(properties.text.contains("tags[0]=a"))
    }

    @Test
    fun `oversized preview is truncated and falls back to json`() {
        val preview = EntityPreviewContent.dataPreview(sampleRoot(), DebugDataFormat.XML, 10)
        assertEquals(DebugDataFormat.JSON, preview.format)
        assertTrue(preview.text.endsWith("\n... (preview truncated)"))
        assertEquals(10 + "\n... (preview truncated)".length, preview.text.length)
        assertFalse(preview.text.contains("<result>"))
    }

    private fun sampleRoot() = EntityDataParser.parse(
        """{"user":{"name":"alice","age":20},"tags":["a","b"]}""",
        DebugDataFormat.JSON
    )!!
}
