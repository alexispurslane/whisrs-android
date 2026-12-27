package dev.alexispurslane.whisrs.core

import kotlin.math.abs
import kotlin.math.ceil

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

    companion object {
        const val DEFAULT_STIFFNESS: Float = 380f
        const val DEFAULT_DAMPING_RATIO: Float = 0.80f
        const val MAX_VELOCITY_PX_PER_SEC: Float = 5500f
        private const val POSITION_EPSILON_PX: Float = 0.5f
        private const val VELOCITY_EPSILON_PX_PER_SEC: Float = 10f
        private const val MAX_FRAME_DT_SECONDS: Float = 0.05f
        private const val MAX_SUBSTEP_SECONDS: Float = 0.008f
        private const val MAX_SUBSTEPS: Int = 8

        private fun Float.finiteOrZero(): Float = if (isFinite()) this else 0f
    }
}
