package com.luckyframework.idea.debug.ui

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import java.util.Collections
import java.util.WeakHashMap

/**
 * 调试代码编辑器与代码历史的绑定：文档 → 历史 key 与展示标题。
 *
 * Args 的 Java 编辑器与 Result Script 编辑器创建时登记，右键菜单的
 * Local History 动作据此判断当前编辑器是否属于调试面板，并从文档反查
 * 该编辑器独立的历史记录。文档销毁后条目由弱引用自动回收。
 */
@Service(Service.Level.PROJECT)
class DebugCodeHistoryLinks {

    /** 一个编辑器对应的历史位置：key 用于读写历史，title 用于弹窗标题。 */
    class Link(val key: String, val title: String)

    private val links: MutableMap<Document, Link> = Collections.synchronizedMap(WeakHashMap())

    fun link(document: Document, key: String, title: String) {
        links[document] = Link(key, title)
    }

    fun unlink(document: Document) {
        links.remove(document)
    }

    fun linkOf(document: Document): Link? = links[document]

    companion object {
        fun getInstance(project: Project): DebugCodeHistoryLinks = project.service()
    }
}
