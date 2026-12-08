package com.luckyframework.httpclient.proxy.sse;

import com.luckyframework.httpclient.core.meta.Response;
import com.luckyframework.httpclient.proxy.context.MethodContext;

/**
 * SSE事件监听器
 *
 * @author fukang
 * @version 1.0.0
 * @date 2025/2/11 22:51
 */
public interface EventListener {

    /**
     * 当连接建立时触发
     *
     * @param response 响应对象
     */
    default void onOpen(Response response) throws Throwable {

    }

    /**
     * 接收到服务器的消息时触发
     *
     * @param message 消息
     */
    void onText(String message) throws Exception;

    /**
     * 当发生错误时触发
     *
     * @param event 异常
     */
    default void onError(Throwable event) {
        throw new SseException(event);
    }

    /**
     * 正常结束时触发
     *
     */
    default void onCompleted() {

    }

    /**
     * 当连接关闭时触发
     *
     */
    default void onClose() {

    }

    /**
     * 方法返回值
     *
     * @param mc       方法上下文
     * @param response 响应对象
     * @param <T>      方法返回值类型
     * @return 方法返回值
     */
    default <T> T result(MethodContext mc, Response response) {
        return null;
    }
}
