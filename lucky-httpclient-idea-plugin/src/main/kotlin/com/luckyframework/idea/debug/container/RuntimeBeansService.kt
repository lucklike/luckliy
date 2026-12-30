package com.luckyframework.idea.debug.container

import com.google.gson.JsonObject
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SimpleModificationTracker
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** 运行期容器里的一个 Bean 定义：主名 + 预期类型 FQCN + 别名。 */
data class RuntimeBeanDef(
    val name: String,
    val typeFqn: String?,
    val aliases: List<String>
)

/**
 * 运行期 Bean 清单的本地缓存（OP_BEANS）。
 *
 * 容器就绪后由 [DebugContainerService] 在后台线程拉取快照写入；容器停止、
 * 重启失败或连接断开时清除。导航模型构建只读本缓存，不做阻塞 RPC：
 * [beans] 返回 null 表示该模块没有运行期数据（容器未启动或清单不可得），
 * 调用方回退静态 PSI 扫描；非 null 是运行期权威清单，静态结果据此校正。
 *
 * 缓存只保存纯字符串，不持有 PsiClass：写入发生在后台线程，PSI 解析
 * 推迟到模型构建的 read action 中按 FQCN 查找。
 */
@Service(Service.Level.PROJECT)
class RuntimeBeansService(private val project: Project) : Disposable {

    private val beans = ConcurrentHashMap<String, List<RuntimeBeanDef>>()
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    /**
     * 运行期清单变更计数：每次 [update]/[invalidate] 递增。
     *
     * 供编辑器 gutter 的 Spring Bean 判定缓存作为失效依赖（见
     * [com.luckyframework.idea.navigator.LuckyComponentKinds]）：容器启停
     * 带来的 Bean 变化不属于 Java 结构修改，必须靠本计数器让缓存重算。
     */
    private val changeTracker = SimpleModificationTracker()

    /** 运行期 Bean 清单的修改跟踪器。 */
    val modificationTracker: ModificationTracker
        get() = changeTracker

    /** 该模块的运行期 Bean 清单；null 表示没有运行期数据。 */
    fun beans(moduleName: String): List<RuntimeBeanDef>? = beans[moduleName]

    /** 写入一份新快照并通知监听者（导航树据此重建该模块的 Spring 子树）。 */
    fun update(moduleName: String, definitions: List<RuntimeBeanDef>) {
        beans[moduleName] = definitions
        notifyChanged(moduleName)
    }

    /** 容器停止或清单拉取失败时清除，导航树回退静态扫描结果。 */
    fun invalidate(moduleName: String) {
        if (beans.remove(moduleName) != null) {
            notifyChanged(moduleName)
        }
    }

    /** 监听某个模块的运行期清单变化；回调在 EDT 上执行。 */
    fun addListener(listener: (String) -> Unit, parent: Disposable): Disposable {
        listeners.add(listener)
        val disposable = Disposable { listeners.remove(listener) }
        Disposer.register(parent, disposable)
        return disposable
    }

    private fun notifyChanged(moduleName: String) {
        if (project.isDisposed) {
            return
        }
        // 先递增计数，让依赖它的 gutter 缓存失效（即使导航面板未打开也要生效）
        changeTracker.incModificationCount()
        // 写入来自后台线程；监听者（导航面板）在 EDT 上调度刷新
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) {
                return@invokeLater
            }
            listeners.forEach { listener -> runCatching { listener(moduleName) } }
            // 编辑器 gutter 的 Spring Bean 小飞机按运行期清单判定，清单变化后
            // 必须重跑 daemon 才能让图标同步；测试的高亮断言期间不重启 daemon
            if (!ApplicationManager.getApplication().isUnitTestMode) {
                runCatching { DaemonCodeAnalyzer.getInstance(project).restart() }
            }
        }
    }

    override fun dispose() {
        beans.clear()
        listeners.clear()
    }

    companion object {
        /** 拉取超时：容器繁忙时不占用后台线程太久，失败按无运行期数据处理。 */
        internal const val FETCH_TIMEOUT_MILLIS = 5_000L

        fun getInstance(project: Project): RuntimeBeansService = project.service()

        /**
         * 解析 OP_BEANS 响应 payload：`{"beans":[{"name","type","aliases"}]}`。
         *
         * 缺 name 的条目跳过；type 缺失回退 null（无法定位 PSI 类，
         * 合并阶段自然丢弃）；payload 结构异常时返回 null 按拉取失败处理。
         */
        fun parse(payload: JsonObject?): List<RuntimeBeanDef>? {
            // getAsJsonArray 对非数组成员直接抛异常，结构校验走 isJsonArray
            val array = payload?.get("beans")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?: return null
            val result = ArrayList<RuntimeBeanDef>(array.size())
            for (element in array) {
                val bean = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val name = bean.get("name")
                    ?.takeIf { !it.isJsonNull }
                    ?.asString
                    ?.takeIf { it.isNotBlank() }
                    ?: continue
                val type = bean.get("type")
                    ?.takeIf { !it.isJsonNull }
                    ?.asString
                    ?.takeIf { it.isNotBlank() }
                val aliases = bean.get("aliases")
                    ?.takeIf { it.isJsonArray }
                    ?.asJsonArray
                    ?.mapNotNull { alias ->
                        alias.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                    }
                    ?: emptyList()
                result += RuntimeBeanDef(name, type, aliases.filter { it != name })
            }
            return result
        }
    }
}
