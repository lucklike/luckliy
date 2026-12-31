package com.luckyframework.idea.debug.container

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/**
 * 调试容器设置的项目级存储（端口、上下文路径、JVM 参数、环境变量）。
 *
 * 每个模块独立维护一份配置，持久化到
 * `.idea/lucky-debug-webserver.xml`，重启 IDE 后恢复。
 * 各字段留空/0 时不覆盖，项目自身配置文件（application.yml 等）生效。
 */
@State(name = "LuckyDebugWebServer", storages = [Storage("lucky-debug-webserver.xml")])
@Service(Service.Level.PROJECT)
class DebugWebServerStore : PersistentStateComponent<DebugWebServerStore.State> {

    class State {
        var modules: MutableList<ModuleConfig> = ArrayList()
    }

    /** 单个模块的容器设置。 */
    class ModuleConfig {
        var moduleName: String = ""
        var enabled: Boolean = false
        /** 0（留空）或 -1 表示启动时随机挑选一个空闲端口；其它值为固定端口。 */
        var port: Int = 0
        /** 空字符串表示不覆盖，使用项目配置。 */
        var contextPath: String = ""
        /** JVM 参数，单行空格分隔，与 IDEA VM options 一致；空表示无额外参数。 */
        var jvmArgs: String = ""
        /** 环境变量，分号分隔 KEY=VALUE，与 IDEA Environment variables 一致；空表示无额外变量。 */
        var envVars: String = ""
    }

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    /** 指定模块是否启用了 Web 服务器。 */
    fun isEnabled(moduleName: String): Boolean =
        findConfig(moduleName)?.enabled == true

    /** 获取指定模块的完整容器配置；未配置过时返回 null。 */
    fun configOf(moduleName: String): ModuleConfig? = findConfig(moduleName)

    /** 切换指定模块的 Web 开关。 */
    fun setEnabled(moduleName: String, enabled: Boolean) {
        getOrCreate(moduleName).enabled = enabled
    }

    /** 更新指定模块的全部容器设置。 */
    fun updateConfig(
        moduleName: String,
        enabled: Boolean,
        port: Int,
        contextPath: String,
        jvmArgs: String,
        envVars: String
    ) {
        val config = getOrCreate(moduleName)
        config.enabled = enabled
        config.port = port
        config.contextPath = contextPath
        config.jvmArgs = jvmArgs
        config.envVars = envVars
    }

    /** 解析 jvmArgs 文本为列表：按空格与换行分隔（兼容旧的多行格式）。 */
    fun parseJvmArgs(config: ModuleConfig?): List<String> =
        config?.jvmArgs?.split(Regex("\\s+"))?.filter { it.isNotBlank() } ?: emptyList()

    /** 解析 envVars 文本为 Map：按分号与换行分隔 KEY=VALUE。 */
    fun parseEnvVars(config: ModuleConfig?): Map<String, String> {
        if (config == null || config.envVars.isBlank()) return emptyMap()
        return config.envVars.split(';', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains('=') }
            .associate { line ->
                val idx = line.indexOf('=')
                line.substring(0, idx).trim() to line.substring(idx + 1).trim()
            }
    }

    private fun findConfig(moduleName: String): ModuleConfig? =
        state.modules.firstOrNull { it.moduleName == moduleName }

    private fun getOrCreate(moduleName: String): ModuleConfig {
        val existing = findConfig(moduleName)
        if (existing != null) return existing
        val created = ModuleConfig().apply { this.moduleName = moduleName }
        state.modules.add(created)
        return created
    }

    companion object {
        fun getInstance(project: Project): DebugWebServerStore = project.service()
    }
}
