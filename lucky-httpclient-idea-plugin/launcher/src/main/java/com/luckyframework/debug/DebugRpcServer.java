package com.luckyframework.debug;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 长度前缀帧 over TCP 的调试 RPC 服务。
 *
 * 帧格式：4 字节魔数 + 4 字节 header 长度 + UTF-8 JSON 头
 * + 8 字节 body 长度 + 原始 body。
 * 控制字段在 JSON 头里，二进制结果直接放在 body 里，不再经过 Base64。
 *
 * 读循环只做解析与分派，耗时的 invoke 交给工作线程，
 * 保证 cancel 请求不会被正在执行的调用阻塞。
 */
final class DebugRpcServer {

    /** 帧魔数：旧版 NDJSON 或流错位时立即识别，不按错误长度分配数组。 */
    private static final int FRAME_MAGIC = 0x4C4B5931;

    private final DebugContainer container;
    private final DebugInvoker invoker;
    private final ExecutorService workers;
    private final Map<String, Future<?>> running = new ConcurrentHashMap<String, Future<?>>();
    /** 结果会话：invoke 中未加载的集合条目按 resultId 保留，供 OP_BUNDLE_ITEM 懒加载。 */
    private final Map<String, DebugResultSession> resultSessions =
            new ConcurrentHashMap<String, DebugResultSession>();

    private ServerSocket serverSocket;
    private volatile Socket client;
    private volatile DataOutputStream writer;

    DebugRpcServer(DebugContainer container) {
        this.container = container;
        this.invoker = new DebugInvoker(container);
        final AtomicInteger counter = new AtomicInteger();
        this.workers = Executors.newCachedThreadPool(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "lucky-debug-rpc-" + counter.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
        });
    }

    void bind() throws IOException {
        serverSocket = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
    }

    int port() {
        return serverSocket.getLocalPort();
    }

    void serve() {
        try {
            client = serverSocket.accept();
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(client.getInputStream()));
            writer = new DataOutputStream(
                    new BufferedOutputStream(client.getOutputStream()));
            Frame frame;
            while ((frame = readFrame(in)) != null) {
                dispatchFrame(frame);
            }
        } catch (IOException ignored) {
            // 客户端断开或进程退出，交给 finally 统一收尾
        }
    }

    void close() {
        Socket socket = client;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        for (DebugResultSession session : resultSessions.values()) {
            session.close();
        }
        resultSessions.clear();
        workers.shutdownNow();
    }

    /** 读一帧；流正常结束时返回 null。 */
    private Frame readFrame(DataInputStream in) throws IOException {
        int magic;
        try {
            magic = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        if (magic != FRAME_MAGIC) {
            throw new IOException("帧魔数不匹配，对端协议不兼容: " + magic);
        }
        int headerLength = in.readInt();
        if (headerLength < 0) {
            throw new IOException("非法帧头长度: " + headerLength);
        }
        byte[] headerBytes = new byte[headerLength];
        in.readFully(headerBytes);
        long bodyLength = in.readLong();
        if (bodyLength < 0 || bodyLength > Integer.MAX_VALUE) {
            throw new IOException("非法帧体长度: " + bodyLength);
        }
        byte[] body = bodyLength == 0 ? null : new byte[(int) bodyLength];
        if (body != null) {
            in.readFully(body);
        }
        return new Frame(new String(headerBytes, StandardCharsets.UTF_8), body);
    }

    private void dispatchFrame(Frame frame) {
        JsonNode request;
        try {
            request = DebugJson.MAPPER.readTree(frame.header);
        } catch (Exception e) {
            return;
        }
        if (request == null || !request.isObject()) {
            return;
        }
        final String id = DebugJson.text(request, "id", "");
        final String op = DebugJson.text(request, "op", "");
        if (id.isEmpty() || op.isEmpty()) {
            return;
        }
        // 关闭请求不走线程池：需要先回包，再关容器、退出进程
        if (DebugProtocol.OP_SHUTDOWN.equals(op)) {
            handleShutdown(id);
            return;
        }

        final JsonNode payload = request;
        Future<?> future = workers.submit(new Runnable() {
            @Override
            public void run() {
                long startedNs = System.nanoTime();
                ResponseFrame response;
                try {
                    response = handle(id, op, payload);
                } catch (Throwable e) {
                    response = frame(error(id, op, DebugProtocol.ERROR_INTERNAL,
                            DebugJson.messageOf(e), DebugJson.stackOf(e)));
                }
                response.header.put("elapsedMs",
                        Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L));
                send(response);
                running.remove(id);
            }
        });
        running.put(id, future);
    }

    private ResponseFrame handle(String id, String op, JsonNode request) {
        try {
            if (DebugProtocol.OP_PING.equals(op)) {
                ObjectNode payload = DebugJson.object();
                payload.put("pong", true);
                return frame(ok(id, op, payload));
            }
            if (DebugProtocol.OP_HELLO.equals(op)) {
                return frame(hello(id));
            }
            if (DebugProtocol.OP_STATUS.equals(op)) {
                return frame(status(id));
            }
            if (DebugProtocol.OP_CANCEL.equals(op)) {
                return frame(cancel(id, request));
            }
            if (DebugProtocol.OP_INVOKE.equals(op)) {
                return invoke(id, request);
            }
            if (DebugProtocol.OP_BEANS.equals(op)) {
                return beans(id);
            }
            if (DebugProtocol.OP_BUNDLE_ITEM.equals(op)) {
                return bundleItem(id, request);
            }
            return frame(error(id, op, DebugProtocol.ERROR_INTERNAL, "未知操作: " + op, null));
        } catch (DebugException e) {
            ResponseFrame response = frame(error(id, op, e.getCode(), e.getMessage(), e.getStack()));
            // 失败响应同样带上阶段耗时：准备阶段失败时只有 prepareMs，
            // 执行阶段失败时两者都有，历史记录据此区分耗时构成
            putTiming(response.header, e.getPrepareMs(), e.getExecuteMs(), -1L);
            return response;
        } catch (Throwable e) {
            return frame(error(id, op, DebugProtocol.ERROR_INTERNAL,
                    DebugJson.messageOf(e), DebugJson.stackOf(e)));
        }
    }

    private ObjectNode hello(String id) {
        ObjectNode payload = DebugJson.object();
        payload.put("launcherVersion", "1.0.0");
        payload.put("protocolVersion", DebugProtocol.VERSION);
        payload.put("containerState", container.state());
        payload.put("mainClass", container.mainClass());
        payload.put("beanPresent", container.beanPresent());
        payload.put("jdkVersion", System.getProperty("java.version"));
        payload.put("bundleMaxBytes", DebugProtocol.bundleMaxBytes());
        return ok(id, DebugProtocol.OP_HELLO, payload);
    }

    private ObjectNode status(String id) {
        ObjectNode payload = DebugJson.object();
        payload.put("containerState", container.state());
        payload.put("beanPresent", container.beanPresent());
        payload.put("activeRequests", running.size());
        payload.put("lastError", container.failureMessage());
        return ok(id, DebugProtocol.OP_STATUS, payload);
    }

    private ResponseFrame invoke(String id, JsonNode request) throws DebugException {
        if (!DebugProtocol.STATE_READY.equals(container.state())) {
            String code = DebugProtocol.STATE_FAILED.equals(container.state())
                    ? DebugProtocol.ERROR_CONTAINER_FAILED
                    : DebugProtocol.ERROR_CONTAINER_STARTING;
            String message = container.failureMessage() == null
                    ? "容器状态: " + container.state()
                    : container.failureMessage();
            return frame(error(id, DebugProtocol.OP_INVOKE, code, message, container.failureStack()));
        }
        DebugInvoker.InvocationResult result = invoker.invoke(request);
        List<DebugResultEncoder.BundleItem> lazyItems = result.encoded.lazyItems;
        if (lazyItems != null && !lazyItems.isEmpty()) {
            result.encoded.payload.put("resultId", registerResultSession(lazyItems));
        }
        ObjectNode header = ok(id, DebugProtocol.OP_INVOKE, result.encoded.payload);
        putTiming(header, result.prepareMs, result.executeMs, result.encodeMs);
        return new ResponseFrame(header, result.encoded.body);
    }

    /**
     * OP_BEANS：返回运行期容器的 Bean 定义清单，IDE 侧据此校正静态 PSI 扫描。
     * 容器未就绪时的错误码与 invoke 一致，保证插件端用同一套状态提示。
     */
    private ResponseFrame beans(String id) throws DebugException {
        if (!DebugProtocol.STATE_READY.equals(container.state())) {
            String code = DebugProtocol.STATE_FAILED.equals(container.state())
                    ? DebugProtocol.ERROR_CONTAINER_FAILED
                    : DebugProtocol.ERROR_CONTAINER_STARTING;
            String message = container.failureMessage() == null
                    ? "容器状态: " + container.state()
                    : container.failureMessage();
            return frame(error(id, DebugProtocol.OP_BEANS, code, message, container.failureStack()));
        }
        ObjectNode payload = DebugJson.object();
        payload.set("beans", container.beanDefinitions());
        return frame(ok(id, DebugProtocol.OP_BEANS, payload));
    }

    /** 注册结果会话并返回 resultId；注册前清理过期会话与超出数量上限的旧会话。 */
    private String registerResultSession(List<DebugResultEncoder.BundleItem> lazyItems) {
        cleanupResultSessions();
        String resultId = UUID.randomUUID().toString();
        resultSessions.put(resultId, new DebugResultSession(lazyItems));
        return resultId;
    }

    /** 清理过期会话；仍达到数量上限时从最旧的会话开始淘汰并释放未读流。 */
    private void cleanupResultSessions() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, DebugResultSession> entry : resultSessions.entrySet()) {
            DebugResultSession session = entry.getValue();
            if (session.isExpired(now, DebugProtocol.RESULT_SESSION_TTL_MILLIS)
                    && resultSessions.remove(entry.getKey(), session)) {
                session.close();
            }
        }
        while (resultSessions.size() >= DebugProtocol.MAX_RESULT_SESSIONS) {
            String oldestId = null;
            long oldestCreatedAt = Long.MAX_VALUE;
            for (Map.Entry<String, DebugResultSession> entry : resultSessions.entrySet()) {
                long createdAt = entry.getValue().createdAt();
                if (createdAt < oldestCreatedAt) {
                    oldestCreatedAt = createdAt;
                    oldestId = entry.getKey();
                }
            }
            if (oldestId == null) {
                break;
            }
            DebugResultSession removed = resultSessions.remove(oldestId);
            if (removed != null) {
                removed.close();
            }
        }
    }

    /**
     * OP_BUNDLE_ITEM：按 resultId + index 加载结果会话中保留的未传输条目。
     * 成功时二进制内容放在帧体，payload 回传 index/name/size。
     */
    private ResponseFrame bundleItem(String id, JsonNode request) throws DebugException {
        String resultId = DebugJson.text(request, "resultId", "");
        int index = request.path("index").asInt(-1);
        if (resultId.isEmpty() || index < 0) {
            throw new DebugException(DebugProtocol.ERROR_ITEM_NOT_LOADABLE,
                    "resultId/index 无效", null);
        }
        DebugResultSession session = resultSessions.get(resultId);
        if (session == null) {
            throw new DebugException(DebugProtocol.ERROR_RESULT_EXPIRED,
                    "结果会话不存在或已过期", null);
        }
        if (session.isExpired(System.currentTimeMillis(), DebugProtocol.RESULT_SESSION_TTL_MILLIS)) {
            if (resultSessions.remove(resultId, session)) {
                session.close();
            }
            throw new DebugException(DebugProtocol.ERROR_RESULT_EXPIRED,
                    "结果会话已过期", null);
        }
        String name = session.nameOf(index);
        byte[] bytes = session.load(index, DebugProtocol.MAX_LAZY_ITEM_BYTES);
        ObjectNode payload = DebugJson.object();
        payload.put("index", index);
        payload.put("name", name == null ? "[" + index + "]" : name);
        payload.put("size", (long) bytes.length);
        ObjectNode header = ok(id, DebugProtocol.OP_BUNDLE_ITEM, payload);
        return new ResponseFrame(header, bytes.length == 0 ? null : bytes);
    }

    /**
     * 写入阶段耗时；-1 表示该阶段未知（旧路径或未开始），不写字段，
     * IDE 端缺省不展示拆分。
     */
    private void putTiming(ObjectNode header, long prepareMs, long executeMs, long encodeMs) {
        if (prepareMs >= 0L) {
            header.put("prepareMs", prepareMs);
        }
        if (executeMs >= 0L) {
            header.put("executeMs", executeMs);
        }
        if (encodeMs >= 0L) {
            header.put("encodeMs", encodeMs);
        }
    }

    private ObjectNode cancel(String id, JsonNode request) {
        String targetId = DebugJson.text(request, "targetId", "");
        Future<?> future = running.get(targetId);
        boolean cancelled = future != null && future.cancel(true);
        ObjectNode payload = DebugJson.object();
        payload.put("cancelled", cancelled);
        payload.put("alreadyFinished", future == null);
        return ok(id, DebugProtocol.OP_CANCEL, payload);
    }

    private void handleShutdown(String id) {
        ObjectNode response = ok(id, DebugProtocol.OP_SHUTDOWN, DebugJson.object());
        response.put("elapsedMs", 0L);
        send(new ResponseFrame(response, null));
        container.stop();
        workers.shutdownNow();
        close();
        // 给 socket 一点时间把最后一帧刷出去，再结束进程
        Thread exit = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(150L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                System.exit(0);
            }
        }, "lucky-debug-exit");
        exit.setDaemon(false);
        exit.start();
    }

    private void send(ResponseFrame frame) {
        DataOutputStream out = writer;
        if (out == null) {
            return;
        }
        byte[] header;
        try {
            header = DebugJson.MAPPER.writeValueAsBytes(frame.header);
        } catch (Exception e) {
            return;
        }
        byte[] body = frame.body;
        synchronized (this) {
            try {
                out.writeInt(FRAME_MAGIC);
                out.writeInt(header.length);
                out.write(header);
                out.writeLong(body == null ? 0L : body.length);
                if (body != null) {
                    out.write(body);
                }
                out.flush();
            } catch (IOException ignored) {
                // 对端已断开，响应直接丢弃
            }
        }
    }

    private ResponseFrame frame(ObjectNode header) {
        return new ResponseFrame(header, null);
    }

    private ObjectNode ok(String id, String op, JsonNode payload) {
        ObjectNode response = base(id, op);
        response.put("ok", true);
        response.set("payload", payload);
        return response;
    }

    private ObjectNode error(String id, String op, String code, String message, String stack) {
        ObjectNode response = base(id, op);
        response.put("ok", false);
        response.put("errorCode", code == null ? DebugProtocol.ERROR_INTERNAL : code);
        response.put("errorMessage", message == null ? "" : message);
        if (stack != null) {
            response.put("stackTrace", stack);
        }
        response.set("payload", DebugJson.object());
        return response;
    }

    private ObjectNode base(String id, String op) {
        ObjectNode response = DebugJson.object();
        response.put("id", id);
        response.put("op", op);
        response.put("protocolVersion", DebugProtocol.VERSION);
        return response;
    }

    /** 一条读入的帧；请求侧目前只使用 JSON 头。 */
    private static final class Frame {
        final String header;
        final byte[] body;

        Frame(String header, byte[] body) {
            this.header = header;
            this.body = body;
        }
    }

    /** 一条待发送的响应；body 为二进制结果正文。 */
    private static final class ResponseFrame {
        final ObjectNode header;
        final byte[] body;

        ResponseFrame(ObjectNode header, byte[] body) {
            this.header = header;
            this.body = body;
        }
    }
}
