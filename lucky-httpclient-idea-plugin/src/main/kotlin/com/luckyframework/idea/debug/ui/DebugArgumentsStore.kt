package com.luckyframework.idea.debug.ui

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.luckyframework.idea.debug.history.DebugCallArgumentMode
import com.luckyframework.idea.debug.invoke.DebugLabelMode

/**
 * 调试页 Args 的项目级存储。
 *
 * 与 Result Script 保持一致：按 `类名#方法签名` 保存每个方法的参数输入
 * （当前模式 + Form/Json/Label 原始值），重载方法各自独立，切换调试标签
 * 或重启 IDE 后恢复。文件位于 `.idea/lucky-debug-arguments.xml`。
 */
@State(name = "LuckyDebugArgumentsSettings", storages = [Storage("lucky-debug-arguments.xml")])
@Service(Service.Level.PROJECT)
class DebugArgumentsStore : PersistentStateComponent<DebugArgumentsStore.State> {

    class State {
        var entries: MutableList<PersistedArguments> = ArrayList()
    }

    /** 单个方法的参数快照；未使用的模式的字段保持空。 */
    class PersistedArguments {
        var key: String = ""
        var mode: String = DebugCallArgumentMode.FORM.name
        var formValues: MutableMap<String, String> = LinkedHashMap()
        var jsonArguments: String = ""
        var labelArguments: MutableList<PersistedLabelInput> = ArrayList()

        /** 是否有用户输入；只有默认模板时不需要持久化。 */
        fun hasContent(): Boolean =
            formValues.values.any { it.isNotBlank() } ||
                jsonArguments.isNotBlank() ||
                labelArguments.any { it.text.isNotBlank() }
    }

    /** Label 模式单参数的持久化表单；模式以枚举名保存，版本变化时可回退默认值。 */
    class PersistedLabelInput {
        var index: Int = 0
        var mode: String = DebugLabelMode.SIMPLE.name
        var text: String = ""
    }

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    /** 指定方法的参数快照；没有保存过时返回 null。 */
    fun argumentsOf(key: String): PersistedArguments? =
        state.entries.firstOrNull { it.key == key }

    /** 保存参数快照；[arguments] 为 null 时删除该方法的条目。 */
    fun putArguments(key: String, arguments: PersistedArguments?) {
        state.entries.removeAll { it.key == key }
        if (arguments != null) {
            arguments.key = key
            state.entries.add(arguments)
        }
    }

    companion object {
        fun getInstance(project: Project): DebugArgumentsStore = project.service()
    }
}
