package com.luckyframework.idea.navigator

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.ClassUtil
import com.luckyframework.idea.debug.container.DebugContainerDiscovery

/**
 * 依赖 jar 中接口方法的候选调试模块。
 *
 * jar 里的类没有模块归属，但调试 launcher 依赖「模块 + 模块 classpath」启动
 * 容器：只要某个模块的生产依赖包含该类，就可以在该模块的容器里执行它。
 * 这里按 JVM 类名反查依赖根，不解析 jar 内的 PSI，也不触发源码下载。
 *
 * 同一 jar 常被多个模块依赖，候选按「能启动调试容器的模块优先」排序；
 * 容器探测不可用（索引未就绪）时退回依赖模块的名称顺序。
 *
 * 必须在 read action 中调用；遍历依赖根有成本，只适合用户触发的低频入口。
 */
internal object LibraryModuleResolver {

    fun resolve(method: PsiMethod): List<Module> =
        method.containingClass?.let(::resolve).orEmpty()

    /**
     * [psiClass] 所在依赖 jar 的候选调试模块。
     *
     * 继承方法要传组件类而不是声明类：代理对象按组件类创建，子接口所在
     * 的 jar 才是运行期真正需要的依赖。
     */
    fun resolve(psiClass: PsiClass): List<Module> {
        val jvmName = ClassUtil.getJVMClassName(psiClass) ?: return emptyList()
        val classFile = jvmName.replace('.', '/') + ".class"
        val project = psiClass.project
        val modules = ModuleManager.getInstance(project).modules
            .filter { containsClass(it, classFile) }
        if (modules.size <= 1) {
            return modules
        }
        val containerModules = DebugContainerDiscovery.discover(project)
            ?.mapTo(HashSet()) { it.moduleName }
            ?: return modules.sortedBy { it.name.lowercase() }
        return modules.sortedWith(
            compareBy({ it.name !in containerModules }, { it.name.lowercase() })
        )
    }

    /** 模块生产 classpath 的任一 class 根中存在该类的二进制文件。 */
    private fun containsClass(module: Module, classFile: String): Boolean {
        // 取消异常必须原样抛出，否则后台 read action 的取消会被当成“未命中”
        val roots = try {
            OrderEnumerator.orderEntries(module)
                .recursively()
                .productionOnly()
                .classes()
                .roots
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            return false
        }
        return roots.any { root ->
            ProgressManager.checkCanceled()
            containsFile(root, classFile)
        }
    }

    private fun containsFile(root: VirtualFile, classFile: String): Boolean = try {
        root.findFileByRelativePath(classFile) != null
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: Exception) {
        false
    }
}
