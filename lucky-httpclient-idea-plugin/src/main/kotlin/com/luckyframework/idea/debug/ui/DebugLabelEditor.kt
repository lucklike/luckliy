package com.luckyframework.idea.debug.ui

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.FileType
import com.intellij.ui.EditorTextField
import javax.swing.JComponent

/**
 * Label 页一个参数对应的编辑器。
 *
 * JSON 参数与临时文件创建失败的回退场景使用 [EditorTextField]（虚拟 PSI 足够
 * 支撑 JSON 补全）；Java 代码参数使用 [DebugCodeEditorHost] 的真实文件编辑器，
 * 补全、inspection 与错误波浪线都由平台的文件编辑器通道提供。
 */
internal interface LabelEditor {

    /** 放进卡片布局的 Swing 组件。 */
    val component: JComponent

    val document: Document

    val fileType: FileType

    var text: String

    /** JSON 页返回 [EditorTextField] 的编辑器；代码页始终返回真实编辑器。 */
    fun currentEditor(create: Boolean): Editor?

    fun setSoftWraps(value: Boolean)
}

/** JSON 参数与回退场景：包装 [EditorTextField]，编辑器按需创建。 */
internal class TextFieldLabelEditor(
    private val editorField: EditorTextField,
    private val fallbackFileType: FileType
) : LabelEditor {

    override val component: JComponent get() = editorField

    override val document: Document get() = editorField.document

    override val fileType: FileType get() = editorField.fileType ?: fallbackFileType

    override var text: String
        get() = editorField.text
        set(value) {
            editorField.text = value
        }

    override fun currentEditor(create: Boolean): Editor? = editorField.getEditor(create)

    override fun setSoftWraps(value: Boolean) {
        editorField.getEditor(false)?.settings?.isUseSoftWraps = value
    }
}

/** CODE 参数：真实文件编辑器，编辑器随宿主创建，不需要懒加载。 */
internal class CodeLabelEditor(
    private val host: DebugCodeEditorHost,
    private val labelFileType: FileType
) : LabelEditor {

    override val component: JComponent get() = host.component

    override val document: Document get() = host.document

    override val fileType: FileType get() = labelFileType

    override var text: String
        get() = host.document.text
        set(value) {
            host.document.setText(value)
        }

    override fun currentEditor(create: Boolean): Editor = host.editor

    override fun setSoftWraps(value: Boolean) {
        host.setSoftWraps(value)
    }
}
