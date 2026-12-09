package com.luckyframework.idea.debug.ui

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/**
 * 调试代码编辑历史：Args 的 Java 代码与 Result Script 的版本快照。
 *
 * 按编辑器 key 分开记录（每个参数的 Java 代码、每个方法的 Script 各自独立），
 * 供右侧历史图标查看与当前代码对比。只保留最近 [MAX_ENTRIES] 个版本，
 * 连续相同内容不重复记录；文件位于项目 `.idea/lucky-debug-code-history.xml`。
 *
 * 版本节奏参照 IDEA 的 Local History：同一编辑会话内的连续输入合并进最新版本
 * （[MERGE_WINDOW_MILLIS] 窗口内只保留最终文本），隔开一段时间才生成新版本；
 * 基线、重置这类主动快照标记为 [Entry.pinned]，不会被后续编辑合并覆盖。
 */
@State(name = "LuckyDebugCodeHistory", storages = [Storage("lucky-debug-code-history.xml")])
@Service(Service.Level.PROJECT)
class DebugCodeHistoryStore : PersistentStateComponent<DebugCodeHistoryStore.State> {

    /** 一个历史版本：编辑后的完整文本与记录时间。 */
    class Entry(
        var text: String = "",
        var timestamp: Long = 0L,
        /** 基线/重置快照：始终保留，后续编辑不合并进这一条。 */
        var pinned: Boolean = false
    )

    class State(
        var histories: MutableMap<String, MutableList<Entry>> = LinkedHashMap()
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    /** 某个编辑器的历史版本，旧的在前。 */
    fun entriesOf(key: String): List<Entry> = state.histories[key].orEmpty().toList()

    /**
     * 记录一个版本。
     *
     * 与最新一条完全相同时跳过（防抖后重复灌入同一快照）；[mergeWindowMillis]
     * 大于 0 时，距最新版本不足该窗口的连续输入直接更新最新版本的内容（保留
     * 版本起点时间），行为与 IDEA Local History 的 ChangeList 一致；最新版本是
     * [Entry.pinned] 快照时总是追加，保证基线与重置版本可回看。
     * 超出上限时丢弃最旧的版本，内存占用随编辑次数保持有界。
     */
    fun record(
        key: String,
        text: String,
        timestamp: Long = System.currentTimeMillis(),
        mergeWindowMillis: Long = 0L,
        pinned: Boolean = false
    ) {
        if (text.isBlank()) {
            return
        }
        val entries = state.histories.getOrPut(key) { ArrayList() }
        val last = entries.lastOrNull()
        if (last?.text == text) {
            return
        }
        val mergeable = last != null &&
            !last.pinned &&
            timestamp >= last.timestamp &&
            timestamp - last.timestamp < mergeWindowMillis
        if (mergeable) {
            // 同一编辑会话：只保留最终文本，版本起点时间不变
            last.text = text
            return
        }
        entries.add(Entry(text, timestamp, pinned))
        while (entries.size > MAX_ENTRIES) {
            entries.removeAt(0)
        }
    }

    fun clear(key: String) {
        state.histories.remove(key)
    }

    companion object {

        const val MAX_ENTRIES = 30

        /**
         * 连续编辑的合并窗口：5 分钟内的输入视为同一编辑会话，与 IDEA
         * Local History 的 ChangeList 生命周期一致，避免每几秒产生一条版本。
         */
        const val MERGE_WINDOW_MILLIS = 5 * 60 * 1000L

        fun getInstance(project: Project): DebugCodeHistoryStore = project.service()
    }
}
