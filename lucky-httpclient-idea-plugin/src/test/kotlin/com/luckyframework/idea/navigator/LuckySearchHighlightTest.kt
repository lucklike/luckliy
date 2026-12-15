package com.luckyframework.idea.navigator

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * 侧边栏搜索高亮：命中区间的切分规则。
 */
class LuckySearchHighlightTest : BasePlatformTestCase() {

    fun testMatchesIgnoreCase() {
        assertEquals(listOf(3 until 7), LuckySearchHighlight.rangesOf("StdHttpClient", "http"))
    }

    fun testMatchesAllOccurrences() {
        assertEquals(
            listOf(0 until 2, 6 until 8),
            LuckySearchHighlight.rangesOf("ab-cd-ab", "AB")
        )
    }

    fun testBlankQueryMatchesNothing() {
        assertTrue(LuckySearchHighlight.rangesOf("DemoClient", "  ").isEmpty())
    }

    fun testNoMatchReturnsEmpty() {
        assertTrue(LuckySearchHighlight.rangesOf("DemoClient", "xyz").isEmpty())
    }

    /** 每个区间的长度等于搜索词长度，渲染端据此直接截取原文。 */
    fun testRangesPointAtQueryLength() {
        val ranges = LuckySearchHighlight.rangesOf("getUserById", "user")
        assertEquals(listOf(3 until 7), ranges)
        ranges.forEach { assertEquals(4, it.last - it.first + 1) }
    }

    /** 多级搜索：每个条件各自命中的片段都高亮。 */
    fun testMultipleQueriesHighlightEveryMatch() {
        assertEquals(
            listOf(0 until 3, 7 until 11),
            LuckySearchHighlight.rangesOf("getUserById", listOf("get", "BYID"))
        )
    }

    /** 多个条件的命中区间相邻或重叠时合并为一段，命中片段只高亮一次。 */
    fun testOverlappingAndAdjacentRangesAreMerged() {
        // "get" 与 "User" 相邻，合并成一段
        assertEquals(
            listOf(0 until 7),
            LuckySearchHighlight.rangesOf("getUserById", listOf("get", "user"))
        )
        // 重叠区间合并为并集
        assertEquals(
            listOf(2 until 6),
            LuckySearchHighlight.rangesOf("abcdef", listOf("cde", "def"))
        )
        // 空白条件忽略
        assertEquals(
            listOf(3 until 7),
            LuckySearchHighlight.rangesOf("getUserById", listOf(" ", "user"))
        )
        assertTrue(LuckySearchHighlight.rangesOf("getUserById", emptyList()).isEmpty())
    }
}
