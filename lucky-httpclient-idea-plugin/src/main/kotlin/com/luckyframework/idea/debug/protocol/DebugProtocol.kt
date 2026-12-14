package com.luckyframework.idea.debug.protocol

/**
 * 调试协议常量。
 *
 * 与 launcher 侧 com.luckyframework.debug.DebugProtocol 必须逐字一致：
 * 版本号、操作名、错误码任何一侧调整都要同步另一端。
 */
object DebugProtocol {

    const val VERSION = 4

    const val PORT_PREFIX = "LUCKY_DEBUG_PORT="

    const val MAIN_CLASS_PROPERTY = "lucky.debug.mainClass"

    /** 集合结果二进制帧体预算（字节）的系统属性名；与 launcher 端逐字一致。 */
    const val BUNDLE_MAX_BYTES_PROPERTY = "lucky.debug.bundle.maxBytes"

    /** 集合结果默认帧体预算（MB）。 */
    const val DEFAULT_BUNDLE_MAX_BYTES_MB = 256

    const val DEFAULT_BUNDLE_MAX_BYTES = DEFAULT_BUNDLE_MAX_BYTES_MB * 1024L * 1024L

    /** 设置页允许的预算范围（MB）：下限保证集合有可用条目，上限贴近单帧长度。 */
    const val MIN_BUNDLE_MAX_BYTES_MB = 16
    const val MAX_BUNDLE_MAX_BYTES_MB = 1024

    const val FACTORY_BEAN_NAME = "__luckyHttpClientProxyFactory__"

    const val FACTORY_TYPE = "com.luckyframework.httpclient.proxy.HttpClientProxyObjectFactory"

    const val OP_HELLO = "hello"
    const val OP_STATUS = "status"
    const val OP_PING = "ping"
    const val OP_INVOKE = "invoke"
    const val OP_BUNDLE_ITEM = "bundleItem"
    const val OP_CANCEL = "cancel"
    const val OP_SHUTDOWN = "shutdown"

    const val STATE_STARTING = "STARTING"
    const val STATE_READY = "READY"
    const val STATE_FAILED = "FAILED"
    const val STATE_STOPPED = "STOPPED"

    /** 单次方法调用的默认超时（秒）；未单独设置超时的方法使用该值。 */
    const val DEFAULT_TIMEOUT_SECONDS = 60

    const val DEFAULT_TIMEOUT_MILLIS = DEFAULT_TIMEOUT_SECONDS * 1000L
    const val CONNECT_TIMEOUT_MILLIS = 5_000
    const val PING_INTERVAL_MILLIS = 10_000L

    /** 按条目懒加载的超时（毫秒）：大条目读取可能明显慢于普通调用。 */
    const val LAZY_ITEM_TIMEOUT_MILLIS = 120_000L
}

/**
 * 协议错误码。
 *
 * [UNKNOWN] 只用于插件侧兜底：launcher 返回了当前版本不认识的错误码时，
 * 界面仍需展示原始文本而不是空白。
 */
enum class DebugErrorCode(val code: String, val displayName: String) {
    PROTOCOL_MISMATCH("PROTOCOL_MISMATCH", "协议版本不匹配"),
    CONTAINER_STARTING("CONTAINER_STARTING", "容器正在启动"),
    CONTAINER_FAILED("CONTAINER_FAILED", "容器启动失败"),
    BEAN_MISSING("BEAN_MISSING", "缺少 HttpClientProxyObjectFactory"),
    BEAN_TYPE_MISMATCH("BEAN_TYPE_MISMATCH", "工厂 Bean 类型不匹配"),
    CLASS_NOT_FOUND("CLASS_NOT_FOUND", "接口类不存在"),
    METHOD_NOT_FOUND("METHOD_NOT_FOUND", "方法不存在"),
    ARGUMENT_CONVERT("ARGUMENT_CONVERT", "参数转换失败"),
    INVOCATION_TARGET("INVOCATION_TARGET", "目标方法执行失败"),
    TIMEOUT("TIMEOUT", "执行超时"),
    CANCELLED("CANCELLED", "已取消"),
    SCRIPT_COMPILE("SCRIPT_COMPILE", "Script 编译失败"),
    SCRIPT_EXECUTION("SCRIPT_EXECUTION", "Script 执行失败"),
    RESULT_EXPIRED("RESULT_EXPIRED", "结果会话已过期"),
    ITEM_NOT_LOADABLE("ITEM_NOT_LOADABLE", "条目不可加载"),
    ITEM_TOO_LARGE("ITEM_TOO_LARGE", "条目过大"),
    ITEM_READ_FAILED("ITEM_READ_FAILED", "条目读取失败"),
    INTERNAL("INTERNAL", "内部错误"),
    UNKNOWN("UNKNOWN", "未知错误");

    companion object {
        fun of(code: String?): DebugErrorCode = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}
