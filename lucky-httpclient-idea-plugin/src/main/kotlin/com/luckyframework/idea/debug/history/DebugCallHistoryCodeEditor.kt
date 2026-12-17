package com.luckyframework.idea.debug.history

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.json.JsonFileType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.psi.PsiFileFactory
import com.intellij.ui.EditorTextField
import com.intellij.util.concurrency.AppExecutorUtil
import com.luckyframework.idea.debug.DebugRenderLimits
import com.luckyframework.idea.debug.ui.DebugEditorTextField
import com.luckyframework.idea.debug.ui.DebugResultEditorFolding
import com.luckyframework.idea.debug.ui.DebugTextFormat
import javax.swing.ScrollPaneConstants

/**
 * 历史记录的只读代码编辑器：详情页与对比页共用。
 *
 * 文件类型由 [DebugTextFormat] 决定，语法高亮跟随格式。结构化格式
 * （JSON/XML/YAML/Markdown/Properties/Java/SQL）使用内存虚拟 PSI 文件：折叠与格式化
 * 都要求文档能对应到 PsiFile，普通文档只会高亮、不会出现折叠箭头。
 * HTML 的虚拟 PSI 创建会沿虚拟文件目录扫描 Web 框架上下文（VFS 慢操作），
 * 改在后台准备，就绪后把编辑器热切换到 PSI 文档。
 *
 * 正文超过 [DebugRenderLimits.MAX_RENDERED_CHARS] 时退回普通文档，跳过
 * PSI、折叠与格式化，避免大文本在 EDT 上解析卡住界面；正文仍可滚动与复制。
 * 每次调用都返回一个新的编辑器组件，由调用方放进自己的容器。
 */
internal object DebugCallHistoryCodeEditor {

    fun fileTypeOf(language: DebugTextFormat): FileType = when (language) {
        DebugTextFormat.JSON -> JsonFileType.INSTANCE
        DebugTextFormat.XML -> structuredFileType("xml")
        DebugTextFormat.HTML -> structuredFileType("html")
        DebugTextFormat.MARKDOWN -> structuredFileType("md")
        DebugTextFormat.YAML -> structuredFileType("yaml")
        DebugTextFormat.PROPERTIES -> structuredFileType("properties")
        DebugTextFormat.JAVA -> JavaFileType.INSTANCE
        DebugTextFormat.SQL -> structuredFileType("sql")
        DebugTextFormat.TEXT -> PlainTextFileType.INSTANCE
    }

    /** XML/YAML/SQL 等插件缺失时扩展名映射到 UnknownFileType，退回纯文本。 */
    private fun structuredFileType(extension: String): FileType {
        val type = FileTypeManager.getInstance().getFileTypeByExtension(extension)
        return if (type.name.equals("UNKNOWN", ignoreCase = true)) {
            PlainTextFileType.INSTANCE
        } else {
            type
        }
    }

    /**
     * 创建只读编辑器。
     *
     * @param enablePsi 是否使用虚拟 PSI 文档；超大正文传 false，只保留高亮与滚动
     * @param onDocumentReplaced HTML 虚拟 PSI 就绪、文档热切换后的回调（刷新工具栏）
     */
    fun create(
        project: Project,
        language: DebugTextFormat,
        enablePsi: Boolean = true,
        onDocumentReplaced: (() -> Unit)? = null
    ): EditorTextField {
        val fileType = fileTypeOf(language)
        val usePsi = enablePsi && language != DebugTextFormat.TEXT
        // HTML 先挂普通文档：虚拟 PSI 在后台建好后再热切换
        val document = if (usePsi && language != DebugTextFormat.HTML) {
            createPsiDocument(project, language, fileType)
        } else {
            EditorFactory.getInstance().createDocument("")
        }
        val field = DebugEditorTextField(document, project, fileType).apply {
            setViewer(true)
            setOneLineMode(false)
            addSettingsProvider { editor ->
                editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
                editor.settings.apply {
                    isLineNumbersShown = true
                    isFoldingOutlineShown = true
                    isAutoCodeFoldingEnabled = false
                    isUseSoftWraps = false
                }
                editor.foldingModel.isFoldingEnabled = true
                // 代码页必须能横向/纵向滚动：显式打开两条滚动条
                (editor as? EditorEx)?.apply {
                    setVerticalScrollbarVisible(true)
                    setHorizontalScrollbarVisible(true)
                    scrollPane?.apply {
                        verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
                        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
                    }
                }
                // 编辑器创建栈里不提交 PSI：折叠安装延迟到当前事件之后
                ApplicationManager.getApplication().invokeLater {
                    if (!editor.isDisposed) {
                        DebugResultEditorFolding.install(editor, project, language)
                    }
                }
            }
        }
        if (usePsi && language == DebugTextFormat.HTML) {
            scheduleHtmlPsi(project, field, fileType, onDocumentReplaced)
        }
        return field
    }

    /** 结构化格式的虚拟 PSI 文件：事件系统开启后文档才能提交给 PSI、构建折叠区。 */
    private fun createPsiDocument(
        project: Project,
        language: DebugTextFormat,
        fileType: FileType
    ): Document = ApplicationManager.getApplication().runReadAction(
        Computable {
            val psiFile = PsiFileFactory.getInstance(project).createFileFromText(
                fileNameOf(language),
                fileType,
                "",
                System.currentTimeMillis(),
                // 3 参重载关闭事件系统：2026.3 起这类 PSI 的 virtualFile 为 null，
                // 第三方补全（如 swagger）会 NPE，文档也无法被 PsiDocumentManager 提交
                true
            )
            psiFile.viewProvider.document ?: EditorFactory.getInstance().createDocument("")
        }
    )

    private fun fileNameOf(language: DebugTextFormat): String = when (language) {
        DebugTextFormat.JSON -> "history.json"
        DebugTextFormat.XML -> "history.xml"
        DebugTextFormat.HTML -> "history.html"
        DebugTextFormat.MARKDOWN -> "history.md"
        DebugTextFormat.YAML -> "history.yaml"
        DebugTextFormat.PROPERTIES -> "history.properties"
        DebugTextFormat.JAVA -> "History.java"
        DebugTextFormat.SQL -> "history.sql"
        DebugTextFormat.TEXT -> "history.txt"
    }

    /**
     * 后台准备 HTML 虚拟 PSI，就绪后在 EDT 上把编辑器切换到 PSI 文档。
     *
     * 创建 HTML PSI 会触发平台的语言替换（WebFrameworkHtmlLanguageSubstitutor →
     * PolyContext），后者要沿虚拟文件所在目录向上查找 angular.json / package.json
     * 等上下文文件，属于 VFS 慢操作；在 EDT 上同步执行会冻结 UI。
     * 测试环境没有 UI 冻结风险，保留同步创建，让折叠/格式化断言可立即使用。
     */
    private fun scheduleHtmlPsi(
        project: Project,
        field: EditorTextField,
        fileType: FileType,
        onDocumentReplaced: (() -> Unit)?
    ) {
        if (ApplicationManager.getApplication().isUnitTestMode) {
            val prepared = createHtmlPsi(project, fileType) ?: return
            applyHtmlPsi(project, field, fileType, prepared, onDocumentReplaced)
            return
        }
        AppExecutorUtil.getAppExecutorService().execute {
            if (project.isDisposed) {
                return@execute
            }
            val prepared = runCatching { createHtmlPsi(project, fileType) }.getOrNull()
                ?: return@execute
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) {
                    return@invokeLater
                }
                applyHtmlPsi(project, field, fileType, prepared, onDocumentReplaced)
            }
        }
    }

    /** 读操作里创建 HTML 虚拟 PSI 的文档；调用方决定放在哪个线程。 */
    private fun createHtmlPsi(project: Project, fileType: FileType): Document? =
        ApplicationManager.getApplication().runReadAction(
            Computable {
                PsiFileFactory.getInstance(project)
                    .createFileFromText(
                        fileNameOf(DebugTextFormat.HTML),
                        fileType,
                        "",
                        System.currentTimeMillis(),
                        true
                    )
                    .viewProvider.document
            }
        )

    /** 热切换到 PSI 文档并迁移已有正文；切换后折叠与格式化才可用。 */
    private fun applyHtmlPsi(
        project: Project,
        field: EditorTextField,
        fileType: FileType,
        document: Document,
        onDocumentReplaced: (() -> Unit)?
    ) {
        val text = field.document.text
        field.setNewDocumentAndFileType(fileType, document)
        if (text.isNotEmpty()) {
            field.setText(text)
            // 编辑器已创建时立即重装折叠区：PSI 就绪前按普通文档算不出折叠
            field.getEditor(false)?.let { editor ->
                if (!editor.isDisposed) {
                    DebugResultEditorFolding.install(editor, project, DebugTextFormat.HTML)
                }
            }
        }
        onDocumentReplaced?.invoke()
    }
}
