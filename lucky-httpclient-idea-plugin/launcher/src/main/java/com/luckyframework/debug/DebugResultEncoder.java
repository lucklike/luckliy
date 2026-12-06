package com.luckyframework.debug;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.nio.file.Path;
import java.time.temporal.TemporalAccessor;
import java.time.temporal.TemporalAmount;
import java.util.Calendar;
import java.util.Date;
import java.util.UUID;

/**
 * 返回值编码。
 *
 * launcher 不再对 Future/Optional/Outcome/Mono/Flux 等类型做业务解包，
 * 方法返回对象原样交给 Script（脚本为空时等价于 return result）后，
 * 这里只负责把最终结果变成可跨进程传输的载荷：
 * <ul>
 *     <li>scalar：常见标量直接转文本</li>
 *     <li>binary：byte[]/InputStream/InputStreamSource 读取后放进帧体</li>
 *     <li>file：File/Path 只传路径与元信息，内容由 IDE 端同机读取</li>
 *     <li>json/text：其他对象优先 JSON，序列化失败降级为 toString</li>
 * </ul>
 *
 * 二进制内容不再经过 Base64，直接作为帧体传输；大小上限交给用户通过
 * Script 自行裁剪，launcher 不做任何截断。
 */
final class DebugResultEncoder {

    /** 编码结果：payload 走 JSON 帧头，body 走原始字节帧体。 */
    static final class EncodedResult {
        final ObjectNode payload;
        final byte[] body;

        EncodedResult(ObjectNode payload, byte[] body) {
            this.payload = payload;
            this.body = body;
        }
    }

    EncodedResult encode(Method method, Object result, boolean scripted) {
        ObjectNode payload = DebugJson.object();
        Class<?> returnType = method.getReturnType();
        // 用泛型签名：异步接口能显示出 Future<String> 这样的真实返回类型。
        payload.put("returnType", method.getGenericReturnType().getTypeName());
        if (scripted) {
            payload.put("scripted", true);
        }

        // void 方法有脚本时，脚本可以返回任意结果，不能按 void 处理
        if (!scripted && returnType == void.class) {
            payload.put("resultKind", "void");
            return new EncodedResult(payload, null);
        }
        if (result == null) {
            payload.put("resultKind", "null");
            return new EncodedResult(payload, null);
        }
        if (isInputStreamSource(result)) {
            Object stream = call(result, "getInputStream");
            if (stream instanceof InputStream) {
                return encodeStream((InputStream) stream, payload);
            }
        }
        if (result instanceof InputStream) {
            return encodeStream((InputStream) result, payload);
        }
        if (result instanceof byte[]) {
            return encodeBytes((byte[]) result, payload);
        }
        if (result instanceof File) {
            return encodeFile((File) result, payload);
        }
        if (result instanceof Path) {
            return encodeFile(((Path) result).toFile(), payload);
        }
        if (isScalar(result)) {
            payload.put("resultKind", "scalar");
            payload.put("result", String.valueOf(result));
            return new EncodedResult(payload, null);
        }
        try {
            String json = DebugJson.MAPPER.writeValueAsString(result);
            payload.put("resultKind", "json");
            payload.put("result", json);
        } catch (Exception e) {
            payload.put("resultKind", "text");
            payload.put("result", String.valueOf(result));
        }
        return new EncodedResult(payload, null);
    }

    /**
     * Spring 的 InputStreamSource：用反射判断，
     * launcher 不在编译期绑定框架/Spring 类型。
     */
    private boolean isInputStreamSource(Object result) {
        try {
            Class<?> type = Class.forName(
                    "org.springframework.core.io.InputStreamSource",
                    false,
                    result.getClass().getClassLoader());
            return type.isInstance(result);
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** 二进制结果：完整内容放进帧体，大小用于 IDE 展示。 */
    private EncodedResult encodeBytes(byte[] bytes, ObjectNode payload) {
        payload.put("resultKind", "binary");
        payload.put("size", (long) bytes.length);
        return new EncodedResult(payload, bytes);
    }

    /** 流式结果：读取到 EOF 后整体放进帧体，不再按大小截断。 */
    private EncodedResult encodeStream(InputStream stream, ObjectNode payload) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = stream.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }
            byte[] bytes = buffer.toByteArray();
            payload.put("resultKind", "binary");
            payload.put("size", (long) bytes.length);
            return new EncodedResult(payload, bytes);
        } catch (Exception e) {
            payload.put("resultKind", "text");
            payload.put("result", "读取 InputStream 失败：" + DebugJson.messageOf(e));
            return new EncodedResult(payload, null);
        }
    }

    /**
     * 本地文件结果：只回传绝对路径与元信息。
     *
     * launcher 与 IDE 在同一台机器上，插件端可以直接按路径读取内容，
     * 因此不受 RPC 的二进制上限影响。
     */
    private EncodedResult encodeFile(File file, ObjectNode payload) {
        payload.put("resultKind", "file");
        payload.put("filePath", file.getAbsolutePath());
        payload.put("size", file.length());
        payload.put("exists", file.exists());
        return new EncodedResult(payload, null);
    }

    /**
     * 常见标量：直接 toString 展示，不进入 JSON 序列化。
     *
     * 覆盖基本类型包装类、String/CharSequence、BigDecimal/BigInteger、
     * 枚举、日期时间、UUID/URI/URL；Number 已经包含 BigDecimal/BigInteger。
     */
    private boolean isScalar(Object value) {
        return value instanceof CharSequence
                || value instanceof Number
                || value instanceof Boolean
                || value instanceof Character
                || value instanceof Enum
                || value instanceof TemporalAccessor
                || value instanceof TemporalAmount
                || value instanceof Date
                || value instanceof Calendar
                || value instanceof UUID
                || value instanceof URI
                || value instanceof URL;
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
}
