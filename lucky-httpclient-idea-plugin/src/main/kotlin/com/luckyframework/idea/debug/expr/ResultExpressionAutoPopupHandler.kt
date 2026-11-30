package com.luckyframework.idea.debug.expr

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile

/**
 * 结果表达式输入框的自动弹出补全。
 *
 * 输入框是纯文本 `EditorTextField`，平台只会为普通单词触发补全；
 * 这里在 `#`、`.`、`[`、引号与标识符字符后主动弹出候选。
 * 只处理在 [ResultExpressionRegistry] 登记过的虚拟文件，
 * 其它纯文本文件保持平台默认行为。
 */
class ResultExpressionAutoPopupHandler : TypedHandlerDelegate() {

    override fun charTyped(char: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if (ResultExpressionRegistry.find(file.name) == null) {
            return Result.CONTINUE
        }
        if (!isTrigger(char)) {
            return Result.CONTINUE
        }
        if (editor.caretModel.offset <= 0) {
            return Result.CONTINUE
        }
        // 列表已打开时字符由 lookup 接管，前缀过滤交给其自身完成
        if (LookupManager.getActiveLookup(editor) != null) {
            return Result.CONTINUE
        }
        ApplicationManager.getApplication().invokeLater {
            if (!editor.isDisposed && !project.isDisposed) {
                CodeCompletionHandlerBase(CompletionType.BASIC, true, false, false)
                    .invokeCompletion(project, editor, 1, false)
            }
        }
        return Result.CONTINUE
    }

    /** 触发字符：变量前缀、成员访问、索引/选择/投影、标识符输入。 */
    private fun isTrigger(char: Char): Boolean =
        char == '#' || char == '.' || char == '[' || char == '\'' || char == '"' ||
            char == '?' || char == '!' || char == '{' || char == ':' || char == ',' ||
            char.isLetterOrDigit() || char == '_' || char == '$'
}
