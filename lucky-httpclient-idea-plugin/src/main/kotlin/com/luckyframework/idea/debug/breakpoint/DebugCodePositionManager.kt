package com.luckyframework.idea.debug.breakpoint

import com.intellij.debugger.NoDataException
import com.intellij.debugger.PositionManager
import com.intellij.debugger.PositionManagerFactory
import com.intellij.debugger.SourcePosition
import com.intellij.debugger.engine.DebugProcess
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.PositionManagerImpl
import com.intellij.debugger.requests.ClassPrepareRequestor
import com.intellij.debugger.ui.breakpoints.JavaLineBreakpointType
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import com.luckyframework.idea.debug.ui.DebugCodeVirtualFileSystem
import com.sun.jdi.request.ClassPrepareRequest
import com.sun.jdi.Location
import com.sun.jdi.ReferenceType

/**
 * 为动态编译的调试源码（Result Script / Args Java 代码）提供断点与栈帧的源码位置映射。
 *
 * 扩展点 `com.intellij.debugger.positionManagerFactory` 创建的 manager 会被平台
 * `appendPositionManager` 插到位置管理器链最前面，优先于默认 Java PositionManager。
 * 这里继承 [PositionManagerImpl] 复用 Java 源码位置解析，但**只接管**调试源码虚拟文件：
 *  - 运行时类名命中 [DebugCodeSourceRegistry] 时返回虚拟源码 PSI，其余方法基于该
 *    PSI 与 javac 行号表工作；
 *  - 其它位置/源文件抛 [NoDataException]，让 [com.intellij.debugger.engine.CompoundPositionManager]
 *    继续交给平台默认 Java / Kotlin / Groovy 位置管理器处理，避免遮蔽其它语言调试。
 *
 * 与平台处理 Scratch 运行时的 `JavaScratchPositionManager` 同一思路。
 * launcher 编译时带 `-g`，行号表与编辑器源码逐行对应，断点可安装、可命中且有局部变量。
 */
class DebugCodePositionManagerFactory : PositionManagerFactory() {

    override fun createPositionManager(debugProcess: DebugProcess): PositionManager? {
        val process = debugProcess as? DebugProcessImpl ?: return null
        return DebugCodePositionManager(process)
    }
}

/** 调试源码虚拟文件的位置管理器；只处理登记过的运行时类与虚拟源码文件。 */
class DebugCodePositionManager(
    private val process: DebugProcessImpl
) : PositionManagerImpl(process) {

    /** 只接受 Java 文件，避免在位置管理器链中拦截 Kotlin/Groovy 等其它语言的类。 */
    override fun getAcceptedFileTypes(): Set<FileType> = setOf(JavaFileType.INSTANCE)

    override fun getPsiFileByLocation(project: Project, location: Location): PsiFile? {
        return findDebugCodePsiFile(project, location) ?: throw NoDataException.INSTANCE
    }

    override fun getAllClasses(sourcePosition: SourcePosition): List<ReferenceType> {
        requireDebugCodePosition(sourcePosition)
        val classes = super.getAllClasses(sourcePosition)
        if (classes.isEmpty()) {
            return classes
        }
        // 只有可放置行断点的源码行才按行号表过滤类版本。方法断点等方法签名行没有
        // 行号表项，但同样通过 SourcePosition 走到这里，不能把它们误过滤掉。
        if (!canHostLineBreakpoint(sourcePosition)) {
            return classes
        }
        // 每次源码编辑后再执行都会由新的 MemoryClassLoader 重新编译加载同名类，
        // 容器进程内因此会同时存在多个行号表不同的旧版本 ReferenceType。
        // 平台默认会把所有同名旧版本都拿去校验断点：旧版本没有新断点所在行时，
        // LineBreakpoint 会报 No executable code found at line ... 并显示断点无效。
        // 这里只保留在当前源码行上确实有可执行位置的类版本；若当前只加载了旧版本，
        // 返回空列表让断点保持等待类加载，新版本类 prepare 时会重新安装断点。
        return filterTypesWithLineLocations(classes) { type ->
            lineLocations(type, sourcePosition)
        }
    }

    private fun canHostLineBreakpoint(sourcePosition: SourcePosition): Boolean {
        val virtualFile = sourcePosition.file.virtualFile ?: return false
        return try {
            ReadAction.compute<Boolean, RuntimeException> {
                JavaLineBreakpointType().canPutAt(virtualFile, sourcePosition.line, process.project)
            }
        } catch (_: Throwable) {
            true
        }
    }

    private fun lineLocations(referenceType: ReferenceType, sourcePosition: SourcePosition): List<Location> =
        super.locationsOfLine(referenceType, sourcePosition)

    override fun locationsOfLine(
        referenceType: ReferenceType,
        sourcePosition: SourcePosition
    ): List<Location> {
        requireDebugCodePosition(sourcePosition)
        return super.locationsOfLine(referenceType, sourcePosition)
    }

    override fun createPrepareRequest(
        requestor: ClassPrepareRequestor,
        sourcePosition: SourcePosition
    ): ClassPrepareRequest? {
        requireDebugCodePosition(sourcePosition)
        return super.createPrepareRequest(requestor, sourcePosition)
    }

    override fun createPrepareRequests(
        requestor: ClassPrepareRequestor,
        sourcePosition: SourcePosition
    ): List<ClassPrepareRequest> {
        requireDebugCodePosition(sourcePosition)
        return super.createPrepareRequests(requestor, sourcePosition)
    }

    /** 非调试源码的 SourcePosition 交回位置管理器链中的下一个 manager。 */
    private fun requireDebugCodePosition(sourcePosition: SourcePosition) {
        if (!isDebugCodeSourceFile(sourcePosition.file)) {
            throw NoDataException.INSTANCE
        }
    }
}

/**
 * 只保留在断点源码行上能解析出可执行位置的类版本。
 *
 * 调试源码每次编辑都会重新编译并加载成同名新类，旧版本类仍留在目标 JVM 中；
 * 没有该行可执行位置的类版本不可能是当前源码，过滤掉可避免平台把它判定为
 * `No executable code found at line ...`。查询失败时保守保留，交由平台处理。
 */
internal fun <T> filterTypesWithLineLocations(
    classes: List<T>,
    locationsOf: (T) -> List<Location>
): List<T> = classes.filter { type ->
    try {
        locationsOf(type).isNotEmpty()
    } catch (_: NoDataException) {
        false
    } catch (_: Throwable) {
        true
    }
}

/**
 * 按 JDI Location 的运行时类名查找调试源码虚拟文件。
 *
 * JDI 调用可能因虚拟机断开/类对象回收抛异常，失败时按“非调试源码”处理。
 */
internal fun findDebugCodePsiFile(project: Project, location: Location): PsiFile? {
    val className = runCatching { location.declaringType()?.name() }.getOrNull() ?: return null
    if (className.isEmpty()) {
        return null
    }
    return DebugCodeSourceRegistry.getInstance(project).findPsiFile(className)
}

/** 是否为调试面板创建的源码虚拟文件（Args Java 代码 / Result Script）。 */
internal fun isDebugCodeSourceFile(file: PsiFile): Boolean =
    file.virtualFile?.fileSystem?.protocol == DebugCodeVirtualFileSystem.PROTOCOL
