package dev.alexispurslane.whisrs.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Screen edge where the idle floating bubble prefers to dock. */
enum class DockedEdge {
    LEFT,
    RIGHT,
}

/** Screen bounds and safe insets in pixels for clamping and snapping the floating overlay. */
data class OverlayBounds(
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val viewWidthPx: Int,
    val viewHeightPx: Int,
    val edgeMarginPx: Int,
    val topSafePx: Int,
    val bottomSafePx: Int,
    val leftSafePx: Int = 0,
    val rightSafePx: Int = 0,
) {
    init {
        require(screenWidthPx >= 0) { "screenWidthPx must be non-negative" }
        require(screenHeightPx >= 0) { "screenHeightPx must be non-negative" }
        require(viewWidthPx >= 0) { "viewWidthPx must be non-negative" }
        require(viewHeightPx >= 0) { "viewHeightPx must be non-negative" }
        require(edgeMarginPx >= 0) { "edgeMarginPx must be non-negative" }
        require(topSafePx >= 0) { "topSafePx must be non-negative" }
        require(bottomSafePx >= 0) { "bottomSafePx must be non-negative" }
        require(leftSafePx >= 0) { "leftSafePx must be non-negative" }
        require(rightSafePx >= 0) { "rightSafePx must be non-negative" }
    }
    val minX: Float
        get() = (leftSafePx + edgeMarginPx).coerceAtMost(maxXRaw).toFloat()

    val maxX: Float
        get() = (screenWidthPx - viewWidthPx - rightSafePx - edgeMarginPx).coerceAtLeast(minXRaw).toFloat()

    val minY: Float
        get() = topSafePx.toFloat()

    val maxY: Float
        get() = (screenHeightPx - viewHeightPx - bottomSafePx).coerceAtLeast(topSafePx).toFloat()

    private val minXRaw: Int
        get() = (leftSafePx + edgeMarginPx).coerceAtMost((screenWidthPx - viewWidthPx).coerceAtLeast(0))

    private val maxXRaw: Int
        get() = (screenWidthPx - viewWidthPx).coerceAtLeast(0)
}

/** Target coordinates and chosen dock edge after a user releases a drag gesture. */
data class SnapTarget(
    val x: Float,
    val y: Float,
    val edge: DockedEdge,
)

/**
 * Pure 2D damped harmonic spring integrator for smooth, bouncy floating-bubble movement.
 *
 * Uses fixed-timestep sub-stepping of semi-implicit Euler integration so motion stays
 * unconditionally stable across 60 Hz, 90 Hz, and 120 Hz displays without extra dependencies.
 */
class OverlaySpringPhysics(
    val stiffness: Float = DEFAULT_STIFFNESS,
    val dampingRatio: Float = DEFAULT_DAMPING_RATIO,
) {
    init {
        require(stiffness.isFinite() && stiffness > 0f) { "stiffness must be finite and positive" }
        require(dampingRatio.isFinite() && dampingRatio > 0f) { "dampingRatio must be finite and positive" }
    }

    var x: Float = 0f
        private set
    var y: Float = 0f
        private set
    var vx: Float = 0f
        private set
    var vy: Float = 0f
        private set
    var targetX: Float = 0f
        private set
    var targetY: Float = 0f
        private set

    private val damping: Float = 2f * dampingRatio * kotlin.math.sqrt(stiffness)

    /** Immediately snaps position and target without velocity. */
    fun snapTo(posX: Float, posY: Float) {
        val safeX = posX.finiteOrZero()
        val safeY = posY.finiteOrZero()
        x = safeX
        y = safeY
        targetX = safeX
        targetY = safeY
        vx = 0f
        vy = 0f
    }

    /** Starts a spring transition from the current position with optional initial flick velocity. */
    fun animateTo(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        velocityX: Float = 0f,
        velocityY: Float = 0f,
    ) {
        x = fromX.finiteOrZero()
        y = fromY.finiteOrZero()
        targetX = toX.finiteOrZero()
        targetY = toY.finiteOrZero()
        vx = velocityX.finiteOrZero().coerceIn(-MAX_VELOCITY_PX_PER_SEC, MAX_VELOCITY_PX_PER_SEC)
        vy = velocityY.finiteOrZero().coerceIn(-MAX_VELOCITY_PX_PER_SEC, MAX_VELOCITY_PX_PER_SEC)
    }

    /** Updates the target coordinates while preserving ongoing momentum. */
    fun retarget(toX: Float, toY: Float) {
        targetX = toX.finiteOrZero()
        targetY = toY.finiteOrZero()
    }

    /**
     * Translates both current position and target by `(dx, dy)` while preserving velocity so a
     * right-anchored window width change never makes an active spring jump backward.
     */
    fun shiftOrigin(dx: Float, dy: Float) {
        val safeDx = dx.finiteOrZero()
        val safeDy = dy.finiteOrZero()
        x += safeDx
        y += safeDy
        targetX += safeDx
        targetY += safeDy
    }

    /** Returns `true` when both axes are within rest tolerances of the target. */
    fun isSettled(): Boolean =
        abs(targetX - x) <= POSITION_EPSILON_PX &&
            abs(targetY - y) <= POSITION_EPSILON_PX &&
            abs(vx) <= VELOCITY_EPSILON_PX_PER_SEC &&
            abs(vy) <= VELOCITY_EPSILON_PX_PER_SEC

    /**
     * Advances the spring by [dtSeconds] (clamped to avoid spiral-of-death after frame pauses).
     * Returns `true` while motion is still active, or `false` once snapped cleanly to rest.
     */
    fun step(dtSeconds: Float): Boolean {
        if (!dtSeconds.isFinite() || dtSeconds <= 0f) return !isSettled()
        val clampedDt = dtSeconds.coerceAtMost(MAX_FRAME_DT_SECONDS)
        val steps = ceil((clampedDt / MAX_SUBSTEP_SECONDS).toDouble()).toInt().coerceIn(1, MAX_SUBSTEPS)
        val subDt = clampedDt / steps

        repeat(steps) {
            val ax = stiffness * (targetX - x) - damping * vx
            val ay = stiffness * (targetY - y) - damping * vy
            vx += ax * subDt
            vy += ay * subDt
            x += vx * subDt
            y += vy * subDt
        }

        if (isSettled()) {
            x = targetX
            y = targetY
            vx = 0f
            vy = 0f
            return false
        }
        return true
    }

    /** Returns rounded pixel coordinates ready for `WindowManager.LayoutParams`. */
    fun roundedPosition(): Pair<Int, Int> = x.roundToInt() to y.roundToInt()

    companion object {
        const val DEFAULT_STIFFNESS: Float = 380f
        const val DEFAULT_DAMPING_RATIO: Float = 0.80f
        const val MAX_VELOCITY_PX_PER_SEC: Float = 5500f
        const val FLICK_PROJECTION_SECONDS: Float = 0.14f
        private const val POSITION_EPSILON_PX: Float = 0.5f
        private const val VELOCITY_EPSILON_PX_PER_SEC: Float = 10f
        private const val MAX_FRAME_DT_SECONDS: Float = 0.05f
        private const val MAX_SUBSTEP_SECONDS: Float = 0.008f
        private const val MAX_SUBSTEPS: Int = 8

        /**
         * Computes the spring release target for a dragged overlay.
         *
         * When [snapToHorizontalEdge] is `true` (idle bubble), flick velocity biases whether the
         * bubble snaps to the left or right screen edge like Wispr Flow / Android Bubbles.
         * When `false` (active recording pill), the pill glides smoothly with flick momentum and
         * stays where placed within safe bounds.
         */
        fun planReleaseTarget(
            currentX: Float,
            currentY: Float,
            velocityX: Float,
            velocityY: Float,
            bounds: OverlayBounds,
            snapToHorizontalEdge: Boolean,
        ): SnapTarget {
            val safeX = currentX.finiteOrZero()
            val safeY = currentY.finiteOrZero()
            val safeVx = velocityX.finiteOrZero().coerceIn(-MAX_VELOCITY_PX_PER_SEC, MAX_VELOCITY_PX_PER_SEC)
            val safeVy = velocityY.finiteOrZero().coerceIn(-MAX_VELOCITY_PX_PER_SEC, MAX_VELOCITY_PX_PER_SEC)
            val projectedX = safeX + safeVx * FLICK_PROJECTION_SECONDS
            val projectedY = safeY + safeVy * FLICK_PROJECTION_SECONDS
            val clampedY = projectedY.coerceIn(bounds.minY, bounds.maxY)

            val centerX = projectedX + bounds.viewWidthPx / 2f
            val chosenEdge = if (centerX < bounds.screenWidthPx / 2f) {
                DockedEdge.LEFT
            } else {
                DockedEdge.RIGHT
            }

            val targetX = if (snapToHorizontalEdge) {
                when (chosenEdge) {
                    DockedEdge.LEFT -> bounds.minX
                    DockedEdge.RIGHT -> bounds.maxX
                }
            } else {
                projectedX.coerceIn(bounds.minX, bounds.maxX)
            }

            return SnapTarget(x = targetX, y = clampedY, edge = chosenEdge)
        }

        private fun Float.finiteOrZero(): Float = if (isFinite()) this else 0f
    }
}
