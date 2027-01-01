package com.luckyframework.idea.spel.component

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import com.luckyframework.idea.spel.metadata.LuckyComponentMetadata
import com.luckyframework.idea.spel.symbol.SpelRuntimeSymbols
import java.awt.Component
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 组件图标状态刷新。
 *
 * 首次打开项目时索引与依赖模型尚未就绪，[SpelRuntimeSymbols] 会得到空的
 * 组件清单，图标按平台默认渲染；索引完成或模块根变化后需要丢弃快照并重绘
 * 项目树与编辑器标签页，否则默认图标会一直保留到手动刷新。
 *
 * 刷新统一等到智能模式下再执行：dumb 期间重扫只会再次得到空结果，也应避免
 * 阻塞索引构建；多次触发由 [Alarm] 合并成一次重绘。
 *
 * 依赖模型（Maven/Gradle 导入）可能晚于索引就绪，此时重绘依然只能得到空
 * 结果；这时在有限次数内延迟重试，避免图标停留在平台默认图标，直到用户
 * 手动点击才陆续出现。
 */
@Service(Service.Level.PROJECT)
class LuckyComponentIconRefresher(private val project: Project) {

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, project)

    /**
     * 标签页图标刷新的独立队列。
     *
     * 不能与 [alarm] 共用：`scheduleRefresh` 会取消所有排队请求，
     * 会话恢复期间的等待重试会被下一次重扫打断。
     */
    private val tabIconAlarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, project)

    /** 本轮标签页图标实际写入的文件数（用于收尾日志）。 */
    private var lastAppliedFiles = 0

    /** 上一次扫描到的组件清单签名；变化时 gutter 调试图标需要重算。 */
    private var lastComponentSignature: String? = null

    /** 后台扫描正在执行；期间的新刷新请求延迟合并，不并发重复扫描。 */
    private val scanning = AtomicBoolean(false)

    init {
        // 标签页图标按创建时刻的组件清单计算：清单尚未预热（dumb 中或首次扫描
        // 未完成）时只能拿到平台默认图标，而平台之后不会自发重算。文件刚打开
        // 就给这一个文件补一次直写，覆盖会话恢复完成之后用户新打开的组件文件。
        project.messageBus.connect(project).subscribe(
            FileEditorManagerListener.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener {
                override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
                    if (project.isDisposed || file.extension != "java") {
                        return
                    }
                    // 只写当前文件：整轮 sweep 会对每个已打开文件重复写 20 拍，
                    // 每拍都触发标签栏重排，是 sticky lines 崩溃的放大器
                    EditorTabIconRefresher.applyToFile(project, source, file)
                }
            }
        )
    }

    /**
     * 丢弃组件扫描缓存，并在索引完成后的短暂延迟后刷新图标。
     *
     * 依赖导入、索引重建、模块根变化可能在短时间内连续触发，这里合并执行。
     */
    fun scheduleRefresh() {
        if (project.isDisposed) {
            return
        }
        DumbService.getInstance(project).smartInvokeLater {
            if (project.isDisposed) {
                return@smartInvokeLater
            }
            alarm.cancelAllRequests()
            alarm.addRequest({ refreshIcons(0) }, REFRESH_DELAY_MS)
        }
    }

    /** 立即重绘项目树与已打开文件的标签页图标（EDT）。 */
    fun refreshNow() {
        refreshIcons(0)
    }

    /**
     * 重绘图标并检查扫描结果。
     *
     * 扫描为空说明依赖或索引尚未就绪，下一次重绘仍会是默认图标；在
     * [MAX_RETRY] 次内延迟重试，直到扫描到组件或次数用尽。
     */
    private fun refreshIcons(attempt: Int) {
        if (project.isDisposed) {
            return
        }
        if (DumbService.isDumb(project)) {
            // 索引期间注解扫描不可用，等退出 dumb 后再刷新；不消耗重试次数，
            // 大项目首次索引可能持续数分钟
            alarm.cancelAllRequests()
            alarm.addRequest({ refreshIcons(attempt) }, RETRY_DELAY_MS)
            return
        }
        if (!scanning.compareAndSet(false, true)) {
            // 上一轮后台扫描尚未结束：合并到扫描完成后的下一拍，不再并发执行全项目扫描
            alarm.cancelAllRequests()
            alarm.addRequest({ refreshIcons(attempt) }, REFRESH_DELAY_MS)
            return
        }
        // 注解扫描是索引查询：在后台线程按需重扫，EDT 重绘时直接命中新快照。
        // 快照有效且非空时直接复用，不再每次刷新都丢弃缓存强制全项目扫描。
        // 必须用可取消的非原子读：整项目注解搜索耗时可观，原子读会把 EDT 的
        // 写意图一起卡住（冻结转储中 UI 曾因此停摆 11 秒）；被写操作打断时
        // 不丢刷新，按重试路径重扫
        ReadAction.nonBlocking<List<LuckyComponentMetadata>> {
            SpelRuntimeSymbols.refreshComponents(project)
        }
            .inSmartMode(project)
            .finishOnUiThread(ModalityState.nonModal()) { components ->
                scanning.set(false)
                applyScannedComponents(components, attempt)
            }
            .submit(AppExecutorUtil.getAppExecutorService())
            .onError {
                scanning.set(false)
                // 写意图打断（PCE）与扫描异常都退化为一次延迟重试，次数有上限
                if (!project.isDisposed && attempt < MAX_RETRY) {
                    alarm.addRequest({ refreshIcons(attempt + 1) }, retryDelayMs(attempt))
                }
            }
    }

    /** 扫描结果回到 EDT：重绘图标，空结果说明依赖未就绪，按剩余次数重试。 */
    private fun applyScannedComponents(components: List<LuckyComponentMetadata>, attempt: Int) {
        if (project.isDisposed) {
            return
        }
        val signature = componentSignature(components)
        val changed = signature != lastComponentSignature
        lastComponentSignature = signature
        redraw()
        // 记录刷新时刻的扫描结果，便于排查“图标未出现”是扫描为空还是刷新未触发
        logger.info("Component icons refreshed (attempt $attempt): ${components.size} component(s)")
        if (changed && !ApplicationManager.getApplication().isUnitTestMode) {
            // 行标记按组件清单判定调试能力，清单变化后必须重跑 daemon 才能让图标同步；
            // 测试的高亮断言禁止在 highlighting 期间重启 daemon，且测试不需要图标链路
            DaemonCodeAnalyzer.getInstance(project).restart()
        }
        if (components.isEmpty() && attempt < MAX_RETRY) {
            alarm.addRequest({ refreshIcons(attempt + 1) }, retryDelayMs(attempt))
        }
    }

    /** 空结果重试间隔按指数退避并封顶，避免依赖迟迟未就绪时高频重扫争抢 CPU。 */
    private fun retryDelayMs(attempt: Int): Long =
        RETRY_DELAY_MS * (1L shl attempt.coerceIn(0, 3))


    /** 组件清单签名：类名与组件类型决定行标记结果，其余属性不影响。 */
    private fun componentSignature(components: List<LuckyComponentMetadata>): String =
        components.map { it.className + '#' + it.type }.sorted().joinToString("|")

    /** 重绘项目树、已打开文件的标签页以及当前展开的补全列表（EDT，图标直接命中已预热的扫描快照）。 */
    private fun redraw() {
        val projectView = ProjectView.getInstance(project)
        projectView.currentProjectViewPane?.updateFromRoot(true)
        projectView.refresh()
        tabIconAlarm.cancelAllRequests()
        lastAppliedFiles = 0
        refreshEditorTabIcons(0, -1)
        // 补全弹窗是独立窗口，frame.repaint() 不覆盖它；主动重绘已打开的列表，
        // 让预热完成后图标立即生效，而不是等用户再敲一个字符
        repaintActiveLookup()
        WindowManager.getInstance().getFrame(project)?.repaint()
    }

    /**
     * 刷新编辑器标签页图标。
     *
     * 首次打开项目时，标签页会话恢复与组件扫描是两条异步链路：标签页在扫描
     * 完成前创建，只能拿到平台默认图标，而平台的刷新入口此时又会被初始化
     * 状态或合并队列丢弃。这里直接往已渲染的标签页写图标，并在一段窗口内
     * 反复重试，覆盖比扫描更晚出现的标签页。
     *
     * 收尾条件：全部打开的组件文件都已写入、且标签数量稳定时提前结束；
     * 之后新打开的文件由 `fileOpened` 单独补写。否则按
     * [shouldContinueTabTicks] 继续，至少 [MIN_TAB_REFRESH] 拍，最多
     * [MAX_TAB_REFRESH] 拍。
     */
    private fun refreshEditorTabIcons(tick: Int, lastTabCount: Int) {
        if (project.isDisposed || tick >= MAX_TAB_REFRESH) {
            return
        }
        val manager = FileEditorManager.getInstance(project)
        val applied = EditorTabIconRefresher.refresh(project, manager)
        if (applied > 0) {
            lastAppliedFiles = applied
        }
        val tabCount = manager.openFiles.size
        // 已写入且标签数量稳定：之后的重复写入只会重排标签栏，没有收益
        val settled = applied > 0 && tabCount == lastTabCount
        if (!settled && shouldContinueTabTicks(tick + 1, lastTabCount, tabCount, MIN_TAB_REFRESH, MAX_TAB_REFRESH)) {
            tabIconAlarm.addRequest({ refreshEditorTabIcons(tick + 1, tabCount) }, TAB_RETRY_DELAY_MS)
        } else {
            // 记录收尾时的写入结果，便于排查“图标未出现”是标签页未渲染还是扫描为空
            logger.info("Editor tab icon sweep finished: $lastAppliedFiles file(s) written, $tabCount open tab(s)")
        }
    }

    /** 重绘当前展开的补全列表；`getComponent` 不在 `Lookup` 接口上，用反射获取。 */
    private fun repaintActiveLookup() {
        val lookup = LookupManager.getInstance(project).activeLookup ?: return
        runCatching {
            lookup.javaClass.getMethod("getComponent").invoke(lookup) as? Component
        }.getOrNull()?.repaint()
    }

    companion object {
        private val logger = Logger.getInstance(LuckyComponentIconRefresher::class.java)

        /** 合并依赖导入与索引完成引发的连续触发。 */
        private const val REFRESH_DELAY_MS = 500

        /** 依赖模型晚于索引就绪时的重试间隔。 */
        private const val RETRY_DELAY_MS = 2000

        /** 标签页刷新的观察间隔。 */
        private const val TAB_RETRY_DELAY_MS = 500

        /** 标签页刷新的最短观察拍数（500ms × 20，覆盖会话恢复与首个标签渲染）。 */
        private const val MIN_TAB_REFRESH = 20

        /** 标签页刷新的观察上限（500ms × 60，覆盖首次会话恢复的等待）。 */
        private const val MAX_TAB_REFRESH = 60

        /** 扫描为空时的最大重试次数，配合指数退避覆盖依赖延迟就绪；避免无组件项目无限重扫。 */
        private const val MAX_RETRY = 5

        fun getInstance(project: Project): LuckyComponentIconRefresher = project.service()
    }
}
