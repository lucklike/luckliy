package com.luckyframework.idea.debug

/**
 * 耗时展示：按量级自动切换单位，避免列表里堆满四位毫秒数难以快速比较。
 *
 * - 不足 1 秒用毫秒（`1 ms`、`938 ms`）；
 * - 1 分钟以内用秒并保留一位小数（`2 s`、`3.4 s`）；
 * - 1 分钟及以上用分秒（`1 m 5 s`）。
 *
 * 历史记录与执行结果共用同一套规则，同一耗时在两处不会出现不同单位。
 */
object DebugElapsedFormat {

    fun format(elapsedMs: Long): String = when {
        elapsedMs < 1_000L -> "$elapsedMs ms"
        elapsedMs < 60_000L -> formatSeconds(elapsedMs)
        else -> "${elapsedMs / 60_000L} m ${elapsedMs / 1_000L % 60} s"
    }

    /** 四舍五入到 0.1 秒；恰好整秒时省略小数，如 `2 s` 而不是 `2.0 s`。 */
    private fun formatSeconds(elapsedMs: Long): String {
        val tenths = (elapsedMs + 50L) / 100L
        return if (tenths % 10L == 0L) "${tenths / 10L} s" else "${tenths / 10L}.${tenths % 10L} s"
    }
}
