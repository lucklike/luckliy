package com.luckyframework.idea.debug.container

import com.intellij.execution.remote.RemoteConfiguration
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.compiler.CompileScope
import com.intellij.openapi.compiler.CompilerManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.roots.LanguageLevelModuleExtension
import com.intellij.openapi.roots.LanguageLevelProjectExtension
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebugSessionListener
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerManagerListener
import com.google.gson.JsonObject
import com.luckyframework.idea.debug.protocol.DebugProtocol
import com.luckyframework.idea.debug.protocol.DebugRequest
import com.luckyframework.idea.debug.protocol.DebugResponse
import com.luckyframework.idea.debug.rpc.DebugRpcClient
import com.luckyframework.idea.debug.ui.DebugCodeBreakpointFocus
import com.luckyframework.idea.spel.settings.LuckyHttpClientSettings
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 按模块管理调试容器子进程。
 *
 * 每个模块一个容器；手动启动时先增量编译，再把最新输出交给容器，
 * 编译落盘后自动重启。自动重启连续失败
 * [AutoRestartGuard.MAX_CONSECUTIVE_FAILURES] 次即熔断，
 * 避免编译监听与失败容器互相触发。
 *
 * 启动与停止会阻塞（最多数秒到数分钟），必须在后台线程调用；
 * [invoke] 只做请求转发，可以在任意线程调用。
 *
 * 所有容器启动时都会分配 loopback 空闲端口并附加 JDWP 参数（`suspend=n`），
 * 由用户通过右键菜单按需调用 [attachDebugSession] 发起 Remote JVM Debug 会话。
 * 调试会话连接成功后 [Snapshot.debugActive] 为 true，此时 [invoke] 不设超时
 * （方法可能停在断点上），并暂停编译触发的自动重启；关闭调试会话后恢复普通行为。
 */
@Service(Service.Level.PROJECT)
class DebugContainerService(private val project: Project) : Disposable {

    enum class State {
        STOPPED, STARTING, READY, FAILED, STOPPING, RESTARTING, SUSPENDED
    }

    data class Snapshot(
        val moduleName: String,
        val state: State,
        val mainClass: String?,
        val info: ContainerLauncher.ContainerInfo?,
        val failure: String?,
        val logs: List<String>,
        val autoRestartSuspended: Boolean,
        /** [logs] 第一行在日志缓冲中的序号。 */
        val logStartSequence: Long = 0L,
        /** 下一行日志的序号；界面清空显示后用于跳过旧日志。 */
        val logNextSequence: Long = 0L,
        /** 当前容器是否已连接 Remote JVM Debug 会话（连接成功后为 true，关闭会话后恢复 false）。 */
        val debugActive: Boolean = false,
        /** 容器子进程监听的 JDWP 端口；容器启动成功后有效。 */
        val debugPort: Int? = null
    )

    /**
     * 容器栏使用的轻量状态快照：不带日志缓冲区，可在 EDT 上高频读取。
     */
    data class ContainerStatus(
        val moduleName: String,
        val state: State,
        val mainClass: String?,
        val failure: String?,
        val debugActive: Boolean = false,
        val debugPort: Int? = null
    )

    sealed interface StartResult {
        data class Ready(val snapshot: Snapshot) : StartResult

        data class Failed(val message: String, val logs: List<String>) : StartResult

        /** classpath 超过命令行上限；[sample] 供提示框展示前几条路径。 */
        data class ClasspathTooLong(val length: Int, val limit: Int, val sample: List<String>) : StartResult

        data class MainClassMissing(val message: String, val candidates: List<String>) : StartResult

        data class IndexNotReady(val message: String) : StartResult

        /** 启动过程中被用户主动停止（进程已销毁，不算失败）。 */
        object Stopped : StartResult
    }

    private class Holder(val module: Module, onLogAppended: () -> Unit) {
        val lock = ReentrantLock()
        val guard = AutoRestartGuard()
        // 子进程每输出一行就通知监听者，界面不需要只靠定时轮询才能看到日志。
        val logs = DebugLogBuffer(onAppend = onLogAppended)
        @Volatile
        var state = State.STOPPED
        @Volatile
        var mainClass: String? = null
        @Volatile
        var programArgs: List<String> = DEFAULT_PROGRAM_ARGS
        @Volatile
        var extraJvmArgs: List<String> = emptyList()
        @Volatile
        var extraEnvironment: Map<String, String> = emptyMap()
        @Volatile
        var autoRestartEnabled = true
        @Volatile
        var handle: ContainerLauncher.Started? = null
        @Volatile
        var failure: String? = null
        @Volatile
        var debugActive = false
        @Volatile
        var debugPort: Int? = null

        /** 启动阶段已拉起但尚未就绪的子进程；供 stop 在持锁启动期间立即强杀。 */
        @Volatile
        var startingProcess: Process? = null

        /** 用户在本轮启动完成前请求了停止；startLocked 据此以停止而非失败收尾。 */
        @Volatile
        var stopRequested = false
    }

    private sealed interface MainClassResolution {
        data class Ok(val name: String) : MainClassResolution
        data class Missing(val message: String, val candidates: List<String>) : MainClassResolution
        data class Dumb(val message: String) : MainClassResolution
    }

    private val holders = ConcurrentHashMap<Module, Holder>()
    private val listeners = CopyOnWriteArrayList<(Module) -> Unit>()
    /** Lucky 调试会话监听器；进程停止时移除，避免重连后重复触发。 */
    private val debugSessionListeners = ConcurrentHashMap<XDebugProcess, XDebugSessionListener>()
    private val launcher = ContainerLauncher()

    init {
        CompilationWatcher.getInstance(project).addListener({ module -> onCompiled(module) }, this)
        // 监听平台调试会话：连接成功/关闭时同步容器调试状态，驱动界面小虫子图标切换
        project.messageBus.connect(this).subscribe(XDebuggerManager.TOPIC, object : XDebuggerManagerListener {
            override fun processStarted(process: XDebugProcess) = onDebugProcessStarted(process)

            override fun processStopped(process: XDebugProcess) = onDebugProcessStopped(process)
        })
    }

    fun start(
        module: Module,
        mainClass: String? = null,
        programArgs: List<String> = DEFAULT_PROGRAM_ARGS,
        autoRestart: Boolean = true,
        compile: Boolean = true,
        extraJvmArgs: List<String> = emptyList(),
        extraEnvironment: Map<String, String> = emptyMap()
    ): StartResult {
        val holder = holderOf(module)
        holder.lock.withLock {
            stopLocked(holder)
            // 启动失败（例如主类尚未编译）后仍监听构建，用户 Build 后自动重试
            CompilationWatcher.getInstance(project).watch(module)
            holder.guard.reset()
            holder.programArgs = programArgs
            holder.extraJvmArgs = extraJvmArgs
            holder.extraEnvironment = extraEnvironment
            holder.autoRestartEnabled = autoRestart
            holder.debugActive = false
            holder.debugPort = null
            holder.failure = null
            // 解析主类也可能耗时；先清空旧日志并对外呈现 STARTING，
            // 避免 Logs 里残留上一次启动的失败堆栈。
            holder.logs.clear()
            // 进入 STARTING 对外可见之前清除上一轮遗留的停止请求；此后用户新点的
            // 停止会重新置 true，不会被这里覆盖（重置不能放到耗时的 startLocked 深处）。
            holder.stopRequested = false
            holder.state = State.STARTING
            notifyChanged(module)
            // 解析主类、构建 classpath 等步骤也可能抛异常；一旦开始启动就必须
            // 以 FAILED 收尾，不能把状态留在 STARTING 让界面一直“启动中”。
            return try {
                when (val resolution = resolveMainClass(module, mainClass)) {
                    is MainClassResolution.Ok -> {
                        holder.mainClass = resolution.name
                        // 手动启动必须在主类解析后、构建 classpath 前重新编译：
                        // 用户修改的源码与资源只有这样才会进入模块输出目录。
                        startLocked(holder, verifyCompiled = mainClass.isNullOrBlank(), compile = compile)
                    }
                    is MainClassResolution.Missing -> {
                        holder.state = State.FAILED
                        holder.failure = resolution.message
                        notifyChanged(module)
                        StartResult.MainClassMissing(resolution.message, resolution.candidates)
                    }
                    is MainClassResolution.Dumb -> {
                        holder.state = State.FAILED
                        holder.failure = resolution.message
                        notifyChanged(module)
                        StartResult.IndexNotReady(resolution.message)
                    }
                }
            } catch (e: ProcessCanceledException) {
                failure(holder, "启动被取消")
                throw e
            } catch (e: Throwable) {
                failure(holder, "容器启动异常：${e.message ?: e.javaClass.name}")
            }
        }
    }

    fun restart(module: Module): StartResult {
        val holder = holderOf(module)
        return start(
            module,
            holder.mainClass,
            holder.programArgs,
            holder.autoRestartEnabled,
            extraJvmArgs = holder.extraJvmArgs,
            extraEnvironment = holder.extraEnvironment
        )
    }

    fun stop(module: Module) {
        val holder = holders[module] ?: return
        // 启动过程中点停止：start() 正持有 holder.lock 且阻塞在编译 / launcher.launch，
        // 若这里直接 withLock 只能等启动跑完才生效（表现为“点了停止没反应”）。
        // 先无锁置取消标志并强杀正在启动的子进程，让阻塞的 startLocked 立即抛异常收尾，
        // 再把 STOPPED 收敛交给随后拿到的锁内的 stopLocked。
        holder.stopRequested = true
        runCatching { holder.startingProcess?.destroyForcibly() }
        if (holder.state == State.STARTING || holder.state == State.RESTARTING) {
            holder.state = State.STOPPING
            notifyChanged(module)
        }
        holder.lock.withLock { stopLocked(holder) }
    }

    /**
     * 为已就绪的容器发起 Remote JVM Debug 会话。
     *
     * 必须在 EDT 上调用；成功返回 null，失败返回原因并追加到容器日志。
     * 调试会话真正连接成功后由 [onDebugProcessStarted] 更新调试状态。
     */
    fun attachDebugSession(module: Module): String? {
        if (project.isDisposed) {
            return "项目已关闭"
        }
        val holder = holders[module] ?: return "模块 ${module.name} 未启动调试容器"
        when {
            holder.state != State.READY -> return "容器尚未就绪（${holder.state}）"
            holder.debugActive -> return "调试会话已连接"
        }
        val port = holder.debugPort ?: return "容器未开启 JDWP 端口"
        val failure = RemoteDebugAttacher.attach(project, module.name, port)
        if (failure != null) {
            holder.logs.append("附加调试器失败（端口 $port）：$failure", stderr = true)
        }
        return failure
    }

    fun invoke(
        module: Module,
        request: DebugRequest,
        timeoutMillis: Long = DebugProtocol.DEFAULT_TIMEOUT_MILLIS
    ): DebugResponse {
        val holder = holders[module]
            ?: throw IllegalStateException("模块 ${module.name} 未启动调试容器")
        val handle = holder.handle
            ?: throw IllegalStateException("模块 ${module.name} 的容器未就绪（${holder.state}）")
        // 调试会话连接后目标方法可能停在断点上，不能按普通超时放弃等待
        val effectiveTimeout = if (holder.debugActive) 0L else timeoutMillis
        return handle.client.request(request, effectiveTimeout)
    }

    /**
     * 取消一次正在等待的调用。
     *
     * 容器已停止或连接已断开时静默返回：界面按已取消处理，不需要再区分原因。
     */
    fun cancelInvoke(module: Module, requestId: String) {
        holders[module]?.handle?.client?.cancel(requestId)
    }

    /**
     * 按条目懒加载一次 invoke 结果中未传输的集合条目。
     *
     * 请求只携带 resultId 与条目编号，二进制内容通过响应帧体返回；
     * 会话过期或条目不可加载时由 launcher 返回对应错误码，由调用方展示。
     */
    fun loadBundleItem(
        module: Module,
        resultId: String,
        index: Int,
        timeoutMillis: Long = DebugProtocol.LAZY_ITEM_TIMEOUT_MILLIS
    ): DebugResponse = invoke(
        module,
        DebugRequest(
            DebugRpcClient.newId(),
            DebugProtocol.OP_BUNDLE_ITEM,
            JsonObject().apply {
                addProperty("resultId", resultId)
                addProperty("index", index)
            }
        ),
        timeoutMillis
    )

    fun snapshot(module: Module): Snapshot? = holders[module]?.let { snapshot(it) }

    /**
     * 所有已创建容器的轻量状态。
     *
     * 只读取 volatile 字段，不复制日志；容器日志每追加一行都会触发通知，
     * 界面必须能在这个回调里廉价地刷新状态。
     */
    fun statuses(): List<ContainerStatus> = holders.values.map { holder ->
        ContainerStatus(
            moduleName = holder.module.name,
            state = holder.state,
            mainClass = holder.mainClass,
            failure = holder.failure,
            debugActive = holder.debugActive,
            debugPort = holder.debugPort
        )
    }

    fun addListener(listener: (Module) -> Unit, parent: Disposable): Disposable {
        listeners.add(listener)
        val disposable = Disposable { listeners.remove(listener) }
        Disposer.register(parent, disposable)
        return disposable
    }

    /** 用户手动重新启动后调用：解除自动重启熔断。 */
    fun resetAutoRestart(module: Module) {
        holders[module]?.guard?.reset()
    }

    override fun dispose() {
        debugSessionListeners.forEach { (process, listener) ->
            runCatching { process.session.removeSessionListener(listener) }
        }
        debugSessionListeners.clear()
        holders.values.forEach { holder ->
            runCatching { holder.handle?.close() }
            holder.handle = null
            holder.debugActive = false
            holder.debugPort = null
            holder.state = State.STOPPED
        }
        holders.clear()
        listeners.clear()
    }

    private fun startLocked(
        holder: Holder,
        verifyCompiled: Boolean = false,
        compile: Boolean = false
    ): StartResult {
        val module = holder.module
        val mainClass = holder.mainClass ?: return failure(holder, "没有可用的启动主类")
        holder.logs.clear()
        if (compile) {
            // 自动重启由编译完成事件驱动，不需要再次编译；只有手动启动/重启
            // 才需要在这里先把改动编译落盘。
            checkSdkCompatibility(module)?.let { message -> return failure(holder, message) }
            compileModule(module)?.let { message -> return failure(holder, message) }
        }
        val launcherJar = try {
            LauncherJarProvider.jarPath()
        } catch (e: Throwable) {
            return failure(holder, "launcher jar 解压失败：${e.message}")
        }
        // 读取模块模型（OrderEnumerator / CompilerModuleExtension / VFS）必须在读锁内：
        // start() 跑在 AppExecutor 后台线程，裸读在 2026.x 平台会返回空或被拒绝，
        // 又被 LauncherClasspath 里的 runCatching 静默吞成空集合，表现为「模块没有
        // 编译输出」或 classpath 缺输出目录导致 launcher ClassNotFoundException。
        // 与 resolveMainClass 的 ReadAction 包裹保持同一口径。
        val cpResult = ReadAction.compute<LauncherClasspath.Result, RuntimeException> {
            LauncherClasspath.build(module, launcherJar.toFile())
        }
        val classpath = when (cpResult) {
            is LauncherClasspath.Result.Ok -> cpResult
            is LauncherClasspath.Result.Empty -> return failure(holder, "classpath 为空：模块没有生产输出或依赖")
            is LauncherClasspath.Result.TooLong -> {
                holder.state = State.FAILED
                holder.failure = "classpath 长度 ${cpResult.length} 超过命令行上限 ${cpResult.limit}"
                notifyChanged(module)
                return StartResult.ClasspathTooLong(cpResult.length, cpResult.limit, cpResult.sample)
            }
        }
        val javaExecutable = javaExecutable(module)
            ?: return failure(holder, "未找到可用的 JDK，请在 Project Structure 中配置模块 SDK")

        if (verifyCompiled) {
            // 只校验生产输出；测试输出中的同名类不能证明主类可启动。
            // 与 LauncherClasspath 构建子进程 classpath 用同一套取法（CompilerModuleExtension.getOutputRoots(false)），保持口径一致。
            val outputDirs = ReadAction.compute<List<String>, RuntimeException> {
                LauncherClasspath.moduleProductionOutputs(module)
            }.map(::File)
            if (!MainClassOutputCheck.isCompiled(outputDirs, classpath.entries, mainClass)) {
                val message = if (outputDirs.none { it.isDirectory }) {
                    "主类 $mainClass 尚未编译：模块没有编译输出，请先 Build Project 再启动调试容器"
                } else {
                    "主类 $mainClass 不在模块输出目录中，可能尚未编译；请先 Build Project 后重试"
                }
                return failure(holder, message)
            }
        }

        holder.state = State.STARTING
        notifyChanged(module)
        // 集合结果预算通过系统属性传给 launcher；修改设置只影响之后启动的容器
        val bundleMaxBytes = LuckyHttpClientSettings.getInstance().debugBundleMaxBytesMb
            .toLong() * 1024L * 1024L
        // 所有容器默认携带 JDWP 参数；端口每次启动重新分配，
        // 开启调试会话时再由用户通过右键菜单按需发起
        val debugPort = DebugJdwpSupport.allocateFreePort()
        val spec = ContainerLauncher.Spec(
            javaExecutable = javaExecutable,
            classpath = classpath.entries,
            mainClass = mainClass,
            launcherJar = launcherJar,
            programArgs = holder.programArgs,
            jvmArgs = buildList {
                add("-D${DebugProtocol.BUNDLE_MAX_BYTES_PROPERTY}=$bundleMaxBytes")
                addAll(holder.extraJvmArgs)
            },
            environment = holder.extraEnvironment,
            jdwpArgument = DebugJdwpSupport.jdwpArgument(debugPort, javaMajorVersion(module)),
            workingDirectory = File(project.basePath ?: moduleContentRoot(module) ?: ".")
        )
        // 新启动开始：停止请求的重置已上移到 start()/restartAutomatically 进入过渡态之前，
        // 这里不再重置，避免覆盖启动等待期间用户新点下的停止。
        return try {
            holder.handle = launcher.launch(spec, holder.logs) { process ->
                holder.startingProcess = process
                // 进程刚拉起就已有停止请求（stop 在 startingProcess 赋值前触发）：立即强杀，
                // awaitReady / readHandshake 下一轮就会因进程退出而抛异常收尾。
                if (holder.stopRequested) {
                    runCatching { process.destroyForcibly() }
                }
            }
            holder.debugPort = debugPort
            holder.debugActive = false
            holder.state = State.READY
            holder.failure = null
            CompilationWatcher.getInstance(project).watch(module)
            notifyChanged(module)
            fetchRuntimeBeans(holder)
            StartResult.Ready(snapshot(holder))
        } catch (e: ContainerStartException) {
            if (holder.stopRequested) cancelled(holder) else failure(holder, e.message ?: "容器启动失败")
        } catch (e: Throwable) {
            if (holder.stopRequested) cancelled(holder) else failure(holder, e.message ?: e.javaClass.name)
        } finally {
            holder.startingProcess = null
        }
    }

    private fun stopLocked(holder: Holder) {
        val handle = holder.handle
        if (handle == null && holder.state == State.STOPPED && !holder.debugActive && holder.debugPort == null) {
            return
        }
        holder.state = State.STOPPING
        holder.debugActive = false
        holder.debugPort = null
        notifyChanged(holder.module)
        runCatching { handle?.close() }
        holder.handle = null
        RuntimeBeansService.getInstance(project).invalidate(holder.module.name)
        CompilationWatcher.getInstance(project).unwatch(holder.module)
        holder.state = State.STOPPED
        notifyChanged(holder.module)
    }

    private fun onCompiled(module: Module) {
        val holder = holders[module] ?: return
        // 容器已连接调试会话时编译自动重启会中断断点，由用户手动重启
        if (holder.debugActive) {
            return
        }
        if (!holder.autoRestartEnabled || !holder.guard.canAutoRestart()) {
            return
        }
        if (holder.state != State.READY && holder.state != State.FAILED) {
            return
        }
        AppExecutorUtil.getAppExecutorService().execute { restartAutomatically(holder) }
    }

    /**
     * 编译触发的自动重启。
     *
     * 结果计入熔断器：连续 [AutoRestartGuard.MAX_CONSECUTIVE_FAILURES] 次失败后
     * 状态转为 [State.SUSPENDED]，不再响应编译事件；用户手动启动会清零。
     */
    private fun restartAutomatically(holder: Holder) {
        holder.lock.withLock {
            if (holder.state != State.READY && holder.state != State.FAILED) {
                return
            }
            // onCompiled 已过滤已连接调试会话的容器，这里在锁内再确认一次，防止期间建立调试会话
            if (holder.debugActive) {
                return
            }
            if (!holder.autoRestartEnabled || !holder.guard.canAutoRestart()) {
                return
            }
            holder.state = State.RESTARTING
            holder.debugActive = false
            holder.debugPort = null
            holder.stopRequested = false
            notifyChanged(holder.module)
            runCatching { holder.handle?.close() }
            holder.handle = null
            RuntimeBeansService.getInstance(project).invalidate(holder.module.name)
            CompilationWatcher.getInstance(project).unwatch(holder.module)

            // startLocked 之外的解析/校验步骤也可能抛异常；自动重启没有调用方
            // 兜底，必须在这一层转成 FAILED，否则状态会停在 RESTARTING。
            val result = runCatching { startLocked(holder, verifyCompiled = true) }
                .getOrElse { failure(holder, "自动重启异常：${it.message ?: it.javaClass.name}") }
            // 重启期间用户主动停止：已收敛到 STOPPED，不计入熔断，也不重新监听构建
            if (result === StartResult.Stopped) {
                return
            }
            // 自动重启失败后继续监听，下一次构建仍可重试
            CompilationWatcher.getInstance(project).watch(holder.module)
            val allowed = holder.guard.record(result is StartResult.Ready)
            if (result !is StartResult.Ready && !allowed) {
                holder.state = State.SUSPENDED
                holder.failure = "连续 ${AutoRestartGuard.MAX_CONSECUTIVE_FAILURES} 次自动重启失败，已停止自动重启"
                notifyChanged(holder.module)
            }
        }
    }

    private fun resolveMainClass(module: Module, explicit: String?): MainClassResolution {
        if (!explicit.isNullOrBlank()) {
            return MainClassResolution.Ok(explicit)
        }
        return ReadAction.compute<MainClassResolution, RuntimeException> {
            when (val result = BootMainClassLocator.locate(project, module)) {
                is BootMainClassLocator.Result.Found -> {
                    val name = result.mainClass.qualifiedName
                    when {
                        name == null ->
                            MainClassResolution.Missing("主类没有全限定名", emptyList())
                        ModuleUtilCore.findModuleForPsiElement(result.mainClass) != module ->
                            MainClassResolution.Missing(
                                "当前模块没有 Spring Boot 主类，依赖模块中的 $name 不能用于调试",
                                listOf(name)
                            )
                        else -> MainClassResolution.Ok(name)
                    }
                }
                is BootMainClassLocator.Result.Multiple -> {
                    val first = result.candidates.first()
                    val name = first.qualifiedName
                    if (name != null && ModuleUtilCore.findModuleForPsiElement(first) == module) {
                        MainClassResolution.Ok(name)
                    } else {
                        MainClassResolution.Missing(
                            "当前模块没有 Spring Boot 主类，依赖模块中存在多个候选",
                            result.candidates.mapNotNull { it.qualifiedName }
                        )
                    }
                }
                BootMainClassLocator.Result.NotFound ->
                    MainClassResolution.Missing("未找到带 @SpringBootApplication 的主类", emptyList())
                BootMainClassLocator.Result.IndexNotReady ->
                    MainClassResolution.Dumb("索引尚未就绪，请稍后重试")
            }
        }
    }

    private fun moduleContentRoot(module: Module): String? =
        ModuleRootManager.getInstance(module).contentRoots.firstOrNull()?.path

    /**
     * 触发模块（含依赖模块）的增量编译并等待结束。
     *
     * 返回 null 表示编译成功，否则返回展示给用户的失败原因。
     * 本方法阻塞到编译结束，调用方必须位于后台线程。
     */
    private fun compileModule(module: Module): String? {
        val scope = ReadAction.compute<CompileScope?, RuntimeException> {
            CompilerManager.getInstance(project).createModuleCompileScope(module, true)
        } ?: return "无法创建编译范围：模块没有可编译的内容"
        val finished = CompletableFuture<Pair<Boolean, Int>>()
        // 编译会提交文档，必须在写安全上下文中启动；ModalityState.any() 不做写安全包装，
        // 在 2026.x 平台上会触发 "Write-unsafe context" 错误。
        ApplicationManager.getApplication().invokeLater({
            try {
                CompilerManager.getInstance(project).make(scope) { aborted, errors, _, _ ->
                    finished.complete(aborted to errors)
                }
            } catch (e: Throwable) {
                finished.completeExceptionally(e)
            }
        }, ModalityState.nonModal())
        return try {
            val (aborted, errors) = finished.get(COMPILE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            when {
                aborted -> "编译被取消，容器未启动"
                errors > 0 -> "编译失败（$errors 个错误），请查看 Build 工具窗口后重试"
                else -> null
            }
        } catch (e: TimeoutException) {
            "等待编译超时（${COMPILE_TIMEOUT_MILLIS}ms），容器未启动"
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            "等待编译被中断，容器未启动"
        } catch (e: Throwable) {
            "编译异常：${e.message ?: e.javaClass.name}"
        }
    }

    /**
     * 检测模块的 SDK 版本是否支持其配置的 JVM target（语言级别）。
     *
     * 返回 null 表示兼容或无法判定，否则返回英文提示告知用户如何修正。
     */
    private fun checkSdkCompatibility(module: Module): String? {
        val rootManager = ModuleRootManager.getInstance(module)
        val moduleSdk = rootManager.sdk
        val projectSdk = ProjectRootManager.getInstance(project).projectSdk
        val sdk = moduleSdk ?: projectSdk ?: return null

        val sdkMajor = DebugJdwpSupport.parseJavaMajorVersion(sdk.versionString)
        if (sdkMajor <= 0) return null

        val moduleLevel = rootManager.getModuleExtension(LanguageLevelModuleExtension::class.java)?.languageLevel
        val projectLevel = LanguageLevelProjectExtension.getInstance(project).languageLevel
        val effectiveLevel = moduleLevel ?: projectLevel ?: return null

        val targetMajor = effectiveLevel.feature()
        if (targetMajor <= 0 || targetMajor <= sdkMajor) return null

        val sdkLabel = if (moduleSdk != null) "Module SDK" else "Project SDK (fallback)"
        val sdkName = sdk.name ?: "unknown"
        return buildString {
            append("Module '${module.name}' targets JVM $targetMajor but the $sdkLabel ($sdkName) is version $sdkMajor.\n")
            append("JDK $sdkMajor cannot produce bytecode for target $targetMajor.\n\n")
            append("Fix: Project Structure (Ctrl+Alt+Shift+S) > Modules > ${module.name} > Dependencies > Module SDK > select JDK $targetMajor or later.")
        }
    }

    private fun javaExecutable(module: Module): String? {
        val sdkHome = ModuleRootManager.getInstance(module).sdk?.homePath
            ?: ProjectRootManager.getInstance(project).projectSdk?.homePath
        javaIn(sdkHome)?.let { return it }
        return javaIn(System.getProperty("java.home"))
    }

    /** 按与 [javaExecutable] 相同的 SDK 回退顺序，解析实际启动容器的 JDK 主版本。 */
    private fun javaMajorVersion(module: Module): Int {
        val moduleSdk = ModuleRootManager.getInstance(module).sdk
        val projectSdk = ProjectRootManager.getInstance(project).projectSdk
        val version = when {
            javaIn(moduleSdk?.homePath) != null -> moduleSdk?.versionString
            javaIn(projectSdk?.homePath) != null -> projectSdk?.versionString
            else -> System.getProperty("java.version")
        }
        return DebugJdwpSupport.parseJavaMajorVersion(version)
    }

    /** 把平台调试进程映射回容器与其 JDWP 端口；不是本插件发起的调试会话返回 null。 */
    private fun debugHolderOf(process: XDebugProcess): Pair<Holder, Int>? {
        val configuration = process.session.runProfile as? RemoteConfiguration ?: return null
        val port = configuration.PORT?.toIntOrNull() ?: return null
        val moduleName = RemoteDebugAttacher.moduleNameOf(configuration.name) ?: return null
        val holder = holders.values.firstOrNull { it.module.name == moduleName } ?: return null
        return holder to port
    }

    private fun onDebugProcessStarted(process: XDebugProcess) {
        val (holder, port) = debugHolderOf(process) ?: return
        // 只接受当前 READY 容器对应端口的调试会话；连接成功才切换界面为调试状态
        if (holder.state != State.READY || holder.debugPort != port) {
            return
        }
        if (holder.debugActive) {
            return
        }
        holder.debugActive = true
        attachDebugBreakpointFocus(process)
        notifyChanged(holder.module)
    }

    private fun onDebugProcessStopped(process: XDebugProcess) {
        debugSessionListeners.remove(process)?.let { listener ->
            runCatching { process.session.removeSessionListener(listener) }
        }
        val (holder, port) = debugHolderOf(process) ?: return
        // 校验端口：容器重启后旧调试会话关闭时不能清掉新容器的调试状态
        if (!holder.debugActive || holder.debugPort != port) {
            return
        }
        holder.debugActive = false
        notifyChanged(holder.module)
    }

    /**
     * 调试会话暂停时强制把 Lucky 面板切到调试源码断点处。
     *
     * 事件回调在暂停线程触发，且平台已在 sessionPaused 之前排队显示调试工具窗口；
     * 这里统一再排到 EDT 队尾执行，确保最终焦点落在 Lucky 的 Script / Args 编辑器。
     */
    private fun attachDebugBreakpointFocus(process: XDebugProcess) {
        val session = process.session
        val listener = object : XDebugSessionListener {
            override fun sessionPaused() {
                val project = session.project
                if (project.isDisposed) {
                    return
                }
                val position = runCatching {
                    session.topFramePosition ?: session.currentPosition
                }.getOrNull() ?: return
                ApplicationManager.getApplication().invokeLater({
                    if (!project.isDisposed) {
                        DebugCodeBreakpointFocus.focus(project, position)
                    }
                }, ModalityState.nonModal())
            }
        }
        if (debugSessionListeners.putIfAbsent(process, listener) == null) {
            session.addSessionListener(listener)
        }
    }

    private fun javaIn(home: String?): String? {
        if (home.isNullOrBlank()) {
            return null
        }
        val name = if (SystemInfo.isWindows) "java.exe" else "java"
        val file = File(File(home, "bin"), name)
        return if (file.isFile) file.absolutePath else null
    }

    private fun failure(holder: Holder, message: String): StartResult.Failed {
        holder.state = State.FAILED
        holder.debugActive = false
        holder.debugPort = null
        holder.failure = message
        RuntimeBeansService.getInstance(project).invalidate(holder.module.name)
        notifyChanged(holder.module)
        return StartResult.Failed(message, holder.logs.tail())
    }

    /** 启动被用户主动停止：进程已销毁，收敛到 STOPPED 而非 FAILED，不计入失败/熔断。 */
    private fun cancelled(holder: Holder): StartResult {
        holder.handle = null
        holder.startingProcess = null
        holder.debugActive = false
        holder.debugPort = null
        holder.failure = null
        RuntimeBeansService.getInstance(project).invalidate(holder.module.name)
        CompilationWatcher.getInstance(project).unwatch(holder.module)
        holder.state = State.STOPPED
        notifyChanged(holder.module)
        return StartResult.Stopped
    }

    /**
     * 容器就绪后拉取运行期 Bean 清单（OP_BEANS）。
     *
     * RPC 阻塞在 socket 上，放后台线程执行；结果写入 [RuntimeBeansService]
     * 并通知导航树重建该模块子树。写入前重新校验 handle 仍是当前容器：
     * 自动重启可能已换掉进程，迟到的旧进程结果不能覆盖新清单。
     * 拉取失败清除缓存回退静态扫描，不重试。
     */
    private fun fetchRuntimeBeans(holder: Holder) {
        val handle = holder.handle ?: return
        val moduleName = holder.module.name
        AppExecutorUtil.getAppExecutorService().execute {
            val response = runCatching {
                handle.client.request(
                    DebugRequest(DebugRpcClient.newId(), DebugProtocol.OP_BEANS, JsonObject()),
                    RuntimeBeansService.FETCH_TIMEOUT_MILLIS
                )
            }.getOrNull()
            if (project.isDisposed || holder.handle !== handle) {
                return@execute
            }
            val service = RuntimeBeansService.getInstance(project)
            val parsed = if (response?.ok == true) RuntimeBeansService.parse(response.payload) else null
            if (parsed != null) {
                service.update(moduleName, parsed)
            } else {
                service.invalidate(moduleName)
            }
        }
    }

    private fun holderOf(module: Module): Holder =
        holders.computeIfAbsent(module) { m -> Holder(m) { notifyChanged(m) } }

    private fun snapshot(holder: Holder): Snapshot {
        // Logs 必须完整展示一次请求的日志：快照返回缓冲区的全部行，不做尾部截断。
        val all = holder.logs.allWithSequence()
        return Snapshot(
            moduleName = holder.module.name,
            state = holder.state,
            mainClass = holder.mainClass,
            info = holder.handle?.info,
            failure = holder.failure,
            logs = all.lines,
            autoRestartSuspended = !holder.guard.canAutoRestart(),
            logStartSequence = all.startSequence,
            logNextSequence = all.nextSequence,
            debugActive = holder.debugActive,
            debugPort = holder.debugPort
        )
    }

    private fun notifyChanged(module: Module) {
        listeners.forEach { listener -> runCatching { listener(module) } }
    }

    companion object {
        /**
         * 默认不启动内嵌 Web 容器：通过 `spring.main.web-application-type=none`
         * 让 Spring Boot 以非 Web 方式启动，避免调试期间占用端口、启动 Tomcat。
         */
        val DEFAULT_PROGRAM_ARGS: List<String> = programArgsFor(enabled = false)

        /**
         * 调试容器的 Web 启动参数。
         *
         * [enabled] 为 false 时以非 Web 方式启动；为 true 时不注入
         * `web-application-type=none`，让项目自身的 Servlet 配置生效。
         * [port] 直接作为 `--server.port` 注入：> 0 用指定端口，0 交给 Spring 自行
         * 挑选空闲端口；[contextPath] 非空时覆盖 `server.servlet.context-path`。
         * 需要「随机空闲端口」时请先用 [webProgramArgs] 或 [DebugPortAllocator.resolve] 解析。
         */
        fun programArgsFor(enabled: Boolean, port: Int = 0, contextPath: String = ""): List<String> =
            if (!enabled) {
                listOf("--spring.main.web-application-type=none")
            } else {
                buildList {
                    add("--server.port=$port")
                    if (contextPath.isNotBlank()) add("--server.servlet.context-path=$contextPath")
                }
            }

        /**
         * 组装 Web 启动参数，并在启用 Web 时把随机端口配置（0 / -1）解析为
         * 一个当前空闲的端口。
         *
         * 端口探测会短暂绑定 socket，必须在后台线程调用（容器启动的调用方已在线程池里）。
         * [configuredPort] 为具体端口时原样使用；为 0 / -1 时随机挑选空闲端口，
         * 探不到则退回 0 交给 Spring 自行选择。
         */
        fun webProgramArgs(enabled: Boolean, configuredPort: Int, contextPath: String): List<String> {
            val port = if (enabled) DebugPortAllocator.resolve(configuredPort) else configuredPort
            return programArgsFor(enabled, port, contextPath)
        }

        /** 旧接口兼容：仅传布尔开关，端口使用随机 0。 */
        @Deprecated("Use programArgsFor(enabled, port, contextPath) instead")
        fun programArgsFor(webServer: Boolean): List<String> =
            if (webServer) listOf("--server.port=0") else listOf("--spring.main.web-application-type=none")

        /** 手动启动前等待增量编译的上限；大型项目首次构建可能较慢。 */
        private const val COMPILE_TIMEOUT_MILLIS = 300_000L

        fun getInstance(project: Project): DebugContainerService = project.service()
    }
}
