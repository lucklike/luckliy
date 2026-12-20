package com.luckyframework.idea.debug.ui

import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** 拖动时源便签半透明占位的不透明度。 */
internal const val TAB_DRAG_SOURCE_ALPHA = 0.35f

/**
 * Args 行里可拖动换位的便签：参数便签、Args 胶囊与 Result/Script/Logs 标签页。
 *
 * 拖动由 [TabReorderController] 统一协调；实现方只需把鼠标按下/拖动/释放事件
 * 转交给 [dragHandler]，并在拖动期间切换高亮外观。
 */
internal interface HeaderTabDragTarget {
    var dragHandler: TabDragHandler?

    /** 拖动中的便签高亮状态：源位置绘制成半透明占位，影子便签在浮层跟随指针。 */
    fun setDraggingVisual(dragging: Boolean)

    /** 测试：便签当前是否处于拖动高亮状态。 */
    fun isDraggingVisualForTest(): Boolean
}

/** 便签鼠标事件到拖动控制器的回调。 */
internal interface TabDragHandler {
    fun onTabPressed(tab: JComponent, e: MouseEvent)

    fun onTabDragged(tab: JComponent, e: MouseEvent)

    /**
     * 处理鼠标释放：返回 true 表示本次交互是一次拖动（或拖动后原地放下），
     * 便签不应再把它当作点击。
     */
    fun onTabReleased(tab: JComponent, e: MouseEvent): Boolean
}

/**
 * Args 行便签被拖出标签栏后的外部投放处理器（例如拖到内容区创建结果页分屏）。
 *
 * 拖动回调里的坐标均为标签栏坐标系（即使指针已经离开标签栏）。
 */
internal interface TabOutsideDropHandler {
    /**
     * 拖动经过标签栏外部区域：返回 true 表示由外部投放接管，
     * 标签栏不再计算换位预览与插入指示线。
     */
    fun onTabDragMoved(tab: JComponent, pointInBar: Point): Boolean

    /**
     * 释放时尝试外部投放：返回 true 表示本次拖动已由外部区域消费
     * （即使落点无效也不回退为标签换位）。
     */
    fun onTabDropped(tab: JComponent, pointInBar: Point): Boolean

    /** 拖动结束或取消后清理外部投放预览。 */
    fun onTabDragFinished()
}

/** 悬浮拖动影子的宿主：负责把便签快照绘制在整块面板的浮层上。 */
internal interface TabDragGhostHost {
    /** 开始拖动：[pointerInBar] 为指针在标签栏坐标系的位置，[grabOffsetInTab] 为按下时的抓取偏移。 */
    fun startDragGhost(tab: JComponent, pointerInBar: Point, grabOffsetInTab: Point)

    fun moveDragGhost(pointerInBar: Point)

    fun endDragGhost()
}

/**
 * Args 行便签的拖动排序控制器。
 *
 * 按下后移动超过阈值才进入拖动，避免影响点击切换；拖动时在目标缝隙位置绘制
 * 插入指示线，释放时把新的可见顺序回调给标签栏主人。
 */
internal class TabReorderController(
    private val bar: ReorderableTabBar,
    private val onReordered: (newVisibleOrder: List<JComponent>, moved: JComponent) -> Unit
) : TabDragHandler {

    private var pressed: JComponent? = null
    private var pressX = 0
    private var pressY = 0
    private var pressGrabOffset = Point()
    private var dragged: JComponent? = null
    private var dropIndex = -1
    private val savedCursors = HashMap<JComponent, Cursor>()

    /** 悬浮影子宿主；未安装时仅保留指示线与拖动高亮。 */
    var ghostHost: TabDragGhostHost? = null

    /** 标签栏外部的投放处理器；Result/Script/Logs 标签拖到内容区时分屏。 */
    var outsideDropHandler: TabOutsideDropHandler? = null

    override fun onTabPressed(tab: JComponent, e: MouseEvent) {
        cancelDrag()
        val point = SwingUtilities.convertPoint(tab, e.point, bar)
        pressed = tab
        pressX = point.x
        pressY = point.y
        pressGrabOffset = Point(e.x, e.y)
    }

    override fun onTabDragged(tab: JComponent, e: MouseEvent) {
        if (pressed !== tab) {
            return
        }
        val point = SwingUtilities.convertPoint(tab, e.point, bar)
        if (dragged == null) {
            val threshold = JBUI.scale(DRAG_THRESHOLD)
            if (abs(point.x - pressX) < threshold && abs(point.y - pressY) < threshold) {
                return
            }
            dragged = tab
            // 先抓取正常外观的快照，再把源便签切换为半透明占位
            ghostHost?.startDragGhost(tab, point, pressGrabOffset)
            (tab as? HeaderTabDragTarget)?.setDraggingVisual(true)
            // 拖动期间整行显示移动光标，避免指针落在其它便签上时又变回手型
            val move = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
            for (visible in visibleTabs()) {
                savedCursors[visible] = visible.cursor
                visible.cursor = move
            }
        }
        ghostHost?.moveDragGhost(point)
        val externalActive = outsideDropHandler?.onTabDragMoved(tab, point) == true
        if (externalActive) {
            // 指针进入内容区上方后不再计算便签换位：隐藏插入线并让让位动画回到原位
            dropIndex = -1
            bar.clearDropIndicator()
            bar.finishDragPreview()
        } else {
            updateDropTarget(tab, point.x)
        }
    }

    override fun onTabReleased(tab: JComponent, e: MouseEvent): Boolean {
        val wasPressed = pressed === tab
        if (!wasPressed) {
            return false
        }
        val movedTab = dragged
        val point = SwingUtilities.convertPoint(tab, e.point, bar)
        // 外部投放必须在清理拖动预览前提交，分屏需要读取当前内容区布局
        val externalHandled = movedTab != null &&
            outsideDropHandler?.onTabDropped(tab, point) == true
        val target = dropIndex
        cancelDrag()
        if (movedTab == null || movedTab !== tab) {
            return false
        }
        if (externalHandled) {
            return true
        }
        val visible = visibleTabs()
        val currentIndex = visible.indexOf(movedTab)
        if (target < 0 || target == currentIndex) {
            return true
        }
        val others = visible.filter { it !== movedTab }
        if (target !in 0..others.size) {
            return true
        }
        val newVisible = others.toMutableList().apply { add(target, movedTab) }
        onReordered(newVisible, movedTab)
        return true
    }

    /** 测试：当前是否正在拖动便签。 */
    internal fun isDraggingForTest(): Boolean = dragged != null

    /** 测试：拖动插入指示线当前绘制的位置。 */
    internal fun dropIndicatorForTest(): Rectangle? = bar.dropIndicator

    private fun updateDropTarget(tab: JComponent, pointerX: Int) {
        val visible = visibleTabs()
        val draggedIndex = visible.indexOf(tab)
        val others = visible.filter { it !== tab }
        if (others.isEmpty()) {
            dropIndex = -1
            bar.clearDropIndicator()
            return
        }
        val insertion = others.indexOfFirst { pointerX < it.x + it.width / 2 }
            .let { if (it < 0) others.size else it }
        dropIndex = insertion
        // 拖动预览：其他便签平滑让位到新槽位，被拖便签的占位也滑向目标槽位
        bar.setDragPreview(previewOrder(tab, others, insertion))
        // 落点与原位置一致时不画指示线，避免看起来像能移动却没有变化
        if (draggedIndex == insertion) {
            bar.clearDropIndicator()
            return
        }
        bar.dropIndicator = dropIndicatorRect(tab, others)
    }

    /** 预览顺序：把被拖便签插入到 others 的 [insertion] 位置，非拖动组件保持相对位置。 */
    private fun previewOrder(
        dragged: JComponent,
        others: List<JComponent>,
        insertion: Int
    ): List<JComponent> {
        val allVisible = bar.visibleComponents()
        val withoutDragged = allVisible.filter { it !== dragged }.toMutableList()
        if (others.isEmpty() || withoutDragged.isEmpty()) {
            return allVisible
        }
        val index = when {
            insertion < others.size -> withoutDragged.indexOf(others[insertion])
            else -> withoutDragged.indexOf(others.last()) + 1
        }
        if (index !in 0..withoutDragged.size) {
            return allVisible
        }
        withoutDragged.add(index, dragged)
        return withoutDragged
    }

    private fun dropIndicatorRect(
        dragged: JComponent,
        others: List<JComponent>
    ): Rectangle {
        val gap = JBUI.scale(TAB_GAP)
        val reference = others[others.size / 2]
        val width = JBUI.scale(INDICATOR_WIDTH)
        val height = (reference.height - JBUI.scale(INDICATOR_VERTICAL_INSET * 2)).coerceAtLeast(1)
        // 用预览动画的目标槽位左边缘定位插入线，让它在让位动画期间稳定在落点缝隙
        val targetX = bar.previewTargetBounds(dragged)?.x ?: dragged.x
        val x = targetX - gap / 2
        return Rectangle(
            x - width / 2,
            reference.y + JBUI.scale(INDICATOR_VERTICAL_INSET),
            width,
            height
        )
    }

    private fun visibleTabs(): List<JComponent> =
        bar.components
            .filter { it is JComponent && it.isVisible && it is HeaderTabDragTarget && it.width > 0 }
            .map { it as JComponent }

    private fun cancelDrag() {
        if (dragged != null) {
            ghostHost?.endDragGhost()
            bar.finishDragPreview()
            outsideDropHandler?.onTabDragFinished()
        }
        (dragged ?: pressed)?.let { tab -> (tab as? HeaderTabDragTarget)?.setDraggingVisual(false) }
        for ((component, cursor) in savedCursors) {
            component.cursor = cursor
        }
        savedCursors.clear()
        dragged = null
        pressed = null
        dropIndex = -1
        bar.clearDropIndicator()
    }

    private companion object {
        /** 判定开始拖动的位移阈值（逻辑像素）。 */
        private const val DRAG_THRESHOLD = 4

        /** 标签之间的水平间距，与 FlowLayout 的 hgap 一致。 */
        private const val TAB_GAP = 6

        /** 插入指示线宽度与上下内缩。 */
        private const val INDICATOR_WIDTH = 2
        private const val INDICATOR_VERTICAL_INSET = 3
    }
}

/**
 * 参考 IDE 内部标签页拖动观感的悬浮影子：
 * 拿到被拖便签的快照后，作为带圆角底色、描边与柔和阴影的“漂浮便签”跟随指针，
 * 启动时轻微放大/上浮并淡入，移动时用 Swing Timer 做平滑追赶，释放时由宿主清理。
 */
internal class TabDragGhost(
    source: JComponent,
    initialTopLeft: Point,
    private val repaintArea: (Rectangle) -> Unit
) {

    private val width = source.width.coerceAtLeast(1)
    private val height = source.height.coerceAtLeast(1)
    private val snapshot: BufferedImage = snapshotOf(source, width, height)
    private var targetX = initialTopLeft.x.toFloat()
    private var targetY = initialTopLeft.y.toFloat()
    private var currentX = targetX
    private var currentY = targetY
    private var startNanos = System.nanoTime()
    private var disposed = false
    private val timer = Timer(FRAME_DELAY_MS) { tick() }.apply { isCoalesce = true }

    fun start() {
        startNanos = System.nanoTime()
        if (!timer.isRunning) {
            timer.start()
        }
        repaintArea(dirtyBounds())
    }

    fun moveTo(x: Int, y: Int) {
        targetX = x.toFloat()
        targetY = y.toFloat()
        if (!disposed && !timer.isRunning) {
            timer.start()
        }
    }

    fun dispose() {
        if (disposed) {
            return
        }
        disposed = true
        timer.stop()
        repaintArea(dirtyBounds())
    }

    fun paint(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val raw = ((System.nanoTime() - startNanos) / APPEAR_DURATION_NANOS.toFloat()).coerceIn(0f, 1f)
            val appear = eased(raw)
            val scale = START_SCALE + (END_SCALE - START_SCALE) * appear
            val alpha = MIN_ALPHA + (MAX_ALPHA - MIN_ALPHA) * appear
            val lift = JBUI.scale(LIFT_PIXELS) * appear
            val centerX = currentX + width / 2f
            val centerY = currentY + height / 2f - lift
            val drawWidth = width * scale
            val drawHeight = height * scale
            val x = centerX - drawWidth / 2f
            val y = centerY - drawHeight / 2f
            val arc = JBUI.scale(SelectedTabStyle.arc) * scale
            drawShadow(g2, x, y, drawWidth, drawHeight, arc, appear)
            g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))
            val shape = RoundRectangle2D.Float(x, y, drawWidth, drawHeight, arc, arc)
            g2.color = SelectedTabStyle.background
            g2.fill(shape)
            g2.stroke = BasicStroke(1f)
            g2.color = SelectedTabStyle.border
            g2.draw(shape)
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g2.drawImage(
                snapshot,
                x.roundToInt(),
                y.roundToInt(),
                drawWidth.roundToInt(),
                drawHeight.roundToInt(),
                null
            )
        } finally {
            g2.dispose()
        }
    }

    private fun tick() {
        if (disposed) {
            return
        }
        val before = dirtyBounds()
        currentX += (targetX - currentX) * FOLLOW_FACTOR
        currentY += (targetY - currentY) * FOLLOW_FACTOR
        if (abs(targetX - currentX) < SETTLE_EPSILON) {
            currentX = targetX
        }
        if (abs(targetY - currentY) < SETTLE_EPSILON) {
            currentY = targetY
        }
        val appeared = System.nanoTime() - startNanos >= APPEAR_DURATION_NANOS
        repaintArea(before.union(dirtyBounds()))
        if (appeared && currentX == targetX && currentY == targetY) {
            timer.stop()
        }
    }

    private fun drawShadow(
        g2: Graphics2D,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        arc: Float,
        appear: Float
    ) {
        val shadowY = JBUI.scale(SHADOW_Y) * appear
        for (layer in SHADOW_LAYERS - 1 downTo 0) {
            val spread = JBUI.scale((layer + 1) * SHADOW_SPREAD).toFloat()
            val layerAlpha = SHADOW_ALPHA * (1f - layer / SHADOW_LAYERS.toFloat()) * appear
            g2.color = Color(0, 0, 0, (layerAlpha * 255).roundToInt().coerceIn(0, 255))
            g2.fill(
                RoundRectangle2D.Float(
                    x - spread,
                    y - spread + shadowY,
                    w + spread * 2,
                    h + spread * 2,
                    arc + spread * 2,
                    arc + spread * 2
                )
            )
        }
    }

    private fun dirtyBounds(): Rectangle {
        val scale = if (START_SCALE > END_SCALE) START_SCALE else END_SCALE
        val w = width * scale
        val h = height * scale
        val pad = JBUI.scale((SHADOW_LAYERS + 1) * SHADOW_SPREAD + SHADOW_PADDING)
        val centerX = currentX + width / 2f
        val centerY = currentY + height / 2f - JBUI.scale(LIFT_PIXELS)
        val left = floor((centerX - w / 2f).toDouble()).toInt() - pad
        val top = floor((centerY - h / 2f).toDouble()).toInt() - pad
        val right = ceil((centerX + w / 2f).toDouble()).toInt() + pad
        val bottom = ceil((centerY + h / 2f).toDouble()).toInt() + pad
        return Rectangle(left, top, (right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1))
    }

    private companion object {
        /** 约 60fps 的幽灵追赶刷新间隔。 */
        private const val FRAME_DELAY_MS = 16

        /** 出现时淡入、放大与上浮的时长。 */
        private const val APPEAR_DURATION_NANOS = 130_000_000L

        /** 影子每帧逼近指针位置的比例。 */
        private const val FOLLOW_FACTOR = 0.42f
        private const val SETTLE_EPSILON = 0.3f

        /** 影子启动/落定的缩放与不透明度。 */
        private const val START_SCALE = 0.96f
        private const val END_SCALE = 1.03f
        private const val MIN_ALPHA = 0.25f
        private const val MAX_ALPHA = 0.92f

        /** 上浮像素与阴影参数。 */
        private const val LIFT_PIXELS = 2
        private const val SHADOW_LAYERS = 3
        private const val SHADOW_SPREAD = 2
        private const val SHADOW_Y = 3
        private const val SHADOW_PADDING = 4
        private const val SHADOW_ALPHA = 0.18f

        private fun eased(raw: Float): Float {
            val inv = 1f - raw
            return 1f - inv * inv * inv
        }

        private fun snapshotOf(source: JComponent, width: Int, height: Int): BufferedImage {
            val scale = deviceScale(source)
            val image = BufferedImage(
                (width * scale).roundToInt().coerceAtLeast(1),
                (height * scale).roundToInt().coerceAtLeast(1),
                BufferedImage.TYPE_INT_ARGB
            )
            val g2 = image.createGraphics()
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g2.scale(scale, scale)
                source.paint(g2)
            } finally {
                g2.dispose()
            }
            return image
        }

        private fun deviceScale(source: JComponent): Double {
            val transform = source.graphicsConfiguration?.defaultTransform
            val graphicsScale = transform?.let { maxOf(abs(it.scaleX), abs(it.scaleY)) } ?: 1.0
            return maxOf(graphicsScale, JBUIScale.sysScale().toDouble()).coerceIn(1.0, 4.0)
        }
    }
}

/**
 * 支持拖动排序指示线的 Args 行标签栏：子项默认按 FlowLayout 从左到右排布，
 * 拖动时在目标缝隙处额外绘制一条主题蓝竖线，并在预览阶段让其他便签平滑滑向新槽位。
 */
internal open class ReorderableTabBar(gap: Int) : JPanel(FlowLayout(FlowLayout.LEFT, gap, 0)) {

    private val tabGap = gap
    private var previewTracks: LinkedHashMap<JComponent, PreviewTrack>? = null
    private var previewStartX = 0f
    private val previewTimer = Timer(PREVIEW_FRAME_DELAY_MS) { tickPreviewAnimation() }.apply {
        isCoalesce = true
    }

    var dropIndicator: Rectangle? = null
        set(value) {
            if (field == value) return
            field = value
            repaint()
        }

    fun clearDropIndicator() {
        dropIndicator = null
    }

    /** 标签栏内当前可见且已有尺寸的组件（包括“无参数”占位等非拖动组件）。 */
    fun visibleComponents(): List<JComponent> =
        components
            .filter { it is JComponent && it.isVisible && it.width > 0 }
            .map { it as JComponent }

    /**
     * 设置拖动预览顺序：所有便签以 [setDragPreview] 首次调用时的位置为起点，
     * 用固定时长的缓出动画滑向新槽位；顺序不变时保持现有动画。
     */
    fun setDragPreview(order: List<JComponent>) {
        val now = System.nanoTime()
        var tracks = previewTracks
        if (tracks == null) {
            val visible = visibleComponents()
            if (visible.isEmpty()) return
            previewStartX = visible.first().x.toFloat()
            tracks = LinkedHashMap()
            for (component in visible) {
                val x = component.x.toFloat()
                tracks[component] = PreviewTrack(
                    startX = x,
                    targetX = x,
                    currentX = x,
                    startNanos = now,
                    y = component.y,
                    width = component.width,
                    height = component.height
                )
            }
            previewTracks = tracks
        }
        var cursor = previewStartX
        for (component in order) {
            val track = tracks[component] ?: continue
            val newTarget = cursor
            cursor += track.width + tabGap
            if (abs(newTarget - track.targetX) > 0.01f) {
                // 从当前插值位置重新起步，指针快速往返时也不会跳变
                val current = track.xAt(now)
                track.startX = current
                track.currentX = current
                track.targetX = newTarget
                track.startNanos = now
            }
        }
        if (tracks.values.any { abs(it.targetX - it.currentX) > 0.01f }) {
            if (!previewTimer.isRunning) {
                previewTimer.start()
            }
        } else {
            previewTimer.stop()
        }
    }

    /** 拖动预览中某便签的动画目标位置（终点），用于定位插入指示线。 */
    fun previewTargetBounds(component: JComponent): Rectangle? {
        val track = previewTracks?.get(component) ?: return null
        return Rectangle(track.targetX.roundToInt(), track.y, track.width, track.height)
    }

    /** 拖动结束：直接落位到预览目标并清除动画轨道，随后 FlowLayout 会接管后续布局。 */
    fun finishDragPreview() {
        val tracks = previewTracks ?: return
        previewTimer.stop()
        for (track in tracks.values) {
            track.currentX = track.targetX
        }
        applyPreviewBounds()
        previewTracks = null
        revalidate()
    }

    override fun doLayout() {
        // 拖动预览期间由动画轨道控制便签位置，避免 FlowLayout 立即把便签拉回旧顺序
        if (previewTracks != null) {
            applyPreviewBounds()
            return
        }
        super.doLayout()
    }

    override fun removeNotify() {
        previewTimer.stop()
        previewTracks = null
        super.removeNotify()
    }

    private fun tickPreviewAnimation() {
        val tracks = previewTracks
        if (tracks == null) {
            previewTimer.stop()
            return
        }
        val now = System.nanoTime()
        var moving = false
        for (track in tracks.values) {
            track.currentX = track.xAt(now)
            if (abs(track.targetX - track.currentX) > 0.01f) {
                moving = true
            }
        }
        if (!moving) {
            for (track in tracks.values) {
                track.currentX = track.targetX
            }
        }
        applyPreviewBounds()
        if (!moving) {
            previewTimer.stop()
        }
    }

    private fun applyPreviewBounds() {
        val tracks = previewTracks ?: return
        var changed = false
        for ((component, track) in tracks) {
            val x = track.currentX.roundToInt()
            if (component.x != x || component.y != track.y ||
                component.width != track.width || component.height != track.height
            ) {
                component.setBounds(x, track.y, track.width, track.height)
                changed = true
            }
        }
        if (changed) {
            repaint()
        }
    }

    override fun paintChildren(g: Graphics) {
        super.paintChildren(g)
        val indicator = dropIndicator ?: return
        if (indicator.height <= 0 || indicator.width <= 0) {
            return
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = INDICATOR_COLOR
            val arc = indicator.width.toDouble()
            g2.fill(
                RoundRectangle2D.Double(
                    indicator.x.toDouble(),
                    indicator.y.toDouble(),
                    indicator.width.toDouble(),
                    indicator.height.toDouble(),
                    arc,
                    arc
                )
            )
        } finally {
            g2.dispose()
        }
    }

    private class PreviewTrack(
        var startX: Float,
        var targetX: Float,
        var currentX: Float,
        var startNanos: Long,
        val y: Int,
        val width: Int,
        val height: Int
    ) {
        fun xAt(now: Long): Float {
            if (startX == targetX) {
                return targetX
            }
            val raw = ((now - startNanos) / SLIDE_DURATION_NANOS.toFloat()).coerceIn(0f, 1f)
            if (raw >= 1f) {
                return targetX
            }
            val inv = 1f - raw
            val eased = 1f - inv * inv * inv
            return startX + (targetX - startX) * eased
        }
    }

    private companion object {
        /** 与左侧入口条选中的 Label 模式蓝一致。 */
        private val INDICATOR_COLOR = JBColor(java.awt.Color(0x3574F0), java.awt.Color(0x548AF7))

        /** 让位动画约 60fps，单次换位缓出时长。 */
        private const val PREVIEW_FRAME_DELAY_MS = 16
        private const val SLIDE_DURATION_NANOS = 160_000_000f
    }
}
