package com.luckyframework.idea.debug.container

import java.net.InetAddress
import java.net.ServerSocket

/**
 * 容器启动时需要的 JDWP 参数与端口分配。
 *
 * 调试容器是独立的 JVM 子进程，所有容器启动时都开启 JDWP，由用户按需从 IDE 发起
 * Remote JVM Debug 会话附加调试。JDK 9 起 `address` 支持 `host:port` 形式，可只在
 * loopback 上监听；JDK 8 只接受纯端口（会监听所有网卡），这里按容器的 JDK 主版本选择格式。
 */
internal object DebugJdwpSupport {

    /**
     * 从 JDK 版本串解析主版本号："1.8.0_261" -> 8，"17.0.9" -> 17。
     *
     * 无法解析时返回 0，调用方按旧版 JDK 处理，保证 JDK 8 不会收到不支持的地址格式。
     */
    fun parseJavaMajorVersion(version: String?): Int {
        val trimmed = version?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return 0
        }
        val parts = trimmed.split('.', '_', '-')
        val first = parts.firstOrNull()?.toIntOrNull() ?: return 0
        if (first == 1) {
            return parts.getOrNull(1)?.toIntOrNull() ?: 0
        }
        return first
    }

    /**
     * 生成 `-agentlib:jdwp` 参数。
     *
     * `suspend=n` 是必须的：launcher 主线程负责端口握手与 RPC 服务，
     * `suspend=y` 会在调试器附加前阻塞整个进程，握手必然超时。
     */
    fun jdwpArgument(port: Int, javaMajorVersion: Int): String {
        val address = if (javaMajorVersion >= 9) "127.0.0.1:$port" else "$port"
        return "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=$address"
    }

    /** 在 loopback 上分配一个当前空闲的端口供子进程 JDWP 监听。 */
    fun allocateFreePort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
}
