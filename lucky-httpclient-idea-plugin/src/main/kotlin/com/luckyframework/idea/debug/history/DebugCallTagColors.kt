package com.luckyframework.idea.debug.history

import java.awt.Color

/**
 * 历史标记胶囊的配色规则。
 *
 * 预设调色板都是中深色，白字有足够对比度；解析失败（旧数据、手改配置）
 * 时回退到默认色，保证渲染不中断。前景色按底色亮度自动选黑/白，
 * 避免用户配置出浅色胶囊时白字看不清。
 */
internal object DebugCallTagColors {

    /**
     * 对话框可选的颜色；顺序即色块排列顺序。
     *
     * 共三行：常用色、深色变体与补充色；全部为中深色，保证胶囊文字
     * 对比度（浅色由 [foregroundFor] 自动改用黑字）。
     */
    val PALETTE: List<String> = listOf(
        // 第一行：常用色
        "#D1453B", // 红
        "#E07B00", // 橙
        "#B8860B", // 金
        "#A67C00", // 黄
        "#2C8A46", // 绿
        "#0E8A8A", // 青
        "#2F6FBE", // 蓝
        "#7150A8", // 紫
        "#B3478A", // 品红
        "#6E7681", // 灰
        // 第二行：深色变体
        "#A3302B", // 深红
        "#8B5E3C", // 棕
        "#E65100", // 亮橙
        "#6B7A1E", // 橄榄
        "#4C9A2A", // 亮绿
        "#00796B", // 深青
        "#1976D2", // 天蓝
        "#3F51B5", // 靛蓝
        "#5E35B1", // 深紫
        "#455A64", // 蓝灰
        // 第三行：补充色
        "#C2185B", // 玫红
        "#7B1FA2", // 洋紫
        "#0097A7", // 青蓝
        "#388E3C", // 深绿
        "#D84315", // 砖红
        "#303F9F", // 深靛
        "#827717", // 暗黄绿
        "#5D4037", // 深棕
        "#00695C", // 墨绿
        "#37474F"  // 深蓝灰
    )

    /** 调色板每行颜色数；对话框按它排成三行。 */
    const val COLUMNS = 10

    /** 新建标记默认选中的颜色（蓝色，与调试页主色一致）。 */
    const val DEFAULT = "#2F6FBE"

    /** 解析 `#RRGGBB` / `#AARRGGBB`；非法值回退到 [DEFAULT]。 */
    fun parse(hex: String): Color =
        runCatching { Color.decode(hex.ifBlank { DEFAULT }) }.getOrElse { Color.decode(DEFAULT) }

    /** 颜色转 `#RRGGBB`，用于持久化与 HTML 渲染。 */
    fun hex(color: Color): String = String.format("#%06X", color.rgb and 0xFFFFFF)

    /** 胶囊文字颜色：深色底用白字，浅色底用黑字。 */
    fun foregroundFor(background: Color): Color =
        if (luminance(background) > 0.45) Color.BLACK else Color.WHITE

    /** 渐变胶囊的文字颜色：按两端混合色的亮度选择，兼顾渐变整体对比度。 */
    fun foregroundFor(start: Color, end: Color?): Color =
        if (end == null) foregroundFor(start) else foregroundFor(blend(start, end))

    /** 两色中点混合；用于渐变文字色与不支持渐变的 HTML 展示。 */
    fun blend(start: Color, end: Color): Color = Color(
        (start.red + end.red) / 2,
        (start.green + end.green) / 2,
        (start.blue + end.blue) / 2
    )

    /** 初始色是否可直接用作 `#RRGGBB`；不合法时调用方回退默认色。 */
    fun isValid(hex: String): Boolean =
        runCatching { Color.decode(hex.ifBlank { "?" }) }.isSuccess

    /** 规范化为大写 `#RRGGBB`；非法值回退 [DEFAULT]。 */
    fun normalize(hex: String): String =
        if (isValid(hex)) hex(parse(hex)) else DEFAULT

    /** WCAG 相对亮度；用于判断背景深浅。 */
    private fun luminance(color: Color): Double {
        fun channel(value: Int): Double {
            val normalized = value / 255.0
            return if (normalized <= 0.03928) {
                normalized / 12.92
            } else {
                Math.pow((normalized + 0.055) / 1.055, 2.4)
            }
        }
        return 0.2126 * channel(color.red) +
            0.7152 * channel(color.green) +
            0.0722 * channel(color.blue)
    }
}
