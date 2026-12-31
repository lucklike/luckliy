package com.luckyframework.idea.debug.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * 方法调用历史的项目级存储。
 *
 * 记录按调用完成时间倒序保存，最多保留 [MAX_RECORDS] 条；超出后丢弃最旧的
 * 记录。项目 XML（`.idea/lucky-debug-history.xml`）**只保存元数据**：
 * 类名/方法名/参数类型、请求行、耗时、状态、Bean、tag、参数字符串指纹、脚本
 * 指纹、结果字符数与外置正文文件名。所有大字段（参数原文、脚本、结果正文、
 * formValues、labelArguments）合并成一条 [DebugCallPayload] 落到 system path
 * 下的 `<recordId>.payload` 文件里，UI 通过 [loadPayload] 按需拉回并走 LRU 缓存。
 *
 * 该设计让项目 XML 尺寸稳定在 KB 级，与返回值体积解耦：
 * - 平台保存/加载 XML 时不再触碰 GB 级字符串；
 * - 项目打开时不会把 500 条 × 大结果一次性搬进堆；
 * - 详情、对比、Bundle 还原都按需读盘，同一 record 在 [PAYLOAD_CACHE_SIZE] 窗口内命中缓存。
 *
 * **容量治理**：
 * - 单条结果超过 [MAX_RESULT_HARD_CAP_CHARS] 时在工厂侧截断并置 `truncated`；
 * - [record] 淘汰、[remove]、[clear] 与孤儿扫描都会异步删除对应 payload 文件；
 * - 项目 [loadState] 后后台跑一次孤儿扫描，清掉上次进程被杀时未删干净的残留。
 *
 * 注册/注销监听器都在 EDT 上完成，通知本身可能来自任意线程，UI 监听器需要
 * 自行切回 EDT。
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

    /**
     * 单条记录的持久化表单：只保留元数据与外置正文引用，不再内联 args/script/result。
     *
     * 参数字段与脚本字段现都在 payload 文件里；去重靠 [argumentFingerprint]
     * 与 [scriptFingerprint]，UI 需要正文时通过 [loadPayload] 拿。
     */
    class PersistedRecord {
        var id: Long = 0
        var timestampMillis: Long = 0
        var moduleName: String = ""
        var className: String = ""
        var methodName: String = ""
        var parameterTypes: MutableList<String> = ArrayList()
        /** 组件视角的参数类型，只用于详情展示。 */
        var parameterDisplayTypes: MutableList<String> = ArrayList()
        /** 参数名，顺序与 [parameterTypes] 一致。 */
        var parameterNames: MutableList<String> = ArrayList()
        var httpMethod: String? = null
        var requestPath: String? = null
        /** 组件级地址前缀。 */
        var baseUrl: String? = null
        var argumentMode: String = DebugCallArgumentMode.FORM.name
        var success: Boolean = false
        var status: String = ""
        var elapsedMs: Long = 0
        /** 准备阶段与方法执行耗时；-1 表示旧 launcher 未回传。 */
        var prepareMs: Long = -1
        var executeMs: Long = -1
        /** 结果编码耗时；-1 表示旧 launcher 未回传。 */
        var encodeMs: Long = -1
        /** 本次调用前容器启动耗时；调用时容器已就绪或旧记录为 -1。 */
        var startupMs: Long = -1
        /** 容器单例模式的 Bean 名；null 表示代理调用。 */
        var beanName: String? = null
        var returnType: String? = null
        var resultKind: String? = null
        /** 大字段外置文件名，相对 [DebugCallHistoryBlobStore.root]。 */
        var payloadFile: String = ""
        /** 参数字符串 64 位指纹；`hasSameInvocation` 按它判断。 */
        var argumentFingerprint: Long = 0
        /** 脚本原文 64 位指纹。 */
        var scriptFingerprint: Long = 0
        /** 结果正文字符数；表格、Copy 按钮可用态据此判断，无需读文件。 */
        var resultSizeChars: Int = 0
        var truncated: Boolean = false
        /** 用户标记文案、胶囊底色与渐变结束色；未标记时都为 null。 */
        var tagText: String? = null
        var tagColor: String? = null
        var tagColorEnd: String? = null
    }

    private val lock = Any()

    /** 内存中的不可变记录，最新在前；与 [state].records 保持同序同量。 */
    private val records = ArrayDeque<DebugCallRecord>()

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val nextId = AtomicLong(1L)

    private var state = State()

    /** 大字段外置目录；首次访问时按 project basePath 派生。 */
    private val store: DebugCallHistoryBlobStore by lazy { DebugCallHistoryBlobStore.forProject(project) }

    /**
     * Payload 的 LRU 缓存。
     *
     * DetailPanel / ComparePanel / Bundle / Arguments 打开同一条记录时会
     * 多次访问 payload（args + script + result + formValues + labelArguments），
     * 缓存在 [PAYLOAD_CACHE_SIZE] 窗口内避免反复读盘；淘汰最旧的一条。
     */
    private val payloadCache = object : LinkedHashMap<Long, DebugCallPayload>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, DebugCallPayload>?): Boolean =
            size > PAYLOAD_CACHE_SIZE
    }

    /** 为下一次调用分配记录 id；与写入顺序无关，仅用于 UI 定位。 */
    fun newRecordId(): Long = nextId.getAndIncrement()

    /** 当前全部记录的只读快照，最新在前。 */
    fun snapshot(): List<DebugCallRecord> = synchronized(lock) { records.toList() }

    /**
     * 追加一条记录并通知监听器。
     *
     * 工厂产出的 record 里 [DebugCallRecord.payloadFile] 为空占位；写入前
     * 先把 payload 序列化到 `<recordId>.payload`，再把文件名回填到 record 与
     * DTO。同一方法、同一份参数与同一份 Script（按 fingerprint 判定）只保留
     * 最新一条：插入前先删除命中的旧记录，新记录覆盖旧结果与时间；旧记录
     * 上的用户标记会转移到新记录。
     *
     * 淘汰或替换下来的旧 payload 文件在锁外异步删除。
     */
    fun record(record: DebugCallRecord, payload: DebugCallPayload) {
        val fileName = store.writePayload(record.id, payload)
        val persistedRecord = record.copy(payloadFile = fileName)
        val evictedFiles = ArrayList<String>()
        val evictedIds = ArrayList<Long>()
        synchronized(lock) {
            val replaced = records.filter { it.hasSameInvocation(persistedRecord) }
            val replacedIds = replaced.mapTo(HashSet()) { it.id }
            if (replacedIds.isNotEmpty()) {
                records.removeAll { it.id in replacedIds }
                state.records.removeAll { it.id in replacedIds }
                replaced.mapNotNullTo(evictedFiles) { it.payloadFile.takeIf(String::isNotEmpty) }
                evictedIds += replacedIds
            }
            val incoming = if (persistedRecord.tag == null) {
                replaced.firstNotNullOfOrNull { it.tag }
                    ?.let { persistedRecord.copy(tag = it) }
                    ?: persistedRecord
            } else {
                persistedRecord
            }
            records.addFirst(incoming)
            state.records.add(0, incoming.toPersisted())
            while (records.size > MAX_RECORDS) {
                val last = records.removeLast()
                last.payloadFile.takeIf(String::isNotEmpty)?.let { evictedFiles += it }
                evictedIds += last.id
                if (state.records.isNotEmpty()) {
                    state.records.removeAt(state.records.size - 1)
                }
            }
            // 新写入的 payload 直接进缓存，UI 打开详情时无需再读盘
            payloadCache.remove(incoming.id)
            payloadCache[incoming.id] = payload
            evictedIds.filter { it != incoming.id }.forEach { payloadCache.remove(it) }
        }
        // 同 id 命中时新写的 fileName 与淘汰记录的 payloadFile 相同，不能反过来删掉自己
        evictedFiles.remove(fileName)
        if (evictedFiles.isNotEmpty()) deleteFilesInBackground(evictedFiles)
        notifyListeners()
    }

    /**
     * 按 id 删除记录（单条、日期分组或模块分组共用）。
     *
     * 内存记录与持久化状态同步移除；关联的 payload 文件在锁外异步删除。
     * 没有实际删除时不触发通知。
     */
    fun remove(ids: Set<Long>) {
        if (ids.isEmpty()) {
            return
        }
        val deletedFiles = ArrayList<String>()
        val removed = synchronized(lock) {
            records.filter { it.id in ids }.mapNotNullTo(deletedFiles) { it.payloadFile.takeIf(String::isNotEmpty) }
            val anyRemoved = records.removeAll { it.id in ids }
            state.records.removeAll { it.id in ids }
            ids.forEach { payloadCache.remove(it) }
            anyRemoved
        }
        if (!removed) {
            return
        }
        if (deletedFiles.isNotEmpty()) deleteFilesInBackground(deletedFiles)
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

    /** 清空全部记录并通知监听器；关联 payload 文件异步删除。 */
    fun clear() {
        val files = ArrayList<String>()
        synchronized(lock) {
            if (records.isEmpty() && state.records.isEmpty()) {
                return
            }
            state.records.mapNotNullTo(files) { it.payloadFile.takeIf(String::isNotEmpty) }
            records.clear()
            state.records.clear()
            payloadCache.clear()
        }
        if (files.isNotEmpty()) deleteFilesInBackground(files)
        notifyListeners()
    }

    /**
     * 读取记录的完整 payload（args / script / result / formValues / labelArguments）。
     *
     * 命中缓存时 O(1) 返回；否则从磁盘读一次并放入 LRU。文件缺失或解码失败
     * 返回空 payload，UI 按未快照展示，不会抛异常打断渲染。
     */
    fun loadPayload(record: DebugCallRecord): DebugCallPayload {
        synchronized(lock) {
            payloadCache[record.id]?.let { return it }
        }
        val fileName = record.payloadFile
        val loaded = if (fileName.isEmpty()) DebugCallPayload() else store.readPayload(fileName)
        synchronized(lock) { payloadCache[record.id] = loaded }
        return loaded
    }

    /**
     * 不触发读盘的缓存探测：命中 LRU 返回已缓存 payload，否则返回 null。
     *
     * 供 UI 判断能否在 EDT 上即时渲染正文——未命中且正文很大时应改走后台读盘，
     * 避免 `Files.readAllBytes` 阻塞 EDT。
     */
    fun peekCachedPayload(record: DebugCallRecord): DebugCallPayload? =
        synchronized(lock) { payloadCache[record.id] }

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
            payloadCache.clear()
            state.records.forEach { records.addLast(it.toRecord()) }
            // 重启后从已加载记录的最大 id 续号，避免新记录与旧记录 id 冲突
            nextId.set((state.records.maxOfOrNull { it.id } ?: 0L) + 1)
        }
        notifyListeners()
        // 孤儿扫描放到后台，不阻塞项目打开
        runMaintenanceAsync()
    }

    /**
     * 后台维护：清掉 XML 未引用的孤儿 payload 文件。
     *
     * 单元测试里可以直接同步调用，避免与 executeOnPooledThread 竞争。
     */
    internal fun runMaintenance() {
        pruneOrphanBlobs()
    }

    private fun runMaintenanceAsync() {
        val app = ApplicationManager.getApplication() ?: return
        app.executeOnPooledThread { runMaintenance() }
    }

    /** 删除 XML 中不再引用的孤儿文件；应对上次进程被杀导致 remove 未删干净的场景。 */
    private fun pruneOrphanBlobs() {
        val referenced = synchronized(lock) {
            records.mapNotNullTo(HashSet()) { it.payloadFile.takeIf(String::isNotEmpty) }
        }
        val orphans = store.listFileNames() - referenced
        if (orphans.isEmpty()) {
            return
        }
        deleteFilesInBackground(orphans.toList())
    }

    private fun deleteFilesInBackground(files: List<String>) {
        val app = ApplicationManager.getApplication()
        if (app == null || app.isHeadlessEnvironment) {
            // 单元测试或工具窗未启动时直接同步删，避免用例等待后台线程
            files.forEach { store.delete(it) }
            return
        }
        app.executeOnPooledThread { files.forEach { store.delete(it) } }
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
        success = this@toPersisted.success
        status = this@toPersisted.status
        elapsedMs = this@toPersisted.elapsedMs
        prepareMs = this@toPersisted.prepareMs
        executeMs = this@toPersisted.executeMs
        encodeMs = this@toPersisted.encodeMs
        startupMs = this@toPersisted.startupMs
        returnType = this@toPersisted.returnType
        resultKind = this@toPersisted.resultKind
        payloadFile = this@toPersisted.payloadFile
        argumentFingerprint = this@toPersisted.argumentFingerprint
        scriptFingerprint = this@toPersisted.scriptFingerprint
        resultSizeChars = this@toPersisted.resultSizeChars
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
        // 无展示类型时保留空列表，展示层回退 parameterTypes
        parameterDisplayTypes = parameterDisplayTypes.toList(),
        parameterNames = parameterNames.toList(),
        httpMethod = httpMethod,
        requestPath = requestPath,
        baseUrl = baseUrl,
        argumentMode = runCatching {
            DebugCallArgumentMode.valueOf(argumentMode)
        }.getOrDefault(DebugCallArgumentMode.FORM),
        success = success,
        status = status,
        elapsedMs = elapsedMs,
        prepareMs = prepareMs,
        executeMs = executeMs,
        encodeMs = encodeMs,
        startupMs = startupMs,
        returnType = returnType,
        resultKind = resultKind,
        truncated = truncated,
        beanName = beanName,
        payloadFile = payloadFile,
        argumentFingerprint = argumentFingerprint,
        scriptFingerprint = scriptFingerprint,
        resultSizeChars = resultSizeChars,
        // 文案缺失时视为未标记
        tag = tagText?.takeIf { it.isNotBlank() }?.let {
            DebugCallTag(
                text = it,
                color = tagColor.orEmpty(),
                colorEnd = tagColorEnd?.takeIf { end -> end.isNotBlank() }
            )
        }
    )

    companion object {
        /** 保留的记录条数上限：足够回看多轮调试，同时限制内存与文件体积。 */
        const val MAX_RECORDS = 500

        /**
         * 单条结果正文的硬上限；超过即在工厂侧截断并置 `truncated`。
         * 100 MiB 足够覆盖任何合理的返回值，又能防止死循环日志把磁盘吃爆。
         */
        const val MAX_RESULT_HARD_CAP_CHARS = 100 * 1024 * 1024

        /** Payload LRU 缓存条数，够覆盖一次 Compare 视图（最多 4 条）+ 若干条详情页来回。 */
        private const val PAYLOAD_CACHE_SIZE = 12

        fun getInstance(project: Project): DebugCallHistoryService = project.service()
    }
}
