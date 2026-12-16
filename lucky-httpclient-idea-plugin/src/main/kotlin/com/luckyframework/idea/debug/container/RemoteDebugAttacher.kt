package com.luckyframework.idea.debug.container

import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.remote.RemoteConfiguration
import com.intellij.execution.remote.RemoteConfigurationType
import com.intellij.openapi.project.Project

/**
 * 通过 IDEA 的 Remote JVM Debug 配置附加到已开启 JDWP 的容器子进程。
 *
 * 容器与 IDE 分属不同 JVM，调试走 JDI 远程会话：子进程在 loopback 端口上以
 * JDWP server 模式监听，这里为其创建一个不加入运行配置列表的临时
 * [RemoteConfiguration]，交给默认 Debug Executor 建立调试会话。
 */
internal object RemoteDebugAttacher {

    private const val CONFIGURATION_PREFIX = "Lucky Debug - "
    private const val LOOPBACK = "127.0.0.1"

    /**
     * 附加调试器。必须在 EDT 上调用；成功返回 null，失败返回原因（写入容器日志）。
     */
    fun attach(project: Project, moduleName: String, port: Int): String? = try {
        val type = RemoteConfigurationType.getInstance()
        val runManager = RunManager.getInstance(project)
        val settings = runManager.createConfiguration(configurationName(moduleName), type.factory)
        val configuration = settings.configuration as? RemoteConfiguration
            ?: return "调试配置类型不是 Remote JVM Debug"
        configuration.USE_SOCKET_TRANSPORT = true
        configuration.SERVER_MODE = false
        configuration.HOST = LOOPBACK
        configuration.PORT = port.toString()
        configuration.AUTO_RESTART = false
        ProgramRunnerUtil.executeConfiguration(settings, DefaultDebugExecutor.getDebugExecutorInstance())
        null
    } catch (e: Throwable) {
        e.message ?: e.javaClass.name
    }

    fun configurationName(moduleName: String): String = "$CONFIGURATION_PREFIX$moduleName"

    /** 从本插件创建的调试配置名还原模块名；不是本插件的配置返回 null。 */
    fun moduleNameOf(configurationName: String?): String? {
        if (configurationName == null || !configurationName.startsWith(CONFIGURATION_PREFIX)) {
            return null
        }
        return configurationName.removePrefix(CONFIGURATION_PREFIX).takeIf { it.isNotEmpty() }
    }
}
