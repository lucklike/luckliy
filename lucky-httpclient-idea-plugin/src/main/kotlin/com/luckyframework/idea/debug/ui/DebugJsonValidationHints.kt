package com.luckyframework.idea.debug.ui

import com.intellij.json.psi.JsonArray
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonValue
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.debug.invoke.DebugParameterValidator
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.RenderingHints

/**
 * JSON 校验错误提示：在出错字段所在行尾绘制红色的错误描述。
 *
 * 用 inlay 而不是往正文里写文本：JSON 必须保持可直接提交/解析，
 * 提示只存在于编辑器视图层，文本修复后整批移除重建。
 */
internal class JsonValidationHints(
    private val editor: Editor,
    private val psiFile: () -> PsiFile?
) {

    private val inlays = ArrayList<Inlay<*>>()

    /** 最近一次渲染的提示文本；测试用于断言行尾提示内容。 */
    private var lastMessages: List<String> = emptyList()

    fun messages(): List<String> = lastMessages

    /** 重建提示；[issues] 为空或编辑器已销毁时只清理旧提示。 */
    fun refresh(issues: List<DebugParameterValidator.Issue>) {
        clear()
        if (editor.isDisposed || issues.isEmpty()) {
            return
        }
        val document = editor.document
        if (document.textLength == 0) {
            return
        }
        val psiManager = PsiDocumentManager.getInstance(editor.project ?: return)
        if (!psiManager.isCommitted(document)) {
            // 提示位置按最新文本的 PSI 计算
            psiManager.commitDocument(document)
        }
        val located = ApplicationManager.getApplication().runReadAction(
            Computable<List<Pair<Int, String>>> {
                val file = psiFile() ?: return@Computable emptyList()
                issues.mapNotNull { issue ->
                    val offset = offsetOfPath(file, issue.jsonPath) ?: return@mapNotNull null
                    if (offset !in 0..document.textLength) return@mapNotNull null
                    val line = document.getLineNumber(offset)
                    document.getLineEndOffset(line) to issue.message
                }
            }
        )
        // 单行 JSON 或同一行多个字段：合并成一条提示，避免 inlay 重叠
        val byLine = LinkedHashMap<Int, MutableList<String>>()
        for ((offset, message) in located) {
            byLine.getOrPut(offset) { ArrayList() }.add(message)
        }
        lastMessages = byLine.values.flatten().distinct()
        for ((offset, messages) in byLine) {
            val rendered = VALIDATION_INLAY_PREFIX + messages.distinct().joinToString("；")
            val inlay = editor.inlayModel.addAfterLineEndElement(offset, true, HintRenderer(rendered))
            if (inlay != null) {
                inlays.add(inlay)
            }
        }
    }

    /** 清空本编辑器上的所有校验提示。 */
    fun clear() {
        for (inlay in inlays) {
            Disposer.dispose(inlay)
        }
        inlays.clear()
        lastMessages = emptyList()
    }

    /**
     * 路径定位：对象按字段名，数组按下标，返回值的结束偏移。
     *
     * 顶层 JSON 既可以是对象（字段名路径），也可以是参数数组（数字路径），
     * 两种形状共用同一套遍历。
     */
    private fun offsetOfPath(file: PsiFile, path: List<String>): Int? {
        var value: JsonValue = (file as? JsonFile)?.topLevelValue ?: return null
        // 字段缺失（如 @NotNull 的未填字段）定位不到终点，挂到最深的已解析祖先上
        var resolved: JsonValue = value
        for (segment in path) {
            val next: JsonValue = when (value) {
                is JsonObject -> {
                    val property = value.findProperty(segment) ?: return resolved.textRange.endOffset
                    property.value ?: return resolved.textRange.endOffset
                }

                is JsonArray -> {
                    val itemIndex = segment.toIntOrNull() ?: return resolved.textRange.endOffset
                    value.valueList.getOrNull(itemIndex) ?: return resolved.textRange.endOffset
                }

                else -> return resolved.textRange.endOffset
            }
            value = next
            resolved = next
        }
        return value.textRange.endOffset
    }

    /** 红色提示文本；行尾渲染，不参与文档内容。 */
    private class HintRenderer(private val text: String) : EditorCustomElementRenderer {

        override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            val metrics = inlay.editor.contentComponent.getFontMetrics(FONT)
            return metrics.stringWidth(text)
        }

        override fun paint(
            inlay: Inlay<*>,
            g: Graphics,
            targetRegion: Rectangle,
            textAttributes: TextAttributes
        ) {
            val g2 = g.create() as java.awt.Graphics2D
            try {
                g2.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON
                )
                g2.font = FONT
                g2.color = COLOR
                val metrics = g2.fontMetrics
                val baseline = targetRegion.y +
                    (targetRegion.height - metrics.height) / 2 + metrics.ascent
                g2.drawString(text, targetRegion.x, baseline)
            } finally {
                g2.dispose()
            }
        }
    }

    private companion object {
        /** 行尾与 JSON 文本之间留出的间隔，不带括号或图标。 */
        private const val VALIDATION_INLAY_PREFIX = "  "

        /** 与 Result 失败态同一组红色，深浅主题下都保持可读。 */
        private val COLOR = JBColor(Color(0xC0392B), Color(0xF28B82))

        /** UI 字体带中文回退，不能直接用 SansSerif。 */
        private val FONT: Font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, 11f)
    }
}
