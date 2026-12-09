package com.luckyframework.idea.debug.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project

/**
 * 编辑器右键菜单里的 Local History 动作。
 *
 * 与 IDEA 原生 Local History 的菜单结构一致，但数据来自本插件的
 * [DebugCodeHistoryStore]：只有调试面板创建的 Java/Script 编辑器
 * （已在 [DebugCodeHistoryLinks] 登记）才显示这一组菜单。
 */
private fun debugCodeLink(e: AnActionEvent): Pair<DebugCodeHistoryLinks.Link, Document>? {
    val project = e.project ?: return null
    val editor = e.getData(CommonDataKeys.EDITOR) ?: return null
    val link = DebugCodeHistoryLinks.getInstance(project).linkOf(editor.document) ?: return null
    return link to editor.document
}

/** 菜单动作的右键目标编辑器；与 [debugCodeLink] 使用同一判定。 */
private fun debugCodeEditor(e: AnActionEvent): Editor? {
    if (debugCodeLink(e) == null) {
        return null
    }
    return e.getData(CommonDataKeys.EDITOR)
}

/** 列出该编辑器记录的全部历史版本，选中后在 Diff 中对比。 */
internal class DebugCodeShowHistoryAction : AnAction("Show History...") {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val visible = debugCodeLink(e) != null
        e.presentation.isVisible = visible
        e.presentation.isEnabled = visible
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project: Project = e.project ?: return
        val (link, document) = debugCodeLink(e) ?: return
        val editor = debugCodeEditor(e) ?: return
        DebugCodeHistoryUi.showHistory(
            project,
            e.inputEvent?.component ?: editor.contentComponent,
            link.title,
            link.key,
            document
        )
    }
}

/** 直接对比最新的、与当前代码不同的历史版本。 */
internal class DebugCodeRecentChangesAction : AnAction("Recent Changes") {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val visible = debugCodeLink(e) != null
        e.presentation.isVisible = visible
        e.presentation.isEnabled = visible
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project: Project = e.project ?: return
        val (link, document) = debugCodeLink(e) ?: return
        DebugCodeHistoryUi.showRecentChanges(project, link.title, link.key, document)
    }
}
