package com.luckyframework.idea.debug.ui

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon
import javax.swing.JComponent

/**
 * Args Java 代码与 Result Script 右侧工具栏新增的两个编辑入口。
 *
 * 两类骨架编辑器都已经有面板内嵌的真实文件编辑器（[DebugCodeEditorHost]），但内嵌区较小；
 * 这里提供两条更大的编辑路径，并且复用同一套组件与同一份底层文档——编辑即触发面板已挂的
 * 文档监听，实时写回项目存储与编辑历史，与内嵌编辑器保持同步、字体完全一致。
 *
 * - [openInEditorAction]：在 IDEA 主编辑区打开该虚拟源码文件（需配合
 *   [DebugCodeManualOpens] 放行，否则会被 [DebugCodeFileEditorProviderSuppressor] 抑制）；
 * - [windowEditAction]：弹出一个尺寸较大的代码编辑窗口，内嵌同款真实文件编辑器。
 */
internal object DebugCodeEditActions {

    /**
     * 「编辑区编辑」：把骨架虚拟文件在主编辑区打开。
     *
     * [fileProvider] 返回 null（虚拟文件创建失败的回退场景）时动作置灰。
     */
    fun openInEditorAction(
        project: Project,
        fileProvider: () -> VirtualFile?,
    ): AnAction = object : AnAction(
        "Open in Editor",
        "Edit this code in the main editor area",
        DebugOpenInEditorIcon
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = fileProvider() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val file = fileProvider() ?: return
            // 调试源码默认被抑制以免调试器自动抢焦点；用户主动点击时放行这一个文件
            DebugCodeManualOpens.allow(file)
            FileEditorManager.getInstance(project).openFile(file, true)
        }
    }

    /**
     * 「窗口编辑」：弹出较大的代码编辑窗口，复用内嵌同款真实文件编辑器。
     *
     * [codeFileProvider] 返回 null（虚拟文件创建失败、内嵌编辑器已退化为纯文本）时置灰——
     * 此时没有可复用的文件编辑器，也就无法保证字体一致，宁可不提供入口。
     */
    fun windowEditAction(
        project: Project,
        title: String,
        codeFileProvider: () -> DebugCodeFile?,
    ): AnAction = object : AnAction(
        "Edit in Window",
        "Edit this code in a larger popup window",
        DebugWindowEditIcon
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = codeFileProvider() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val codeFile = codeFileProvider() ?: return
            DebugCodeWindowEditDialog(project, title, codeFile).show()
        }
    }
}

/**
 * 骨架代码的大窗口编辑器：非模态 [DialogWrapper]，内嵌面板同款的 [DebugCodeEditorHost]。
 *
 * 直接对同一个 [DebugCodeFile] 再创建一个真实文件编辑器：它与面板内嵌编辑器共享同一份
 * 文档与同一套编辑器 scheme（[com.intellij.openapi.editor.colors.EditorColorsManager.globalScheme]），
 * 因此字体、配色、行号与语法高亮完全一致；窗口里的改动即时同步到内嵌编辑器并走既有的
 * 存储/历史监听。窗口关闭时释放本弹窗自己创建的编辑器，不影响面板内嵌的那一份。
 */
internal class DebugCodeWindowEditDialog(
    private val ownerProject: Project,
    title: String,
    private val codeFile: DebugCodeFile,
) : DialogWrapper(ownerProject, true) {

    /** 本弹窗独立创建的文件编辑器宿主；关闭时单独释放，与面板内嵌编辑器互不影响。 */
    private var host: DebugCodeEditorHost? = null

    init {
        setTitle(title)
        isModal = false
        setOKButtonText("Close")
        init()
    }

    override fun createCenterPanel(): JComponent {
        // 复用面板内嵌同一条创建路径（TextEditorProvider + 真实 PSI + daemon 高亮）
        val created = DebugCodeEditorHost.create(ownerProject, codeFile, softWrap = false)
        host = created
        val component = created?.component ?: fallbackComponent()
        component.preferredSize = Dimension(JBUI.scale(900), JBUI.scale(620))
        return component
    }

    /** 极少数情况下真实文件编辑器创建失败：退回纯文本编辑器，仍绑定同一文档可编辑。 */
    private fun fallbackComponent(): JComponent =
        DebugEditorTextField(codeFile.document, ownerProject, JavaFileType.INSTANCE).apply {
            setOneLineMode(false)
        }

    override fun getDimensionServiceKey(): String = "LuckyDebug.CodeWindowEdit"

    override fun dispose() {
        // 只释放本弹窗创建的编辑器；面板内嵌编辑器与共享文档由面板自身负责
        host?.let { runCatching { Disposer.dispose(it) } }
        host = null
        super.dispose()
    }
}

// ---- 工具栏自绘矢量图标：16x16 逻辑网格，风格与相邻平台单色图标一致，HiDPI 友好 ----

private val IconFrame = JBColor(Color(0x6E, 0x71, 0x79), Color(0xAF, 0xB3, 0xBA))
private val IconFrameDim = JBColor(Color(0x9A, 0x9D, 0xA4), Color(0x74, 0x78, 0x80))

private fun Graphics2D.iconHints() {
    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
}

/** 「编辑区编辑」：带标题栏（两个小圆点）的编辑器窗口。 */
private object DebugOpenInEditorIcon : Icon {
    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.iconHints()
            g2.translate(x, y)
            val s = getIconWidth() / 16.0
            g2.scale(s, s)
            g2.color = IconFrame
            g2.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(RoundRectangle2D.Float(2f, 2f, 12f, 11f, 2f, 2f))
            g2.draw(Line2D.Float(2f, 5f, 14f, 5f))
            g2.fill(Ellipse2D.Float(3.4f, 3.0f, 1.1f, 1.1f))
            g2.fill(Ellipse2D.Float(5.4f, 3.0f, 1.1f, 1.1f))
        } finally {
            g2.dispose()
        }
    }
}

/** 「窗口编辑」：错位叠放的两层窗口。 */
private object DebugWindowEditIcon : Icon {
    override fun getIconWidth(): Int = JBUI.scale(16)

    override fun getIconHeight(): Int = JBUI.scale(16)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.iconHints()
            g2.translate(x, y)
            val s = getIconWidth() / 16.0
            g2.scale(s, s)
            g2.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.color = IconFrameDim
            g2.draw(RoundRectangle2D.Float(4.5f, 2f, 9.5f, 9f, 2f, 2f))
            g2.color = IconFrame
            g2.draw(RoundRectangle2D.Float(2f, 4.5f, 9.5f, 9f, 2f, 2f))
        } finally {
            g2.dispose()
        }
    }
}
