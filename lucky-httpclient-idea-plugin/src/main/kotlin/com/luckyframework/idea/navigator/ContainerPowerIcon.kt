package com.luckyframework.idea.navigator

import com.intellij.icons.AllIcons
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import com.luckyframework.idea.debug.container.DebugContainerService
import java.awt.BasicStroke
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon

/**
 * 模块菜单项上的容器电源图标。
 *
 * 颜色与容器栏电源按钮一致：灰=未启动/已停止，黄=启动/重启/停止中，
 * 绿=运行中，红=启动失败或熔断；已连接调试会话的容器换成平台 Debug 小虫子图标。
 * 图标按菜单打开时的容器状态新建，读取的是容器服务的内存快照，不触发任何解析。
 */
internal class ContainerPowerIcon(
    private val state: DebugContainerService.State?,
    private val debug: Boolean = false
) : Icon {

    private val size = JBUI.scale(ICON_SIZE)
    private val diameter = JBUI.scale(ARC_SIZE)

    override fun getIconWidth(): Int = size

    override fun getIconHeight(): Int = size

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        if (debug) {
            // 已连接调试会话的容器：直接复用平台 Debug 小虫子图标，与「Start Debug Session」菜单一致
            val icon = AllIcons.Actions.StartDebugger
            icon.paintIcon(c, g, x + (size - icon.iconWidth) / 2, y + (size - icon.iconHeight) / 2)
            return
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            g2.color = containerPowerColor(state)
            g2.stroke = BasicStroke(JBUIScale.scale(1.6f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val left = x + (size - diameter) / 2
            val top = y + (size - diameter) / 2
            // 与容器栏电源按钮相同的符号：顶部留缺口的圆环加一根竖线
            g2.drawArc(left, top, diameter, diameter, 135, 270)
            g2.drawLine(
                x + size / 2,
                top - JBUI.scale(1),
                x + size / 2,
                top + diameter / 2 - JBUI.scale(1)
            )
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        private const val ICON_SIZE = 16
        private const val ARC_SIZE = 12
    }
}
