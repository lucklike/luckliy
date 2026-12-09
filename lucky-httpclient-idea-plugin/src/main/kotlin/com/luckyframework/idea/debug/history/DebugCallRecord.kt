package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugCallOutcome
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugTarget

/** 调用时使用的参数输入方式；回填调试页时按该模式恢复对应控件。 */
enum class DebugCallArgumentMode {
    FORM,
    JSON,
    LABEL
}

/**
 * 用户为历史记录手动添加的标记。
 *
 * [text] 由用户输入，显示在列表 Method 列前的胶囊中；[color] 为
 * `#RRGGBB` 形式的胶囊底色（渐变时是起始色），持久化后跨重启、
 * 跨主题保持一致。[colorEnd] 为渐变结束色，null 表示纯色。
 */
data class DebugCallTag(
    val text: String,
    val color: String,
    val colorEnd: String? = null
) {

    /** 是否为渐变胶囊；结束色缺失或与起始色相同时按纯色处理。 */
    val gradient: Boolean
        get() = !colorEnd.isNullOrBlank() && !colorEnd.equals(color, ignoreCase = true)
}

/**
 * 一次方法调用的历史记录。
 *
 * 记录在调用结束后由 [DebugCallRecordFactory] 生成，保存展示快照与
 * 原始输入：前者供列表/详情渲染，后者（[argumentMode]、[formValues]、
 * [jsonArguments]、[labelArguments]、[scriptSource]）用于重新打开方法时
 * 把参数和脚本带回调试页。所有文本都按上限截断。
 * [parameterTypes] 用于从历史记录反查 PSI 方法时区分重载，
 * [parameterNames] 用于详情页按参数分页展示 Args。
 */
data class DebugCallRecord(
    val id: Long,
    val timestampMillis: Long,
    val moduleName: String,
    val className: String,
    val methodName: String,
    val parameterTypes: List<String>,
    /** 参数名，顺序与 [parameterTypes] 一致；历史详情据此按参数分页展示 Args。 */
    val parameterNames: List<String> = emptyList(),
    val httpMethod: String?,
    val requestPath: String?,
    /** 组件级地址前缀（类注解 url / YAML baseUrl）；用于还原完整请求地址。 */
    val baseUrl: String? = null,
    /** 参数输入方式；回填调试页时按此恢复对应模式的控件。 */
    val argumentMode: DebugCallArgumentMode = DebugCallArgumentMode.FORM,
    /** Form 模式原始输入：参数名 → 值（对象参数为 JSON 文本）。 */
    val formValues: Map<String, String> = emptyMap(),
    /** Json 模式的原始整段参数文本。 */
    val jsonArguments: String? = null,
    /** Label 模式每个参数的原始输入。 */
    val labelArguments: List<DebugLabelInput> = emptyList(),
    val argumentsText: String,
    val scriptSource: String?,
    val success: Boolean,
    /** 成功时为 `SUCCESS`，失败时为错误码（如 `TIMEOUT`、`INVOCATION_TARGET`）。 */
    val status: String,
    val elapsedMs: Long,
    val returnType: String?,
    val resultKind: String?,
    val resultText: String,
    /** 参数、结果或脚本是否因超过保留上限被截断。 */
    val truncated: Boolean,
    /** 用户手动添加的标记；null 表示未标记。 */
    val tag: DebugCallTag? = null
) {

    /** 方法全名；不同类的同名方法在列表中仍可区分。 */
    val displayName: String get() = "$className#$methodName"

    /** 请求行：`GET /users`；非 HTTP 方法为空字符串。 */
    val requestLabel: String
        get() = buildString {
            httpMethod?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
            requestPath?.takeIf { it.isNotBlank() }?.let { append(it) }
        }

    /**
     * 完整请求地址：baseUrl + 方法 path。
     *
     * path 是绝对地址（注解直接写了完整 URL）时不重复拼接；缺失 baseUrl
     * 的旧历史记录退化为 path 本身。
     */
    val fullRequestUrl: String
        get() {
            val base = baseUrl.orEmpty()
            val path = requestPath.orEmpty()
            return when {
                base.isBlank() -> path
                path.isBlank() -> base
                path.startsWith("http://", ignoreCase = true) ||
                    path.startsWith("https://", ignoreCase = true) -> path
                base.endsWith("/") && path.startsWith("/") -> base + path.substring(1)
                base.endsWith("/") || path.startsWith("/") -> base + path
                else -> "$base/$path"
            }
        }

    /**
     * 是否与另一次调用使用同一方法、同一份参数和同一份 Script。
     *
     * 历史按该条件去重：参数与脚本完全相同的重复调用只保留最新一条，
     * 避免反复调试同一输入时堆积大量相同记录。比较的是原始输入字段
     * （JSON / Label / Form 与脚本），不使用可能被截断的展示文本。
     */
    fun hasSameInvocation(other: DebugCallRecord): Boolean =
        moduleName == other.moduleName &&
            className == other.className &&
            methodName == other.methodName &&
            parameterTypes == other.parameterTypes &&
            argumentMode == other.argumentMode &&
            scriptSource == other.scriptSource &&
            when (argumentMode) {
                DebugCallArgumentMode.FORM -> formValues == other.formValues
                DebugCallArgumentMode.JSON -> jsonArguments == other.jsonArguments
                DebugCallArgumentMode.LABEL -> labelArguments == other.labelArguments
            }

    /**
     * 搜索用的小写文本。
     *
     * 结果正文可能很大，只取前 [MAX_SEARCHED_RESULT_CHARS] 个字符参与过滤，
     * 避免每次击键对全部历史记录做整段小写转换。
     */
    val searchText: String by lazy {
        buildString {
            append(displayName).append('\n')
            append(status).append('\n')
            // 分组按模块展示，搜索模块名时命中同组全部记录
            append(moduleName).append('\n')
            // 标记文案也参与过滤，方便按自定义分类查找记录
            tag?.text?.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
            requestLabel.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
            // 完整地址让域名也能参与过滤；旧记录没有 baseUrl 时退化为 path
            fullRequestUrl.takeIf { it.isNotBlank() }?.let { append(it).append('\n') }
            append(argumentsText, 0, argumentsText.length.coerceAtMost(MAX_SEARCHED_ARGUMENT_CHARS))
            append('\n')
            append(resultText, 0, resultText.length.coerceAtMost(MAX_SEARCHED_RESULT_CHARS))
        }.lowercase()
    }

    private companion object {
        private const val MAX_SEARCHED_ARGUMENT_CHARS = 4_000
        private const val MAX_SEARCHED_RESULT_CHARS = 1_000
    }
}

/**
 * [DebugCallRecord] 的构造规则。
 *
 * 与 UI/平台服务无关，便于单测覆盖文本裁剪与状态映射。
 */
object DebugCallRecordFactory {

    /**
     * 参数、结果与脚本单段保留的字符上限。
     *
     * 500 条记录 × 三段文本的最坏占用约 30MB；需要完整结果时回到 Debug 页
     * 重新查看，历史只用于回顾调用过程。
     */
    const val MAX_TEXT_CHARS = 20_000

    /** 截断标记；详情面板据此提示正文不完整。 */
    const val TRUNCATED_MARKER = "\n… (truncated)"

    fun create(
        target: DebugTarget,
        formValues: Map<String, String> = emptyMap(),
        jsonArguments: String? = null,
        labelArguments: List<DebugLabelInput>? = null,
        scriptSource: String? = null,
        outcome: DebugCallOutcome,
        id: Long,
        timestampMillis: Long = System.currentTimeMillis()
    ): DebugCallRecord {
        val mode = when {
            labelArguments != null -> DebugCallArgumentMode.LABEL
            jsonArguments != null -> DebugCallArgumentMode.JSON
            else -> DebugCallArgumentMode.FORM
        }
        val arguments = limit(describeArguments(target, formValues, jsonArguments, labelArguments))
        val result = limit(describeResult(outcome))
        var truncated = arguments.second || result.second

        // 原始输入用于回填调试页，与展示文本一样按上限截断，避免大参数撑大历史
        val form = if (mode == DebugCallArgumentMode.FORM) {
            formValues.mapValues { (_, value) ->
                val limited = limit(value)
                truncated = truncated || limited.second
                limited.first
            }
        } else {
            emptyMap()
        }
        val json = if (mode == DebugCallArgumentMode.JSON) {
            jsonArguments?.let {
                val limited = limit(it)
                truncated = truncated || limited.second
                limited.first
            }
        } else {
            null
        }
        val labels = if (mode == DebugCallArgumentMode.LABEL) {
            labelArguments.orEmpty().map { input ->
                val limited = limit(input.text)
                truncated = truncated || limited.second
                input.copy(text = limited.first)
            }
        } else {
            emptyList()
        }
        val script = scriptSource
            ?.takeIf { it.isNotBlank() }
            ?.let {
                val limited = limit(it)
                truncated = truncated || limited.second
                limited.first
            }
        val success = outcome is DebugCallOutcome.Success
        return DebugCallRecord(
            id = id,
            timestampMillis = timestampMillis,
            moduleName = target.moduleName,
            className = target.className,
            methodName = target.methodName,
            parameterTypes = target.parameterTypes,
            parameterNames = target.parameters.map { it.name },
            httpMethod = target.httpMethod,
            requestPath = target.requestPath,
            // 保存 baseUrl，历史详情可以还原完整地址（旧记录没有该字段）
            baseUrl = target.baseUrl,
            argumentMode = mode,
            formValues = form,
            jsonArguments = json,
            labelArguments = labels,
            argumentsText = arguments.first,
            scriptSource = script,
            success = success,
            status = when (outcome) {
                is DebugCallOutcome.Success -> "SUCCESS"
                is DebugCallOutcome.Failure -> outcome.code.code
            },
            elapsedMs = when (outcome) {
                is DebugCallOutcome.Success -> outcome.elapsedMs
                is DebugCallOutcome.Failure -> outcome.elapsedMs
            },
            returnType = (outcome as? DebugCallOutcome.Success)?.returnType,
            resultKind = (outcome as? DebugCallOutcome.Success)?.kind,
            resultText = result.first,
            truncated = truncated
        )
    }

    /** 参数快照：Label 模式按参数逐段展示，JSON 模式保留原文，表单模式展示字段值。 */
    internal fun describeArguments(
        target: DebugTarget,
        formValues: Map<String, String>,
        jsonArguments: String?,
        labelArguments: List<DebugLabelInput>?
    ): String = when {
        labelArguments != null -> buildString {
            target.parameters.forEach { parameter ->
                val input = labelArguments.firstOrNull { it.index == parameter.index } ?: return@forEach
                if (length > 0) {
                    append("\n\n")
                }
                append(parameter.name)
                    .append(" (")
                    .append(parameter.typeName)
                    .append(") [")
                    .append(input.mode.name)
                    .append("]\n")
                append(input.text.ifBlank { "<empty>" })
            }
        }.ifBlank { "<no arguments>" }

        jsonArguments != null -> jsonArguments.ifBlank { "<no arguments>" }

        formValues.isEmpty() -> "<no arguments>"

        else -> formValues.entries.joinToString("\n") { (name, value) ->
            "$name = ${value.ifBlank { "<empty>" }}"
        }
    }

    /** 结果快照：成功取正文（二进制/文件只展示元信息），失败拼错误与堆栈。 */
    internal fun describeResult(outcome: DebugCallOutcome): String = when (outcome) {
        is DebugCallOutcome.Success -> when (outcome.kind) {
            "binary" -> "Binary result: ${outcome.binary?.size ?: 0} bytes"
            "file" -> outcome.file?.let { file ->
                "File result: ${file.path} (${file.size} bytes${if (file.exists) "" else ", missing"})"
            }.orEmpty()

            "void" -> outcome.body
            "null" -> "null"
            else -> outcome.body.ifBlank { "<empty>" }
        }

        is DebugCallOutcome.Failure -> buildString {
            append(outcome.message)
            outcome.detail?.takeIf { it.isNotBlank() }?.let { append("\n\n").append(it) }
        }
    }

    /** 按上限截断单段文本；返回文本与是否发生了截断。 */
    private fun limit(text: String): Pair<String, Boolean> =
        if (text.length <= MAX_TEXT_CHARS) {
            text to false
        } else {
            text.substring(0, MAX_TEXT_CHARS) + TRUNCATED_MARKER to true
        }
}
