package com.luckyframework.idea.navigator

import com.intellij.icons.AllIcons
import com.intellij.ide.util.PsiNavigationSupport
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.pom.Navigatable
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.tabs.JBTabPainter
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.JBTabsPosition
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabsListener
import com.intellij.ui.tabs.impl.JBDefaultTabPainter
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.ui.tabs.impl.TabLabel
import com.intellij.ui.tabs.impl.TabPainterAdapter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.luckyframework.idea.LuckyApiMethods
import com.luckyframework.idea.LuckyModificationTrackers
import com.luckyframework.idea.LuckyStructureTracker
import com.luckyframework.idea.debug.container.DebugContainerDiscovery
import com.luckyframework.idea.debug.container.ContainerSettingsDialog
import com.luckyframework.idea.debug.container.DebugContainerService
import com.luckyframework.idea.debug.container.DebugWebServerStore
import com.luckyframework.idea.debug.container.DiscoveredContainer
import com.luckyframework.idea.debug.container.RuntimeBeansService
import com.luckyframework.idea.debug.history.DebugCallHistoryPanel
import com.luckyframework.idea.debug.history.DebugCallMethodFilter
import com.luckyframework.idea.debug.history.DebugCallRecord
import com.luckyframework.idea.debug.invoke.DebugMethodLocator
import com.luckyframework.idea.debug.invoke.DebugTarget
import com.luckyframework.idea.debug.invoke.DebugTargetFactory
import com.luckyframework.idea.debug.ui.ContainerLogPanel
import com.luckyframework.idea.debug.ui.DebugNavigatorPanel
import com.luckyframework.idea.debug.ui.DebugSessionStore
import com.luckyframework.idea.debug.ui.DebugTimeoutStore
import com.luckyframework.idea.debug.ui.SelectedTabStyle
import com.luckyframework.idea.favorites.LuckyFavoriteFolder
import com.luckyframework.idea.favorites.LuckyFavoriteItem
import com.luckyframework.idea.favorites.LuckyFavoritesPanel
import com.luckyframework.idea.favorites.LuckyFavoritesService
import com.luckyframework.idea.favorites.addFolderChooser
import com.luckyframework.idea.spel.LuckyIcons
import com.luckyframework.idea.spel.component.ComponentIconResolver
import com.luckyframework.idea.spel.highlight.SpelColorSettingsPage
import com.luckyframework.idea.spel.settings.LuckyHttpClientConfigurable
import com.luckyframework.idea.spel.settings.LuckyHttpClientSettings
import com.luckyframework.idea.spel.settings.LuckyPackageNamesMode
import com.luckyframework.idea.spel.symbol.SpelRuntimeSymbols
import com.luckyframework.idea.std.StdHttpClientIndex
import com.luckyframework.idea.ui.LoadingHintLabel
import com.luckyframework.idea.ui.TieredSearchField
import java.awt.AWTEvent
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.HeadlessException
import java.awt.Insets
import java.awt.LayoutManager
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.geom.RoundRectangle2D
import java.awt.event.AWTEventListener
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.ToolTipManager
import javax.swing.border.EmptyBorder
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeExpansionListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Predicate
import java.util.function.Supplier
import kotlin.math.sin

/**
 * 调试子标签右键菜单的动作位置。
 *
 * 平台要求 `createActionPopupMenu` 的位置标识唯一（不能是
 * `ActionPlaces.UNKNOWN`），否则会在日志中输出告警。
 */
private const val DEBUG_TAB_POPUP_PLACE = "LuckyDebugTabPopup"

/** 导航面板齿轮菜单的动作位置；与右键菜单区分，便于平台定位菜单来源。 */
private const val SETTINGS_POPUP_PLACE = "LuckyNavigatorSettingsPopup"

/**
 * 颜色方案子页配置项的 ID 前缀（`ColorAndFontOptions.getPageConfigurableId`）。
 *
 * 平台各版本的子页 ID 拼接规则不同（2024.1 拼显示名，2026.3 拼页面 ID），
 * 但前缀始终固定，与显示名一起能在设置树中唯一锁定本插件的颜色设置页。
 */
private const val COLOR_PAGE_CONFIGURABLE_ID_PREFIX = "reference.settingsdialog.IDE.editor.colors."

/** Navigator 右键「Add to Favorites」收藏夹选择菜单的动作位置。 */
private const val ADD_TO_FAVORITES_POPUP_PLACE = "LuckyAddToFavoritesPopup"

/** 容器栏电源按钮右键菜单的动作位置。 */
private const val CONTAINER_POPUP_PLACE = "LuckyContainerPopup"

/** 容器右键菜单里的「Container Settings...」入口：每个模块独立配置，随下一次启动生效。 */
private const val CONTAINER_SETTINGS_MENU_TEXT = "Container Settings..."
private const val CONTAINER_SETTINGS_MENU_HINT =
    "Configure web server, port, context path, JVM args, and environment variables"

/** 导航树节点右键菜单的动作位置。 */
private const val NAVIGATOR_POPUP_PLACE = "LuckyNavigatorNodePopup"

/** gutter 与调用历史入口的「Run With...」菜单动作位置。 */
private const val RUN_WITH_POPUP_PLACE = "LuckyRunWithPopup"

private val LOG = Logger.getInstance(LuckyNavigatorPanel::class.java)

/**
 * Lucky 侧边导航栏：模块/外部库/jar → 固定分组 → 包 → 组件 → 接口方法/函数。
 *
 * 数据由 [LuckyNavigatorModelBuilder] 在后台 read action 中构建，EDT 只做
 * 树渲染；双击组件/接口/函数跳转到源码 PSI 位置；项目模块内的接口方法在行首
 * HTTP 方法图标左侧展示调试图标（容器运行中恒显示），点击时选中该行并在标签栏
 * 打开独立调试页。
 * PSI 版本变化后重建，
 * 展开状态按节点 key 恢复。首次渲染只展开项目模块，分组与包保持折叠；
 * 顶部搜索框只保留命中关键字的组件并高亮命中文本：组件行自身可见信息已
 * 满足全部条件时保留全部方法并保持折叠；仍有条件需要由方法满足时只保留
 * 同时命中全部条件的方法并默认展开，清空搜索后还原完整树。
 * 标题栏齿轮菜单可关闭包名展示、设置全局调试超时。
 */
class LuckyNavigatorPanel(
    private val project: Project,
    private val toolWindow: ToolWindow
) : Disposable {

    private val builder = LuckyNavigatorModelBuilder()

    private val root = DefaultMutableTreeNode()

    private val treeModel = DefaultTreeModel(root)

    private val tree = NavigatorTree(treeModel)

    private val renderer = NodeRenderer()

    /** 项目行的容器状态点与行尾动作都从该服务读取。 */
    private val containerService = DebugContainerService.getInstance(project)

    /** 合并容器状态/日志高频通知触发的树重绘。 */
    private val containerRepaintPending = AtomicBoolean(false)

    /** 容器过渡态的行尾转圈：当前帧序号与是否已在播放。 */
    private var spinnerFrame = 0
    private var spinnerRunning = false

    /** 项目图标状态方块的呼吸动画是否在运行。 */
    private var badgeAnimationRunning = false

    /**
     * 轮询定时器挂内部 Disposable：面板构造时还未注册进 Disposer 树，
     * 直接以 `this` 作为 parent 会让面板被隐式挂到 ROOT_DISPOSABLE 并泄漏。
     */
    private val alarmDisposable = Disposer.newDisposable("lucky.navigator.panel")

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, alarmDisposable)

    /** 声明结构变化的防抖刷新；连续击键只保留最后一次。 */
    private val navigatorRefreshAlarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, alarmDisposable)

    /** 结构事件在 PSI 写线程触发，合并为每个 EDT 轮次一次调度。 */
    private val structureEventPending = AtomicBoolean(false)

    /** 结构变化的脏文件来源：导航模型按脏模块增量重建。 */
    private val structureTracker = LuckyStructureTracker.getInstance(project)

    /** 注册与移除使用同一实例，避免函数引用对象不同导致监听器泄漏。 */
    private val structureListener: () -> Unit = { onStructureChanged() }

    /** 当前刷新进行中又有变化时，标记等本轮结束后再刷新一次。 */
    private var pendingRefresh = false
    private var pendingFullRefresh = false
    private val pendingDirtyModules = LinkedHashSet<String>()

    /** 上次实际渲染的模型内容签名；相同则跳过整棵 JTree 的重建。 */
    private var lastRenderedSignature: String? = null

    @Volatile
    private var refreshing = false

    /** 标题栏刷新按钮的图标：扫描期间绕中心旋转。 */
    private val refreshIcon = RotatingRefreshIcon(AllIcons.Actions.Refresh)

    @Volatile
    private var disposed = false

    /** 上次重建时看到的声明结构计数；方法体/注释编辑不会改变它。 */
    @Volatile
    private var lastStamp = -1L

    /** 上次重建时看到的配置文件修改计数；YAML/properties 变化后重建。 */
    @Volatile
    private var lastConfigStamp = -1L

    /** 上次重建时看到的项目根版本号；依赖导入/模块根变化后重建。 */
    @Volatile
    private var lastRootsStamp = -1L

    /** 顶部搜索框：支持回车固化搜索词为条件胶囊的多级搜索。 */
    private val searchField = TieredSearchField()

    /** 是否已经应用并记录过默认展开状态：未应用前，首个带数据的渲染只展开项目模块。 */
    private var defaultExpansionApplied = false

    /**
     * 非搜索状态下的展开 key。
     *
     * 搜索时的自动展开是临时的：过滤渲染不覆盖该值，清空搜索后按它还原；
     * 搜索无结果时树中只剩提示行，也不会把用户之前的展开状态清空。
     */
    private var expandedKeys: Set<String> = emptySet()

    /** 上一次渲染时的搜索条件列表，用于区分「刚清空搜索」和普通的空搜索渲染。 */
    private var lastQueries: List<String> = emptyList()

    /**
     * 已发起加载、尚未回填的懒加载任务：节点 key → 调度时间戳。
     *
     * key 覆盖容器/分组/包/组件四类（见 [PendingLoad.key]）。时间戳既作
     * 在途任务的归属标记（旧任务的回调不清除新任务的标记），又用于超时
     * 兜底：任务被 dumb 模式取消时平台不回调，超过 [NODE_LOAD_STALE_MS]
     * 视为丢失，允许重新调度，占位不会永久停在 Loading…；刷新开始时整体清空。
     */
    private val nodeLoadsInProgress = HashMap<String, Long>()

    /** 最近一次完整模型；过滤始终基于它，清空搜索框即可还原。 */
    private var lastModel = LuckyNavigatorModel(emptyList())

    /**
     * 调试页内部的标签栏：所有接口调试页与容器日志页都在这里分页展示。
     *
     * 用平台自绘的 [JBTabs]（编辑器标签同一套实现）：标题与关闭按钮由平台
     * 绘制并把控布局，不依赖 `JTabbedPane` 的 tab component 机制——该机制在
     * 滚动标签布局下会把自定义标签头裁掉，只剩空白标签栏。选中标签用
     * [ResultStyleTabs] 绘制成与 Result/Logs 标签一致的选中块。
     */
    private val debugPageTabs: JBTabs = ResultStyleTabs(project, this)

    /**
     * 标签关闭图标的悬停跟踪。
     *
     * 平台 JBTabs 的标签动作默认常绘，只有编辑器标签会在未悬停时跳过
     * 绘制；这里用全局鼠标事件判断指针是否停在调试子标签上，落在标签
     * 上才绘制关闭图标。
     */
    private val closeIconHoverTracker = AWTEventListener { event ->
        if (event is MouseEvent && !disposed) {
            scheduleTabCloseIconRefresh()
        }
    }

    /** 是否已向 AWT 注册悬停跟踪；headless 测试环境没有 Toolkit。 */
    private var closeIconTrackingInstalled = false

    /** 关闭图标刷新合并标记：每轮事件队列最多按鼠标位置重算一次。 */
    private var closeIconRefreshPending = false

    /** 已打开的调试页；容器状态变化不再自动关闭，只由标签关闭按钮释放面板。 */
    private val debugTabs = ArrayList<DebugTab>()

    /** 打开的调试标签与选中项的项目级存储，重启 IDE 后恢复。 */
    private val debugSessionStore = DebugSessionStore.getInstance(project)

    /** 恢复会话期间抑制标签变化触发的保存，避免中间状态覆盖存储。 */
    @Volatile
    private var restoringDebugSession = false

    /** 批量关闭标签期间抑制选择变化触发的延迟面板构造，避免为即将关闭的标签建面板。 */
    private var batchClosingDebugTabs = false

    /** 后台解析目标、尚未展示到调试页的打开请求数；大于 0 时在调试页展示打开提示。 */
    private val pendingDebugOpens = AtomicInteger(0)

    /**
     * 调试目标 → 方法行的 Spring / Mybatis gutter 标记图标（见 [LuckyGutterIcons]）。
     *
     * 键与 [sessionKey] 同口径；在后台 read action 解析目标时登记，
     * 标签创建时在 EDT 直接查表，渲染期不触碰 PSI；写读分属后台与 EDT，
     * 用并发容器。图标是平台单例引用，量级只有方法数，不随标签关闭清理。
     */
    private val debugMethodIcons = ConcurrentHashMap<String, Icon>()

    /** 最近一次应用到调试页的统一左缩进；-1 表示尚未测量。 */
    private var appliedLeftInset = -1

    /**
     * 一个调试页及其对应标签页。
     *
     * 会话恢复时先只创建标签与目标信息，把面板构造延迟到首次展示（选中的标签
     * 在真正切到 Debug 页或用户点击标签时再建造），避免启动时在 EDT 上一次性
     * 构造所有已保存调试页；其余场景下 [panel] 创建标签时即存在。
     * 未构造面板前保留恢复时的持久化布局快照，会话保存直接沿用它，不丢布局。
     */
    private class DebugTab(
        var panel: DebugNavigatorPanel?,
        val target: DebugTarget,
        val siblings: List<DebugTarget>,
        var persisted: DebugSessionStore.PersistedDebugTab? = null
    ) {
        /** 对应标签页；关闭与切换目标时按它定位。 */
        var info: TabInfo? = null
    }

    /** 容器日志面板；作为独立页展示。 */
    private var logPanel: ContainerLogPanel? = null

    /** 容器日志页的标签；关闭时按它移除。 */
    private var logPanelInfo: TabInfo? = null

    /** 导航树滚动区；作为独立的导航标签页展示。 */
    private val treeScroll = JBScrollPane(tree)

    /** 导航页：搜索框 + 导航树。 */
    private val navigatorPage = JPanel(BorderLayout()).apply {
        add(
            JPanel(BorderLayout()).apply {
                border = JBUI.Borders.empty(4, 4, 2, 4)
                add(searchField, BorderLayout.CENTER)
            },
            BorderLayout.NORTH
        )
        add(treeScroll, BorderLayout.CENTER)
    }

    /** 调试子标签栏容器。 */
    private val debugPageTabsHost = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(debugPageTabs.component, BorderLayout.CENTER)
    }

    /** 没有打开任何调试页且未在加载时的占位提示。 */
    private val debugEmptyPanel = JPanel(BorderLayout()).apply {
        add(
            JBLabel("Open a method from Navigator to start debugging.", SwingConstants.CENTER).apply {
                foreground = UIUtil.getLabelDisabledForeground()
            },
            BorderLayout.CENTER
        )
    }

    /** 调试页加载中的文字提示：恢复会话、扫描组件、索引重建或后台打开调试页时展示。 */
    private val debugLoadingHint = LoadingHintLabel()

    /** Debug 页内容：有调试页时展示子标签栏，加载中展示提示，否则展示占位提示。 */
    private val debugCards = JPanel(CardLayout()).apply {
        add(debugEmptyPanel, DEBUG_EMPTY_CARD)
        add(debugLoadingHint, DEBUG_LOADING_CARD)
        add(debugPageTabsHost, DEBUG_TABS_CARD)
    }

    /**
     * 可运行容器列表：项目内自带 Spring Boot 主类的模块。
     *
     * 探测在后台读锁中完成；索引未就绪时先保持为空，智能模式结束后重试。
     */
    @Volatile
    private var discoveredContainers: List<DiscoveredContainer> = emptyList()

    /** 容器栏中按模块名索引的条目；状态变化时原地更新，不重建组件。 */
    private val containerChips = LinkedHashMap<String, ContainerChip>()

    /** 栏位当前展示的容器模块名；跟随调试页模块，无调试页时保留上次选择。 */
    private var currentContainerModule: String? = null

    /** 容器栏下拉布局：所有容器条目常驻卡片面板，栏位只展示当前容器。 */
    private val containerBarLayout = CardLayout()

    /** 容器栏条目宿主：卡片式布局，切换当前容器只换可见卡片，不重建组件。 */
    private val containerBarContent = JPanel(containerBarLayout).apply {
        isOpaque = false
        border = JBUI.Borders.empty(
            CONTAINER_BAR_PADDING_Y,
            CONTAINER_BAR_PADDING_X,
            CONTAINER_BAR_PADDING_Y,
            CONTAINER_BAR_PADDING_X
        )
    }

    /**
     * 调试页顶部的容器栏：栏位展示当前容器，点击条目展开全部容器列表
     * （每行内嵌电源键与状态）。
     *
     * 没有可运行容器时整栏隐藏，不占用调试页空间。
     */
    private val containerBar = JPanel(BorderLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.customLine(JBColor.border(), 0, 0, 1, 0)
        add(containerBarContent, BorderLayout.WEST)
        isVisible = false
    }

    /** Debug 页内容：顶部容器栏，下方为调试子标签栏或占位提示。 */
    private val debugPage = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(containerBar, BorderLayout.NORTH)
        add(debugCards, BorderLayout.CENTER)
    }

    /**
     * 调用记录页：展示所有调试页产生的调用历史。
     *
     * 双击记录回到对应方法的调试页；记录来源是项目级
     * `DebugCallHistoryService`，面板自己订阅变化并刷新。面板延迟到首次切到
     * History 页时创建，避免启动时同步加载历史存储拖慢工具窗构建。
     */
    private var historyPanel: DebugCallHistoryPanel? = null

    /** History 页首次创建前的卡片宿主：先展示加载提示，创建完成后切到真实面板。 */
    private val historyHost = JPanel(CardLayout()).apply {
        add(LoadingHintLabel("Loading call history…"), HISTORY_LOADING_CARD)
    }

    /**
     * 收藏页：自定义收藏夹与接口收藏。
     *
     * 与调用记录页相同，延迟到首次切到收藏页时创建：构造收藏面板会同步读取
     * 项目收藏存储并重建整棵树，放在工具窗初始化阶段会拖慢导航页首屏。
     */
    private var favoritesPanel: LuckyFavoritesPanel? = null

    /** Favorites 页首次创建前的卡片宿主：先展示加载提示，创建完成后切到真实面板。 */
    private val favoritesHost = JPanel(CardLayout()).apply {
        add(LoadingHintLabel("Loading favorites…"), FAVORITES_LOADING_CARD)
    }

    /** 顶层页签的内容卡片：只显示当前选中的导航页、调试页、收藏页或调用记录页。 */
    private val topPages = JPanel(CardLayout()).apply {
        add(navigatorPage, NAVIGATOR_CARD)
        add(debugPage, DEBUG_CARD)
        add(favoritesHost, FAVORITES_CARD)
        add(historyHost, HISTORY_CARD)
    }

    /** 当前显示的顶层页签；标题栏动作按页分派。 */
    private var currentTopPage = TopPage.NAVIGATOR

    /** 导航页图标按钮：默认选中。 */
    private val navigatorButton = TopPageButton(
        LuckyIcons.ToolWindow,
        NAVIGATOR_TAB_TITLE,
        "$NAVIGATOR_TAB_TITLE — $NAVIGATOR_TAB_TOOLTIP"
    ) {
        selectTopPage(TopPage.NAVIGATOR)
    }

    /** 调试页图标按钮：打开调试页时自动选中。 */
    private val debugButton = TopPageButton(
        LuckyIcons.Send,
        DEBUG_TAB_TITLE,
        "$DEBUG_TAB_TITLE — $DEBUG_TAB_TOOLTIP"
    ) {
        selectTopPage(TopPage.DEBUG)
    }

    /** 收藏页图标按钮：按自定义收藏夹组织常用接口。 */
    private val favoritesButton = TopPageButton(
        LuckyIcons.Favorites,
        FAVORITES_TAB_TITLE,
        "$FAVORITES_TAB_TITLE — $FAVORITES_TAB_TOOLTIP"
    ) {
        selectTopPage(TopPage.FAVORITES)
    }

    /** 调用记录页图标按钮：查看最近的方法调用历史。 */
    private val historyButton = TopPageButton(
        LuckyIcons.History,
        HISTORY_TAB_TITLE,
        "$HISTORY_TAB_TITLE — $HISTORY_TAB_TOOLTIP"
    ) {
        selectTopPage(TopPage.HISTORY)
    }

    /** 顶层图标页签栏：单行排布；窗口变窄时整体退化为纯图标，页签不会被裁掉。 */
    private val topPageBar = JPanel(TopPageBarLayout()).apply {
        isOpaque = false
        border = JBUI.Borders.empty(3, 2)
        add(navigatorButton)
        add(debugButton)
        add(favoritesButton)
        add(historyButton)
    }

    /** Tool Window 内容组件：顶部图标页签栏，下方为当前页内容。 */
    val component: JComponent = JPanel(BorderLayout()).apply {
        add(topPageBar, BorderLayout.NORTH)
        add(topPages, BorderLayout.CENTER)
    }

    /**
     * 已展开的 `${...}` 折叠组；为空时全部展示解析值。
     *
     * 折叠组 id 由文件、字面量偏移与占位符偏移组成，模型重建后依然稳定；
     * 展开状态属于视图层，不进入可测试的 [LuckyNavigatorModel]。
     */
    private val expandedFolds = HashSet<String>()

    /**
     * 已折叠的组件/方法注释；key 来自声明本身，模型重建后仍然稳定。
     *
     * 注释默认展开，行内直接显示定长预览；折叠后只显示 `#`，
     * 再次点击即可恢复。折叠状态属于视图层，不进入可测试的 [LuckyNavigatorModel]。
     */
    private val collapsedComments = HashSet<String>()

    init {
        // 顶层三个图标页签：默认选中导航页
        selectTopPage(TopPage.NAVIGATOR)
        tree.isRootVisible = false
        tree.showsRootHandles = true
        // Ctrl/Shift 多选：右键收藏可一次加入多个组件/接口
        tree.selectionModel.selectionMode = TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
        tree.cellRenderer = renderer
        tree.toolTipText = ""
        // 行尾图标可能超出树默认的选中背景，选择变化时整树重绘以补足选区
        tree.addTreeSelectionListener { tree.repaint() }
        // 全懒加载：模型只到容器层，展开哪个节点就只加载哪一层
        tree.addTreeExpansionListener(
            object : TreeExpansionListener {
                override fun treeExpanded(event: TreeExpansionEvent) {
                    pendingNodeAt(event.path)?.let(::scheduleLazyLoad)
                }

                override fun treeCollapsed(event: TreeExpansionEvent) = Unit
            }
        )
        ToolTipManager.sharedInstance().registerComponent(tree)
        searchField.textEditor.emptyText.text = "Search components, APIs, paths, comments, or packages"
        searchField.toolTipText = "Filter Lucky components and APIs by name, path, or comment"
        searchField.addSearchListener { renderFiltered() }
        installMouseHandler()
        installKeyboardHandler()
        installCloseIconTracking()
        // 选中标签时平台会重建标签动作面板（重建后关闭图标恢复默认绘制），
        // 选择变化后在事件队列末尾重新套用悬停规则。
        // 不重写 beforeSelectionChanged/tabRemoved：平台在 addTab 时会以 null
        // 作为 oldSelection 回调，Kotlin 非空参数会直接抛 NPE。
        debugPageTabs.addListener(
            object : TabsListener {
                override fun selectionChanged(oldSelection: TabInfo?, newSelection: TabInfo?) {
                    // 会话恢复时保留轻量占位，等真正展示时再构造面板；只有 Debug 页
                    // 可见时选中切换才需要立刻构造，避免隐藏状态下后台选择触发重活
                    if (!restoringDebugSession && !batchClosingDebugTabs && currentTopPage == TopPage.DEBUG) {
                        newSelection?.let(::debugTabOf)?.let(::ensureDebugTabMaterialized)
                    }
                    scheduleTabCloseIconRefresh()
                    // 调试页切换后同步容器条目的选中项
                    updateContainerSelection()
                    // 选中的调试标签也要跨重启恢复
                    persistDebugSession()
                }

                override fun tabsMoved() {
                    // 拖动标签后同步内存列表顺序并持久化，重启后仍保持用户调整的顺序
                    syncDebugTabOrder()
                    persistDebugSession()
                    scheduleTabCloseIconRefresh()
                }
            },
            alarmDisposable
        )
        // 标签区宽度变化时重新判断是否需要「隐藏标签」按钮
        debugPageTabs.component.addComponentListener(
            object : ComponentAdapter() {
                override fun componentResized(event: ComponentEvent) {
                    applyDebugLeftInset()
                }
            }
        )
        // 调试子标签的右键菜单：关闭系列、复制引用与跳转源码。
        // 交给标签栏自己的 popup 通道渲染：平台在弹出前会写入本次右键的
        // TabInfo，菜单项据此动态构建；同时注册唯一的动作位置，避免与
        // 平台自带菜单抢占以及 ActionPlaces.UNKNOWN 告警。
        debugPageTabs.setPopupGroup(
            Supplier {
                (debugPageTabs as? JBTabsImpl)?.popupInfo
                    ?.let(::debugTabPopupGroup)
                    ?: DefaultActionGroup()
            },
            DEBUG_TAB_POPUP_PLACE,
            false
        )
        containerService.addListener({ scheduleContainerRepaint() }, alarmDisposable)
        // 运行期 Bean 清单落盘/失效后重建该模块的 Spring 子树（P3 运行期校正）；
        // 监听回调已在 EDT，增量构建只重新扫描该模块
        RuntimeBeansService.getInstance(project).addListener({ moduleName ->
            if (!disposed) {
                refreshInternal(setOf(moduleName))
            }
        }, alarmDisposable)
        structureTracker.addStructureListener(structureListener)
        // 索引（重新）完成后必须再扫一次：首次构建可能因 dumb 模式直接返回空模型，
        // Maven 导入等后续索引也会重新进入 dumb 模式，只靠 init 里的一次性等待会漏掉
        project.messageBus.connect(alarmDisposable).subscribe(
            DumbService.DUMB_MODE,
            object : DumbService.DumbModeListener {
                override fun enteredDumbMode() {
                    ApplicationManager.getApplication().invokeLater {
                        if (!disposed) {
                            updateDebugCards()
                        }
                    }
                }

                override fun exitDumbMode() = refreshAfterEnvironmentChange()
            }
        )
        // 启动期间窗口可能尚未显示，自动刷新会因 !isVisible 被跳过；真正打开
        // 工具窗口时强制丢弃旧快照并完整重建，避免一直停留在启动早期的残缺模型
        project.messageBus.connect(alarmDisposable).subscribe(
            ToolWindowManagerListener.TOPIC,
            object : ToolWindowManagerListener {
                override fun toolWindowShown(window: ToolWindow) {
                    if (window === toolWindow) {
                        refreshAfterEnvironmentChange()
                    }
                }
            }
        )
        refreshTitleActions()
        // 声明结构计数：方法体/注释/局部变量的编辑不再触发导航重建
        lastStamp = LuckyModificationTrackers.structure(project).modificationCount
        lastConfigStamp = LuckyModificationTrackers.configFiles(project).modificationCount
        lastRootsStamp = LuckyModificationTrackers.roots(project)
        invalidateStaleScans()
        refresh()
        // 先展示已创建容器的状态，再后台探测项目里所有可运行容器
        rebuildContainerBar()
        discoverContainers()
        DumbService.getInstance(project).runWhenSmart {
            if (!disposed) {
                // 首次索引期间可能缓存了空结果，智能模式后只丢弃过期/空快照并重扫
                invalidateStaleScans()
                refresh()
                discoverContainers()
                // 索引就绪后恢复上次打开的调试标签
                restoreDebugSession()
            }
        }
        scheduleStampCheck()
        // 平台重建标签动作面板后关闭图标会恢复默认绘制，定时兜底重新套用悬停规则
        scheduleCloseIconPoll()
        // 编辑器 gutter 图标通过该入口打开当前面板的调试页
        LuckyDebugOpener.getInstance(project).attach(this)
    }

    /** 重建整棵树；并发调用只保留一次构建。 */
    fun refresh() {
        refreshInternal(null)
    }

    /**
     * 索引或工具窗口可见性变化后重建。
     *
     * 事件线程不固定，而重建会读写 Swing 树，统一切回 EDT；丢弃扫描缓存，
     * 避免复用 dumb 期间缓存的空/不完整结果。
     */
    private fun refreshAfterEnvironmentChange() {
        val action = {
            if (!disposed) {
                invalidateStaleScans()
                refresh()
                updateDebugCards()
            }
        }
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) {
            action()
        } else {
            application.invokeLater(action)
        }
    }

    /**
     * 全量或增量构建一次导航模型。
     *
     * [dirtyModules] 为 null 时全量重建；否则只重建这些模块（及其父模块），
     * 其余模块复用上一次模型。并发刷新只保留 pending 标记，当前构建结束后
     * 合并成一次后续刷新，避免扫描结果互相覆盖。
     */
    private fun refreshInternal(dirtyModules: Set<String>?) {
        if (disposed) {
            return
        }
        if (refreshing) {
            pendingRefresh = true
            if (dirtyModules == null) {
                pendingFullRefresh = true
                pendingDirtyModules.clear()
            } else if (!pendingFullRefresh) {
                pendingDirtyModules += dirtyModules
            }
            return
        }
        refreshing = true
        // 刷新会重建容器节点与加载状态，旧的在途结果不再回填（见 applyLoaded）
        nodeLoadsInProgress.clear()
        // 扫描期间让标题栏刷新图标转起来；完成或失败都会在 ED 线程停掉
        refreshIcon.start()
        // 调试页没有标签时同步展示「扫描中」加载提示
        refreshDebugCards()
        // 只在还没有成功内容时展示扫描提示：已有模型（包括搜索结果的提示行）
        // 必须保留当前树，否则完成后的签名短路会让界面永久停在提示上
        if (lastModel.projects.isEmpty()) {
            showMessage("Scanning Lucky components…")
        }
        val previous = lastModel.takeIf { it.projects.isNotEmpty() }
        // 记录本次构建看到的版本号；构建期间的新变化由结构监听器重新排队
        lastStamp = LuckyModificationTrackers.structure(project).modificationCount
        lastConfigStamp = LuckyModificationTrackers.configFiles(project).modificationCount
        lastRootsStamp = LuckyModificationTrackers.roots(project)
        submitBuild(previous, dirtyModules)
    }

    /**
     * 用可取消的非原子读在后台构建懒加载骨架。
     *
     * 骨架只做索引查询与来源划分，分组/包/组件/Spring Bean 清单全部推迟
     * 到展开时逐层加载（见 [scheduleLazyLoad]）；构建被打断时由平台透明
     * 重跑，结果不丢；彻底失败才降级为空模型，否则界面只会停在空提示上，
     * 无法定位扫描失败原因。
     */
    private fun submitBuild(previous: LuckyNavigatorModel?, dirtyModules: Set<String>?) {
        ReadAction.nonBlocking<LuckyNavigatorModel> {
            builder.buildSkeleton(project, previous, dirtyModules)
        }
            .inSmartMode(project)
            .expireWhen { disposed || project.isDisposed }
            .finishOnUiThread(ModalityState.nonModal()) { model ->
                finishBuild(model)
            }
            .submit(AppExecutorUtil.getAppExecutorService())
            .onError { error ->
                if (error is ProcessCanceledException) {
                    if (!disposed && !project.isDisposed) {
                        submitBuild(previous, dirtyModules)
                    }
                } else {
                    LOG.warn("Cannot build the Lucky navigator model", error)
                    finishBuild(LuckyNavigatorModel(emptyList()))
                }
            }
    }

    /** 构建结果回到 EDT：渲染并合并构建期间积累的变化。 */
    private fun finishBuild(model: LuckyNavigatorModel) {
        refreshing = false
        refreshIcon.stop()
        if (disposed || project.isDisposed) {
            return
        }
        render(model)
        updateDebugCards()
        flushPendingRefresh()
    }

    /** 当前构建期间积累的变化：结束后合并成一次后续刷新。 */
    private fun flushPendingRefresh() {
        if (!pendingRefresh) {
            return
        }
        pendingRefresh = false
        val full = pendingFullRefresh
        val modules = if (full) null else HashSet(pendingDirtyModules)
        pendingFullRefresh = false
        pendingDirtyModules.clear()
        ApplicationManager.getApplication().invokeLater {
            if (!disposed) {
                refreshInternal(modules)
            }
        }
    }

    /** 丢弃组件/标准客户端扫描缓存，下一次构建强制重新读取索引与依赖。 */
    private fun invalidateScans() {
        SpelRuntimeSymbols.invalidate(project)
        StdHttpClientIndex.getInstance(project).invalidate()
    }

    /**
     * 环境事件后只丢弃过期或空快照，保留仍然有效的非空扫描结果。
     *
     * init/索引就绪/窗口显示会连续触发刷新，每次都清空缓存会让同一轮首屏
     * 构建反复执行全项目注解扫描；真实结构/根变化已由版本号识别，空结果
     * （依赖未就绪）仍会被丢弃重扫。
     */
    private fun invalidateStaleScans() {
        SpelRuntimeSymbols.invalidateIfStaleOrEmpty(project)
        StdHttpClientIndex.getInstance(project).invalidateIfStaleOrEmpty()
    }

    override fun dispose() {
        // projectClosing 会提前释放面板（见 LuckyNavigatorToolWindowFactory）；
        // 平台随后释放 content 时可能再次触发，保证清理只执行一次
        if (disposed) {
            return
        }
        disposed = true
        // 提前释放时面板仍挂在工具窗口上：先摘下内容组件，再释放各子面板里的编辑器
        detachComponentFromToolWindow()
        refreshIcon.stop()
        if (closeIconTrackingInstalled) {
            Toolkit.getDefaultToolkit().removeAWTEventListener(closeIconHoverTracker)
            closeIconTrackingInstalled = false
        }
        LuckyDebugOpener.getInstance(project).detach(this)
        debugTabs.forEach { it.panel?.let(Disposer::dispose) }
        debugTabs.clear()
        containerChips.values.forEach { it.dispose() }
        containerChips.clear()
        logPanel?.let { Disposer.dispose(it) }
        logPanel = null
        historyPanel?.let { Disposer.dispose(it) }
        historyPanel = null
        favoritesPanel?.let { Disposer.dispose(it) }
        favoritesPanel = null
        structureTracker.removeStructureListener(structureListener)
        navigatorRefreshAlarm.cancelAllRequests()
        alarm.cancelAllRequests()
        Disposer.dispose(alarmDisposable)
    }

    /**
     * 把面板根组件从工具窗口内容中摘下，换成空白占位。
     *
     * 关闭项目时面板早于内容释放，Logs 控制台与 Script/Result 编辑器会先被释放，
     * 但组件仍留在 Swing 树上参与重绘；已释放的编辑器组件在 macOS 上会整块
     * 渲染成绿色。释放前先摘掉组件，后续重绘只落在空白占位上。
     */
    private fun detachComponentFromToolWindow() {
        val content = runCatching { toolWindow.contentManager }
            .getOrNull()
            ?.takeUnless { it.isDisposed }
            ?.contents
            ?.firstOrNull { it.component === component }
            ?: return
        runCatching { content.setComponent(JBUI.Panels.simplePanel()) }
    }

    // ---------------------------------------------------------------------------------------------
    // 渲染
    // ---------------------------------------------------------------------------------------------

    private fun render(model: LuckyNavigatorModel) {
        lastModel = model
        val queries = searchField.queries
        val signature = model.contentSignature()
        // 刷新开始时可能已经把树替换成 "Scanning…" 占位提示；此时即使模型
        // 签名与上次相同也必须重绘，否则界面会一直停留在提示节点上
        // 空树不能直接 getChildAt(0)，否则会抛越界异常
        val showingPlaceholder = root.childCount > 0 &&
            (root.getChildAt(0) as? DefaultMutableTreeNode)?.userObject is NodeData.Message
        // 普通态内容未变时保留现有树与展开/滚动状态，跳过整棵 JTree 重建；
        // 搜索态必须按新模型重新过滤。
        if (queries.isEmpty() && lastQueries.isEmpty() && signature == lastRenderedSignature && !showingPlaceholder) {
            // 树不重建也要补扫一次：在途加载可能因模型替换被作废，
            // 展开中的未加载节点需要重新调度，不能停在占位上
            loadExpandedPendingNodes()
            return
        }
        lastRenderedSignature = signature
        renderFiltered()
    }

    /**
     * 按当前搜索词过滤 [lastModel] 并重建树。
     *
     * 组件行自身可见信息已满足全部条件时保留全部方法并保持折叠；仍有
     * 条件需要由方法满足时只保留同时命中全部条件的方法，并默认展开组件。
     */
    private fun renderFiltered() {
        val queries = searchField.queries
        val searching = queries.isNotEmpty()
        // 普通渲染先读取用户当前的展开状态；搜索渲染不覆盖它，清空搜索后再还原
        val expanded = if (!searching && lastQueries.isEmpty()) {
            collectExpandedKeys().also { expandedKeys = it }
        } else {
            expandedKeys
        }
        // 两段式渐进搜索：第一段先把骨架纯推导到组件行（类名/包名/分组
        // 命中立即可见），第二段后台加载方法级内容后追加命中（见末尾调度）
        val visible = if (!searching) {
            lastModel
        } else {
            LuckyNavigatorFilter.filter(builder.deriveForSearch(lastModel), queries)
        }
        val autoExpanded = if (!searching) {
            emptySet()
        } else {
            LuckyNavigatorFilter.autoExpandedComponents(visible, queries)
        }
        root.removeAllChildren()
        when {
            lastModel.projects.isEmpty() && refreshing ->
                root.add(DefaultMutableTreeNode(NodeData.Message("Scanning Lucky components…")))

            lastModel.projects.isEmpty() ->
                root.add(DefaultMutableTreeNode(NodeData.Message(emptyMessage())))

            visible.projects.isEmpty() ->
                root.add(
                    DefaultMutableTreeNode(
                        NodeData.Message("No Lucky components match \"${queries.joinToString(" ")}\"")
                    )
                )

            else -> addProjects(visible)
        }
        treeModel.reload()
        val firstRender = !defaultExpansionApplied && visible.projects.isNotEmpty()
        restoreExpanded(expanded, autoExpanded, searching = searching, firstRender = firstRender)
        // 默认展开发生在本次渲染中，需要立即记住；搜索渲染不记录，清空后再应用默认展开
        if (!searching && visible.projects.isNotEmpty()) {
            defaultExpansionApplied = true
            expandedKeys = collectExpandedKeys()
        }
        lastQueries = queries
        ensureSpinnerRunning()
        // 重建后保持折叠/展开状态恢复、键盘展开等路径不会触发展开事件，
        // 补一次扫描：树中已展开且仍待加载的节点也要加载；
        // 搜索态则按命中结果调度第二段的深层加载
        if (!searching) {
            loadExpandedPendingNodes()
        } else {
            scheduleSearchDeepLoad(visible)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 全懒加载：点击展开时才加载当前层
    // ---------------------------------------------------------------------------------------------

    /**
     * 一次懒加载任务：展开事件命中的未加载节点。
     *
     * [chain] 是树路径上全部容器节点名（自顶向下，含目标所属容器）；
     * 回填按名称链在 [lastModel] 中定位，模型被刷新重建后依旧可回填。
     */
    private sealed class PendingLoad {

        abstract val key: String

        /** 容器层：模块 / 外部库 jar / Spring Beans 容器，推导分组（容器另可触发扫描）。 */
        data class Container(val chain: List<String>, val node: LuckyProjectNode) : PendingLoad() {
            override val key: String get() = "container:" + chain.joinToString("/")
        }

        /** 分组层：推导包节点。 */
        data class Group(
            val chain: List<String>,
            val group: LuckyGroupNode
        ) : PendingLoad() {
            override val key: String get() = "group:" + chain.joinToString("/") + "/" + group.title
        }

        /** 包层：先纯推导组件行，再后台补齐类级信息。 */
        data class PackageLoad(
            val chain: List<String>,
            val groupTitle: String,
            val node: LuckyPackageNode
        ) : PendingLoad() {
            override val key: String
                get() = "package:" + chain.joinToString("/") + "/" + groupTitle + "/" + node.name
        }

        /** 组件层：补全方法/函数项。 */
        data class ComponentLoad(
            val chain: List<String>,
            val node: LuckyComponentNode
        ) : PendingLoad() {
            override val key: String
                get() = "component:" + chain.joinToString("/") + "/" +
                    node.qualifiedName + '#' + node.beanName.orEmpty()
        }
    }

    /** 容器节点是否需要加载：骨架未推导，或还挂着来源清单。 */
    private fun needsContainerLoad(node: LuckyProjectNode): Boolean =
        node.kind != LuckyProjectKind.LIBRARY && (node.unloaded || node.pending.isNotEmpty())

    /** 树路径命中的最深层未加载节点；全部已加载时返回 null。 */
    private fun pendingNodeAt(path: TreePath?): PendingLoad? {
        if (path == null) {
            return null
        }
        val chain = ArrayList<String>()
        var container: LuckyProjectNode? = null
        var groupTitle: String? = null
        var unloadedGroup: LuckyGroupNode? = null
        var unloadedPackage: LuckyPackageNode? = null
        var unloadedComponent: LuckyComponentNode? = null
        // 根节点（下标 0）不是模型节点；进入新容器时重置分组以下的状态
        for (index in 1 until path.pathCount) {
            when (val data = (path.path[index] as? DefaultMutableTreeNode)?.userObject) {
                is NodeData.Project -> {
                    chain += data.node.name
                    container = data.node
                    groupTitle = null
                    unloadedGroup = null
                    unloadedPackage = null
                    unloadedComponent = null
                }

                is NodeData.Group -> {
                    groupTitle = data.group.title
                    unloadedComponent = null
                    unloadedPackage = null
                    unloadedGroup = data.group.takeIf { it.unloaded }
                }

                is NodeData.Package -> {
                    groupTitle = data.groupTitle
                    unloadedGroup = null
                    unloadedComponent = null
                    unloadedPackage = data.node.takeIf { it.unloaded }
                }

                is NodeData.PackageSeg -> {
                    groupTitle = data.groupTitle
                    unloadedGroup = null
                    unloadedComponent = null
                    unloadedPackage = data.pkg?.takeIf { it.unloaded }
                }

                is NodeData.Component -> {
                    unloadedComponent = data.node.takeIf { it.unloaded }
                }

                else -> Unit
            }
        }
        val chainSnapshot = chain.toList()
        unloadedComponent?.let { return PendingLoad.ComponentLoad(chainSnapshot, it) }
        unloadedPackage?.let {
            val title = groupTitle ?: return@let
            return PendingLoad.PackageLoad(chainSnapshot, title, it)
        }
        unloadedGroup?.let { return PendingLoad.Group(chainSnapshot, it) }
        container?.takeIf(::needsContainerLoad)?.let {
            return PendingLoad.Container(chainSnapshot, it)
        }
        return null
    }

    /**
     * 调度一次逐层加载。
     *
     * 分组/包结构的推导是纯字符串操作，直接在 EDT 完成；Bean 容器扫描、
     * 组件行的类级信息与条目项需要读 PSI，走可取消的非原子读后台执行，
     * 完成回 EDT 回填。同一节点 key 只保留一次在途任务，超时视为丢失可重发。
     */
    private fun scheduleLazyLoad(load: PendingLoad) {
        if (disposed || project.isDisposed) {
            return
        }
        val now = System.currentTimeMillis()
        val startedAt = nodeLoadsInProgress[load.key]
        if (startedAt != null && now - startedAt < NODE_LOAD_STALE_MS) {
            return
        }
        nodeLoadsInProgress[load.key] = now
        when (load) {
            is PendingLoad.Container ->
                if (load.node.kind == LuckyProjectKind.SPRING_BEANS &&
                    load.node.pending.isEmpty() && load.node.groups.isEmpty()
                ) {
                    scheduleBeanScan(load)
                } else {
                    runOnEdt(load.key) { applyLoaded(updateContainer(lastModel, load.chain) { builder.deriveContainer(it) }) }
                }

            is PendingLoad.Group ->
                runOnEdt(load.key) {
                    applyLoaded(
                        updateContainer(lastModel, load.chain) { container ->
                            val derived = builder.deriveContainer(container)
                            derived.copy(
                                groups = derived.groups.map {
                                    if (it.title != load.group.title) {
                                        return@map it
                                    }
                                    val withPackages = builder.derivePackages(it)
                                    // 关闭包名时分组下直接渲染组件行：一并推导到行层
                                    if (showPackageNames) {
                                        withPackages
                                    } else {
                                        withPackages.copy(
                                            packages = withPackages.packages.map { pkg ->
                                                builder.derivePackageRows(pkg)
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    )
                }

            is PendingLoad.PackageLoad -> {
                // 第一段：EDT 纯推导组件行，立即有内容
                runOnEdt(load.key) {
                    applyLoaded(
                        updateContainer(lastModel, load.chain) { container ->
                            derivePackageIn(container, load.groupTitle, load.node.name)
                        }
                    )
                }
                // 第二段：后台补齐 baseUrl/注释（在途去重）
                val enrichKey = load.key + ":enrich"
                val enrichStarted = nodeLoadsInProgress[enrichKey]
                if (enrichStarted == null || now - enrichStarted >= NODE_LOAD_STALE_MS) {
                    nodeLoadsInProgress[enrichKey] = now
                    schedulePackageEnrich(load)
                }
            }

            is PendingLoad.ComponentLoad -> scheduleComponentLoad(load)
        }
    }

    /** EDT 上完成纯推导回填；[key] 的在途标记随回填结束清除。 */
    private fun runOnEdt(key: String, block: () -> Unit) {
        ApplicationManager.getApplication().invokeLater {
            if (nodeLoadsInProgress[key] != null) {
                nodeLoadsInProgress.remove(key)
            }
            if (!disposed && !project.isDisposed) {
                block()
            }
        }
    }

    /** 回填模型变化；模型确实更新才重渲染。 */
    private fun applyLoaded(updated: LuckyNavigatorModel?) {
        if (updated != null && !disposed && !project.isDisposed) {
            render(updated)
        }
    }

    /** 容器内定位分组与包，把未加载包推导成组件行（幂等，可重复执行）。 */
    private fun derivePackageIn(container: LuckyProjectNode, groupTitle: String, packageName: String): LuckyProjectNode {
        val derived = builder.deriveContainer(container)
        return derived.copy(
            groups = derived.groups.map { group ->
                if (group.title != groupTitle) {
                    return@map group
                }
                val packages = builder.derivePackages(group)
                packages.copy(
                    packages = packages.packages.map {
                        if (it.name == packageName) builder.derivePackageRows(it) else it
                    }
                )
            }
        )
    }

    /**
     * Spring Beans 容器的后台扫描：读 Spring 模型 + 运行期校正。
     *
     * 这是最重的一层，只在用户点开容器时执行一次；结果回填容器并按库
     * 并入外部库 jar 的待推导清单（已加载的 jar 不回收）。
     */
    private fun scheduleBeanScan(load: PendingLoad.Container) {
        val moduleName = load.chain.getOrNull(load.chain.lastIndex - 1) ?: return
        ReadAction.nonBlocking<LuckyNavigatorModelBuilder.SpringBeanScan?> {
            runCatching {
                builder.loadSpringBeanSources(project, moduleName, builder.luckyComponentNames(project))
            }
                .onFailure {
                    if (it is ProcessCanceledException) throw it
                    LOG.warn("Cannot scan the Spring Beans of module $moduleName", it)
                }
                .getOrNull()
        }
            .inSmartMode(project)
            .expireWhen { disposed || project.isDisposed }
            .finishOnUiThread(ModalityState.nonModal()) { scan ->
                clearLoadKey(load.key)
                if (disposed || project.isDisposed) {
                    return@finishOnUiThread
                }
                if (scan == null) {
                    // dumb 模式打断：索引就绪后按当前树里的展开态重试
                    DumbService.getInstance(project).runWhenSmart {
                        if (!disposed) {
                            loadExpandedPendingNodes()
                        }
                    }
                    return@finishOnUiThread
                }
                applyBeanScan(load, scan)
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun clearLoadKey(key: String) {
        if (nodeLoadsInProgress.containsKey(key)) {
            nodeLoadsInProgress.remove(key)
        }
    }

    private fun renderIfChanged(model: LuckyNavigatorModel) {
        if (disposed || project.isDisposed) {
            return
        }
        if (model !== lastModel) {
            render(model)
        }
    }

    /** 扫描结果回填：容器推导成包/组件行，框架 Bean 来源并入外部库 jar。 */
    private fun applyBeanScan(
        load: PendingLoad.Container,
        scan: LuckyNavigatorModelBuilder.SpringBeanScan
    ) {
        val derived = updateContainer(lastModel, load.chain) { container ->
            val filled = container.copy(pending = scan.moduleSources)
            if (scan.moduleSources.isEmpty()) {
                // 扫描确认没有源码 Bean：标记为已加载空容器，渲染时整体隐藏
                filled.copy(unloaded = false, groups = emptyList())
            } else {
                builder.deriveContainer(filled)
            }
        } ?: lastModel
        if (scan.frameworkJars.isEmpty()) {
            renderIfChanged(derived)
            return
        }
        var jarChanged = false
        val projects = derived.projects.map { node ->
            if (node.kind != LuckyProjectKind.LIBRARY) {
                return@map node
            }
            var children = node.children
            for ((jarName, sources) in scan.frameworkJars) {
                val existing = children.indexOfFirst { it.name == jarName && it.kind == LuckyProjectKind.JAR }
                if (existing >= 0) {
                    val jar = children[existing]
                    if (jar.pending.isEmpty() && !jar.unloaded && jar.groups.isNotEmpty()) {
                        // 已加载出内容的 jar 不回收重建，仅追加计数会失真，跳过
                        continue
                    }
                    val updated = jar.copy(pending = jar.pending + sources, unloaded = true)
                    children = children.toMutableList().also { it[existing] = updated }
                } else {
                    children = children + LuckyProjectNode(
                        jarName, emptyList(), LuckyProjectKind.JAR, emptyList(), sources, unloaded = true
                    )
                }
                jarChanged = true
            }
            if (children === node.children) node else node.copy(children = children)
        }
        if (jarChanged) {
            render(LuckyNavigatorModel(projects))
        } else {
            renderIfChanged(derived)
        }
    }

    /** 后台补齐包内组件行的类级信息（baseUrl、注释）。 */
    private fun schedulePackageEnrich(load: PendingLoad.PackageLoad) {
        val pkg = load.node
        ReadAction.nonBlocking<LuckyPackageNode> {
            runCatching { builder.loadPackageRows(project, pkg) }
                .onFailure {
                    if (it is ProcessCanceledException) throw it
                    LOG.warn("Cannot build the Lucky package rows ${pkg.name}", it)
                }
                .getOrDefault(pkg)
        }
            .inSmartMode(project)
            .expireWhen { disposed || project.isDisposed }
            .finishOnUiThread(ModalityState.nonModal()) { enriched ->
                clearLoadKey(load.key + ":enrich")
                if (disposed || project.isDisposed || enriched === pkg) {
                    return@finishOnUiThread
                }
                applyLoaded(
                    updateContainer(lastModel, load.chain) { container ->
                        replacePackage(container, load.groupTitle, pkg.name, enriched)
                    }
                )
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 组件展开：后台补全方法/函数项。 */
    private fun scheduleComponentLoad(load: PendingLoad.ComponentLoad) {
        val component = load.node
        ReadAction.nonBlocking<LuckyComponentNode> {
            runCatching { builder.loadComponentItems(project, component) }
                .onFailure {
                    if (it is ProcessCanceledException) throw it
                    LOG.warn("Cannot build the Lucky component items ${component.qualifiedName}", it)
                }
                .getOrDefault(component)
        }
            .inSmartMode(project)
            .expireWhen { disposed || project.isDisposed }
            .finishOnUiThread(ModalityState.nonModal()) { loaded ->
                clearLoadKey(load.key)
                if (disposed || project.isDisposed || loaded === component) {
                    return@finishOnUiThread
                }
                applyLoaded(
                    updateContainer(lastModel, load.chain) { container ->
                        replaceComponent(container, component, loaded)
                    }
                )
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 在容器内按 分组名+包名 替换包节点；沿途未加载层先补推导。 */
    private fun replacePackage(
        container: LuckyProjectNode,
        groupTitle: String,
        packageName: String,
        loaded: LuckyPackageNode
    ): LuckyProjectNode {
        val derived = builder.deriveContainer(container)
        return derived.copy(
            groups = derived.groups.map { group ->
                if (group.title != groupTitle) {
                    return@map group
                }
                val packages = builder.derivePackages(group)
                packages.copy(
                    packages = packages.packages.map {
                        if (it.name == packageName) loaded else it
                    }
                )
            }
        )
    }

    /**
     * 在容器内替换组件行；搜索阶段命中的是纯推导副本，[lastModel] 里
     * 对应层可能尚未物化，先按名称链补推导再替换。
     */
    private fun replaceComponent(
        container: LuckyProjectNode,
        component: LuckyComponentNode,
        loaded: LuckyComponentNode
    ): LuckyProjectNode {
        val derived = builder.deriveContainer(container)
        return derived.copy(
            groups = derived.groups.map { group ->
                val packages = builder.derivePackages(group)
                packages.copy(
                    packages = packages.packages.map { pkg ->
                        val rows = builder.derivePackageRows(pkg)
                        if (rows.components.none { it.qualifiedName == component.qualifiedName && it.beanName == component.beanName }) {
                            return@map rows
                        }
                        rows.copy(
                            components = rows.components.map {
                                if (it.qualifiedName == component.qualifiedName &&
                                    it.beanName == component.beanName
                                ) loaded else it
                            }
                        )
                    }
                )
            }
        )
    }

    /**
     * 按容器名称链（自顶向下）定位并更新模型节点。
     *
     * 更新函数返回 null 表示未命中该分支；命中即返回重建后的整树模型。
     */
    private fun updateContainer(
        model: LuckyNavigatorModel,
        chain: List<String>,
        update: (LuckyProjectNode) -> LuckyProjectNode?
    ): LuckyNavigatorModel? {
        if (chain.isEmpty()) {
            return null
        }
        fun visit(node: LuckyProjectNode, index: Int): LuckyProjectNode? {
            if (node.name != chain[index]) {
                return null
            }
            if (index == chain.lastIndex) {
                return update(node)
            }
            var changed = false
            val children = node.children.map { child ->
                visit(child, index + 1)?.also { changed = true } ?: child
            }
            return if (changed) node.copy(children = children) else null
        }
        var replaced = false
        val projects = model.projects.map { node ->
            visit(node, 0)?.also { replaced = true } ?: node
        }
        return if (replaced) LuckyNavigatorModel(projects) else null
    }

    /** 扫描树中已展开的未加载节点：展开恢复、键盘展开等路径不触发展开事件。 */
    private fun loadExpandedPendingNodes() {
        for (row in 0 until tree.rowCount) {
            val path = tree.getPathForRow(row) ?: continue
            if (tree.isExpanded(path)) {
                pendingNodeAt(path)?.let(::scheduleLazyLoad)
            }
        }
    }

    /**
     * 搜索第二段：为当前命中结果调度深层加载。
     *
     * 第一段（纯推导）已让类名/包名/分组命中即时可见；方法名、HTTP 路径
     * 与注释要读 PSI 才能参与过滤，这里对过滤结果里的未加载组件行与
     * 未扫描 Bean 容器排队后台加载，每完成一批追加命中重渲染。
     * 组件行数量设上限，避免宽查询把整项目扫穿。
     */
    private fun scheduleSearchDeepLoad(visible: LuckyNavigatorModel) {
        val loads = ArrayList<PendingLoad>()
        fun walkContainer(node: LuckyProjectNode, chain: List<String>) {
            val here = chain + node.name
            if (node.kind == LuckyProjectKind.SPRING_BEANS &&
                node.unloaded && node.pending.isEmpty() && node.groups.isEmpty()
            ) {
                loads += PendingLoad.Container(here, node)
            }
            node.children.forEach { walkContainer(it, here) }
        }
        fun walkComponent(node: LuckyProjectNode, chain: List<String>) {
            val here = chain + node.name
            if (node.kind == LuckyProjectKind.SPRING_BEANS &&
                node.unloaded && node.pending.isEmpty() && node.groups.isEmpty()
            ) {
                loads += PendingLoad.Container(here, node)
            }
            node.groups.forEach { group ->
                group.packages.forEach { pkg ->
                    pkg.components.forEach { component ->
                        if (component.unloaded && loads.size < MAX_SEARCH_DEEP_LOAD) {
                            loads += PendingLoad.ComponentLoad(here, component)
                        }
                    }
                }
            }
            node.children.forEach { walkComponent(it, here) }
        }
        visible.projects.forEach { walkContainer(it, emptyList()) }
        visible.projects.forEach { walkComponent(it, emptyList()) }
        loads.forEach {
            if (!nodeLoadsInProgress.containsKey(it.key)) {
                scheduleLazyLoad(it)
            }
        }
    }

    /** 按 模块/外部库/jar → 分组 → 包 → 组件 → 方法 递归构建树节点。 */
    private fun addProjects(model: LuckyNavigatorModel) {
        for (projectNode in model.projects) {
            addContainer(projectNode, root)
        }
    }

    private fun addContainer(container: LuckyProjectNode, parent: DefaultMutableTreeNode) {
        // 探针为真但扫描后没有 Bean 的容器不再展示（懒加载骨架的假阳性兜底）
        if (container.kind == LuckyProjectKind.SPRING_BEANS &&
            !container.unloaded && container.pending.isEmpty() && container.groups.isEmpty()
        ) {
            return
        }
        val containerTreeNode = DefaultMutableTreeNode(NodeData.Project(container))
        // 子模块/子库在前；Spring Beans 容器按分组顺序插到 config 分组之后
        // （即首个优先级高于 config 的分组之前；没有更靠后的分组时排在分组末尾）
        val beanContainers = container.children.filter { it.kind == LuckyProjectKind.SPRING_BEANS }
        for (child in container.children) {
            if (child.kind != LuckyProjectKind.SPRING_BEANS) {
                addContainer(child, containerTreeNode)
            }
        }
        var beansInserted = false
        for (group in container.groups) {
            if (!beansInserted && beanContainers.isNotEmpty() &&
                group.priority > LuckyGroupKind.CONFIG.priority
            ) {
                beanContainers.forEach { addContainer(it, containerTreeNode) }
                beansInserted = true
            }
            // Spring Beans 容器不再渲染中间的 spring 分组层，包直接挂在容器下；
            // 模型里分组仍然存在，搜索过滤与框架 Bean（jar 内）不受影响
            val groupTreeNode =
                if (container.kind == LuckyProjectKind.SPRING_BEANS) {
                    containerTreeNode
                } else {
                    DefaultMutableTreeNode(NodeData.Group(container.name, group))
                }
            when {
                // 关闭包名：组件直接挂在分组下，不插入包节点
                !showPackageNames ->
                    group.packages.forEach { addComponents(container.name, it.components, groupTreeNode) }
                // 树结构：按 `.` 把包名拆段、共享前缀合并成层级节点
                packageNamesTreeMode ->
                    addPackageTree(container.name, group.title, group.packages, groupTreeNode)
                // 平铺展开：每个完整包名单独一行
                else ->
                    for (pkg in group.packages) {
                        val packageTreeNode =
                            DefaultMutableTreeNode(NodeData.Package(container.name, group.title, pkg))
                        addComponents(container.name, pkg.components, packageTreeNode)
                        // 未加载的包放占位行，展开即可触发本层加载
                        if (pkg.unloaded) {
                            packageTreeNode.add(DefaultMutableTreeNode(NodeData.Message("Loading…")))
                        }
                        groupTreeNode.add(packageTreeNode)
                    }
            }
            // 未推导的分组：占位行提供展开箭头，展开时推导包层级
            if (group.unloaded && groupTreeNode !== containerTreeNode) {
                groupTreeNode.add(DefaultMutableTreeNode(NodeData.Message("Loading…")))
            }
            if (groupTreeNode !== containerTreeNode) {
                containerTreeNode.add(groupTreeNode)
            }
        }
        // 分组里没找到插入点时容器排在分组末尾
        if (!beansInserted) {
            beanContainers.forEach { addContainer(it, containerTreeNode) }
        }
        // 未加载的容器放一个占位行：没有子节点就不会出现展开箭头，
        // 用户无从触发懒加载；加载完成后重建时占位自然消失
        if (needsContainerLoad(container)) {
            containerTreeNode.add(DefaultMutableTreeNode(NodeData.Message("Loading…")))
        }
        parent.add(containerTreeNode)
    }

    /** 添加组件及其方法/函数项，供「展示包名」开关决定挂在包节点还是分组节点下。 */
    private fun addComponents(
        containerName: String,
        components: List<LuckyComponentNode>,
        parent: DefaultMutableTreeNode
    ) {
        for (component in components) {
            val componentTreeNode =
                DefaultMutableTreeNode(NodeData.Component(containerName, component))
            for (item in component.items) {
                componentTreeNode.add(DefaultMutableTreeNode(NodeData.Item(item)))
            }
            // 未加载条目的组件行：占位提供展开箭头，展开时补全方法/函数项
            if (component.unloaded) {
                componentTreeNode.add(DefaultMutableTreeNode(NodeData.Message("Loading…")))
            }
            parent.add(componentTreeNode)
        }
    }

    /** 导航树是否展示包名：关闭后不渲染包节点，也不展示包名副标题。 */
    private val showPackageNames: Boolean
        get() = LuckyHttpClientSettings.getInstance().isShowPackageNames

    /** 仅在开启包名展示时生效：以树结构按段组织包名，而非平铺展开。 */
    private val packageNamesTreeMode: Boolean
        get() = showPackageNames &&
            LuckyHttpClientSettings.getInstance().packageNamesMode == LuckyPackageNamesMode.TREE

    /**
     * 以树结构组织分组下的包：按 `.` 把完整包名拆成段，共享前缀的包合并到
     * 同一父节点下（类似 IDEA Project 视图）。每段一个节点，最末段承载该包
     * 的组件；若某包同时是另一包的前缀，则其组件与子段并列挂在同一节点下。
     */
    private fun addPackageTree(
        project: String,
        groupTitle: String,
        packages: List<LuckyPackageNode>,
        parent: DefaultMutableTreeNode
    ) {
        val rootTrie = PkgTrieNode("", "")
        for (pkg in packages) {
            var cur = rootTrie
            var acc = ""
            for (seg in pkg.name.split('.')) {
                acc = if (acc.isEmpty()) seg else "$acc.$seg"
                cur = cur.children.getOrPut(seg) { PkgTrieNode(seg, acc) }
            }
            cur.pkg = pkg
        }
        // 先自底向上把每个包段的组件总数算好挂到节点上，再渲染：
        // 否则 buildPackageSegNode 会对合并链的每层子树重复递归统计（O(n·depth)）。
        rootTrie.children.values.forEach { computeTotalCount(it) }
        rootTrie.children.values.forEach { parent.add(buildPackageSegNode(project, groupTitle, it)) }
    }

    /**
     * 递归把前缀树节点转成导航树节点：子包段在前，本段自身的组件在后。
     *
     * 对齐 IDEA「Compact Middle Packages」：当一段自身没有组件且只有唯一子包时，
     * 沿链向下合并成一行点分全名（如 `com.lucklike.auth`），直到遇到分叉、
     * 自身有组件或叶子才停；未发生合并时仍只显示单个段名。
     */
    private fun buildPackageSegNode(
        project: String,
        groupTitle: String,
        node: PkgTrieNode
    ): DefaultMutableTreeNode {
        var tail = node
        var displayName = node.segName
        // 合并条件用组件总数而非行数：懒加载的包还没有组件行，但有来源清单，
        // 不能被视为「无组件」继续向下合并，否则丢失展开入口
        while (tail.pkg == null || (tail.pkg!!.componentCount == 0 && tail.pkg!!.components.isEmpty())) {
            if (tail.children.size != 1) {
                break
            }
            tail = tail.children.values.first()
            displayName = "$displayName.${tail.segName}"
        }
        val treeNode = DefaultMutableTreeNode(
            NodeData.PackageSeg(
                project,
                groupTitle,
                tail.fullPath,
                displayName,
                node.totalCount,
                tail.pkg
            )
        )
        tail.children.values.forEach { treeNode.add(buildPackageSegNode(project, groupTitle, it)) }
        addComponents(project, tail.pkg?.components.orEmpty(), treeNode)
        // 未推导的包段：占位行提供展开箭头
        if (tail.pkg?.unloaded == true) {
            treeNode.add(DefaultMutableTreeNode(NodeData.Message("Loading…")))
        }
        return treeNode
    }

    /**
     * 后序遍历把该包段子树（含自身包）的组件总数写入 [PkgTrieNode.totalCount] 并返回。
     *
     * 一次算完整棵树，替代渲染时逐节点重算，计数与原递归统计完全一致。
     */
    private fun computeTotalCount(node: PkgTrieNode): Int {
        var total = node.pkg?.componentCount ?: 0
        node.children.values.forEach { total += computeTotalCount(it) }
        node.totalCount = total
        return total
    }

    /** 树形包名组织的临时前缀树节点：按段聚合共享前缀的包。 */
    private class PkgTrieNode(val segName: String, val fullPath: String) {
        val children = LinkedHashMap<String, PkgTrieNode>()
        var pkg: LuckyPackageNode? = null
        var totalCount: Int = 0
    }

    private fun showMessage(text: String) {
        root.removeAllChildren()
        root.add(DefaultMutableTreeNode(NodeData.Message(text)))
        treeModel.reload()
    }

    private fun emptyMessage(): String = when {
        !LuckyHttpClientSettings.getInstance().isEnabled ->
            "Lucky is disabled. Enable it in Settings | Tools | Lucky"

        DumbService.isDumb(project) -> "Indexing in progress. The view will refresh automatically…"
        else -> "No Lucky components found in this project"
    }

    /** 当前树中已展开节点的 key；根与消息节点不记录。 */
    private fun collectExpandedKeys(): Set<String> {
        val result = HashSet<String>()
        for (row in 0 until tree.rowCount) {
            val path = tree.getPathForRow(row) ?: continue
            if (!tree.isExpanded(path)) {
                continue
            }
            keyOf(path.lastPathComponent as? DefaultMutableTreeNode)?.let { result += it }
        }
        return result
    }

    private fun restoreExpanded(
        expanded: Set<String>,
        autoExpanded: Set<String>,
        searching: Boolean,
        firstRender: Boolean
    ) {
        var row = 0
        while (row < tree.rowCount) {
            val path = tree.getPathForRow(row) ?: break
            val node = path.lastPathComponent as? DefaultMutableTreeNode
            val key = keyOf(node)
            val shouldExpand = when {
                key == null -> false
                searching -> isExpandedBySearch(node, autoExpanded)
                // 首次渲染全部折叠：只展示顶层项目名，任何下一层内容
                // （分组、spring components、包）都等用户点开再加载
                firstRender -> false
                else -> key in expanded
            }
            if (shouldExpand) {
                tree.expandPath(path)
            }
            row++
        }
    }

    /**
     * 搜索渲染的默认展开：模块/分组/包全部展开；组件只在仍有条件需要
     * 方法满足且存在命中方法时展开，组件自身已覆盖全部条件时保持折叠。
     */
    private fun isExpandedBySearch(node: DefaultMutableTreeNode?, autoExpanded: Set<String>): Boolean =
        when (val data = node?.userObject) {
            is NodeData.Component -> data.node.qualifiedName in autoExpanded
            else -> (node?.childCount ?: 0) > 0
        }

    private fun keyOf(node: DefaultMutableTreeNode?): String? = when (val data = node?.userObject) {
        is NodeData.Project -> "project:${data.node.kind.name}:${data.node.name}"
        is NodeData.Group -> "group:${data.project}/${data.group.title}"
        is NodeData.Package -> "package:${data.project}/${data.groupTitle}/${data.node.name}"
        is NodeData.PackageSeg -> "packageSeg:${data.project}/${data.groupTitle}/${data.fullPath}"
        // 同一实现类可能注册多个 Bean：Bean 节点的展开状态按 类名+Bean 名 记忆
        is NodeData.Component ->
            "component:${data.project}/${data.node.qualifiedName}" +
                data.node.beanName?.let { ":$it" }.orEmpty()
        is NodeData.Item -> "item:${data.node.name}"
        else -> null
    }

    // ---------------------------------------------------------------------------------------------
    // 交互
    // ---------------------------------------------------------------------------------------------

    private fun installMouseHandler() {
        val handler = object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                showNavigatorContextMenu(event)
            }

            override fun mouseReleased(event: MouseEvent) {
                showNavigatorContextMenu(event)
            }

            override fun mouseClicked(event: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(event)) {
                    return
                }
                // 修饰键用于多选行，不触发行内注释/路径/双击激活
                if (event.isControlDown || event.isShiftDown) {
                    return
                }
                // 行尾容器动作优先于节点选中/双击激活
                val containerHit = containerActionAt(event)
                if (containerHit != null) {
                    if (event.clickCount == 1) {
                        performContainerAction(containerHit)
                    }
                    return
                }
                val treePath = rowPathAt(event.point.x, event.point.y)
                val node = treePath?.lastPathComponent as? DefaultMutableTreeNode
                val xInRow = if (treePath != null && node != null) {
                    configureRow(node, treePath, event.point.x)
                } else {
                    null
                }
                val comment = node?.let(::commentOf)
                if (node != null && xInRow != null) {
                    if (renderer.isCommentAt(xInRow)) {
                        // 注释热区没有其它点击语义：每次点击都切换。只响应单击会让
                        // 「点预览折叠后立刻点同一位置的 `#`」被当成双击丢掉事件
                        toggleComment(node)
                        return
                    }
                    if (comment != null && comment.key in collapsedComments && isCommentTailMissingAt(event.point.x, treePath)) {
                        // 折叠后行内容变窄，鼠标常还停在原预览位置（现在的行尾空白）：
                        // 这块区域在当前行内，也视为重新展开注释
                        toggleComment(node)
                        return
                    }
                }
                val segment = xInRow?.let { renderer.segmentAt(it) }
                if (node != null && segment != null && handlePathClick(segment, node, event.clickCount)) {
                    return
                }
                if (event.clickCount == 2) {
                    activate(node?.userObject)
                }
            }
        }
        tree.addMouseListener(handler)
    }

    /**
     * 导航树右键菜单。
     *
     * 模块源码方法与 Spring Bean 方法提供「Debug Method」，点击直接打开调试页
     * （项目内 Bean 直接进所属模块，被多个模块引入的才弹选）；依赖 jar 中的
     * 方法没有模块归属，菜单列出「Debug With」子菜单与候选模块，每个模块前带
     * 容器状态电源图标，点击即用该模块打开调试页。其它行不弹菜单。
     *
     * 菜单统一由平台 [ActionManager] 生成，项间距、图标列与悬停样式与 IDE 原生菜单一致。
     */
    private fun showNavigatorContextMenu(event: MouseEvent): Boolean {
        if (!event.isPopupTrigger) {
            return false
        }
        val path = tree.getPathForLocation(event.x, event.y) ?: return false
        val node = path.lastPathComponent as? DefaultMutableTreeNode ?: return false
        // 组件行：提供跳转源码与整组件收藏入口；其余行没有菜单
        val componentNode = (node.userObject as? NodeData.Component)?.node
        if (componentNode != null) {
            tree.requestFocusInWindow()
            selectContextRow(path)
            val group = DefaultActionGroup()
            group.add(
                platformAction("Jump to Source", AllIcons.General.Locate) {
                    if (componentNode.psiClass.isValid) {
                        navigate(componentNode.psiClass)
                    } else {
                        refresh()
                    }
                }
            )
            appendFavoriteAction(group, selectedFavoriteTargets(), event)
            showTreePopup(group, event)
            return true
        }
        val item = debugItemOf(node) ?: return false
        val method = item.element as? PsiMethod ?: return false
        tree.requestFocusInWindow()
        selectContextRow(path)
        val targets = selectedFavoriteTargets()
        val projectKind = projectNodeFor(path)?.kind
        if (projectKind == LuckyProjectKind.MODULE || projectKind == LuckyProjectKind.SPRING_BEANS) {
            val group = DefaultActionGroup()
            group.add(platformAction(DEBUG_METHOD_TOOLTIP, DEBUG_ICON) { openDebug(item) })
            group.add(
                platformAction("Show Call History", LuckyIcons.History) {
                    showNavigatorMethodHistory(item)
                }
            )
            appendFavoriteAction(group, targets, event)
            showTreePopup(group, event)
            return true
        }
        // 依赖 jar 方法：候选模块需要 read action，后台解析完成后再弹菜单
        populateDebugWithModules(item, event, targets)
        return true
    }

    /** 在鼠标位置弹出导航树菜单，数据上下文用面板根组件（见 [showContainerContextMenu]）。 */
    private fun showTreePopup(group: DefaultActionGroup, event: MouseEvent) {
        if (!event.component.isShowing) {
            return
        }
        val popup = ActionManager.getInstance()
            .createActionPopupMenu(NAVIGATOR_POPUP_PLACE, group)
        popup.setTargetComponent(component)
        popup.component.show(event.component, event.x, event.y)
    }

    /**
     * 右键点击行时更新选区。
     *
     * 点击行已在当前多选集合内时保留选区，让右键收藏应用到全部选中项；
     * 点击未选中行则回到单选该行，与平台树行为保持一致。
     */
    private fun selectContextRow(path: TreePath) {
        if (!tree.selectionModel.isPathSelected(path)) {
            tree.selectionPath = path
        }
    }

    /**
     * 当前选区里可收藏的目标：组件行与接口方法行。
     *
     * 项目/分组/包/函数行等不支持收藏的节点直接忽略，避免多选时因为
     * 夹带不可收藏行导致整批失败。
     */
    private fun selectedFavoriteTargets(): List<FavoriteTarget> {
        val paths = tree.selectionPaths ?: return emptyList()
        val targets = ArrayList<FavoriteTarget>()
        for (path in paths) {
            val node = path.lastPathComponent as? DefaultMutableTreeNode ?: continue
            when (val data = node.userObject) {
                is NodeData.Component -> targets += FavoriteTarget.Component(data.node)
                is NodeData.Item -> {
                    val api = data.node as? LuckyItemNode.Api ?: continue
                    targets += FavoriteTarget.Api(api)
                }
                else -> Unit
            }
        }
        return targets
    }

    /** 右键菜单末尾的收藏入口；平台菜单里用分隔线 + 动作呈现。 */
    private fun appendFavoriteAction(
        group: DefaultActionGroup,
        targets: List<FavoriteTarget>,
        event: MouseEvent
    ) {
        group.add(Separator.getInstance())
        val description = when {
            targets.size > 1 -> "Organize the selected ${targets.size} items into a favorite folder"
            targets.singleOrNull() is FavoriteTarget.Component ->
                "Organize this component into a favorite folder"
            else -> "Organize this API into a favorite folder"
        }
        group.add(
            platformAction(ADD_TO_FAVORITES, LuckyIcons.Favorites, description = description) {
                showAddToFavoritesMenu(targets, event.component, Point(event.x, event.y))
            }
        )
    }

    /**
     * 把选中的组件/接口解析为可持久化收藏项后弹收藏夹选择菜单。
     *
     * 多选时逐项转换并去重；参数类型 `canonicalText` 要解析类型引用（查索引），
     * 启动期索引未就绪时在 EDT 上同步读会卡在索引等待（SlowOperations 报错），
     * 因此先在后台读操作转换，再回到 EDT 弹菜单，锚点沿用本次点击的位置。
     */
    private fun showAddToFavoritesMenu(
        targets: List<FavoriteTarget>,
        anchor: Component,
        point: Point?
    ) {
        if (targets.isEmpty() || disposed || project.isDisposed) {
            return
        }
        ReadAction.nonBlocking<List<LuckyFavoriteItem>> { favoritesOf(targets) }
            .finishOnUiThread(ModalityState.nonModal()) { favorites ->
                if (disposed || project.isDisposed || favorites.isEmpty()) {
                    return@finishOnUiThread
                }
                showFolderChoiceMenu(favorites, anchor, point)
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 把目标节点转换为收藏项；组件行只依赖模型字段，方法行需要声明视角的参数类型。 */
    private fun favoritesOf(targets: List<FavoriteTarget>): List<LuckyFavoriteItem> =
        targets.mapNotNull { target ->
            when (target) {
                is FavoriteTarget.Component -> componentFavoriteOf(target.component)
                is FavoriteTarget.Api -> favoriteOf(target.item)
            }
        }.distinctBy { it.key }

    /**
     * 组件收藏项：整类收藏。
     *
     * 只需类全限定名；展示用的简称与 baseUrl 一并保存，避免收藏页为了
     * 显示而扫描索引。
     */
    private fun componentFavoriteOf(component: LuckyComponentNode): LuckyFavoriteItem? {
        val className = component.qualifiedName.takeIf { it.isNotBlank() } ?: return null
        return LuckyFavoriteItem(
            className = className,
            methodName = "",
            parameterTypes = emptyList(),
            // 打开时按当前项目重新解析模块；这里不做索引查询
            moduleName = null,
            componentTitle = component.title.takeIf { it.isNotBlank() },
            path = component.baseUrl?.text,
            kind = LuckyFavoriteItem.KIND_COMPONENT,
            // Bean 组件收藏记录单例名，与同名 Lucky 组件收藏区分去重键
            beanName = component.beanName,
            addedAt = System.currentTimeMillis()
        )
    }

    /**
     * 调试页方法标签的收藏入口。
     *
     * [DebugTarget] 只保存类名、方法名与擦除参数类型；收藏需要声明视角的
     * 规范参数类型才能精确反查，因此在后台读取 PSI 方法后再复用导航树的
     * 收藏夹选择菜单。目标对应的类无法解析时不做处理（标签本身可能已失效）。
     */
    private fun showAddToFavoritesMenuForTarget(target: DebugTarget) {
        if (disposed || project.isDisposed) {
            return
        }
        ReadAction.nonBlocking<LuckyFavoriteItem?> {
            val method = findDebugMethod(target) ?: return@nonBlocking null
            if (!method.isValid) {
                return@nonBlocking null
            }
            LuckyFavoriteItem(
                className = target.className,
                methodName = method.name,
                parameterTypes = method.parameterList.parameters.map { it.type.canonicalText },
                // 与导航树一致：打开调试时按当前项目重新解析模块
                moduleName = null,
                componentTitle = target.className.substringAfterLast('.').ifEmpty { target.className },
                httpMethod = target.httpMethod,
                path = target.requestPath,
                signature = target.signature,
                // bean 模式的调试页收藏后仍按容器单例打开
                beanName = target.beanName,
                addedAt = System.currentTimeMillis()
            )
        }.finishOnUiThread(ModalityState.nonModal()) { favorite ->
            if (disposed || project.isDisposed || favorite == null) {
                return@finishOnUiThread
            }
            val anchor = debugPageTabs.component
            showFolderChoiceMenu(listOf(favorite), anchor, pointerPoint(anchor))
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 收藏夹选择菜单；[point] 为空时显示在锚点中心。
     *
     * 支持一次收藏多个目标：只要收藏夹里还有未收藏的条目就可选，全部已存在
     * 时置灰；末尾「New Folder...」新建收藏夹后把整批目标写进去。
     */
    private fun showFolderChoiceMenu(
        favorites: List<LuckyFavoriteItem>,
        anchor: Component,
        point: Point?
    ) {
        val service = LuckyFavoritesService.getInstance(project)
        // 收藏夹选择使用平台 ActionPopupMenu：勾选列、快捷键列、悬停样式与 IDE 原生菜单一致
        val group = DefaultActionGroup()
        // 嵌套收藏夹用级联子菜单展示；所有目标都已经在某收藏夹中时该项置灰
        val folders = service.folders()
        if (folders.isEmpty()) {
            group.add(platformAction("No favorite folders yet", enabled = false) {})
        } else {
            addFolderChooser(
                parent = group,
                folders = folders,
                selectable = { folder ->
                    favorites.any { favorite -> folder.items.none { it.key == favorite.key } }
                },
                onChosen = { folder -> addFavoritesToFolder(service, folder.id, favorites) }
            )
        }
        group.add(Separator.getInstance())
        group.add(
            platformAction("New Folder...", icon = AllIcons.General.Add) {
                val folder = createFavoriteFolder(service) ?: return@platformAction
                addFavoritesToFolder(service, folder.id, favorites)
            }
        )
        if (!anchor.isShowing) {
            return
        }
        val menu = ActionManager.getInstance()
            .createActionPopupMenu(ADD_TO_FAVORITES_POPUP_PLACE, group)
            .component
        if (point == null) {
            menu.show(anchor, anchor.width / 2, anchor.height / 2)
        } else {
            menu.show(anchor, point.x, point.y)
        }
    }

    /** 鼠标相对 [anchor] 的位置；指针不可用时返回 null。 */
    private fun pointerPoint(anchor: Component): Point? {
        val pointer = MouseInfo.getPointerInfo()?.location ?: return null
        return Point(pointer).also { SwingUtilities.convertPointFromScreen(it, anchor) }
    }

    /**
     * 把收藏项写入收藏夹并弹出成功通知。
     *
     * 不再切到收藏页定位：收藏是导航过程中的辅助操作，跳页会打断当前上下文；
     * 收藏页监听服务变化，之后切过去即可看到新收藏。
     */
    private fun addFavoritesToFolder(
        service: LuckyFavoritesService,
        folderId: String,
        favorites: List<LuckyFavoriteItem>
    ) {
        val added = service.addItems(folderId, favorites)
        if (added <= 0) {
            return
        }
        val folderName = service.folder(folderId)?.name ?: return
        notifyFavoritesAdded(folderName, favorites, added)
    }

    /** 右下角气泡告知收藏成功；多选时汇总新增数量与被跳过的重复项。 */
    private fun notifyFavoritesAdded(
        folderName: String,
        favorites: List<LuckyFavoriteItem>,
        added: Int
    ) {
        val skipped = favorites.size - added
        val message = when {
            favorites.size == 1 -> "Added \"${favoriteLabel(favorites.single())}\" to \"$folderName\""
            skipped > 0 ->
                "Added $added ${itemCountLabel(added)} to \"$folderName\" ($skipped already in folder)"
            else -> "Added $added ${itemCountLabel(added)} to \"$folderName\""
        }
        NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP_ID)
            .createNotification("Added to Favorites", message, NotificationType.INFORMATION)
            .notify(project)
    }

    /** 通知中展示的收藏项名称：接口优先展示 HTTP 方法与路径，组件展示类简称。 */
    private fun favoriteLabel(favorite: LuckyFavoriteItem): String {
        if (favorite.isComponent) {
            return favorite.componentTitle?.takeIf { it.isNotBlank() }
                ?: favorite.className.substringAfterLast('.')
        }
        val request = listOfNotNull(favorite.httpMethod, favorite.path)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (request.isNotBlank()) {
            return request
        }
        return favorite.signature?.takeIf { it.isNotBlank() }
            ?: "${favorite.className.substringAfterLast('.')}#${favorite.methodName}"
    }

    private fun itemCountLabel(count: Int): String = if (count == 1) "item" else "items"

    /** 新建收藏夹；取消输入或名称为空时返回 null。 */
    private fun createFavoriteFolder(service: LuckyFavoritesService): LuckyFavoriteFolder? {
        val value = Messages.showInputDialog(
            project,
            "Folder name:",
            "New Favorite Folder",
            Messages.getQuestionIcon()
        ) ?: return null
        return service.createFolder(value)
    }

    /**
     * 把导航树中的接口方法转成可持久化的收藏引用。
     *
     * 参数类型取声明视角的规范文本，与 [resolveFavoriteMethod] 反查时使用同一
     * 口径；继承方法保存的是声明方法自身的参数类型，保证重载可以精确匹配。
     */
    private fun favoriteOf(item: LuckyItemNode.Api): LuckyFavoriteItem? {
        val method = item.element as? PsiMethod ?: return null
        if (!method.isValid) {
            return null
        }
        val owner = item.ownerClass?.takeIf { it.isValid } ?: method.containingClass ?: return null
        val className = owner.qualifiedName ?: return null
        return LuckyFavoriteItem(
            className = className,
            methodName = method.name,
            parameterTypes = method.parameterList.parameters.map { it.type.canonicalText },
            // 打开调试时按当前项目重新解析模块；这里不做索引查询，避免 EDT 慢操作
            moduleName = null,
            componentTitle = owner.name ?: className,
            httpMethod = item.httpMethod,
            path = item.subtitle,
            signature = item.signature,
            // Spring Beans 分组的方法行按容器单例收藏，打开时不丢 bean 模式
            beanName = item.beanName,
            addedAt = System.currentTimeMillis()
        )
    }

    /** 收藏页双击接口：反查 PSI 后打开调试页；组件收藏改为跳转源码。 */
    private fun openFavoriteItem(favorite: LuckyFavoriteItem) {
        if (favorite.isComponent) {
            jumpToFavoriteSource(favorite)
            return
        }
        resolveFavoriteMethod(favorite) { method, owner ->
            openDebugMethod(method, ownerClass = owner, beanName = favorite.beanName)
        }
    }

    /** 收藏页 Jump to Source：反查 PSI 后复用导航跳转逻辑。 */
    private fun jumpToFavoriteSource(favorite: LuckyFavoriteItem) {
        if (favorite.isComponent) {
            resolveFavoriteClass(favorite) { psiClass -> navigate(psiClass) }
            return
        }
        resolveFavoriteMethod(favorite) { method, _ -> navigate(method) }
    }

    /** 反查组件收藏对应的 PSI 类；找不到时提示组件可能已被重命名或删除。 */
    private fun resolveFavoriteClass(favorite: LuckyFavoriteItem, action: (PsiClass) -> Unit) {
        ReadAction.nonBlocking<PsiClass?> {
            JavaPsiFacade.getInstance(project)
                .findClass(favorite.className, GlobalSearchScope.allScope(project))
        }.finishOnUiThread(ModalityState.nonModal()) { psiClass ->
            if (disposed || project.isDisposed) {
                return@finishOnUiThread
            }
            if (psiClass == null) {
                Messages.showWarningDialog(
                    project,
                    "Cannot find ${favorite.className}. " +
                        "The component may have been renamed or removed.",
                    "Favorite Unavailable"
                )
                return@finishOnUiThread
            }
            if (psiClass.isValid) {
                action(psiClass)
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 反查收藏项对应的 PSI 方法。
     *
     * 先按类全限定名找类，再按方法名与参数规范类型精确匹配；旧记录或泛型
     * 擦除导致类型文本不一致时，退化为参数个数匹配。找不到时提示方法可能
     * 已被重命名或删除。
     */
    private fun resolveFavoriteMethod(
        favorite: LuckyFavoriteItem,
        action: (PsiMethod, PsiClass?) -> Unit
    ) {
        ReadAction.nonBlocking<Pair<PsiMethod, PsiClass?>?> {
            val psiClass = JavaPsiFacade.getInstance(project)
                .findClass(favorite.className, GlobalSearchScope.allScope(project))
                ?: return@nonBlocking null
            val candidates = psiClass.findMethodsByName(favorite.methodName, true)
            val exact = candidates.firstOrNull { method ->
                val parameters = method.parameterList.parameters
                parameters.size == favorite.parameterTypes.size &&
                    parameters.zip(favorite.parameterTypes).all { (parameter, type) ->
                        parameter.type.canonicalText == type
                    }
            }
            val method = exact
                ?: candidates.singleOrNull()
                ?: candidates.firstOrNull {
                    it.parameterList.parametersCount == favorite.parameterTypes.size
                }
                ?: return@nonBlocking null
            method to psiClass
        }.finishOnUiThread(ModalityState.nonModal()) { resolved ->
            if (disposed || project.isDisposed) {
                return@finishOnUiThread
            }
            if (resolved == null) {
                Messages.showWarningDialog(
                    project,
                    "Cannot find ${favorite.className}#${favorite.methodName}. " +
                        "The method may have been renamed or removed.",
                    "Favorite Unavailable"
                )
                return@finishOnUiThread
            }
            val (method, owner) = resolved
            if (method.isValid) {
                action(method, owner)
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 方法节点最近的项目节点；用于区分模块源码与依赖 jar。 */
    private fun projectNodeFor(path: TreePath): LuckyProjectNode? {
        var current: TreePath? = path.parentPath
        while (current != null) {
            val data = (current.lastPathComponent as? DefaultMutableTreeNode)?.userObject
            if (data is NodeData.Project) {
                return data.node
            }
            current = current.parentPath
        }
        return null
    }

    /**
     * 「Debug With」子菜单的右键代次。
     *
     * 候选模块要后台解析，菜单只能在回调里弹出；连续右键时只保留最后一次，
     * 避免旧结果迟到后再叠出一个菜单。
     */
    private var moduleMenuGeneration = 0

    /** 后台解析候选模块后再弹菜单；解析需要 read action，不能同步在菜单构建时做。 */
    private fun populateDebugWithModules(
        item: LuckyItemNode.Api,
        event: MouseEvent,
        favoriteTargets: List<FavoriteTarget>
    ) {
        val method = item.element as? PsiMethod ?: return
        // 继承方法按展示它的组件类反查依赖，代理对象也按组件类创建
        val owner = item.ownerClass?.takeIf { it.isValid } ?: method.containingClass
        val generation = ++moduleMenuGeneration
        ReadAction.nonBlocking<List<String>> {
            owner?.let { LibraryModuleResolver.resolve(it) }.orEmpty().map { it.name }
        }.finishOnUiThread(ModalityState.nonModal()) { moduleNames ->
            if (disposed || project.isDisposed || generation != moduleMenuGeneration) {
                return@finishOnUiThread
            }
            val group = DefaultActionGroup()
            addModuleActions(
                group,
                method,
                moduleNames,
                prefill = null,
                ownerClass = owner,
                beanName = item.beanName
            )
            group.add(
                platformAction("Show Call History", LuckyIcons.History) {
                    showNavigatorMethodHistory(item)
                }
            )
            appendFavoriteAction(group, favoriteTargets, event)
            showTreePopup(group, event)
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 依赖 jar 方法的模块入口：候选模块收进「Debug With」子菜单，悬停向右展开
     * 独立卡片，与 Show Call History、Add to Favorites 等顶层项分层。
     * 每个模块项带状态的电源图标 + 模块名，点击直接用该模块打开调试页。
     */
    private fun addModuleActions(
        group: DefaultActionGroup,
        method: PsiMethod,
        moduleNames: List<String>,
        prefill: DebugCallRecord?,
        ownerClass: PsiClass?,
        beanName: String? = null
    ) {
        if (moduleNames.isEmpty()) {
            // 没有任何候选模块：给出禁用标题与提示，不再套子菜单
            group.add(platformAction(DEBUG_WITH_LABEL, DEBUG_ICON, enabled = false) {})
            group.add(platformAction(NO_DEBUG_MODULE, enabled = false) {})
            return
        }
        val submenu = DefaultActionGroup().apply {
            templatePresentation.text = DEBUG_WITH_LABEL
            templatePresentation.icon = DEBUG_ICON
            isPopup = true
        }
        for (name in moduleNames) {
            // 已连接调试会话的容器在模块名后标注，图标也换成绿色小虫子，与容器栏保持一致
            val debug = containerDebugOf(name)
            val label = if (debug) "$name (Debug)" else name
            submenu.add(
                platformAction(
                    label,
                    ContainerPowerIcon(containerStateOf(name), debug),
                    description = "Debug ${method.name} with module $name"
                ) {
                    openLibraryMethod(method, name, prefill, ownerClass, beanName)
                }
            )
        }
        group.add(submenu)
    }

    /** gutter 与调用历史入口：在鼠标位置弹出与右键一致的模块菜单。 */
    private fun showModuleMenu(request: DebugOpenRequest.ModuleChoice) {
        if (disposed || project.isDisposed || !request.method.isValid) {
            return
        }
        val group = DefaultActionGroup()
        // 与导航树右键共用代次：让可能还在后台解析的旧菜单不再叠在上面
        moduleMenuGeneration++
        addModuleActions(
            group,
            request.method,
            request.moduleNames,
            request.prefill,
            request.ownerClass,
            request.beanName
        )
        val pointer = MouseInfo.getPointerInfo()?.location ?: return
        // 平台弹窗要求 owner 非空且正在显示；gutter 点击后焦点可能落回工具窗，
        // 依次回退到面板与 IDE 主窗口，避免弹不出菜单
        val owner = WindowManager.getInstance().getFocusedComponent(project)?.takeIf { it.isShowing }
            ?: component.takeIf { it.isShowing }
            ?: WindowManager.getInstance().getIdeFrame(project)?.component?.takeIf { it.isShowing }
            ?: return
        val popup = ActionManager.getInstance()
            .createActionPopupMenu(RUN_WITH_POPUP_PLACE, group)
        popup.setTargetComponent(component)
        // 菜单.show 的坐标相对 invoker，屏幕坐标需要先换算
        val local = Point(pointer)
        SwingUtilities.convertPointFromScreen(local, owner)
        popup.component.show(owner, local.x, local.y)
    }

    /** 用用户选中的模块打开依赖 jar 方法的调试页。 */
    private fun openLibraryMethod(
        method: PsiMethod,
        moduleName: String,
        prefill: DebugCallRecord?,
        ownerClass: PsiClass?,
        beanName: String? = null
    ) {
        if (disposed || project.isDisposed || !method.isValid) {
            return
        }
        val model = lastModel
        beginDebugOpen()
        ReadAction.nonBlocking<DebugPanelRequest?> {
            val module = ModuleManager.getInstance(project).findModuleByName(moduleName)
                ?: return@nonBlocking null
            if (disposed || project.isDisposed || !method.isValid) {
                null
            } else {
                buildPanelRequest(module, method, ownerClass, model, prefill, beanName)
            }
        }.finishOnUiThread(ModalityState.nonModal()) { panelRequest ->
            try {
                if (panelRequest != null && !disposed && !project.isDisposed) {
                    showDebugPanel(panelRequest.target, panelRequest.siblings, panelRequest.prefill)
                }
            } finally {
                endDebugOpen()
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 树本体：行尾的容器动作图标画在树组件上，才能与项目行最右侧对齐。 */
    private inner class NavigatorTree(model: TreeModel) : JTree(model) {

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            paintRowActions(g)
        }

        /** 鼠标悬停在行尾容器动作图标上时展示提示，其余位置沿用行提示。 */
        override fun getToolTipText(event: MouseEvent): String? =
            containerActionAt(event)?.action?.tooltip
                ?: super.getToolTipText(event)
    }

    /** 行尾动作图标的点击结果。 */
    private data class ContainerActionHit(val moduleName: String, val action: ContainerAction)

    /** 容器状态/日志变化后合并重绘；监听回调可能来自后台线程。 */
    private fun scheduleContainerRepaint() {
        if (disposed || !containerRepaintPending.compareAndSet(false, true)) {
            return
        }
        ApplicationManager.getApplication().invokeLater({
            containerRepaintPending.set(false)
            if (!disposed) {
                tree.repaint()
                ensureSpinnerRunning()
                ensureBadgeAnimation()
                updateContainerBar()
            }
        }, ModalityState.nonModal())
    }

    /** 模块当前的容器状态；从未创建过容器时返回 null（按未启动展示）。 */
    private fun containerStateOf(moduleName: String): DebugContainerService.State? {
        val module = ModuleManager.getInstance(project).findModuleByName(moduleName) ?: return null
        return containerService.snapshot(module)?.state
    }

    // ---------------------------------------------------------------------------------------------
    // 容器栏
    // ---------------------------------------------------------------------------------------------

    /**
     * 后台探测所有可运行容器。
     *
     * 扫描注解索引必须离开 EDT；索引未就绪时探测返回 null，登记智能模式
     * 结束后重试，不能把「索引没建好」误当成「没有可运行容器」。
     */
    private fun discoverContainers() {
        if (disposed || project.isDisposed) {
            return
        }
        ReadAction.nonBlocking<List<DiscoveredContainer>?> {
            DebugContainerDiscovery.discover(project)
        }.finishOnUiThread(ModalityState.nonModal()) { containers ->
            if (disposed || project.isDisposed) {
                return@finishOnUiThread
            }
            if (containers == null) {
                DumbService.getInstance(project).runWhenSmart {
                    if (!disposed) {
                        discoverContainers()
                    }
                }
                return@finishOnUiThread
            }
            discoveredContainers = containers
            rebuildContainerBar()
            // 行尾播放键按可启动清单绘制，探测结果回来后要重画一次
            tree.repaint()
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 重建容器栏条目。
     *
     * 条目来自两部分：后台发现的「可运行容器」与已经创建过容器的模块——
     * 运行过的容器即使主类暂时探测不到也保留条目，方便停止或重启。
     * 条目集合不变时不重建，避免容器日志通知触发组件重建。
     */
    private fun rebuildContainerBar() {
        if (disposed) {
            return
        }
        val statuses = containerService.statuses().associateBy { it.moduleName }
        val names = LinkedHashSet<String>()
        discoveredContainers.forEach { names += it.moduleName }
        statuses.keys.sortedWith(String.CASE_INSENSITIVE_ORDER).forEach { names += it }
        if (containerChips.keys.toList() == names.toList()) {
            updateContainerBar()
            return
        }
        containerChips.values.forEach { it.dispose() }
        containerBarContent.removeAll()
        containerChips.clear()
        for (name in names) {
            val chip = ContainerChip(name)
            containerChips[name] = chip
            // 卡片名即模块名：切换当前容器用 CardLayout.show，不重建组件
            containerBarContent.add(chip, name)
        }
        // 卡片全部重建，可见卡片由随后的 updateContainerSelection 重新定位
        currentContainerModule = null
        val visible = names.isNotEmpty()
        if (containerBar.isVisible != visible) {
            containerBar.isVisible = visible
            containerBar.revalidate()
            containerBar.repaint()
        }
        containerBarContent.revalidate()
        containerBarContent.repaint()
        updateContainerBar()
    }

    /** 按最新状态更新容器栏条目；容器日志每追加一行都会走到这里。 */
    private fun updateContainerBar() {
        if (disposed) {
            return
        }
        val statuses = containerService.statuses().associateBy { it.moduleName }
        val discovered = discoveredContainers.associateBy { it.moduleName }
        if (statuses.keys.any { it !in containerChips } || discovered.keys.any { it !in containerChips }) {
            rebuildContainerBar()
            return
        }
        for ((name, chip) in containerChips) {
            chip.update(statuses[name], discovered[name]?.mainClass)
        }
        updateContainerSelection()
    }

    /**
     * 同步容器条目的选中态。
     *
     * 选中项跟随当前调试页的目标方法：当前执行的方法属于哪个模块，
     * 哪个模块的条目就使用选中背景框；容器日志页、没有调试页（包括最后一个
     * 标签已关闭但平台未回调选中变化）时全部恢复默认。
     */
    private fun updateContainerSelection() {
        if (disposed) {
            return
        }
        // 标签栏为空时不能沿用平台的选中索引，否则会残留上一个模块的选中态
        val selectedInfo = debugPageTabs.selectedInfo
        val selectedModule = if (debugTabs.isEmpty() || selectedInfo == null) {
            null
        } else {
            debugTabOf(selectedInfo)?.target?.moduleName
        }
        for ((name, chip) in containerChips) {
            chip.setSelected(name == selectedModule)
        }
        // 下拉形态：栏位只展示当前容器。优先跟随调试页模块，其次保留上次
        // 手动选择的容器，都没有时回退第一个
        val current = selectedModule?.takeIf { it in containerChips }
            ?: currentContainerModule?.takeIf { it in containerChips }
            ?: containerChips.keys.firstOrNull()
        if (current != null && current != currentContainerModule) {
            currentContainerModule = current
            containerBarLayout.show(containerBarContent, current)
        }
    }

    /**
     * 容器下拉列表：每个容器一行，行内嵌电源键（左键启动/停止、右键菜单）
     * 与按状态内联的动作图标；左键点击行的其余区域把该容器切为栏位当前
     * 容器并收起。GridBag 单列布局：行高固定、名称靠左、图标靠右，
     * 不会被弹窗拉伸出行间大间隙。
     */
    private fun showContainerPopup(anchor: JComponent) {
        if (disposed || containerChips.isEmpty()) {
            return
        }
        val statuses = containerService.statuses().associateBy { it.moduleName }
        val content = JPanel(GridBagLayout())
        content.border = JBUI.Borders.empty(2)
        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(content, content)
            .setRequestFocus(true)
            .createPopup()
        // 弹窗关闭时停掉行内电源键的呼吸动画，避免定时器继续持有按钮
        val popupPowers = ArrayList<PowerButton>()
        popup.addListener(object : JBPopupListener {
            override fun onClosed(event: LightweightWindowEvent) {
                popupPowers.forEach { it.stopAnimation() }
            }
        })
        var rowY = 0
        for (name in containerChips.keys) {
            val status = statuses[name]
            val left = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                isOpaque = false
            }
            val power = PowerButton(name)
            power.update(status?.state, status?.debugActive == true)
            popupPowers += power
            left.add(power)
            left.add(Box.createHorizontalStrut(JBUI.scale(CONTAINER_ICON_GAP)))
            left.add(JLabel(name))
            val right = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                isOpaque = false
            }
            // 右键菜单动作直接展示：按容器状态把可用动作内联到行右侧，点击后收起列表
            for (action in containerContextMenuActions(status?.state, status?.debugActive == true)) {
                right.add(popupActionButton(iconOf(action), action.tooltip) {
                    popup.cancel()
                    performContainerModuleAction(name, action)
                })
            }
            right.add(
                popupActionButton(
                    AllIcons.General.GearPlain,
                    CONTAINER_SETTINGS_MENU_TEXT,
                    enabled = !containerBusy(status?.state)
                ) {
                    popup.cancel()
                    showContainerSettings(name)
                }
            )
            val row = JPanel(BorderLayout()).apply {
                isOpaque = false
                border = JBUI.Borders.empty(2, 6)
                add(left, BorderLayout.WEST)
                add(right, BorderLayout.EAST)
            }
            row.addMouseListener(
                object : MouseAdapter() {
                    override fun mouseReleased(event: MouseEvent) {
                        if (showContainerContextMenu(name, status?.state, status?.debugActive == true, event)) {
                            return
                        }
                        if (SwingUtilities.isLeftMouseButton(event) && row.contains(event.point)) {
                            currentContainerModule = name
                            containerBarLayout.show(containerBarContent, name)
                            popup.cancel()
                        }
                    }
                }
            )
            val constraints = GridBagConstraints().apply {
                gridx = 0
                gridy = rowY++
                weightx = 1.0
                fill = GridBagConstraints.HORIZONTAL
            }
            content.add(row, constraints)
        }
        // 钉死最大尺寸：弹窗不会把列表拉成工具窗全宽或撑高行距
        content.maximumSize = content.preferredSize
        popup.showUnderneathOf(anchor)
    }

    /** 下拉行的内联动作按钮：无边框小图标，与右键菜单项同一语义。 */
    private fun popupActionButton(
        icon: Icon,
        tooltip: String,
        enabled: Boolean = true,
        onClick: () -> Unit
    ): JButton = JButton(icon).apply {
        toolTipText = tooltip
        isEnabled = enabled
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusPainted = false
        isOpaque = false
        margin = java.awt.Insets(0, JBUI.scale(2), 0, JBUI.scale(2))
        // 钉死按钮尺寸：L&F 默认最小宽度会把纯图标按钮撑得很宽，行内出现大空隙
        preferredSize = java.awt.Dimension(
            (if (icon.iconWidth > 0) icon.iconWidth else JBUI.scale(16)) + JBUI.scale(8),
            (if (icon.iconHeight > 0) icon.iconHeight else JBUI.scale(16)) + JBUI.scale(6)
        )
        maximumSize = preferredSize
        addActionListener { onClick() }
    }

    /**
     * 项目行行尾的容器动作。
     *
     * 只有可启动模块（探测到主类且有可调试内容）才展示动作：纯 jar 库模块
     * 没有主类，压根启动不了，不给播放键；已创建过容器的模块即使主类暂时
     * 探测不到也保留动作，方便停止或重启。
     */
    private fun containerActionsOf(projectNode: LuckyProjectNode): List<ContainerAction> {
        if (projectNode.kind != LuckyProjectKind.MODULE) {
            return emptyList()
        }
        val state = containerStateOf(projectNode.name)
        if (state == null && discoveredContainers.none { it.moduleName == projectNode.name }) {
            return emptyList()
        }
        return containerActionsFor(state)
    }

    /** 鼠标位置命中的容器动作；非项目行或未命中图标时返回 null。 */
    private fun containerActionAt(event: MouseEvent): ContainerActionHit? {
        // 图标位于文字右侧的空白区，不能用 getPathForLocation（受文字宽度限制）
        val row = tree.getClosestRowForLocation(event.x, event.y)
        if (row < 0) {
            return null
        }
        val path = tree.getPathForRow(row) ?: return null
        val node = path.lastPathComponent as? DefaultMutableTreeNode ?: return null
        val projectNode = (node.userObject as? NodeData.Project)?.node ?: return null
        val actions = containerActionsOf(projectNode)
        if (actions.isEmpty()) {
            return null
        }
        val bounds = tree.getRowBounds(row) ?: return null
        val index = rowActionBounds(row, node, bounds, actions.size)
            .indexOfFirst { it.contains(event.x, event.y) }
        return if (index >= 0) ContainerActionHit(projectNode.name, actions[index]) else null
    }

    /**
     * 可打开调试页的接口方法；右键菜单入口使用。
     *
     * 模块源码方法与依赖 jar 中的方法都提供入口：前者直接使用所属模块，
     * 后者在右键菜单的「Debug With」子菜单中选择执行调试的模块。源码失效
     * 时不提供，等树重建后自动恢复。
     */
    private fun debugItemOf(node: DefaultMutableTreeNode): LuckyItemNode.Api? {
        val item = (node.userObject as? NodeData.Item)?.node as? LuckyItemNode.Api ?: return null
        if (item.element !is PsiMethod || !item.element.isValid) {
            return null
        }
        return item
    }

    /** 绘制项目行行尾的容器动作图标；方法行不再在行尾绘小飞机，调试入口走右键菜单。 */
    private fun paintRowActions(g: Graphics) {
        val clip = g.clipBounds ?: return
        for (row in 0 until tree.rowCount) {
            val bounds = tree.getRowBounds(row) ?: continue
            if (!bounds.intersects(clip)) {
                continue
            }
            val path = tree.getPathForRow(row) ?: continue
            val node = path.lastPathComponent as? DefaultMutableTreeNode ?: continue
            val projectNode = (node.userObject as? NodeData.Project)?.node ?: continue
            paintContainerActions(g, row, node, bounds, projectNode)
        }
    }

    /** 项目行的容器动作图标：纵向居中，贴住选中背景右端。 */
    private fun paintContainerActions(
        g: Graphics,
        row: Int,
        node: DefaultMutableTreeNode,
        bounds: Rectangle,
        projectNode: LuckyProjectNode
    ) {
        val actions = containerActionsOf(projectNode)
        if (actions.isEmpty()) {
            // 过渡态没有可点的动作，改为在同一个位置画转圈
            if (containerBusyOf(projectNode)) {
                val rect = rowActionBounds(row, node, bounds, 1).firstOrNull() ?: return
                paintSelectionExtension(g, row, bounds, listOf(rect))
                paintSpinner(g, rect)
            }
            return
        }
        val iconBounds = rowActionBounds(row, node, bounds, actions.size)
        paintSelectionExtension(g, row, bounds, iconBounds)
        for ((index, action) in actions.withIndex()) {
            val rect = iconBounds.getOrNull(index) ?: continue
            paintIconCentered(g, iconOf(action), rect)
        }
    }

    /** 图标按槽位居中绘制；插件图标与平台图标尺寸不一致时也不会偏上。 */
    private fun paintIconCentered(g: Graphics, icon: Icon, rect: Rectangle) {
        icon.paintIcon(
            tree,
            g,
            rect.x + (rect.width - icon.iconWidth) / 2,
            rect.y + (rect.height - icon.iconHeight) / 2
        )
    }

    /** 在动作图标的位置画一帧转圈，图标按槽位居中。 */
    private fun paintSpinner(g: Graphics, rect: Rectangle) {
        paintIconCentered(g, SPINNER_FRAMES[spinnerFrame % SPINNER_FRAMES.size], rect)
    }

    /**
     * 过渡态的行尾转圈动画：只有存在启动/重启/停止中的项目时才持续重绘，
     * 全部结束后自动停帧，避免常驻定时器。
     */
    private fun ensureSpinnerRunning() {
        if (disposed || spinnerRunning || !hasBusyProject()) {
            return
        }
        spinnerRunning = true
        scheduleSpinnerTick()
    }

    private fun scheduleSpinnerTick() {
        alarm.addRequest({
            if (disposed) {
                spinnerRunning = false
                return@addRequest
            }
            if (!hasBusyProject()) {
                spinnerRunning = false
                spinnerFrame = 0
                tree.repaint()
                return@addRequest
            }
            spinnerFrame = (spinnerFrame + 1) % SPINNER_FRAMES.size
            tree.repaint()
            scheduleSpinnerTick()
        }, SPINNER_FRAME_MS)
    }

    /** 树中是否有项目正处于容器过渡态。 */
    private fun hasBusyProject(): Boolean {
        for (row in 0 until tree.rowCount) {
            val node = tree.getPathForRow(row)?.lastPathComponent as? DefaultMutableTreeNode ?: continue
            val projectNode = (node.userObject as? NodeData.Project)?.node ?: continue
            if (containerBusyOf(projectNode)) {
                return true
            }
        }
        return false
    }

    /** 项目是否处于容器过渡态：此时行尾不展示动作，改画转圈。 */
    private fun containerBusyOf(projectNode: LuckyProjectNode): Boolean =
        projectNode.kind == LuckyProjectKind.MODULE && containerBusy(containerStateOf(projectNode.name))

    /**
     * 项目图标状态方块的呼吸动画：只有存在启动/重启中的容器时才持续重绘，
     * 全部结束后自动停帧，避免常驻定时器。
     */
    private fun ensureBadgeAnimation() {
        if (disposed || badgeAnimationRunning || !hasStartingContainer()) {
            return
        }
        badgeAnimationRunning = true
        scheduleBadgeAnimationTick()
    }

    private fun scheduleBadgeAnimationTick() {
        alarm.addRequest({
            if (disposed) {
                badgeAnimationRunning = false
                return@addRequest
            }
            if (!hasStartingContainer()) {
                badgeAnimationRunning = false
                tree.repaint()
                return@addRequest
            }
            tree.repaint()
            scheduleBadgeAnimationTick()
        }, BADGE_PULSE_INTERVAL_MS)
    }

    /** 是否有容器处于启动/重启中；只读 volatile 状态，可在 EDT 上频繁调用。 */
    private fun hasStartingContainer(): Boolean = containerService.statuses().any {
        it.state == DebugContainerService.State.STARTING ||
            it.state == DebugContainerService.State.RESTARTING
    }

    /**
     * 树默认只把选中背景画到文字宽度，图标可能落在蓝色选区之外。
     * 这里把背景从行末补到图标右边缘，让选中行视觉连续。
     */
    private fun paintSelectionExtension(
        g: Graphics,
        row: Int,
        rowBounds: Rectangle,
        iconBounds: List<Rectangle>
    ) {
        if (iconBounds.isEmpty() || !tree.selectionModel.isRowSelected(row)) {
            return
        }
        val start = rowBounds.x + rowBounds.width
        val visibleRight = tree.visibleRect.let { it.x + it.width }
        val end = minOf(
            iconBounds.last().x + iconBounds.last().width + actionRightGap(),
            visibleRight
        )
        if (end <= start) {
            return
        }
        g.color = UIUtil.getTreeSelectionBackground(tree.hasFocus())
        g.fillRect(start, rowBounds.y, end - start, rowBounds.height)
    }

    /**
     * 行尾图标距视口右缘的距离：让开竖直滚动条，否则图标会被滚动条遮住。
     * 无论滚动条是否显示都按同一宽度留白，图标位置不会随内容高度跳动。
     */
    private fun actionRightGap(): Int {
        val scrollbarWidth = treeScroll.verticalScrollBar.preferredSize.width
        return (if (scrollbarWidth > 0) scrollbarWidth else JBUI.scale(DEFAULT_SCROLLBAR_WIDTH)) +
            JBUI.scale(ACTION_SCROLLBAR_GAP)
    }

    /**
     * 行尾动作图标的矩形：右对齐到可视区右端，并让开竖直滚动条；
     * 面板太窄、右对齐会压住行内容时退回内容之后。
     * 绘制与命中测试共用同一套坐标，保证点击区域与视觉一致。
     */
    private fun rowActionBounds(
        row: Int,
        node: DefaultMutableTreeNode,
        rowBounds: Rectangle,
        count: Int
    ): List<Rectangle> {
        val visible = tree.visibleRect
        if (visible.isEmpty || count <= 0) {
            return emptyList()
        }
        val size = JBUI.scale(ACTION_ICON_SIZE)
        val gap = JBUI.scale(ACTION_ICON_GAP)
        val total = count * size + (count - 1) * gap
        val rightAligned = visible.x + visible.width - actionRightGap() - total
        val contentRight = rowContentRight(row, node)
        val startX = if (contentRight == null) {
            rightAligned
        } else {
            maxOf(rightAligned, contentRight + JBUI.scale(ACTION_CONTENT_GAP))
        }
        val top = rowBounds.y + (rowBounds.height - size) / 2
        return (0 until count).map { index ->
            Rectangle(startX + index * (size + gap), top, size, size)
        }
    }

    /**
     * 行渲染内容的右边缘：行起点 + 渲染器首选宽度（图标 + 文本 + 计数）。
     * 树行宽在部分 LAF 下会被拉满视口，不能用来定位动作图标。
     */
    private fun rowContentRight(row: Int, node: DefaultMutableTreeNode): Int? {
        val path = tree.getPathForRow(row) ?: return null
        val label = tree.getPathBounds(path) ?: return null
        val component = renderer.getTreeCellRendererComponent(
            tree,
            node,
            tree.selectionModel.isRowSelected(row),
            tree.isExpanded(row),
            tree.model.isLeaf(node),
            row,
            tree.hasFocus()
        )
        return label.x + component.preferredSize.width
    }

    private fun iconOf(action: ContainerAction): Icon = when (action) {
        ContainerAction.START -> AllIcons.Actions.Execute
        ContainerAction.DEBUG_START -> AllIcons.Actions.StartDebugger
        ContainerAction.START_DEBUG -> AllIcons.Actions.StartDebugger
        ContainerAction.RESTART -> AllIcons.Actions.Restart
        ContainerAction.STOP -> AllIcons.Actions.Suspend
        ContainerAction.LOG -> AllIcons.Debugger.Console
    }

    /** 调试会话发起失败统一弹通知；启动后附加与运行中附加共用。 */
    private fun notifyDebugSessionFailure(failure: String) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP_ID)
            .createNotification("Unable to Start Debug Session", failure, NotificationType.ERROR)
            .notify(project)
    }

    /**
     * 「Debug Start」：启动容器，就绪后立即发起 Remote JVM Debug 会话。
     *
     * 启动是阻塞的（编译 + 等子进程就绪）只能放后台，而调试配置必须在 EDT 上
     * 创建，所以启动成功后再切回 EDT 附加。启动本身失败时不附加：容器栏与
     * Logs 已经展示了失败原因，再叠一个调试弹窗只会重复。
     */
    private fun startContainerWithDebug(module: Module) {
        AppExecutorUtil.getAppExecutorService().execute {
            val store = DebugWebServerStore.getInstance(project)
            val webConfig = store.configOf(module.name)
            val result = runCatching {
                containerService.start(
                    module,
                    programArgs = DebugContainerService.webProgramArgs(
                        enabled = webConfig?.enabled == true,
                        configuredPort = webConfig?.port ?: 0,
                        contextPath = webConfig?.contextPath ?: ""
                    ),
                    extraJvmArgs = store.parseJvmArgs(webConfig),
                    extraEnvironment = store.parseEnvVars(webConfig)
                )
            }.getOrNull()
            if (result !is DebugContainerService.StartResult.Ready) {
                return@execute
            }
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed || disposed) {
                    return@invokeLater
                }
                containerService.attachDebugSession(module)?.let { notifyDebugSessionFailure(it) }
            }
        }
    }

    /**
     * 执行容器动作。
     *
     * 启动/重启/停止会阻塞（编译、等待子进程退出），统一丢到后台线程；
     * 查看日志只操作界面，直接在当前线程打开日志页；发起调试会话需要在 EDT
     * 上创建平台 Remote JVM Debug 配置，直接在当前线程执行。
     */
    private fun performContainerModuleAction(moduleName: String, action: ContainerAction) {
        if (action == ContainerAction.LOG) {
            showContainerLogs(moduleName)
            return
        }
        val module = ModuleManager.getInstance(project).findModuleByName(moduleName) ?: return
        if (action == ContainerAction.DEBUG_START) {
            startContainerWithDebug(module)
            return
        }
        if (action == ContainerAction.START_DEBUG) {
            val failure = containerService.attachDebugSession(module)
            if (failure != null) {
                notifyDebugSessionFailure(failure)
            }
            return
        }
        AppExecutorUtil.getAppExecutorService().execute {
            when (action) {
                ContainerAction.START,
                ContainerAction.RESTART -> runCatching {
                    val store = DebugWebServerStore.getInstance(project)
                    val webConfig = store.configOf(moduleName)
                    containerService.start(
                        module,
                        programArgs = DebugContainerService.webProgramArgs(
                            enabled = webConfig?.enabled == true,
                            configuredPort = webConfig?.port ?: 0,
                            contextPath = webConfig?.contextPath ?: ""
                        ),
                        extraJvmArgs = store.parseJvmArgs(webConfig),
                        extraEnvironment = store.parseEnvVars(webConfig)
                    )
                }

                ContainerAction.STOP -> runCatching { containerService.stop(module) }

                // 已在上面直接处理，不会走到后台执行器
                ContainerAction.DEBUG_START,
                ContainerAction.START_DEBUG,
                ContainerAction.LOG -> Unit
            }
        }
    }

    /** 树行容器动作入口：与容器栏共用同一套执行逻辑。 */
    private fun performContainerAction(hit: ContainerActionHit) =
        performContainerModuleAction(hit.moduleName, hit.action)

    /**
     * 电源按钮：容器栏唯一的操作入口。
     *
     * 图标颜色表达容器状态：灰=未启动、黄=启动/重启/停止中（呼吸动效）、
     * 绿=运行中、红=启动失败或熔断；容器已连接调试会话时换成绿色小虫子图标。
     * 左键在「启动」与「关闭」之间切换，右键按状态弹出可用操作菜单。
     */
    private inner class PowerButton(private val moduleName: String) : JButton() {

        private val pulseTimer = Timer(POWER_PULSE_INTERVAL_MS) {
            pulseFrame++
            repaint()
        }

        private var state: DebugContainerService.State? = null
        private var debugActive = false
        private var stateInitialized = false
        private var pulseFrame = 0

        init {
            isBorderPainted = false
            isContentAreaFilled = false
            isFocusPainted = false
            isOpaque = false
            margin = java.awt.Insets(0, 0, 0, 0)
            preferredSize = JBUI.size(CONTAINER_POWER_SIZE, CONTAINER_POWER_SIZE)
            minimumSize = preferredSize
            maximumSize = preferredSize
            addMouseListener(
                object : MouseAdapter() {
                    override fun mousePressed(event: MouseEvent) {
                        showContainerContextMenu(moduleName, state, debugActive, event)
                    }

                    override fun mouseReleased(event: MouseEvent) {
                        if (showContainerContextMenu(moduleName, state, debugActive, event)) {
                            return
                        }
                        if (SwingUtilities.isLeftMouseButton(event) && contains(event.point)) {
                            containerPowerAction(state)?.let {
                                performContainerModuleAction(moduleName, it)
                            }
                        }
                    }
                }
            )
        }

        fun update(newState: DebugContainerService.State?, newDebugActive: Boolean) {
            if (stateInitialized && state == newState && debugActive == newDebugActive) {
                return
            }
            stateInitialized = true
            state = newState
            debugActive = newDebugActive
            toolTipText = when (containerPowerAction(newState)) {
                ContainerAction.START -> ContainerAction.START.tooltip
                ContainerAction.STOP -> ContainerAction.STOP.tooltip
                else -> "Container is stopping"
            }
            if (containerBusy(newState)) {
                pulseTimer.start()
            } else {
                pulseTimer.stop()
                pulseFrame = 0
            }
            repaint()
        }

        /** 容器栏重建或面板销毁时停掉呼吸动画，避免定时器继续持有按钮。 */
        fun stopAnimation() {
            pulseTimer.stop()
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                if (debugActive) {
                    // 已连接调试会话的容器：电源符号换成平台 Debug 小虫子图标，与「Start Debug Session」菜单一致；
                    // 过渡态沿用呼吸动效，通过透明度表达启动/重启/停止中
                    val alpha = if (containerBusy(state)) {
                        val pulse = ((sin(pulseFrame * POWER_PULSE_SPEED) + 1.0) / 2.0).toFloat()
                        0.35f + 0.65f * pulse
                    } else {
                        1f
                    }
                    g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha)
                    val icon = AllIcons.Actions.StartDebugger
                    icon.paintIcon(this, g2, (width - icon.iconWidth) / 2, (height - icon.iconHeight) / 2)
                } else {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
                    val base = containerPowerColor(state)
                    g2.color = if (containerBusy(state)) {
                        // 呼吸动效：透明度在 35% 到 100% 之间往复
                        val pulse = ((sin(pulseFrame * POWER_PULSE_SPEED) + 1.0) / 2.0).toFloat()
                        Color(base.red, base.green, base.blue, (255 * (0.35f + 0.65f * pulse)).toInt())
                    } else {
                        base
                    }
                    g2.stroke = BasicStroke(JBUIScale.scale(1.6f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    val diameter = JBUI.scale(POWER_ARC_SIZE)
                    val left = (width - diameter) / 2
                    val top = (height - diameter) / 2
                    // 电源符号：顶部留缺口的圆环，加一根穿过缺口的竖线
                    g2.drawArc(left, top, diameter, diameter, 135, 270)
                    g2.drawLine(width / 2, top - JBUI.scale(1), width / 2, top + diameter / 2 - JBUI.scale(1))
                }
            } finally {
                g2.dispose()
            }
        }

    }

    /**
     * 容器条目的右键菜单：电源按钮与模块名共用。
     *
     * 按当前状态给出可用操作，并在事件来源组件上弹出；已弹出时返回 true，
     * 调用方据此避免同一次点击再触发左键动作。
     *
     * 菜单由平台 [ActionManager] 生成（与齿轮菜单同一套实现），项间距、图标列
     * 与悬停样式跟 IDE 原生菜单一致；数据上下文用面板根组件，避免容器栏条目
     * 重建后菜单动作被平台以“target component is not showing”跳过。
     * 动作项之后末尾固定追加「Web server」启动配置勾选项。
     */
    private fun showContainerContextMenu(
        moduleName: String,
        state: DebugContainerService.State?,
        debugActive: Boolean,
        event: MouseEvent
    ): Boolean {
        if (!event.isPopupTrigger) {
            return false
        }
        val actions = containerContextMenuActions(state, debugActive)
        if (actions.isEmpty()) {
            return true
        }
        val group = DefaultActionGroup()
        actions.forEach { action ->
            group.add(
                platformAction(action.tooltip, iconOf(action)) {
                    performContainerModuleAction(moduleName, action)
                }
            )
        }
        // Container Settings 入口置于末尾：每个模块独立配置
        group.add(Separator.getInstance())
        group.add(containerSettingsAction(moduleName, !containerBusy(state)))
        val popup = ActionManager.getInstance()
            .createActionPopupMenu(CONTAINER_POPUP_PLACE, group)
        popup.setTargetComponent(component)
        popup.component.show(event.component, event.x, event.y)
        return true
    }

    /**
     * 容器右键菜单的「Container Settings...」入口。
     *
     * 打开容器设置对话框，配置 Web 开关、端口、上下文路径、JVM 参数和环境变量。
     */
    private fun containerSettingsAction(moduleName: String, enabled: Boolean): AnAction =
        platformAction(
            CONTAINER_SETTINGS_MENU_TEXT,
            AllIcons.General.GearPlain,
            enabled = enabled,
            description = CONTAINER_SETTINGS_MENU_HINT
        ) {
            showContainerSettings(moduleName)
        }

    /** 容器设置对话框：Web 端口/上下文/JVM 参数与环境变量（右键菜单与下拉行齿轮共用）。 */
    private fun showContainerSettings(moduleName: String) {
        val store = DebugWebServerStore.getInstance(project)
        val config = store.configOf(moduleName)
        val dialog = ContainerSettingsDialog(
            project,
            moduleName,
            initialEnabled = config?.enabled ?: false,
            initialPort = config?.port ?: 0,
            initialContextPath = config?.contextPath ?: "",
            initialJvmArgs = config?.jvmArgs ?: "",
            initialEnvVars = store.parseEnvVars(config)
        )
        if (dialog.showAndGet()) {
            store.updateConfig(
                moduleName,
                enabled = dialog.enabled,
                port = dialog.port,
                contextPath = dialog.contextPath,
                jvmArgs = dialog.jvmArgs,
                envVars = dialog.envVars
            )
        }
    }

    /**
     * 容器栏中的单个容器：电源按钮 + 模块名。
     *
     * 条目自带圆角背景框；当前调试页所属模块的条目使用与 Result/Logs
     * 标签一致的选中块（主题选中底色 + 1px 描边）。组件常驻，状态变化只
     * 更新电源按钮的颜色/动效/提示；容器日志每追加一行都会触发一次刷新，
     * 不能在这里重建组件。
     */
    private inner class ContainerChip(private val moduleName: String) : JPanel() {

        private val powerButton = PowerButton(moduleName)

        private val nameLabel = JLabel(moduleName).apply {
            font = UIUtil.getLabelFont()
            // 模块名过长时省略，完整名称仍可在条目提示中看到
            if (moduleName.length > CONTAINER_NAME_MAX_CHARS) {
                text = moduleName.take(CONTAINER_NAME_MAX_CHARS - 3) + "..."
            }
        }

        private var state: DebugContainerService.State? = null
        private var stateInitialized = false
        private var mainClass: String? = null
        private var failure: String? = null
        private var debugActive = false
        private var debugPort: Int? = null

        /** 当前调试页是否属于该模块；选中时使用高亮背景框。 */
        private var selected = false

        init {
            isOpaque = false
            toolTipText = moduleName
            border = JBUI.Borders.empty(CONTAINER_CHIP_PADDING_Y, CONTAINER_CHIP_PADDING_X)
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            add(powerButton)
            add(Box.createHorizontalStrut(JBUI.scale(CONTAINER_ICON_GAP)))
            add(nameLabel)
            // 模块名与电源按钮共用右键菜单，条目上任意位置右键都能操作容器
            nameLabel.addMouseListener(
                object : MouseAdapter() {
                    override fun mousePressed(event: MouseEvent) {
                        showContainerContextMenu(moduleName, state, debugActive, event)
                    }

                    override fun mouseReleased(event: MouseEvent) {
                        if (showContainerContextMenu(moduleName, state, debugActive, event)) {
                            return
                        }
                        // 左键点击条目：展开容器下拉列表
                        if (SwingUtilities.isLeftMouseButton(event) && contains(event.point)) {
                            showContainerPopup(this@ContainerChip)
                        }
                    }
                }
            )
            addMouseListener(
                object : MouseAdapter() {
                    override fun mouseReleased(event: MouseEvent) {
                        if (SwingUtilities.isLeftMouseButton(event) && contains(event.point)) {
                            showContainerPopup(this@ContainerChip)
                        }
                    }
                }
            )
            update(null, null)
        }

        /** 切换选中状态：只有当前调试页的模块高亮，其余恢复默认背景框。 */
        fun setSelected(value: Boolean) {
            if (selected == value) {
                return
            }
            selected = value
            repaint()
        }

        /**
         * 圆角背景框：未选中只有底色，选中态与 Result/Logs 标签一致
         * （主题选中底色 + 1px 描边），尺寸随字体与内边距自适应。
         */
        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (width <= 0 || height <= 0) {
                return
            }
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
                val arc = JBUI.scale(SelectedTabStyle.arc).toFloat()
                // 半像素偏移让 1px 描边落在整像素上，圆角边缘不发虚
                val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
                g2.color = if (selected) SelectedTabStyle.background else CONTAINER_CHIP_BACKGROUND
                g2.fill(shape)
                if (selected) {
                    g2.color = SelectedTabStyle.border
                    g2.stroke = BasicStroke(1f)
                    g2.draw(shape)
                }
            } finally {
                g2.dispose()
            }
        }

        fun update(status: DebugContainerService.ContainerStatus?, discoveredMainClass: String?) {
            val newState = status?.state
            val newMainClass = status?.mainClass ?: discoveredMainClass
            val newFailure = status?.failure
            val newDebugActive = status?.debugActive == true
            val newDebugPort = status?.debugPort
            val debugChanged = debugActive != newDebugActive
            if (!stateInitialized || state != newState || debugChanged) {
                stateInitialized = true
                state = newState
                powerButton.update(newState, newDebugActive)
            }
            debugActive = newDebugActive
            if (mainClass != newMainClass || failure != newFailure ||
                debugPort != newDebugPort || debugChanged
            ) {
                mainClass = newMainClass
                failure = newFailure
                debugPort = newDebugPort
                toolTipText = buildString {
                    append(moduleName)
                    if (newDebugActive) {
                        append(" — Debug")
                        newDebugPort?.let { append(":").append(it) }
                    }
                    newMainClass?.let { append(" — ").append(it) }
                    newFailure?.let { append(" — ").append(it) }
                }
            }
        }

        /** 容器栏重建时停止电源按钮的呼吸动画。 */
        fun dispose() {
            powerButton.stopAnimation()
        }
    }

    /** 打开调试面板所需的当前目标、同组件候选方法、可回填的历史记录与恢复布局快照。 */
    private data class DebugPanelRequest(
        val target: DebugTarget,
        val siblings: List<DebugTarget>,
        val prefill: DebugCallRecord? = null,
        /** 会话恢复时携带的面板布局快照；常规打开为 null。 */
        val persisted: DebugSessionStore.PersistedDebugTab? = null
    )

    /**
     * 一次调试入口的解析结果。
     *
     * [Ready] 是模块源码方法，模块已确定；[ModuleChoice] 是依赖 jar 中的方法，
     * 需要让用户选择执行调试的模块；
     * [Unavailable] 表示没有任何模块的生产 classpath 包含该方法，无法
     * 构建调试容器。
     */
    private sealed interface DebugOpenRequest {
        data class Ready(val panel: DebugPanelRequest) : DebugOpenRequest
        data class ModuleChoice(
            val method: PsiMethod,
            val ownerClass: PsiClass?,
            val moduleNames: List<String>,
            val prefill: DebugCallRecord?,
            val beanName: String? = null
        ) : DebugOpenRequest

        data class Unavailable(val className: String, val methodName: String) : DebugOpenRequest
    }

    /** 导航树右键菜单入口：在后台 read action 中解析目标，再回到 EDT 打开调试面板。 */
    private fun openDebug(item: LuckyItemNode.Api) {
        val method = item.element as? PsiMethod ?: return
        openDebugMethod(method, ownerClass = item.ownerClass, beanName = item.beanName)
    }

    /**
     * 编辑器 gutter 图标与侧边栏右键共用同一套目标解析与分页规则。
     *
     * 模块源码方法直接使用所属模块；普通 Spring Bean 若在某个模块源码里，
     * 同样直接进该模块的调试页，不弹菜单。只有依赖 jar 中的方法没有模块归属，
     * 需按引入它的模块决定：只被单个模块引入时直接用它打开，被多个模块共同
     * 引入时才在鼠标位置弹出「Debug With」子菜单让用户选择执行调试的模块。
     *
     * [prefill] 来自调用历史：打开（或选中）调试页后把参数与脚本写回面板。
     * [ownerClass] 是展示该方法的组件类：方法可能声明在父接口/父类中，
     * 模块、代理类与 baseUrl 都要按组件类解析。
     * [beanName] 非空时按容器单例（invokeMode=bean）打开 Spring Bean 方法。
     */
    internal fun openDebugMethod(
        method: PsiMethod,
        prefill: DebugCallRecord? = null,
        ownerClass: PsiClass? = null,
        beanName: String? = null
    ) {
        if (!method.isValid) {
            refresh()
            return
        }
        val model = lastModel
        beginDebugOpen()
        ReadAction.nonBlocking<DebugOpenRequest?> {
            val owner = ownerClass?.takeIf { it.isValid } ?: method.containingClass
            // 找模块要读 workspace 文件索引，同样不能放在 EDT 上
            val module = owner?.let { ModuleUtilCore.findModuleForPsiElement(it) }
            if (module != null) {
                if (disposed || project.isDisposed || !method.isValid) {
                    null
                } else {
                    val request = buildPanelRequest(module, method, owner, model, prefill, beanName)
                        ?: return@nonBlocking null
                    DebugOpenRequest.Ready(request)
                }
            } else {
                val candidates = owner?.let { LibraryModuleResolver.resolve(it) }.orEmpty()
                when {
                    disposed || project.isDisposed || !method.isValid -> null
                    candidates.isEmpty() -> DebugOpenRequest.Unavailable(
                        owner?.qualifiedName ?: method.name,
                        method.name
                    )
                    // 只被单个模块引入的依赖类直接用它打开，无需再让用户选
                    candidates.size == 1 ->
                        buildPanelRequest(candidates[0], method, owner, model, prefill, beanName)
                            ?.let { DebugOpenRequest.Ready(it) }
                    // 被多个模块共同引入才弹「Debug With」子菜单
                    else -> DebugOpenRequest.ModuleChoice(
                        method,
                        owner,
                        candidates.map { it.name },
                        prefill,
                        beanName
                    )
                }
            }
        }.finishOnUiThread(ModalityState.nonModal()) { request ->
            try {
                when (request) {
                    is DebugOpenRequest.Ready -> {
                        if (!disposed && !project.isDisposed) {
                            showDebugPanel(
                                request.panel.target,
                                request.panel.siblings,
                                request.panel.prefill,
                                persisted = request.panel.persisted
                            )
                        }
                    }

                    is DebugOpenRequest.ModuleChoice -> showModuleMenu(request)
                    is DebugOpenRequest.Unavailable -> {
                        if (!disposed && !project.isDisposed) {
                            Messages.showWarningDialog(
                                project,
                                "No module's production classpath contains ${request.className}#${request.methodName}. " +
                                    "Add the jar to a module dependency before debugging it.",
                                "Cannot Debug Method"
                            )
                        }
                    }

                    null -> Unit
                }
            } finally {
                endDebugOpen()
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 按指定模块生成调试页请求；方法或其所属类失效时返回 null。
     *
     * [ownerClass] 是展示该方法的组件类，继承方法的目标类与同组方法
     * 都按它生成，保证调试页里的切换器仍然只列同一组件的方法。
     * [beanName] 非空时全部目标按容器单例模式（invokeMode=bean）生成。
     */
    private fun buildPanelRequest(
        module: Module,
        method: PsiMethod,
        ownerClass: PsiClass?,
        model: LuckyNavigatorModel,
        prefill: DebugCallRecord?,
        beanName: String? = null
    ): DebugPanelRequest? {
        val owner = ownerClass?.takeIf { it.isValid } ?: method.containingClass ?: return null
        val target = DebugTargetFactory.of(module, method, owner, beanName) ?: return null
        rememberDebugMethodIcon(target, method)
        val siblings = siblingApiMethods(model, method, owner)
            .filter { it.isValid }
            .mapNotNull { sibling ->
                DebugTargetFactory.of(module, sibling, owner, beanName)
                    ?.also { rememberDebugMethodIcon(it, sibling) }
            }
            .distinct()
        return DebugPanelRequest(target, siblings, prefill)
    }

    /**
     * 登记调试目标的方法行 gutter 标记图标，供标签在 EDT 上取用。
     *
     * 必须在 read action 中调用；没有 Spring / Mybatis 标记时不登记，
     * 标签回退通用方法图标。
     * 图标不进 [DebugTarget] 字段：data class 的 equals 会把每次新建的
     * 呈现对象当成差异，同方法重复打开时误开新标签。
     */
    private fun rememberDebugMethodIcon(target: DebugTarget, method: PsiMethod) {
        val icon = LuckyGutterIcons.iconOf(method) ?: return
        debugMethodIcons[sessionKey(target)] = icon
    }

    /**
     * 建模时登记的 Spring / Mybatis gutter 标记图标；没有登记时返回 null。
     *
     * 标签页与调试页地址栏共用同一份口径，两处不会显示不同图标。
     */
    private fun gutterIconOf(target: DebugTarget): Icon? =
        debugMethodIcons[sessionKey(target)]

    /** 调试标签图标：登记的 gutter 标记图标，未登记时回退通用方法图标。 */
    private fun debugTabIcon(target: DebugTarget): Icon =
        gutterIconOf(target) ?: AllIcons.Nodes.Method

    /**
     * 调用记录入口：按类名/方法名找回 PSI 方法，再复用调试页打开流程。
     *
     * 记录只保存文本快照，PSI 必须按当前代码重新解析：类可能已被重命名，
     * 或索引尚未就绪；解析失败时保持当前页面不变。
     */
    private fun openHistoryRecord(record: DebugCallRecord) {
        if (disposed || project.isDisposed) {
            return
        }
        beginDebugOpen()
        ReadAction.nonBlocking<Pair<PsiMethod, PsiClass>?> {
            val psiClass = JavaPsiFacade.getInstance(project)
                .findClass(record.className, GlobalSearchScope.allScope(project))
                ?: return@nonBlocking null
            // 记录里的类名是组件类，方法可能继承自父接口；同名重载按参数擦除类型定位
            val method = DebugMethodLocator.find(
                psiClass,
                record.methodName,
                record.parameterTypes
            ) ?: return@nonBlocking null
            method to psiClass
        }.finishOnUiThread(ModalityState.nonModal()) { resolved ->
            try {
                val method = resolved?.first
                if (method != null && method.isValid && !disposed && !project.isDisposed) {
                    // 带历史记录打开：调试页会把参数、Script 一起回填；
                    // bean 模式的记录按容器单例重建目标，不退化为代理
                    openDebugMethod(method, record, resolved.second, beanName = record.beanName)
                }
            } finally {
                endDebugOpen()
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 同一组件下的接口方法，供调试面板的目标选择器使用。
     *
     * 以导航树模型为准，与侧边栏保持同一份清单；模型尚未构建（直接从编辑器
     * gutter 打开）时回退为组件类的实例方法（含继承），面板不会退化成
     * 只有当前方法。
     */
    private fun siblingApiMethods(
        model: LuckyNavigatorModel,
        method: PsiMethod,
        ownerClass: PsiClass? = null
    ): List<PsiMethod> {
        val owner = ownerClass?.takeIf { it.isValid } ?: method.containingClass ?: return emptyList()
        val fromModel = siblingApiMethods(model, owner.qualifiedName)
        if (fromModel.isNotEmpty()) {
            return fromModel
        }
        return LuckyApiMethods.of(owner)
    }

    /** 在导航树模型中查找指定组件的方法；模型里没有该类时返回空列表。 */
    private fun siblingApiMethods(model: LuckyNavigatorModel, className: String?): List<PsiMethod> {
        if (className == null) {
            return emptyList()
        }
        fun find(node: LuckyProjectNode): LuckyComponentNode? {
            for (group in node.groups) {
                for (pkg in group.packages) {
                    pkg.components.firstOrNull { it.qualifiedName == className }?.let { return it }
                }
            }
            for (child in node.children) {
                find(child)?.let { return it }
            }
            return null
        }
        var component: LuckyComponentNode? = null
        for (projectNode in model.projects) {
            component = find(projectNode)
            if (component != null) {
                break
            }
        }
        val owner = component ?: return emptyList()
        return owner.items.filterIsInstance<LuckyItemNode.Api>()
            .mapNotNull { it.element as? PsiMethod }
    }

    /**
     * 把指定调试面板所在标签切到前台，并显示 Debug 顶层页。
     *
     * 断点命中 / 平台导航回到调试源码时调用，保证用户直接看到内嵌 Script 或 Args 编辑器。
     */
    internal fun revealDebugPanel(panel: DebugNavigatorPanel) {
        if (disposed) {
            return
        }
        val tab = debugTabs.firstOrNull { it.panel === panel } ?: return
        val info = tab.info ?: return
        debugPageTabs.select(info, true)
        selectTopPage(TopPage.DEBUG)
        refreshTabActions()
        scheduleTabLayoutUpdate()
    }

    /**
     * 在标签栏中打开接口调试页。
     *
     * 每个目标一个独立标签页：同目标重复打开时选中现有页；不同目标各自保留
     * 参数、结果与 Logs。[siblings] 是同一组件下的接口方法，供页内选择器切换。
     */
    private fun showDebugPanel(
        target: DebugTarget,
        siblings: List<DebugTarget> = emptyList(),
        prefill: DebugCallRecord? = null,
        /** 恢复会话时不切换顶层页、不抢焦点，避免启动时打断导航页。 */
        activate: Boolean = true,
        /** 会话恢复的面板布局快照；非 null 时新面板按它重建已开页与分屏树。 */
        persisted: DebugSessionStore.PersistedDebugTab? = null
    ) {
        val existing = debugTabs.firstOrNull { it.target == target }
        val existingInfo = existing?.info
        if (existing != null && existingInfo != null) {
            // 恢复会话时创建的轻量标签在首次打开时构造真实面板
            val panel = ensureDebugTabMaterialized(existing) ?: return
            debugPageTabs.select(existingInfo, activate)
            if (activate) selectTopPage(TopPage.DEBUG)
            // 历史记录打开已有的调试页：参数与脚本直接覆盖到当前面板
            prefill?.let { panel.applyHistoryRecord(it) }
            if (activate) panel.component.requestFocusInWindow()
            persistDebugSession()
            return
        }
        var tab: DebugTab? = null
        val panel = DebugNavigatorPanel(
            project = project,
            target = target,
            siblings = siblings,
            onSwitchTarget = { next -> tab?.let { switchDebugTabTarget(it, next, siblings) } },
            onClose = { tab?.let { closeDebugTab(it) } },
            // 标题与关闭由标签页头承担，面板内部不再重复一行
            showTitleRow = false,
            restoredLayout = persisted,
            onLayoutChanged = ::scheduleLayoutPersist,
            // 地址栏方法图标与标签页保持一致：编辑器 gutter 上的同一枚标记
            methodGutterIcon = gutterIconOf(target)
        )
        val created = DebugTab(panel, target, siblings)
        tab = created
        val info = tabInfo(panel.component, panel.tabTitle, debugTabIcon(target), target.displayName) {
            closeDebugTab(created)
        }
        created.info = info
        debugTabs.add(created)
        debugPageTabs.addTab(info)
        debugPageTabs.select(info, activate)
        updateDebugCards()
        if (activate) selectTopPage(TopPage.DEBUG)
        refreshTabActions()
        scheduleTabLayoutUpdate()
        prefill?.let { panel.applyHistoryRecord(it) }
        if (activate) panel.component.requestFocusInWindow()
        persistDebugSession()
    }

    /**
     * 确保标签对应的调试面板已经构造。
     *
     * 会话恢复只建立轻量标签；首次展示（切到 Debug 页、选中标签或重新打开）
     * 时才在 EDT 构造面板并按原布局快照恢复，其它未访问标签保持占位，避免启动
     * 时集中构造所有面板。
     */
    private fun ensureDebugTabMaterialized(tab: DebugTab): DebugNavigatorPanel? {
        tab.panel?.let { return it }
        if (disposed || project.isDisposed) {
            return null
        }
        val info = tab.info ?: return null
        val panel = DebugNavigatorPanel(
            project = project,
            target = tab.target,
            siblings = tab.siblings,
            onSwitchTarget = { next -> switchDebugTabTarget(tab, next, tab.siblings) },
            onClose = { closeDebugTab(tab) },
            showTitleRow = false,
            restoredLayout = tab.persisted,
            onLayoutChanged = ::scheduleLayoutPersist,
            methodGutterIcon = gutterIconOf(tab.target)
        )
        tab.panel = panel
        tab.persisted = null
        info.setComponent(panel.component)
        if (appliedLeftInset >= 0) {
            panel.alignContentLeftTo(appliedLeftInset)
        }
        scheduleTabLayoutUpdate()
        return panel
    }

    /** 构造当前选中调试标签的真实面板；选中的是容器日志等非调试页时返回 null。 */
    private fun materializeSelectedDebugTab(): DebugNavigatorPanel? {
        val info = debugPageTabs.selectedInfo ?: return null
        val tab = debugTabOf(info) ?: return null
        return ensureDebugTabMaterialized(tab)
    }

    /** 构造会话恢复用的轻量占位标签内容；只有被选中展示前才替换为真实面板。 */
    private fun debugTabPlaceholder(): JComponent =
        JPanel(BorderLayout()).apply {
            isOpaque = false
            add(LoadingHintLabel("Loading debug page…"), BorderLayout.CENTER)
        }

    /**
     * 按标签栏当前顺序返回调试页；容器日志页不纳入调试页列表。
     *
     * 拖动标签只改变 [debugPageTabs] 内部顺序，这里以标签栏为顺序来源，
     * 保证持久化与会话恢复都使用用户看到的顺序。
     */
    private fun orderedDebugTabs(): List<DebugTab> =
        orderDebugTabsByInfos(debugTabs, debugPageTabs.tabs) { it.info } ?: debugTabs

    /** 把 [debugTabs] 的顺序同步为标签栏当前顺序。 */
    private fun syncDebugTabOrder() {
        val ordered = orderDebugTabsByInfos(debugTabs, debugPageTabs.tabs) { it.info } ?: return
        debugTabs.clear()
        debugTabs.addAll(ordered)
    }

    /** 调试标签布局变化后合并持久化：去抖窗口内最多只有一个待写入。 */
    private var layoutPersistPending = false

    /**
     * 面板布局（开页/分屏/选中/分割比例）变化后延迟合并写入会话。
     *
     * 拖动分割条、切换窗格页是高频事件，只保留去抖窗口末尾的一次采集；
     * 恢复过程本身仍被 [restoringDebugSession] 抑制。
     */
    private fun scheduleLayoutPersist() {
        if (disposed || layoutPersistPending) {
            return
        }
        layoutPersistPending = true
        alarm.addRequest({
            layoutPersistPending = false
            if (!disposed) {
                persistDebugSession()
            }
        }, LAYOUT_PERSIST_DELAY_MS)
    }

    /**
     * 把打开的调试标签与选中项写入项目存储。
     *
     * 每次标签打开/关闭/切换、拖动排序以及选中变化后调用；恢复期间跳过，
     * 避免把逐个重建的中间状态写入存储。
     */
    private fun persistDebugSession() {
        if (disposed || restoringDebugSession) {
            return
        }
        // 尚未构造面板的恢复标签沿用原布局快照，避免为了保存会话提前构造全部面板
        val tabs = orderedDebugTabs().mapNotNull { tab ->
            tab.panel?.debugLayoutSnapshot() ?: tab.persisted
        }
        val selectedInfo = debugPageTabs.selectedInfo
        val selected = debugTabs.firstOrNull { it.info === selectedInfo }
        // 选中容器日志页时保留上一次选中的调试标签，恢复时仍能回到它
        val selectedKey = selected?.let { sessionKey(it.target) }
            ?: debugSessionStore.selectedTabKey()
        debugSessionStore.update(tabs, selectedKey)
    }

    /** 调试标签的持久化 key：模块 + 类名 + 方法签名 + Bean 名，同方法不同模块互不覆盖。 */
    private fun sessionKey(target: DebugTarget): String =
        "${target.moduleName}#${target.className}#${target.signature}" +
            // 同一方法的 proxy 与 bean 目标分开存标签，key 只在末尾追加
            target.beanName?.let { "#@it" }.orEmpty()

    /**
     * 恢复上次关闭时打开的调试标签与选中项。
     *
     * 必须在索引就绪后调用：先按顺序把保存的标签反查成当前 PSI 目标，
     * 再在 EDT 上建立轻量标签（Args 与 Script 由各自的项目存储按方法
     * 恢复）。真实面板延迟到切到 Debug 页或用户选择标签时才构造，避免启动
     * 时在 EDT 上集中重建所有调试页。恢复过程不切换顶层页，用户切到 Debug
     * 时即可看到上次的标签。
     */
    private fun restoreDebugSession() {
        if (disposed || project.isDisposed || debugTabs.isNotEmpty()) {
            return
        }
        val saved = debugSessionStore.tabs()
        if (saved.isEmpty()) {
            return
        }
        restoringDebugSession = true
        refreshDebugCards()
        val model = lastModel
        // submit 后后台线程执行前索引可能重新进入 dumb 模式（如 Maven 导入），
        // 此时 resolveSessionRequest 会抛 IndexNotReadyException；与 discoverContainers
        // 相同，用 null 哨兵触发智能模式重试
        ReadAction.nonBlocking<List<DebugPanelRequest>?> {
            if (DumbService.isDumb(project)) null
            else saved.mapNotNull { persisted -> resolveSessionRequest(persisted, model) }
        }.finishOnUiThread(ModalityState.nonModal()) { requests ->
            if (disposed || project.isDisposed) {
                return@finishOnUiThread
            }
            if (requests == null) {
                // 索引尚未就绪：等智能模式恢复后再重试
                restoringDebugSession = false
                refreshDebugCards()
                DumbService.getInstance(project).runWhenSmart {
                    if (!disposed) restoreDebugSession()
                }
                return@finishOnUiThread
            }
            // 恢复时只建立轻量标签，保留目标与布局快照；真实面板等切到 Debug 页
            // 或用户选择标签时再构造，避免启动阶段在 EDT 上集中创建所有调试页
            requests.forEach { request ->
                if (debugTabs.any { it.target == request.target }) {
                    return@forEach
                }
                val created = DebugTab(
                    panel = null,
                    target = request.target,
                    siblings = request.siblings,
                    persisted = request.persisted
                )
                val info = tabInfo(
                    debugTabPlaceholder(),
                    request.target.methodName,
                    debugTabIcon(request.target),
                    request.target.displayName
                ) {
                    closeDebugTab(created)
                }
                created.info = info
                debugTabs.add(created)
                debugPageTabs.addTab(info)
            }
            // 选中上次停在的标签；目标已失效时保留最后打开的一个
            val selectedTab = debugSessionStore.selectedTabKey()?.let { key ->
                debugTabs.firstOrNull { sessionKey(it.target) == key }
            } ?: debugTabs.lastOrNull()
            selectedTab?.info?.let { info -> debugPageTabs.select(info, false) }
            restoringDebugSession = false
            // 恢复期间用户可能已经切到 Debug 页，此时只构造当前选中的这一个面板
            if (currentTopPage == TopPage.DEBUG) {
                materializeSelectedDebugTab()
                scheduleTabLayoutUpdate()
            }
            refreshDebugCards()
            persistDebugSession()
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 在 read action 中把持久化标签定位回当前 PSI；类、方法或模块已不存在时跳过。 */
    private fun resolveSessionRequest(
        persisted: DebugSessionStore.PersistedDebugTab,
        model: LuckyNavigatorModel
    ): DebugPanelRequest? {
        val psiClass = JavaPsiFacade.getInstance(project)
            .findClass(persisted.className, GlobalSearchScope.allScope(project))
            ?: return null
        // 类名是组件类，方法可能继承自父接口
        val method = DebugMethodLocator.find(psiClass, persisted.methodName, persisted.parameterTypes)
            ?: return null
        val module = ModuleManager.getInstance(project)
            .findModuleByName(persisted.moduleName) ?: return null
        // beanName 非空时恢复容器单例模式（P4）；旧会话没有该字段，按代理目标重建
        val target = DebugTargetFactory.of(module, method, psiClass, persisted.beanName) ?: return null
        rememberDebugMethodIcon(target, method)
        val siblings = siblingApiMethods(model, method, psiClass)
            .filter { it.isValid }
            .mapNotNull { sibling ->
                DebugTargetFactory.of(module, sibling, psiClass, persisted.beanName)
                    ?.also { rememberDebugMethodIcon(it, sibling) }
            }
            .distinct()
        return DebugPanelRequest(target, siblings, persisted = persisted)
    }

    /** 页内切换目标：在原标签页位置重建面板，其它标签页不受影响。 */
    private fun switchDebugTabTarget(tab: DebugTab, next: DebugTarget, siblings: List<DebugTarget>) {
        val oldInfo = tab.info ?: return
        val index = debugPageTabs.getIndexOf(oldInfo)
        if (index < 0) {
            return
        }
        var replacement: DebugTab? = null
        val panel = DebugNavigatorPanel(
            project = project,
            target = next,
            siblings = siblings,
            onSwitchTarget = { other -> replacement?.let { switchDebugTabTarget(it, other, siblings) } },
            onClose = { replacement?.let { closeDebugTab(it) } },
            showTitleRow = false,
            // 切换目标后原布局不再适用，不传 restoredLayout；布局变化仍需去抖持久化
            onLayoutChanged = ::scheduleLayoutPersist,
            methodGutterIcon = gutterIconOf(next)
        )
        val created = DebugTab(panel, next, siblings)
        replacement = created
        val info = tabInfo(panel.component, panel.tabTitle, debugTabIcon(next), next.displayName) {
            closeDebugTab(created)
        }
        created.info = info
        val debugIndex = debugTabs.indexOf(tab)
        debugTabs.remove(tab)
        if (debugIndex >= 0) {
            debugTabs.add(debugIndex.coerceAtMost(debugTabs.size), created)
        } else {
            debugTabs.add(created)
        }
        debugPageTabs.removeTab(oldInfo)
        debugPageTabs.addTab(info, index.coerceAtMost(debugPageTabs.tabCount))
        debugPageTabs.select(info, true)
        syncDebugTabOrder()
        selectTopPage(TopPage.DEBUG)
        scheduleTabLayoutUpdate()
        refreshTabActions()
        tab.panel?.let(Disposer::dispose)
        panel.component.requestFocusInWindow()
        persistDebugSession()
    }

    /**
     * 在标签栏中打开容器日志页。
     *
     * 日志按模块一页：重复打开同一个模块时选中现有页，切换模块时替换旧页。
     */
    private fun showContainerLogs(moduleName: String) {
        if (disposed || project.isDisposed) {
            return
        }
        val existing = logPanel
        if (existing != null && existing.moduleName == moduleName) {
            logPanelInfo?.let {
                debugPageTabs.select(it, true)
                selectTopPage(TopPage.DEBUG)
            }
            return
        }
        if (existing != null) {
            closeContainerLogs()
        }
        val panel = ContainerLogPanel(project, moduleName, onClose = ::closeContainerLogs, embedded = true)
        logPanel = panel
        // 标签页用日志图标 + 服务名，图标与右键「View Container Logs」入口保持一致
        val info = tabInfo(panel.component, moduleName, AllIcons.Debugger.Console, "Container logs of module $moduleName") {
            closeContainerLogs()
        }
        logPanelInfo = info
        debugPageTabs.addTab(info)
        debugPageTabs.select(info, true)
        updateDebugCards()
        selectTopPage(TopPage.DEBUG)
        refreshTabActions()
        scheduleTabLayoutUpdate()
        panel.component.requestFocusInWindow()
    }

    /** 关闭调试页；导航页标签始终保留，其它标签页不受影响。 */
    private fun closeDebugTab(tab: DebugTab) {
        val info = tab.info ?: return
        if (!debugTabs.remove(tab)) {
            return
        }
        debugPageTabs.removeTab(info)
        tab.panel?.let(Disposer::dispose)
        updateDebugCards()
        scheduleTabLayoutUpdate()
        persistDebugSession()
    }

    /** 关闭容器日志页。 */
    private fun closeContainerLogs() {
        val current = logPanel ?: return
        logPanel = null
        val info = logPanelInfo
        logPanelInfo = null
        if (info != null) {
            debugPageTabs.removeTab(info)
        }
        Disposer.dispose(current)
        updateDebugCards()
        scheduleTabLayoutUpdate()
    }

    /** 有调试页时切到子标签栏卡片；没有时按加载状态展示提示，否则显示占位提示。 */
    private fun updateDebugCards() {
        val loadingText = debugLoadingText()
        val card = when {
            debugPageTabs.tabCount > 0 -> DEBUG_TABS_CARD
            loadingText != null -> {
                debugLoadingHint.text = loadingText
                DEBUG_LOADING_CARD
            }

            else -> DEBUG_EMPTY_CARD
        }
        (debugCards.layout as CardLayout).show(debugCards, card)
        debugCards.revalidate()
        debugCards.repaint()
        // 标签增删的统一出口：最后一个调试页关闭后清掉容器条目的残留选中
        updateContainerSelection()
    }

    /** 调试页无标签时展示的加载提示文案；没有加载中的事项时返回 null。 */
    private fun debugLoadingText(): String? = when {
        pendingDebugOpens.get() > 0 -> "Opening the debug page…"
        restoringDebugSession -> "Restoring debug session…"
        DumbService.isDumb(project) ->
            "Indexing in progress. The view will refresh automatically…"

        refreshing && lastModel.projects.isEmpty() -> "Scanning Lucky components…"
        else -> null
    }

    /** 在 EDT 上刷新调试页加载状态；后台线程调用时切回 EDT。 */
    private fun refreshDebugCards() {
        if (disposed) {
            return
        }
        if (SwingUtilities.isEventDispatchThread()) {
            applyDebugLoadingState()
        } else {
            ApplicationManager.getApplication().invokeLater {
                if (!disposed) {
                    applyDebugLoadingState()
                }
            }
        }
    }

    /** 同步调试页卡片与历史页加载提示条；必须在 EDT 上调用。 */
    private fun applyDebugLoadingState() {
        updateDebugCards()
        historyPanel?.setLoadingHint(
            if (pendingDebugOpens.get() > 0) "Opening the debug page…" else null
        )
    }

    /** 后台解析调试目标开始：在调试页（或历史页）展示打开提示。 */
    private fun beginDebugOpen() {
        pendingDebugOpens.incrementAndGet()
        refreshDebugCards()
    }

    /** 后台解析调试目标结束：计数归零后恢复调试页原有卡片。 */
    private fun endDebugOpen() {
        if (pendingDebugOpens.decrementAndGet() < 0) {
            pendingDebugOpens.set(0)
        }
        refreshDebugCards()
    }

    /** 切换顶层页签：更新内容卡片、按钮选中态，并把焦点交给新页内容。 */
    private fun selectTopPage(page: TopPage) {
        val changed = currentTopPage != page
        currentTopPage = page
        (topPages.layout as CardLayout).show(topPages, page.card)
        navigatorButton.selected = page == TopPage.NAVIGATOR
        debugButton.selected = page == TopPage.DEBUG
        favoritesButton.selected = page == TopPage.FAVORITES
        historyButton.selected = page == TopPage.HISTORY
        when (page) {
            TopPage.NAVIGATOR -> searchField.requestFocusInWindow()
            TopPage.DEBUG -> {
                // 恢复的轻量标签首次显示前构造选中的真实面板
                materializeSelectedDebugTab()
                updateDebugCards()
                debugPageTabs.selectedInfo?.component?.requestFocusInWindow()
                // 调试页刚显示时子标签栏才有真实宽度，布局后重新应用左缩进
                scheduleTabLayoutUpdate()
            }

            TopPage.FAVORITES -> showFavoritesPage()
            TopPage.HISTORY -> showHistoryPage()
        }
        // 展开/折叠只属于导航页：切页后立即重建标题栏动作，不等 toolbar 周期刷新
        if (changed) {
            refreshTitleActions()
        }
    }

    /**
     * 显示 Favorites 页：面板尚未创建时先展示加载提示，并在当前事件结束后再创建。
     *
     * 收藏面板构造会读取项目存储并重建整棵收藏树，延迟到首次切页，避免拖慢
     * 工具窗首屏构建。
     */
    private fun showFavoritesPage() {
        val panel = favoritesPanel
        if (panel != null) {
            panel.onShown()
            return
        }
        (favoritesHost.layout as CardLayout).show(favoritesHost, FAVORITES_LOADING_CARD)
        favoritesHost.revalidate()
        favoritesHost.repaint()
        SwingUtilities.invokeLater {
            if (disposed || currentTopPage != TopPage.FAVORITES) {
                return@invokeLater
            }
            ensureFavoritesPanel()?.onShown()
            refreshTitleActions()
        }
    }

    /** 延迟创建收藏页；已创建时直接返回现有实例。 */
    private fun ensureFavoritesPanel(): LuckyFavoritesPanel? {
        if (disposed || project.isDisposed) {
            return null
        }
        favoritesPanel?.let { return it }
        val created = LuckyFavoritesPanel(
            project,
            onOpenItem = ::openFavoriteItem,
            onJumpToSource = ::jumpToFavoriteSource
        )
        favoritesPanel = created
        favoritesHost.add(created.component, FAVORITES_PANEL_CARD)
        (favoritesHost.layout as CardLayout).show(favoritesHost, FAVORITES_PANEL_CARD)
        favoritesHost.revalidate()
        favoritesHost.repaint()
        return created
    }

    /**
     * 显示 History 页：面板尚未创建时先展示加载提示，并在当前事件结束后再创建。
     *
     * 历史存储与详情面板都在 EDT 上同步构建；先让加载提示完成绘制，避免
     * 首次切换页面时出现空白等待。
     */
    private fun showHistoryPage() {
        val panel = historyPanel
        if (panel != null) {
            panel.onShown()
            return
        }
        (historyHost.layout as CardLayout).show(historyHost, HISTORY_LOADING_CARD)
        historyHost.revalidate()
        historyHost.repaint()
        SwingUtilities.invokeLater {
            if (disposed || currentTopPage != TopPage.HISTORY) {
                return@invokeLater
            }
            ensureHistoryPanel()?.onShown()
            refreshTitleActions()
        }
    }

    /** 延迟创建调用记录页；已创建时直接返回现有实例。 */
    private fun ensureHistoryPanel(): DebugCallHistoryPanel? {
        if (disposed || project.isDisposed) {
            return null
        }
        historyPanel?.let { return it }
        val created = DebugCallHistoryPanel(project, ::openHistoryRecord)
        historyPanel = created
        historyHost.add(created.component, HISTORY_PANEL_CARD)
        (historyHost.layout as CardLayout).show(historyHost, HISTORY_PANEL_CARD)
        historyHost.revalidate()
        historyHost.repaint()
        return created
    }

    /** 标题栏动作：刷新与展开/折叠只对导航/调试数据有意义，记录页保留跳转与设置。 */
    private fun refreshTitleActions() {
        val actions = ArrayList<AnAction>(5)
        if (currentTopPage != TopPage.HISTORY) {
            actions += RefreshAction()
        }
        actions += JumpToSourceAction()
        if (currentTopPage == TopPage.NAVIGATOR) {
            actions += ExpandAllNavigatorAction()
            actions += CollapseAllNavigatorAction()
        }
        actions += SettingsAction()
        toolWindow.setTitleActions(actions)
    }

    /** 顶层四个固定页签的卡片名。 */
    private enum class TopPage(val card: String) {
        NAVIGATOR(NAVIGATOR_CARD),
        DEBUG(DEBUG_CARD),
        FAVORITES(FAVORITES_CARD),
        HISTORY(HISTORY_CARD)
    }

    /** 布局完成后再同步左缩进与标签动作：标签增删时宽度还未分配。 */
    private fun scheduleTabLayoutUpdate() {
        SwingUtilities.invokeLater {
            if (!disposed) {
                // 标签布局完成后才知道 Method 标签页的真实左边缘
                applyDebugLeftInset()
                refreshTabActions()
            }
        }
    }

    /**
     * 统一调试页各区块的左边缘：以第一个调试标签（Method 标签页）的实际左边缘为准。
     *
     * 顶部容器条目、方法展示胶囊、Args 标题与 Result/Logs 标签页共用同一缩进；
     * 平台标签的内边距随 IDE 版本与 DPI 变化，写死像素会再次错位，因此布局完成后
     * 读取标签组件的真实位置。
     */
    private fun applyDebugLeftInset() {
        val inset = methodTabLeftInset()
        if (inset != appliedLeftInset) {
            appliedLeftInset = inset
            containerBarContent.border = EmptyBorder(
                Insets(
                    JBUI.scale(CONTAINER_BAR_PADDING_Y),
                    inset,
                    JBUI.scale(CONTAINER_BAR_PADDING_Y),
                    JBUI.scale(CONTAINER_BAR_PADDING_X)
                )
            )
            containerBarContent.revalidate()
            containerBarContent.repaint()
        }
        // 新建调试页与切换目标后的面板也要同步；面板内对相同缩进直接返回
        debugTabs.forEach { it.panel?.alignContentLeftTo(inset) }
    }

    /** 第一个调试标签的左边缘（相对工具窗内容原点）；标签未布局时退回默认缩进。 */
    private fun methodTabLeftInset(): Int {
        val fallback = JBUI.scale(DEBUG_LEFT_INSET_FALLBACK)
        val tabs = debugPageTabs as? JBTabsImpl ?: return fallback
        if (tabs.tabCount == 0) return fallback
        // 平台标签实现可能随版本变化（新老 IDE 加载同一份插件），
        // 取不到实测值时退回固定缩进而不是抛错
        return runCatching {
            val label = tabs.getTabLabel(tabs.getTabAt(0))
            if (label.width <= 0) fallback
            else SwingUtilities.convertPoint(label, 0, 0, component).x.coerceAtLeast(0)
        }.getOrDefault(fallback)
    }

    /**
     * 立即刷新标签内动作按钮。
     *
     * 关闭图标的显隐由动作的 update 回调根据鼠标位置决定，这里强制平台
     * 重新执行一次 update，让新加/重建的标签立即进入正确状态。
     */
    private fun refreshTabActions() {
        val tabs = debugPageTabs as? JBTabsImpl ?: return
        tabs.updateTabActions(true)
    }

    /** 安装关闭图标的悬停跟踪；无图形环境的测试不需要鼠标事件。 */
    private fun installCloseIconTracking() {
        try {
            Toolkit.getDefaultToolkit().addAWTEventListener(
                closeIconHoverTracker,
                AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK
            )
            closeIconTrackingInstalled = true
        } catch (ignored: HeadlessException) {
            // headless 测试环境没有 Toolkit
        }
    }

    /**
     * 合并刷新关闭图标，放到事件队列末尾执行。
     *
     * 图标由关闭动作的 update 按鼠标位置实时决定；选择变化、标签移动和
     * 平台重建动作面板后都要重新触发 update，否则图标会停留在旧状态。
     */
    private fun scheduleTabCloseIconRefresh() {
        if (closeIconRefreshPending || disposed) {
            return
        }
        closeIconRefreshPending = true
        SwingUtilities.invokeLater {
            closeIconRefreshPending = false
            if (!disposed) {
                refreshTabActions()
            }
        }
    }

    /**
     * 关闭图标的兜底轮询。
     *
     * 平台重建动作面板的时机不完全由我们的代码控制（选中、动作刷新、外观
     * 变化都可能触发），轮询能保证即使重建发生在最后一次鼠标事件之后，
     * 关闭图标也会恢复为未悬停不绘制。
     */
    private fun scheduleCloseIconPoll() {
        alarm.addRequest({
            if (!disposed) {
                if (debugPageTabs.tabCount > 0) {
                    refreshTabActions()
                }
                scheduleCloseIconPoll()
            }
        }, CLOSE_ICON_POLL_INTERVAL_MS)
    }

    /** 指针是否位于 [info] 对应标签内；标签尚未布局或指针不可用时返回 false。 */
    private fun isPointerOverTab(info: TabInfo): Boolean {
        if (disposed) {
            return false
        }
        val tabs = debugPageTabs as? JBTabsImpl ?: return false
        val label = tabs.getTabLabel(info) ?: return false
        if (!tabs.component.isShowing || !label.isShowing) {
            return false
        }
        val pointer = MouseInfo.getPointerInfo()?.location ?: return false
        val local = Point(pointer)
        SwingUtilities.convertPointFromScreen(local, label)
        return local.x >= 0 && local.y >= 0 && local.x < label.width && local.y < label.height
    }

    // ---------------------------------------------------------------------------------------------
    // 调试子标签右键菜单
    // ---------------------------------------------------------------------------------------------

    /**
     * 调试子标签的右键菜单。
     *
     * 由 [JBTabs.setPopupGroup] 在平台弹出标签菜单时按当前右键的 [TabInfo]
     * 动态构建，菜单的位置、弹出时机与关闭行为都由标签栏统一管理。
     *
     * 关闭系列沿用平台编辑器标签的菜单命名；调试页没有编辑器式的“修改”状态，
     * 全部页都视为未修改，因此 `Close Unmodified Tabs` 与 `Close All Tabs` 等价。
     */
    private fun debugTabPopupGroup(info: TabInfo): DefaultActionGroup {
        val index = debugPageTabs.getIndexOf(info)
        val group = DefaultActionGroup()
        if (index < 0) {
            return group
        }
        val debugTab = debugTabOf(info)
        val target = debugTab?.target
        val infos = (0 until debugPageTabs.tabCount).map { debugPageTabs.getTabAt(it) }

        group.add(
            platformAction("Close", shortcut = KeyStroke.getKeyStroke(KeyEvent.VK_F4, InputEvent.CTRL_DOWN_MASK)) {
                closeDebugPage(info)
            }
        )
        group.add(platformAction("Close Other Tabs", enabled = infos.size > 1) {
            closeDebugPages(infos.filter { it != info })
        })
        group.add(platformAction("Close All Tabs") { closeDebugPages(infos) })
        group.add(platformAction("Close Unmodified Tabs") { closeDebugPages(infos) })
        group.add(
            platformAction("Close Tabs to the Left", enabled = index > 0) {
                closeDebugPages(infos.take(index))
            }
        )
        group.add(
            platformAction("Close Tabs to the Right", enabled = index < infos.size - 1) {
                closeDebugPages(infos.drop(index + 1))
            }
        )
        group.add(Separator.getInstance())
        group.add(platformAction("Copy Path/Reference...") { copyDebugReference(info) })
        group.add(
            platformAction(
                "Add to Favorites...",
                icon = LuckyIcons.Favorites,
                enabled = target != null
            ) {
                target?.let(::showAddToFavoritesMenuForTarget)
            }
        )
        group.add(
            platformAction(
                "Show Call History",
                icon = LuckyIcons.History,
                enabled = target != null
            ) {
                target?.let(::showMethodCallHistory)
            }
        )
        val timeoutPanel = debugTab?.let(::ensureDebugTabMaterialized)
        val timeoutSeconds = timeoutPanel?.timeoutSeconds()
        group.add(
            platformAction(
                if (timeoutSeconds != null) "Set Debug Timeout... (${timeoutSeconds}s)" else "Set Debug Timeout...",
                enabled = timeoutPanel != null
            ) {
                timeoutPanel?.let(::editDebugTimeout)
            }
        )
        group.add(Separator.getInstance())
        group.add(
            platformAction(
                "Jump to Source",
                shortcut = KeyStroke.getKeyStroke(KeyEvent.VK_F4, 0),
                enabled = target != null
            ) {
                target?.let { jumpToSource(it) }
            }
        )
        return group
    }

    /**
     * 平台动作：菜单由 [ActionManager] 生成，勾选列、图标列、快捷键列、
     * 分隔线与悬停样式都与 IDE 原生弹出菜单保持一致。
     */
    private fun platformAction(
        text: String,
        icon: Icon? = null,
        enabled: Boolean = true,
        shortcut: KeyStroke? = null,
        description: String? = null,
        action: () -> Unit
    ): AnAction = object : AnAction(text, description, icon) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(event: AnActionEvent) {
            // 2026.3 禁止直接修改 templatePresentation 的 enabled/visible，
            // 动作状态只能在每次更新事件的 presentation 上设置
            event.presentation.isEnabled = enabled
            event.presentation.isVisible = true
            if (description != null) {
                event.presentation.description = description
            }
        }

        override fun actionPerformed(event: AnActionEvent) = action()
    }.apply {
        if (shortcut != null) {
            shortcutSet = CustomShortcutSet(shortcut)
        }
    }

    /** 右键标签对应的调试页；容器日志页返回 null。 */
    private fun debugTabOf(info: TabInfo): DebugTab? = debugTabs.firstOrNull { it.info == info }

    /**
     * 右键「Show Call History」：切到 History 页并只看当前方法的调用记录。
     *
     * 页面切换与选中最新记录都由 History 页自身完成；历史为空时也会进入
     * 空状态提示，方便用户确认该方法确实还没执行过。
     */
    private fun showMethodCallHistory(target: DebugTarget) {
        if (disposed || project.isDisposed) {
            return
        }
        ensureHistoryPanel()?.showMethodHistory(target)
        selectTopPage(TopPage.HISTORY)
    }

    /**
     * 导航树右键「Show Call History」：切到 History 页并只看当前方法的调用记录。
     *
     * 过滤所需的参数类型与 [DebugTarget.parameterTypes] 一致，按声明视角擦除；
     * 类型解析依赖 PSI，放到后台 read action 完成后再切页。
     */
    private fun showNavigatorMethodHistory(item: LuckyItemNode.Api) {
        val method = item.element as? PsiMethod ?: return
        val owner = item.ownerClass?.takeIf { it.isValid } ?: method.containingClass
        ReadAction.nonBlocking<DebugCallMethodFilter?> {
            if (!method.isValid) return@nonBlocking null
            val psiClass = owner?.takeIf { it.isValid } ?: return@nonBlocking null
            val className = psiClass.qualifiedName ?: return@nonBlocking null
            val parameterTypes = method.parameterList.parameters.map {
                LuckyGenericTypes.erasedTypeName(it.type)
            }
            DebugCallMethodFilter(className, method.name, parameterTypes)
        }.finishOnUiThread(ModalityState.nonModal()) { filter ->
            if (disposed || project.isDisposed || filter == null) {
                return@finishOnUiThread
            }
            ensureHistoryPanel()?.showMethodHistory(filter.className, filter.methodName, filter.parameterTypes)
            selectTopPage(TopPage.HISTORY)
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /** 关闭一个调试子标签：调试页与容器日志页走各自的关闭流程。 */
    private fun closeDebugPage(info: TabInfo) {
        debugTabOf(info)?.let {
            closeDebugTab(it)
            return
        }
        if (logPanelInfo == info) {
            closeContainerLogs()
        }
    }

    /** 按右键时的标签快照成批关闭，避免边遍历边移除导致漏关。 */
    private fun closeDebugPages(infos: List<TabInfo>) {
        batchClosingDebugTabs = true
        try {
            infos.forEach { closeDebugPage(it) }
        } finally {
            batchClosingDebugTabs = false
        }
        if (currentTopPage == TopPage.DEBUG && !disposed) {
            materializeSelectedDebugTab()
        }
    }

    /** 复制当前调试页的引用（类#方法）；容器日志页复制模块名。 */
    private fun copyDebugReference(info: TabInfo) {
        val reference = debugTabOf(info)?.target?.displayName
            ?: logPanel?.takeIf { logPanelInfo == info }?.moduleName
            ?: return
        CopyPasteManager.getInstance().setContents(StringSelection(reference))
    }

    /**
     * 右键「Set Debug Timeout...」：输入并保存当前方法的调用超时（秒）。
     *
     * 输入框内校验取值范围，非法值不关闭对话框；保存后下一次执行生效。
     */
    private fun editDebugTimeout(panel: DebugNavigatorPanel) {
        if (disposed || project.isDisposed) {
            return
        }
        val input = Messages.showInputDialog(
            project,
            "Timeout for ${panel.target.displayName} (seconds):",
            "Set Debug Timeout",
            null,
            panel.timeoutSeconds().toString(),
            timeoutInputValidator()
        ) ?: return
        input.trim().toIntOrNull()?.let(panel::setTimeoutSeconds)
    }

    /** 超时输入框校验：1~3600 的整数秒，方法级与全局设置共用。 */
    private fun timeoutInputValidator(): InputValidatorEx = object : InputValidatorEx {
        override fun getErrorText(inputString: String?): String? {
            val seconds = inputString?.trim()?.toIntOrNull()
            return if (seconds == null || seconds !in DEBUG_TIMEOUT_SECONDS_RANGE) {
                "Enter a whole number of seconds between " +
                    "${DEBUG_TIMEOUT_SECONDS_RANGE.first} and ${DEBUG_TIMEOUT_SECONDS_RANGE.last}."
            } else {
                null
            }
        }

        override fun checkInput(inputString: String?): Boolean = getErrorText(inputString) == null

        override fun canClose(inputString: String?): Boolean = checkInput(inputString)
    }

    /**
     * 跳到调试页对应方法的源码。
     *
     * [DebugTarget] 只保存类名与方法名，这里在 read action 中反查 PSI：
     * 同名方法多于一个时按参数个数与类型名收窄，仍无法区分时取第一个。
     */
    private fun jumpToSource(target: DebugTarget) {
        if (disposed || project.isDisposed) {
            return
        }
        ReadAction.nonBlocking<PsiMethod?> {
            findDebugMethod(target)
        }.finishOnUiThread(ModalityState.nonModal()) { method ->
            if (method != null && !disposed && !project.isDisposed && method.isValid) {
                navigate(method)
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 按调试目标反查接口方法。
     *
     * 类可能来自当前模块的源码，也可能来自依赖 jar：查找范围取目标模块的
     * 依赖与库，模块已不存在时退回全项目范围。类名是组件类，方法可能继承
     * 自父接口，同名重载按参数擦除类型精确匹配（见 [DebugMethodLocator]）。
     */
    private fun findDebugMethod(target: DebugTarget): PsiMethod? {
        val module = ModuleManager.getInstance(project).findModuleByName(target.moduleName)
        val scope = if (module == null) {
            GlobalSearchScope.allScope(project)
        } else {
            GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module)
        }
        val psiClass = JavaPsiFacade.getInstance(project)
            .findClass(target.className, scope) ?: return null
        return DebugMethodLocator.find(
            psiClass,
            target.methodName,
            // 组件视角才能区分继承方法的同名重载；定位器内部会回退到声明视角
            target.displayParameterTypes
        )
    }

    /** 可关闭的标签页：标题由 JBTabs 绘制，关闭动作渲染在标签右侧。 */
    private fun tabInfo(
        component: JComponent,
        title: String,
        icon: Icon?,
        tooltip: String?,
        onClose: () -> Unit
    ): TabInfo {
        val info = TabInfo(component)
            .setText(title)
            .setIcon(icon)
            .setTooltipText(tooltip)
        info.setTabLabelActions(DefaultActionGroup(closeTabAction(info, onClose)), TAB_ACTIONS_PLACE)
        return info
    }

    /**
     * 顶层页签按钮：图标 + 文字，自绘圆角块背景。
     *
     * 悬停显示灰色块、选中显示与 Result/Logs 标签一致的选中块，图标始终
     * 保持原样；宽度随标题文字自适应。平台 JBTabs 没有可替换的标签绘制
     * 入口，顶层固定页签用轻量自绘实现。
     */
    private inner class TopPageButton(
        private val normalIcon: Icon,
        private val text: String,
        tooltip: String,
        private val onClick: () -> Unit
    ) : JComponent() {

        var selected = false
            set(value) {
                if (field != value) {
                    field = value
                    repaint()
                }
            }

        private var hovered = false

        /** 完整宽度（图标 + 文字 + 左右内边距）。 */
        val fullSize: Dimension
            get() = preferredButtonSize()

        /** 精简宽度：只保留图标与内边距；窗口变窄时四个页签仍能完整展示。 */
        val compactSize: Dimension
            get() = Dimension(
                normalIcon.iconWidth + JBUI.scale(TOP_PAGE_BUTTON_PADDING_X * 2),
                JBUI.scale(TOP_PAGE_BUTTON_SIZE)
            )

        /** 当前宽度是否足以绘制文字；页签栏放不下全部文字时统一退化为纯图标。 */
        var textVisible = true
            set(value) {
                if (field != value) {
                    field = value
                    repaint()
                }
            }

        init {
            isOpaque = false
            isFocusable = true
            toolTipText = tooltip
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            preferredSize = fullSize
            minimumSize = compactSize
            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(event: MouseEvent) {
                    hovered = true
                    repaint()
                }

                override fun mouseExited(event: MouseEvent) {
                    hovered = false
                    repaint()
                }

                override fun mouseClicked(event: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(event)) {
                        onClick()
                    }
                }
            })
            inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "lucky.topPage.activate")
            actionMap.put(
                "lucky.topPage.activate",
                object : AbstractAction() {
                    override fun actionPerformed(event: java.awt.event.ActionEvent) = onClick()
                }
            )
        }

        /** 图标 + 间距 + 文字 + 左右内边距；高度沿用顶层页签的图标按钮高度。 */
        private fun preferredButtonSize(): Dimension {
            val metrics = getFontMetrics(UIUtil.getLabelFont())
            val width = normalIcon.iconWidth +
                JBUI.scale(TOP_PAGE_ICON_TEXT_GAP) +
                metrics.stringWidth(text) +
                JBUI.scale(TOP_PAGE_BUTTON_PADDING_X * 2)
            return Dimension(width, JBUI.scale(TOP_PAGE_BUTTON_SIZE))
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val arc = JBUI.scale(SelectedTabStyle.arc).toFloat()
                // 与描边共用同一形状，半像素偏移让圆角边缘不发虚
                val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
                val background = when {
                    selected -> SelectedTabStyle.background
                    hovered -> TOP_PAGE_HOVER_BACKGROUND
                    else -> null
                }
                if (background != null) {
                    g2.color = background
                    g2.fill(shape)
                }
                if (selected) {
                    g2.color = SelectedTabStyle.border
                    g2.stroke = BasicStroke(1f)
                    g2.draw(shape)
                }
                // 空间充足时图标与文字整体水平居中；窄窗口只画图标
                g2.font = UIUtil.getLabelFont()
                val metrics = g2.fontMetrics
                val gap = JBUI.scale(TOP_PAGE_ICON_TEXT_GAP)
                if (textVisible) {
                    val contentWidth = normalIcon.iconWidth + gap + metrics.stringWidth(text)
                    val startX = (width - contentWidth) / 2
                    normalIcon.paintIcon(this, g2, startX, (height - normalIcon.iconHeight) / 2)
                    g2.color = UIUtil.getLabelForeground()
                    g2.drawString(
                        text,
                        startX + normalIcon.iconWidth + gap,
                        (height - metrics.height) / 2 + metrics.ascent
                    )
                } else {
                    normalIcon.paintIcon(
                        this,
                        g2,
                        (width - normalIcon.iconWidth) / 2,
                        (height - normalIcon.iconHeight) / 2
                    )
                }
            } finally {
                g2.dispose()
            }
        }
    }

    /**
     * 顶层页签栏布局：单行左对齐，空间不足时整体退化为纯图标。
     *
     * 宽度足够时每个页签按「图标 + 文字」的首选宽度展示；放不下全部
     * 文字时统一换成纯图标并收紧间距，四个页签始终完整可见（名称由
     * tooltip 提示），不会再折行后被裁掉。图标态与文字态的切换带滞回
     * 缓冲，窗口拖动停在临界宽度附近时不会来回闪烁。
     */
    private class TopPageBarLayout : LayoutManager {

        /** 上一次布局是否处于纯图标态；用于给临界宽度加滞回缓冲。 */
        private var compact = false

        override fun addLayoutComponent(name: String?, comp: Component?) = Unit

        override fun removeLayoutComponent(comp: Component?) = Unit

        override fun preferredLayoutSize(parent: Container): Dimension =
            barSize(parent, JBUI.scale(TOP_PAGE_BUTTON_GAP)) { button -> button.fullSize }

        override fun minimumLayoutSize(parent: Container): Dimension =
            barSize(parent, JBUI.scale(TOP_PAGE_BUTTON_GAP_COMPACT)) { button -> button.compactSize }

        override fun layoutContainer(parent: Container) {
            val buttons = parent.components.filterIsInstance<TopPageButton>()
            // 尺寸尚未确定（如工具窗重新停靠的过渡帧）时保持上一次布局，避免闪一帧图标态
            if (buttons.isEmpty() || parent.width <= 0) {
                return
            }
            val insets = parent.insets
            val fullGap = JBUI.scale(TOP_PAGE_BUTTON_GAP)
            val compactGap = JBUI.scale(TOP_PAGE_BUTTON_GAP_COMPACT)
            val innerWidth = parent.width - insets.left - insets.right
            val fullWidth = buttons.sumOf { it.fullSize.width } + fullGap * (buttons.size - 1)
            val compactWidth = buttons.sumOf { it.compactSize.width } + compactGap * (buttons.size - 1)
            // 齿轮菜单「Compact Mode」开启后无视宽度，始终只展示图标
            val forceCompact = LuckyHttpClientSettings.getInstance().isTopPageCompactMode
            // 放不下全部文字时整排退化为图标；恢复文字多留一段缓冲，避免临界宽度反复切换
            val useText = !forceCompact && TopPageBarSizing.useText(
                innerWidth, fullWidth, compact, JBUI.scale(TOP_PAGE_BAR_HYSTERESIS)
            )
            compact = !useText
            val gap = if (useText) fullGap else compactGap
            val available = innerWidth - gap * (buttons.size - 1)
            var x = insets.left
            for (button in buttons) {
                button.textVisible = useText
                val width = when {
                    useText -> button.fullSize.width
                    compactWidth <= innerWidth -> button.compactSize.width
                    // 极端窄窗口：均分可用宽度，保证每个页签都留有可点击区域
                    else -> maxOf(JBUI.scale(1), available / buttons.size)
                }
                button.setBounds(x, insets.top, width, button.fullSize.height)
                x += width + gap
            }
        }

        /** 页签栏在指定间距与尺寸策略下的首选大小。 */
        private fun barSize(
            parent: Container,
            gap: Int,
            sizeOf: (TopPageButton) -> Dimension
        ): Dimension {
            val insets = parent.insets
            val buttons = parent.components.filterIsInstance<TopPageButton>()
            val gaps = gap * (buttons.size - 1).coerceAtLeast(0)
            val width = buttons.sumOf { sizeOf(it).width } + gaps + insets.left + insets.right
            val height = (buttons.maxOfOrNull { sizeOf(it).height } ?: 0) + insets.top + insets.bottom
            return Dimension(width, height)
        }
    }

    /**
     * 标签页上的关闭动作：平台以图标按钮形式绘制在标签右侧。
     *
     * 模板图标是透明的，只在指针位于对应标签内时由 [update] 换成可见的 ×。
     * 图标切换不改变标签宽度，也不依赖动作面板的 autoHide 标记，因此平台
     * 重建动作面板后仍能保持“未悬停不显示”，不会出现全部显示或闪烁。
     */
    private fun closeTabAction(info: TabInfo, onClose: () -> Unit): AnAction {
        return object : AnAction("Close", "Close tab", EmptyTabActionIcon) {
            // 标签动作面板只收集 EDT 线程的动作，BGT 会被过滤掉不显示
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun update(event: AnActionEvent) {
                event.presentation.icon =
                    if (isPointerOverTab(info)) CloseTabIcon else EmptyTabActionIcon
            }

            override fun actionPerformed(event: AnActionEvent) {
                onClose()
            }
        }
    }

    /** Debug 页中的调试子标签标题；供测试验证多标签页互不覆盖。 */
    internal fun debugTabTitlesForTest(): List<String> =
        (0 until debugPageTabs.tabCount).map { debugPageTabs.getTabAt(it).text }

    /** 顶层当前选中的页签标题；供测试确认默认页与调试自动切换。 */
    internal fun selectedTopPageForTest(): String = when {
        navigatorButton.selected -> NAVIGATOR_TAB_TITLE
        debugButton.selected -> DEBUG_TAB_TITLE
        favoritesButton.selected -> FAVORITES_TAB_TITLE
        else -> HISTORY_TAB_TITLE
    }

    /** 点击位置命中的行；行尾空白回退到最近行，见 [navigatorRowAt]。 */
    private fun rowPathAt(x: Int, y: Int): TreePath? = navigatorRowAt(tree, x, y)

    /** 点击是否落在该行渲染内容右侧的空白尾段：折叠后原预览位置就落在这里。 */
    private fun isCommentTailMissingAt(x: Int, treePath: TreePath): Boolean {
        val bounds = tree.getPathBounds(treePath) ?: return false
        // 内容宽度取渲染器首选宽度：部分 LAF 会把行 bounds 拉满视口
        return x >= bounds.x + renderer.preferredSize.width
    }

    /** 行关联的注释；没有注释时返回 null。 */
    private fun commentOf(node: DefaultMutableTreeNode): LuckyComment? =
        when (val data = node.userObject) {
            is NodeData.Item -> data.node.comment
            is NodeData.Component -> data.node.comment
            else -> null
        }

    /**
     * 按被点击行配置渲染器，返回行内 x 偏移。
     *
     * JTree 的双击/单击事件不会先配置行渲染器，这里手动调用一次
     * `getTreeCellRendererComponent` 让片段坐标与被点击行一致；行不可见
     * 或尚未布局时返回 null。
     */
    private fun configureRow(
        node: DefaultMutableTreeNode,
        treePath: TreePath,
        xInTree: Int
    ): Int? {
        val row = tree.getRowForPath(treePath)
        val bounds = tree.getPathBounds(treePath)
        if (row < 0 || bounds == null) {
            return null
        }
        renderer.getTreeCellRendererComponent(
            tree,
            node,
            tree.isRowSelected(row),
            tree.isExpanded(treePath),
            node.isLeaf,
            row,
            true
        )
        return xInTree - bounds.x
    }

    /**
     * path 片段的单击行为：折叠组切换展开/收起，可导航片段打开源码。
     *
     * 返回 true 表示事件已被 path 消费，不再触发整行激活。
     */
    private fun handlePathClick(
        segment: LuckyPathSegment,
        node: DefaultMutableTreeNode,
        clickCount: Int
    ): Boolean {
        val fold = segment.fold
        if (fold != null) {
            if (clickCount == 1) {
                if (!expandedFolds.remove(fold.id)) {
                    expandedFolds += fold.id
                }
                treeModel.nodeChanged(node)
            }
            return true
        }
        val navigation = segment.navigation
        if (navigation != null) {
            if (clickCount == 1 && navigation.isValid) {
                navigate(navigation)
            }
            // 单击 path 打开配置；双击 path 继续交给整行激活（跳转源码）
            return clickCount == 1
        }
        return false
    }

    /** 单击注释开关：默认展开显示定长预览，折叠后只显示 `#`。 */
    private fun toggleComment(node: DefaultMutableTreeNode) {
        val comment = commentOf(node) ?: return
        if (!collapsedComments.remove(comment.key)) {
            collapsedComments += comment.key
        }
        treeModel.nodeChanged(node)
    }

    private fun installKeyboardHandler() {
        tree.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "lucky.navigate")
        tree.actionMap.put(
            "lucky.navigate",
            object : AbstractAction() {
                override fun actionPerformed(event: java.awt.event.ActionEvent) {
                    val path: TreePath = tree.selectionPath ?: return
                    activate((path.lastPathComponent as? DefaultMutableTreeNode)?.userObject)
                }
            }
        )
    }

    /** 双击组件/接口/函数跳转到源码；元素已失效时重建树。 */
    private fun activate(data: Any?) {
        val element = when (data) {
            is NodeData.Component -> data.node.psiClass
            is NodeData.Item -> data.node.element
            else -> null
        } ?: return
        if (!element.isValid) {
            refresh()
            return
        }
        navigate(element)
    }

    /**
     * 解析导航描述符会读取 stub/索引；依赖 jar 的类还要查找 source mirror，
     * 不能在 EDT 上执行。这里在后台 read action 中取描述符，再回到 EDT 打开文件。
     */
    private fun navigate(element: PsiElement) {
        ReadAction.nonBlocking<Navigatable?> {
            if (disposed || project.isDisposed || !element.isValid) {
                null
            } else {
                // 库元素解析 source mirror 时会读取 sources.jar 的源码内容；
                // VFS 记录损坏时 getDescriptor 会抛 InvalidRecordIdException，
                // 任其冒泡会变成 "IDE error occurred" 弹窗。失败时退回打开
                // 声明所在的 class 文件，保证跳转可用。
                runCatching { PsiNavigationSupport.getInstance().getDescriptor(element) }
                    .onFailure {
                        if (it is ProcessCanceledException) throw it
                        LOG.warn(
                            "Cannot resolve source navigation for $element, " +
                                "open the class file instead",
                            it
                        )
                    }
                    .getOrNull()
                    ?: classFileDescriptorOf(element)
            }
        }.finishOnUiThread(ModalityState.nonModal()) { descriptor ->
            if (!disposed && !project.isDisposed) {
                ensureMainWindow()
                runCatching { descriptor?.navigate(true) }
                    .onFailure { LOG.warn("Cannot navigate to the selected Lucky element", it) }
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    /**
     * 将编辑器当前分屏窗口切换到第一个（主）组，确保后续 navigate 在默认位置打开。
     *
     * 用户分屏后，平台默认在当前聚焦的 EditorWindow 中打开文件；
     * 通过 [FileEditorManagerEx] 公开 API 把 currentWindow 置为首位，
     * 使跳转始终落在主编辑器组。
     */
    private fun ensureMainWindow() {
        val manager = FileEditorManagerEx.getInstanceEx(project)
        val windows = manager.windows ?: return
        if (windows.size < 2) return
        val first = windows[0] ?: return
        if (manager.currentWindow !== first) {
            manager.currentWindow = first
        }
    }

    /** 源码镜像不可用时的兜底：打开声明所在的文件（库中即 jar 内的 class 文件）。 */
    private fun classFileDescriptorOf(element: PsiElement): Navigatable? {
        val file = runCatching { element.containingFile?.virtualFile }.getOrNull() ?: return null
        return OpenFileDescriptor(project, file)
    }

    private fun onPsiChanged() {
        if (disposed || !toolWindow.isVisible) {
            return
        }
        val stamp = LuckyModificationTrackers.structure(project).modificationCount
        val configStamp = LuckyModificationTrackers.configFiles(project).modificationCount
        val rootsStamp = LuckyModificationTrackers.roots(project)
        if (stamp == lastStamp && configStamp == lastConfigStamp && rootsStamp == lastRootsStamp) {
            return
        }
        val rootsChanged = rootsStamp != lastRootsStamp
        val configChanged = configStamp != lastConfigStamp
        // 结构变化正常由 structureTracker 监听器驱动；轮询只在没有排队刷新时兜底，
        // 避免连续输入期间每 1.5 秒重置防抖并强制刷新一次。
        if (rootsChanged || configChanged) {
            scheduleAutomaticRefresh(forceFull = true)
        } else if (navigatorRefreshAlarm.isEmpty) {
            scheduleAutomaticRefresh()
        }
        // 模块/依赖变化可能带来新的主类，重新探测可运行容器
        if (rootsChanged) {
            discoverContainers()
        }
    }

    /**
     * PSI 写线程的结构变化回调。
     *
     * 合并为每个 EDT 轮次一次调度；真正的刷新由 [navigatorRefreshAlarm]
     * 防抖，连续输入只在停手后执行一次增量刷新。
     */
    private fun onStructureChanged() {
        if (disposed || !structureEventPending.compareAndSet(false, true)) {
            return
        }
        ApplicationManager.getApplication().invokeLater {
            structureEventPending.set(false)
            if (!disposed) {
                scheduleAutomaticRefresh()
            }
        }
    }

    /** 防抖调度一次自动刷新；[forceFull] 用于配置/根变化，需全量重扫。 */
    private fun scheduleAutomaticRefresh(forceFull: Boolean = false) {
        if (disposed || !toolWindow.isVisible) {
            return
        }
        if (forceFull) {
            pendingFullRefresh = true
            pendingDirtyModules.clear()
        }
        navigatorRefreshAlarm.cancelAllRequests()
        navigatorRefreshAlarm.addRequest(
            { if (!disposed) performAutomaticRefresh() },
            NAVIGATOR_REFRESH_DELAY_MS
        )
    }

    /** 防抖到期后的自动刷新：取脏文件映射模块，无法映射时回退全量。 */
    private fun performAutomaticRefresh() {
        if (disposed || !toolWindow.isVisible) {
            return
        }
        val full = pendingFullRefresh
        pendingFullRefresh = false
        val state = structureTracker.consumeDirtyState()
        if (full || state.all) {
            pendingDirtyModules.clear()
            refreshInternal(null)
            return
        }
        refreshInternal(resolveDirtyModules(state.files))
    }

    /**
     * 脏文件 → 模块名。
     *
     * 任一文件无法映射模块时返回 null，回退全量重建；空集合表示本周期
     * 没有声明结构变化，模型签名相同时会直接跳过渲染。
     */
    private fun resolveDirtyModules(files: Set<VirtualFile>): Set<String>? {
        if (files.isEmpty()) {
            return emptySet()
        }
        val index = ProjectFileIndex.getInstance(project)
        val modules = HashSet<String>()
        for (file in files) {
            val module = index.getModuleForFile(file) ?: return null
            modules += module.name
        }
        return modules
    }

    /**
     * 周期性检查声明结构、配置文件与项目根版本号。
     *
     * 结构变化主要由 [LuckyStructureTracker] 的事件监听驱动；轮询只在没有
     * 排队刷新时兜底（例如监听注册前的初始化阶段），并负责配置/依赖变化。
     * 面板不可见时不触发重建。
     */
    private fun scheduleStampCheck() {
        alarm.addRequest(
            {
                if (!disposed) {
                    onPsiChanged()
                    scheduleStampCheck()
                }
            },
            STAMP_CHECK_DELAY_MS
        )
    }

    /** 标题栏「Jump to Source」：跳转到当前页选中项的源码位置。 */
    private inner class JumpToSourceAction : AnAction(
        "Jump to Source",
        "Open the source of the selected component, method, or debug target",
        AllIcons.General.Locate
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(event: AnActionEvent) {
            val data = selectedNodeData()
            event.presentation.isEnabled = !DumbService.isDumb(project) && when (currentTopPage) {
                TopPage.NAVIGATOR -> data is NodeData.Component || data is NodeData.Item
                TopPage.DEBUG -> selectedDebugTarget() != null
                TopPage.FAVORITES -> favoritesPanel?.selectedFavorite() != null
                TopPage.HISTORY -> historyPanel?.selectedRecord() != null
            }
        }

        override fun actionPerformed(event: AnActionEvent) {
            when (currentTopPage) {
                TopPage.NAVIGATOR -> activate(selectedNodeData())
                TopPage.DEBUG -> selectedDebugTarget()?.let { jumpToSource(it) }
                TopPage.FAVORITES -> favoritesPanel?.jumpToSourceSelected()
                TopPage.HISTORY -> historyPanel?.selectedRecord()?.let { openHistoryRecord(it) }
            }
        }
    }

    /** 导航树当前选中节点的数据；没有选中时返回 null。 */
    private fun selectedNodeData(): Any? =
        (tree.selectionPath?.lastPathComponent as? DefaultMutableTreeNode)?.userObject

    /** 调试页当前子标签的目标；选中的是容器日志页或没有调试页时返回 null。 */
    private fun selectedDebugTarget(): DebugTarget? =
        debugPageTabs.selectedInfo?.let { debugTabOf(it)?.target }

    private inner class RefreshAction : AnAction(
        "Refresh",
        "Rescan Lucky components",
        refreshIcon
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(event: AnActionEvent) {
            // toolbar 重建动作后仍拿同一个旋转图标实例，动画不会中断
            event.presentation.icon = refreshIcon
        }

        override fun actionPerformed(event: AnActionEvent) {
            // 收藏页只刷新本地收藏树，不触发导航/容器重扫
            if (currentTopPage == TopPage.FAVORITES) {
                (favoritesPanel ?: ensureFavoritesPanel())?.onShown()
                return
            }
            invalidateScans()
            refresh()
            discoverContainers()
        }
    }

    /**
     * 展开/折叠按钮的可见性：只对导航树有意义，切到调试页时隐藏。
     * 标题栏 toolbar 会周期性刷新 presentation，切页后很快同步。
     */
    private fun updateTreeActionPresentation(event: AnActionEvent) {
        val navigatorActive = currentTopPage == TopPage.NAVIGATOR
        event.presentation.isVisible = navigatorActive
        event.presentation.isEnabled = navigatorActive && tree.rowCount > 0
    }

    /** 标题栏「Expand All」：展开导航树全部节点，并记住展开状态。 */
    private inner class ExpandAllNavigatorAction : AnAction(
        "Expand All",
        "Expand all nodes in the navigator tree",
        AllIcons.Actions.Expandall
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(event: AnActionEvent) = updateTreeActionPresentation(event)

        override fun actionPerformed(event: AnActionEvent) {
            var row = 0
            while (row < tree.rowCount) {
                tree.expandRow(row)
                row++
            }
            expandedKeys = collectExpandedKeys()
        }
    }

    /** 标题栏「Collapse All」：折叠导航树全部节点，只保留顶层项目行。 */
    private inner class CollapseAllNavigatorAction : AnAction(
        "Collapse All",
        "Collapse all nodes in the navigator tree",
        AllIcons.Actions.Collapseall
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(event: AnActionEvent) = updateTreeActionPresentation(event)

        override fun actionPerformed(event: AnActionEvent) {
            var row = tree.rowCount - 1
            while (row >= 0) {
                tree.collapseRow(row)
                row--
            }
            expandedKeys = collectExpandedKeys()
            tree.repaint()
        }
    }

    /** 标题栏齿轮：点击弹出设置菜单；图标与提示词保持原有渲染。 */
    private inner class SettingsAction : AnAction(
        "Navigator Settings",
        "Navigator settings",
        AllIcons.General.GearPlain
    ) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(event: AnActionEvent) {
            if (disposed || project.isDisposed) {
                return
            }
            // 工具栏按钮的输入事件是 MouseEvent，component 即齿轮按钮
            val anchor = (event.inputEvent as? MouseEvent)?.component
                ?: (event.inputEvent?.source as? Component)
                ?: return
            showSettingsPopup(anchor)
        }
    }

    /**
     * 齿轮菜单：包名展示开关、全局调试超时与本插件设置页入口。
     *
     * 使用平台 [DefaultActionGroup] + [ActionManager] 生成弹出菜单，勾选开关
     * 用 [ToggleAction] 呈现，与 IDE 原生菜单的勾选列和悬停样式一致。
     *
     * 弹窗的数据上下文固定为面板根组件，而不是只把标题栏按钮当锚点使用：
     * 菜单展开期间平台会重建标题栏按钮（Windows 上尤其明显），旧按钮脱离
     * 显示层级后，平台会以 “target component is not showing” 为由跳过菜单项
     * 动作，表现为点击没反应。面板根组件常驻显示，不受标题栏重建影响。
     */
    private fun showSettingsPopup(anchor: Component) {
        val settings = LuckyHttpClientSettings.getInstance()
        val timeoutStore = DebugTimeoutStore.getInstance(project)
        val group = DefaultActionGroup()
        group.add(
            object : ToggleAction("Show Package Names") {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

                override fun isSelected(event: AnActionEvent): Boolean = settings.isShowPackageNames

                override fun setSelected(event: AnActionEvent, state: Boolean) {
                    settings.isShowPackageNames = state
                    renderFiltered()
                }
            }
        )
        // 包名展示模式子菜单：仅在开启包名展示时可用，二选一（平铺展开 / 树结构）
        val modeGroup = object : DefaultActionGroup("Package Names Display", true) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun update(event: AnActionEvent) {
                event.presentation.isEnabledAndVisible = settings.isShowPackageNames
            }
        }
        modeGroup.add(packageModeToggle("Flatten", LuckyPackageNamesMode.FLATTEN, settings))
        modeGroup.add(packageModeToggle("Tree", LuckyPackageNamesMode.TREE, settings))
        group.add(modeGroup)
        group.add(
            object : ToggleAction(
                "Compact Mode",
                "Show the top tabs as icons only",
                null
            ) {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

                override fun isSelected(event: AnActionEvent): Boolean = settings.isTopPageCompactMode

                override fun setSelected(event: AnActionEvent, state: Boolean) {
                    settings.isTopPageCompactMode = state
                    // 重新布局页签栏：布局读取该开关决定是否强制纯图标态
                    topPageBar.revalidate()
                }
            }
        )
        group.add(Separator.getInstance())
        group.add(
            platformAction(
                "Set Global Debug Timeout... (${timeoutStore.globalTimeoutSeconds()}s)"
            ) { editGlobalDebugTimeout() }
        )
        group.add(Separator.getInstance())
        group.add(
            platformAction("Lucky Settings...") { openLuckyHttpClientSettings() }
        )
        group.add(
            platformAction("Lucky Color Settings...") { openLuckyColorSettings() }
        )
        val popup = ActionManager.getInstance()
            .createActionPopupMenu(SETTINGS_POPUP_PLACE, group)
        popup.setTargetComponent(component)
        popup.component.show(anchor, 0, anchor.height)
    }

    /** 齿轮菜单「Show Package Names」子菜单里的单项：选中即切换包名展示模式。 */
    private fun packageModeToggle(
        label: String,
        mode: LuckyPackageNamesMode,
        settings: LuckyHttpClientSettings
    ): ToggleAction = object : ToggleAction(label) {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun isSelected(event: AnActionEvent): Boolean = settings.packageNamesMode == mode

        override fun setSelected(event: AnActionEvent, state: Boolean) {
            // 单选语义：再次点击当前项不取消，只接受选中动作
            if (!state) {
                return
            }
            settings.packageNamesMode = mode
            renderFiltered()
        }
    }

    /** 齿轮菜单「Lucky Settings...」：打开 Settings | Tools | Lucky。 */
    private fun openLuckyHttpClientSettings() {
        if (disposed || project.isDisposed) {
            return
        }
        ShowSettingsUtil.getInstance()
            .showSettingsDialog(project, LuckyHttpClientConfigurable::class.java)
    }

    /**
     * 齿轮菜单「Lucky Color Settings...」：打开
     * Settings | Editor | Color Scheme | Lucky。
     *
     * 颜色方案子页是平台 `ColorAndFontOptions` 的动态子配置项，不能按显示名
     * 打开：Tools 页与本页显示名相同，且 2024.1 按对象身份选中树节点，必须
     * 拿到设置树中的真实实例。平台公开的谓词重载会遍历真实配置项树定位
     * 实例并交给对话框选中，不依赖平台内部类的版本差异。
     */
    private fun openLuckyColorSettings() {
        if (disposed || project.isDisposed) {
            return
        }
        val target = Predicate<Configurable> { configurable ->
            configurable is SearchableConfigurable &&
                configurable.displayName == SpelColorSettingsPage.DISPLAY_NAME &&
                configurable.id.startsWith(COLOR_PAGE_CONFIGURABLE_ID_PREFIX)
        }
        ShowSettingsUtil.getInstance().showSettingsDialog(project, target, null)
    }

    /**
     * 齿轮菜单「Set Global Debug Timeout...」：输入并保存全局默认超时（秒）。
     *
     * 方法级超时优先于该值；保存后对所有未单独设置超时的方法生效。
     */
    private fun editGlobalDebugTimeout() {
        if (disposed || project.isDisposed) {
            return
        }
        val store = DebugTimeoutStore.getInstance(project)
        val input = Messages.showInputDialog(
            project,
            "Timeout for methods without a per-method setting (seconds):",
            "Set Global Debug Timeout",
            null,
            store.globalTimeoutSeconds().toString(),
            timeoutInputValidator()
        ) ?: return
        input.trim().toIntOrNull()?.let(store::putGlobalTimeoutSeconds)
    }

    // ---------------------------------------------------------------------------------------------
    // 节点与渲染
    // ---------------------------------------------------------------------------------------------

    /** 项目行图标：已连接调试会话时整个文件夹图标换成 Debug 小虫子，否则为文件夹 + 右下角容器状态方块。 */
    private fun moduleNodeIcon(moduleName: String): Icon = containerModuleIcon(
        containerStateForIcon(moduleName),
        containerDebugOf(moduleName)
    )

    /**
     * Spring Beans 容器节点图标：优先用 Spring 插件的 Bean 图标（绿圆斜线），
     * 与 Project 视图的 Bean 类行保持一致；社区版没有 Spring 插件时回退类图标。
     */
    private fun springRootIcon(): Icon = springBeanPluginIcon ?: AllIcons.Nodes.Class

    /** 反射读取 `SpringApiIcons.SpringBean`；只加载 Spring 插件的图标类，不触发模型 API。 */
    private val springBeanPluginIcon: Icon? by lazy {
        runCatching {
            Class.forName("com.intellij.spring.SpringApiIcons", false, javaClass.classLoader)
                .getField("SpringBean")
                .get(null) as? Icon
        }.getOrNull()
    }

    /**
     * 分组行图标：按组件类型取插件自绘图标（每组不同色，靠形状+颜色区分），
     * 未知类型回退文件夹。注解自定义 group 标题时图标仍跟随 kind。
     */
    private fun groupIconFor(kind: LuckyGroupKind): Icon = when (kind) {
        LuckyGroupKind.STD_CLIENT -> LuckyIcons.GroupStd
        LuckyGroupKind.API -> LuckyIcons.GroupHttp
        LuckyGroupKind.DATABASE -> LuckyIcons.GroupDb
        LuckyGroupKind.FUNCTION -> LuckyIcons.GroupFunction
        LuckyGroupKind.CONFIG -> LuckyIcons.GroupConfig
        // 容器内的 spring 分组已扁平化不渲染；这里命中的是 jar 内的框架 Bean 分组
        LuckyGroupKind.SPRING_BEAN -> springRootIcon()
        else -> AllIcons.Nodes.Folder
    }

    /** 图标渲染用的轻量状态查询：只读 volatile 字段，避免每帧复制容器日志。 */
    private fun containerStateForIcon(moduleName: String): DebugContainerService.State? =
        containerService.statuses().firstOrNull { it.moduleName == moduleName }?.state

    /** 模块容器当前是否已连接调试会话；只读 volatile 标记，树行渲染每帧都会调用。 */
    private fun containerDebugOf(moduleName: String): Boolean =
        containerService.statuses().firstOrNull { it.moduleName == moduleName }?.debugActive == true

    /** 导航树右键收藏的目标节点：组件行或接口方法行。 */
    private sealed interface FavoriteTarget {
        data class Component(val component: LuckyComponentNode) : FavoriteTarget
        data class Api(val item: LuckyItemNode.Api) : FavoriteTarget
    }

    private sealed class NodeData {
        data class Project(val node: LuckyProjectNode) : NodeData()
        data class Group(val project: String, val group: LuckyGroupNode) : NodeData()
        data class Package(
            val project: String,
            val groupTitle: String,
            val node: LuckyPackageNode
        ) : NodeData()

        /** 树形包名模式下的包段节点：`fullPath` 为到该段为止的完整包名。 */
        data class PackageSeg(
            val project: String,
            val groupTitle: String,
            val fullPath: String,
            val shortName: String,
            val componentCount: Int,
            /** 段末完整对应的包节点（懒加载展开时定位待推导的包）；合并段无对应包时为 null。 */
            val pkg: LuckyPackageNode? = null
        ) : NodeData()

        data class Component(val project: String, val node: LuckyComponentNode) : NodeData()
        data class Item(val node: LuckyItemNode) : NodeData()
        data class Message(val text: String) : NodeData()
    }

    private inner class NodeRenderer : LuckyRichLineRenderer() {

        override val expandedFolds: Set<String> get() = this@LuckyNavigatorPanel.expandedFolds

        override val collapsedComments: Set<String> get() = this@LuckyNavigatorPanel.collapsedComments

        override val searchTerms: List<String> get() = searchField.queries

        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ) {
            resetRichLine()
            val data = (value as? DefaultMutableTreeNode)?.userObject ?: return
            when (data) {
                is NodeData.Project -> {
                    icon = when (data.node.kind) {
                        LuckyProjectKind.MODULE -> moduleNodeIcon(data.node.name)
                        LuckyProjectKind.LIBRARY -> AllIcons.Nodes.PpLib
                        LuckyProjectKind.JAR -> AllIcons.Nodes.PpJar
                        LuckyProjectKind.SPRING_BEANS -> springRootIcon()
                    }
                    appendHighlighted(data.node.name, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    // 调试状态改由项目图标右下角的 Debug 小虫子角标表达，不再追加紫色文字
                    val debug = data.node.kind == LuckyProjectKind.MODULE &&
                        containerDebugOf(data.node.name)
                    if (data.node.componentCount > 0) {
                        append("  ${data.node.componentCount}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    }
                    toolTipText = when (data.node.kind) {
                        LuckyProjectKind.MODULE ->
                            if (debug) "${data.node.name} (Debug mode)" else data.node.name
                        LuckyProjectKind.LIBRARY -> "Lucky components from dependency jars (framework built-ins and third-party extensions)"
                        LuckyProjectKind.JAR -> "Lucky components from this dependency"
                        LuckyProjectKind.SPRING_BEANS ->
                            "Spring container beans (real singletons, invoked via getBean)"
                    }
                }

                is NodeData.Group -> {
                    icon = groupIconFor(data.group.kind)
                    appendHighlighted(data.group.title, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    append("  ${data.group.componentCount}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }

                is NodeData.Package -> {
                    icon = AllIcons.Nodes.Package
                    appendHighlighted(data.node.name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    append("  ${data.node.componentCount}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    toolTipText = data.node.name
                }

                is NodeData.PackageSeg -> {
                    icon = AllIcons.Nodes.Package
                    appendHighlighted(data.shortName, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    append("  ${data.componentCount}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    toolTipText = data.fullPath
                }

                is NodeData.Component -> {
                    icon = data.node.icon ?: ComponentIconResolver.icon() ?: AllIcons.Nodes.Class
                    appendHighlighted(data.node.title, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    val baseUrl = data.node.baseUrl
                    val subtitle = data.node.subtitle?.takeIf { it.isNotEmpty() }
                    // baseUrl 与接口 path 走同一条富文本链路；关闭包名后仍保留
                    when {
                        baseUrl != null -> {
                            append("  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                            appendRichPath(baseUrl)
                        }

                        subtitle != null && (showPackageNames || !isPackageSubtitle(data.node)) -> {
                            append("  ", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                            appendHighlighted(subtitle, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                        }
                    }
                    toolTipText = data.node.qualifiedName
                    appendRichComment(data.node.comment)
                }

                is NodeData.Item -> when (val item = data.node) {
                    is LuckyItemNode.Api -> {
                        val signature = item.signature
                        if (signature != null) {
                            // 方法图标取其他插件在方法行 gutter 上的标记（建模时采集）
                            icon = item.icon ?: AllIcons.Nodes.Method
                            appendHighlighted(signature, REGULAR_ATTRIBUTES)
                            toolTipText = signature
                        } else {
                            // HTTP 徽标优先；非 HTTP 方法回退到 gutter/通用方法图标
                            icon = LuckyIcons.httpMethod(item.httpMethod)
                                ?: item.icon
                                ?: AllIcons.Nodes.Method
                            appendHighlighted(item.name, REGULAR_ATTRIBUTES)
                            val path = item.path
                            if (path != null) {
                                append("  ", GRAYED_ATTRIBUTES)
                                appendRichPath(path)
                            } else {
                                item.subtitle?.let {
                                    append("  ", GRAYED_ATTRIBUTES)
                                    appendHighlighted(it, GRAYED_ATTRIBUTES)
                                }
                            }
                            toolTipText = listOfNotNull(item.httpMethod, item.subtitle).joinToString(" ")
                        }
                        // 继承方法标注声明类，与自身声明的方法区分
                        val declaredIn = item.declaredIn
                        if (declaredIn != null) {
                            append("  ← ", GRAYED_ATTRIBUTES)
                            appendHighlighted(declaredIn, GRAYED_ATTRIBUTES)
                            toolTipText = listOfNotNull(
                                toolTipText?.takeIf { it.isNotEmpty() },
                                "Inherited from $declaredIn"
                            ).joinToString("\n")
                        }
                        appendRichComment(item.comment)
                    }

                    is LuckyItemNode.Function -> {
                        icon = item.icon ?: AllIcons.Nodes.Method
                        appendHighlighted(item.name, REGULAR_ATTRIBUTES)
                        item.subtitle?.let {
                            append("  ", GRAYED_ATTRIBUTES)
                            appendHighlighted(it, GRAYED_ATTRIBUTES)
                        }
                        appendRichComment(item.comment)
                        toolTipText = item.subtitle?.let { "${item.name} $it" } ?: item.name
                    }
                }

                is NodeData.Message -> {
                    icon = null
                    append(data.text, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
            }
        }
    }

    private companion object {
        private const val STAMP_CHECK_DELAY_MS = 1500

        /** 懒加载在途任务超时：超过后视为已被平台取消，允许重新调度。 */
        private const val NODE_LOAD_STALE_MS = 15_000L

        /** 搜索第二段单次渲染最多调度的深层加载组件数。 */
        private const val MAX_SEARCH_DEEP_LOAD = 200

        /**
         * 声明变化的防抖窗口。
         *
         * 明显长于 SpelRuntimeSymbols / StdHttpClientIndex 的 1 秒后台重建，
         * 既保证导航构建时读到新快照，也让连续编辑声明/注解时只在停手后
         * 刷新一次，避免打断输入。
         */
        private const val NAVIGATOR_REFRESH_DELAY_MS = 5000L

        /** 右键菜单中的调试入口：与调试面板执行按钮同一枚小飞机图标。 */
        private val DEBUG_ICON: Icon = LuckyIcons.Send

        /** 方法行右键菜单项的文字。 */
        private const val DEBUG_METHOD_TOOLTIP = "Debug Method"
        private const val ADD_TO_FAVORITES = "Add to Favorites..."

        /** 收藏成功通知组；与 plugin.xml 中 notificationGroup 的 id 保持一致。 */
        private const val NOTIFICATION_GROUP_ID = "Lucky.HttpClient.Notifications"

        /** 依赖 jar 方法的模块子菜单标题与空状态文案。 */
        private const val DEBUG_WITH_LABEL = "Debug With"
        private const val NO_DEBUG_MODULE = "No module depends on this library"

        /** 项目行容器动作图标：尺寸、图标之间的间距、与选区右端的留白（逻辑像素）。 */
        private const val ACTION_ICON_SIZE = 16
        private const val ACTION_ICON_GAP = 6
        private const val ACTION_CONTENT_GAP = 8

        /** 容器栏：内边距、电源按钮尺寸与呼吸动效参数（逻辑像素/毫秒）。 */
        private const val CONTAINER_BAR_PADDING_X = 6
        private const val CONTAINER_BAR_PADDING_Y = 2
        private const val CONTAINER_ICON_GAP = 4
        private const val CONTAINER_POWER_SIZE = 22
        private const val POWER_ARC_SIZE = 12
        private const val POWER_PULSE_INTERVAL_MS = 60
        private const val POWER_PULSE_SPEED = 0.35
        private const val CONTAINER_NAME_MAX_CHARS = 22

        /** 容器条目：内边距（逻辑像素），保持紧凑不撑大背景框。 */
        private const val CONTAINER_CHIP_PADDING_X = 6
        private const val CONTAINER_CHIP_PADDING_Y = 2

        /** 容器条目未选中时的深色底色；选中态统一由 [SelectedTabStyle] 提供。 */
        private val CONTAINER_CHIP_BACKGROUND: Color = JBColor(0xDDE1E8, 0x35373B)

        /** 行尾图标与竖直滚动条之间、以及滚动条宽度未知时的默认值（逻辑像素）。 */
        private const val ACTION_SCROLLBAR_GAP = 6
        private const val DEFAULT_SCROLLBAR_WIDTH = 14

        /** 过渡态转圈：经典 8 帧进度图标与帧间隔（毫秒）。 */
        private val SPINNER_FRAMES = arrayOf(
            AllIcons.Process.Step_1,
            AllIcons.Process.Step_2,
            AllIcons.Process.Step_3,
            AllIcons.Process.Step_4,
            AllIcons.Process.Step_5,
            AllIcons.Process.Step_6,
            AllIcons.Process.Step_7,
            AllIcons.Process.Step_8
        )
        private const val SPINNER_FRAME_MS = 90

        /** 项目图标状态方块呼吸动画的帧间隔（毫秒）。 */
        private const val BADGE_PULSE_INTERVAL_MS = 60

        /** 顶层固定标签的标题与提示；界面文案保持英文。 */
        private const val NAVIGATOR_TAB_TITLE = "Navigator"
        private const val NAVIGATOR_TAB_TOOLTIP = "Browse Lucky components and APIs"
        private const val DEBUG_TAB_TITLE = "Debug"
        private const val DEBUG_TAB_TOOLTIP = "All API debug pages and container logs"
        private const val FAVORITES_TAB_TITLE = "Favorites"
        private const val FAVORITES_TAB_TOOLTIP = "Organize favorite APIs into colored folders"
        private const val HISTORY_TAB_TITLE = "History"
        private const val HISTORY_TAB_TOOLTIP = "Recently invoked methods with their arguments and results"

        /** 顶层内容卡片名。 */
        private const val NAVIGATOR_CARD = "navigator"
        private const val DEBUG_CARD = "debug"
        private const val FAVORITES_CARD = "favorites"
        private const val HISTORY_CARD = "history"

        /** 顶层图标页签：按钮高度、按钮间距、左右内边距与图标文字间距（逻辑像素）。 */
        private const val TOP_PAGE_BUTTON_SIZE = 24
        private const val TOP_PAGE_BUTTON_GAP = 3
        /** 纯图标态的页签间距：没有文字时视觉更紧凑。 */
        private const val TOP_PAGE_BUTTON_GAP_COMPACT = 1
        private const val TOP_PAGE_BUTTON_PADDING_X = 8
        private const val TOP_PAGE_ICON_TEXT_GAP = 4

        /** 纯图标态恢复文字所需的额外宽度：阈值处留缓冲，拖动窗口时不会来回切换。 */
        private const val TOP_PAGE_BAR_HYSTERESIS = 12

        /** 顶层页签悬停底色；选中态统一由 [SelectedTabStyle] 提供。 */
        private val TOP_PAGE_HOVER_BACKGROUND = JBColor(Color(0xE9EBEE), Color(0x3F4248))

        /** Debug 页在占位提示、加载提示与调试子标签栏之间切换的卡片名。 */
        private const val DEBUG_EMPTY_CARD = "empty"
        private const val DEBUG_LOADING_CARD = "loading"
        private const val DEBUG_TABS_CARD = "tabs"

        /** Favorites/History 页首次创建前的加载提示卡片与真实面板卡片名。 */
        private const val FAVORITES_LOADING_CARD = "favoritesLoading"
        private const val FAVORITES_PANEL_CARD = "favoritesPanel"
        private const val HISTORY_LOADING_CARD = "historyLoading"
        private const val HISTORY_PANEL_CARD = "historyPanel"

        /** 调试标签页动作（关闭）的 place；只影响标签内动作按钮。 */
        private const val TAB_ACTIONS_PLACE = "LuckyNavigatorTabs"

        /** 调试标签尚未完成布局时的统一左缩进回退值（逻辑像素）。 */
        private const val DEBUG_LEFT_INSET_FALLBACK = 6

        /** 关闭图标兜底轮询间隔（毫秒）。 */
        private const val CLOSE_ICON_POLL_INTERVAL_MS = 1000

        /** 面板布局变化后合并写入会话的去抖窗口。 */
        private const val LAYOUT_PERSIST_DELAY_MS = 800

        /** 调试方法的调用超时范围（秒）；输入框与菜单展示共用。 */
        private val DEBUG_TIMEOUT_SECONDS_RANGE = 1..3600

        private val REGULAR_ATTRIBUTES: SimpleTextAttributes = SimpleTextAttributes.REGULAR_ATTRIBUTES

        private val GRAYED_ATTRIBUTES: SimpleTextAttributes = SimpleTextAttributes.GRAYED_ATTRIBUTES
    }
}

/**
 * 调试子标签的选中块绘制：跳过平台的下划线样式，改画 Result 标签的圆角块。
 *
 * 选中块由 [SingleTabPainterAdapter] 调用；这里不复用父类实现，
 * 避免在其基础上多画一条下划线。
 */
private object ResultStyleTabPainter : JBDefaultTabPainter() {

    override fun paintSelectedTab(
        position: JBTabsPosition,
        g: Graphics2D,
        rect: Rectangle,
        borderThickness: Int,
        tabColor: Color?,
        isActive: Boolean,
        isHovered: Boolean
    ) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            val arc = JBUI.scale(SelectedTabStyle.arc).toFloat()
            // 半像素偏移让 1px 描边落在整像素上，圆角边缘不发虚
            val shape = RoundRectangle2D.Float(
                rect.x + 0.5f, rect.y + 0.5f, rect.width - 1f, rect.height - 1f, arc, arc
            )
            g2.color = SelectedTabStyle.background
            g2.fill(shape)
            g2.color = SelectedTabStyle.border
            g2.stroke = BasicStroke(1f)
            g2.draw(shape)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * 标签背景绘制适配器：单标签选中时也画选中块。
 *
 * 平台 [com.intellij.ui.tabs.impl.DefaultTabPainterAdapter] 仅在可见标签多于一个时
 * 调用 [JBTabPainter.paintSelectedTab]，只有一个调试页时标签会被画成未选中；
 * 这里去掉数量限制，其余参数与平台保持一致。
 */
private class SingleTabPainterAdapter(
    private val painter: JBTabPainter
) : TabPainterAdapter {

    override val tabPainter: JBTabPainter get() = painter

    override fun paintBackground(label: TabLabel, g: Graphics, tabs: JBTabsImpl) {
        try {
            val info = label.info
            val selected = info == tabs.selectedInfo
            // 单标签时平台会禁用悬停效果，这里保持一致
            val hovered = tabs.isHoveredTab(label) && tabs.tabCount > 1
            val active = tabs.isActiveTabs(info)
            val g2 = g.create() as Graphics2D
            try {
                val rect = Rectangle(0, 0, label.width, label.height)
                // 2026.x 移除了 getPosition()，只保留 getTabsPosition()；两者在 241 都存在
                val position = tabs.tabsPosition
                if (selected) {
                    painter.paintSelectedTab(
                        position, g2, rect, tabs.borderThickness,
                        info.tabColor, active, hovered
                    )
                } else {
                    painter.paintTab(
                        position, g2, rect, tabs.borderThickness,
                        info.tabColor, active, hovered
                    )
                }
            } finally {
                g2.dispose()
            }
        } catch (ignored: LinkageError) {
            // 绘制路径每帧执行：平台 API 跨版本变化时跳过装饰，避免异常刷屏拖慢 EDT
        }
    }
}

/**
 * 调试页标签栏：把标签绘制换成 [ResultStyleTabPainter]。
 *
 * [JBTabsImpl.createTabPainterAdapter] 是平台为标签绘制预留的扩展点，
 * 子类在这里换成自定义 painter，标题、关闭按钮等其余行为保持不变。
 */
internal class ResultStyleTabs(project: Project, parentDisposable: Disposable) :
    JBTabsImpl(project, parentDisposable) {

    init {
        // 与 IDEA 编辑器标签一致：按住标签拖动即可调整调试页顺序
        setTabDraggingEnabled(true)
    }

    override fun createTabPainterAdapter(): TabPainterAdapter =
        SingleTabPainterAdapter(ResultStyleTabPainter)
}

/**
 * 按标签栏当前顺序重排调试页列表。
 *
 * 标签栏里还可能有容器日志页等非调试标签，按 [infoOf] 匹配不到时跳过；
 * 调试页数量与标签栏不一致（例如正处在增删中途）时返回 null，由调用方
 * 保留原顺序，避免异常状态下丢页。
 */
internal fun <T> orderDebugTabsByInfos(
    tabs: List<T>,
    infos: List<TabInfo>,
    infoOf: (T) -> TabInfo?
): List<T>? {
    val byInfo = tabs.mapNotNull { tab -> infoOf(tab)?.let { it to tab } }.toMap()
    val ordered = infos.mapNotNull { byInfo[it] }
    return if (ordered.size == tabs.size) ordered else null
}

/** 标签页关闭图标：自绘 ×，不依赖 SVG 图标绘制链路。 */
private object CloseTabIcon : Icon {

    override fun getIconWidth(): Int = 16

    override fun getIconHeight(): Int = 16

    override fun paintIcon(component: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            g2.color = JBColor(Color(0x6C707E), Color(0xA8ADB8))
            g2.stroke = BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.drawLine(x + 5, y + 5, x + 11, y + 11)
            g2.drawLine(x + 11, y + 5, x + 5, y + 11)
        } finally {
            g2.dispose()
        }
    }
}

/** 关闭按钮的隐藏态：与关闭图标同尺寸的透明图标，保留按钮占位但不可见。 */
private object EmptyTabActionIcon : Icon {

    override fun getIconWidth(): Int = 16

    override fun getIconHeight(): Int = 16

    override fun paintIcon(component: Component?, g: Graphics, x: Int, y: Int) = Unit
}

/**
 * 在项目图标右下角叠画容器状态角标。
 *
 * 形状与位置对齐平台 Module 图标：6×6 圆角方块（圆角半径 1.5），
 * 描边色表达容器状态，填充用图标底色；启动中按呼吸节奏改变描边透明度。
 */
internal class StatusBadgeIcon(
    private val base: Icon,
    private val badgeColor: Color,
    private val breathing: Boolean
) : Icon {

    override fun getIconWidth(): Int = base.iconWidth

    override fun getIconHeight(): Int = base.iconHeight

    override fun paintIcon(component: Component?, g: Graphics, x: Int, y: Int) {
        base.paintIcon(component, g, x, y)
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_NORMALIZE)
            // x/y 是设备像素，而 iconWidth/iconHeight 是逻辑尺寸，必须先乘回设备缩放
            val size = JBUIScale.scale(BADGE_SIZE)
            val inset = JBUIScale.scale(BADGE_INSET)
            val left = x + JBUIScale.scale(base.iconWidth.toFloat()) - size - inset
            val top = y + JBUIScale.scale(base.iconHeight.toFloat()) - size - inset
            val arc = JBUIScale.scale(BADGE_ARC * 2)
            val rect = RoundRectangle2D.Float(left, top, size, size, arc, arc)
            g2.color = BADGE_FILL
            g2.fill(rect)
            g2.color = if (breathing) pulseColor() else badgeColor
            g2.stroke = BasicStroke(JBUIScale.scale(BADGE_STROKE))
            g2.draw(rect)
        } finally {
            g2.dispose()
        }
    }

    /** 按时间计算呼吸透明度；JBColor 用 rgb 取值以跟随深浅主题。 */
    private fun pulseColor(): Color {
        val pulse = (sin(System.currentTimeMillis() / BADGE_PULSE_RADIANS_PER_MS) + 1.0) / 2.0
        val alpha = (255 * (PULSE_MIN_ALPHA + (1 - PULSE_MIN_ALPHA) * pulse)).toInt()
        val rgb = badgeColor.rgb
        return Color((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF, alpha)
    }

    private companion object {
        /** 状态角标边长（逻辑像素）：略大于平台 Module 图标角标，状态更醒目。 */
        private const val BADGE_SIZE = 7f

        /** 角标右侧/底部与图标边缘的间距（逻辑像素）：等于描边半径，使描边外缘恰好贴边。 */
        private const val BADGE_INSET = 0.5f

        /** 角标圆角半径（逻辑像素）。 */
        private const val BADGE_ARC = 1.5f

        /** 角标描边宽度（逻辑像素）。 */
        private const val BADGE_STROKE = 1f

        /** 角标底色：与平台 Module 图标角标同色，突出描边状态色。 */
        private val BADGE_FILL = JBColor(Color(0xE7EFFD), Color(0x25324D))

        /** 呼吸低点的透明度。 */
        private const val PULSE_MIN_ALPHA = 0.35

        /** 呼吸角速度：毫秒除以该值得到弧度，周期约 1 秒。 */
        private const val BADGE_PULSE_RADIANS_PER_MS = 250.0
    }
}

/** 组件副标题是否只是包名；关闭包名展示时不再渲染这类副标题。 */
internal fun isPackageSubtitle(component: LuckyComponentNode): Boolean {
    val packageName = component.qualifiedName.substringBeforeLast('.', "")
    return packageName.isNotEmpty() && component.subtitle == packageName
}

/**
 * 点击位置命中的行。
 *
 * `JTree.getPathForLocation` 只认渲染内容的宽度：注释折叠后行内容变短，
 * 鼠标常还停在原预览位置（现在的行尾空白），这类点击会被整段丢掉。
 * 这里回退到最近行，但要求 y 落在该行内、x 不落在左侧缩进（展开
 * 箭头）上，树底部空白与箭头点击仍按原有语义处理。
 */
internal fun navigatorRowAt(tree: JTree, x: Int, y: Int): TreePath? {
    tree.getPathForLocation(x, y)?.let { return it }
    val row = tree.getClosestRowForLocation(x, y)
    if (row < 0) {
        return null
    }
    val bounds = tree.getRowBounds(row) ?: return null
    if (x < bounds.x || y < bounds.y || y >= bounds.y + bounds.height) {
        return null
    }
    return tree.getPathForRow(row)
}

/**
 * 刷新按钮的旋转图标：扫描期间绕图标中心旋转，结束后恢复原始方向。
 *
 * 图标实例本身不变，旋转帧只重绘最后一次 `paintIcon` 拿到的按钮组件，
 * 不依赖标题栏 toolbar 周期性的 presentation 刷新，动画连续且开销很小。
 */
private class RotatingRefreshIcon(private val base: Icon) : Icon {

    private var angle = 0.0
    private var host: Component? = null

    private val timer = Timer(ROTATION_FRAME_MS) {
        angle = (angle + ROTATION_STEP) % (2 * Math.PI)
        host?.repaint()
    }

    override fun getIconWidth(): Int = base.iconWidth

    override fun getIconHeight(): Int = base.iconHeight

    /** 开始旋转；重复调用不会重启动画。 */
    fun start() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { start() }
            return
        }
        angle = 0.0
        if (!timer.isRunning) {
            timer.start()
        }
        host?.repaint()
    }

    /** 停止旋转并回到初始角度。 */
    fun stop() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { stop() }
            return
        }
        timer.stop()
        angle = 0.0
        host?.repaint()
    }

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        host = c
        if (!timer.isRunning) {
            base.paintIcon(c, g, x, y)
            return
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.rotate(angle, x + iconWidth / 2.0, y + iconHeight / 2.0)
            base.paintIcon(c, g2, x, y)
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        /** 约 60fps 的刷新间隔。 */
        private const val ROTATION_FRAME_MS = 60

        /** 每帧旋转 30°，约 720ms 转一圈。 */
        private const val ROTATION_STEP = Math.PI / 6
    }
}

/**
 * 顶层页签栏「图标 + 文字」与纯图标之间的切换判定。
 *
 * 纯图标态恢复文字需要额外的缓冲宽度：窗口拖动停在临界宽度附近时
 * 判定结果不会来回翻转，页签不会闪烁；判定只依赖当前宽度，连续拖动
 * 时最多切换一次。
 */
internal object TopPageBarSizing {

    /**
     * 当前可用宽度下是否展示文字。
     *
     * @param available 页签栏扣掉左右内边距后的宽度
     * @param fullWidth 全部页签文字态下的总宽度（含间距）
     * @param compactNow 上一次布局是否为纯图标态
     * @param hysteresis 从纯图标恢复到文字所需的额外宽度
     */
    fun useText(available: Int, fullWidth: Int, compactNow: Boolean, hysteresis: Int): Boolean =
        if (compactNow) available >= fullWidth + hysteresis else available >= fullWidth
}

/** 搜索词在节点文本中的命中区间，大小写不敏感，供树渲染分段高亮。 */
internal object LuckySearchHighlight {

    fun rangesOf(text: String, query: String): List<IntRange> {
        val needle = query.trim()
        if (needle.isEmpty()) {
            return emptyList()
        }
        val result = ArrayList<IntRange>()
        var cursor = 0
        while (cursor < text.length) {
            val hit = text.indexOf(needle, cursor, ignoreCase = true)
            if (hit < 0) {
                break
            }
            result += hit until (hit + needle.length)
            cursor = hit + needle.length
        }
        return result
    }

    /**
     * 多级搜索：收集全部搜索词的命中区间，重叠或相邻的区间合并为一段，
     * 命中片段只高亮一次。
     */
    fun rangesOf(text: String, queries: Collection<String>): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        for (query in queries) {
            ranges += rangesOf(text, query)
        }
        if (ranges.size <= 1) {
            return ranges
        }
        ranges.sortBy { it.first }
        val merged = ArrayList<IntRange>()
        for (range in ranges) {
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.last + 1) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
            } else {
                merged += range
            }
        }
        return merged
    }
}
