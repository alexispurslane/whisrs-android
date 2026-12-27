package dev.alexispurslane.whisrs

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.alexispurslane.whisrs.core.DockedEdge
import dev.alexispurslane.whisrs.core.OverlayBounds
import dev.alexispurslane.whisrs.core.OverlayMotion
import dev.alexispurslane.whisrs.core.OverlayPosition
import kotlin.math.roundToInt

/**
 * The floating overlay's window. Shows whatever its [OverlayMotion] says, frame by frame.
 *
 * Positions map straight onto `WindowManager` gravity, so the window manager itself keeps the
 * anchored corner still when the content changes size. Main thread only.
 */
internal class OverlayWindow(
    private val windowManager: WindowManager,
    private val reduceMotion: () -> Boolean,
) {
    private class Attached(val view: View, val params: WindowManager.LayoutParams, val motion: OverlayMotion)

    private var attached: Attached? = null
    private var lastFrameNanos = 0L

    /** The side the window is anchored to. Its content has to line up with the same side. */
    var edge by mutableStateOf(DockedEdge.RIGHT)
        private set

    val isHeld: Boolean
        get() = attached?.motion?.isHeld == true

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        val dtSeconds = if (lastFrameNanos == 0L) {
            FIRST_FRAME_SECONDS
        } else {
            (frameTimeNanos - lastFrameNanos) / 1_000_000_000f
        }
        lastFrameNanos = frameTimeNanos
        update { step(dtSeconds) }
    }

    /** Adds [view] to the screen at [start]. Throws whatever `WindowManager.addView` throws. */
    fun attach(view: View, params: WindowManager.LayoutParams, start: OverlayPosition, bounds: OverlayBounds) {
        check(attached == null) { "overlay window is already attached" }
        val motion = OverlayMotion(start, bounds, reduceMotion)
        params.disableSystemMoveAnimation()
        params.anchorAt(motion.position)
        windowManager.addView(view, params)
        attached = Attached(view, params, motion)
        edge = motion.position.edge
    }

    fun detach() {
        stopFrames()
        val window = attached ?: return
        attached = null
        try {
            windowManager.removeViewImmediate(window.view)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Overlay window was already gone", e)
        }
    }

    /** Changes how the overlay moves, then shows the result. Does nothing while detached. */
    fun update(change: OverlayMotion.() -> Unit) {
        val window = attached ?: return
        window.motion.change()
        // The change may have led to the window being removed, for example by snoozing the bubble.
        if (attached !== window) return
        show(window)
    }

    private fun show(window: Attached) {
        edge = window.motion.position.edge
        if (window.params.anchorAt(window.motion.position)) {
            try {
                windowManager.updateViewLayout(window.view, window.params)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Overlay window went away mid-move", e)
                stopFrames()
                return
            }
        }
        if (window.motion.isSpringing) requestFrame() else stopFrames()
    }

    private fun requestFrame() {
        // Never queued twice, however often the motion changes between two frames.
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopFrames() {
        lastFrameNanos = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    /** Returns whether anything changed. */
    private fun WindowManager.LayoutParams.anchorAt(position: OverlayPosition): Boolean {
        val side = if (position.edge == DockedEdge.LEFT) Gravity.LEFT else Gravity.RIGHT
        val newGravity = Gravity.BOTTOM or side
        val newX = position.sideInsetPx.roundToInt()
        val newY = position.bottomInsetPx.roundToInt()
        if (gravity == newGravity && x == newX && y == newY) return false
        gravity = newGravity
        x = newX
        y = newY
        return true
    }

    /**
     * By default the system plays its own slide whenever a window's position changes. That lags a
     * drag, fights the spring, and drags a resized overlay sideways across the screen.
     */
    @SuppressLint("DiscouragedPrivateApi")
    private fun WindowManager.LayoutParams.disableSystemMoveAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setCanPlayMoveAnimation(false)
            return
        }
        // The flag behind that setter has existed since long before API 29, without a public way to
        // set it. These releases are final, so the field cannot disappear from them.
        try {
            val privateFlags = WindowManager.LayoutParams::class.java.getDeclaredField("privateFlags")
            privateFlags.setInt(this, privateFlags.getInt(this) or PRIVATE_FLAG_NO_MOVE_ANIMATION)
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "System move animation stays on", e)
        }
    }

    private companion object {
        const val TAG = "WhisrsOverlayWindow"
        const val FIRST_FRAME_SECONDS = 1f / 60f
        const val PRIVATE_FLAG_NO_MOVE_ANIMATION = 1 shl 6
    }
}
