package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationCoordinatorTest {

    @Test
    fun claimingSurfaceYieldsPreviousOwnerWithoutSelfYield() {
        var now = 1_000L
        val arb = SessionArbitrator(clockMs = { now })
        var imeYields = 0
        var bubbleYields = 0

        arb.claim(DictationSurface.VoiceIme) { imeYields++ }
        assertEquals(DictationSurface.VoiceIme, arb.activeOwner)
        assertEquals(0, imeYields)

        // Re-claiming same owner never triggers its own yield callback.
        arb.claim(DictationSurface.VoiceIme) { imeYields++ }
        assertEquals(0, imeYields)

        // Claiming from the other surface yields the first owner cleanly.
        arb.claim(DictationSurface.FloatingBubble) { bubbleYields++ }
        assertEquals(DictationSurface.FloatingBubble, arb.activeOwner)
        assertEquals(1, imeYields)
        assertEquals(0, bubbleYields)

        // Releasing a non-owner is a no-op; releasing active owner clears it.
        arb.release(DictationSurface.VoiceIme)
        assertEquals(DictationSurface.FloatingBubble, arb.activeOwner)
        arb.release(DictationSurface.FloatingBubble)
        assertNull(arb.activeOwner)
    }

    @Test
    fun snoozeExpiresAtClockBoundaryAndCanBeClearedEarly() {
        var now = 10_000L
        val arb = SessionArbitrator(clockMs = { now })

        assertFalse(arb.isSnoozed())
        assertEquals(0L, arb.snoozeRemainingMs())

        arb.snooze(60_000L)
        assertTrue(arb.isSnoozed())
        assertEquals(60_000L, arb.snoozeRemainingMs())

        now += 25_000L
        assertTrue(arb.isSnoozed())
        assertEquals(35_000L, arb.snoozeRemainingMs())

        now += 35_000L
        assertFalse(arb.isSnoozed())
        assertEquals(0L, arb.snoozeRemainingMs())

        arb.snooze(60_000L)
        assertTrue(arb.isSnoozed())
        arb.clearSnooze()
        assertFalse(arb.isSnoozed())
    }

    @Test
    fun scratchpadFocusTracksIndependently() {
        val arb = SessionArbitrator()
        assertFalse(arb.isScratchpadFocused)
        arb.setScratchpadFocused(true)
        assertTrue(arb.isScratchpadFocused)
        arb.setScratchpadFocused(false)
        assertFalse(arb.isScratchpadFocused)
    }

    @Test
    fun snoozeSlotsRoundTripAndFormatRemainingAcrossDaysHoursAndMinutes() {
        assertEquals(
            listOf(SnoozeDuration.ThirtyMinutes, SnoozeDuration.OneDay, SnoozeDuration.TwoDays),
            SnoozeDuration.parseSlots(null),
        )
        val custom = listOf(SnoozeDuration.OneHour, SnoozeDuration.TwelveHours, SnoozeDuration.OneWeek)
        assertEquals(custom, SnoozeDuration.parseSlots(SnoozeDuration.encodeSlots(custom)))
        // Corrupt or wrong-length strings fall back cleanly to defaults.
        assertEquals(SnoozeDuration.DEFAULT_SLOTS, SnoozeDuration.parseSlots("10m,bad"))

        assertEquals("1m", formatSnoozeRemaining(1_000L))
        assertEquals("30m", formatSnoozeRemaining(30L * 60_000L))
        assertEquals("1h", formatSnoozeRemaining(60L * 60_000L))
        assertEquals("2h 15m", formatSnoozeRemaining((2L * 60L + 15L) * 60_000L))
        assertEquals("1d", formatSnoozeRemaining(24L * 60L * 60_000L))
        assertEquals("1d 23h", formatSnoozeRemaining((47L * 60L) * 60_000L))
        assertEquals("2d", formatSnoozeRemaining(48L * 60L * 60_000L))
    }

    @Test
    fun restoresPersistedSnoozeUntilAndResolvesThreeBottomSlots() {
        var now = 100_000L
        val arb = SessionArbitrator(clockMs = { now })
        arb.restoreSnoozeUntil(now - 5_000L)
        assertFalse(arb.isSnoozed())
        assertEquals(0L, arb.snoozeUntilMs())

        arb.restoreSnoozeUntil(now + 120_000L)
        assertTrue(arb.isSnoozed())
        assertEquals(now + 120_000L, arb.snoozeUntilMs())

        // 1080x2400 screen, bottom safe 120px, band height 240px (y in 2040..2400), inset 36px.
        assertNull(resolveSnoozeSlotIndex(540f, 1800f, 1080, 2400, 120, 240f, 36f))
        assertEquals(0, resolveSnoozeSlotIndex(180f, 2150f, 1080, 2400, 120, 240f, 36f))
        assertEquals(1, resolveSnoozeSlotIndex(540f, 2150f, 1080, 2400, 120, 240f, 36f))
        assertEquals(2, resolveSnoozeSlotIndex(900f, 2150f, 1080, 2400, 120, 240f, 36f))
        assertNull(resolveSnoozeSlotIndex(Float.NaN, 2150f, 1080, 2400, 120, 240f, 36f))
    }

    @Test
    fun reentrantYieldAndThrowingListenersDoNotDeadlockOrAbortNotification() {
        val arb = SessionArbitrator()
        var secondListenerCalled = false
        val listener1 = { throw IllegalStateException("boom") }
        val listener2 = { secondListenerCalled = true }

        // Test re-entrant claim/release inside displaced onYield on the same thread and via DictationCoordinator.
        var nestedReleaseRan = false
        arb.claim(DictationSurface.VoiceIme) {
            arb.release(DictationSurface.VoiceIme)
            nestedReleaseRan = true
        }
        arb.claim(DictationSurface.FloatingBubble) {}
        assertTrue(nestedReleaseRan)
        assertEquals(DictationSurface.FloatingBubble, arb.activeOwner)

        DictationCoordinator.addListener(listener1)
        DictationCoordinator.addListener(listener2)
        try {
            DictationCoordinator.snoozeBubble(60_000L)
            assertTrue(secondListenerCalled)
            DictationCoordinator.clearBubbleSnooze()
        } finally {
            DictationCoordinator.removeListener(listener1)
            DictationCoordinator.removeListener(listener2)
        }
    }

    @Test
    fun parseSlotsRejectsWrongLengthsAndFormatSnoozeRemainingHandlesMaxLong() {
        assertEquals(SnoozeDuration.DEFAULT_SLOTS, SnoozeDuration.parseSlots("30m,1d"))
        assertEquals(SnoozeDuration.DEFAULT_SLOTS, SnoozeDuration.parseSlots("30m,1d,2d,1w"))
        assertEquals("0m", formatSnoozeRemaining(0L))
        assertEquals("0m", formatSnoozeRemaining(-500L))
        val huge = formatSnoozeRemaining(Long.MAX_VALUE)
        assertFalse("Must not overflow to negative: $huge", huge.startsWith("-"))
        assertTrue(huge.endsWith("d") || huge.contains("d "))
    }
}
