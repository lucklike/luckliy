package com.luckyframework.idea.debug.history

import com.luckyframework.idea.debug.invoke.DebugBundleItem
import com.luckyframework.idea.debug.invoke.DebugCallOutcome
import com.luckyframework.idea.debug.invoke.DebugLabelInput
import com.luckyframework.idea.debug.invoke.DebugResultBundle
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
 * 一次方法调用的历史索引。
 *
 * 记录在调用结束后由 [DebugCallRecordFactory] 生成，只承载展示与去重所需的
 * **元数据**：类名/方法名/参数类型、请求行、耗时、状态、Bean、tag、结果
 * 字符数、参数与脚本指纹，以及指向外置正文文件的 [payloadFile]。
 *
 * 参数字符串、脚本原文、结果正文、formValues、labelArguments 一律写入
 * [DebugCallHistoryBlobStore] 指向的 system path 目录，XML 里不再内联。
 * UI 通过 [DebugCallHistoryService.loadPayload] 拿回完整 [DebugCallPayload]
 * （服务内部带 LRU 缓存）。去重按 [argumentFingerprint] 与
 * [scriptFingerprint] 判定，不需要读盘。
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
    /**
     * 组件视角的擦除参数类型，与 [parameterTypes] 一一对应，只用于详情展示。
     *
     * 继承方法在这里是展开后的类型（`selectList(User)`），比声明视角的
     * `selectList(Object)` 更易读；旧版本记录没有该字段，展示时回退 [parameterTypes]。
     */
    val parameterDisplayTypes: List<String> = emptyList(),
    val httpMethod: String?,
    val requestPath: String?,
    /** 组件级地址前缀（类注解 url / YAML baseUrl）；用于还原完整请求地址。 */
    val baseUrl: String? = null,
    /** 参数输入方式；回填调试页时按此恢复对应模式的控件。 */
    val argumentMode: DebugCallArgumentMode = DebugCallArgumentMode.FORM,
    val success: Boolean,
    /** 成功时为 `SUCCESS`，失败时为错误码（如 `TIMEOUT`、`INVOCATION_TARGET`）。 */
    val status: String,
    val elapsedMs: Long,
    val returnType: String?,
    val resultKind: String?,
    /**
     * 参数、结果或脚本是否被截断。
     *
     * 单条结果正文超过 [DebugCallHistoryService.MAX_RESULT_HARD_CAP_CHARS]
     * 时工厂会截断并置 true；详情页据此提示当前快照不完整。
     */
    val truncated: Boolean,
    /** 用户手动添加的标记；null 表示未标记。 */
    val tag: DebugCallTag? = null,
    /**
     * 容器单例模式的 Bean 名（invokeMode=bean）；null 表示 Lucky 代理调用。
     *
     * 同一类既是被调试组件又是容器 Bean 时，两种执行模式的目标语义不同：
     * 打开历史记录重建调试页时要按它回到 bean 模式，不能静默退化为代理。
     */
    val beanName: String? = null,
    /**
     * 本次调用前的准备耗时（首次取工厂 bean/创建代理会触发容器初始化、
     * 类加载与参数绑定）。-1 表示旧 launcher 未回传。
     * [elapsedMs] 是包含准备、执行与编码阶段的总耗时，几段结合才能看出耗时构成。
     */
    val prepareMs: Long = -1L,
    /** 方法执行耗时（含结果脚本）；-1 表示未知。 */
    val executeMs: Long = -1L,
    /**
     * 结果编码耗时（读取 InputStream/资源集合、序列化返回值）。-1 表示旧
     * launcher 未回传；[elapsedMs] 扣除准备与执行后的主要耗时通常在这里。
     */
    val encodeMs: Long = -1L,
    /**
     * 本次调用前容器启动耗时：点击执行时容器未就绪，先编译并启动
     * launcher 进程与 Spring Boot 容器，就绪后自动执行了这次调用。
     * -1 表示容器在调用前已就绪。
     */
    val startupMs: Long = -1L,
    /** 大字段外置文件名，相对 [DebugCallHistoryBlobStore.root]。 */
    val payloadFile: String,
    /** 参数字符串指纹（见 [DebugCallPayload.argumentFingerprint]）；去重按它判断。 */
    val argumentFingerprint: Long,
    /** 脚本原文的指纹（见 [DebugCallPayload.scriptFingerprint]）；去重按它判断。 */
    val scriptFingerprint: Long,
    /** 结果正文字符数，供表格、容量淘汰与 Copy 按钮可用态判断，不需要读文件。 */
    val resultSizeChars: Int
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
     * 的历史记录退化为 path 本身。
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
     * 历史按该条件去重：参数与脚本完全相同的重复调用只保留最新一条。
     * 参数字段与脚本字段现在都在外置 payload 文件里，比较用 64 位指纹
     * 即可——单次会话记录数量级下指纹碰撞概率可忽略（500 条量级 &lt; 1e-15）。
     */
    fun hasSameInvocation(other: DebugCallRecord): Boolean =
        moduleName == other.moduleName &&
            className == other.className &&
            methodName == other.methodName &&
            parameterTypes == other.parameterTypes &&
            // bean 与 proxy 语义不同：同方法同参数也不能互相顶替去重
            beanName == other.beanName &&
            argumentMode == other.argumentMode &&
            scriptFingerprint == other.scriptFingerprint &&
            argumentFingerprint == other.argumentFingerprint
}

/**
 * [DebugCallRecord] 的构造规则。
 *
 * 与 UI/平台服务无关，便于单测覆盖参数/结果快照与状态映射。
 *
 * 工厂同时产出 [DebugCallRecordFactory.Result.record] 与
 * [DebugCallRecordFactory.Result.payload]：前者是索引（写 XML），后者是
 * 大字段集合（写外置文件）。调用方（[DebugCallHistoryService]）负责落盘。
 */
object DebugCallRecordFactory {

    /** 工厂输出：索引 + 正文，供 service 分别落到 XML 与 payload 文件。 */
    data class Result(
        val record: DebugCallRecord,
        val payload: DebugCallPayload
    )

    /**
     * 从一次调用结果构造历史索引 + 外置正文。
     *
     * [MAX_RESULT_HARD_CAP_CHARS] 之外的正文一次性截断并置 `truncated`，
     * 保证 payload 文件不会把磁盘吃爆。
     */
    fun create(
        target: DebugTarget,
        formValues: Map<String, String> = emptyMap(),
        jsonArguments: String? = null,
        labelArguments: List<DebugLabelInput>? = null,
        scriptSource: String? = null,
        outcome: DebugCallOutcome,
        id: Long,
        timestampMillis: Long = System.currentTimeMillis(),
        startupMs: Long = -1L
    ): Result {
        val mode = when {
            labelArguments != null -> DebugCallArgumentMode.LABEL
            jsonArguments != null -> DebugCallArgumentMode.JSON
            else -> DebugCallArgumentMode.FORM
        }
        val arguments = describeArguments(target, formValues, jsonArguments, labelArguments)
        val rawResult = describeResult(outcome)
        val hardTruncated = rawResult.length > DebugCallHistoryService.MAX_RESULT_HARD_CAP_CHARS
        val result = if (hardTruncated) {
            rawResult.substring(0, DebugCallHistoryService.MAX_RESULT_HARD_CAP_CHARS)
        } else {
            rawResult
        }
        // 普通调用存组件视角的返回类型（继承方法不展示父接口的 E / Result<E>）；
        // 脚本结果与 API 声明无关，保留 launcher 回传的类型
        val returnType = (outcome as? DebugCallOutcome.Success)?.let { success ->
            if (success.scripted) {
                success.returnType
            } else {
                target.returnType?.genericTypeName ?: success.returnType
            }
        }
        // 原始输入按调用时的原文放入 payload，回填调试页时不丢内容
        val form = if (mode == DebugCallArgumentMode.FORM) formValues else emptyMap()
        val json = if (mode == DebugCallArgumentMode.JSON) jsonArguments else null
        val labels = if (mode == DebugCallArgumentMode.LABEL) labelArguments.orEmpty() else emptyList()
        val script = scriptSource?.takeIf { it.isNotBlank() }
        val success = outcome is DebugCallOutcome.Success
        val payload = DebugCallPayload(
            argumentsText = arguments,
            jsonArguments = json,
            scriptSource = script,
            formValues = form,
            labelArguments = labels,
            resultText = result
        )
        // payloadFile 由 service 写入时补上；工厂只负责给出内容与指纹
        val record = DebugCallRecord(
            id = id,
            timestampMillis = timestampMillis,
            moduleName = target.moduleName,
            className = target.className,
            methodName = target.methodName,
            parameterTypes = target.parameterTypes,
            parameterDisplayTypes = target.displayParameterTypes,
            parameterNames = target.parameters.map { it.name },
            httpMethod = target.httpMethod,
            requestPath = target.requestPath,
            baseUrl = target.baseUrl,
            argumentMode = mode,
            success = success,
            status = when (outcome) {
                is DebugCallOutcome.Success -> "SUCCESS"
                is DebugCallOutcome.Failure -> outcome.code.code
            },
            elapsedMs = when (outcome) {
                is DebugCallOutcome.Success -> outcome.elapsedMs
                is DebugCallOutcome.Failure -> outcome.elapsedMs
            },
            prepareMs = when (outcome) {
                is DebugCallOutcome.Success -> outcome.prepareMs
                is DebugCallOutcome.Failure -> outcome.prepareMs
            },
            executeMs = when (outcome) {
                is DebugCallOutcome.Success -> outcome.executeMs
                is DebugCallOutcome.Failure -> outcome.executeMs
            },
            encodeMs = when (outcome) {
                is DebugCallOutcome.Success -> outcome.encodeMs
                // 失败路径不产出编码结果
                is DebugCallOutcome.Failure -> -1L
            },
            startupMs = startupMs,
            returnType = returnType,
            resultKind = (outcome as? DebugCallOutcome.Success)?.kind,
            truncated = hardTruncated,
            beanName = target.beanName,
            payloadFile = "",
            argumentFingerprint = payload.argumentFingerprint(),
            scriptFingerprint = payload.scriptFingerprint(),
            resultSizeChars = result.length
        )
        return Result(record, payload)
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
                    .append(parameter.displayTypeName)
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

    /** 结果快照：成功取正文（二进制/文件/集合只展示元信息），失败拼错误与堆栈。 */
    internal fun describeResult(outcome: DebugCallOutcome): String = when (outcome) {
        is DebugCallOutcome.Success -> when (outcome.kind) {
            "binary" -> "Binary result: ${outcome.binary?.size ?: 0} bytes"
            "file" -> outcome.file?.let { file ->
                "File result: ${file.path} (${file.size} bytes${if (file.exists) "" else ", missing"})"
            }.orEmpty()

            "bundle" -> describeBundle(outcome.bundle)
            "void" -> outcome.body
            "null" -> "null"
            else -> outcome.body.ifBlank { "<empty>" }
        }

        is DebugCallOutcome.Failure -> buildString {
            append(outcome.message)
            outcome.detail?.takeIf { it.isNotBlank() }?.let { append("\n\n").append(it) }
        }
    }

    /** 集合结果快照：只记录条目数量与每项元信息，二进制内容本身不进历史。 */
    private fun describeBundle(bundle: DebugResultBundle?): String {
        if (bundle == null || bundle.items.isEmpty()) {
            return "Bundle result: <empty>"
        }
        return buildString {
            append("Bundle result: ").append(bundle.items.size).append(" items")
            if (bundle.omittedCount > 0) {
                append(" (").append(bundle.omittedCount).append(" skipped)")
            }
            bundle.items.forEach { item ->
                append('\n')
                append('#').append(item.index).append(' ')
                when (item) {
                    is DebugBundleItem.Binary -> append("binary ")
                        .append(item.name)
                        .append(" (").append(item.size).append(" bytes)")

                    is DebugBundleItem.File -> append("file ")
                        .append(item.path)
                        .append(" (").append(item.size).append(" bytes")
                        .append(if (item.exists) "" else ", missing")
                        .append(')')

                    is DebugBundleItem.Skipped -> append("skipped ")
                        .append(item.name)
                        .append(": ").append(item.reason)
                }
            }
        }
    }
}
