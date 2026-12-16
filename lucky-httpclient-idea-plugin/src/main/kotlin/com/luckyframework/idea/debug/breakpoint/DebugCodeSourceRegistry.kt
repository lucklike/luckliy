package com.luckyframework.idea.debug.breakpoint

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile

/**
 * 调试面板中动态编译源码（Result Script / Args Java 代码）的运行时类名映射。
 *
 * 这两类源码由 launcher 在内存里编译，用自定义 MemoryClassLoader 加载，既不在
 * 项目源码根下也不在模块 classpath 中；IDEA 默认的 Java PositionManager 只按
 * 类名/文件名在项目里找 PSI，找不到对应源码，断点无法安装，栈帧也无法定位源码。
 *
 * 调试面板创建 [DebugCodeFile] 时把虚拟文件登记到这里，编辑改变类名/包名时
 * 同步更新；[DebugCodePositionManager] 收到 JDI Location 时按运行时类名反查
 * 对应的虚拟 PSI 文件。多个调试标签可能同时存在同名类（固定骨架类名），
 * 执行调用前面板调用 [activate] 标记本次调用的归属，位置映射优先命中活动面板。
 */
@Service(Service.Level.PROJECT)
class DebugCodeSourceRegistry {

    /** 一个已登记的虚拟 Java 源码文件；[className] 为空表示当前源码没有可解析的类。 */
    private class Entry(
        val owner: Any,
        val virtualFile: VirtualFile,
        val psiFile: PsiFile,
        var className: String?
    )

    private val lock = Any()
    private val entries = ArrayList<Entry>()
    private var activeOwner: Any? = null
    private var activeClassNames: Set<String> = emptySet()

    /**
     * 登记或更新一个虚拟源码文件。
     *
     * 同一虚拟文件重复调用只更新类名（源码编辑后包名/类名可能变化）；
     * 文件随面板销毁置为失效后，下次查找会被自动清理。
     */
    fun register(owner: Any, virtualFile: VirtualFile, psiFile: PsiFile, className: String?) {
        synchronized(lock) {
            val existing = entries.firstOrNull { it.virtualFile === virtualFile }
            if (existing == null) {
                entries.add(Entry(owner, virtualFile, psiFile, className))
            } else {
                existing.className = className
            }
        }
    }

    /** 面板销毁前注销它登记的全部文件（需在虚拟文件置为无效之前调用）。 */
    fun unregisterOwner(owner: Any) {
        synchronized(lock) {
            entries.removeAll { it.owner === owner }
            if (activeOwner === owner) {
                activeOwner = null
                activeClassNames = emptySet()
            }
        }
    }

    /**
     * 标记即将执行调用的面板与本次会编译的类名。
     *
     * 断点命中和栈帧映射发生在调用执行期间，优先把位置映射到该面板的虚拟文件。
     * [classNames] 记录本次调用实际编译的类名：活动面板没有对应虚拟文件时
     * （例如 Script 页从未打开，源码来自持久化存储）不回退到其它面板的同名文件。
     */
    fun activate(owner: Any, classNames: Collection<String>) {
        synchronized(lock) {
            activeOwner = owner
            activeClassNames = classNames.toSet()
        }
    }

    /**
     * 运行时类名 → 虚拟源码 PSI 文件。
     *
     * 支持内部类/匿名类：`LuckyDebugResultScript$1` 匹配
     * `LuckyDebugResultScript` 对应的源文件。找不到返回 null。
     */
    fun findPsiFile(className: String): PsiFile? {
        synchronized(lock) {
            if (entries.isEmpty()) {
                return null
            }
            val matches = ArrayList<Entry>()
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (!entry.virtualFile.isValid) {
                    iterator.remove()
                    continue
                }
                val sourceClass = entry.className ?: continue
                if (matchesClass(className, sourceClass)) {
                    matches.add(entry)
                }
            }
            if (matches.isEmpty()) {
                return null
            }
            val active = activeOwner
            if (active != null) {
                matches.lastOrNull { it.owner === active }?.let { return it.psiFile }
                // 本次调用由活动面板编译，但该面板没有登记对应源码文件：不借用其它面板的源码
                if (activeClassNames.any { matchesClass(className, it) }) {
                    return null
                }
            }
            return matches.last().psiFile
        }
    }

    /**
     * 虚拟文件当前归属的面板；文件已失效或已注销时返回 null。
     *
     * 用于把平台“跳转到源码”的导航（栈帧双击、Show Source）重定向回嵌入面板，
     * 而不是以文件标签形式打开在主编辑区。
     */
    fun findOwner(virtualFile: VirtualFile): Any? {
        synchronized(lock) {
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (!entry.virtualFile.isValid) {
                    iterator.remove()
                    continue
                }
                if (entry.virtualFile === virtualFile) {
                    return entry.owner
                }
            }
            return null
        }
    }

    private fun matchesClass(runtimeClassName: String, sourceClassName: String): Boolean =
        runtimeClassName == sourceClassName || runtimeClassName.startsWith(sourceClassName + "$")

    companion object {
        fun getInstance(project: Project): DebugCodeSourceRegistry = project.service()
    }
}
