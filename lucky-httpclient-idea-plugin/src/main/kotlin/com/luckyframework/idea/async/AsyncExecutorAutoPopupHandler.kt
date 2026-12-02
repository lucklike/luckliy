package com.luckyframework.idea.async

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.util.PsiTreeUtil
import com.luckyframework.idea.spel.activation.LuckyHttpClientPresence

/**
 * 在 `@Async("` / `@AsyncExecutor("` / 组合注解的线程池属性中开始输入时
 * 自动弹出备用线程池补全。
 *
 * 平台不会在 Java 字符串字面量内自动触发补全；这里只在光标确实位于
 * 异步注解的线程池属性值里时弹出，普通字符串编辑保持默认行为。
 */
class AsyncExecutorAutoPopupHandler : TypedHandlerDelegate() {

    private val support = AsyncAnnotationSupport()

    override fun charTyped(char: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if (file !is PsiJavaFile || !isPoolNameChar(char)) {
            return Result.CONTINUE
        }
        if (LookupManager.getActiveLookup(editor) != null) {
            return Result.CONTINUE
        }
        val document = editor.document
        val offset = editor.caretModel.offset
        if (offset <= 0) {
            return Result.CONTINUE
        }
        PsiDocumentManager.getInstance(project).commitDocument(document)
        val element = file.findElementAt(offset - 1) ?: return Result.CONTINUE
        val literal = PsiTreeUtil.getParentOfType(
            element,
            PsiLiteralExpression::class.java,
            false
        ) ?: return Result.CONTINUE
        if (!support.isExecutorValue(literal)) {
            return Result.CONTINUE
        }
        // SpEL `#{` 与占位符 `${` 的输入交给各自的补全
        val text = literal.text
        if (text.contains("#{") || text.contains("\${")) {
            return Result.CONTINUE
        }
        if (!LuckyHttpClientPresence.getInstance(project).isEnabledFor(file)) {
            return Result.CONTINUE
        }
        schedulePopup(project, editor)
        return Result.CONTINUE
    }
}

/** 池名可能包含的字符；`"` 用于输入引号后立即弹出。 */
private fun isPoolNameChar(char: Char): Boolean =
    char == '"' || char.isLetterOrDigit() || char == '_' || char == '-' || char == '.'

private fun schedulePopup(project: Project, editor: Editor) {
    ApplicationManager.getApplication().invokeLater {
        if (!editor.isDisposed && !project.isDisposed) {
            CodeCompletionHandlerBase(CompletionType.BASIC, true, false, false)
                .invokeCompletion(project, editor, 1, false)
        }
    }
}
