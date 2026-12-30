package com.luckyframework.idea.debug.history

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * 方法调用历史的项目级存储。
 *
 * 记录按调用完成时间倒序保存，最多保留 [MAX_RECORDS] 条；超出后丢弃最旧的
 * 记录。记录随项目持久化到 `.idea/lucky-debug-history.xml`，重启 IDE 后仍可
 * 查看，并能在重新打开方法时把参数与 Result Script 带回调试页。
 *
 * 参数、结果与脚本都按原文持久化，不做长度截断；大结果会让项目配置
 * 文件相应变大。注册/注销监听器都在 EDT 上完成，通知本身可能来自任意
 * 线程，UI 监听器需要自行切回 EDT。
 */
@State(name = "LuckyDebugCallHistory", storages = [Storage("lucky-debug-history.xml")])
@Service(Service.Level.PROJECT)
class DebugCallHistoryService(private val project: Project) :
    PersistentStateComponent<DebugCallHistoryService.State> {

    /**
     * XML 持久化状态。
     *
     * 使用可变 DTO 而不是 [DebugCallRecord]：平台 XML 序列化要求无参构造与
     * 可变属性；DTO 转换集中在 [toPersisted]/[toRecord]，UI 只消费不可变模型。
     */
    class State {
        var records: MutableList<PersistedRecord> = ArrayList()
    }

    /** 单条记录的持久化表单。 */
    class PersistedRecord {
        var id: Long = 0
        var timestampMillis: Long = 0
        var moduleName: String = ""
        var className: String = ""
        var methodName: String = ""
        var parameterTypes: MutableList<String> = ArrayList()
        /** 组件视角的参数类型，只用于详情展示；旧版本历史没有该字段。 */
        var parameterDisplayTypes: MutableList<String> = ArrayList()
        /** 参数名，顺序与 [parameterTypes] 一致；旧版本历史没有该字段。 */
        var parameterNames: MutableList<String> = ArrayList()
        var httpMethod: String? = null
        var requestPath: String? = null
        /** 组件级地址前缀；旧版本历史没有该字段，读取后为 null。 */
        var baseUrl: String? = null
        var argumentMode: String = DebugCallArgumentMode.FORM.name
        var formValues: MutableMap<String, String> = LinkedHashMap()
        var jsonArguments: String? = null
        var labelArguments: MutableList<PersistedLabelInput> = ArrayList()
        var argumentsText: String = ""
        var scriptSource: String? = null
        var success: Boolean = false
        var status: String = ""
        var elapsedMs: Long = 0
        /** 准备阶段与方法执行耗时；旧版本历史没有这两个字段，读取后为 -1。 */
        var prepareMs: Long = -1
        var executeMs: Long = -1
        /** 结果编码耗时；旧版本历史没有该字段，读取后为 -1。 */
        var encodeMs: Long = -1
        /** 本次调用前容器启动耗时；调用时容器已就绪或旧记录为 -1。 */
        var startupMs: Long = -1
        /** 容器单例模式的 Bean 名；旧版本历史没有该字段，读取后为 null（代理调用）。 */
        var beanName: String? = null
        var returnType: String? = null
        var resultKind: String? = null
        var resultText: String = ""
        var truncated: Boolean = false
        /** 用户标记文案、胶囊底色与渐变结束色；未标记时都为 null。 */
        var tagText: String? = null
        var tagColor: String? = null
        var tagColorEnd: String? = null
    }

    /** Label 模式单参数的持久化表单；模式以枚举名保存，版本变化时可回退默认值。 */
    class PersistedLabelInput {
        var index: Int = 0
        var mode: String = DebugLabelMode.SIMPLE.name
        var text: String = ""
    }

    private val lock = Any()

    /** 内存中的不可变记录，最新在前；与 [state].records 保持同序同量。 */
    private val records = ArrayDeque<DebugCallRecord>()

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val nextId = AtomicLong(1L)

    private var state = State()

    /** 为下一次调用分配记录 id；与写入顺序无关，仅用于 UI 定位。 */
    fun newRecordId(): Long = nextId.getAndIncrement()

    /** 当前全部记录的只读快照，最新在前。 */
    fun snapshot(): List<DebugCallRecord> = synchronized(lock) { records.toList() }

    /**
     * 追加一条记录并通知监听器。
     *
     * 同一方法、同一份参数与同一份 Script 只保留最新一条：插入前先删除
     * 命中的旧记录，新记录覆盖旧结果与时间。旧记录上的用户标记会转移到
     * 新记录，避免重复执行同一调用后丢失手工分类。
     */
    fun record(record: DebugCallRecord) {
        synchronized(lock) {
            val replaced = records.filter { it.hasSameInvocation(record) }
            val replacedIds = replaced.mapTo(HashSet()) { it.id }
            if (replacedIds.isNotEmpty()) {
                records.removeAll { it.id in replacedIds }
                state.records.removeAll { it.id in replacedIds }
            }
            val incoming = if (record.tag == null) {
                replaced.firstNotNullOfOrNull { it.tag }
                    ?.let { record.copy(tag = it) }
                    ?: record
            } else {
                record
            }
            records.addFirst(incoming)
            state.records.add(0, incoming.toPersisted())
            while (records.size > MAX_RECORDS) {
                records.removeLast()
                if (state.records.isNotEmpty()) {
                    state.records.removeAt(state.records.size - 1)
                }
            }
        }
        notifyListeners()
    }

    /**
     * 按 id 删除记录（单条、日期分组或模块分组共用）。
     *
     * 内存记录与持久化状态同步移除；没有实际删除时不触发通知。
     */
    fun remove(ids: Set<Long>) {
        if (ids.isEmpty()) {
            return
        }
        synchronized(lock) {
            val removed = records.removeAll { it.id in ids }
            state.records.removeAll { it.id in ids }
            if (!removed) {
                return
            }
        }
        notifyListeners()
    }

    /**
     * 设置或清除单条记录的标记。
     *
     * 标记只属于展示层，不参与去重；[tag] 为 null 时清除标记。
     * 记录不存在或标记没有变化时不通知监听器。
     */
    fun updateTag(id: Long, tag: DebugCallTag?) {
        synchronized(lock) {
            val index = records.indexOfFirst { it.id == id }
            if (index < 0) {
                return
            }
            val record = records[index]
            if (record.tag == tag) {
                return
            }
            records[index] = record.copy(tag = tag)
            val stateIndex = state.records.indexOfFirst { it.id == id }
            if (stateIndex >= 0) {
                state.records[stateIndex].tagText = tag?.text
                state.records[stateIndex].tagColor = tag?.color
                state.records[stateIndex].tagColorEnd = tag?.colorEnd
            }
        }
        notifyListeners()
    }

    /** 清空全部记录并通知监听器。 */
    fun clear() {
        synchronized(lock) {
            if (records.isEmpty() && state.records.isEmpty()) {
                return
            }
            records.clear()
            state.records.clear()
        }
        notifyListeners()
    }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    override fun getState(): State = synchronized(lock) {
        // 平台可能在保存线程读取返回值：复制列表，避免与 record/clear 并发修改
        State().apply { records.addAll(this@DebugCallHistoryService.state.records) }
    }

    override fun loadState(state: State) {
        synchronized(lock) {
            this.state = state
            records.clear()
            state.records.forEach { records.addLast(it.toRecord()) }
            // 重启后从已加载记录的最大 id 续号，避免新记录与旧记录 id 冲突
            nextId.set((state.records.maxOfOrNull { it.id } ?: 0L) + 1)
        }
        notifyListeners()
    }

    private fun notifyListeners() {
        listeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    private fun DebugCallRecord.toPersisted(): PersistedRecord = PersistedRecord().apply {
        id = this@toPersisted.id
        timestampMillis = this@toPersisted.timestampMillis
        moduleName = this@toPersisted.moduleName
        className = this@toPersisted.className
        methodName = this@toPersisted.methodName
        parameterTypes = this@toPersisted.parameterTypes.toMutableList()
        parameterDisplayTypes = this@toPersisted.parameterDisplayTypes.toMutableList()
        parameterNames = this@toPersisted.parameterNames.toMutableList()
        httpMethod = this@toPersisted.httpMethod
        requestPath = this@toPersisted.requestPath
        baseUrl = this@toPersisted.baseUrl
        argumentMode = this@toPersisted.argumentMode.name
        formValues = LinkedHashMap(this@toPersisted.formValues)
        jsonArguments = this@toPersisted.jsonArguments
        labelArguments = this@toPersisted.labelArguments.map { input ->
            PersistedLabelInput().apply {
                index = input.index
                mode = input.mode.name
                text = input.text
            }
        }.toMutableList()
        argumentsText = this@toPersisted.argumentsText
        scriptSource = this@toPersisted.scriptSource
        success = this@toPersisted.success
        status = this@toPersisted.status
        elapsedMs = this@toPersisted.elapsedMs
        prepareMs = this@toPersisted.prepareMs
        executeMs = this@toPersisted.executeMs
        encodeMs = this@toPersisted.encodeMs
        startupMs = this@toPersisted.startupMs
        returnType = this@toPersisted.returnType
        resultKind = this@toPersisted.resultKind
        resultText = this@toPersisted.resultText
        // 新记录不再截断，旧历史的 truncated 标记原样保留，详情页仍会提示
        truncated = this@toPersisted.truncated
        beanName = this@toPersisted.beanName
        tagText = this@toPersisted.tag?.text
        tagColor = this@toPersisted.tag?.color
        tagColorEnd = this@toPersisted.tag?.colorEnd
    }

    private fun PersistedRecord.toRecord(): DebugCallRecord = DebugCallRecord(
        id = id,
        timestampMillis = timestampMillis,
        moduleName = moduleName,
        className = className,
        methodName = methodName,
        parameterTypes = parameterTypes.toList(),
        // 旧版本记录没有展示类型，保留空列表，展示时回退 parameterTypes
        parameterDisplayTypes = parameterDisplayTypes.toList(),
        parameterNames = parameterNames.toList(),
        httpMethod = httpMethod,
        requestPath = requestPath,
        baseUrl = baseUrl,
        argumentMode = runCatching {
            DebugCallArgumentMode.valueOf(argumentMode)
        }.getOrDefault(DebugCallArgumentMode.FORM),
        formValues = LinkedHashMap(formValues),
        jsonArguments = jsonArguments,
        labelArguments = labelArguments.map { input -> input.toLabelInput() },
        argumentsText = argumentsText,
        scriptSource = scriptSource,
        success = success,
        status = status,
        elapsedMs = elapsedMs,
        prepareMs = prepareMs,
        executeMs = executeMs,
        encodeMs = encodeMs,
        startupMs = startupMs,
        returnType = returnType,
        resultKind = resultKind,
        resultText = resultText,
        truncated = truncated,
        beanName = beanName,
        // 旧版本历史没有标记字段；文案缺失时视为未标记
        tag = tagText?.takeIf { it.isNotBlank() }?.let {
            DebugCallTag(
                text = it,
                color = tagColor.orEmpty(),
                colorEnd = tagColorEnd?.takeIf { end -> end.isNotBlank() }
            )
        }
    )

    private fun PersistedLabelInput.toLabelInput(): DebugLabelInput = DebugLabelInput(
        index = index,
        mode = runCatching { DebugLabelMode.valueOf(mode) }.getOrDefault(DebugLabelMode.SIMPLE),
        text = text
    )

    companion object {
        /** 保留的记录条数上限：足够回看多轮调试，同时限制内存与文件体积。 */
        const val MAX_RECORDS = 500

        fun getInstance(project: Project): DebugCallHistoryService = project.service()
    }
}
