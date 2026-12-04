package com.luckyframework.idea.ui

import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.ui.JBColor
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.UIManager

/**
 * 悬停提示框（tooltip）的亮色适配。
 *
 * 新 UI 在亮色主题下仍把 tooltip 画成深色（expUI Light 的 ToolTip 背景为 Gray2），
 * 与插件的浅色面板一行白一行黑。平台的 tooltip 是全局组件，颜色取自
 * UIManager 的 ToolTip.* 键：这里把它们换成跟随主题的动态色，亮色浅底深字、
 * 暗色深底浅字。只覆盖 tooltip 相关键，不改动其他 UI 颜色。
 */
internal object ThemedToolTips {

    private val installed = AtomicBoolean(false)

    /**
     * 在 EDT 调用；只安装一次。
     *
     * LaF 切换会重建 UIManager 的默认值，因此订阅主题变化后重新覆盖；
     * 颜色本身是 [JBColor]，无需重新计算亮/暗分支。
     */
    fun install() {
        if (!installed.compareAndSet(false, true)) {
            return
        }
        apply()
        ApplicationManager.getApplication().messageBus.connect()
            .subscribe(LafManagerListener.TOPIC, LafManagerListener { apply() })
    }

    /** tooltip 的背景、前景与边框统一改用平台主题色。 */
    private fun apply() {
        UIManager.put("ToolTip.background", JBColor.PanelBackground)
        UIManager.put("ToolTip.foreground", JBColor.foreground())
        UIManager.put("ToolTip.borderColor", JBColor.border())
    }
}
