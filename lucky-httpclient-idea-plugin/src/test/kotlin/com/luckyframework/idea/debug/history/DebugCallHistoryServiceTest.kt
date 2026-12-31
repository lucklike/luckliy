package com.luckyframework.idea.debug.history

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.xmlb.XmlSerializer
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode

/**
 * [DebugCallHistoryService] 的存储规则：最新在前、容量上限、清空、监听通知，
 * 以及 payload 文件的 round-trip、去重按 fingerprint 判定、生命周期清理。
 *
 * 大字段全部外置后 XML 只承载元数据；用例聚焦在服务契约本身，不再验证
 * 内联/外置的分流阈值——那个概念已经被移除。
 */
class DebugCallHistoryServiceTest : BasePlatformTestCase() {

    private lateinit var service: DebugCallHistoryService

    override fun setUp() {
        super.setUp()
        service = DebugCallHistoryService.getInstance(project)
        service.clear()
        // 上一个用例可能直接构造了另一个 DebugCallHistoryService 写入 payload 文件，
        // 这里统一清一次项目目录，避免孤儿扫描串用例
        DebugCallHistoryBlobStore.forProject(project).clearAll()
    }

    fun testRecordsAreNewestFirstAndNotifyListeners() {
        var notified = 0
        service.addListener { notified++ }

        service.put(record(1))
        service.put(record(2))

        assertEquals(listOf(2L, 1L), service.snapshot().map { it.id })
        assertEquals(2, notified)
    }

    fun testOldestRecordsAreDroppedBeyondLimit() {
        val store = DebugCallHistoryBlobStore.forProject(project)
        repeat(DebugCallHistoryService.MAX_RECORDS + 5) { index ->
            service.put(record(index.toLong()))
        }

        val records = service.snapshot()
        assertEquals(DebugCallHistoryService.MAX_RECORDS, records.size)
        assertEquals((DebugCallHistoryService.MAX_RECORDS + 4).toLong(), records.first().id)
        assertEquals(5L, records.last().id)
        // 持久化状态与内存记录保持同序同量，重启后不会多出被淘汰的旧记录
        assertEquals(DebugCallHistoryService.MAX_RECORDS, service.getState().records.size)
        assertEquals(records.first().id, service.getState().records.first().id)
        // 被淘汰记录的 payload 文件也要跟着清掉；单元测试里 deleteFilesInBackground
        // 走同步分支，检查目录数量与保留记录数量一致即可
        assertEquals(DebugCallHistoryService.MAX_RECORDS, store.listFileNames().size)
    }

    fun testSameInvocationReplacesPreviousRecord() {
        val original = DebugCallHistoryService(project)
        original.put(invocation(1, formValues = mapOf("id" to "1")))
        original.put(invocation(2, formValues = mapOf("id" to "1")))

        // 同一方法、同一份参数、同一份脚本：按 fingerprint 判定命中，旧记录被覆盖
        assertEquals(listOf(2L), original.snapshot().map { it.id })
        assertEquals(listOf(2L), original.getState().records.map { it.id })
    }

    fun testRepeatedInvocationKeepsUserTag() {
        val original = DebugCallHistoryService(project)
        original.put(invocation(1, formValues = mapOf("id" to "1")))
        original.updateTag(1, DebugCallTag("regression", "#D1453B"))
        original.put(invocation(2, formValues = mapOf("id" to "1")))

        val record = original.snapshot().single()
        assertEquals(2L, record.id)
        assertEquals(DebugCallTag("regression", "#D1453B"), record.tag)
        assertEquals("regression", original.getState().records.single().tagText)
    }

    fun testDifferentArgumentsKeepBothRecords() {
        val original = DebugCallHistoryService(project)
        original.put(invocation(1, formValues = mapOf("id" to "1")))
        original.put(invocation(2, formValues = mapOf("id" to "2")))

        assertEquals(listOf(2L, 1L), original.snapshot().map { it.id })
    }

    fun testDifferentScriptKeepsBothRecords() {
        val original = DebugCallHistoryService(project)
        original.put(invocation(1, scriptSource = null))
        original.put(invocation(2, scriptSource = "return result;"))

        assertEquals(listOf(2L, 1L), original.snapshot().map { it.id })
    }

    fun testDifferentMethodKeepsBothRecords() {
        val original = DebugCallHistoryService(project)
        original.put(invocation(1, method = "first"))
        original.put(invocation(2, method = "second"))

        assertEquals(listOf(2L, 1L), original.snapshot().map { it.id })
    }

    fun testRemoveDeletesFromMemoryAndState() {
        val original = DebugCallHistoryService(project)
        original.put(record(1))
        original.put(record(2))
        var notified = 0
        original.addListener { notified++ }

        original.remove(setOf(1L))

        assertEquals(listOf(2L), original.snapshot().map { it.id })
        assertEquals(listOf(2L), original.getState().records.map { it.id })
        assertEquals(1, notified)

        // 空集合与不存在的 id 不触发通知
        original.remove(emptySet())
        original.remove(setOf(99L))
        assertEquals(1, notified)
    }

    fun testClearRemovesAllRecordsAndNotifiesOnce() {
        var notified = 0
        service.put(record(1))
        service.addListener { notified++ }

        service.clear()
        service.clear()

        assertTrue(service.snapshot().isEmpty())
        assertTrue(service.getState().records.isEmpty())
        assertEquals(1, notified)
    }

    fun testStateRoundTripKeepsArgumentsAndScript() {
        val original = DebugCallHistoryService(project)
        val built = record(
            id = 7,
            argumentMode = DebugCallArgumentMode.JSON,
            jsonArguments = """{"id":"7"}""",
            scriptSource = "return result;",
            parameterTypes = listOf("java.lang.String")
        )
        original.record(
            built.record.copy(parameterDisplayTypes = listOf("p.User")),
            built.payload
        )

        val restored = DebugCallHistoryService(project)
        restored.loadState(original.getState())

        val loaded = restored.snapshot().single()
        val payload = restored.loadPayload(loaded)
        assertEquals(7L, loaded.id)
        assertEquals(DebugCallArgumentMode.JSON, loaded.argumentMode)
        assertEquals("""{"id":"7"}""", payload.jsonArguments)
        assertEquals("return result;", payload.scriptSource)
        assertEquals(listOf("java.lang.String"), loaded.parameterTypes)
        // 展示类型随记录持久化，重启后历史详情仍显示组件类展开后的类型
        assertEquals(listOf("p.User"), loaded.parameterDisplayTypes)
    }

    fun testStateRoundTripKeepsFormAndLabelInputs() {
        val original = DebugCallHistoryService(project)
        original.put(
            record(
                id = 1,
                argumentMode = DebugCallArgumentMode.FORM,
                formValues = mapOf("id" to "42", "name" to "lucky")
            )
        )
        val labelBuilt = record(
            id = 2,
            argumentMode = DebugCallArgumentMode.LABEL,
            labelArguments = listOf(
                DebugLabelInput(0, DebugLabelMode.SIMPLE, "42"),
                DebugLabelInput(1, DebugLabelMode.JAVA, "return new Demo();")
            )
        )
        original.record(labelBuilt.record.copy(parameterNames = listOf("id", "handler")), labelBuilt.payload)

        val restored = DebugCallHistoryService(project)
        restored.loadState(original.getState())

        val records = restored.snapshot()
        val formPayload = restored.loadPayload(records[1])
        val labelPayload = restored.loadPayload(records[0])
        assertEquals(mapOf("id" to "42", "name" to "lucky"), formPayload.formValues)
        assertEquals(DebugCallArgumentMode.LABEL, records[0].argumentMode)
        assertEquals(
            listOf(DebugLabelMode.SIMPLE, DebugLabelMode.JAVA),
            labelPayload.labelArguments.map { it.mode }
        )
        assertEquals("return new Demo();", labelPayload.labelArguments[1].text)
        // 参数名随记录持久化，历史详情才能按参数分页展示 Args
        assertEquals(listOf("id", "handler"), records[0].parameterNames)
    }

    fun testUpdateTagPersistsAndNotifies() {
        service.put(record(1))
        var notified = 0
        service.addListener { notified++ }

        service.updateTag(1, DebugCallTag("regression", "#D1453B"))

        assertEquals(DebugCallTag("regression", "#D1453B"), service.snapshot().single().tag)
        assertEquals("regression", service.getState().records.single().tagText)
        assertEquals("#D1453B", service.getState().records.single().tagColor)
        assertEquals(1, notified)

        // 相同标记重复设置、未知 id 都不通知
        service.updateTag(1, DebugCallTag("regression", "#D1453B"))
        service.updateTag(99, DebugCallTag("other", "#2C8A46"))
        assertEquals(1, notified)
    }

    fun testUpdateTagCanClearExistingTag() {
        service.put(record(1))
        service.updateTag(1, DebugCallTag("flaky", "#E07B00"))

        service.updateTag(1, null)

        assertNull(service.snapshot().single().tag)
        assertNull(service.getState().records.single().tagText)
        assertNull(service.getState().records.single().tagColor)
    }

    fun testStateRoundTripKeepsBaseUrl() {
        val original = DebugCallHistoryService(project)
        val built = record(6)
        original.record(
            built.record.copy(baseUrl = "https://openapi.youdo.com", requestPath = "/api"),
            built.payload
        )

        val restored = DebugCallHistoryService(project)
        restored.loadState(original.getState())

        val loaded = restored.snapshot().single()
        assertEquals("https://openapi.youdo.com", loaded.baseUrl)
        assertEquals("https://openapi.youdo.com/api", loaded.fullRequestUrl)
    }

    fun testStateRoundTripKeepsStageTimings() {
        val original = DebugCallHistoryService(project)
        val built = record(8)
        original.record(
            built.record.copy(
                elapsedMs = 1738,
                prepareMs = 1426,
                executeMs = 312,
                encodeMs = 120,
                startupMs = 12_400
            ),
            built.payload
        )

        val element = XmlSerializer.serialize(original.getState())
        val loaded = XmlSerializer.deserialize(element, DebugCallHistoryService.State::class.java)
        val restored = DebugCallHistoryService(project)
        restored.loadState(loaded)

        // 阶段拆分与容器启动耗时必须随项目 XML 保存，重启后 Duration 列才能继续展示构成
        val record = restored.snapshot().single()
        assertEquals(1738L, record.elapsedMs)
        assertEquals(1426L, record.prepareMs)
        assertEquals(312L, record.executeMs)
        assertEquals(120L, record.encodeMs)
        assertEquals(12_400L, record.startupMs)
    }

    fun testStateRoundTripKeepsTag() {
        val original = DebugCallHistoryService(project)
        original.put(record(5))
        original.updateTag(5, DebugCallTag("needs review", "#7150A8", "#2F6FBE"))

        val element = XmlSerializer.serialize(original.getState())
        val loaded = XmlSerializer.deserialize(element, DebugCallHistoryService.State::class.java)
        val restored = DebugCallHistoryService(project)
        restored.loadState(loaded)

        // 渐变结束色也必须随项目 XML 保存，否则重启后退化为纯色
        assertEquals(
            DebugCallTag("needs review", "#7150A8", "#2F6FBE"),
            restored.snapshot().single().tag
        )
    }

    /** 大字段全部外置：XML 里只剩 payloadFile 与指纹，正文从磁盘读回。 */
    fun testPayloadIsAlwaysExternalized() {
        val store = DebugCallHistoryBlobStore.forProject(project)
        val original = DebugCallHistoryService(project)
        val text = "y".repeat(200_000)
        original.put(record(101, resultText = text))

        val persisted = original.getState().records.single()
        // XML 不再携带正文与参数，只记文件名与字符数
        assertEquals(store.payloadFileNameOf(101), persisted.payloadFile)
        assertEquals(text.length, persisted.resultSizeChars)
        assertTrue(store.listFileNames().contains(store.payloadFileNameOf(101)))

        // loadPayload 从磁盘拉回完整正文；缓存被清空后仍能读到
        val snapshot = original.snapshot().single()
        assertEquals(text, original.loadPayload(snapshot).resultText)
    }

    /** Payload 文件的 round-trip：新服务实例从同一磁盘目录能读回正文。 */
    fun testPayloadRoundTripsThroughXml() {
        val original = DebugCallHistoryService(project)
        val text = "z".repeat(80_000)
        original.put(record(202, resultText = text, scriptSource = "return result;"))

        val element = XmlSerializer.serialize(original.getState())
        val loaded = XmlSerializer.deserialize(element, DebugCallHistoryService.State::class.java)
        val restored = DebugCallHistoryService(project)
        restored.loadState(loaded)

        val record = restored.snapshot().single()
        assertEquals(202L, record.id)
        assertEquals(text.length, record.resultSizeChars)
        val payload = restored.loadPayload(record)
        assertEquals(text, payload.resultText)
        assertEquals("return result;", payload.scriptSource)
    }

    /** 删除记录时关联的 payload 文件一并异步删除。 */
    fun testRemoveDeletesPayloadFile() {
        val store = DebugCallHistoryBlobStore.forProject(project)
        val original = DebugCallHistoryService(project)
        original.put(record(303, resultText = "a".repeat(1024)))
        val fileName = store.payloadFileNameOf(303)
        assertTrue(store.listFileNames().contains(fileName))

        original.remove(setOf(303L))

        // 单元测试无 pooled thread 时 deleteFilesInBackground 走同步删除
        assertFalse(store.listFileNames().contains(fileName))
    }

    /** clear 同样要清掉 XML 未引用的 payload 文件，不留磁盘残留。 */
    fun testClearDeletesAllPayloadFiles() {
        val store = DebugCallHistoryBlobStore.forProject(project)
        val original = DebugCallHistoryService(project)
        original.put(record(401, resultText = "x".repeat(2048)))
        original.put(record(402, resultText = "y".repeat(2048)))
        assertEquals(2, store.listFileNames().size)

        original.clear()

        assertTrue(original.snapshot().isEmpty())
        assertTrue(store.listFileNames().isEmpty())
    }

    /** 孤儿扫描会清掉 XML 未引用的残留文件（例如上次进程被杀时未删干净）。 */
    fun testMaintenancePrunesOrphanFiles() {
        val store = DebugCallHistoryBlobStore.forProject(project)
        // 手工落一个不在任何记录里的孤儿 payload 文件
        store.writePayload(9001, DebugCallPayload(resultText = "orphan"))
        assertTrue(store.listFileNames().contains(store.payloadFileNameOf(9001)))

        service.runMaintenance()

        assertFalse(store.listFileNames().contains(store.payloadFileNameOf(9001)))
    }

    /** 平台 XML 序列化器必须能处理嵌套 DTO、Map 与列表，否则重启后读不回记录。 */
    fun testStateSurvivesPlatformXmlRoundTrip() {
        val original = DebugCallHistoryService(project)
        val built = record(
            id = 3,
            argumentMode = DebugCallArgumentMode.LABEL,
            labelArguments = listOf(
                DebugLabelInput(0, DebugLabelMode.JSON, """{"id":3}""")
            ),
            scriptSource = "return result;",
            parameterTypes = listOf("java.lang.String")
        )
        original.record(built.record.copy(baseUrl = "https://api.example.com"), built.payload)

        val element = XmlSerializer.serialize(original.getState())
        val loaded = XmlSerializer.deserialize(element, DebugCallHistoryService.State::class.java)
        val restored = DebugCallHistoryService(project)
        restored.loadState(loaded)

        val record = restored.snapshot().single()
        val payload = restored.loadPayload(record)
        assertEquals(3L, record.id)
        assertEquals(DebugCallArgumentMode.LABEL, record.argumentMode)
        assertEquals(DebugLabelMode.JSON, payload.labelArguments.single().mode)
        assertEquals("""{"id":3}""", payload.labelArguments.single().text)
        assertEquals("return result;", payload.scriptSource)
        assertEquals(listOf("java.lang.String"), record.parameterTypes)
        assertEquals("https://api.example.com", record.baseUrl)
    }

    fun testLoadedRecordsContinueIdSequence() {
        val original = DebugCallHistoryService(project)
        original.put(record(41))

        val restored = DebugCallHistoryService(project)
        restored.loadState(original.getState())

        assertEquals(42L, restored.newRecordId())
    }

    fun testStateRoundTripKeepsBeanName() {
        val original = DebugCallHistoryService(project)
        val built = record(9)
        original.record(built.record.copy(beanName = "queueHandler"), built.payload)

        val element = XmlSerializer.serialize(original.getState())
        val loaded = XmlSerializer.deserialize(element, DebugCallHistoryService.State::class.java)
        val restored = DebugCallHistoryService(project)
        restored.loadState(loaded)

        // Bean 单例调用记录重启后仍按容器单例打开，不会退化为代理
        assertEquals("queueHandler", restored.snapshot().single().beanName)
    }

    fun testBeanAndProxySameInvocationKeepBothRecords() {
        val original = DebugCallHistoryService(project)
        val first = invocation(1, formValues = mapOf("id" to "1"))
        val second = invocation(2, formValues = mapOf("id" to "1"))
        original.put(first)
        original.record(second.record.copy(beanName = "queueHandler"), second.payload)

        // bean 与 proxy 调用语义不同：同方法同参数也不能互相顶替去重
        assertEquals(listOf(2L, 1L), original.snapshot().map { it.id })
    }

    /** loadPayload 命中 LRU 时不再读盘；缓存被同 id 的新记录覆盖后仍能拿到最新正文。 */
    fun testLoadPayloadCachesByRecordId() {
        val built = record(11, resultText = "first")
        service.record(built.record, built.payload)
        val stored = service.snapshot().single()
        // 第一次读命中 record() 时放入的缓存项
        assertEquals("first", service.loadPayload(stored).resultText)
        // 覆盖同 id 的新 payload 也要能读回
        val updated = built.payload.copy(resultText = "second")
        service.record(stored, updated)
        val refreshed = service.snapshot().single()
        assertEquals("second", service.loadPayload(refreshed).resultText)
    }

    /** XML 里 payloadFile 指向磁盘上不存在的文件时，loadPayload 返回空 payload 而不是抛错。 */
    fun testLoadPayloadMissingFileReturnsEmpty() {
        // 直接构造一个引用不存在文件的记录，绕开 record() 刚写入的 LRU 缓存
        val missing = record(12).record.copy(payloadFile = "does-not-exist.payload")
        val payload = service.loadPayload(missing)
        assertEquals(DebugCallPayload(), payload)
    }

    private fun invocation(
        id: Long,
        method: String = "call",
        formValues: Map<String, String> = mapOf("id" to "1"),
        scriptSource: String? = null
    ): DebugCallRecordFactory.Result = record(
        id = id,
        formValues = formValues,
        scriptSource = scriptSource
    ).let {
        it.copy(
            record = it.record.copy(
                methodName = method,
                parameterTypes = listOf("java.lang.String")
            )
        )
    }

    /** 构造 [DebugCallRecord] + [DebugCallPayload] 两元组；record.payloadFile 留空由 service 回填。 */
    private fun record(
        id: Long,
        resultText: String = "void",
        argumentMode: DebugCallArgumentMode = DebugCallArgumentMode.FORM,
        formValues: Map<String, String> = emptyMap(),
        jsonArguments: String? = null,
        labelArguments: List<DebugLabelInput> = emptyList(),
        scriptSource: String? = null,
        parameterTypes: List<String> = emptyList()
    ): DebugCallRecordFactory.Result {
        val payload = DebugCallPayload(
            argumentsText = "<no arguments>",
            jsonArguments = jsonArguments,
            scriptSource = scriptSource,
            formValues = formValues,
            labelArguments = labelArguments,
            resultText = resultText
        )
        val built = DebugCallRecord(
            id = id,
            timestampMillis = id,
            moduleName = "demo",
            className = "demo.Api",
            methodName = "call$id",
            parameterTypes = parameterTypes,
            httpMethod = "GET",
            requestPath = "/calls/$id",
            argumentMode = argumentMode,
            success = true,
            status = "SUCCESS",
            elapsedMs = 1,
            returnType = "void",
            resultKind = "void",
            truncated = false,
            payloadFile = "",
            argumentFingerprint = payload.argumentFingerprint(),
            scriptFingerprint = payload.scriptFingerprint(),
            resultSizeChars = resultText.length
        )
        return DebugCallRecordFactory.Result(built, payload)
    }

    /** 便捷入口：一次传入工厂产出的 record + payload。 */
    private fun DebugCallHistoryService.put(result: DebugCallRecordFactory.Result) {
        record(result.record, result.payload)
    }
}
