package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Expected numbers are worked out by hand from a 1080 x 2400 phone unless a test says otherwise. */
class OverlayPlacementTest {

    /** Idle bubble: 210 x 226. Safe area: 120 at the top, 160 at the bottom. */
    private val bubble = OverlayBounds(
        screenWidthPx = 1080,
        screenHeightPx = 2400,
        viewWidthPx = 210,
        viewHeightPx = 226,
        topSafePx = 120,
        bottomSafePx = 160,
    )
    private val pill = bubble.copy(viewWidthPx = 720, viewHeightPx = 316)

    private val landscapeWithCutout = OverlayBounds(
        screenWidthPx = 2400,
        screenHeightPx = 1080,
        viewWidthPx = 210,
        viewHeightPx = 226,
        topSafePx = 64,
        bottomSafePx = 48,
        leftSafePx = 110,
        rightSafePx = 90,
    )

    private fun leftPx(position: OverlayPosition, bounds: OverlayBounds): Float =
        when (position.edge) {
            DockedEdge.LEFT -> position.sideInsetPx
            DockedEdge.RIGHT -> bounds.screenWidthPx - bounds.viewWidthPx - position.sideInsetPx
        }

    private fun dock(
        edge: DockedEdge = DockedEdge.RIGHT,
        yFraction: Float? = null,
        keyboardHeightPx: Int = 0,
        bounds: OverlayBounds = bubble,
    ) = idleDockPosition(edge, yFraction, keyboardHeightPx, bounds, aboveKeyboardGapPx = 178, noKeyboardInsetPx = 294)

    // --- Following a finger ---

    @Test
    fun followsTheFingerExactlyFromTheFirstPixelOnEitherEdge() {
        for (edge in DockedEdge.entries) {
            val start = OverlayPosition(edge, sideInsetPx = 400f, bottomInsetPx = 900f)
            for (step in 1..40) {
                val moved = start.movedBy(dxPx = -step.toFloat(), dyPx = step * 2f).clampedTo(bubble)
                assertEquals(-step.toFloat(), leftPx(moved, bubble) - leftPx(start, bubble), 0.001f)
                assertEquals("moving down nears the bottom", 900f - step * 2f, moved.bottomInsetPx, 0.001f)
            }
        }
    }

    @Test
    fun dragStopsAtTheSafeAreaOnEverySide() {
        val start = OverlayPosition(DockedEdge.RIGHT, sideInsetPx = 500f, bottomInsetPx = 500f)

        val topLeft = start.movedBy(-9_999f, -9_999f).clampedTo(landscapeWithCutout)
        assertEquals(110f, leftPx(topLeft, landscapeWithCutout), 0.001f)
        assertEquals(1080f - 226f - 64f, topLeft.bottomInsetPx, 0.001f)

        val bottomRight = start.movedBy(9_999f, 9_999f).clampedTo(landscapeWithCutout)
        assertEquals(90f, bottomRight.sideInsetPx, 0.001f)
        assertEquals(48f, bottomRight.bottomInsetPx, 0.001f)
    }

    @Test
    fun ignoresNonFiniteTouchInput() {
        val start = OverlayPosition(DockedEdge.LEFT, sideInsetPx = 10f, bottomInsetPx = 500f)
        assertEquals(start, start.movedBy(Float.NaN, Float.POSITIVE_INFINITY))

        val released = start.releasedWith(Float.NaN, Float.NEGATIVE_INFINITY, bubble, snapToEdge = true)
        assertEquals(500f, released.bottomInsetPx, 0.001f)
    }

    // --- Changing the anchor ---

    @Test
    fun measuringFromTheOtherEdgeNeverMovesTheOverlay() {
        for (bounds in listOf(bubble, pill, landscapeWithCutout)) {
            for (edge in DockedEdge.entries) {
                for (inset in 0..300 step 25) {
                    val position = OverlayPosition(edge, inset.toFloat(), bottomInsetPx = 700f)
                    val other = position.anchoredTo(edge.opposite, bounds)
                    assertEquals(edge.opposite, other.edge)
                    assertEquals(leftPx(position, bounds), leftPx(other, bounds), 0.001f)
                    assertEquals(position.centerX(bounds), other.centerX(bounds), 0.001f)
                    assertEquals(position, other.anchoredTo(edge, bounds))
                }
            }
        }
    }

    @Test
    fun centerIsMeasuredFromTheTopLeftOfTheScreen() {
        val position = OverlayPosition(DockedEdge.RIGHT, sideInsetPx = 0f, bottomInsetPx = 1000f)
        assertEquals(1080f - 105f, position.centerX(bubble), 0.001f)
        assertEquals(2400f - 1000f - 113f, position.centerY(bubble), 0.001f)
    }

    // --- Letting go ---

    @Test
    fun bubbleSnapsToTheNearestEdgeUnlessFlickedAcross() {
        val rightOfCenter = OverlayPosition(DockedEdge.RIGHT, sideInsetPx = 200f, bottomInsetPx = 900f)

        val gentle = rightOfCenter.releasedWith(0f, 0f, bubble, snapToEdge = true)
        assertEquals(OverlayPosition(DockedEdge.RIGHT, 0f, 900f), gentle)

        val flicked = rightOfCenter.releasedWith(-5_000f, 0f, bubble, snapToEdge = true)
        assertEquals(OverlayPosition(DockedEdge.LEFT, 0f, 900f), flicked)
    }

    @Test
    fun upwardFlickCarriesTheBubbleUpButNotOffScreen() {
        val start = OverlayPosition(DockedEdge.LEFT, sideInsetPx = 0f, bottomInsetPx = 900f)
        val glide = start.releasedWith(0f, -1_000f, bubble, snapToEdge = true)
        assertEquals(900f + 1_000f * 0.14f, glide.bottomInsetPx, 0.01f)

        val hard = start.copy(bottomInsetPx = 2_000f).releasedWith(0f, -5_000f, bubble, snapToEdge = true)
        assertEquals(2400f - 226f - 120f, hard.bottomInsetPx, 0.001f)
    }

    @Test
    fun droppedPillStaysPutButWillCollapseTowardTheNearestEdge() {
        // 720 wide with its left side at 60, so its center (420) is left of the middle (540).
        val dragged = OverlayPosition(DockedEdge.RIGHT, sideInsetPx = 300f, bottomInsetPx = 1_200f)
        val dropped = dragged.releasedWith(0f, 0f, pill, snapToEdge = false)
        assertEquals(OverlayPosition(DockedEdge.LEFT, 60f, 1_200f), dropped)
        assertEquals(leftPx(dragged, pill), leftPx(dropped, pill), 0.001f)
    }

    @Test
    fun respectsCutoutsWhenSnapping() {
        val left = OverlayPosition(DockedEdge.LEFT, 0f, 400f)
            .releasedWith(-500f, 0f, landscapeWithCutout, snapToEdge = true)
        assertEquals(110f, left.sideInsetPx, 0.001f)

        val right = OverlayPosition(DockedEdge.RIGHT, 0f, 400f)
            .releasedWith(500f, 0f, landscapeWithCutout, snapToEdge = true)
        assertEquals(90f, right.sideInsetPx, 0.001f)
    }

    // --- Docking while idle ---

    @Test
    fun restsAboveTheKeyboardUntilTheUserPicksAHeight() {
        assertEquals(294f, dock(keyboardHeightPx = 0).bottomInsetPx, 0.001f)
        assertEquals(883f + 178f, dock(keyboardHeightPx = 883).bottomInsetPx, 0.001f)
    }

    @Test
    fun keepsTheChosenHeightUnlessTheKeyboardWouldCoverIt() {
        val high = OverlayPosition(DockedEdge.LEFT, 0f, bottomInsetPx = 1_500f)
        val low = high.copy(bottomInsetPx = 300f)
        for ((chosen, withKeyboard) in listOf(high to 1_500f, low to 883f)) {
            val fraction = yFractionOf(chosen, bubble)
            assertEquals(chosen.bottomInsetPx, dock(yFraction = fraction).bottomInsetPx, 0.01f)
            assertEquals(withKeyboard, dock(yFraction = fraction, keyboardHeightPx = 883).bottomInsetPx, 0.01f)
        }
    }

    @Test
    fun savedHeightKeepsMeaningTopToBottom() {
        // Stored on users' devices already: 0 is the top of the safe area, 1 the bottom.
        assertEquals(2400f - 226f - 120f, dock(yFraction = 0f).bottomInsetPx, 0.001f)
        assertEquals(160f, dock(yFraction = 1f).bottomInsetPx, 0.001f)
        assertEquals(0f, yFractionOf(dock(yFraction = 0f), bubble), 0.001f)
        assertEquals(1f, yFractionOf(dock(yFraction = 1f), bubble), 0.001f)
    }

    @Test
    fun neverDocksOffScreenEvenWithAnOversizedKeyboard() {
        assertEquals(2400f - 226f - 120f, dock(keyboardHeightPx = 5_000).bottomInsetPx, 0.001f)
        assertEquals(2400f - 226f - 120f, dock(yFraction = 1f, keyboardHeightPx = 5_000).bottomInsetPx, 0.001f)
    }

    // --- Bounds ---

    @Test
    fun overlayLargerThanTheScreenStaysAgainstItsEdge() {
        val huge = bubble.copy(viewWidthPx = 2_000, viewHeightPx = 5_000)
        for (edge in DockedEdge.entries) {
            val position = OverlayPosition(edge, 50f, 50f).clampedTo(huge)
            assertEquals(OverlayPosition(edge, 0f, 160f), position)
        }
        assertTrue(huge.bottomInsets.start <= huge.bottomInsets.endInclusive)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeBoundsDimension() {
        bubble.copy(screenWidthPx = -1)
    }
}
