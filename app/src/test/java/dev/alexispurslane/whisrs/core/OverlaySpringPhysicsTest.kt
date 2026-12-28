package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlaySpringPhysicsTest {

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
        assertEquals(900f, spring.x, 0f)
        assertEquals(1100f, spring.y, 0f)
    }

    @Test
    fun snapToImmediatelyRestsWithoutVelocity() {
        val spring = OverlaySpringPhysics()
        spring.snapTo(42f, 84f)
        assertTrue(spring.isSettled())
        assertEquals(42f, spring.x, 0f)
        assertEquals(84f, spring.y, 0f)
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
        val momentum = spring.vx
        spring.retarget(200f, 300f)
        assertEquals(momentum, spring.vx, 0.01f)
        assertEquals(200f, spring.targetX, 0.01f)
        assertEquals(300f, spring.targetY, 0.01f)

        var frames = 0
        while (spring.step(1f / 60f) && frames < 300) {
            frames++
        }
        assertTrue(spring.isSettled())
        assertEquals(200f, spring.x, 0f)
        assertEquals(300f, spring.y, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveStiffness() {
        OverlaySpringPhysics(stiffness = 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveDamping() {
        OverlaySpringPhysics(dampingRatio = 0f)
    }

    @Test
    fun sanitizesNonFiniteInputsWithoutPoisoningSpringState() {
        val spring = OverlaySpringPhysics()
        spring.snapTo(Float.NaN, Float.POSITIVE_INFINITY)
        assertEquals(0f, spring.x, 0f)
        assertEquals(0f, spring.y, 0f)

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
    }
}
