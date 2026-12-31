package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugLabelMode

/**
 * 历史详情 Args 页的一个参数区块：参数名、类型、传参方式与当时的原始输入。
 *
 * Label 模式的历史记录为每个参数保存了一份独立输入（Simple 字面量 / Json 值 /
 * Java 代码）。详情页按参数分页展示，避免不同参数的代码块平铺在一起后
 * 无法分辨归属。
 */
internal data class DebugHistoryArgument(
    val index: Int,
    val name: String,
    val typeName: String?,
    val mode: DebugLabelMode,
    val text: String
)

/**
 * 从历史记录还原 Label 模式的参数区块。
 *
 * 记录本体只存元数据，参数输入与展示快照都在 [DebugCallPayload] 里，
 * 调用方从 [DebugCallHistoryService.loadPayload] 拿回后传入。旧记录没有
 * [DebugCallRecord.parameterNames]，从 [DebugCallPayload.argumentsText] 的参数
 * 说明行（`name (type) [MODE]`）中补全。
 */
internal object DebugCallHistoryArguments {

    /** Label 模式参数说明行：`page (java.lang.String) [JAVA]`。 */
    private val HEADER = Regex("""^(.+) \((.+)\) \[(SIMPLE|JSON|JAVA)]$""")

    /** 单参数内容为空时的占位文本，与调试快照的展示保持一致。 */
    private const val EMPTY_TEXT = "<empty>"

    /**
     * Label 模式返回每个参数的区块，非 Label 模式返回空列表（Args 页仍用
     * 整段编辑器展示）。
     */
    fun labelArgumentsOf(record: DebugCallRecord, payload: DebugCallPayload): List<DebugHistoryArgument> {
        if (record.argumentMode != DebugCallArgumentMode.LABEL) {
            return emptyList()
        }
        val inputs = payload.labelArguments.sortedBy { it.index }
        if (inputs.isEmpty()) {
            return emptyList()
        }
        // 旧记录没有参数名/类型字段，只能从展示快照的说明行中还原
        val headers = parsedHeaders(payload.argumentsText)
            .takeIf { it.size == inputs.size }
            .orEmpty()
        return inputs.mapIndexed { position, input ->
            val header = headers.getOrNull(position)
            DebugHistoryArgument(
                index = input.index,
                name = record.parameterNames.getOrNull(input.index)
                    ?: header?.first
                    ?: "arg${input.index}",
                // 优先用组件视角的展示类型；旧记录没有该字段时回退擦除签名
                typeName = record.parameterDisplayTypes.getOrNull(input.index)
                    ?: record.parameterTypes.getOrNull(input.index)
                    ?: header?.second,
                mode = input.mode,
                text = input.text.ifBlank { EMPTY_TEXT }
            )
        }
    }

    private fun parsedHeaders(text: String): List<Pair<String, String>> =
        text.lineSequence()
            .mapNotNull { line -> HEADER.matchEntire(line.trim()) }
            .map { match -> match.groupValues[1] to match.groupValues[2] }
            .toList()
}
