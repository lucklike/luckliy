package com.luckyframework.idea.debug.history

import com.intellij.diff.comparison.ComparisonManager
import com.intellij.diff.comparison.ComparisonPolicy
import com.intellij.diff.comparison.DiffTooBigException
import com.intellij.diff.fragments.DiffFragment
import com.intellij.diff.fragments.LineFragment
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.EmptyProgressIndicator

/**
 * 对比页多列文本的差异计算。
 *
 * 以第一列为基线，其余各列逐一与基线比较：行级比较定位不同的行块，同一行
 * 内的修改再做词级比较，得到可直接映射到编辑器文本的字符区间。两侧各自的
 * 区间交给只读编辑器用琥珀色底标出；整行插入/删除或行数不等的修改块直接标
 * 整块。文本超出平台比较上限时退化为「去掉公共前后缀后的整段」。
 */
internal object DebugCallHistoryDiff {

    /**
     * 返回每一列的差异区间（按列顺序），区间坐标对应各列自己的文本。
     *
     * 少于两列或文本完全相同时不产生区间。
     */
    fun ranges(texts: List<String>): List<List<IntRange>> {
        if (texts.size < 2) {
            return List(texts.size) { emptyList() }
        }
        val manager = ComparisonManager.getInstance()
        val collected = MutableList(texts.size) { mutableListOf<IntRange>() }
        val reference = texts.first()
        for (index in 1 until texts.size) {
            if (texts[index] == reference) {
                continue
            }
            val (referenceRanges, columnRanges) = compare(manager, reference, texts[index])
            collected[0].addAll(referenceRanges)
            collected[index].addAll(columnRanges)
        }
        return collected.map(::mergeRanges)
    }

    private fun compare(
        manager: ComparisonManager,
        first: String,
        second: String
    ): Pair<List<IntRange>, List<IntRange>> {
        if (first.length > MAX_DIFF_LENGTH || second.length > MAX_DIFF_LENGTH) {
            return coarse(first, second)
        }
        val blocks = try {
            manager.compareLines(first, second, ComparisonPolicy.DEFAULT, INDICATOR)
        } catch (e: DiffTooBigException) {
            return coarse(first, second)
        } catch (e: Exception) {
            LOG.warn("Unable to compare history fragments", e)
            return emptyList<IntRange>() to emptyList()
        }

        val firstRanges = mutableListOf<IntRange>()
        val secondRanges = mutableListOf<IntRange>()
        blocks.forEach { block ->
            val refined = refine(manager, first, second, block)
            if (refined != null) {
                firstRanges += refined.first
                secondRanges += refined.second
            } else {
                if (block.endOffset1 > block.startOffset1) {
                    firstRanges += block.startOffset1 until block.endOffset1
                }
                if (block.endOffset2 > block.startOffset2) {
                    secondRanges += block.startOffset2 until block.endOffset2
                }
            }
        }
        // 词级碎片过多时退回整块高亮，避免上千个高亮器拖慢编辑器
        if (firstRanges.size + secondRanges.size > MAX_RANGES) {
            return blockRanges(blocks)
        }
        return firstRanges to secondRanges
    }

    /**
     * 同一行内的修改做词级细化；行数不等或跨度太大时返回 null，由调用方整块标记。
     */
    private fun refine(
        manager: ComparisonManager,
        first: String,
        second: String,
        block: LineFragment
    ): Pair<List<IntRange>, List<IntRange>>? {
        if (block.endLine1 - block.startLine1 != 1 || block.endLine2 - block.startLine2 != 1) {
            return null
        }
        val firstSpan = block.endOffset1 - block.startOffset1
        val secondSpan = block.endOffset2 - block.startOffset2
        if (firstSpan <= 0 || secondSpan <= 0 ||
            firstSpan > MAX_REFINE_SPAN || secondSpan > MAX_REFINE_SPAN
        ) {
            return null
        }
        val words = try {
            manager.compareWords(
                first.subSequence(block.startOffset1, block.endOffset1),
                second.subSequence(block.startOffset2, block.endOffset2),
                ComparisonPolicy.DEFAULT,
                INDICATOR
            )
        } catch (e: Exception) {
            return null
        }
        val firstRanges = words.mapNotNull { fragment ->
            shiftedRange(fragment, block.startOffset1, firstSide = true)
        }
        val secondRanges = words.mapNotNull { fragment ->
            shiftedRange(fragment, block.startOffset2, firstSide = false)
        }
        // 纯空白差异可能细化不出任何片段：退回整块，保证差异可见
        if (firstRanges.isEmpty() && secondRanges.isEmpty()) {
            return null
        }
        return firstRanges to secondRanges
    }

    /** 把相对子串的词级片段偏移平移回整段文本。 */
    private fun shiftedRange(fragment: DiffFragment, base: Int, firstSide: Boolean): IntRange? {
        val start = if (firstSide) fragment.startOffset1 else fragment.startOffset2
        val end = if (firstSide) fragment.endOffset1 else fragment.endOffset2
        return if (end > start) (base + start) until (base + end) else null
    }

    /** 每个修改块整块标记，用于词级碎片过多或无法细化的兜底。 */
    private fun blockRanges(blocks: List<LineFragment>): Pair<List<IntRange>, List<IntRange>> {
        val firstRanges = blocks.mapNotNull { block ->
            if (block.endOffset1 > block.startOffset1) {
                block.startOffset1 until block.endOffset1
            } else {
                null
            }
        }
        val secondRanges = blocks.mapNotNull { block ->
            if (block.endOffset2 > block.startOffset2) {
                block.startOffset2 until block.endOffset2
            } else {
                null
            }
        }
        return firstRanges to secondRanges
    }

    /**
     * 平台拒绝比较超大文本时的退化：只去掉公共前后缀，中间整段视为差异。
     */
    private fun coarse(first: String, second: String): Pair<List<IntRange>, List<IntRange>> {
        val prefix = commonPrefix(first, second)
        val suffix = commonSuffix(first, second, prefix)
        val firstEnd = first.length - suffix
        val secondEnd = second.length - suffix
        val firstRanges =
            if (firstEnd > prefix) listOf(prefix until firstEnd) else emptyList()
        val secondRanges =
            if (secondEnd > prefix) listOf(prefix until secondEnd) else emptyList()
        return firstRanges to secondRanges
    }

    private fun commonPrefix(first: String, second: String): Int {
        val max = minOf(first.length, second.length)
        var count = 0
        while (count < max && first[count] == second[count]) {
            count++
        }
        return count
    }

    private fun commonSuffix(first: String, second: String, prefix: Int): Int {
        val max = minOf(first.length, second.length) - prefix
        var count = 0
        while (count < max &&
            first[first.length - 1 - count] == second[second.length - 1 - count]
        ) {
            count++
        }
        return count
    }

    /** 合并重叠或相邻的区间，减少高亮器数量。 */
    private fun mergeRanges(ranges: List<IntRange>): List<IntRange> {
        if (ranges.size < 2) {
            return ranges
        }
        val merged = mutableListOf<IntRange>()
        ranges.sortedBy { it.first }.forEach { range ->
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.last + 1) {
                if (range.last > last.last) {
                    merged[merged.size - 1] = last.first..range.last
                }
            } else {
                merged += range
            }
        }
        return merged
    }

    private val LOG = Logger.getInstance(DebugCallHistoryDiff::class.java)

    /** 平台接口要求非空的进度指示器；内存中的短文本比较不需要取消能力。 */
    private val INDICATOR = EmptyProgressIndicator()

    /** 超过这个长度的文本不做精确比较，直接走公共前后缀退化。 */
    private const val MAX_DIFF_LENGTH = 200_000

    /** 词级细化允许的单行最大字符数；更长的行整行标记。 */
    private const val MAX_REFINE_SPAN = 8_192

    /** 单对文本允许的最大差异区间数，超出后整块标记。 */
    private const val MAX_RANGES = 800
}
