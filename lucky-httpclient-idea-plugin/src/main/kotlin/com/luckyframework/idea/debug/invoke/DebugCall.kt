package com.luckyframework.idea.debug.invoke

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.module.Module
import com.intellij.psi.PsiMethod
import com.luckyframework.idea.debug.DebugRenderLimits
import com.luckyframework.idea.debug.protocol.DebugErrorCode
import com.luckyframework.idea.debug.protocol.DebugProtocol
import com.luckyframework.idea.debug.protocol.DebugRequest
import com.luckyframework.idea.debug.protocol.DebugResponse
import com.luckyframework.idea.debug.rpc.DebugRpcClient
import com.luckyframework.idea.debug.rpc.DebugTimeoutException
import com.luckyframework.idea.navigator.LuckyRequestInfo
import com.luckyframework.idea.std.StdHttpClientIndex

/**
 * 一次调试目标：接口方法、请求路径及其参数元数据。
 *
 * [parameters] 的顺序与运行期方法签名一致，[parameterTypes] 用于 launcher
 * 定位重载；两者都由 [DebugTargetFactory] 在 read action 中一次性生成。
 * [httpMethod]/[baseUrl]/[requestPath] 与侧边栏同一套解析规则，供调试
 * 面板头部按“方法徽标 + 完整路径”展示；非 HTTP 方法保持为空。
 * [returnType] 是返回值的字段结构，只用于 Result JSON 的行尾注释。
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
    val returnType: DebugParameter? = null
) {

    /** 擦除泛型后的参数类型，顺序与方法签名一致。 */
    val parameterTypes: List<String> get() = parameters.map { it.typeName }

    val displayName: String get() = "$className#$methodName"
}

/**
 * PsiMethod → [DebugTarget]。
 *
 * 调用方必须已经处于 read action；参数名解析依赖注解与编译期参数名，
 * 与补全/导航栏使用同一套 [DebugParameterCollector] 规则。
 */
object DebugTargetFactory {

    fun of(module: Module, method: PsiMethod): DebugTarget? {
        val psiClass = method.containingClass ?: return null
        val className = psiClass.qualifiedName ?: return null
        val collector = DebugParameterCollector()
        val parameters = collector.collect(method)
        val signature = "${method.name}(${parameters.joinToString(", ") { it.typeName }})"
        val project = module.project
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
            returnType = collector.collectReturnType(method)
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

/** 一次调试调用的结果；UI 只消费这一层，不直接接触协议帧。 */
sealed interface DebugCallOutcome {

    data class Success(
        val returnType: String?,
        val kind: String,
        val body: String,
        val elapsedMs: Long,
        /** 结果是否由 Script 处理过。 */
        val scripted: Boolean = false,
        /** kind=binary 时的二进制内容。 */
        val binary: DebugBinaryResult? = null,
        /** kind=file 时的本地文件元信息。 */
        val file: DebugFileResult? = null
    ) : DebugCallOutcome

    data class Failure(
        val code: DebugErrorCode,
        val message: String,
        val detail: String? = null,
        val elapsedMs: Long = 0L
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
                    elapsedMs = response.elapsedMs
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
        val body = when (kind) {
            "json" -> pretty(response.payloadString("result"))
            "scalar", "text" -> response.payloadString("result").orEmpty()
            "null" -> "null"
            "void" -> "void（方法没有返回值）"
            "binary", "file" -> ""
            else -> pretty(response.payload.toString())
        }
        return DebugCallOutcome.Success(
            returnType = response.payloadString("returnType"),
            kind = kind,
            body = body,
            elapsedMs = response.elapsedMs,
            scripted = response.payloadBoolean("scripted") == true,
            binary = binary,
            file = file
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
