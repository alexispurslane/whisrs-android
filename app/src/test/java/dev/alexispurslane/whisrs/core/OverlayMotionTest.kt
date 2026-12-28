package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** Expected numbers are worked out by hand from a 1080 x 2400 phone unless a test says otherwise. */
class OverlayMotionTest {

    private val bubble = OverlayBounds(
        screenWidthPx = 1080,
        screenHeightPx = 2400,
        viewWidthPx = 210,
        viewHeightPx = 226,
        topSafePx = 120,
        bottomSafePx = 160,
    )
    private val pill = bubble.copy(viewWidthPx = 720)

    /** The pill with its live preview above it. */
    private val tallPill = pill.copy(viewHeightPx = 316)
    private val landscape = bubble.copy(screenWidthPx = 2400, screenHeightPx = 1080)

    private fun motionAt(
        position: OverlayPosition,
        bounds: OverlayBounds = bubble,
        reduceMotion: Boolean = false,
    ) = OverlayMotion(position, bounds) { reduceMotion }

    /** Plays frames until the overlay stops, and returns every position it went through. */
    private fun OverlayMotion.settle(): List<OverlayPosition> {
        val path = mutableListOf(position)
        while (isSpringing) {
            step(1f / 90f)
            path += position
            assertTrue("still moving after 5 seconds", path.size < 450)
        }
        return path
    }

    private fun left(motion: OverlayMotion): Float = left(motion.position, motion.bounds)

    private fun left(position: OverlayPosition, bounds: OverlayBounds): Float = when (position.edge) {
        DockedEdge.LEFT -> position.sideInsetPx
        DockedEdge.RIGHT -> bounds.screenWidthPx - bounds.viewWidthPx - position.sideInsetPx
    }

    // --- Under a finger ---

    @Test
    fun followsTheFingerAndComesBackIfItWasOnlyATap() {
        val home = OverlayPosition(DockedEdge.RIGHT, 0f, 900f)
        val motion = motionAt(home)
        motion.hold()
        motion.dragBy(-7f, 4f)
        assertEquals(OverlayPosition(DockedEdge.RIGHT, 7f, 896f), motion.position)

        motion.letGo()
        motion.returnToRest()
        motion.settle()
        assertEquals(home, motion.position)
    }

    @Test
    fun nothingElseMovesItWhileHeld() {
        val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 0f, 900f))
        motion.hold()
        motion.dragBy(-300f, 0f)
        val underFinger = motion.position

        motion.glideTo(OverlayPosition(DockedEdge.LEFT, 0f, 1_500f))
        motion.step(1f)
        assertEquals(underFinger, motion.position)
    }

    @Test
    fun catchesItMidSpringWithoutAJump() {
        val motion = motionAt(OverlayPosition(DockedEdge.LEFT, 0f, 400f))
        motion.glideTo(OverlayPosition(DockedEdge.LEFT, 0f, 1_800f))
        repeat(5) { motion.step(1f / 90f) }
        val caught = motion.position

        motion.hold()
        assertFalse(motion.isSpringing)
        motion.dragBy(0f, 0f)
        assertEquals(caught, motion.position)
    }

    @Test
    fun catchingAHardFlickAtTheEdgeHasNoDeadZone() {
        val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 100f, 900f))
        motion.glideTo(OverlayPosition(DockedEdge.RIGHT, 0f, 900f), velocityX = 5_000f)
        repeat(6) { motion.step(1f / 90f) }
        assertEquals("shown at the edge, however far it overshot", 0f, motion.position.sideInsetPx, 0f)

        motion.hold()
        motion.dragBy(-1f, 0f)
        assertEquals(1f, motion.position.sideInsetPx, 0f)
    }

    @Test
    fun beingPlacedTakesItAwayFromTheFinger() {
        val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 0f, 900f))
        motion.hold()
        val home = OverlayPosition(DockedEdge.LEFT, 0f, 300f)
        motion.place(home)
        motion.dragBy(-400f, -400f)
        assertEquals(home, motion.position)
        assertFalse(motion.isHeld)

        // A tap from now on has to bring it back here, not to where it rested before.
        motion.hold()
        motion.dragBy(3f, 3f)
        motion.letGo()
        motion.returnToRest()
        motion.settle()
        assertEquals(home, motion.position)
    }

    // --- Springing ---

    @Test
    fun flickSetsOffInTheDirectionOfTheFinger() {
        for (edge in DockedEdge.entries) {
            val start = OverlayPosition(edge, 400f, 900f)
            val motion = motionAt(start)
            motion.glideTo(start, velocityX = 2_000f, velocityY = -2_000f)
            motion.step(1f / 90f)
            assertTrue("rightward flick from $edge", left(motion) > left(start, bubble))
            assertTrue("upward flick from $edge", motion.position.bottomInsetPx > 900f)
            motion.settle()
            assertEquals(start, motion.position)
        }
    }

    @Test
    fun crossingToTheOtherEdgeNeverJumps() {
        val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 0f, 900f))
        val before = left(motion)
        motion.glideTo(OverlayPosition(DockedEdge.LEFT, 0f, 900f), velocityX = -1_000f)
        assertEquals(before, left(motion), 0.001f)

        val path = motion.settle().map { left(it, bubble) }
        val longestStep = path.zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue("moved $longestStep px in one frame", longestStep < 120f)
        assertEquals(0f, path.last(), 0f)
    }

    @Test
    fun changingItsMindMidwayKeepsItsMomentum() {
        for (newEdge in DockedEdge.entries) {
            val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 0f, 900f))
            motion.glideTo(OverlayPosition(DockedEdge.LEFT, 0f, 900f))
            repeat(8) { motion.step(1f / 90f) }
            val before = left(motion)

            // Leftward momentum carries it on to the left for a moment, wherever it is headed now.
            motion.glideTo(OverlayPosition(newEdge, 0f, 900f))
            motion.step(1f / 500f)
            assertTrue("headed for $newEdge", left(motion) < before)
        }
    }

    @Test
    fun upwardMomentumCarriesOnToo() {
        val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 0f, 400f))
        motion.glideTo(OverlayPosition(DockedEdge.RIGHT, 0f, 1_800f))
        repeat(8) { motion.step(1f / 90f) }
        val before = motion.position.bottomInsetPx
        motion.glideTo(OverlayPosition(DockedEdge.LEFT, 0f, 400f))
        motion.step(1f / 500f)
        assertTrue(motion.position.bottomInsetPx > before)
    }

    @Test
    fun arrivesEvenIfTheWindowShrinksOnTheWay() {
        val home = OverlayPosition(DockedEdge.LEFT, 0f, 2400f - 226f - 120f)
        val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 300f, 900f), tallPill)
        motion.glideTo(home, restingBounds = bubble)
        repeat(4) { motion.step(1f / 90f) }
        motion.boundsChanged(bubble)
        motion.settle()
        assertEquals(home, motion.position)
    }

    @Test
    fun reduceMotionGoesStraightThere() {
        val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 0f, 900f), reduceMotion = true)
        val target = OverlayPosition(DockedEdge.LEFT, 0f, 300f)
        motion.glideTo(target, velocityX = -3_000f)
        assertEquals(target, motion.position)
        assertFalse(motion.isSpringing)
    }

    // --- Changing size ---

    @Test
    fun growingMovesItOnlyAsFarAsItHasToAndOnlyOnce() {
        val top = OverlayPosition(DockedEdge.RIGHT, 0f, 2400f - 226f - 120f)
        val motion = motionAt(top, pill)
        motion.boundsChanged(tallPill)
        assertEquals("the preview pushes it down", 2400f - 316f - 120f, motion.position.bottomInsetPx, 0f)

        // It must not bob up and down as the preview comes and goes.
        motion.boundsChanged(pill)
        assertEquals(2400f - 316f - 120f, motion.position.bottomInsetPx, 0f)
    }

    @Test
    fun growingUnderAFingerStillEndsOnScreen() {
        val top = OverlayPosition(DockedEdge.RIGHT, 0f, 2400f - 226f - 120f)
        val motion = motionAt(top, pill)
        motion.hold()
        motion.boundsChanged(tallPill)
        motion.letGo()
        motion.returnToRest()
        motion.settle()
        assertEquals(2400f - 316f - 120f, motion.position.bottomInsetPx, 0f)
    }

    @Test
    fun pillCollapsesTowardItsHomeEvenWhereThePillItselfDoesNotFit() {
        val top = OverlayPosition(DockedEdge.LEFT, 0f, 2400f - 226f - 120f)
        val motion = motionAt(OverlayPosition(DockedEdge.RIGHT, 300f, 900f), tallPill)
        val before = left(motion)
        motion.glideTo(top, restingBounds = bubble)
        assertEquals("measured with the pill's width, so it does not move", before, motion.position.sideInsetPx, 0f)
        motion.settle()
        assertEquals(top, motion.position)
    }

    // --- Anything, in any order ---

    /**
     * Checks random histories against a naive model of what a person would see: the overlay stays
     * exactly under the finger while held, never jumps when it starts to glide, is always on screen,
     * and once left alone ends up where it was last sent.
     */
    @Test
    fun staysUnderTheFingerNeverJumpsAndRestsOnScreen() {
        val screens = listOf(bubble, landscape.copy(leftSafePx = 110, rightSafePx = 90))
        val performed = mutableMapOf<String, Int>()
        repeat(400) { seed ->
            val random = Random(seed)
            var bounds = screens[random.nextInt(2)]
            fun resized() = bounds.copy(viewWidthPx = random.nextInt(150, 800), viewHeightPx = random.nextInt(150, 500))

            fun onScreen(left: Float, bottom: Float) = Seen(
                left.coerceIn(
                    bounds.leftSafePx.toFloat(),
                    (bounds.screenWidthPx - bounds.viewWidthPx - bounds.rightSafePx).toFloat(),
                ),
                bottom.coerceIn(
                    bounds.bottomSafePx.toFloat(),
                    (bounds.screenHeightPx - bounds.viewHeightPx - bounds.topSafePx).toFloat(),
                ),
            )

            // Growing pushes the overlay just far enough back on screen, away from its anchored corner.
            fun fitting(target: OverlayPosition): OverlayPosition {
                val near = if (target.edge == DockedEdge.LEFT) bounds.leftSafePx else bounds.rightSafePx
                val far = if (target.edge == DockedEdge.LEFT) bounds.rightSafePx else bounds.leftSafePx
                val highest = bounds.screenHeightPx - bounds.viewHeightPx - bounds.topSafePx
                return OverlayPosition(
                    edge = target.edge,
                    sideInsetPx = target.sideInsetPx
                        .coerceIn(near.toFloat(), (bounds.screenWidthPx - bounds.viewWidthPx - far).toFloat()),
                    bottomInsetPx = target.bottomInsetPx.coerceIn(bounds.bottomSafePx.toFloat(), highest.toFloat()),
                )
            }

            val start = randomPosition(random)
            val motion = motionAt(start, bounds)
            var sentTo = fitting(start)
            var grabbedAt: Seen? = null
            var underFinger: Seen? = null
            val history = mutableListOf("start $bounds")

            repeat(40) {
                val before = seen(motion, bounds)
                val held = grabbedAt
                val name = when (random.nextInt(8)) {
                    0 -> {
                        motion.hold()
                        grabbedAt = before
                        underFinger = before
                        "hold"
                    }
                    1, 2 -> {
                        val dx = random.nextInt(-1500, 1500).toFloat()
                        val dy = random.nextInt(-2600, 2600).toFloat()
                        motion.dragBy(dx, dy)
                        if (held != null) underFinger = onScreen(held.left + dx, held.bottom - dy)
                        if (held != null) "drag" else "drag without holding"
                    }
                    3 -> {
                        motion.letGo()
                        motion.returnToRest()
                        grabbedAt = null
                        underFinger = null
                        "let go"
                    }
                    4 -> {
                        val flick = random.nextInt(-9_000, 9_000).toFloat()
                        // Part of the overlay may be about to disappear, but it never announces growth.
                        val resting = bounds.copy(
                            viewWidthPx = random.nextInt(150, bounds.viewWidthPx + 1),
                            viewHeightPx = random.nextInt(150, bounds.viewHeightPx + 1),
                        )
                        val target = randomPosition(random)
                        motion.glideTo(target, resting, velocityX = flick, velocityY = -flick)
                        // The window itself has not changed size yet, so it must be seen where it was.
                        if (motion.isSpringing) assertSeen("$seed $history glide", before, seen(motion, bounds))
                        if (held == null) {
                            bounds = resting
                            sentTo = fitting(target)
                        }
                        if (held == null) "glide" else "glide while held"
                    }
                    5 -> {
                        bounds = resized()
                        sentTo = fitting(sentTo)
                        motion.boundsChanged(bounds)
                        if (held != null) {
                            // It grows from its anchored corner, so take a new grip to go on from there.
                            motion.hold()
                            grabbedAt = seen(motion, bounds)
                            underFinger = grabbedAt
                        }
                        if (held == null) "resize" else "resize while held"
                    }
                    6 -> {
                        val target = randomPosition(random)
                        motion.place(target)
                        sentTo = fitting(target)
                        grabbedAt = null
                        underFinger = null
                        "place"
                    }
                    else -> {
                        val wasSpringing = motion.isSpringing
                        repeat(random.nextInt(1, 20)) { motion.step(1f / 90f) }
                        if (wasSpringing) "frames while springing" else "frames while still"
                    }
                }
                history += name
                performed.merge(name, 1, Int::plus)

                val now = seen(motion, bounds)
                underFinger?.let { assertSeen("$seed $history", it, now) }
                assertSeen("$seed $history", onScreen(now.left, now.bottom), now)
            }

            motion.letGo()
            motion.returnToRest()
            motion.settle()
            assertEquals("seed $seed $history, then left alone", sentTo, motion.position)
        }
        assertEquals("every kind of step has to come up: $performed", 11, performed.size)
        assertTrue("$performed", performed.values.min() > 100)
    }

    /** What a person sees: how far the overlay is from the left and the bottom of the screen. */
    private data class Seen(val left: Float, val bottom: Float)

    private fun seen(motion: OverlayMotion, bounds: OverlayBounds) =
        Seen(left(motion.position, bounds), motion.position.bottomInsetPx)

    private fun assertSeen(history: String, expected: Seen, actual: Seen) {
        assertEquals("left, seed $history", expected.left, actual.left, 0.51f)
        assertEquals("bottom, seed $history", expected.bottom, actual.bottom, 0.51f)
    }

    private fun randomPosition(random: Random) = OverlayPosition(
        edge = DockedEdge.entries[random.nextInt(2)],
        sideInsetPx = random.nextInt(-500, 3_000).toFloat(),
        bottomInsetPx = random.nextInt(-500, 3_000).toFloat(),
    )
}
