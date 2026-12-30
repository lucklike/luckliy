package com.luckyframework.idea.debug.invoke

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.module.Module
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.luckyframework.idea.debug.DebugRenderLimits
import com.luckyframework.idea.debug.protocol.DebugErrorCode
import com.luckyframework.idea.debug.protocol.DebugProtocol
import com.luckyframework.idea.debug.protocol.DebugRequest
import com.luckyframework.idea.debug.protocol.DebugResponse
import com.luckyframework.idea.debug.protocol.stringOrNull
import com.luckyframework.idea.debug.rpc.DebugRpcClient
import com.luckyframework.idea.debug.rpc.DebugTimeoutException
import com.luckyframework.idea.navigator.LuckyRequestInfo
import com.luckyframework.idea.std.StdHttpClientIndex

/**
 * 一次调试目标：接口方法、请求路径及其参数元数据。
 *
 * [parameters] 的顺序与运行期方法签名一致，[parameterTypes] 是方法声明视角的
 * 擦除签名，用于 launcher 匹配运行期重载；[displayParameterTypes] 是组件视角，
 * 用于 UI 展示。两者都由 [DebugTargetFactory] 在 read action 中一次性生成。
 * [httpMethod]/[baseUrl]/[requestPath] 与侧边栏同一套解析规则，供调试
 * 面板头部按“方法徽标 + 完整路径”展示；非 HTTP 方法保持为空。
 * [returnType] 是返回值的字段结构，只用于 Result JSON 的行尾注释。
 * [invokeMode] 决定 launcher 取执行目标的方式：proxy（缺省，Lucky 组件
 * 代理对象）或 bean（容器真实单例）；bean 模式下 [beanName] 优先于类名定位。
 */
data class DebugTarget(
    val moduleName: String,
    val className: String,
    val methodName: String,
    val parameters: List<DebugParameter>,
    val signature: String,
    val httpMethod: String? = null,
    val baseUrl: String? = null,
    val requestPath: String? = null,
    val returnType: DebugParameter? = null,
    val invokeMode: String = DebugProtocol.MODE_PROXY,
    val beanName: String? = null
) {

    /**
     * 运行期定位重载使用的擦除签名，顺序与方法签名一致。
     *
     * 继承方法取声明视角：`BaseDBApi<E>#selectList(E)` 在运行期是
     * `selectList(Object)`，组件视角的 `selectList(User)` 反而匹配不到。
     */
    val parameterTypes: List<String> get() = parameters.map { it.typeName }

    /** 组件视角的擦除类型：继承方法按组件类实参展开，只用于 UI 展示与反查 PSI。 */
    val displayParameterTypes: List<String> get() = parameters.map { it.displayTypeName }

    val displayName: String get() = "$className#$methodName"
}

/**
 * PsiMethod → [DebugTarget]。
 *
 * 调用方必须已经处于 read action；参数名解析依赖注解与编译期参数名，
 * 与补全/导航栏使用同一套 [DebugParameterCollector] 规则。
 */
object DebugTargetFactory {

    /**
     * [ownerClass] 是方法向外暴露的组件类：方法可能声明在父接口/父类中，
     * 代理对象、baseUrl 与 YAML 配置都属于组件类而不是声明类。未指定时
     * 使用方法的声明类。
     *
     * [beanName] 非空时目标是容器真实单例（Spring Beans 分组入口）：
     * 执行模式切到 bean，launcher 按名字 getBean；HTTP 路径信息不再解析，
     * 因为 Bean 方法不是远程接口。
     */
    fun of(
        module: Module,
        method: PsiMethod,
        ownerClass: PsiClass? = null,
        beanName: String? = null
    ): DebugTarget? {
        val psiClass = ownerClass?.takeIf { it.isValid } ?: method.containingClass ?: return null
        val className = psiClass.qualifiedName ?: return null
        val collector = DebugParameterCollector()
        // 继承方法的参数/返回值按组件类的类型实参展开，避免调试页退化为 Object
        val parameters = collector.collect(method, psiClass)
        // 签名是展示文本，用组件视角；协议里的 parameterTypes 保持声明视角
        val signature = "${method.name}(${parameters.joinToString(", ") { it.displayTypeName }})"
        val project = module.project
        val bean = beanName?.takeIf { it.isNotBlank() }
        if (bean != null) {
            return DebugTarget(
                moduleName = module.name,
                className = className,
                methodName = method.name,
                parameters = parameters,
                signature = signature,
                returnType = collector.collectReturnType(method, psiClass),
                invokeMode = DebugProtocol.MODE_BEAN,
                beanName = bean
            )
        }
        val entry = StdHttpClientIndex.getInstance(project).entryOf(psiClass)
        val apiId = LuckyRequestInfo.apiIdOf(entry, method)
        val httpMethod = LuckyRequestInfo.httpMethodOf(method, entry, apiId)
        return DebugTarget(
            moduleName = module.name,
            className = className,
            methodName = method.name,
            parameters = parameters,
            signature = signature,
            httpMethod = httpMethod,
            baseUrl = LuckyRequestInfo.baseUrlPresentationOf(project, psiClass)?.text,
            requestPath = LuckyRequestInfo.pathPresentationOf(method, entry, apiId, httpMethod)?.text,
            returnType = collector.collectReturnType(method, psiClass)
        )
    }
}

/** 二进制结果：帧体里的原始内容与大小。 */
class DebugBinaryResult(
    val content: ByteArray,
    val size: Long
)

/** 本地文件结果：launcher 只回传路径与元信息，内容由 IDE 端同机读取。 */
data class DebugFileResult(
    val path: String,
    val size: Long,
    val exists: Boolean = true
)

/** kind=bundle 时的一个条目：二进制片段、本地文件或未传输的占位项。 */
sealed class DebugBundleItem {
    abstract val index: Int
    abstract val name: String
    abstract val size: Long

    /**
     * 二进制条目。[body] 是整帧共享的原始帧体，[offset]/[length] 定位当前条目；
     * 解析时不逐项复制，只有真正渲染或保存时才调用 [bytes] 切片。
     */
    class Binary(
        override val index: Int,
        override val name: String,
        override val size: Long,
        val body: ByteArray?,
        val offset: Int,
        val length: Int,
        /**
         * 是否携带字节内容。历史记录只保存条目清单（名称与大小），
         * 从中还原的条目没有内容，此标记为 false 以区别于 0 字节结果。
         */
        val contentAvailable: Boolean = true
    ) : DebugBundleItem() {

        /** 当前条目的字节内容；切片越界或历史快照无内容时返回空数组，避免 UI 侧再判空。 */
        fun bytes(): ByteArray {
            if (!contentAvailable) {
                return ByteArray(0)
            }
            val source = body ?: return ByteArray(0)
            if (offset < 0 || length <= 0 || offset > source.size || length > source.size - offset) {
                return ByteArray(0)
            }
            return source.copyOfRange(offset, offset + length)
        }

        /**
         * 只读取条目前 [maxBytes] 字节，用于类型探测等轻量读取；
         * 与 [bytes] 共享帧体切片，避免为嗅探复制整个条目。
         */
        fun prefix(maxBytes: Int): ByteArray {
            if (!contentAvailable || maxBytes <= 0) {
                return ByteArray(0)
            }
            val source = body ?: return ByteArray(0)
            if (offset < 0 || length <= 0 || offset > source.size || length > source.size - offset) {
                return ByteArray(0)
            }
            val count = minOf(length, maxBytes)
            return source.copyOfRange(offset, offset + count)
        }
    }

    /** 本地文件条目：只带路径与元信息，内容由 IDE 端同机读取。 */
    class File(
        override val index: Int,
        override val name: String,
        val path: String,
        override val size: Long,
        val exists: Boolean
    ) : DebugBundleItem()

    /**
     * 未传输的条目（null 元素、超出预算/条目数或读取失败），保留原因与已知大小。
     * [loadable] 表示 launcher 结果会话仍保留该条目，可通过 OP_BUNDLE_ITEM 按需加载。
     */
    class Skipped(
        override val index: Int,
        override val name: String,
        override val size: Long,
        val reason: String,
        val loadable: Boolean = false
    ) : DebugBundleItem()
}

/** kind=bundle 时的条目清单；[totalBytes] 是帧体实际传输的二进制字节数。 */
data class DebugResultBundle(
    val items: List<DebugBundleItem>,
    val totalBytes: Long,
    val omittedCount: Int = 0
)

/** 一次调试调用的结果；UI 只消费这一层，不直接接触协议帧。 */
sealed interface DebugCallOutcome {

    data class Success(
        val returnType: String?,
        val kind: String,
        val body: String,
        val elapsedMs: Long,
        /**
         * 方法执行耗时与执行前的准备耗时（首次取工厂 bean/创建代理会触发
         * 容器初始化，两者差别可能达到数秒）。-1 表示旧 launcher 未回传。
         */
        val prepareMs: Long = -1L,
        val executeMs: Long = -1L,
        /** 结果编码耗时；不参与历史展示，保留给诊断。 */
        val encodeMs: Long = -1L,
        /** 结果是否由 Script 处理过。 */
        val scripted: Boolean = false,
        /** kind=binary 时的二进制内容。 */
        val binary: DebugBinaryResult? = null,
        /** kind=file 时的本地文件元信息。 */
        val file: DebugFileResult? = null,
        /** kind=bundle 时的条目清单。 */
        val bundle: DebugResultBundle? = null,
        /** 结果会话标识：存在可懒加载条目时由 launcher 分配，用于 OP_BUNDLE_ITEM。 */
        val resultId: String? = null
    ) : DebugCallOutcome

    data class Failure(
        val code: DebugErrorCode,
        val message: String,
        val detail: String? = null,
        val elapsedMs: Long = 0L,
        /** 失败发生时的准备/执行耗时；准备阶段失败时 [executeMs] 为 -1。 */
        val prepareMs: Long = -1L,
        val executeMs: Long = -1L
    ) : DebugCallOutcome
}

/**
 * 调试调用执行器：参数编码 → invoke 帧 → 返回值格式化。
 *
 * [invoker] 注入真实的 RPC 通道（UI 里是 DebugContainerService#invoke），
 * 单测可以直接替换成固定响应。本类不依赖 IntelliJ 平台服务与 UI。
 */
class DebugCallExecutor(
    private val invoker: (DebugRequest, Long) -> DebugResponse
) {

    fun invoke(
        target: DebugTarget,
        formValues: Map<String, String> = emptyMap(),
        jsonArguments: String? = null,
        labelArguments: List<DebugLabelInput>? = null,
        timeoutMillis: Long = DebugProtocol.DEFAULT_TIMEOUT_MILLIS,
        /** 结果处理脚本（Java 源码）；空白表示恒等，不发送脚本节点。 */
        scriptSource: String? = null
    ): DebugCallOutcome {
        val arguments = try {
            when {
                // Label 模式每个参数各自选择 Simple/Json/Java，编码器按模式分派
                labelArguments != null -> DebugArgumentCodec.encodeLabel(labelArguments, target.parameters)
                jsonArguments != null -> DebugArgumentCodec.encodeJson(jsonArguments, target.parameters)
                else -> DebugArgumentCodec.encodeForm(formValues, target.parameters)
            }
        } catch (e: DebugArgumentCodec.CodecException) {
            return DebugCallOutcome.Failure(DebugErrorCode.UNKNOWN, "参数格式错误", e.message)
        }

        val payload = JsonObject().apply {
            addProperty("className", target.className)
            addProperty("methodName", target.methodName)
            addProperty("invokeMode", target.invokeMode)
            target.beanName?.takeIf { it.isNotBlank() }?.let { addProperty("beanName", it) }
            add("parameterTypes", JsonArray().apply {
                target.parameterTypes.forEach { add(it) }
            })
            add("arguments", arguments)
            if (!scriptSource.isNullOrBlank()) {
                add("resultScript", JsonObject().apply {
                    addProperty("language", "java")
                    addProperty("source", scriptSource)
                })
            }
        }
        val request = DebugRequest(DebugRpcClient.newId(), DebugProtocol.OP_INVOKE, payload)

        return try {
            val response = invoker(request, timeoutMillis)
            if (response.ok) {
                successOf(response)
            } else {
                DebugCallOutcome.Failure(
                    code = response.error,
                    message = response.errorMessage?.takeIf { it.isNotBlank() } ?: "调用失败",
                    detail = response.stackTrace,
                    elapsedMs = response.elapsedMs,
                    prepareMs = response.prepareMs,
                    executeMs = response.executeMs
                )
            }
        } catch (e: DebugTimeoutException) {
            DebugCallOutcome.Failure(
                DebugErrorCode.TIMEOUT,
                "执行超时（${e.timeoutMillis}ms），目标方法可能仍在运行",
                null
            )
        } catch (e: Throwable) {
            DebugCallOutcome.Failure(
                DebugErrorCode.UNKNOWN,
                e.message ?: e.javaClass.name,
                null
            )
        }
    }

    /**
     * 返回值格式化。
     *
     * launcher 已把结果编码为 resultKind + 文本；这里只做展示层处理：
     * JSON 重新缩进、二进制给出长度。
     */
    private fun successOf(response: DebugResponse): DebugCallOutcome.Success {
        val kind = response.payloadString("resultKind") ?: "unknown"
        val binary = if (kind == "binary") {
            val content = response.body ?: ByteArray(0)
            DebugBinaryResult(
                content = content,
                size = response.payloadLong("size").takeIf { it > 0 } ?: content.size.toLong()
            )
        } else {
            null
        }
        val file = if (kind == "file") {
            DebugFileResult(
                path = response.payloadString("filePath").orEmpty(),
                size = response.payloadLong("size"),
                exists = response.payloadBoolean("exists") != false
            )
        } else {
            null
        }
        val bundle = if (kind == "bundle") bundleOf(response) else null
        val body = when (kind) {
            "json" -> pretty(response.payloadString("result"))
            "scalar", "text" -> response.payloadString("result").orEmpty()
            "null" -> "null"
            "void" -> "void（方法没有返回值）"
            "binary", "file", "bundle" -> ""
            else -> pretty(response.payload.toString())
        }
        return DebugCallOutcome.Success(
            returnType = response.payloadString("returnType"),
            kind = kind,
            body = body,
            elapsedMs = response.elapsedMs,
            prepareMs = response.prepareMs,
            executeMs = response.executeMs,
            encodeMs = response.encodeMs,
            scripted = response.payloadBoolean("scripted") == true,
            binary = binary,
            file = file,
            bundle = bundle,
            resultId = response.payloadString("resultId")
        )
    }

    /**
     * 解析 kind=bundle 的条目清单。
     *
     * binary 条目只记录帧体内的 offset/length，不在这里复制字节；
     * 帧体缺失或片段越界时降级为 [DebugBundleItem.Skipped]，
     * 避免一条坏数据拖垮整组结果。
     */
    private fun bundleOf(response: DebugResponse): DebugResultBundle {
        val items = ArrayList<DebugBundleItem>()
        val itemsNode = response.payload.get("items")
        if (itemsNode != null && itemsNode.isJsonArray) {
            itemsNode.asJsonArray.forEachIndexed { position, element ->
                if (!element.isJsonObject) {
                    return@forEachIndexed
                }
                val node = element.asJsonObject
                val index = node.longOrNull("index")?.toInt() ?: position
                val name = node.stringOrNull("name")?.takeIf { it.isNotBlank() } ?: "[$index]"
                val size = node.longOrNull("size") ?: -1L
                when (node.stringOrNull("kind")) {
                    "binary" -> {
                        val offset = node.longOrNull("offset")
                        val length = node.longOrNull("length")
                        val body = response.body
                        // 空片段（length == 0）不占帧体，全空集合时 launcher 不会发送 body
                        if (offset == null || length == null || offset < 0L || length < 0L ||
                            offset + length > (body?.size ?: 0).toLong()
                        ) {
                            items.add(DebugBundleItem.Skipped(index, name, size, "body unavailable"))
                        } else {
                            items.add(
                                DebugBundleItem.Binary(
                                    index = index,
                                    name = name,
                                    size = if (size >= 0L) size else length,
                                    body = body,
                                    offset = offset.toInt(),
                                    length = length.toInt()
                                )
                            )
                        }
                    }

                    "file" -> items.add(
                        DebugBundleItem.File(
                            index = index,
                            name = name,
                            path = node.stringOrNull("path").orEmpty(),
                            size = size,
                            exists = node.booleanOrNull("exists") != false
                        )
                    )

                    else -> items.add(
                        DebugBundleItem.Skipped(
                            index = index,
                            name = name,
                            size = size,
                            reason = node.stringOrNull("reason")?.takeIf { it.isNotBlank() } ?: "skipped",
                            loadable = node.booleanOrNull("loadable") == true
                        )
                    )
                }
            }
        }
        return DebugResultBundle(
            items = items,
            totalBytes = response.payloadLong("bodyBytes"),
            omittedCount = response.payloadLong("omittedCount").toInt()
        )
    }

    private fun pretty(text: String?): String {
        if (text.isNullOrBlank()) {
            return ""
        }
        // 超过展示阈值的正文不做 JSON 美化：解析与重排的开销远大于收益，
        // 结果面板也会降级为纯文本展示
        if (text.length > DebugRenderLimits.MAX_RENDERED_CHARS) {
            return text
        }
        return runCatching { PRETTY.toJson(JsonParser.parseString(text)) }.getOrDefault(text)
    }

    private companion object {
        private val PRETTY = GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create()
    }
}

private fun JsonObject.longOrNull(name: String): Long? {
    val value = get(name) ?: return null
    if (value.isJsonNull) {
        return null
    }
    return runCatching { value.asLong }.getOrNull()
}

private fun JsonObject.booleanOrNull(name: String): Boolean? {
    val value = get(name) ?: return null
    if (value.isJsonNull) {
        return null
    }
    return runCatching { value.asBoolean }.getOrNull()
}
