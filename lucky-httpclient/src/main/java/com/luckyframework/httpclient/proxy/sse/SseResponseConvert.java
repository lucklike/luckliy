package com.luckyframework.httpclient.proxy.sse;

import com.luckyframework.common.StringUtils;
import com.luckyframework.httpclient.core.meta.ContentType;
import com.luckyframework.httpclient.core.meta.Response;
import com.luckyframework.httpclient.proxy.context.ContextAware;
import com.luckyframework.httpclient.proxy.context.MethodContext;
import com.luckyframework.httpclient.proxy.convert.AbstractConditionalSelectionResponseConvert;
import com.luckyframework.httpclient.proxy.convert.ConvertContext;
import org.springframework.lang.NonNull;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static com.luckyframework.httpclient.proxy.spel.InternalRootVarName.$_SSE_LISTENER_$;
import static com.luckyframework.httpclient.proxy.spel.InternalVarName.__$LISTENER_VAR$__;
import static com.luckyframework.httpclient.proxy.spel.hook.Lifecycle.SSE_LISTENER;

/**
 * SSE响应转换器
 *
 * @author fukang
 * @version 1.0.0
 * @date 2025/2/11 22:46
 */
public class SseResponseConvert extends AbstractConditionalSelectionResponseConvert {


    @Override
    protected <T> T doConvert(Response response, ConvertContext context) throws Throwable {
        return eventListenerHandle(response, context);
    }

    private <T> T eventListenerHandle(Response response, ConvertContext context) throws Throwable {
        EventListener listener = getEventListener(context);
        if (listener instanceof ContextAware) {
            ((ContextAware) listener).setContext(context.getContext());
        }

        // 添加Root变量和执行钩子SSE_LISTENER
        setSseListenerVar(context, listener);

        try (InputStream in = response.getInputStream(); BufferedReader reader = new BufferedReader(new InputStreamReader(in, resolveCharset(response)))) {
            listener.onOpen(response);
            String line;
            while ((line = reader.readLine()) != null) {
                listener.onText(line);
            }
            listener.onCompleted();
        } catch (InterruptedException e) {
            // 恢复中断标志位，避免异步线程的中断信号被吞掉
            Thread.currentThread().interrupt();
            listener.onError(e);
        } catch (Throwable e) {
            listener.onError(e);
        } finally {
            listener.onClose();
            if (listener instanceof ContextAware) {
                ((ContextAware) listener).removeContext();
            }
        }
        return calculateResult(context);
    }

    /**
     * 添加Root变量和执行钩子SSE_LISTENER
     *
     * @param context  上下文对象
     * @param listener 监听器
     */
    private void setSseListenerVar(ConvertContext context, EventListener listener) {
        context.getContextVar().addRootVariable($_SSE_LISTENER_$, listener);
        context.useHook(SSE_LISTENER);
    }


    /**
     * 计算最的返回值
     *
     * @param context 上下文对象
     * @param <T>     返回值类型
     * @return 返回值对象
     */
    private <T> T calculateResult(ConvertContext context) {
        MethodContext mc = context.getContext();
        SseResultConvert sseResultConvert = mc.getMergedAnnotationCheckParent(SseResultConvert.class);
        if (sseResultConvert != null && StringUtils.hasText(sseResultConvert.result())) {
            return mc.parseExpression(sseResultConvert.result());
        }

        return null;
    }


    /**
     * 解析响应字符集，无法获取ContentType时回退到UTF-8
     */
    private Charset resolveCharset(Response response) {
        ContentType contentType = response.getContentType();
        return contentType == null ? StandardCharsets.UTF_8 : contentType.getCharset();
    }


    @NonNull
    private EventListener getEventListener(ConvertContext context) {
        // 尝试从方法参数中获取EventListener
        EventListener eventListener = context.getContext().getArgument(EventListener.class);
        if (eventListener != null) {
            return eventListener;
        }

        // 尝试从SpEL环境变量中获取EventListener
        Object listenerVar = context.getVar(__$LISTENER_VAR$__);
        if (listenerVar instanceof EventListener) {
            return (EventListener) listenerVar;
        }

        // 尝试从方法注解中获取EventListener
        SseListener sseListenerAnn = context.getMergedAnnotationCheckParent(SseListener.class);
        if (sseListenerAnn == null) {
            throw new SseException("Can not find SSE Listener in the method arguments or method annotation.");
        }

        if (StringUtils.hasText(sseListenerAnn.expression())) {
            return context.parseExpression(sseListenerAnn.expression());
        }
        return context.getContext().generateObject(sseListenerAnn.listener(), sseListenerAnn.listenerClass(), EventListener.class);
    }
}
