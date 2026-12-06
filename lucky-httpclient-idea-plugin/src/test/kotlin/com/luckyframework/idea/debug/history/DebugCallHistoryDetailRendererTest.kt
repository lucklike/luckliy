package com.luckyframework.idea.debug.history

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 详情顶部信息：方法名、状态、请求、模块与提示，以及 HTML 转义。
 */
class DebugCallHistoryDetailRendererTest : BasePlatformTestCase() {

    fun testHeaderShowsMetadataAndEscapesContent() {
        val html = DebugCallHistoryDetailRenderer.headerHtml(record())

        assertTrue(html.contains("demo.Api#call"))
        assertTrue(html.contains("SUCCESS"))
        assertTrue(html.contains("POST"))
        assertTrue(html.contains("/api/users"))
        assertTrue(html.contains("Module: demo&lt;module&gt;"))
        assertTrue(html.contains("Double-click the record"))
    }

    fun testHeaderShowsTagChipBeforeMethodName() {
        val html = DebugCallHistoryDetailRenderer.headerHtml(
            record().copy(tag = DebugCallTag("needs <review>", "#2F6FBE"))
        )

        assertTrue(html.contains("needs &lt;review&gt;"))
        assertTrue(html.contains("background-color:#2F6FBE"))
        // 标记胶囊在方法名之前，与列表 Method 列的展示顺序一致
        assertTrue(html.indexOf("needs &lt;review&gt;") < html.indexOf("demo.Api#call"))
    }

    fun testHeaderShowsFullRequestUrlFromBaseUrl() {
        val html = DebugCallHistoryDetailRenderer.headerHtml(
            record().copy(baseUrl = "https://openapi.youdo.com")
        )

        // baseUrl + 方法 path 拼成完整地址，而不是只有 /api/users
        assertTrue(html.contains("https://openapi.youdo.com/api/users"))
    }

    fun testHeaderFallsBackToPathWithoutBaseUrl() {
        val html = DebugCallHistoryDetailRenderer.headerHtml(record())

        assertTrue(html.contains("/api/users"))
        assertFalse(html.contains("https://openapi.youdo.com"))
    }

    fun testHeaderOmitsTagWhenAbsent() {
        val html = DebugCallHistoryDetailRenderer.headerHtml(record())

        assertTrue(html.indexOf("demo.Api#call") >= 0)
    }

    fun testHeaderUsesBlendedColorForGradientTag() {
        val html = DebugCallHistoryDetailRenderer.headerHtml(
            record().copy(tag = DebugCallTag("gradient", "#000000", "#FFFFFF"))
        )

        // Swing HTML 不支持渐变，详情用两端混合色近似整体观感
        assertTrue(html.contains("background-color:#7F7F7F"))
    }

    fun testEmptyDetailShowsHint() {
        val html = DebugCallHistoryDetailRenderer.emptyHtml()

        assertTrue(html.contains("Select a call to inspect its arguments and result."))
    }

    private fun record(): DebugCallRecord = DebugCallRecord(
        id = 1,
        timestampMillis = 1_700_000_000_000,
        moduleName = "demo<module>",
        className = "demo.Api",
        methodName = "call",
        parameterTypes = emptyList(),
        httpMethod = "POST",
        requestPath = "/api/users",
        argumentsText = """{"name":"<lucky>"}""",
        scriptSource = "return result;",
        success = true,
        status = "SUCCESS",
        elapsedMs = 140,
        returnType = "java.lang.String",
        resultKind = "json",
        resultText = """{"ok":true}""",
        truncated = false
    )
}
