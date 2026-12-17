package com.luckyframework.idea.debug.ui

import com.intellij.json.editor.folding.JsonFoldingBuilder
import com.intellij.lang.folding.FoldingBuilder
import com.intellij.lang.xml.XmlFoldingBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.xml.XmlFile
import com.luckyframework.idea.debug.DebugRenderLimits

/**
 * 只读结果编辑器（Result 页与历史详情）的折叠区域安装。
 *
 * 折叠范围完全交给平台 folding builder：JSON/XML 直接引用平台实现，
 * Java/YAML/SQL/Markdown 通过反射加载（插件缺失时退回无折叠）。安装前先把文档
 * 提交到 PSI；提交在 EDT 上需要写安全环境，因此包在写操作中。
 */
internal object DebugResultEditorFolding {

    private val jsonFoldingBuilder = JsonFoldingBuilder()

    private val xmlFoldingBuilder = XmlFoldingBuilder()

    private val javaFoldingBuilder = reflectiveFoldingBuilder(
        "com.intellij.codeInsight.folding.impl.JavaFoldingBuilder"
    )

    private val yamlFoldingBuilder = reflectiveFoldingBuilder(
        "org.jetbrains.yaml.folding.YAMLFoldingBuilder"
    )

    private val sqlFoldingBuilder = reflectiveFoldingBuilder(
        "com.intellij.sql.editor.SqlFoldingBuilder",
        "com.intellij.sql.folding.SqlFoldingBuilder",
        "com.intellij.database.sql.SqlFoldingBuilder"
    )

    private val markdownFoldingBuilder = reflectiveFoldingBuilder(
        "org.intellij.plugins.markdown.folding.MarkdownFoldingBuilder",
        "org.intellij.plugins.markdown.lang.MarkdownFoldingBuilder"
    )

    fun install(editor: Editor, project: Project, language: DebugTextFormat) {
        if (editor.isDisposed) {
            return
        }
        val document = editor.document
        if (document.textLength == 0) {
            return
        }
        // 超大正文跳过折叠：提交 PSI 与 folding builder 计算都在 EDT 上，
        // 会长时间冻结界面；正文仍可滚动查看与复制。调用方对跨阈值
        // 的正文会重建编辑器，旧折叠区随编辑器一起销毁
        if (document.textLength > DebugRenderLimits.MAX_RENDERED_CHARS) {
            return
        }
        val ranges = foldRanges(project, document, language)
        val foldingModel = editor.foldingModel
        ApplicationManager.getApplication().runReadAction(
            Runnable {
                foldingModel.runBatchFoldingOperation {
                    for (region in foldingModel.allFoldRegions.toList()) {
                        foldingModel.removeFoldRegion(region)
                    }
                    for (range in ranges) {
                        foldingModel.addFoldRegion(range.start, range.end, range.placeholder)
                    }
                }
            }
        )
    }

    private fun foldRanges(
        project: Project,
        document: Document,
        language: DebugTextFormat
    ): List<FoldRange> = when (language) {
        DebugTextFormat.JSON -> jsonFoldRanges(project, document)
        DebugTextFormat.XML, DebugTextFormat.HTML -> xmlFoldRanges(project, document)
        DebugTextFormat.JAVA -> genericFoldRanges(project, document, javaFoldingBuilder)
        DebugTextFormat.YAML -> genericFoldRanges(project, document, yamlFoldingBuilder)
        DebugTextFormat.SQL -> genericFoldRanges(project, document, sqlFoldingBuilder)
        DebugTextFormat.MARKDOWN -> genericFoldRanges(project, document, markdownFoldingBuilder)
        DebugTextFormat.PROPERTIES, DebugTextFormat.TEXT -> emptyList()
    }

    private fun jsonFoldRanges(project: Project, document: Document): List<FoldRange> {
        val psiManager = commit(project, document) ?: return emptyList()
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = psiManager.getPsiFile(document)
                if (psiFile !is com.intellij.json.psi.JsonFile) {
                    return@Computable emptyList()
                }
                jsonFoldingBuilder.buildFoldRegions(psiFile.node, document)
                    .mapNotNull { descriptor -> descriptor.toFoldRange(document, jsonFoldingBuilder) }
            }
        )
    }

    private fun xmlFoldRanges(project: Project, document: Document): List<FoldRange> {
        val psiManager = commit(project, document) ?: return emptyList()
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = psiManager.getPsiFile(document)
                if (psiFile !is XmlFile) {
                    return@Computable emptyList()
                }
                xmlFoldingBuilder.buildFoldRegions(psiFile, document, false)
                    .mapNotNull { descriptor -> descriptor.toFoldRange(document, xmlFoldingBuilder) }
            }
        )
    }

    private fun genericFoldRanges(
        project: Project,
        document: Document,
        builder: FoldingBuilder?
    ): List<FoldRange> {
        if (builder == null) {
            return emptyList()
        }
        val psiManager = commit(project, document) ?: return emptyList()
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = psiManager.getPsiFile(document) ?: return@Computable emptyList()
                val descriptors = runCatching { builder.buildFoldRegions(psiFile.node, document) }
                    .getOrNull() ?: return@Computable emptyList()
                descriptors.mapNotNull { descriptor -> descriptor.toFoldRange(document, builder) }
            }
        )
    }

    /** 提交文档到 PSI；EDT 上提交需要写安全环境。 */
    private fun commit(project: Project, document: Document): PsiDocumentManager? {
        val psiManager = PsiDocumentManager.getInstance(project)
        if (!psiManager.isCommitted(document)) {
            ApplicationManager.getApplication().runWriteAction {
                psiManager.commitDocument(document)
            }
        }
        return psiManager
    }

    private fun com.intellij.lang.folding.FoldingDescriptor.toFoldRange(
        document: Document,
        builder: FoldingBuilder
    ): FoldRange? {
        val range = range
        if (range.isEmpty || range.endOffset > document.textLength) {
            return null
        }
        val placeholder = placeholderText ?: builder.getPlaceholderText(element) ?: "..."
        return FoldRange(range.startOffset, range.endOffset, placeholder)
    }

    private fun reflectiveFoldingBuilder(vararg classNames: String): FoldingBuilder? =
        classNames.firstNotNullOfOrNull { className ->
            runCatching {
                Class.forName(className).getDeclaredConstructor().newInstance() as FoldingBuilder
            }.getOrNull()
        }

    private data class FoldRange(val start: Int, val end: Int, val placeholder: String)
}
