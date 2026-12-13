package com.luckyframework.idea.favorites

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.luckyframework.idea.debug.history.DebugCallTag
import com.luckyframework.idea.debug.history.DebugCallTagColors
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 一条被收藏的接口。
 *
 * 只保存重新定位所需的声明信息：模块名、组件类全限定名、方法名与声明视角的
 * 参数类型；展示用字段（HTTP 方法、请求路径、签名、组件简称）一并持久化，
 * 避免打开收藏页时为了显示而扫描索引。方法被重命名/删除后由收藏页在跳转时
 * 提示不可用。[tag] 复用历史记录的标记模型（文案 + 纯色/渐变），只用于分类展示。
 */
data class LuckyFavoriteItem(
    val className: String,
    val methodName: String,
    val parameterTypes: List<String>,
    val moduleName: String? = null,
    val componentTitle: String? = null,
    val httpMethod: String? = null,
    val path: String? = null,
    val signature: String? = null,
    val tag: DebugCallTag? = null,
    val addedAt: Long = 0
) {

    /** 收藏项在同一个收藏夹内的去重键。 */
    val key: String
        get() = "$className#$methodName(${parameterTypes.joinToString(", ")})"
}

/**
 * 一个收藏夹：名称、颜色标记、图标、展开状态、子收藏夹与收藏项。
 *
 * 收藏夹可以任意嵌套；渲染顺序固定为「子收藏夹在前、接口在后」，
 * 拖动移动只改变层级或同级顺序，不会打乱这一约定。
 */
data class LuckyFavoriteFolder(
    val id: String,
    val name: String,
    val color: String? = null,
    /** 图标标识，见 `FavoriteFolderIcons`；null 表示默认文件夹图标。 */
    val icon: String? = null,
    /** 名称字体颜色；null 表示跟随 [color]（未设颜色时跟随主题）。 */
    val fontColor: String? = null,
    /** 名称字体样式 token，见 `FavoriteFontStyles`；null 表示默认加粗。 */
    val fontStyle: String? = null,
    /** 展开状态在加载时不一定有意义（子节点可能为空），仅作持久化快照。 */
    val expanded: Boolean = true,
    val items: List<LuckyFavoriteItem> = emptyList(),
    val folders: List<LuckyFavoriteFolder> = emptyList()
) {

    /** 直接收藏项数量；渲染收藏夹行时展示。 */
    val itemCount: Int get() = items.size

    /** 递归查找子收藏夹（含自身）。 */
    fun findFolder(id: String): LuckyFavoriteFolder? {
        if (this.id == id) {
            return this
        }
        folders.forEach { child -> child.findFolder(id)?.let { return it } }
        return null
    }
}

/**
 * 收藏夹的项目级存储。
 *
 * 收藏夹、子收藏夹与接口列表随项目持久化到 `.idea/lucky-favorites.xml`；
 * 所有修改在内部锁内同步更新不可变快照，通知在锁外触发，UI 监听器需要
 * 自行切回 EDT。持久化状态由内存快照按需生成，避免两套结构手工同步。
 */
@State(name = "LuckyFavorites", storages = [Storage("lucky-favorites.xml")])
@Service(Service.Level.PROJECT)
class LuckyFavoritesService(private val project: Project) :
    PersistentStateComponent<LuckyFavoritesService.State> {

    /** XML 持久化状态；平台要求无参构造与可变属性。 */
    class State {
        var folders: MutableList<PersistedFolder> = ArrayList()
    }

    class PersistedFolder {
        var id: String = ""
        var name: String = ""
        var color: String? = null
        /** 收藏夹图标标识；旧版本没有该字段，读取后为 null（默认文件夹）。 */
        var icon: String? = null
        /** 名称字体颜色与样式；旧版本没有这些字段，读取后为 null（默认样式）。 */
        var fontColor: String? = null
        var fontStyle: String? = null
        var expanded: Boolean = true
        var items: MutableList<PersistedItem> = ArrayList()
        /** 子收藏夹；旧版本没有该字段，读取后为空。 */
        var folders: MutableList<PersistedFolder> = ArrayList()
    }

    class PersistedItem {
        var className: String = ""
        var methodName: String = ""
        var parameterTypes: MutableList<String> = ArrayList()
        var moduleName: String? = null
        var componentTitle: String? = null
        var httpMethod: String? = null
        var path: String? = null
        var signature: String? = null
        /** 标记文案/颜色与渐变结束色；null 表示未标记。 */
        var tagText: String? = null
        var tagColor: String? = null
        var tagColorEnd: String? = null
        var addedAt: Long = 0
    }

    private val lock = Any()

    /** 内存中的不可变收藏夹快照（根级列表）。 */
    private var folders: List<LuckyFavoriteFolder> = emptyList()

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** 当前全部根级收藏夹的只读快照。 */
    fun folders(): List<LuckyFavoriteFolder> = synchronized(lock) { folders.toList() }

    /** 递归查找收藏夹；不存在时返回 null。 */
    fun folder(id: String): LuckyFavoriteFolder? = synchronized(lock) {
        findFolder(folders, id)
    }

    /** 收藏夹的父收藏夹 id；根级收藏夹与不存在的 id 都返回 null。 */
    fun parentIdOf(folderId: String): String? = synchronized(lock) {
        locationOf(folders, folderId)?.parentId
    }

    /** 递归查找收藏夹的完整名称路径（`父 / 子`），用于移动菜单展示。 */
    fun folderPath(id: String): String? = synchronized(lock) {
        pathOf(folders, id)?.joinToString(" / ") { it.name }
    }

    /** 按树顺序展开全部收藏夹，附带 `父 / 子` 名称路径。 */
    fun allFoldersWithPaths(): List<Pair<LuckyFavoriteFolder, String>> = synchronized(lock) {
        fun collect(
            list: List<LuckyFavoriteFolder>,
            prefix: String?
        ): List<Pair<LuckyFavoriteFolder, String>> = list.flatMap { folder ->
            val label = if (prefix == null) folder.name else "$prefix / ${folder.name}"
            listOf(folder to label) + collect(folder.folders, label)
        }
        collect(folders, null)
    }

    /** 新建收藏夹；[parentId] 为空时建在根级。名称为空或父收藏夹不存在时不创建。 */
    fun createFolder(
        name: String,
        color: String? = null,
        parentId: String? = null
    ): LuckyFavoriteFolder? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return null
        }
        val folder = LuckyFavoriteFolder(
            id = UUID.randomUUID().toString(),
            name = trimmed,
            color = color
        )
        synchronized(lock) {
            if (parentId == null) {
                folders = folders + folder
            } else {
                val next = updateFolder(folders, parentId) { parent ->
                    parent.copy(folders = parent.folders + folder)
                } ?: return null
                folders = next
            }
        }
        notifyListeners()
        return folder
    }

    /** 重命名收藏夹；名称无效或收藏夹不存在时返回 false。 */
    fun renameFolder(id: String, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return false
        }
        return updateFolder(id) { folder ->
            if (folder.name == trimmed) null else folder.copy(name = trimmed)
        }
    }

    /** 设置或清除收藏夹的颜色标记，颜色格式为 `#RRGGBB`。 */
    fun updateFolderColor(id: String, color: String?): Boolean =
        updateFolder(id) { folder ->
            if (folder.color == color) null else folder.copy(color = color)
        }

    /** 设置收藏夹图标；null 恢复默认文件夹图标。 */
    fun updateFolderIcon(id: String, icon: String?): Boolean =
        updateFolder(id) { folder ->
            if (folder.icon == icon) null else folder.copy(icon = icon)
        }

    /** 设置收藏夹名称的字体颜色；null 恢复跟随收藏夹颜色。 */
    fun updateFolderFontColor(id: String, color: String?): Boolean =
        updateFolder(id) { folder ->
            if (folder.fontColor == color) null else folder.copy(fontColor = color)
        }

    /** 设置收藏夹名称的字体样式；null 恢复默认加粗。 */
    fun updateFolderFontStyle(id: String, style: String?): Boolean =
        updateFolder(id) { folder ->
            if (folder.fontStyle == style) null else folder.copy(fontStyle = style)
        }

    /** 记录收藏夹展开状态；纯 UI 状态，不触发监听器重建。 */
    fun setFolderExpanded(id: String, expanded: Boolean) {
        synchronized(lock) {
            val next = updateFolder(folders, id) { folder ->
                if (folder.expanded == expanded) null else folder.copy(expanded = expanded)
            } ?: return
            folders = next
        }
    }

    /** 删除收藏夹（连同其中的子收藏夹与收藏项）。 */
    fun deleteFolder(id: String): Boolean {
        synchronized(lock) {
            val next = removeFolder(folders, id) ?: return false
            folders = next.first
        }
        notifyListeners()
        return true
    }

    /** 把接口加入收藏夹；同一收藏夹内相同方法只保留一份。 */
    fun addItem(folderId: String, item: LuckyFavoriteItem): Boolean {
        var added = false
        synchronized(lock) {
            val next = updateFolder(folders, folderId) { folder ->
                if (folder.items.any { it.key == item.key }) {
                    folder
                } else {
                    added = true
                    folder.copy(items = folder.items + item)
                }
            } ?: return false
            if (!added) {
                return false
            }
            folders = next
        }
        notifyListeners()
        return true
    }

    /** 从收藏夹移除接口；返回是否实际删除。 */
    fun removeItem(folderId: String, itemKey: String): Boolean {
        var removed = false
        synchronized(lock) {
            val next = updateFolder(folders, folderId) { folder ->
                val items = folder.items.filterNot { it.key == itemKey }
                if (items.size == folder.items.size) {
                    folder
                } else {
                    removed = true
                    folder.copy(items = items)
                }
            } ?: return false
            if (!removed) {
                return false
            }
            folders = next
        }
        notifyListeners()
        return true
    }

    /** 设置或清除收藏项的标记；[tag] 为 null 表示移除标记。 */
    fun updateItemTag(folderId: String, itemKey: String, tag: DebugCallTag?): Boolean {
        var updated = false
        synchronized(lock) {
            val next = updateFolder(folders, folderId) { folder ->
                var changed = false
                val items = folder.items.map { item ->
                    if (item.key == itemKey && item.tag != tag) {
                        changed = true
                        item.copy(tag = tag)
                    } else {
                        item
                    }
                }
                if (changed) {
                    updated = true
                    folder.copy(items = items)
                } else {
                    folder
                }
            } ?: return false
            if (!updated) {
                return false
            }
            folders = next
        }
        notifyListeners()
        return true
    }

    /**
     * 把接口移动到另一个收藏夹，或在同一收藏夹内调整顺序。
     *
     * [index] 是目标收藏夹中的插入位置（0 起）；为空时追加到末尾。
     * 目标收藏夹已有同一方法（跨收藏夹移动）时不移动。
     */
    fun moveItem(
        fromFolderId: String,
        toFolderId: String,
        itemKey: String,
        index: Int? = null
    ): Boolean {
        synchronized(lock) {
            val from = findFolder(folders, fromFolderId) ?: return false
            val item = from.items.firstOrNull { it.key == itemKey } ?: return false

            if (fromFolderId == toFolderId) {
                if (index == null) {
                    return false
                }
                val currentIndex = from.items.indexOfFirst { it.key == itemKey }
                val targetIndex = index.coerceIn(0, from.items.size - 1)
                if (currentIndex == targetIndex) {
                    return false
                }
                val items = from.items.toMutableList().apply {
                    removeAt(currentIndex)
                    add(targetIndex, item)
                }
                folders = updateFolder(folders, fromFolderId) { it.copy(items = items) }
                    ?: return false
            } else {
                val target = findFolder(folders, toFolderId) ?: return false
                if (target.items.any { it.key == itemKey }) {
                    return false
                }
                var next = updateFolder(folders, fromFolderId) { folder ->
                    folder.copy(items = folder.items.filterNot { it.key == itemKey })
                } ?: return false
                next = updateFolder(next, toFolderId) { folder ->
                    val items = folder.items.toMutableList()
                    items.add(index?.coerceIn(0, items.size) ?: items.size, item)
                    folder.copy(items = items)
                } ?: return false
                folders = next
            }
        }
        notifyListeners()
        return true
    }

    /**
     * 移动收藏夹（含其全部子收藏夹与收藏项）。
     *
     * [newParentId] 为空表示移动到根级；[index] 是目标父收藏夹中的插入位置。
     * 不允许移动到自身或自己的后代，否则会产生环。
     */
    fun moveFolder(folderId: String, newParentId: String?, index: Int? = null): Boolean {
        synchronized(lock) {
            val location = locationOf(folders, folderId) ?: return false
            if (newParentId != null) {
                findFolder(folders, newParentId) ?: return false
                // 不能移动到自身或自己的后代，否则会形成环
                if (newParentId == folderId ||
                    location.folder.findFolder(newParentId) != null
                ) {
                    return false
                }
            }
            if (location.parentId == newParentId &&
                (index == null || index == location.index)
            ) {
                return false
            }
            var insertIndex = index
            if (location.parentId == newParentId &&
                insertIndex != null && insertIndex > location.index
            ) {
                insertIndex -= 1
            }
            val removed = removeFolder(folders, folderId) ?: return false
            val moved = removed.second ?: return false
            folders = insertFolder(removed.first, newParentId, moved, insertIndex)
                ?: return false
        }
        notifyListeners()
        return true
    }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    override fun getState(): State = synchronized(lock) {
        State().apply {
            folders.addAll(this@LuckyFavoritesService.folders.map { it.toPersisted() })
        }
    }

    override fun loadState(state: State) {
        synchronized(lock) {
            folders = state.folders.map { it.toFolder() }
        }
        notifyListeners()
    }

    private fun notifyListeners() {
        listeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    /**
     * 递归更新收藏夹；[transform] 返回 null 表示该收藏夹无需修改。
     * 整棵树没有任何变化时返回 null，调用方据此跳过持久化与通知。
     */
    private fun updateFolder(
        list: List<LuckyFavoriteFolder>,
        id: String,
        transform: (LuckyFavoriteFolder) -> LuckyFavoriteFolder?
    ): List<LuckyFavoriteFolder>? {
        var changed = false
        val next = list.map { folder ->
            if (folder.id == id) {
                val updated = transform(folder)
                if (updated == null) {
                    folder
                } else {
                    changed = true
                    updated
                }
            } else if (folder.folders.isNotEmpty()) {
                val children = updateFolder(folder.folders, id, transform)
                if (children == null) {
                    folder
                } else {
                    changed = true
                    folder.copy(folders = children)
                }
            } else {
                folder
            }
        }
        return if (changed) next else null
    }

    private fun updateFolder(
        id: String,
        transform: (LuckyFavoriteFolder) -> LuckyFavoriteFolder?
    ): Boolean {
        synchronized(lock) {
            val next = updateFolder(folders, id, transform) ?: return false
            folders = next
        }
        notifyListeners()
        return true
    }

    private fun findFolder(
        list: List<LuckyFavoriteFolder>,
        id: String
    ): LuckyFavoriteFolder? {
        list.forEach { folder ->
            if (folder.id == id) {
                return folder
            }
            findFolder(folder.folders, id)?.let { return it }
        }
        return null
    }

    private fun locationOf(
        list: List<LuckyFavoriteFolder>,
        id: String,
        parentId: String? = null
    ): FolderLocation? {
        list.forEachIndexed { index, folder ->
            if (folder.id == id) {
                return FolderLocation(folder, parentId, index)
            }
            locationOf(folder.folders, id, folder.id)?.let { return it }
        }
        return null
    }

    /** 从根到目标收藏夹的路径；用于移动菜单展示层级。 */
    private fun pathOf(
        list: List<LuckyFavoriteFolder>,
        id: String
    ): List<LuckyFavoriteFolder>? {
        list.forEach { folder ->
            if (folder.id == id) {
                return listOf(folder)
            }
            pathOf(folder.folders, id)?.let { return listOf(folder) + it }
        }
        return null
    }

    private fun removeFolder(
        list: List<LuckyFavoriteFolder>,
        id: String
    ): Pair<List<LuckyFavoriteFolder>, LuckyFavoriteFolder?>? {
        for (index in list.indices) {
            val folder = list[index]
            if (folder.id == id) {
                val next = list.toMutableList().apply { removeAt(index) }
                return next to folder
            }
            val removed = removeFolder(folder.folders, id)
            if (removed != null) {
                val next = list.toMutableList()
                next[index] = folder.copy(folders = removed.first)
                return next to removed.second
            }
        }
        return null
    }

    private fun insertFolder(
        list: List<LuckyFavoriteFolder>,
        parentId: String?,
        folder: LuckyFavoriteFolder,
        index: Int?
    ): List<LuckyFavoriteFolder>? {
        if (parentId == null) {
            val next = list.toMutableList()
            next.add(index?.coerceIn(0, next.size) ?: next.size, folder)
            return next
        }
        var inserted = false
        val next = list.map { current ->
            when {
                current.id == parentId -> {
                    inserted = true
                    val children = current.folders.toMutableList()
                    children.add(index?.coerceIn(0, children.size) ?: children.size, folder)
                    current.copy(folders = children)
                }

                current.folders.isNotEmpty() -> {
                    val children = insertFolder(current.folders, parentId, folder, index)
                    if (children == null) {
                        current
                    } else {
                        inserted = true
                        current.copy(folders = children)
                    }
                }

                else -> current
            }
        }
        return if (inserted) next else null
    }

    private data class FolderLocation(
        val folder: LuckyFavoriteFolder,
        val parentId: String?,
        val index: Int
    )

    private fun LuckyFavoriteFolder.toPersisted(): PersistedFolder = PersistedFolder().apply {
        id = this@toPersisted.id
        name = this@toPersisted.name
        color = this@toPersisted.color
        icon = this@toPersisted.icon
        fontColor = this@toPersisted.fontColor
        fontStyle = this@toPersisted.fontStyle
        expanded = this@toPersisted.expanded
        items = this@toPersisted.items.map { it.toPersisted() }.toMutableList()
        folders = this@toPersisted.folders.map { it.toPersisted() }.toMutableList()
    }

    private fun PersistedFolder.toFolder(): LuckyFavoriteFolder = LuckyFavoriteFolder(
        id = id.ifBlank { UUID.randomUUID().toString() },
        name = name.ifBlank { "Favorites" },
        color = color,
        icon = icon,
        fontColor = fontColor,
        fontStyle = fontStyle,
        expanded = expanded,
        items = items.mapNotNull { it.toItem() },
        folders = folders.map { it.toFolder() }
    )

    private fun LuckyFavoriteItem.toPersisted(): PersistedItem = PersistedItem().apply {
        className = this@toPersisted.className
        methodName = this@toPersisted.methodName
        parameterTypes = this@toPersisted.parameterTypes.toMutableList()
        moduleName = this@toPersisted.moduleName
        componentTitle = this@toPersisted.componentTitle
        httpMethod = this@toPersisted.httpMethod
        path = this@toPersisted.path
        signature = this@toPersisted.signature
        tagText = this@toPersisted.tag?.text
        tagColor = this@toPersisted.tag?.color
        tagColorEnd = this@toPersisted.tag?.colorEnd
        addedAt = this@toPersisted.addedAt
    }

    private fun PersistedItem.toItem(): LuckyFavoriteItem? {
        if (className.isBlank() || methodName.isBlank()) {
            return null
        }
        val tag = tagText?.takeIf { it.isNotBlank() }?.let { text ->
            DebugCallTag(
                text = text,
                color = tagColor?.takeIf { it.isNotBlank() } ?: DebugCallTagColors.DEFAULT,
                colorEnd = tagColorEnd?.takeIf { it.isNotBlank() }
            )
        }
        return LuckyFavoriteItem(
            className = className,
            methodName = methodName,
            parameterTypes = parameterTypes.toList(),
            moduleName = moduleName,
            componentTitle = componentTitle,
            httpMethod = httpMethod,
            path = path,
            signature = signature,
            tag = tag,
            addedAt = addedAt
        )
    }

    companion object {
        fun getInstance(project: Project): LuckyFavoritesService = project.service()
    }
}
