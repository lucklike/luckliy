package com.luckyframework.debug;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次 invoke 的结果会话：保留因预算/条目数限制而未读取的集合条目，
 * 供 OP_BUNDLE_ITEM 按条目按需加载。
 *
 * 会话本身不复制未加载条目的内容：byte[] 直接引用，流在首次加载时读取并缓存。
 * 加载由 RPC 工作线程同步执行；会话过期、被淘汰或容器关闭时调用 [close]
 * 释放仍然打开的流。
 */
final class DebugResultSession {

    /** 可懒加载的条目：条目 index → 未读取条目。 */
    private final Map<Integer, DebugResultEncoder.BundleItem> items =
            new HashMap<Integer, DebugResultEncoder.BundleItem>();

    /** 已加载并缓存的字节：条目 index → 内容；同一条目重复加载不再读取流。 */
    private final Map<Integer, byte[]> loaded = new HashMap<Integer, byte[]>();

    private final long createdAt;

    private boolean closed;

    DebugResultSession(List<DebugResultEncoder.BundleItem> lazyItems) {
        this.createdAt = System.currentTimeMillis();
        for (DebugResultEncoder.BundleItem item : lazyItems) {
            items.put(item.index, item);
        }
    }

    long createdAt() {
        return createdAt;
    }

    boolean isExpired(long now, long ttlMillis) {
        return now - createdAt > ttlMillis;
    }

    synchronized String nameOf(int index) {
        DebugResultEncoder.BundleItem item = items.get(index);
        return item == null ? null : item.name;
    }

    /**
     * 加载指定条目。
     *
     * 条目不存在或不属于本会话时抛出 ITEM_NOT_LOADABLE；单条内容超过 maxBytes
     * 抛出 ITEM_TOO_LARGE；读取流失败抛出 ITEM_READ_FAILED。加载成功的内容在
     * 会话内缓存，重复请求直接返回同一字节数组。
     */
    synchronized byte[] load(int index, long maxBytes) throws DebugException {
        if (closed) {
            throw new DebugException(DebugProtocol.ERROR_RESULT_EXPIRED,
                    "结果会话已释放", null);
        }
        DebugResultEncoder.BundleItem item = items.get(index);
        if (item == null) {
            throw new DebugException(DebugProtocol.ERROR_ITEM_NOT_LOADABLE,
                    "条目 #" + index + " 不可加载", null);
        }
        byte[] cached = loaded.get(index);
        if (cached != null) {
            return cached;
        }
        byte[] bytes = item.bytes;
        if (bytes != null) {
            if ((long) bytes.length > maxBytes) {
                throw new DebugException(DebugProtocol.ERROR_ITEM_TOO_LARGE,
                        "条目 #" + index + " 超过单条上限 " + maxBytes + " 字节", null);
            }
            loaded.put(index, bytes);
            return bytes;
        }
        InputStream stream = item.stream;
        if (stream == null) {
            throw new DebugException(DebugProtocol.ERROR_ITEM_NOT_LOADABLE,
                    "条目 #" + index + " 没有可读取的内容", null);
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            long total = 0L;
            int read;
            while ((read = stream.read(chunk)) > 0) {
                total += read;
                if (total > maxBytes) {
                    // 流已被部分消费，释放引用并拒绝；后续请求按超限失败处理
                    closeQuietly(stream);
                    item.stream = null;
                    throw new DebugException(DebugProtocol.ERROR_ITEM_TOO_LARGE,
                            "条目 #" + index + " 超过单条上限 " + maxBytes + " 字节", null);
                }
                buffer.write(chunk, 0, read);
            }
            byte[] result = buffer.toByteArray();
            closeQuietly(stream);
            item.stream = null;
            loaded.put(index, result);
            return result;
        } catch (DebugException e) {
            throw e;
        } catch (Exception e) {
            closeQuietly(stream);
            item.stream = null;
            throw new DebugException(DebugProtocol.ERROR_ITEM_READ_FAILED,
                    "读取条目 #" + index + " 失败: " + DebugJson.messageOf(e),
                    DebugJson.stackOf(e));
        }
    }

    /** 释放尚未读取的流与缓存；会话过期、被淘汰或容器关闭时调用。 */
    synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (DebugResultEncoder.BundleItem item : items.values()) {
            if (item.stream != null) {
                closeQuietly(item.stream);
                item.stream = null;
            }
        }
        items.clear();
        loaded.clear();
    }

    private static void closeQuietly(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // 释放阶段忽略关闭异常
        }
    }
}
