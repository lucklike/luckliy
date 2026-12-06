package com.luckyframework.idea.debug.ui

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/**
 * 调试 Result 处理脚本的项目级存储。
 *
 * 脚本按 `类名#方法签名` 保存：同一接口重载方法各自独立，切换调试标签
 * 或重启 IDE 后仍能恢复。文件位于项目 `.idea/lucky-debug-scripts.xml`，
 * 会随项目配置一起持久化。
 */
@State(name = "LuckyDebugScriptSettings", storages = [Storage("lucky-debug-scripts.xml")])
@Service(Service.Level.PROJECT)
class DebugScriptStore : PersistentStateComponent<DebugScriptStore.State> {

    data class State(
        var scripts: MutableMap<String, String> = LinkedHashMap()
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    fun scriptOf(key: String): String? = state.scripts[key]

    fun putScript(key: String, script: String) {
        if (script.isBlank()) {
            state.scripts.remove(key)
        } else {
            state.scripts[key] = script
        }
    }

    companion object {
        fun getInstance(project: Project): DebugScriptStore = project.service()
    }
}
