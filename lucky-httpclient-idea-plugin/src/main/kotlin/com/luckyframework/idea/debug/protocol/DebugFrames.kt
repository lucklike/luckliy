package com.luckyframework.idea.debug.protocol

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 一条调试请求。
 *
 * payload 的字段直接平铺到帧顶层（如 className/methodName），
 * 与 launcher 侧的读取方式保持一致。
 */
class DebugRequest(
    val id: String,
    val op: String,
    val payload: JsonObject = JsonObject()
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("id", id)
        addProperty("op", op)
        addProperty("protocolVersion", DebugProtocol.VERSION)
        payload.entrySet().forEach { (key, value) -> add(key, value) }
    }
}

/**
 * 一条调试响应。
 *
 * elapsedMs 由 launcher 在发送前统一写入；连接断开等异常路径可能缺失，
 * 因此解析时允许缺省为 0。[body] 是帧体里的原始二进制内容。
 *
 * prepareMs / executeMs / encodeMs 是 invoke 的阶段耗时：
 * [prepareMs] 是方法执行前的准备（容器/代理初始化、类加载、参数绑定），
 * [executeMs] 是方法执行，[encodeMs] 是结果编码。旧 launcher 与失败路径
 * 可能只回传部分字段，解析时缺省为 -1 表示未知。
 */
class DebugResponse(
    val id: String,
    val op: String,
    val ok: Boolean,
    val errorCode: String?,
    val errorMessage: String?,
    val stackTrace: String?,
    val elapsedMs: Long,
    val payload: JsonObject,
    val body: ByteArray? = null,
    val prepareMs: Long = -1L,
    val executeMs: Long = -1L,
    val encodeMs: Long = -1L
) {
    val error: DebugErrorCode
        get() = DebugErrorCode.of(errorCode)

    fun payloadString(name: String): String? = payload.stringOrNull(name)

    fun payloadBoolean(name: String): Boolean? =
        payload.get(name)?.takeIf { !it.isJsonNull }?.asBoolean

    fun payloadLong(name: String): Long =
        payload.get(name)?.takeIf { !it.isJsonNull }?.asLong ?: 0L

    companion object {
        fun parse(header: String, body: ByteArray? = null): DebugResponse {
            val json = JsonParser.parseString(header).asJsonObject
            return DebugResponse(
                id = json.string("id"),
                op = json.string("op"),
                ok = json.get("ok")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
                errorCode = json.stringOrNull("errorCode"),
                errorMessage = json.stringOrNull("errorMessage"),
                stackTrace = json.stringOrNull("stackTrace"),
                elapsedMs = json.get("elapsedMs")?.takeIf { !it.isJsonNull }?.asLong ?: 0L,
                payload = json.getAsJsonObject("payload") ?: JsonObject(),
                body = body,
                prepareMs = json.longOrMinusOne("prepareMs"),
                executeMs = json.longOrMinusOne("executeMs"),
                encodeMs = json.longOrMinusOne("encodeMs")
            )
        }
    }
}

internal fun JsonObject.string(name: String): String =
    stringOrNull(name) ?: ""

/** 阶段耗时字段：缺失或无法解析时返回 -1，表示旧 launcher 未回传。 */
internal fun JsonObject.longOrMinusOne(name: String): Long {
    val value: JsonElement = get(name) ?: return -1L
    if (value.isJsonNull) {
        return -1L
    }
    return runCatching { value.asLong }.getOrDefault(-1L)
}

internal fun JsonObject.stringOrNull(name: String): String? {
    val value: JsonElement = get(name) ?: return null
    return if (value.isJsonNull) null else value.asString
}

internal fun JsonObject.objectOrNull(name: String): JsonObject? {
    val value: JsonElement = get(name) ?: return null
    return if (value.isJsonObject) value.asJsonObject else null
}
