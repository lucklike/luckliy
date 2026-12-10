package com.luckyframework.idea.debug.ui

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.luckyframework.idea.debug.protocol.DebugProtocol

/**
 * 调试页调用超时的项目级存储。
 *
 * 与 Args / Script 保持一致：按 `类名#方法签名` 保存每个方法的调用超时
 * （秒），重载方法各自独立，重启 IDE 后恢复；没有保存过的方法沿用全局
 * 默认超时，全局超时未设置时回退
 * [DebugProtocol.DEFAULT_TIMEOUT_SECONDS]。文件位于
 * `.idea/lucky-debug-timeout.xml`。
 */
@State(name = "LuckyDebugTimeoutSettings", storages = [Storage("lucky-debug-timeout.xml")])
@Service(Service.Level.PROJECT)
class DebugTimeoutStore : PersistentStateComponent<DebugTimeoutStore.State> {

    class State {
        var entries: MutableList<PersistedTimeout> = ArrayList()

        /** 全局默认超时（秒）；未单独设置超时的方法使用该值。 */
        var globalSeconds: Int = DebugProtocol.DEFAULT_TIMEOUT_SECONDS
    }

    /** 单个方法的超时配置。 */
    class PersistedTimeout {
        var key: String = ""
        var seconds: Int = DebugProtocol.DEFAULT_TIMEOUT_SECONDS
    }

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    /** 指定方法的超时秒数；没有保存过时返回 null，由调用方回退全局默认值。 */
    fun timeoutSecondsOf(key: String): Int? =
        state.entries.firstOrNull { it.key == key }?.seconds

    /** 全局默认超时秒数；旧配置文件没有该字段时回退协议默认值。 */
    fun globalTimeoutSeconds(): Int =
        state.globalSeconds.takeIf { it > 0 } ?: DebugProtocol.DEFAULT_TIMEOUT_SECONDS

    /** 保存全局默认超时秒数；对所有未单独设置超时的方法生效。 */
    fun putGlobalTimeoutSeconds(seconds: Int) {
        state.globalSeconds = seconds
    }

    /** 保存超时秒数；同一方法再次保存时整体替换，不产生重复条目。 */
    fun putTimeoutSeconds(key: String, seconds: Int) {
        state.entries.removeAll { it.key == key }
        state.entries.add(PersistedTimeout().apply {
            this.key = key
            this.seconds = seconds
        })
    }

    /** 删除某个方法的超时配置，回到默认值。 */
    fun reset(key: String) {
        state.entries.removeAll { it.key == key }
    }

    companion object {
        fun getInstance(project: Project): DebugTimeoutStore = project.service()
    }
}
