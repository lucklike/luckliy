package com.luckyframework.idea.debug.ui

import com.intellij.json.highlighting.JsonSyntaxHighlighterFactory
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonProperty
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import java.awt.Color

/**
 * JSON 属性名语义色：给 key 叠加 `JSON_PROPERTY_KEY` 高亮。
 *
 * 平台 JSON 语法高亮器只按词法把 key 当字符串着色，属性名的颜色来自
 * daemon 里的 `JsonLiteralAnnotator`。EditorTextField（尤其只读 viewer）
 * 的 daemon 触发有延迟，甚至要等编辑器获得焦点才更新，表现为配色"慢半拍"。
 * 这里直接基于 PSI 给 key 范围叠 markup 高亮，编辑器创建/正文变化时立即生效。
 */
internal object JsonPropertyKeyHighlighter {

    private val HIGHLIGHTERS = Key.create<MutableList<RangeHighlighter>>(
        "lucky.json.propertyKeyHighlighters"
    )

    /** 重建属性名高亮；先移除上一批，保证范围与最新文本对齐。 */
    fun refresh(editor: Editor) {
        clear(editor)
        val document = editor.document
        if (editor.isDisposed || document.textLength == 0) {
            return
        }
        val attributes = editor.colorsScheme.getAttributes(
            JsonSyntaxHighlighterFactory.JSON_PROPERTY_KEY
        ) ?: return
        val psiManager = PsiDocumentManager.getInstance(editor.project ?: return)
        if (!psiManager.isCommitted(document)) {
            psiManager.commitDocument(document)
        }
        val ranges = ApplicationManager.getApplication().runReadAction(
            Computable<List<IntRange>> {
                val psiFile = psiManager.getPsiFile(document) as? JsonFile
                    ?: return@Computable emptyList()
                PsiTreeUtil.collectElementsOfType(psiFile, JsonProperty::class.java)
                    .mapNotNull { property ->
                        val range = property.nameElement?.textRange ?: return@mapNotNull null
                        if (range.isEmpty || range.endOffset > document.textLength) {
                            null
                        } else {
                            range.startOffset until range.endOffset
                        }
                    }
            }
        )
        if (ranges.isEmpty()) {
            return
        }
        val highlighters = ArrayList<RangeHighlighter>(ranges.size)
        for (range in ranges) {
            highlighters += editor.markupModel.addRangeHighlighter(
                range.first,
                range.last + 1,
                HighlighterLayer.ADDITIONAL_SYNTAX,
                attributes,
                HighlighterTargetArea.EXACT_RANGE
            )
        }
        editor.putUserData(HIGHLIGHTERS, highlighters)
    }

    /** 移除当前编辑器上的属性名高亮。 */
    fun clear(editor: Editor) {
        val highlighters = editor.getUserData(HIGHLIGHTERS) ?: return
        if (!editor.isDisposed) {
            for (highlighter in highlighters) {
                editor.markupModel.removeHighlighter(highlighter)
            }
        }
        editor.putUserData(HIGHLIGHTERS, null)
    }

    /** 当前挂着的属性名高亮数量；测试用。 */
    fun count(editor: Editor): Int = editor.getUserData(HIGHLIGHTERS)?.size ?: 0

    /** 当前属性名高亮的前景色；测试用，应与 scheme 的 JSON_PROPERTY_KEY 一致。 */
    fun foreground(editor: Editor): Color? =
        editor.getUserData(HIGHLIGHTERS)?.firstOrNull()?.textAttributes?.foregroundColor
}
