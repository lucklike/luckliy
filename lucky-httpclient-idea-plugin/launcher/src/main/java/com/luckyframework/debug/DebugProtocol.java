package com.luckyframework.debug;

/**
 * 调试协议常量。
 *
 * 与插件侧 com.luckyframework.idea.debug.protocol.DebugProtocol 必须逐字一致，
 * 版本号、操作名、错误码任何一侧调整都要同步另一端。
 */
public final class DebugProtocol {

    /**
     * 协议版本，两端不一致时拒绝服务。版本 6 新增 OP_BEANS 运行期容器 Bean 清单；
     * 版本 5 的 invoke 新增 invokeMode/beanName，支持容器真实单例（Spring Bean）执行。
     */
    public static final int VERSION = 6;

    /** 端口握手行前缀：launcher 启动后向 stdout 输出的第一行。 */
    public static final String PORT_PREFIX = "LUCKY_DEBUG_PORT=";

    /** 主类系统属性名。 */
    public static final String MAIN_CLASS_PROPERTY = "lucky.debug.mainClass";

    /** 集合结果二进制帧体预算（字节）的系统属性名；插件启动容器时注入。 */
    public static final String BUNDLE_MAX_BYTES_PROPERTY = "lucky.debug.bundle.maxBytes";

    /** 集合结果默认帧体预算（256MB）。 */
    public static final long DEFAULT_BUNDLE_MAX_BYTES = 256L * 1024L * 1024L;

    /** 集合结果默认条目数上限。 */
    public static final int DEFAULT_BUNDLE_MAX_ITEMS = 500;

    /** 预算可配置下限（16MB）：低于该值集合结果几乎没有可用条目。 */
    public static final long MIN_BUNDLE_MAX_BYTES = 16L * 1024L * 1024L;

    /** 预算可配置上限（1024MB）：再大将逼近单帧 int 长度上限。 */
    public static final long MAX_BUNDLE_MAX_BYTES = 1024L * 1024L * 1024L;

    /** 结果会话存活时间（毫秒）：超时后按条目懒加载返回 RESULT_EXPIRED。 */
    public static final long RESULT_SESSION_TTL_MILLIS = 10L * 60L * 1000L;

    /** 同时保留的结果会话数量上限：超出后淘汰最旧的会话并释放未读流。 */
    public static final int MAX_RESULT_SESSIONS = 16;

    /** 单条懒加载条目的最大字节数（512MB）：防止单帧超过 int 长度上限。 */
    public static final long MAX_LAZY_ITEM_BYTES = 512L * 1024L * 1024L;

    /**
     * 从系统属性读取集合结果预算。
     *
     * 属性缺失、非数字或越界时回退/收敛到允许区间，
     * 保证 launcher 在任何启动参数下都有可用预算。
     */
    public static long bundleMaxBytes() {
        String raw = System.getProperty(BUNDLE_MAX_BYTES_PROPERTY);
        long value;
        try {
            value = Long.parseLong(raw == null ? "" : raw.trim());
        } catch (NumberFormatException e) {
            return DEFAULT_BUNDLE_MAX_BYTES;
        }
        if (value < MIN_BUNDLE_MAX_BYTES) {
            return MIN_BUNDLE_MAX_BYTES;
        }
        if (value > MAX_BUNDLE_MAX_BYTES) {
            return MAX_BUNDLE_MAX_BYTES;
        }
        return value;
    }

    /** starter 中 HttpClientProxyObjectFactory 的 bean 名。 */
    public static final String FACTORY_BEAN_NAME = "__luckyHttpClientProxyFactory__";

    /** 必须在容器中存在的工厂类型。 */
    public static final String FACTORY_TYPE =
            "com.luckyframework.httpclient.proxy.HttpClientProxyObjectFactory";

    /** 容器上下文接口，全部方法通过该接口反射调用。 */
    public static final String CONTEXT_TYPE =
            "org.springframework.context.ConfigurableApplicationContext";

    public static final String OP_HELLO = "hello";
    public static final String OP_STATUS = "status";
    public static final String OP_PING = "ping";
    public static final String OP_INVOKE = "invoke";
    public static final String OP_BUNDLE_ITEM = "bundleItem";

    /** 拉取运行期容器的 Bean 定义清单，校正静态 PSI 扫描结果。 */
    public static final String OP_BEANS = "beans";
    public static final String OP_CANCEL = "cancel";
    public static final String OP_SHUTDOWN = "shutdown";

    /** invoke 执行模式：Lucky 组件代理对象（既有行为，缺省值）。 */
    public static final String MODE_PROXY = "proxy";

    /** invoke 执行模式：容器管理的真实单例（含 AOP 代理），按 beanName 或类型定位。 */
    public static final String MODE_BEAN = "bean";

    public static final String STATE_STARTING = "STARTING";
    public static final String STATE_READY = "READY";
    public static final String STATE_FAILED = "FAILED";
    public static final String STATE_STOPPED = "STOPPED";

    public static final String ERROR_PROTOCOL_MISMATCH = "PROTOCOL_MISMATCH";
    public static final String ERROR_CONTAINER_STARTING = "CONTAINER_STARTING";
    public static final String ERROR_CONTAINER_FAILED = "CONTAINER_FAILED";
    public static final String ERROR_BEAN_MISSING = "BEAN_MISSING";
    public static final String ERROR_BEAN_TYPE_MISMATCH = "BEAN_TYPE_MISMATCH";
    public static final String ERROR_CLASS_NOT_FOUND = "CLASS_NOT_FOUND";
    public static final String ERROR_METHOD_NOT_FOUND = "METHOD_NOT_FOUND";
    public static final String ERROR_ARGUMENT_CONVERT = "ARGUMENT_CONVERT";
    public static final String ERROR_INVOCATION_TARGET = "INVOCATION_TARGET";
    public static final String ERROR_TIMEOUT = "TIMEOUT";
    public static final String ERROR_CANCELLED = "CANCELLED";
    public static final String ERROR_SCRIPT_COMPILE = "SCRIPT_COMPILE";
    public static final String ERROR_SCRIPT_EXECUTION = "SCRIPT_EXECUTION";
    public static final String ERROR_RESULT_EXPIRED = "RESULT_EXPIRED";
    public static final String ERROR_ITEM_NOT_LOADABLE = "ITEM_NOT_LOADABLE";
    public static final String ERROR_ITEM_TOO_LARGE = "ITEM_TOO_LARGE";
    public static final String ERROR_ITEM_READ_FAILED = "ITEM_READ_FAILED";
    public static final String ERROR_INTERNAL = "INTERNAL";

    private DebugProtocol() {
    }
}
