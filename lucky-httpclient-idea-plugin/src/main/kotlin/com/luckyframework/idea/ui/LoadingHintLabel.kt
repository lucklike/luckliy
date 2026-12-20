package com.luckyframework.idea.ui

import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import javax.swing.SwingConstants

/**
 * 加载提示文字：页面或区域正在加载时展示的静态灰色文案。
 *
 * 只使用文字提示，不引入旋转图标或动画；作为卡片直接放入 `CardLayout`
 * 时文字在容器内居中，作为条状提示时可以改水平对齐后置于顶部。
 */
internal class LoadingHintLabel(text: String = "") : JBLabel(text, SwingConstants.CENTER) {
    init {
        foreground = UIUtil.getLabelDisabledForeground()
        border = JBUI.Borders.empty(8)
    }
}
