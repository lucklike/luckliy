package com.luckyframework.idea.debug.history

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.xmlb.XmlSerializer
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode

/**
 * [DebugCallHistoryService] 的存储规则：最新在前、容量上限、清空、监听通知，
 * 以及持久化状态的往返（参数、Script 与大结果）。
 */
class DebugCallHistoryServiceTest : BasePlatformTestCase() {

    private lateinit var service: DebugCallHistoryService

    override fun setUp() {
        super.setUp()
        service = DebugCallHistoryService.getInstance(project)
        service.clear()
    }

    fun testRecordsAreNewestFirstAndNotifyListeners() {
        var notified = 0
        service.addListener { notified++ }

        service.record(record(1))
        service.record(record(2))

        assertEquals(listOf(2L, 1L), service.snapshot().map { it.id })
        assertEquals(2, notified)
    }

    fun testOldestRecordsAreDroppedBeyondLimit() {
        repeat(DebugCallHistoryService.MAX_RECORDS + 5) { index ->
            service.record(record(index.toLong()))
        }

        val records = service.snapshot()
        assertEquals(DebugCallHistoryService.MAX_RECORDS, records.size)
        assertEquals((DebugCallHistoryService.MAX_RECORDS + 4).toLong(), records.first().id)
        assertEquals(5L, records.last().id)
        // 持久化状态与内存记录保持同序同量，重启后不会多出被淘汰的旧记录
        assertEquals(DebugCallHistoryService.MAX_RECORDS, service.getState().records.size)
        assertEquals(records.first().id, service.getState().records.first().id)
    }

    fun testSameInvocationReplacesPreviousRecord() {
        val original = DebugCallHistoryService(project)
        original.record(invocation(1, formValues = mapOf("id" to "1")))
        original.record(invocation(2, formValues = mapOf("id" to "1")))

        // 同一方法、同一参数、同一脚本：旧记录被新记录覆盖
        assertEquals(listOf(2L), original.snapshot().map { it.id })
        assertEquals(listOf(2L), original.getState().records.map { it.id })
    }

    fun testRepeatedInvocationKeepsUserTag() {
        val original = DebugCallHistoryService(project)
        original.record(invocation(1, formValues = mapOf("id" to "1")))
        original.updateTag(1, DebugCallTag("regression", "#D1453B"))
        original.record(invocation(2, formValues = mapOf("id" to "1")))

        val record = original.snapshot().single()
        assertEquals(2L, record.id)
        assertEquals(DebugCallTag("regression", "#D1453B"), record.tag)
        assertEquals("regression", original.getState().records.single().tagText)
    }

    fun testDifferentArgumentsKeepBothRecords() {
        val original = DebugCallHistoryService(project)
        original.record(invocation(1, formValues = mapOf("id" to "1")))
        original.record(invocation(2, formValues = mapOf("id" to "2")))

        assertEquals(listOf(2L, 1L), original.snapshot().map { it.id })
    }

    fun testDifferentScriptKeepsBothRecords() {
        val original = DebugCallHistoryService(project)
        original.record(invocation(1, scriptSource = null))
        original.record(invocation(2, scriptSource = "return result;"))

        assertEquals(listOf(2L, 1L), original.snapshot().map { it.id })
    }

    fun testDifferentMethodKeepsBothRecords() {
        val original = DebugCallHistoryService(project)
        original.record(invocation(1, method = "first"))
        original.record(invocation(2, method = "second"))

        assertEquals(listOf(2L, 1L), original.snapshot().map { it.id })
    }

    fun testRemoveDeletesFromMemoryAndState() {
        val original = DebugCallHistoryService(project)
        original.record(record(1))
        original.record(record(2))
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
        service.record(record(1))
        service.addListener { notified++ }

        service.clear()
        service.clear()

        assertTrue(service.snapshot().isEmpty())
        assertTrue(service.getState().records.isEmpty())
        assertEquals(1, notified)
    }

    fun testStateRoundTripKeepsArgumentsAndScript() {
        val original = DebugCallHistoryService(project)
        original.record(
            record(
                id = 7,
                argumentMode = DebugCallArgumentMode.JSON,
                jsonArguments = """{"id":"7"}""",
                scriptSource = "return result;",
                parameterTypes = listOf("java.lang.String")
            ).copy(parameterDisplayTypes = listOf("p.User"))
        )

        val restored = DebugCallHistoryService(project)
        restored.loadState(original.getState())

        val record = restored.snapshot().single()
        assertEquals(7L, record.id)
        assertEquals(DebugCallArgumentMode.JSON, record.argumentMode)
        assertEquals("""{"id":"7"}""", record.jsonArguments)
        assertEquals("return result;", record.scriptSource)
        assertEquals(listOf("java.lang.String"), record.parameterTypes)
        // 展示类型随记录持久化，重启后历史详情仍显示组件类展开后的类型
        assertEquals(listOf("p.User"), record.parameterDisplayTypes)
    }

    fun testStateRoundTripKeepsFormAndLabelInputs() {
        val original = DebugCallHistoryService(project)
        original.record(
            record(
                id = 1,
                argumentMode = DebugCallArgumentMode.FORM,
                formValues = mapOf("id" to "42", "name" to "lucky")
            )
        )
        original.record(
            record(
                id = 2,
                argumentMode = DebugCallArgumentMode.LABEL,
                labelArguments = listOf(
                    DebugLabelInput(0, DebugLabelMode.SIMPLE, "42"),
                    DebugLabelInput(1, DebugLabelMode.JAVA, "return new Demo();")
                )
            ).copy(parameterNames = listOf("id", "handler"))
        )

        val restored = DebugCallHistoryService(project)
        restored.loadState(original.getState())

        val records = restored.snapshot()
        assertEquals(mapOf("id" to "42", "name" to "lucky"), records[1].formValues)
        assertEquals(DebugCallArgumentMode.LABEL, records[0].argumentMode)
        assertEquals(
            listOf(DebugLabelMode.SIMPLE, DebugLabelMode.JAVA),
            records[0].labelArguments.map { it.mode }
        )
        assertEquals("return new Demo();", records[0].labelArguments[1].text)
        // 参数名随记录持久化，历史详情才能按参数分页展示 Args
        assertEquals(listOf("id", "handler"), records[0].parameterNames)
    }

    fun testUpdateTagPersistsAndNotifies() {
        service.record(record(1))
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
        service.record(record(1))
        service.updateTag(1, DebugCallTag("flaky", "#E07B00"))

        service.updateTag(1, null)

        assertNull(service.snapshot().single().tag)
        assertNull(service.getState().records.single().tagText)
        assertNull(service.getState().records.single().tagColor)
    }

    fun testStateRoundTripKeepsBaseUrl() {
        val original = DebugCallHistoryService(project)
        original.record(
            record(6).copy(
                baseUrl = "https://openapi.youdo.com",
                requestPath = "/api"
            )
        )

        val restored = DebugCallHistoryService(project)
        restored.loadState(original.getState())

        val record = restored.snapshot().single()
        assertEquals("https://openapi.youdo.com", record.baseUrl)
        assertEquals("https://openapi.youdo.com/api", record.fullRequestUrl)
    }

    fun testStateRoundTripKeepsStageTimings() {
        val original = DebugCallHistoryService(project)
        original.record(
            record(8).copy(
                elapsedMs = 1738,
                prepareMs = 1426,
                executeMs = 312,
                encodeMs = 120,
                startupMs = 12_400
            )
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
        original.record(record(5))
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

    fun testPersistedResultKeepsLargeText() {
        val original = DebugCallHistoryService(project)
        val large = "x".repeat(20_000)
        original.record(record(1, resultText = large))

        val persisted = original.getState().records.single()
        // 大结果原样写入项目配置，持久化层不做二次截断
        assertEquals(large, persisted.resultText)
        assertFalse(persisted.truncated)
    }

    /** 平台 XML 序列化器必须能处理嵌套 DTO、Map 与列表，否则重启后读不回记录。 */
    fun testStateSurvivesPlatformXmlRoundTrip() {
        val original = DebugCallHistoryService(project)
        original.record(
            record(
                id = 3,
                argumentMode = DebugCallArgumentMode.LABEL,
                labelArguments = listOf(
                    DebugLabelInput(0, DebugLabelMode.JSON, """{"id":3}""")
                ),
                scriptSource = "return result;",
                parameterTypes = listOf("java.lang.String")
            ).copy(baseUrl = "https://api.example.com")
        )

        val element = XmlSerializer.serialize(original.getState())
        val loaded = XmlSerializer.deserialize(element, DebugCallHistoryService.State::class.java)
        val restored = DebugCallHistoryService(project)
        restored.loadState(loaded)

        val record = restored.snapshot().single()
        assertEquals(3L, record.id)
        assertEquals(DebugCallArgumentMode.LABEL, record.argumentMode)
        assertEquals(DebugLabelMode.JSON, record.labelArguments.single().mode)
        assertEquals("""{"id":3}""", record.labelArguments.single().text)
        assertEquals("return result;", record.scriptSource)
        assertEquals(listOf("java.lang.String"), record.parameterTypes)
        assertEquals("https://api.example.com", record.baseUrl)
    }

    fun testLoadedRecordsContinueIdSequence() {
        val original = DebugCallHistoryService(project)
        original.record(record(41))

        val restored = DebugCallHistoryService(project)
        restored.loadState(original.getState())

        assertEquals(42L, restored.newRecordId())
    }

    fun testStateRoundTripKeepsBeanName() {
        val original = DebugCallHistoryService(project)
        original.record(record(9).copy(beanName = "queueHandler"))

        val element = XmlSerializer.serialize(original.getState())
        val loaded = XmlSerializer.deserialize(element, DebugCallHistoryService.State::class.java)
        val restored = DebugCallHistoryService(project)
        restored.loadState(loaded)

        // Bean 单例调用记录重启后仍按容器单例打开，不会退化为代理
        assertEquals("queueHandler", restored.snapshot().single().beanName)
    }

    fun testBeanAndProxySameInvocationKeepBothRecords() {
        val original = DebugCallHistoryService(project)
        original.record(invocation(1, formValues = mapOf("id" to "1")))
        original.record(invocation(2, formValues = mapOf("id" to "1")).copy(beanName = "queueHandler"))

        // bean 与 proxy 调用语义不同：同方法同参数也不能互相顶替去重
        assertEquals(listOf(2L, 1L), original.snapshot().map { it.id })
    }

    private fun invocation(
        id: Long,
        method: String = "call",
        formValues: Map<String, String> = mapOf("id" to "1"),
        scriptSource: String? = null
    ): DebugCallRecord = record(
        id = id,
        formValues = formValues,
        scriptSource = scriptSource
    ).copy(
        methodName = method,
        parameterTypes = listOf("java.lang.String")
    )

    private fun record(
        id: Long,
        resultText: String = "void",
        argumentMode: DebugCallArgumentMode = DebugCallArgumentMode.FORM,
        formValues: Map<String, String> = emptyMap(),
        jsonArguments: String? = null,
        labelArguments: List<DebugLabelInput> = emptyList(),
        scriptSource: String? = null,
        parameterTypes: List<String> = emptyList()
    ): DebugCallRecord = DebugCallRecord(
        id = id,
        timestampMillis = id,
        moduleName = "demo",
        className = "demo.Api",
        methodName = "call$id",
        parameterTypes = parameterTypes,
        httpMethod = "GET",
        requestPath = "/calls/$id",
        argumentMode = argumentMode,
        formValues = formValues,
        jsonArguments = jsonArguments,
        labelArguments = labelArguments,
        argumentsText = "<no arguments>",
        scriptSource = scriptSource,
        success = true,
        status = "SUCCESS",
        elapsedMs = 1,
        returnType = "void",
        resultKind = "void",
        resultText = resultText,
        truncated = false
    )
}
