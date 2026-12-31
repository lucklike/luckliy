package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugLabelMode

/**
 * 历史相关测试的公共构件工具。
 *
 * 大字段全部外置后，`DebugCallRecord` 只剩元数据 + `payloadFile` + 指纹；
 * UI 用例需要先通过 [DebugCallHistoryService.record] 落盘 payload，再拿回
 * 带正确 `payloadFile` 的记录去喂 `panel.show(record)`。这里统一提供：
 * - [HistoryFixture.build]：产出 `record + payload` 两元组，参数覆盖常用字段；
 * - [HistoryFixture.persist]：把两元组写入指定 service，返回 service 快照里的记录；
 * - [HistoryPayload]：默认 payload 内容，用例 `.copy(...)` 覆盖单个字段。
 *
 * 生产代码里同名的 [DebugCallPayload] 是数据类；这里的 `HistoryPayload` 只是
 * typealias，让测试读起来更贴近业务语义。
 */
internal object HistoryFixture {

    /** 与 [DebugCallRecordFactory] 保持同一份默认元数据；用例通过参数覆盖差异字段。 */
    data class Request(
        val id: Long,
        val timestampMillis: Long = id,
        val moduleName: String = "demo",
        val className: String = "demo.Api",
        val methodName: String = "call$id",
        val parameterTypes: List<String> = emptyList(),
        val parameterNames: List<String> = emptyList(),
        val parameterDisplayTypes: List<String> = emptyList(),
        val httpMethod: String? = null,
        val requestPath: String? = null,
        val baseUrl: String? = null,
        val argumentMode: DebugCallArgumentMode = DebugCallArgumentMode.FORM,
        val success: Boolean = true,
        val status: String = "SUCCESS",
        val elapsedMs: Long = 1L,
        val returnType: String? = null,
        val resultKind: String? = null,
        val tag: DebugCallTag? = null,
        val beanName: String? = null,
        val prepareMs: Long = -1L,
        val executeMs: Long = -1L,
        val encodeMs: Long = -1L,
        val startupMs: Long = -1L,
        val truncated: Boolean = false,
        val payload: DebugCallPayload = DebugCallPayload()
    )

    /** 构造 [DebugCallRecordFactory.Result]；record 的 `payloadFile` 由 service 落盘时回填。 */
    fun build(request: Request): DebugCallRecordFactory.Result {
        val fingerprint = request.payload.argumentFingerprint()
        val scriptFingerprint = request.payload.scriptFingerprint()
        val record = DebugCallRecord(
            id = request.id,
            timestampMillis = request.timestampMillis,
            moduleName = request.moduleName,
            className = request.className,
            methodName = request.methodName,
            parameterTypes = request.parameterTypes,
            parameterNames = request.parameterNames,
            parameterDisplayTypes = request.parameterDisplayTypes,
            httpMethod = request.httpMethod,
            requestPath = request.requestPath,
            baseUrl = request.baseUrl,
            argumentMode = request.argumentMode,
            success = request.success,
            status = request.status,
            elapsedMs = request.elapsedMs,
            returnType = request.returnType,
            resultKind = request.resultKind,
            truncated = request.truncated,
            tag = request.tag,
            beanName = request.beanName,
            prepareMs = request.prepareMs,
            executeMs = request.executeMs,
            encodeMs = request.encodeMs,
            startupMs = request.startupMs,
            payloadFile = "",
            argumentFingerprint = fingerprint,
            scriptFingerprint = scriptFingerprint,
            resultSizeChars = request.payload.resultText.length
        )
        return DebugCallRecordFactory.Result(record, request.payload)
    }

    /** 落盘 payload 并把记录写进 service；返回内存快照里的记录（带 payloadFile）。 */
    fun persist(service: DebugCallHistoryService, request: Request): DebugCallRecord {
        val result = build(request)
        service.record(result.record, result.payload)
        return service.snapshot().first { it.id == request.id }
    }
}

/** 常用 payload 快捷构造；参数默认覆盖 JSON 模式的常见断言。 */
internal fun historyPayload(
    argumentsText: String = "",
    jsonArguments: String? = null,
    scriptSource: String? = null,
    formValues: Map<String, String> = emptyMap(),
    labelArguments: List<DebugLabelInput> = emptyList(),
    resultText: String = ""
): DebugCallPayload = DebugCallPayload(
    argumentsText = argumentsText,
    jsonArguments = jsonArguments,
    scriptSource = scriptSource,
    formValues = formValues,
    labelArguments = labelArguments,
    resultText = resultText
)

/** 常用 label 输入构造。 */
internal fun labelInput(index: Int, mode: DebugLabelMode, text: String): DebugLabelInput =
    DebugLabelInput(index, mode, text)
