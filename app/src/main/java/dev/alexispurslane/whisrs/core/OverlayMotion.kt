package dev.alexispurslane.whisrs.core

/**
 * How the floating overlay moves: it rests somewhere, follows a finger, or springs back to rest.
 *
 * Always knows the current [bounds], so wherever it is dragged to or told to rest ends up on screen
 * and callers never have to check. Pure logic; the owner of the window shows [position] and calls
 * [step] once per frame while [isSpringing].
 */
class OverlayMotion(
    start: OverlayPosition,
    bounds: OverlayBounds,
    private val reduceMotion: () -> Boolean,
) {
    /** The screen, and how much of the overlay has to fit on it. */
    var bounds: OverlayBounds = bounds
        private set

    /**
     * Where the overlay is right now, including mid-spring and under a finger. Always on screen: the
     * window manager would show it there regardless, and a finger that catches it has to find it
     * where it looks to be, even if a hard flick meant to carry it further.
     */
    var position: OverlayPosition = start.clampedTo(bounds)
        private set(value) {
            field = value.clampedTo(bounds)
        }

    var isSpringing = false
        private set

    /** `true` between [hold] and [letGo], while nothing but the finger may move the overlay. */
    val isHeld: Boolean
        get() = heldFrom != null

    private var rest = position
    private var heldFrom: OverlayPosition? = null
    private val spring = OverlaySpringPhysics()

    /** Hands the overlay to a finger, catching it mid-spring if needed. */
    fun hold() {
        isSpringing = false
        heldFrom = position
    }

    /** Follows the finger 1:1, given its total screen distance since [hold]. */
    fun dragBy(dxPx: Float, dyPx: Float) {
        val from = heldFrom ?: return
        position = from.movedBy(dxPx, dyPx)
    }

    /** Ends [hold] where the overlay is; follow up with [glideTo] or [returnToRest]. */
    fun letGo() {
        heldFrom = null
    }

    fun returnToRest() = glideTo(rest)

    /** Moves to [target] at once, taking the overlay away from any finger. */
    fun place(target: OverlayPosition) {
        heldFrom = null
        isSpringing = false
        rest = target.clampedTo(bounds)
        position = rest
    }

    /**
     * Springs to [target], adding a finger's flick velocity in pixels per second to any momentum it
     * already has. Waits for [letGo] while held.
     *
     * [restingBounds] says how much of the overlay has to fit on screen from now on. It differs from
     * the current size when the rest is about to disappear, as when the pill turns into the bubble.
     */
    fun glideTo(
        target: OverlayPosition,
        restingBounds: OverlayBounds = bounds,
        velocityX: Float = 0f,
        velocityY: Float = 0f,
    ) {
        if (isHeld) return
        val from = position.anchoredTo(target.edge, bounds)
        // The side inset is measured inward from the edge, so switching edges reverses its momentum.
        val momentumX = if (from.edge == position.edge) spring.vx else -spring.vx
        val wasSpringing = isSpringing

        bounds = restingBounds
        rest = target.clampedTo(bounds)
        if (reduceMotion()) {
            place(rest)
            return
        }
        spring.animateTo(
            fromX = from.sideInsetPx,
            fromY = from.bottomInsetPx,
            toX = rest.sideInsetPx,
            toY = rest.bottomInsetPx,
            velocityX = rest.edge.inward(velocityX) + if (wasSpringing) momentumX else 0f,
            velocityY = -velocityY + if (wasSpringing) spring.vy else 0f,
        )
        isSpringing = !spring.isSettled()
        position = if (isSpringing) from else rest
    }

    /** The screen or the overlay's own size changed. Moves only what would no longer fit. */
    fun boundsChanged(newBounds: OverlayBounds) {
        bounds = newBounds
        rest = rest.clampedTo(newBounds)
        if (isSpringing) spring.retarget(rest.sideInsetPx, rest.bottomInsetPx)
        position = position.clampedTo(newBounds)
    }

    /** Advances the spring by one frame. */
    fun step(dtSeconds: Float) {
        if (!isSpringing) return
        isSpringing = spring.step(dtSeconds)
        position = rest.copy(sideInsetPx = spring.x, bottomInsetPx = spring.y)
    }
}
