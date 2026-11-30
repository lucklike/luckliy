package com.luckyframework.debug;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * 返回值编码。
 *
 * Response 只取状态、头和正文；其他值优先 JSON，
 * 序列化失败时降级为文本；二进制统一走 Base64。
 */
final class DebugResultEncoder {

    private static final int MAX_BYTES = 1024 * 1024;
    /**
     * 文本结果上限。
     *
     * HTML 页面动辄数百 KB，256KB 的旧上限会把正文截在 <head> 里，
     * 导致 HTML 预览整页空白；这里放宽到能覆盖常见网页的大小。
     */
    private static final int MAX_TEXT = 8 * 1024 * 1024;
    /** JSON 结果要重新缩进并做结构化展示，保持较小上限，避免面板卡顿。 */
    private static final int MAX_JSON = 2 * 1024 * 1024;

    ObjectNode encode(Method method, Object result) {
        ObjectNode payload = DebugJson.object();
        Class<?> returnType = method.getReturnType();
        // 用泛型签名：异步接口能显示出 Future<String> 这样的真实返回类型。
        payload.put("returnType", method.getGenericReturnType().getTypeName());

        if (returnType == void.class) {
            payload.put("resultKind", "void");
            return payload;
        }
        if (result == null) {
            payload.put("resultKind", "null");
            return payload;
        }
        if (isResponse(result)) {
            payload.put("resultKind", "response");
            payload.set("response", encodeResponse(result));
            return payload;
        }
        if (result instanceof byte[]) {
            payload.put("resultKind", "bytes");
            payload.put("base64", Base64.getEncoder().encodeToString((byte[]) result));
            return payload;
        }
        if (result instanceof InputStream) {
            return encodeStream((InputStream) result, payload);
        }
        if (result instanceof CharSequence) {
            payload.put("resultKind", "text");
            putText(payload, result.toString(), MAX_TEXT);
            return payload;
        }
        try {
            String json = DebugJson.MAPPER.writeValueAsString(result);
            payload.put("resultKind", "json");
            putText(payload, json, MAX_JSON);
        } catch (Exception e) {
            payload.put("resultKind", "text");
            putText(payload, String.valueOf(result), MAX_TEXT);
        }
        return payload;
    }

    private boolean isResponse(Object result) {
        try {
            Class<?> type = Class.forName(
                    "com.luckyframework.httpclient.core.meta.Response",
                    false,
                    result.getClass().getClassLoader());
            return type.isInstance(result);
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private ObjectNode encodeResponse(Object response) {
        ObjectNode node = DebugJson.object();
        Object status = call(response, "getStatus");
        if (status instanceof Number) {
            node.put("status", ((Number) status).intValue());
        }

        Object manager = call(response, "getHeaderManager");
        if (manager != null) {
            node.set("headers", headersOf(manager));
        }

        Object body = call(response, "getResult");
        if (body instanceof byte[]) {
            node.put("bodyBase64", Base64.getEncoder().encodeToString((byte[]) body));
            if (((byte[]) body).length > MAX_BYTES) {
                node.put("truncated", true);
            }
        }

        Object length = call(response, "getContentLength");
        if (length instanceof Number) {
            node.put("contentLength", ((Number) length).longValue());
        }
        Object contentType = call(response, "getContentType");
        if (contentType != null) {
            node.put("contentType", String.valueOf(contentType));
        }
        return node;
    }

    private ObjectNode headersOf(Object manager) {
        ObjectNode headers = DebugJson.object();
        Object map = call(manager, "getHeaderMap");
        if (!(map instanceof Map)) {
            return headers;
        }
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) map).entrySet()) {
            ArrayNode values = DebugJson.array();
            Object list = entry.getValue();
            if (list instanceof List) {
                for (Object header : (List<?>) list) {
                    Object value = call(header, "getValue");
                    if (value != null) {
                        values.add(String.valueOf(value));
                    }
                }
            }
            headers.set(String.valueOf(entry.getKey()), values);
        }
        return headers;
    }

    private ObjectNode encodeStream(InputStream stream, ObjectNode payload) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int total = 0;
            int read;
            while (total < MAX_BYTES && (read = stream.read(chunk)) > 0) {
                int size = Math.min(read, MAX_BYTES - total);
                buffer.write(chunk, 0, size);
                total += size;
            }
            payload.put("resultKind", "bytes");
            payload.put("base64", Base64.getEncoder().encodeToString(buffer.toByteArray()));
            payload.put("truncated", total >= MAX_BYTES);
        } catch (Exception e) {
            payload.put("resultKind", "text");
            payload.put("result", "读取 InputStream 失败：" + DebugJson.messageOf(e));
        }
        return payload;
    }

    private Object call(Object target, String methodName) {
        try {
            Method method = target.getClass().getMethod(methodName);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * 写入文本结果，超限时截断并打上 truncated 标记。
     *
     * 插件端据此在元信息行提示内容不完整：被截断的 HTML 往往渲染成白板，
     * 用户需要知道预览缺失是体积上限造成的。
     */
    private void putText(ObjectNode payload, String text, int maxLength) {
        if (text.length() <= maxLength) {
            payload.put("result", text);
            return;
        }
        payload.put("result", text.substring(0, maxLength));
        payload.put("truncated", true);
    }
}
