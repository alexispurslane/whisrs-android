package dev.alexispurslane.whisrs.core

import kotlin.math.max

/** Side of the screen the floating overlay is anchored to. */
enum class DockedEdge {
    LEFT,
    RIGHT,
    ;

    val opposite: DockedEdge
        get() = if (this == LEFT) RIGHT else LEFT

    /** Converts a rightward screen distance or velocity into one that points away from this edge. */
    fun inward(rightward: Float): Float = if (this == LEFT) rightward else -rightward
}

/** Screen size, overlay window size, and safe insets, all in pixels. */
data class OverlayBounds(
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val viewWidthPx: Int,
    val viewHeightPx: Int,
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
        require(topSafePx >= 0) { "topSafePx must be non-negative" }
        require(bottomSafePx >= 0) { "bottomSafePx must be non-negative" }
        require(leftSafePx >= 0) { "leftSafePx must be non-negative" }
        require(rightSafePx >= 0) { "rightSafePx must be non-negative" }
    }

    /** Side insets that keep an overlay anchored to [edge] on screen; the start is the docked inset. */
    fun sideInsets(edge: DockedEdge): ClosedFloatingPointRange<Float> {
        val room = (screenWidthPx - viewWidthPx).coerceAtLeast(0)
        val docked = safeInset(edge).coerceAtMost(room)
        return docked.toFloat()..(room - safeInset(edge.opposite)).coerceAtLeast(docked).toFloat()
    }

    /** Bottom insets that keep the overlay on screen. */
    val bottomInsets: ClosedFloatingPointRange<Float>
        get() {
            val highest = (screenHeightPx - viewHeightPx - topSafePx).coerceAtLeast(bottomSafePx)
            return bottomSafePx.toFloat()..highest.toFloat()
        }

    private fun safeInset(edge: DockedEdge): Int = if (edge == DockedEdge.LEFT) leftSafePx else rightSafePx
}

/**
 * Where the floating overlay sits, measured from the screen corner it is anchored to.
 *
 * The overlay's own size is deliberately not part of this. Its content changes size all the time
 * (bubble, recording pill, preview chip), and measuring from the anchored corner means it grows and
 * shrinks away from that corner without anything having to correct the position afterwards.
 */
data class OverlayPosition(
    val edge: DockedEdge,
    val sideInsetPx: Float,
    val bottomInsetPx: Float,
) {
    /** Moves by a screen-space distance, such as a finger's `(rawX, rawY)` delta. */
    fun movedBy(dxPx: Float, dyPx: Float): OverlayPosition = copy(
        sideInsetPx = sideInsetPx + edge.inward(dxPx.finiteOrZero()),
        bottomInsetPx = bottomInsetPx - dyPx.finiteOrZero(),
    )

    fun clampedTo(bounds: OverlayBounds): OverlayPosition = copy(
        sideInsetPx = sideInsetPx.coerceIn(bounds.sideInsets(edge)),
        bottomInsetPx = bottomInsetPx.coerceIn(bounds.bottomInsets),
    )

    /** The same place on screen, measured from [newEdge] instead. */
    fun anchoredTo(newEdge: DockedEdge, bounds: OverlayBounds): OverlayPosition =
        if (newEdge == edge) {
            this
        } else {
            copy(edge = newEdge, sideInsetPx = bounds.screenWidthPx - bounds.viewWidthPx - sideInsetPx)
        }

    fun centerX(bounds: OverlayBounds): Float =
        anchoredTo(DockedEdge.LEFT, bounds).sideInsetPx + bounds.viewWidthPx / 2f

    fun centerY(bounds: OverlayBounds): Float =
        bounds.screenHeightPx - bottomInsetPx - bounds.viewHeightPx / 2f

    /**
     * Where the overlay comes to rest when let go here with a flick velocity in pixels per second.
     *
     * The result is always anchored to the nearest edge, so later size changes collapse toward it.
     * [snapToEdge] also pulls the overlay against that edge (the idle bubble); otherwise it stays
     * where the flick carries it (the recording pill).
     */
    fun releasedWith(
        velocityX: Float,
        velocityY: Float,
        bounds: OverlayBounds,
        snapToEdge: Boolean,
    ): OverlayPosition {
        val glided = movedBy(
            dxPx = velocityX.asFlickVelocity() * FLICK_PROJECTION_SECONDS,
            dyPx = velocityY.asFlickVelocity() * FLICK_PROJECTION_SECONDS,
        )
        val nearest = if (glided.centerX(bounds) < bounds.screenWidthPx / 2f) DockedEdge.LEFT else DockedEdge.RIGHT
        val anchored = glided.anchoredTo(nearest, bounds)
        val resting = if (snapToEdge) anchored.copy(sideInsetPx = bounds.sideInsets(nearest).start) else anchored
        return resting.clampedTo(bounds)
    }

    companion object {
        const val FLICK_PROJECTION_SECONDS: Float = 0.14f

        private fun Float.asFlickVelocity(): Float = finiteOrZero().coerceIn(
            -OverlaySpringPhysics.MAX_VELOCITY_PX_PER_SEC,
            OverlaySpringPhysics.MAX_VELOCITY_PX_PER_SEC,
        )

        private fun Float.finiteOrZero(): Float = if (isFinite()) this else 0f
    }
}

/**
 * Where the idle bubble docks on [edge]. [idleBounds] must describe the idle bubble's own size, even
 * while something larger is on screen, so the answer never depends on what is currently showing.
 *
 * [yFraction] is the height the user last left the bubble at, from [yFractionOf]. It is respected
 * unless the keyboard would cover the bubble. Without one, the bubble rests [aboveKeyboardGapPx]
 * above the keyboard, or [noKeyboardInsetPx] from the bottom when [keyboardHeightPx] is zero.
 */
fun idleDockPosition(
    edge: DockedEdge,
    yFraction: Float?,
    keyboardHeightPx: Int,
    idleBounds: OverlayBounds,
    aboveKeyboardGapPx: Int,
    noKeyboardInsetPx: Int,
): OverlayPosition {
    val bottomInset = when {
        yFraction != null -> {
            val range = idleBounds.bottomInsets
            val chosen = range.start + (1f - yFraction) * (range.endInclusive - range.start)
            max(chosen, keyboardHeightPx.toFloat())
        }
        keyboardHeightPx > 0 -> (keyboardHeightPx + aboveKeyboardGapPx).toFloat()
        else -> noKeyboardInsetPx.toFloat()
    }
    return OverlayPosition(
        edge = edge,
        sideInsetPx = idleBounds.sideInsets(edge).start,
        bottomInsetPx = bottomInset,
    ).clampedTo(idleBounds)
}

/** Height of [position] as a fraction of the idle bubble's vertical range: 0 at the top, 1 at the bottom. */
fun yFractionOf(position: OverlayPosition, idleBounds: OverlayBounds): Float {
    val range = idleBounds.bottomInsets
    val span = (range.endInclusive - range.start).coerceAtLeast(1f)
    return (1f - (position.bottomInsetPx - range.start) / span).coerceIn(0f, 1f)
}
