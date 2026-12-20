package com.luckyframework.idea.debug.ui

import java.awt.Graphics
import java.awt.Rectangle
import javax.swing.Timer
import kotlin.math.roundToInt

/**
 * Result / Script / Logs 标签拖到内容区时的分屏落点预览动画。
 *
 * 与便签换位动画保持同一节奏：落点首次出现时轻微放大并淡入，指针在同一内容区
 * 内切换左/右/上/下落点时从当前预览区域缓出过渡到新的半屏区域；指针进入中央
 * 非落点区域或离开内容区时淡出。实际绘制由面板浮层调用 [paint] 完成。
 */
internal class SplitDropPreviewAnimator(
    private val repaintArea: (Rectangle) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
    useTimer: Boolean = true
) {

    /** 当前动画目标的落点；未命中或正在淡出时为 null。 */
    var side: ResultSplitSide? = null
        private set

    /** 当前动画目标高亮区域（终点）；未命中时为 null。 */
    private var targetBounds: Rectangle? = null

    private var timerEnabled = useTimer
    private var disposed = false
    private var hasVisibleBounds = false
    private var transitioning = false

    private var startBounds = RectF(0f, 0f, 0f, 0f)
    private var endBounds = RectF(0f, 0f, 0f, 0f)
    private var currentBounds = RectF(0f, 0f, 0f, 0f)
    private var startAlpha = 0f
    private var targetAlpha = 0f
    private var currentAlpha = 0f
    private var phaseStartNanos = 0L
    private var phaseDurationNanos = 1L

    private val timer = Timer(FRAME_DELAY_MS) { tick() }.apply { isCoalesce = true }

    /**
     * 显示/更新 [side] 对应的分屏落点预览。
     *
     * 相同落点与区域不重启动画；从不可见状态出现时从略小的矩形淡入，
     * 从另一落点切换过来时从当前插值位置缓出滑向新区域。
     */
    fun show(side: ResultSplitSide, bounds: Rectangle) {
        animateTo(side, bounds)
    }

    /**
     * 显示/更新通用高亮区域预览（例如拖到另一窗格顶部时的目标便签高亮）。
     *
     * 不关联分屏方向，区域切换时与分屏落点预览共用同一套平滑过渡与淡入淡出。
     */
    fun show(bounds: Rectangle) {
        animateTo(null, bounds)
    }

    private fun animateTo(side: ResultSplitSide?, bounds: Rectangle) {
        if (disposed || bounds.width <= 1 || bounds.height <= 1) return
        if (this.side == side && targetBounds == bounds && targetAlpha > 0f) return
        val now = nanoTime()
        // 刚落点还在淡入首帧（alpha 可能仍为 0）时也可能立刻切到另一落点，
        // 只要已有预览几何就继续从当前位置滑过去，不能重新按新落点放大出现
        val hasPreview = hasVisibleBounds &&
            (alphaAt(now) > MIN_VISIBLE_ALPHA || targetAlpha > 0f)
        val fromBounds = if (hasPreview) {
            boundsAt(now)
        } else {
            scaleAboutCenter(bounds, APPEAR_START_SCALE)
        }
        val fromAlpha = if (hasPreview) alphaAt(now) else 0f
        val oldDirty = if (hasVisibleBounds) dirtyAreaOf(currentBounds.toRectangle()) else null
        this.side = side
        targetBounds = Rectangle(bounds)
        startBounds = fromBounds
        endBounds = RectF.of(bounds)
        currentBounds = fromBounds
        startAlpha = fromAlpha
        currentAlpha = fromAlpha
        targetAlpha = 1f
        hasVisibleBounds = true
        phaseStartNanos = now
        phaseDurationNanos = if (hasPreview) MOVE_DURATION_NANOS else APPEAR_DURATION_NANOS
        transitioning = true
        startTimerIfNeeded()
        repaintUnion(oldDirty, dirtyAreaOf(fromBounds.toRectangle()), dirtyAreaOf(bounds))
    }

    /** 指针离开落点区域：保留当前位置淡出；完全不可见时直接清理。 */
    fun hide() {
        if (disposed) return
        if (!hasVisibleBounds) {
            clearImmediately()
            return
        }
        if (side == null && targetAlpha == 0f) return
        val now = nanoTime()
        // 即使预览尚处淡入首帧（alpha 仍为 0）也保留当前几何做淡出；
        // 这样快速划过落点时下次进入仍可从当前位置接续，而不是突然清空
        val fromBounds = boundsAt(now)
        val fromAlpha = alphaAt(now)
        side = null
        targetBounds = null
        startBounds = fromBounds
        endBounds = fromBounds
        currentBounds = fromBounds
        startAlpha = fromAlpha
        currentAlpha = fromAlpha
        targetAlpha = 0f
        phaseStartNanos = now
        phaseDurationNanos = HIDE_DURATION_NANOS
        transitioning = true
        startTimerIfNeeded()
    }

    /** 立即清理预览（落点提交、拖动结束或取消时调用，避免动画残留到新分屏上）。 */
    fun clearImmediately() {
        val oldDirty = if (hasVisibleBounds) dirtyAreaOf(currentBounds.toRectangle()) else null
        timer.stop()
        side = null
        targetBounds = null
        startAlpha = 0f
        targetAlpha = 0f
        currentAlpha = 0f
        hasVisibleBounds = false
        transitioning = false
        if (oldDirty != null) repaintArea(oldDirty)
    }

    fun dispose() {
        if (disposed) return
        clearImmediately()
        disposed = true
        timerEnabled = false
    }

    /** 在根面板浮层上绘制当前插值后的预览区域。 */
    fun paint(g: Graphics) {
        if (disposed || !hasVisibleBounds || currentAlpha <= MIN_VISIBLE_ALPHA) return
        paintResultSplitPreview(g, currentBounds.toRectangle(), currentAlpha)
    }

    private fun tick() {
        if (disposed) return
        if (!hasVisibleBounds) {
            timer.stop()
            transitioning = false
            return
        }
        val now = nanoTime()
        val oldDirty = dirtyAreaOf(currentBounds.toRectangle())
        val eased = easedAt(now)
        currentBounds = interpolate(startBounds, endBounds, eased)
        currentAlpha = startAlpha + (targetAlpha - startAlpha) * eased
        val newDirty = dirtyAreaOf(currentBounds.toRectangle())
        repaintUnion(oldDirty, newDirty)
        if (progressAt(now) >= 1f) {
            currentBounds = endBounds
            currentAlpha = targetAlpha
            transitioning = false
            timer.stop()
            if (targetAlpha <= 0f) {
                hasVisibleBounds = false
                side = null
                targetBounds = null
            }
        }
    }

    private fun startTimerIfNeeded() {
        if (timerEnabled && !timer.isRunning) {
            timer.start()
        }
    }

    private fun progressAt(now: Long): Float {
        if (phaseDurationNanos <= 0L) return 1f
        return ((now - phaseStartNanos) / phaseDurationNanos.toFloat()).coerceIn(0f, 1f)
    }

    private fun easedAt(now: Long): Float {
        val inv = 1f - progressAt(now)
        return 1f - inv * inv * inv
    }

    private fun boundsAt(now: Long): RectF =
        interpolate(startBounds, endBounds, easedAt(now))

    private fun alphaAt(now: Long): Float =
        startAlpha + (targetAlpha - startAlpha) * easedAt(now)

    private fun interpolate(from: RectF, to: RectF, t: Float): RectF = RectF(
        from.x + (to.x - from.x) * t,
        from.y + (to.y - from.y) * t,
        from.width + (to.width - from.width) * t,
        from.height + (to.height - from.height) * t
    )

    private fun scaleAboutCenter(bounds: Rectangle, scale: Float): RectF {
        val width = bounds.width * scale
        val height = bounds.height * scale
        val centerX = bounds.x + bounds.width / 2f
        val centerY = bounds.y + bounds.height / 2f
        return RectF(centerX - width / 2f, centerY - height / 2f, width, height)
    }

    private fun dirtyAreaOf(bounds: Rectangle): Rectangle {
        val padding = DIRTY_PADDING
        return Rectangle(
            bounds.x - padding,
            bounds.y - padding,
            bounds.width + padding * 2,
            bounds.height + padding * 2
        )
    }

    private fun repaintUnion(vararg areas: Rectangle?) {
        var union: Rectangle? = null
        for (area in areas) {
            if (area == null) continue
            union = union?.union(area) ?: Rectangle(area)
        }
        union?.let(repaintArea)
    }

    /** 测试：当前动画目标落点区域（根面板坐标）。 */
    internal fun targetBoundsForTest(): Rectangle? = targetBounds?.let { Rectangle(it) }

    /** 测试：当前插值中的预览区域；不可见时为 null。 */
    internal fun currentBoundsForTest(): Rectangle? =
        if (hasVisibleBounds) currentBounds.toRectangle() else null

    /** 测试：当前不透明度。 */
    internal fun currentAlphaForTest(): Float = currentAlpha

    /** 测试：是否还有未完成的过渡动画。 */
    internal fun isAnimatingForTest(): Boolean = transitioning

    /** 测试：使用外部注入时钟时手动推进一帧。 */
    internal fun tickForTest() {
        tick()
    }

    private data class RectF(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float
    ) {
        fun toRectangle(): Rectangle = Rectangle(
            x.roundToInt(),
            y.roundToInt(),
            width.roundToInt().coerceAtLeast(0),
            height.roundToInt().coerceAtLeast(0)
        )

        companion object {
            fun of(bounds: Rectangle): RectF = RectF(
                bounds.x.toFloat(),
                bounds.y.toFloat(),
                bounds.width.toFloat(),
                bounds.height.toFloat()
            )
        }
    }

    private companion object {
        /** 约 60fps 的动画刷新间隔。 */
        private const val FRAME_DELAY_MS = 16

        /** 首次出现、落点切换与淡出的时长；切换与标签换位让位动画一致（160ms）。 */
        private const val APPEAR_DURATION_NANOS = 140_000_000L
        private const val MOVE_DURATION_NANOS = 160_000_000L
        private const val HIDE_DURATION_NANOS = 110_000_000L

        /** 首次出现时从略小的区域放大到目标半屏，配合淡入形成柔和过渡。 */
        private const val APPEAR_START_SCALE = 0.94f

        /** 不透明度低于该值时不再绘制。 */
        private const val MIN_VISIBLE_ALPHA = 0.01f

        /** 重绘区域外扩，覆盖圆角描边抗锯齿边缘。 */
        private const val DIRTY_PADDING = 4
    }
}
