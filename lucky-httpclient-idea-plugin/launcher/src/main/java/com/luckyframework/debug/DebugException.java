package com.luckyframework.debug;

/** 携带协议错误码的受控异常，由 RPC 层转换成错误响应。 */
final class DebugException extends Exception {

    private final String code;
    private final String stack;

    /**
     * 失败发生时已经过的阶段耗时：prepareMs 是方法执行前的准备耗时
     * （容器/代理初始化、类加载、参数绑定），executeMs 是方法执行耗时。
     * -1 表示该阶段尚未开始或未知；由 DebugInvoker 补写，RPC 层写进响应头，
     * 供 IDE 的历史记录区分耗时构成。
     */
    private long prepareMs = -1L;
    private long executeMs = -1L;

    DebugException(String code, String message, String stack) {
        super(message);
        this.code = code;
        this.stack = stack;
    }

    String getCode() {
        return code;
    }

    String getStack() {
        return stack;
    }

    long getPrepareMs() {
        return prepareMs;
    }

    long getExecuteMs() {
        return executeMs;
    }

    /** 补写失败发生时的阶段耗时；返回自身便于在 throw 表达式里链式调用。 */
    DebugException withTiming(long prepareMs, long executeMs) {
        this.prepareMs = prepareMs;
        this.executeMs = executeMs;
        return this;
    }
}
