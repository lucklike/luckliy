package com.luckyframework.idea.debug.ui

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import javax.swing.Icon
import javax.swing.Timer

/**
 * Result 页执行中的居中加载动画。
 *
 * 画一个约 270° 的圆头弧线并匀速旋转：
 * - 轨道圆环取主题边框色，弧线取平台进度蓝，亮/暗主题都能看清；
 * - 与 [BusySpinnerIcon] 一样用 Swing 定时器在 EDT 上推进，只重绘绘制过
 *   该图标的标签，不刷新面板其它区域，也不额外占用线程；
 * - 旋转角度按帧累加，不依赖计时精度，掉帧时动画变慢而不是跳帧。
 */
internal class LoadingSpinnerIcon(
    private val iconSize: Int
) : Icon {

    /** 当前旋转角度（度）。 */
    private var angle = 0f

    /** 绘制过该图标的组件；定时器只重绘它。 */
    private var target: Component? = null

    private val timer = Timer(FRAME_DELAY_MILLIS) {
        angle = (angle + ANGLE_STEP) % 360f
        target?.repaint()
    }

    override fun getIconWidth(): Int = iconSize

    override fun getIconHeight(): Int = iconSize

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        target = c
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val stroke = (iconSize / 10f).coerceAtLeast(JBUI.scale(MIN_STROKE).toFloat())
            // 描边以圆周为中心：内缩半个线宽，弧线才不会被图标边界裁掉
            val inset = stroke / 2f + JBUI.scale(1)
            val diameter = iconSize - inset * 2
            g2.stroke = BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.color = TRACK_COLOR
            g2.draw(Ellipse2D.Float(x + inset, y + inset, diameter, diameter))
            g2.color = ARC_COLOR
            // Arc2D 以逆时针为正，负起始角让弧线顺时针推进
            g2.draw(Arc2D.Float(x + inset, y + inset, diameter, diameter, -angle, ARC_EXTENT, Arc2D.OPEN))
        } finally {
            g2.dispose()
        }
    }

    fun start() {
        if (!timer.isRunning) {
            timer.start()
        }
    }

    fun stop() {
        timer.stop()
        angle = 0f
        target?.repaint()
    }

    fun isRunning(): Boolean = timer.isRunning

    private companion object {

        /** 每帧 6°，约合每秒一圈：足够辨识旋转方向，又不抢视线。 */
        private const val FRAME_DELAY_MILLIS = 16
        private const val ANGLE_STEP = 6f

        /** 弧线只占圆周的四分之三，缺口让旋转方向一眼可辨。 */
        private const val ARC_EXTENT = 270f

        /** 最小描边宽度（逻辑像素），小尺寸下弧线也清晰。 */
        private const val MIN_STROKE = 2

        /** 平台进度蓝（浅色/深色主题）。 */
        private val ARC_COLOR = JBColor(Color(0x3574F0), Color(0x548AF7))

        /** 轨道圆环：比正文背景深一档，亮暗主题都不刺眼。 */
        private val TRACK_COLOR = JBColor(Color(0xDDE3EC), Color(0x3B4048))
    }
}
