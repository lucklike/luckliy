package com.luckyframework.idea.debug.rpc

import com.google.gson.JsonObject
import com.luckyframework.idea.debug.protocol.DebugProtocol
import com.luckyframework.idea.debug.protocol.DebugRequest
import com.luckyframework.idea.debug.protocol.DebugResponse
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 调试 RPC 客户端。
 *
 * 单连接、按 id 多路复用；帧格式与 launcher 一致：
 * 4 字节魔数 + 4 字节 header 长度 + UTF-8 JSON 头
 * + 8 字节 body 长度 + 原始 body。
 * 读线程只做分发，调用方各自限时等待。
 * 超时只放弃等待，目标方法仍可能在子进程中继续执行；
 * [request] 的 timeoutMillis <= 0 表示无限等待（Debug 模式断点挂起时不放弃）。
 */
class DebugRpcClient(
    host: String,
    port: Int,
    private val listener: Listener? = null
) : AutoCloseable {

    interface Listener {
        /** launcher 侧主动断开时回调；本端调用 [close] 不会触发。 */
        fun onDisconnected(cause: Throwable?)
    }

    private val socket = Socket()
    private val pending = ConcurrentHashMap<String, CompletableFuture<DebugResponse>>()
    private val writeLock = Any()
    private val reader: DataInputStream
    private val writer: DataOutputStream

    @Volatile
    private var closed = false

    init {
        socket.connect(InetSocketAddress(host, port), DebugProtocol.CONNECT_TIMEOUT_MILLIS)
        socket.tcpNoDelay = true
        reader = DataInputStream(BufferedInputStream(socket.getInputStream()))
        writer = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        Thread({ readLoop() }, "LuckyDebugRpcReader").apply {
            isDaemon = true
            start()
        }
    }

    fun request(
        request: DebugRequest,
        timeoutMillis: Long = DebugProtocol.DEFAULT_TIMEOUT_MILLIS
    ): DebugResponse {
        check(!closed) { "调试连接已关闭" }
        val future = CompletableFuture<DebugResponse>()
        pending[request.id] = future
        return try {
            write(request)
            if (timeoutMillis <= 0L) {
                future.get()
            } else {
                future.get(timeoutMillis, TimeUnit.MILLISECONDS)
            }
        } catch (e: TimeoutException) {
            throw DebugTimeoutException(request.id, timeoutMillis)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("等待响应被中断", e)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? RuntimeException) ?: IllegalStateException(e.cause ?: e)
        } finally {
            pending.remove(request.id)
        }
    }

    /**
     * 取消一次正在等待的调用。
     *
     * 先请求 launcher 中断目标方法的执行线程（只设置中断标志，不保证方法立即停止），
     * 再让本地等待以 [DebugCancelledException] 立即返回；迟到的响应帧因为
     * [pending] 已移除会被直接丢弃，不会误配到其它请求。
     */
    fun cancel(targetId: String) {
        if (closed) {
            return
        }
        val payload = JsonObject().apply { addProperty("targetId", targetId) }
        runCatching { write(DebugRequest(newId(), DebugProtocol.OP_CANCEL, payload)) }
        pending.remove(targetId)?.completeExceptionally(DebugCancelledException(targetId))
    }

    override fun close() {
        if (closed) {
            return
        }
        closed = true
        runCatching { socket.close() }
        failPending("调试连接已关闭")
    }

    private fun write(request: DebugRequest) {
        val header = request.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        synchronized(writeLock) {
            writer.writeInt(FRAME_MAGIC)
            writer.writeInt(header.size)
            writer.write(header)
            writer.writeLong(0L)
            writer.flush()
        }
    }

    private fun readLoop() {
        var cause: Throwable? = null
        try {
            while (!closed) {
                val frame = readFrame() ?: break
                if (frame.header.isBlank()) {
                    continue
                }
                val response = runCatching { DebugResponse.parse(frame.header, frame.body) }
                    .getOrNull() ?: continue
                pending.remove(response.id)?.complete(response)
            }
        } catch (e: Throwable) {
            cause = e
        } finally {
            val wasClosed = closed
            closed = true
            failPending("调试连接已断开")
            if (!wasClosed) {
                listener?.onDisconnected(cause)
            }
        }
    }

    /** 读一帧；流正常结束时返回 null。 */
    private fun readFrame(): Frame? {
        val magic = try {
            reader.readInt()
        } catch (e: EOFException) {
            return null
        }
        if (magic != FRAME_MAGIC) {
            throw IllegalStateException("帧魔数不匹配，对端协议不兼容: $magic")
        }
        val headerLength = reader.readInt()
        if (headerLength < 0) {
            throw IllegalStateException("非法帧头长度: $headerLength")
        }
        val headerBytes = ByteArray(headerLength)
        reader.readFully(headerBytes)
        val bodyLength = reader.readLong()
        if (bodyLength < 0 || bodyLength > Int.MAX_VALUE) {
            throw IllegalStateException("非法帧体长度: $bodyLength")
        }
        val body = if (bodyLength == 0L) {
            null
        } else {
            val bytes = ByteArray(bodyLength.toInt())
            reader.readFully(bytes)
            bytes
        }
        return Frame(String(headerBytes, StandardCharsets.UTF_8), body)
    }

    private class Frame(val header: String, val body: ByteArray?)

    private fun failPending(message: String) {
        val error = IllegalStateException(message)
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
    }

    companion object {
        /** 帧魔数：旧版 NDJSON 或流错位时立即识别。 */
        private const val FRAME_MAGIC = 0x4C4B5931

        fun newId(): String = UUID.randomUUID().toString()
    }
}

/** 请求在等待窗口内没有收到响应。 */
class DebugTimeoutException(
    val requestId: String,
    val timeoutMillis: Long
) : RuntimeException("请求超时（${timeoutMillis}ms）：$requestId")

/** 用户主动取消调用；等待线程据此立即返回。 */
class DebugCancelledException(
    val requestId: String
) : RuntimeException("调用已取消：$requestId")
