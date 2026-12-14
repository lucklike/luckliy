package com.luckyframework.idea.favorites

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup

/**
 * 收藏夹选择菜单：按收藏夹的真实层级构建级联子菜单。
 *
 * 平台的 ActionPopupMenu 原生把嵌套的 popup [DefaultActionGroup] 渲染成
 * 多级子菜单（右侧箭头），这里只负责把收藏夹树映射成动作树；不再用
 * “父 / 子”拼接路径的扁平列表。有子收藏夹的节点生成子菜单，子菜单第一项
 * 选择该收藏夹本身，随后递归添加子收藏夹；叶子节点直接生成动作项。
 *
 * [selectable] 返回 false 的收藏夹仍然展示（置灰），例如接口已经在其中；
 * [excluded] 为 true 的收藏夹连同子树一起隐藏，用于移动时排除自身与后代。
 *
 * 返回可点击的收藏夹数量，0 表示没有可选项。
 */
internal fun addFolderChooser(
    parent: DefaultActionGroup,
    folders: List<LuckyFavoriteFolder>,
    selectable: (LuckyFavoriteFolder) -> Boolean,
    excluded: (LuckyFavoriteFolder) -> Boolean = { false },
    onChosen: (LuckyFavoriteFolder) -> Unit
): Int {
    var choices = 0
    folders.forEach { folder ->
        choices += addFolderNode(parent, folder, selectable, excluded, onChosen)
    }
    return choices
}

private fun addFolderNode(
    parent: DefaultActionGroup,
    folder: LuckyFavoriteFolder,
    selectable: (LuckyFavoriteFolder) -> Boolean,
    excluded: (LuckyFavoriteFolder) -> Boolean,
    onChosen: (LuckyFavoriteFolder) -> Unit
): Int {
    if (excluded(folder)) {
        return 0
    }
    val children = folder.folders.filterNot(excluded)
    val enabled = selectable(folder)
    if (children.isEmpty()) {
        parent.add(folderChoiceAction(folder, enabled, onChosen))
        return if (enabled) 1 else 0
    }
    val submenu = DefaultActionGroup(folder.name, true)
    submenu.templatePresentation.icon = FavoriteIcons.folder(folder.color, folder.icon)
    // 子菜单第一项选择当前收藏夹本身，其余项是子收藏夹的级联菜单
    submenu.add(folderChoiceAction(folder, enabled, onChosen))
    var choices = if (enabled) 1 else 0
    children.forEach { child ->
        choices += addFolderNode(submenu, child, selectable, excluded, onChosen)
    }
    parent.add(submenu)
    return choices
}

/** 收藏夹选择项：点击后把目标交给 [onChosen]；置灰项用于“已在收藏夹中”。 */
private fun folderChoiceAction(
    folder: LuckyFavoriteFolder,
    enabled: Boolean,
    onChosen: (LuckyFavoriteFolder) -> Unit
): AnAction = object : AnAction(folder.name, null, FavoriteIcons.folder(folder.color, folder.icon)) {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabled = enabled
        event.presentation.isVisible = true
    }

    override fun actionPerformed(event: AnActionEvent) = onChosen(folder)
}
