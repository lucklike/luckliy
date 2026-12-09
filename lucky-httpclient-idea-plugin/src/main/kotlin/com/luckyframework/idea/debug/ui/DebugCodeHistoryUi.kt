package com.luckyframework.idea.debug.ui

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.text.StringUtil
import java.awt.Component
import java.text.SimpleDateFormat
import java.util.Date

/**
 * 代码历史的展示入口：历史列表弹窗与差异对比窗口。
 *
 * 右侧工具栏的历史按钮与编辑器右键的 Local History 菜单共用这里，
 * 写入时机（防抖落库）由调用方负责；展示前总把当前文本补记一次，
 * 保证列表覆盖刚写完、仍在防抖窗口里的版本。
 */
internal object DebugCodeHistoryUi {

    /** 历史列表的一行：版本快照与展示文案。 */
    private class CodeHistoryRow(
        val entry: DebugCodeHistoryStore.Entry,
        private val label: String
    ) {
        override fun toString(): String = label
    }

    /**
     * 弹出历史版本列表；选中后在平台 Diff 窗口里对比历史版本与当前代码。
     *
     * 最新版本排在最前；与当前代码相同的版本也保留，用户可以直接看到
     * “当前版本”与某个历史版本的差异。
     */
    fun showHistory(
        project: Project,
        anchor: Component,
        title: String,
        key: String,
        currentDocument: Document?
    ) {
        val store = DebugCodeHistoryStore.getInstance(project)
        // 补记当前文本：右键菜单打开时编辑器没有经过面板的防抖落库
        currentDocument?.let {
            store.record(key, it.text, mergeWindowMillis = DebugCodeHistoryStore.MERGE_WINDOW_MILLIS)
        }
        val entries = store.entriesOf(key)
        if (entries.isEmpty()) {
            return
        }
        val format = SimpleDateFormat("MM-dd HH:mm:ss")
        val rows = entries.asReversed().map { entry ->
            CodeHistoryRow(
                entry,
                "${format.format(Date(entry.timestamp))}   ${historySummary(entry.text)}"
            )
        }
        JBPopupFactory.getInstance()
            .createPopupChooserBuilder(rows)
            .setTitle(title)
            .setItemChosenCallback { row -> showDiff(project, title, row.entry.text, currentDocument) }
            .createPopup()
            .showUnderneathOf(anchor)
    }

    /** 对比最新的、与当前文本不同的历史版本；没有可对比版本时什么也不做。 */
    fun showRecentChanges(
        project: Project,
        title: String,
        key: String,
        currentDocument: Document?
    ) {
        if (currentDocument == null) {
            return
        }
        val store = DebugCodeHistoryStore.getInstance(project)
        store.record(key, currentDocument.text, mergeWindowMillis = DebugCodeHistoryStore.MERGE_WINDOW_MILLIS)
        val base = store.entriesOf(key).asReversed().firstOrNull { it.text != currentDocument.text } ?: return
        showDiff(project, title, base.text, currentDocument)
    }

    /**
     * 打开平台 Diff 窗口：左侧历史版本（只读），右侧当前代码。
     *
     * 右侧不复制文本，而是直接包装当前编辑器的文档：Diff 中的编辑
     * 实时写回代码编辑器，骨架校验与历史记录也跟着刷新，关闭窗口即生效。
     * 历史侧仍用文本内容，保持只读。
     */
    fun showDiff(project: Project, title: String, historyText: String, currentDocument: Document?) {
        if (currentDocument == null) {
            return
        }
        val factory = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(
            title,
            factory.create(project, historyText),
            factory.create(project, currentDocument),
            "History",
            "Current"
        )
        DiffManager.getInstance().showDiff(project, request)
    }

    /** 历史版本的摘要：取第一行非空代码，太长时截断。 */
    private fun historySummary(text: String): String {
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return StringUtil.shortenTextWithEllipsis(line, HISTORY_SUMMARY_LENGTH, 0)
    }

    private const val HISTORY_SUMMARY_LENGTH = 60
}
