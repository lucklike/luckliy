package com.luckyframework.idea.debug.container

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ThreadLocalRandom

/**
 * 调试容器的 Web 端口分配。
 *
 * 用户在「Container Settings」里把端口配置为 [RANDOM]（-1）或 0 时，启用随机端口：
 * 在合理范围 [MIN_PORT]..[MAX_PORT] 内随机挑选一个当前未被占用的端口。
 * 该范围避开 1024 以下特权端口与 49152 起的操作系统动态/临时端口区，
 * 既便于记忆，也不会与系统给客户端连接临时分配的端口相撞。
 *
 * 端口占用用绑定 [ServerSocket] 探测：能绑定即视为空闲。探测是轻量 socket 操作，
 * 但仍在容器启动的后台线程里调用，不占用 EDT。
 */
internal object DebugPortAllocator {

    /** 配置为该值或 0 时启用随机端口。 */
    const val RANDOM = -1

    /** 随机端口的合理范围下限：避开 1024 以下特权端口与常见固定端口。 */
    const val MIN_PORT = 8000

    /** 随机端口的合理范围上限：避开操作系统动态/临时端口区（Windows 默认 49152 起）。 */
    const val MAX_PORT = 49151

    /** 单次分配最多尝试次数：范围内端口充足，正常第一次即命中，留足余量兜底。 */
    private const val MAX_ATTEMPTS = 64

    /** 配置值是否表示「随机端口」（0 或 -1）。 */
    fun isRandom(configured: Int): Boolean = configured == 0 || configured == RANDOM

    /**
     * 把配置的端口解析为实际注入的端口。
     *
     * 非随机值原样返回；随机请求时在合理范围内挑选一个空闲端口。
     * 极端情况下（范围内连续 [MAX_ATTEMPTS] 次都探测不到空闲端口）返回 0，
     * 交由 Spring 用 `--server.port=0` 自行挑选系统分配的空闲端口。
     */
    fun resolve(configured: Int): Int {
        if (!isRandom(configured)) {
            return configured
        }
        val random = ThreadLocalRandom.current()
        repeat(MAX_ATTEMPTS) {
            val candidate = random.nextInt(MIN_PORT, MAX_PORT + 1)
            if (isAvailable(candidate)) {
                return candidate
            }
        }
        return 0
    }

    /** 用临时绑定探测端口是否空闲：能成功绑定即空闲，绑定抛异常即已被占用。 */
    fun isAvailable(port: Int): Boolean = try {
        ServerSocket().use { socket ->
            socket.bind(InetSocketAddress(port))
            true
        }
    } catch (e: Exception) {
        false
    }
}
