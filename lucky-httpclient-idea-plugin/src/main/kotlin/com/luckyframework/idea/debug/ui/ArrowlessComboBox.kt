package com.luckyframework.idea.debug.ui

import com.intellij.openapi.ui.ComboBox
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import javax.swing.JButton
import javax.swing.JComboBox

/**
 * 无箭头下拉框：隐藏平台 ComboBox 右侧的箭头按钮。
 *
 * Args 的参数模式与 Result 的数据类型都要让当前值文字贴到最右侧，
 * 平台把箭头做成独立的 JButton 子组件，这里把它隐藏并把尺寸清零，
 * 文字就不再为箭头留位；点击文字本身仍会弹出下拉列表（平台默认行为）。
 *
 * 切换主题会重建箭头按钮，因此在 [updateUI] 之后重新隐藏。
 */
internal open class ArrowlessComboBox<T> : ComboBox<T> {

    constructor() : super()

    constructor(items: Array<T>) : super(items)

    override fun updateUI() {
        super.updateUI()
        hideArrowButton(this)
    }

    /**
     * 隐藏后的箭头按钮仍会被 LAF 按固定宽度排在下拉右侧，
     * 当前值的可绘制区域因此被裁掉一段，文字看起来离开右边缘。
     * 布局完成后把按钮收成 0 宽，当前值区域才能铺满整个下拉宽度。
     */
    override fun doLayout() {
        super.doLayout()
        comboBoxArrowButtons(this).forEach { button ->
            if (button.width != 0 || button.height != 0) {
                button.setBounds(0, 0, 0, 0)
            }
        }
    }
}

/** 隐藏下拉框的箭头按钮：宽度清零后布局与最小尺寸都不再包含箭头。 */
internal fun hideArrowButton(combo: JComboBox<*>) {
    comboBoxArrowButtons(combo).forEach { button ->
        button.isVisible = false
        button.preferredSize = Dimension(0, 0)
        button.minimumSize = Dimension(0, 0)
        button.maximumSize = Dimension(0, 0)
    }
    combo.revalidate()
    combo.repaint()
}

/**
 * 递归收集下拉框内的按钮：不同 LAF 会把箭头放在直接子组件或容器中。
 *
 * 平台 ComboBox 与自定义子类都会命中同一个箭头按钮，测试也用它
 * 校验箭头是否已隐藏。
 */
internal fun comboBoxArrowButtons(combo: JComboBox<*>): List<JButton> {
    val buttons = ArrayList<JButton>()
    fun collect(component: Component) {
        if (component is JButton) {
            buttons += component
        }
        if (component is Container) {
            component.components.forEach { collect(it) }
        }
    }
    collect(combo)
    return buttons
}
