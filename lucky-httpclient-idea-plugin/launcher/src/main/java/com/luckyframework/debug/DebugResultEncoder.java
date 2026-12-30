package com.luckyframework.debug;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.nio.file.Path;
import java.time.temporal.TemporalAccessor;
import java.time.temporal.TemporalAmount;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Map;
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
 *     <li>bundle：元素全是 binary/file 资源的集合，条目按 offset/length 分段放进同一帧体</li>
 *     <li>json/text：其他对象优先 JSON，序列化失败降级为 toString</li>
 * </ul>
 *
 * 二进制内容不再经过 Base64，直接作为帧体传输；单值结果的大小上限交给
 * 用户通过 Script 自行裁剪，launcher 不做任何截断；集合结果额外受
 * 条目数与可配置字节预算保护，预算耗尽的条目不再读取，只以 skipped
 * 回传元信息与未加载原因。预算耗尽的 skipped 条目保留在
 * [EncodedResult#lazyItems] 里（未读取的原流，或由已读前缀与剩余流拼回的流），
 * 由结果会话通过 OP_BUNDLE_ITEM 按需加载。
 */
final class DebugResultEncoder {

    /** 编码结果：payload 走 JSON 帧头，body 走原始字节帧体。 */
    static final class EncodedResult {
        final ObjectNode payload;
        final byte[] body;
        /**
         * 可懒加载的未传输条目（按条目 index 索引）；没有这类条目时为 null。
         * 这些条目要么是尚未读取的流，要么是已在内存但超出当前预算的 byte[]。
         */
        final List<BundleItem> lazyItems;

        EncodedResult(ObjectNode payload, byte[] body) {
            this(payload, body, null);
        }

        EncodedResult(ObjectNode payload, byte[] body, List<BundleItem> lazyItems) {
            this.payload = payload;
            this.body = body;
            this.lazyItems = lazyItems;
        }
    }

    /** 集合结果二进制帧体总预算（字节）：超出预算的条目标记为未加载，避免无界读取。 */
    private final long maxBundleBytes;

    /** 集合结果最多读取的资源条目数：超出后只回传元信息，不再读取内容。 */
    private final int maxBundleItems;

    DebugResultEncoder() {
        this(DebugProtocol.DEFAULT_BUNDLE_MAX_BYTES, DebugProtocol.DEFAULT_BUNDLE_MAX_ITEMS);
    }

    DebugResultEncoder(long maxBundleBytes, int maxBundleItems) {
        this.maxBundleBytes = maxBundleBytes > 0L
                ? maxBundleBytes : DebugProtocol.DEFAULT_BUNDLE_MAX_BYTES;
        this.maxBundleItems = maxBundleItems > 0
                ? maxBundleItems : DebugProtocol.DEFAULT_BUNDLE_MAX_ITEMS;
    }

    /** 集合结果中的一个条目：二进制（bytes 或 stream）、本地文件或未传输的占位项。 */
    static final class BundleItem {
        static final int BINARY = 0;
        static final int FILE = 1;
        static final int SKIPPED = 2;

        final int index;
        final String name;
        final int kind;
        final long size;
        final byte[] bytes;
        /**
         * 待加载的流：未读取的原流，或由已读前缀与剩余流拼接的重放流；
         * 结果会话加载或释放后置空，避免重复读取一次性流。
         */
        InputStream stream;
        final File file;
        final String reason;

        private BundleItem(int index, String name, int kind, long size,
                           byte[] bytes, InputStream stream, File file, String reason) {
            this.index = index;
            this.name = name;
            this.kind = kind;
            this.size = size;
            this.bytes = bytes;
            this.stream = stream;
            this.file = file;
            this.reason = reason;
        }

        static BundleItem ofBytes(int index, String name, byte[] bytes) {
            return new BundleItem(index, name, BINARY, (long) bytes.length, bytes, null, null, null);
        }

        static BundleItem ofStream(int index, String name, InputStream stream) {
            return new BundleItem(index, name, BINARY, -1L, null, stream, null, null);
        }

        static BundleItem ofFile(int index, String name, File file) {
            return new BundleItem(index, name, FILE, file.length(), null, null, file, null);
        }

        static BundleItem ofSkipped(int index, String name, String reason) {
            return new BundleItem(index, name, SKIPPED, -1L, null, null, null, reason);
        }
    }

    /** 按剩余预算读取流的结果：成功时 bytes 为完整内容；超限时 error 非空、bytes 为已读前缀。 */
    private static final class ReadOutcome {
        final byte[] bytes;
        final String error;

        ReadOutcome(byte[] bytes, String error) {
            this.bytes = bytes;
            this.error = error;
        }
    }

    EncodedResult encode(Method method, Object result, boolean scripted) {
        return encode(method, result, scripted, null);
    }

    /**
     * @param applicationContext 目标 Spring 容器；非空时结果序列化优先复用
     *                           项目自己的 JSON 框架，保持与接口真实输出一致
     */
    EncodedResult encode(Method method, Object result, boolean scripted, Object applicationContext) {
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
        List<BundleItem> bundleItems = bundleItemsOf(result);
        if (bundleItems != null) {
            return encodeBundle(bundleItems, payload);
        }
        if (isScalar(result)) {
            payload.put("resultKind", "scalar");
            payload.put("result", String.valueOf(result));
            return new EncodedResult(payload, null);
        }
        String json = serializeJson(applicationContext, result);
        if (json != null) {
            payload.put("resultKind", "json");
            payload.put("result", json);
        } else {
            payload.put("resultKind", "text");
            payload.put("result", String.valueOf(result));
        }
        return new EncodedResult(payload, null);
    }

    /** 项目 JSON 框架优先；不可用或抛异常时退回内置 mapper，全部失败返回 null 由调用方降级 text。 */
    private String serializeJson(Object context, Object result) {
        try {
            String json = DebugProjectJson.serialize(context, result);
            if (json != null) {
                return json;
            }
        } catch (Exception ignored) {
            // 项目 mapper 的自定义 Serializer 对个别对象失败，退回内置 mapper 再试
        }
        try {
            return DebugJson.MAPPER.writeValueAsString(result);
        } catch (Exception e) {
            return null;
        }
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
     * 集合结果探测：Iterable、Map 或非基本类型数组，且元素全部是文件/二进制资源
     * （允许 null 元素）时返回条目列表。
     *
     * 空集合、含普通对象元素或本身不是容器时返回 null，继续走原有 JSON/text 分支，
     * 避免把 List<String> 这类普通集合误当资源清单。
     */
    private List<BundleItem> bundleItemsOf(Object result) {
        List<Object> values = new ArrayList<Object>();
        List<String> keys = new ArrayList<String>();
        if (result instanceof Iterable) {
            for (Object value : (Iterable<?>) result) {
                values.add(value);
                keys.add(null);
            }
        } else if (result instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) result).entrySet()) {
                values.add(entry.getValue());
                keys.add(entry.getKey() == null ? null : String.valueOf(entry.getKey()));
            }
        } else if (result.getClass().isArray() && !result.getClass().getComponentType().isPrimitive()) {
            int length = Array.getLength(result);
            for (int i = 0; i < length; i++) {
                values.add(Array.get(result, i));
                keys.add(null);
            }
        } else {
            return null;
        }
        if (values.isEmpty()) {
            return null;
        }
        List<BundleItem> items = new ArrayList<BundleItem>(values.size());
        for (int i = 0; i < values.size(); i++) {
            BundleItem item = bundleItemOf(values.get(i), i, keys.get(i));
            if (item == null) {
                return null;
            }
            items.add(item);
        }
        return items;
    }

    /** 单个集合元素的资源分类；返回 null 表示不是资源，整组回落 JSON。 */
    private BundleItem bundleItemOf(Object value, int index, String keyName) {
        if (value == null) {
            return BundleItem.ofSkipped(index, nameFor(keyName, null, index), "null element");
        }
        if (isInputStreamSource(value)) {
            Object opened = call(value, "getInputStream");
            if (opened instanceof InputStream) {
                return BundleItem.ofStream(index, nameFor(keyName, value, index), (InputStream) opened);
            }
            return BundleItem.ofSkipped(index, nameFor(keyName, value, index), "cannot open stream");
        }
        if (value instanceof InputStream) {
            return BundleItem.ofStream(index, nameFor(keyName, null, index), (InputStream) value);
        }
        if (value instanceof byte[]) {
            return BundleItem.ofBytes(index, nameFor(keyName, null, index), (byte[]) value);
        }
        if (value instanceof File) {
            return fileItem(index, keyName, (File) value);
        }
        if (value instanceof Path) {
            return fileItem(index, keyName, ((Path) value).toFile());
        }
        return null;
    }

    /** Map 的 key 优先，其次资源自带文件名（如 Resource#getFilename），最后是 "[i]"。 */
    private String nameFor(String keyName, Object resource, int index) {
        if (keyName != null && !keyName.trim().isEmpty()) {
            return keyName;
        }
        if (resource != null) {
            Object filename = call(resource, "getFilename");
            if (filename instanceof String && !((String) filename).trim().isEmpty()) {
                return (String) filename;
            }
        }
        return "[" + index + "]";
    }

    private BundleItem fileItem(int index, String keyName, File file) {
        String name = keyName;
        if (name == null || name.trim().isEmpty()) {
            name = file.getName();
        }
        if (name == null || name.trim().isEmpty()) {
            name = "[" + index + "]";
        }
        return BundleItem.ofFile(index, name, file);
    }

    /**
     * 集合结果编码：每个 binary 条目用 offset/length 指向帧体片段，
     * file 条目只回传路径与元信息。预算耗尽后不再读取流，
     * 直接记为未加载；读取异常的条目单独标记失败原因。
     */
    private EncodedResult encodeBundle(List<BundleItem> items, ObjectNode payload) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ArrayNode itemNodes = DebugJson.array();
        List<BundleItem> lazyItems = new ArrayList<BundleItem>();
        long offset = 0L;
        int omitted = 0;
        // 一旦某条流超出剩余预算，后续流不再试探读取，避免逐一消费只能读一次的流
        boolean streamBudgetBlocked = false;

        for (BundleItem item : items) {
            ObjectNode node = itemNodes.addObject();
            node.put("index", item.index);
            node.put("name", item.name);
            if (item.kind == BundleItem.FILE) {
                node.put("kind", "file");
                node.put("path", item.file.getAbsolutePath());
                node.put("size", item.file.length());
                node.put("exists", item.file.exists());
                continue;
            }
            if (item.kind == BundleItem.SKIPPED) {
                node.put("kind", "skipped");
                node.put("reason", item.reason);
                node.put("size", item.size);
                omitted++;
                continue;
            }
            if (item.index >= maxBundleItems) {
                node.put("kind", "skipped");
                node.put("reason", "item limit");
                node.put("size", item.size);
                node.put("loadable", true);
                omitted++;
                // 流/字节尚未触碰，保留给结果会话按需加载
                lazyItems.add(item);
                continue;
            }
            long remaining = maxBundleBytes - offset;
            if (remaining <= 0L) {
                // 预算已耗尽：不再触碰流，避免无意义的读取与句柄占用
                node.put("kind", "skipped");
                node.put("reason", "budget exhausted");
                node.put("size", item.size);
                node.put("loadable", true);
                omitted++;
                lazyItems.add(item);
                continue;
            }
            byte[] bytes = item.bytes;
            String failure = null;
            if (bytes != null) {
                if ((long) bytes.length > remaining) {
                    failure = "budget exhausted";
                }
            } else if (streamBudgetBlocked) {
                failure = "budget exhausted";
            } else {
                ReadOutcome read = readWithin(item.stream, remaining);
                bytes = read.bytes;
                failure = read.error;
                if ("read exceeded budget".equals(failure)) {
                    // 流已被读出一段前缀：拼回剩余流，由结果会话按需加载完整内容
                    byte[] prefix = bytes == null ? new byte[0] : bytes;
                    item.stream = new SequenceInputStream(
                            new ByteArrayInputStream(prefix), item.stream);
                    bytes = null;
                    failure = "budget exhausted";
                    streamBudgetBlocked = true;
                }
            }
            // 已在内存中的 byte[] 超剩余预算时也不能写入帧体，否则预算形同虚设
            if (bytes == null || failure != null) {
                node.put("kind", "skipped");
                node.put("reason", failure);
                node.put("size", item.size);
                omitted++;
                // 预算耗尽的条目可懒加载：byte[] 仍在内存，流保持未读或已拼回前缀；
                // 读取失败（流已损坏或部分消费）不保留。
                if ("budget exhausted".equals(failure)) {
                    node.put("loadable", true);
                    lazyItems.add(item);
                }
                continue;
            }
            node.put("kind", "binary");
            node.put("size", (long) bytes.length);
            node.put("offset", offset);
            node.put("length", (long) bytes.length);
            body.write(bytes, 0, bytes.length);
            offset += bytes.length;
        }

        payload.put("resultKind", "bundle");
        payload.put("count", items.size());
        payload.put("omittedCount", omitted);
        payload.put("bodyBytes", offset);
        payload.put("items", itemNodes);
        return new EncodedResult(
                payload,
                offset == 0L ? null : body.toByteArray(),
                lazyItems.isEmpty() ? null : lazyItems);
    }

    /**
     * 按剩余预算读取流：读取量超过 maxBytes 时立即停止并返回
     * "read exceeded budget"，bytes 为已读取的全部前缀（含越界的那一块），
     * 供调用方拼回剩余流后按需加载；读取异常返回 "read failed: ..."。
     */
    private ReadOutcome readWithin(InputStream stream, long maxBytes) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            long total = 0L;
            int read;
            while ((read = stream.read(chunk)) > 0) {
                total += read;
                buffer.write(chunk, 0, read);
                if (total > maxBytes) {
                    return new ReadOutcome(buffer.toByteArray(), "read exceeded budget");
                }
            }
            return new ReadOutcome(buffer.toByteArray(), null);
        } catch (Exception e) {
            return new ReadOutcome(null, "read failed: " + DebugJson.messageOf(e));
        }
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
