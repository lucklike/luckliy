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
 * 一次方法调用的历史记录。
 *
 * 记录在调用结束后由 [DebugCallRecordFactory] 生成，保存展示快照与
 * 原始输入：前者供列表/详情渲染，后者（[argumentMode]、[formValues]、
 * [jsonArguments]、[labelArguments]、[scriptSource]）用于重新打开方法时
 * 把参数和脚本带回调试页。所有文本都原样保留，不做长度截断。
 * [parameterTypes] 用于从历史记录反查 PSI 方法时区分重载，
 * [parameterDisplayTypes] 是组件视角的参数类型（继承方法已展开实参），只用于详情展示；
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
    /**
     * 参数、结果或脚本是否被截断。
     *
     * 新记录不再截断，创建时恒为 false；只有旧版本保存的历史可能为 true，
     * 详情页据此提示当前快照不完整。
     */
    val truncated: Boolean,
    /** 用户手动添加的标记；null 表示未标记。 */
    val tag: DebugCallTag? = null,
    /**
     * 组件视角的擦除参数类型，与 [parameterTypes] 一一对应，只用于详情展示。
     *
     * 继承方法在这里是展开后的类型（`selectList(User)`），比声明视角的
     * `selectList(Object)` 更易读；旧版本记录没有该字段，展示时回退 [parameterTypes]。
     */
    val parameterDisplayTypes: List<String> = emptyList(),
    /**
     * 方法执行前的准备耗时（首次取工厂 bean/创建代理会触发容器初始化、
     * 类加载与参数绑定）。-1 表示旧记录或旧 launcher 未回传。
     * [elapsedMs] 是包含准备阶段的总耗时，两者结合才能看出耗时构成。
     */
    val prepareMs: Long = -1L,
    /** 方法执行耗时（含结果脚本）；-1 表示未知。 */
    val executeMs: Long = -1L,
    /**
     * 本次调用前容器启动耗时：点击执行时容器未就绪，先编译并启动
     * launcher 进程与 Spring Boot 容器，就绪后自动执行了这次调用。
     * -1 表示容器在调用前已就绪（或旧记录未采集）。它不属于
     * [elapsedMs]，只有单独展示才能解释“为什么这次等得久”。
     */
    val startupMs: Long = -1L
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
     * 首次搜索时构建并缓存，避免每次击键对全部历史记录重复做整段小写
     * 转换；参数与结果全文参与过滤，便于在大正文里定位内容。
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
            append(argumentsText)
            append('\n')
            append(resultText)
        }.lowercase()
    }
}

/**
 * [DebugCallRecord] 的构造规则。
 *
 * 与 UI/平台服务无关，便于单测覆盖参数/结果快照与状态映射。
 *
 * 参数、结果与脚本都按调用时的原文保存：大参数与大结果不做任何长度
 * 截断，历史详情可以原样回看并复制。
 */
object DebugCallRecordFactory {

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
    ): DebugCallRecord {
        val mode = when {
            labelArguments != null -> DebugCallArgumentMode.LABEL
            jsonArguments != null -> DebugCallArgumentMode.JSON
            else -> DebugCallArgumentMode.FORM
        }
        val arguments = describeArguments(target, formValues, jsonArguments, labelArguments)
        val result = describeResult(outcome)
        // 普通调用存组件视角的返回类型（继承方法不展示父接口的 E / Result<E>）；
        // 脚本结果与 API 声明无关，保留 launcher 回传的类型
        val returnType = (outcome as? DebugCallOutcome.Success)?.let { success ->
            if (success.scripted) {
                success.returnType
            } else {
                target.returnType?.genericTypeName ?: success.returnType
            }
        }

        // 原始输入按调用时的原文保存，回填调试页时不丢内容
        val form = if (mode == DebugCallArgumentMode.FORM) formValues else emptyMap()
        val json = if (mode == DebugCallArgumentMode.JSON) jsonArguments else null
        val labels = if (mode == DebugCallArgumentMode.LABEL) labelArguments.orEmpty() else emptyList()
        val script = scriptSource?.takeIf { it.isNotBlank() }
        val success = outcome is DebugCallOutcome.Success
        return DebugCallRecord(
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
            // 保存 baseUrl，历史详情可以还原完整地址（旧记录没有该字段）
            baseUrl = target.baseUrl,
            argumentMode = mode,
            formValues = form,
            jsonArguments = json,
            labelArguments = labels,
            argumentsText = arguments,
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
            prepareMs = when (outcome) {
                is DebugCallOutcome.Success -> outcome.prepareMs
                is DebugCallOutcome.Failure -> outcome.prepareMs
            },
            executeMs = when (outcome) {
                is DebugCallOutcome.Success -> outcome.executeMs
                is DebugCallOutcome.Failure -> outcome.executeMs
            },
            startupMs = startupMs,
            returnType = returnType,
            resultKind = (outcome as? DebugCallOutcome.Success)?.kind,
            resultText = result,
            truncated = false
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
