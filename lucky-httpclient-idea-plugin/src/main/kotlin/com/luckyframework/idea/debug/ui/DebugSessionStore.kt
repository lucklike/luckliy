package com.luckyframework.idea.debug.ui

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/**
 * 调试页会话状态的项目级存储。
 *
 * 保存打开的调试标签（按标签栏当前顺序）与当前选中的标签；标签用模块名 +
 * 类名 + 方法 + 参数类型定位，重启 IDE 后据此反查 PSI 并重建调试页。
 * 参数与 Script 分别由 [DebugArgumentsStore] 和 [DebugScriptStore] 恢复。
 * 文件位于 `.idea/lucky-debug-session.xml`。
 */
@State(name = "LuckyDebugSessionSettings", storages = [Storage("lucky-debug-session.xml")])
@Service(Service.Level.PROJECT)
class DebugSessionStore : PersistentStateComponent<DebugSessionStore.State> {

    class State {
        var openTabs: MutableList<PersistedDebugTab> = ArrayList()
        var selectedTab: String? = null
    }

    /** 一个已打开调试标签的最小定位信息；展示字段重新从 PSI 解析。 */
    class PersistedDebugTab {
        var moduleName: String = ""
        var className: String = ""
        var methodName: String = ""
        var parameterTypes: MutableList<String> = ArrayList()
    }

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    /** 上次关闭时打开的调试标签，按标签栏顺序返回。 */
    fun tabs(): List<PersistedDebugTab> = state.openTabs.toList()

    /** 上次选中的调试标签 key；没有选中记录时为 null。 */
    fun selectedTabKey(): String? = state.selectedTab

    /** 整体更新会话；[selectedTabKey] 为 null 表示不保存选中项。 */
    fun update(tabs: List<PersistedDebugTab>, selectedTabKey: String?) {
        state.openTabs = tabs.toMutableList()
        state.selectedTab = selectedTabKey
    }

    companion object {
        fun getInstance(project: Project): DebugSessionStore = project.service()
    }
}
