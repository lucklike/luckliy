package com.luckyframework.idea.spel.settings

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.service
import com.luckyframework.idea.debug.protocol.DebugProtocol

/**
 * 导航栏开启包名展示后的两种组织方式。
 *
 * - [FLATTEN]：每个完整包名各占一行，平铺展开（默认，沿用旧行为）。
 * - [TREE]：按 `.` 把包名拆成段、共享前缀合并成层级节点，类似 IDEA 内置的
 *   Project 视图，长包名不再撑满一行。
 */
enum class LuckyPackageNamesMode {
    FLATTEN,
    TREE
}

/**
 * 插件全局设置。
 *
 * 默认启用；关闭后所有 SpEL 编辑器能力（高亮、补全、跳转、检查）立即失效，
 * 但不修改任何源码。
 *
 * `@LuckyComponent` 组件类图标可单独开关，并支持指定本地 SVG/PNG/JPG 文件；
 * 未指定文件时使用插件内置图标。
 *
 * `@StdHttpClient` 配置关联支持限定 YAML 文件范围，并可关闭缺失关联提示
 *（接口找不到配置、配置键找不到接口/方法）。
 *
 * 侧边导航栏可关闭包名展示：关闭后不再渲染包节点与包名副标题。
 *
 * 顶层页签栏可开启紧凑模式 [isTopPageCompactMode]：开启后四个页签只展示图标、
 * 不显示文字，不受窗口宽度影响。
 *
 * 接口调试容器默认以非 Web 方式启动，不占用端口；需要 Servlet 上下文时
 * 可在导航栏容器右键菜单勾选 `Web server` 让容器启动内嵌 Web 服务器（每个模块独立配置）。
 * 旧字段 [isDebugWebServerEnabled] 已废弃，保留仅用于反序列化兼容。
 *
 * 调试面板头部支持两种展示维度：默认方法维度（方法图标 + 方法全路径），
 * 可切换为 URL 维度（HTTP 方法徽标 + 完整地址），由 [isDebugHeaderShowsMethodPath] 控制。
 */
@State(name = "LuckyHttpClientSpelSettings", storages = [Storage("lucky-httpclient-spel.xml")])
@Service(Service.Level.APP)
class LuckyHttpClientSettings : PersistentStateComponent<LuckyHttpClientSettings.State> {

    data class State(
        var enabled: Boolean = true,
        var componentIconEnabled: Boolean = true,
        var componentIconPath: String = "",
        var stdConfigFileScope: String = "ALL_YAML",
        var stdConfigMissingHint: Boolean = true,
        var environmentPreviewEnabled: Boolean = true,
        var showPackageNames: Boolean = true,
        var packageNamesMode: String = "FLATTEN",
        var topPageCompactMode: Boolean = false,
        var debugWebServerEnabled: Boolean = false,
        var debugHeaderShowsMethodPath: Boolean = true,
        var debugBundleMaxBytesMb: Int = DebugProtocol.DEFAULT_BUNDLE_MAX_BYTES_MB
    )

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    var isEnabled: Boolean
        get() = state.enabled
        set(value) {
            state.enabled = value
        }

    var isComponentIconEnabled: Boolean
        get() = state.componentIconEnabled
        set(value) {
            state.componentIconEnabled = value
        }

    var componentIconPath: String
        get() = state.componentIconPath
        set(value) {
            state.componentIconPath = value
        }

    /** `@StdHttpClient` 关联的 YAML 文件范围：[SCOPE_ALL_YAML] 或 [SCOPE_APPLICATION_ONLY]。 */
    var stdConfigFileScope: String
        get() = state.stdConfigFileScope
        set(value) {
            state.stdConfigFileScope = value
        }

    /** 未找到关联时是否在接口行与配置键行显示提示。 */
    var stdConfigMissingHint: Boolean
        get() = state.stdConfigMissingHint
        set(value) {
            state.stdConfigMissingHint = value
        }

    /** 是否把 `${...}` 的解析值折叠显示在编辑器中。 */
    var isEnvironmentPreviewEnabled: Boolean
        get() = state.environmentPreviewEnabled
        set(value) {
            state.environmentPreviewEnabled = value
        }

    /** 导航栏是否展示包名：关闭后隐藏包节点与包名副标题。 */
    var isShowPackageNames: Boolean
        get() = state.showPackageNames
        set(value) {
            state.showPackageNames = value
        }

    /**
     * 包名展示模式：仅在 [isShowPackageNames] 开启时生效，决定包节点是平铺
     * 展开还是按段折叠成树。非法或旧版缺失值回退 [LuckyPackageNamesMode.FLATTEN]。
     */
    var packageNamesMode: LuckyPackageNamesMode
        get() = runCatching { LuckyPackageNamesMode.valueOf(state.packageNamesMode) }
            .getOrDefault(LuckyPackageNamesMode.FLATTEN)
        set(value) {
            state.packageNamesMode = value.name
        }

    /**
     * 顶层页签栏紧凑模式：开启后四个页签始终只展示图标、不显示文字，
     * 不受窗口宽度影响；关闭时按宽度自适应（宽度不足仍会自动退化为纯图标）。
     */
    var isTopPageCompactMode: Boolean
        get() = state.topPageCompactMode
        set(value) {
            state.topPageCompactMode = value
        }

    /**
     * 调试容器是否启动内嵌 Web 服务器。
     *
     * @deprecated 已迁移到项目级 [com.luckyframework.idea.debug.container.DebugWebServerStore]，
     * 每个模块独立配置。本字段仅保留用于旧版 XML 反序列化兼容，不再被任何逻辑读取。
     */
    @Deprecated("Use DebugWebServerStore per-module config instead")
    var isDebugWebServerEnabled: Boolean
        get() = state.debugWebServerEnabled
        set(value) {
            state.debugWebServerEnabled = value
        }

    /**
     * 调试面板头部是否展示方法维度：默认 true（方法图标 + 方法全路径），
     * 关闭后为 URL 维度（HTTP 方法徽标 + 完整地址）。
     */
    var isDebugHeaderShowsMethodPath: Boolean
        get() = state.debugHeaderShowsMethodPath
        set(value) {
            state.debugHeaderShowsMethodPath = value
        }

    /**
     * 集合结果（binary bundle）的传输预算（MB）。
     *
     * 修改只影响下一次启动的调试容器：预算通过 JVM 系统属性传给 launcher，
     * 已运行的容器需要重启才会生效。越界值在读写时收敛到允许区间。
     */
    var debugBundleMaxBytesMb: Int
        get() = state.debugBundleMaxBytesMb.coerceIn(
            DebugProtocol.MIN_BUNDLE_MAX_BYTES_MB,
            DebugProtocol.MAX_BUNDLE_MAX_BYTES_MB
        )
        set(value) {
            state.debugBundleMaxBytesMb = value.coerceIn(
                DebugProtocol.MIN_BUNDLE_MAX_BYTES_MB,
                DebugProtocol.MAX_BUNDLE_MAX_BYTES_MB
            )
        }

    companion object {
        const val SCOPE_ALL_YAML = "ALL_YAML"
        const val SCOPE_APPLICATION_ONLY = "APPLICATION_ONLY"

        fun getInstance(): LuckyHttpClientSettings = service()
    }
}
