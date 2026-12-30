package com.luckyframework.idea.debug.container

import com.intellij.openapi.compiler.CompilerPaths
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.vfs.VirtualFile
import java.io.File

/**
 * 构造 launcher 子进程的 classpath。
 *
 * 组成顺序：模块生产依赖 → 模块输出目录 → launcher jar。
 * launcher jar 放最后，让用户项目的 Spring/Jackson 优先命中。
 */
object LauncherClasspath {

    /**
     * Windows 命令行上限 32767；给 JVM 参数与主类预留 767 字符。
     *
     * 超长时不做 argfile：launcher 运行在用户项目的 JDK 上，
     * JDK 8 不支持 `@argfile`。
     */
    const val MAX_LENGTH = 32_000

    /** 超长提示中附带的示例条目数。 */
    const val SAMPLE_SIZE = 8

    sealed interface Result {
        data class Ok(val entries: List<String>, val classpath: String) : Result

        /** 调用方必须把长度与示例路径展示给用户，而不是静默截断。 */
        data class TooLong(val length: Int, val limit: Int, val sample: List<String>) : Result

        data object Empty : Result
    }

    fun build(module: Module, launcherJar: File): Result {
        val entries = LinkedHashSet<String>()
        productionRoots(module).forEach { root ->
            entryOf(root)?.let(entries::add)
        }
        // OrderEnumerator 在部分模块布局下不返回输出根，显式补齐。
        // 只能取生产输出：测试输出里可能有 Spring 组件/接口（例如 src/test 下的
        // @HttpClient 接口），放进子进程 classpath 后会被默认组件扫描加载，
        // 导致正常 Application 能启动、调试容器却启动失败。
        // 优先用平台标准的模块编译输出取全部生产输出目录：兼容 Gradle 的
        // out/production/classes 与 Maven 的 target/classes，并覆盖多内容根 /
        // 多 source set 布局（CompilerPaths.getModuleOutputPath 只返回主输出，
        // 会漏掉真正含类的目录，导致 launcher 报 ClassNotFoundException）。
        moduleProductionOutputs(module).forEach(entries::add)
        // 兜底：个别布局下 CompilerModuleExtension 拿不到输出时，补上 CompilerPaths 主输出。
        CompilerPaths.getModuleOutputPath(module, false)?.let { path ->
            val file = File(path)
            if (file.exists()) {
                entries.add(file.absolutePath)
            }
        }
        // 防御性剔除测试输出：即使 OrderEnumerator 或其他布局带出了 src/test 的编译输出，
        // 也不能让它进入容器 classpath（会被组件扫描误加载）。但个别 Gradle source set 模块
        // 的 getModuleOutputPath(true) 会回退成生产路径，此时不能据此剔除，否则误删生产输出。
        val primaryOutput = CompilerPaths.getModuleOutputPath(module, false)?.let { File(it).absolutePath }
        val testOutput = CompilerPaths.getModuleOutputPath(module, true)
            ?.let { File(it).absolutePath }
            ?.takeIf { it != primaryOutput }
        stripTestOutput(entries, testOutput)
        entries.add(launcherJar.absolutePath)
        return evaluate(entries.toList())
    }

    /** 纯函数，便于单测：从 classpath 中剔除测试输出目录及其子目录。 */
    internal fun stripTestOutput(entries: MutableSet<String>, testOutput: String?) {
        if (testOutput == null) {
            return
        }
        entries.removeIf { it == testOutput || it.startsWith(testOutput + File.separator) }
    }

    /** 纯函数，便于单测：拼接、限长与截断样本。 */
    internal fun evaluate(entries: List<String>): Result {
        if (entries.isEmpty()) {
            return Result.Empty
        }
        val classpath = entries.joinToString(File.pathSeparator)
        return if (classpath.length <= MAX_LENGTH) {
            Result.Ok(entries, classpath)
        } else {
            Result.TooLong(classpath.length, MAX_LENGTH, entries.take(SAMPLE_SIZE))
        }
    }

    /** `jar://...!/` 取 jar 文件本身；目录根直接使用。不存在的条目丢弃。 */
    internal fun entryOf(root: VirtualFile): String? {
        val path = root.path
        val local = if (path.endsWith("!/")) path.dropLast(2) else path
        val file = File(local)
        return if (file.exists()) file.absolutePath else null
    }

    /**
     * 模块自身的生产输出目录（平台标准取法）。
     *
     * 用 `CompilerModuleExtension.getOutputRoots(false)` 取模块编译输出的全部
     * 生产根目录，天然兼容 Gradle（`out/production/classes`）与 Maven（`target/classes`），
     * 并覆盖多内容根 / 多 source set 布局——`CompilerPaths.getModuleOutputPath` 只返回
     * 主输出，会漏掉其余含类的输出目录。只保留真实存在且为目录的条目
     * （jar 输出交由 [productionRoots] 覆盖）。
     */
    internal fun moduleProductionOutputs(module: Module): List<String> {
        // getOutputRoots(false) 的 includeTest=false 已保证只返回生产根，不能再按
        // 测试输出目录过滤——「模块无独立测试输出」时（Gradle source set 模块的
        // getModuleOutputPath(true) 回退成生产路径）那样做会把唯一的生产输出误删。
        val roots: Array<VirtualFile> = runCatching {
            CompilerModuleExtension.getInstance(module)?.getOutputRoots(false)
        }.getOrNull() ?: emptyArray()
        val result = ArrayList<String>()
        for (root in roots) {
            val dir = File(root.path)
            if (dir.isDirectory) {
                result.add(dir.absolutePath)
            }
        }
        return result
    }

    private fun productionRoots(module: Module): Array<VirtualFile> = runCatching {
        OrderEnumerator.orderEntries(module)
            .recursively()
            .productionOnly()
            .classes()
            .roots
    }.getOrDefault(emptyArray())
}
