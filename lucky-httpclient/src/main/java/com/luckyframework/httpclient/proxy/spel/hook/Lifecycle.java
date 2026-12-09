package com.luckyframework.httpclient.proxy.spel.hook;

import com.luckyframework.httpclient.proxy.context.ClassContext;
import com.luckyframework.httpclient.proxy.context.MethodContext;
import com.luckyframework.httpclient.proxy.context.MethodMetaContext;
import com.luckyframework.httpclient.proxy.sse.EventListener;

/**
 * 生命周期
 */
public enum Lifecycle {

    /**
     * {@link ClassContext}初始化时
     */
    CLASS,

    /**
     * {@link MethodMetaContext}初始化时
     */
    METHOD_META,

    /**
     * {@link MethodContext}初始化时
     */
    METHOD,

    /**
     * 请求实例初始化完成时
     */
    REQUEST_INIT,

    /**
     * ConfigApi类初始化时
     */
    CONFIG_API_INIT,

    /**
     * ConfigApi方法初始化时
     */
    CONFIG_API_METHOD_INIT,

    /**
     * ConfigApi方法初始化完成
     */
    CONFIG_API_INIT_COMPLETE,

    /**
     * 请求对象封装完成，即将发起请求
     */
    REQUEST,

    /**
     * SSE请求{@link EventListener}创建完成时
     */
    SSE_LISTENER,

    /**
     * 运行WrapperMethod前
     */
    INVOKE_WRAPPER_METHOD,

    /**
     * 进行重试时调用
     */
    RETRY,

    /**
     * 获取原始响应之后
     */
    RESPONSE_INIT,

    /**
     * 获取响应之后，此时的响应体对象已经过拦截器处理
     */
    RESPONSE,

    /**
     * 方法结果生成成功时
     */
    METHOD_RESULT,

    /**
     * 发生异常时
     */
    THROWABLE,

    /**
     * 销毁时
     */
    DESTROY,

    /**
     * 不执行
     */
    NON

}
