package com.luckyframework.idea.debug.entity

import com.google.gson.JsonElement
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.json.JsonFileType
import com.intellij.json.editor.folding.JsonFoldingBuilder
import com.intellij.json.psi.JsonFile
import com.intellij.lang.folding.FoldingBuilder
import com.intellij.lang.xml.XmlFoldingBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.xml.XmlFile
import com.intellij.ui.EditorTextField
import com.luckyframework.idea.debug.ui.DebugDataFormat
import com.luckyframework.idea.debug.ui.DebugResultFormatConverter
import com.luckyframework.idea.debug.ui.runInWriteSafeContext
import java.awt.Dimension

/** 弹窗预览编辑器的语言类型。 */
internal enum class PreviewSyntax(val extension: String, val languageName: String) {
    JSON("json", "JSON"),
    XML("xml", "XML"),
    YAML("yaml", "YAML"),
    PROPERTIES("properties", "Properties"),
    JAVA("java", "Java");

    companion object {
        fun of(format: DebugDataFormat): PreviewSyntax = when (format) {
            DebugDataFormat.JSON -> JSON
            DebugDataFormat.XML -> XML
            DebugDataFormat.YAML -> YAML
            DebugDataFormat.PROPERTIES -> PROPERTIES
        }
    }
}

/** 数据预览的实际展示格式与正文；转换失败或截断时回退为 JSON。 */
internal data class EntityDataPreview(
    val format: DebugDataFormat,
    val text: String
)

/** 数据预览内容生成：按原始数据格式展示，转换不可用时回退为 JSON。 */
internal object EntityPreviewContent {

    private const val TRUNCATED_SUFFIX = "\n... (preview truncated)"

    fun dataPreview(
        root: JsonElement,
        preferredFormat: DebugDataFormat,
        maxChars: Int
    ): EntityDataPreview {
        val json = EntityDataParser.prettyPrint(root, maxChars)
        val truncated = json.length > maxChars
        if (preferredFormat == DebugDataFormat.JSON || truncated) {
            return EntityDataPreview(DebugDataFormat.JSON, json)
        }
        val converted = runCatching {
            DebugResultFormatConverter.convert(json, DebugDataFormat.JSON, preferredFormat)
        }.getOrNull()
        if (converted.isNullOrBlank()) {
            return EntityDataPreview(DebugDataFormat.JSON, json)
        }
        val text = if (converted.length <= maxChars) {
            converted
        } else {
            converted.substring(0, maxChars) + TRUNCATED_SUFFIX
        }
        return EntityDataPreview(preferredFormat, text)
    }
}

/** 预览编辑器使用的文件类型；插件缺失时退回纯文本。 */
internal fun previewFileType(syntax: PreviewSyntax): FileType = when (syntax) {
    PreviewSyntax.JSON -> JsonFileType.INSTANCE
    PreviewSyntax.JAVA -> JavaFileType.INSTANCE
    PreviewSyntax.XML -> fileTypeByExtension("xml")
    PreviewSyntax.YAML -> fileTypeByExtension("yaml")
    PreviewSyntax.PROPERTIES -> fileTypeByExtension("properties")
}

private fun fileTypeByExtension(extension: String): FileType {
    val type = FileTypeManager.getInstance().getFileTypeByExtension(extension)
    return if (type.name.equals("UNKNOWN", ignoreCase = true)) {
        PlainTextFileType.INSTANCE
    } else {
        type
    }
}

/**
 * 预览编辑器背后的虚拟 PSI 文件及文档。
 *
 * 显式开启事件系统（`eventSystemEnabled = true`），否则 2026.3 起取不到 virtualFile，
 * 也无法让 PsiDocumentManager 提交文档与构建折叠区。
 */
internal class EntityPreviewDocument(
    private val project: Project,
    val syntax: PreviewSyntax,
    fileName: String
) {
    val fileType: FileType = previewFileType(syntax)

    var fileName: String = fileName
        private set
    var psiFile: PsiFile
        private set
    var document: Document
        private set

    init {
        val created = createPsiFile(fileName)
        psiFile = created.first
        document = created.second
    }

    /**
     * 切换虚拟文件名并重建 PSI 文件与文档。
     *
     * Java 的 public 顶层类要求文件名与类名一致，预览若固定使用占位文件名，
     * 编辑器会误报 "Class 'X' is public, should be declared in a file named 'X.java'"。
     * 返回文档是否被替换，调用方需把新文档重新绑定到编辑器。
     */
    fun rename(newFileName: String): Boolean {
        if (newFileName == fileName) {
            return false
        }
        fileName = newFileName
        val created = createPsiFile(newFileName)
        psiFile = created.first
        document = created.second
        return true
    }

    private fun createPsiFile(name: String): Pair<PsiFile, Document> {
        val app = ApplicationManager.getApplication()
        val file = app.runReadAction(
            Computable {
                PsiFileFactory.getInstance(project).createFileFromText(
                    name,
                    fileType,
                    "",
                    System.currentTimeMillis(),
                    true
                )
            }
        )
        val doc = app.runReadAction(Computable { file.viewProvider.document })
            ?: EditorFactory.getInstance().createDocument("")
        return file to doc
    }
}

/**
 * 预览编辑器的折叠区管理。
 *
 * JSON/XML 使用平台折叠 builder；Java/YAML 的 builder 通过反射加载（插件可能被禁用），
 * Properties 无折叠。每次文本变化或格式化后由调用方重新 [install]。
 */
internal class EntityPreviewFolding(
    private val project: Project,
    private val syntax: PreviewSyntax
) {
    private val jsonBuilder: JsonFoldingBuilder? =
        if (syntax == PreviewSyntax.JSON) runCatching { JsonFoldingBuilder() }.getOrNull() else null

    private val xmlBuilder: XmlFoldingBuilder? =
        if (syntax == PreviewSyntax.XML) runCatching { XmlFoldingBuilder() }.getOrNull() else null

    private val genericBuilder: FoldingBuilder? = when (syntax) {
        PreviewSyntax.JAVA -> reflectivePreviewFoldingBuilder(
            "com.intellij.codeInsight.folding.impl.JavaFoldingBuilder"
        )

        PreviewSyntax.YAML -> reflectivePreviewFoldingBuilder(
            "org.jetbrains.yaml.folding.YAMLFoldingBuilder"
        )

        else -> null
    }

    /** 当前语言是否有可用的折叠 builder。 */
    val supported: Boolean
        get() = jsonBuilder != null || xmlBuilder != null || genericBuilder != null

    /** 基于最新文本重建编辑器的全部折叠区。 */
    fun install(editor: Editor) {
        if (editor.isDisposed) {
            return
        }
        val ranges = runCatching { foldRanges(editor.document) }.getOrNull().orEmpty()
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

    /** 展开或折叠编辑器的全部折叠区。 */
    fun setAllExpanded(editor: Editor, expanded: Boolean) {
        if (editor.isDisposed) {
            return
        }
        val foldingModel = editor.foldingModel
        foldingModel.runBatchFoldingOperation {
            for (region in foldingModel.allFoldRegions) {
                region.isExpanded = expanded
            }
        }
    }

    private fun foldRanges(document: Document): List<PreviewFoldRange> {
        if (document.textLength == 0) {
            return emptyList()
        }
        val builder = jsonBuilder ?: xmlBuilder ?: genericBuilder ?: return emptyList()
        val psiManager = PsiDocumentManager.getInstance(project)
        if (!psiManager.isCommitted(document)) {
            psiManager.commitDocument(document)
        }
        return ApplicationManager.getApplication().runReadAction(
            Computable {
                val psiFile = psiManager.getPsiFile(document) ?: return@Computable emptyList()
                val descriptors = when {
                    jsonBuilder != null -> (psiFile as? JsonFile)
                        ?.let { jsonBuilder.buildFoldRegions(it.node, document) }

                    xmlBuilder != null -> (psiFile as? XmlFile)
                        ?.let { xmlBuilder.buildFoldRegions(it, document, false) }

                    else -> runCatching { builder.buildFoldRegions(psiFile.node, document) }.getOrNull()
                } ?: return@Computable emptyList()
                descriptors.mapNotNull { descriptor ->
                    val range = descriptor.range
                    if (range.isEmpty || range.endOffset > document.textLength) {
                        return@mapNotNull null
                    }
                    val placeholder = descriptor.placeholderText
                        ?: runCatching { builder.getPlaceholderText(descriptor.element) }.getOrNull()
                        ?: "..."
                    PreviewFoldRange(range.startOffset, range.endOffset, placeholder)
                }
            }
        )
    }

    private data class PreviewFoldRange(val start: Int, val end: Int, val placeholder: String)

    private companion object {
        fun reflectivePreviewFoldingBuilder(className: String): FoldingBuilder? =
            runCatching {
                Class.forName(className).getDeclaredConstructor().newInstance() as FoldingBuilder
            }.getOrNull()
    }
}

/**
 * 实体生成弹窗的预览编辑器。
 *
 * 统一开启行号、语法高亮、折叠栏与滚动条；只读字段用 viewer 模式，代码预览字段保持可编辑，
 * 以 Java 虚拟 PSI 文档为上下文，编辑时可获得 Java 语法高亮与平台代码补全。
 */
internal class EntityPreviewField(
    document: Document,
    project: Project,
    fileType: FileType,
    readOnly: Boolean,
    private val folding: EntityPreviewFolding?,
    private val onEditorReady: ((Editor) -> Unit)? = null
) : EditorTextField(document, project, fileType, readOnly, false) {

    init {
        if (readOnly) {
            setViewer(true)
        }
        setOneLineMode(false)
        minimumSize = Dimension(0, 0)
        addSettingsProvider { editor ->
            editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
            editor.settings.apply {
                isLineNumbersShown = true
                isFoldingOutlineShown = true
                isAutoCodeFoldingEnabled = false
                isUseSoftWraps = false
                isCaretRowShown = false
                isWhitespacesShown = false
                isRightMarginShown = false
                additionalLinesCount = 0
                additionalColumnsCount = 0
            }
            editor.foldingModel.isFoldingEnabled = true
            editor.setVerticalScrollbarVisible(true)
            editor.setHorizontalScrollbarVisible(true)
        }
    }

    override fun onEditorAdded(editor: Editor) {
        super.onEditorAdded(editor)
        // onEditorAdded 可能由 Hierarchy/Component 事件触发（非用户活动事件）：
        // 折叠安装会提交文档；写安全时同步执行，否则排到写安全事件
        runInWriteSafeContext {
            if (editor.isDisposed) return@runInWriteSafeContext
            folding?.install(editor)
            onEditorReady?.invoke(editor)
        }
    }

    /** 文本或格式化变化后重建折叠区；编辑器尚未创建时由 [onEditorAdded] 负责。 */
    fun reinstallFolding() {
        val editor = getEditor(false) ?: return
        folding?.install(editor)
    }

    fun setAllExpanded(expanded: Boolean) {
        val editor = getEditor(false) ?: return
        folding?.setAllExpanded(editor, expanded)
    }
}
