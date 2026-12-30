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
 * 每个标签同时保存面板内的子页布局：已打开的结果页、选中页与统一分屏树
 * （方向 / 页面归属 / 活动页 / 分割比例），重建后按净化过的快照还原分屏。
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

        /**
         * 容器单例模式的 Bean 名（invokeMode=bean）；null 表示代理目标。
         *
         * 同一类既是 Lucky 组件又是容器 Bean 时两种目标各自占标签，
         * 恢复时据此重建 bean 模式；旧版本会话没有该字段，按代理恢复。
         */
        var beanName: String? = null

        /** 是否处于统一分屏模式；[layout] 非空时必为 true，恢复失败时作降级依据。 */
        var unifiedMode: Boolean = false

        /** 面板内选中页 id（含 Args 页）；-1 表示传统 Args 单页态。 */
        var selectedPage: Int = -1

        /** 已打开的结果页 id（Result/Script/Logs）；非统一模式也保存。 */
        var openedPages: MutableList<Int> = ArrayList()

        /** 统一分屏树；null 表示单窗格（未分屏）模式。 */
        var layout: PersistedSplitPane? = null
    }

    /**
     * 分屏树的纯数据快照：与运行时模型 [ResultSplitNode] 解耦，不含 splitter 引用。
     *
     * [orientation] 为 null 表示叶子窗格（便签组，读 [pages]/[activePage]）；
     * 非 null 表示分屏分支（读 [first]/[second]/[ratio]）。
     */
    class PersistedSplitPane {
        /** 分屏方向名："LEFT_RIGHT" / "TOP_BOTTOM"；null 表示叶子。 */
        var orientation: String? = null

        /** 分支分割比例；-1 表示未知，恢复时用默认值。 */
        var ratio: Float = -1f

        var first: PersistedSplitPane? = null
        var second: PersistedSplitPane? = null

        /** 叶子：窗格内便签组页 id，按界面顺序。 */
        var pages: MutableList<Int> = ArrayList()

        /** 叶子：窗格活动页 id；-1 或不在 [pages] 中时取首页。 */
        var activePage: Int = -1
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
