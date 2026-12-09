package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlaySpringPhysicsTest {

    private val phoneBounds = OverlayBounds(
        screenWidthPx = 1080,
        screenHeightPx = 2400,
        viewWidthPx = 144,
        viewHeightPx = 144,
        edgeMarginPx = 30,
        topSafePx = 120,
        bottomSafePx = 160,
    )

    @Test
    fun idleBubbleSnapsToNearestOrFlickedEdgeAndClampsY() {
        // Gentle release on right half snaps to right edge.
        val rightSnap = OverlaySpringPhysics.planReleaseTarget(
            currentX = 700f,
            currentY = 1200f,
            velocityX = 0f,
            velocityY = 0f,
            bounds = phoneBounds,
            snapToHorizontalEdge = true,
        )
        assertEquals(DockedEdge.RIGHT, rightSnap.edge)
        assertEquals(phoneBounds.maxX, rightSnap.x, 0.01f)
        assertEquals(1200f, rightSnap.y, 0.01f)

        // Strong leftward flick from right half crosses midpoint and snaps to left edge.
        val flickLeft = OverlaySpringPhysics.planReleaseTarget(
            currentX = 600f,
            currentY = 50f,
            velocityX = -2500f,
            velocityY = -500f,
            bounds = phoneBounds,
            snapToHorizontalEdge = true,
        )
        assertEquals(DockedEdge.LEFT, flickLeft.edge)
        assertEquals(phoneBounds.minX, flickLeft.x, 0.01f)
        assertEquals(phoneBounds.minY, flickLeft.y, 0.01f)
    }

    @Test
    fun recordingPillGlidesWithinBoundsWithoutForcingEdgeSnap() {
        val midTarget = OverlaySpringPhysics.planReleaseTarget(
            currentX = 320f,
            currentY = 800f,
            velocityX = 400f,
            velocityY = -200f,
            bounds = phoneBounds,
            snapToHorizontalEdge = false,
        )
        assertEquals(320f + 400f * OverlaySpringPhysics.FLICK_PROJECTION_SECONDS, midTarget.x, 0.1f)
        assertEquals(800f - 200f * OverlaySpringPhysics.FLICK_PROJECTION_SECONDS, midTarget.y, 0.1f)
    }

    @Test
    fun underdampedSpringOvershootsSlightlyThenSettlesExactlyOnTarget() {
        val spring = OverlaySpringPhysics(stiffness = 360f, dampingRatio = 0.64f)
        spring.animateTo(fromX = 100f, fromY = 500f, toX = 900f, toY = 1100f, velocityX = 800f, velocityY = 0f)

        var sawOvershoot = false
        var active = true
        var frames = 0
        while (active && frames < 300) {
            active = spring.step(1f / 60f)
            if (spring.x > 900f) sawOvershoot = true
            frames++
        }

        assertTrue("Expected lively spring bounce past target", sawOvershoot)
        assertFalse("Spring should settle well within 5 seconds", active)
        assertTrue(spring.isSettled())
        assertEquals(900 to 1100, spring.roundedPosition())
    }

    @Test
    fun snapToImmediatelyRestsWithoutVelocity() {
        val spring = OverlaySpringPhysics()
        spring.snapTo(42f, 84f)
        assertTrue(spring.isSettled())
        assertEquals(42 to 84, spring.roundedPosition())
        assertFalse(spring.step(0.016f))
        assertFalse(spring.step(0f))
    }

    @Test
    fun retargetRedirectsActiveSpringAndClampsExtremeVelocity() {
        val spring = OverlaySpringPhysics()
        spring.animateTo(
            fromX = 0f,
            fromY = 0f,
            toX = 500f,
            toY = 500f,
            velocityX = 99_999f,
            velocityY = -99_999f,
        )
        assertEquals(OverlaySpringPhysics.MAX_VELOCITY_PX_PER_SEC, spring.vx, 0.01f)
        assertEquals(-OverlaySpringPhysics.MAX_VELOCITY_PX_PER_SEC, spring.vy, 0.01f)

        assertTrue(spring.step(0f))
        assertTrue(spring.step(0.016f))
        val prevX = spring.x
        val prevVx = spring.vx
        spring.shiftOrigin(100f, -20f)
        assertEquals(prevX + 100f, spring.x, 0.01f)
        assertEquals(prevVx, spring.vx, 0.01f)
        spring.retarget(200f, 300f)
        assertEquals(200f, spring.targetX, 0.01f)
        assertEquals(300f, spring.targetY, 0.01f)

        var frames = 0
        while (spring.step(1f / 60f) && frames < 300) {
            frames++
        }
        assertTrue(spring.isSettled())
        assertEquals(200 to 300, spring.roundedPosition())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveStiffness() {
        OverlaySpringPhysics(stiffness = 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveDamping() {
        OverlaySpringPhysics(dampingRatio = 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeBoundsDimension() {
        OverlayBounds(
            screenWidthPx = -1,
            screenHeightPx = 100,
            viewWidthPx = 10,
            viewHeightPx = 10,
            edgeMarginPx = 0,
            topSafePx = 0,
            bottomSafePx = 0,
        )
    }

    @Test
    fun sanitizesNonFiniteInputsWithoutPoisoningSpringState() {
        val spring = OverlaySpringPhysics()
        spring.snapTo(Float.NaN, Float.POSITIVE_INFINITY)
        assertEquals(0 to 0, spring.roundedPosition())

        spring.animateTo(
            fromX = Float.NaN,
            fromY = Float.NEGATIVE_INFINITY,
            toX = 120f,
            toY = 240f,
            velocityX = Float.NaN,
            velocityY = Float.POSITIVE_INFINITY,
        )
        assertTrue(spring.step(Float.NaN))
        assertTrue(spring.step(Float.POSITIVE_INFINITY))
        assertTrue(spring.x.isFinite() && spring.y.isFinite())

        val target = OverlaySpringPhysics.planReleaseTarget(
            currentX = Float.NaN,
            currentY = Float.POSITIVE_INFINITY,
            velocityX = Float.NaN,
            velocityY = Float.NEGATIVE_INFINITY,
            bounds = phoneBounds,
            snapToHorizontalEdge = true,
        )
        assertTrue(target.x.isFinite() && target.y.isFinite())
    }

    @Test
    fun respectsLeftAndRightCutoutSafeInsets() {
        val landscapeBounds = OverlayBounds(
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            viewWidthPx = 144,
            viewHeightPx = 144,
            edgeMarginPx = 12,
            topSafePx = 64,
            bottomSafePx = 48,
            leftSafePx = 110,
            rightSafePx = 90,
        )
        assertEquals(122f, landscapeBounds.minX, 0.01f)
        assertEquals(2154f, landscapeBounds.maxX, 0.01f)

        val snapLeft = OverlaySpringPhysics.planReleaseTarget(
            currentX = 0f,
            currentY = 400f,
            velocityX = -500f,
            velocityY = 0f,
            bounds = landscapeBounds,
            snapToHorizontalEdge = true,
        )
        assertEquals(DockedEdge.LEFT, snapLeft.edge)
        assertEquals(122f, snapLeft.x, 0.01f)

        val snapRight = OverlaySpringPhysics.planReleaseTarget(
            currentX = 2300f,
            currentY = 400f,
            velocityX = 500f,
            velocityY = 0f,
            bounds = landscapeBounds,
            snapToHorizontalEdge = true,
        )
        assertEquals(DockedEdge.RIGHT, snapRight.edge)
        assertEquals(2154f, snapRight.x, 0.01f)
    }
}
